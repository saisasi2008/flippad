//! Native Win32 input injection (`SendInput`), DPI awareness, held-VK source
//! isolation, 250 Hz camera-look ticker, dead-man watchdog, clipboard sync,
//! system commands, and host telemetry.

use std::collections::{HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Condvar, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};

use crate::protocol::{
    ConsumerAction, GamepadInput, WHEEL_DELTA, axis_to_i16_xinput, consumer_action, diff_bitmask,
    diff_keys, gamepad_buttons, gamepad_to_keyboard_state_with_hysteresis, is_modifier_vk,
    trigger_to_u8_xinput,
};

pub type SessionId = u64;
const DEFAULT_SESSION_ID: SessionId = 0;

const MOUSE_BUTTON_BITS: [u32; 5] = [1, 2, 4, 8, 16];
const MAX_RECORDED_EVENTS: usize = 500;
const MAX_TEXT_UTF16_UNITS: usize = 4096;
const MAX_CLIPBOARD_UTF16_UNITS: usize = 8192;
const DEFAULT_WATCHDOG_MS: u64 = 350;
const DEFAULT_LOOK_MAX_PX_PER_SEC: f64 = 950.0;
const LOOK_TICK_INTERVAL: Duration = Duration::from_millis(4); // 250 Hz ultra-smooth camera look
const STEER_MAX_EXTRAP_SEC: f64 = 0.012; // hard 12 ms velocity extrapolation cap
const STEER_EXTRAP_DECAY_TAU_SEC: f64 = 0.025;
const STEER_FAILSAFE_SEC: f64 = 0.150;
const STEER_REORDER_IDLE_SEC: f64 = 0.250;
const STEER_INTERP_DELAY_SEC: f64 = 0.004; // gentle 4 ms jitter buffer for 250 Hz analog steering
const STEER_MAX_VEL_NORM_PER_SEC: f64 = 12.0;

/// Symmetric XInput/ViGEm virtual gamepad report (`i16` sticks clamped to `-32767..=32767`).
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct VirtualGamepadReport {
    pub lx: i16,
    pub ly: i16,
    pub rx: i16,
    pub ry: i16,
    pub lt: u8,
    pub rt: u8,
    pub btn: u32,
    pub dx: i8,
    pub dy: i8,
}

/// Extension point for a runtime-attached ViGEmBus Xbox 360 virtual controller.
/// Implementations must return `false` from [`VirtualGamepad::is_connected`] when
/// no kernel driver / virtual pad is actually attached so FlipPad reports `"vigem": false`
/// truthfully and keeps keyboard fallback active.
pub trait VirtualGamepad: Send + Sync + std::fmt::Debug {
    fn is_connected(&self) -> bool;
    fn update(&self, report: &VirtualGamepadReport);
    fn reset(&self);
}

#[derive(Debug, Default)]
struct NoopVirtualGamepad;

impl VirtualGamepad for NoopVirtualGamepad {
    fn is_connected(&self) -> bool {
        false
    }

    fn update(&self, _report: &VirtualGamepadReport) {}

    fn reset(&self) {}
}

/// Encodes a [`GamepadInput`] with optional resampled steering `lx` into a symmetric XInput report.
pub fn encode_virtual_gamepad_report(input: &GamepadInput, steer_lx: f64) -> VirtualGamepadReport {
    let dx = if input.dx < -0.5 {
        -1
    } else if input.dx > 0.5 {
        1
    } else {
        0
    };
    let dy = if input.dy < -0.5 {
        -1
    } else if input.dy > 0.5 {
        1
    } else {
        0
    };
    VirtualGamepadReport {
        lx: axis_to_i16_xinput(steer_lx),
        ly: axis_to_i16_xinput(input.ly),
        rx: axis_to_i16_xinput(input.rx),
        ry: axis_to_i16_xinput(input.ry),
        lt: trigger_to_u8_xinput(input.lt, (input.btn & gamepad_buttons::LT_BTN) != 0),
        rt: trigger_to_u8_xinput(input.rt, (input.btn & gamepad_buttons::RT_BTN) != 0),
        btn: input.btn,
        dx,
        dy,
    }
}

/// Lightweight 2-sample host jitter buffer & bounded velocity extrapolator for analog steering.
///
/// - Rejects out-of-order timestamps inside the active reorder window (`250 ms`).
/// - Linearly interpolates between bracketing samples when delayed by `interp_delay`.
/// - Extrapolates during short packet loss with exponential decay, **hard-capped at `12 ms`**.
/// - Guards against `0.0` overshoot when velocity returns toward center, and snaps instantly on `0.0`.
/// - Fails safe to `0.0` after `150 ms` of silence.
#[derive(Debug, Clone)]
pub struct SteerResampler {
    has_sample: bool,
    has_prev: bool,
    prev_ts: Option<Instant>,
    prev_lx: f64,
    last_ts: Option<Instant>,
    last_lx: f64,
    last_vel: f64, // normalized lx / sec
    interp_delay: Duration,
}

impl Default for SteerResampler {
    fn default() -> Self {
        Self::new(Duration::from_secs_f64(STEER_INTERP_DELAY_SEC))
    }
}

impl SteerResampler {
    pub fn new(interp_delay: Duration) -> Self {
        Self {
            has_sample: false,
            has_prev: false,
            prev_ts: None,
            prev_lx: 0.0,
            last_ts: None,
            last_lx: 0.0,
            last_vel: 0.0,
            interp_delay: interp_delay.min(Duration::from_millis(12)),
        }
    }

    pub fn reset(&mut self) {
        self.has_sample = false;
        self.has_prev = false;
        self.prev_ts = None;
        self.prev_lx = 0.0;
        self.last_ts = None;
        self.last_lx = 0.0;
        self.last_vel = 0.0;
    }

    /// Pushes a new steering sample (`lx` in `-1..=1`, optional velocity in normalized units/sec).
    /// Returns `false` if dropped as out-of-order.
    pub fn push(
        &mut self,
        ts: Instant,
        raw_lx: f64,
        explicit_vel_norm_per_sec: Option<f64>,
    ) -> bool {
        let lx = if raw_lx.is_finite() {
            raw_lx.clamp(-1.0, 1.0)
        } else {
            0.0
        };
        if self.has_sample
            && let Some(last_ts) = self.last_ts
        {
            if ts < last_ts || (ts == last_ts && lx != 0.0) {
                let stale_gap = last_ts.saturating_duration_since(ts).as_secs_f64();
                if stale_gap <= STEER_REORDER_IDLE_SEC {
                    return false;
                }
                self.reset();
            } else if ts.duration_since(last_ts).as_secs_f64() > STEER_REORDER_IDLE_SEC {
                self.has_prev = false;
                self.prev_ts = None;
            }
        }

        // Instant snap to 0.0 with zero residual velocity or interpolation tail.
        if lx == 0.0 {
            self.has_sample = true;
            self.has_prev = false;
            self.prev_ts = Some(ts);
            self.prev_lx = 0.0;
            self.last_ts = Some(ts);
            self.last_lx = 0.0;
            self.last_vel = 0.0;
            return true;
        }

        let derived_vel = if self.has_sample
            && let Some(last_ts) = self.last_ts
        {
            let dt = ts.saturating_duration_since(last_ts).as_secs_f64();
            if (0.001..=STEER_FAILSAFE_SEC).contains(&dt) {
                ((lx - self.last_lx) / dt)
                    .clamp(-STEER_MAX_VEL_NORM_PER_SEC, STEER_MAX_VEL_NORM_PER_SEC)
            } else {
                0.0
            }
        } else {
            0.0
        };

        let vel = explicit_vel_norm_per_sec
            .filter(|v| v.is_finite())
            .map(|v| v.clamp(-STEER_MAX_VEL_NORM_PER_SEC, STEER_MAX_VEL_NORM_PER_SEC))
            .unwrap_or(derived_vel);

        if self.has_sample {
            self.prev_ts = self.last_ts;
            self.prev_lx = self.last_lx;
            self.has_prev = true;
        }
        self.has_sample = true;
        self.last_ts = Some(ts);
        self.last_lx = lx;
        self.last_vel = vel;
        true
    }

    pub fn sample(&self, now: Instant) -> f64 {
        self.sample_with_delay(now, self.interp_delay)
    }

    pub fn sample_with_delay(&self, now: Instant, delay: Duration) -> f64 {
        let (true, Some(last_ts)) = (self.has_sample, self.last_ts) else {
            return 0.0;
        };
        if self.last_lx == 0.0 {
            return 0.0;
        }
        let age_sec = now.saturating_duration_since(last_ts).as_secs_f64();
        if age_sec > STEER_FAILSAFE_SEC {
            return 0.0;
        }
        let target_ts = now.checked_sub(delay).unwrap_or(now);

        // Interpolate cleanly between bracketing samples during normal jittered delivery.
        if self.has_prev
            && let Some(prev_ts) = self.prev_ts
            && target_ts >= prev_ts
            && target_ts <= last_ts
        {
            let span = last_ts.saturating_duration_since(prev_ts).as_secs_f64();
            if span > 1e-6 {
                let frac = (target_ts.saturating_duration_since(prev_ts).as_secs_f64() / span)
                    .clamp(0.0, 1.0);
                return (self.prev_lx + (self.last_lx - self.prev_lx) * frac).clamp(-1.0, 1.0);
            }
        }
        if target_ts <= last_ts {
            return self.last_lx;
        }

        // Bounded velocity extrapolation on dropped/late packet (hard 12 ms cap, exponential decay).
        let miss_sec = target_ts.saturating_duration_since(last_ts).as_secs_f64();
        let dt_extrap = miss_sec.min(STEER_MAX_EXTRAP_SEC);
        let decay = (-dt_extrap / STEER_EXTRAP_DECAY_TAU_SEC).exp();
        let mut pred = self.last_lx + self.last_vel * dt_extrap * decay;

        // 0.0 overshoot guard when returning toward center.
        if (self.last_lx > 0.0 && pred < 0.0) || (self.last_lx < 0.0 && pred > 0.0) {
            pred = 0.0;
        }
        pred.clamp(-1.0, 1.0)
    }
}
const WATCHDOG_POLL_INTERVAL: Duration = Duration::from_millis(50);
const GAMEPAD_SEQ_STALE_WINDOW: Duration = Duration::from_millis(1000);
const GAMEPAD_SEQ_RESET_IDLE_WINDOW: Duration = Duration::from_millis(250);
const DEFAULT_CHORD_HOLD_MS: u64 = 15;
const MAX_MOUSE_DELTA: i32 = 2000;
const MAX_WHEEL_STEPS: i32 = 24;

const DESKTOP_CHORD: [(u16, bool); 2] = [(0x5B, true), (0x44, false)];
const TASKMGR_CHORD: [(u16, bool); 3] = [(0xA2, false), (0xA0, false), (0x1B, false)];
const ALTTAB_CHORD: [(u16, bool); 2] = [(0xA4, false), (0x09, false)];
const SCREENSHOT_CHORD: [(u16, bool); 3] = [(0x5B, true), (0xA0, false), (0x53, false)];

/// Host telemetry snapshot served over `/api/telemetry` and `t: "telemetry"`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
pub struct TelemetrySnapshot {
    pub cpu: i32,
    pub ram: i32,
    pub bat: i32,
    pub ac: bool,
    pub app: String,
    pub title: String,
    pub elevated: bool,
    pub ts: u64,
}

/// Recorded input operation used in dry-run mode and bridge-format helpers.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum InputEvent {
    Move { dx: i32, dy: i32 },
    MouseBtn { btn: u32, down: bool },
    Wheel { delta: i32 },
    HWheel { delta: i32 },
    Key { vk: u16, down: bool, ext: bool },
    Text { s: String },
    System { cmd: String },
}

/// Configuration for [`WinInputController`].
#[derive(Debug, Clone)]
pub struct InputConfig {
    pub dry_run: bool,
    pub gamepad_mode: String,
    pub gamepad_watchdog_ms: u64,
    pub look_max_px_per_sec: f64,
}

impl Default for InputConfig {
    fn default() -> Self {
        Self {
            dry_run: false,
            gamepad_mode: String::from("kb"),
            gamepad_watchdog_ms: DEFAULT_WATCHDOG_MS,
            look_max_px_per_sec: DEFAULT_LOOK_MAX_PX_PER_SEC,
        }
    }
}

/// Callback invoked for every emitted [`InputEvent`] (outside the internal state lock).
pub type EventCallback = Arc<dyn Fn(&InputEvent) + Send + Sync>;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum KeySource {
    Kb,
    Gamepad,
    Chord,
}

#[derive(Debug, Clone, Copy)]
struct HeldKey {
    vk: u16,
    ext: bool,
    #[allow(dead_code)]
    source: KeySource,
}

#[derive(Debug)]
struct PendingChord {
    generation: u64,
    release_at: Instant,
    keys: Vec<(u16, bool)>,
}

#[derive(Debug, Default)]
struct InputState {
    closed: bool,
    prev_mouse_buttons: u32,
    session_mouse_buttons: HashMap<SessionId, u32>,
    session_kb_state: HashMap<SessionId, (u8, Vec<u8>)>,
    held_keys: HashMap<u16, HeldKey>,
    held_kb_vks: HashMap<u16, (bool, HashSet<SessionId>)>,
    held_gamepad_vks: HashMap<u16, (bool, HashSet<SessionId>)>,

    session_mouse_rem: HashMap<SessionId, (f64, f64)>,
    session_scroll_rem: HashMap<SessionId, (f64, f64)>,

    active_look_session: Option<SessionId>,
    gamepad_look_rx: f64,
    gamepad_look_ry: f64,
    look_rem_x: f64,
    look_rem_y: f64,
    look_last_tick: Option<Instant>,
    next_look_at: Option<Instant>,
    next_watchdog_at: Option<Instant>,
    last_gamepad_at: Option<Instant>,
    session_gamepad_last_at: HashMap<SessionId, Instant>,
    last_gamepad_input: GamepadInput,
    vigem_session: Option<SessionId>,
    steer_resampler: SteerResampler,
    next_vigem_at: Option<Instant>,
    session_gamepad_seq: HashMap<SessionId, (u64, Instant)>,
    session_gamepad_stick_dir: HashMap<SessionId, (i8, i8)>,

    chord_gen: u64,
    pending_chords: Vec<PendingChord>,
    held_chord_vks: HashMap<u16, (bool, usize)>,

    worker_handle: Option<JoinHandle<()>>,
}

impl InputState {
    fn stop_look_locked(&mut self) {
        self.active_look_session = None;
        self.gamepad_look_rx = 0.0;
        self.gamepad_look_ry = 0.0;
        self.look_rem_x = 0.0;
        self.look_rem_y = 0.0;
        self.look_last_tick = None;
        self.next_look_at = None;
    }

    fn has_gamepad_active(&self) -> bool {
        !self.held_gamepad_vks.is_empty()
            || !self.session_gamepad_last_at.is_empty()
            || self.gamepad_look_rx != 0.0
            || self.gamepad_look_ry != 0.0
            || self.next_vigem_at.is_some()
    }

    fn has_background_work(&self) -> bool {
        self.next_look_at.is_some()
            || self.next_vigem_at.is_some()
            || self.next_watchdog_at.is_some()
            || !self.pending_chords.is_empty()
    }

    fn earliest_deadline(&self) -> Option<Instant> {
        let mut earliest = self.next_look_at;
        if let Some(vt) = self.next_vigem_at {
            earliest = Some(earliest.map_or(vt, |cur| cur.min(vt)));
        }
        if let Some(wd) = self.next_watchdog_at {
            earliest = Some(earliest.map_or(wd, |cur| cur.min(wd)));
        }
        for chord in &self.pending_chords {
            earliest = Some(earliest.map_or(chord.release_at, |cur| cur.min(chord.release_at)));
        }
        earliest
    }
}

#[derive(Debug, Default)]
struct TelemetryState {
    prev_idle: u64,
    prev_kernel: u64,
    prev_user: u64,
    last_telemetry: Option<TelemetrySnapshot>,
}

struct ControllerInner {
    config: InputConfig,
    watchdog_duration: Duration,
    look_max_px_per_sec: f64,
    suppress_os: bool,
    record_events: bool,
    on_event: Option<EventCallback>,
    virtual_gamepad: Arc<dyn VirtualGamepad>,
    /// Serializes mutating operations and OS emissions. Lock order: `op_lock` -> `state`.
    /// `state` is always dropped before calling `SendInput` / OS dispatch.
    op_lock: Mutex<()>,
    state: Mutex<InputState>,
    wake_cv: Condvar,
    wake_event: Option<Arc<platform::WakeEvent>>,
    events: Mutex<VecDeque<InputEvent>>,
    telemetry: Mutex<TelemetryState>,
    dry_clipboard: Mutex<String>,
    #[cfg(windows)]
    clipboard_os_lock: Mutex<()>,
}

impl std::fmt::Debug for ControllerInner {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("ControllerInner")
            .field("config", &self.config)
            .field("suppress_os", &self.suppress_os)
            .field("record_events", &self.record_events)
            .finish_non_exhaustive()
    }
}

impl ControllerInner {
    fn effective_os_enabled(&self) -> bool {
        !self.config.dry_run && !self.suppress_os
    }

    fn notify_wake(&self) {
        if let Some(ev) = &self.wake_event {
            ev.signal();
        }
        self.wake_cv.notify_all();
    }

    fn emit_event(&self, event: InputEvent) {
        if let Some(cb) = &self.on_event {
            cb(&event);
        }
        if self.record_events {
            let mut events = lock_unpoison(&self.events);
            events.push_back(event.clone());
            while events.len() > MAX_RECORDED_EVENTS {
                events.pop_front();
            }
        }
        if self.effective_os_enabled() {
            platform::dispatch_batch(std::slice::from_ref(&event));
        }
    }

    fn emit_events(&self, events: Vec<InputEvent>) {
        if events.is_empty() {
            return;
        }
        if let Some(cb) = &self.on_event {
            for event in &events {
                cb(event);
            }
        }
        if self.record_events {
            let mut recorded = lock_unpoison(&self.events);
            for event in &events {
                recorded.push_back(event.clone());
            }
            while recorded.len() > MAX_RECORDED_EVENTS {
                recorded.pop_front();
            }
        }
        if self.effective_os_enabled() {
            platform::dispatch_batch(&events);
        }
    }

    fn ensure_worker_locked(self: &Arc<Self>, state: &mut InputState) -> bool {
        if state.closed || self.config.dry_run {
            return false;
        }
        if state.worker_handle.is_some() {
            return true;
        }
        let inner = Arc::clone(self);
        let spawned = thread::Builder::new()
            .name("flippad-input-ticker".into())
            .spawn(move || inner.worker_loop());
        if let Ok(handle) = spawned {
            state.worker_handle = Some(handle);
            true
        } else {
            false
        }
    }

    fn worker_loop(self: Arc<Self>) {
        // Prefer a high-resolution waitable timer + event on Windows 10/11 so the 4 ms (250 Hz)
        // active look ticker is not quantized to the 15.625 ms default OS tick even in the tray.
        let high_res_timer = if self.wake_event.is_some() {
            platform::HighResTimer::new()
        } else {
            None
        };

        loop {
            let state = lock_unpoison(&self.state);
            if state.closed {
                break;
            }
            let now = Instant::now();
            let look_due = state.next_look_at.is_some_and(|t| now >= t);
            let vigem_due = state.next_vigem_at.is_some_and(|t| now >= t);
            let watchdog_due = state.next_watchdog_at.is_some_and(|t| now >= t);
            let chord_due = state.pending_chords.iter().any(|c| now >= c.release_at);

            if !look_due && !vigem_due && !watchdog_due && !chord_due {
                match state.earliest_deadline() {
                    None => {
                        if let (Some(ev), Some(_)) = (&self.wake_event, &high_res_timer) {
                            drop(state);
                            ev.wait_timeout(None);
                        } else {
                            let _guard =
                                self.wake_cv.wait(state).unwrap_or_else(|e| e.into_inner());
                        }
                    }
                    Some(deadline) => {
                        let wait_dur = deadline.saturating_duration_since(now);
                        if !wait_dur.is_zero() {
                            if let (Some(ev), Some(timer)) = (&self.wake_event, &high_res_timer) {
                                drop(state);
                                timer.wait_or_wake(ev, wait_dur);
                            } else {
                                let (_guard, _) = self
                                    .wake_cv
                                    .wait_timeout(state, wait_dur)
                                    .unwrap_or_else(|e| e.into_inner());
                            }
                        }
                    }
                }
                continue;
            }
            drop(state);

            // Re-acquire in strict lock order: op_lock -> state.
            let _op = lock_unpoison(&self.op_lock);
            let mut state = lock_unpoison(&self.state);
            if state.closed {
                break;
            }
            let now = Instant::now();
            let mut out = Vec::new();

            // 1. Due chord releases (reverse press order, refcounted against overlapping chords/kb/gp).
            let chord_gen = state.chord_gen;
            let mut remaining_chords = Vec::new();
            let mut due_chords = Vec::new();
            for chord in state.pending_chords.drain(..) {
                if chord.generation == chord_gen && now >= chord.release_at {
                    due_chords.push(chord);
                } else if chord.generation == chord_gen {
                    remaining_chords.push(chord);
                }
            }
            state.pending_chords = remaining_chords;
            for chord in due_chords {
                for (vk, ext) in chord.keys.into_iter().rev() {
                    let chord_still_held =
                        if let Some((_, count)) = state.held_chord_vks.get_mut(&vk) {
                            *count = count.saturating_sub(1);
                            if *count == 0 {
                                state.held_chord_vks.remove(&vk);
                                false
                            } else {
                                true
                            }
                        } else {
                            false
                        };
                    if !chord_still_held
                        && !state.held_kb_vks.contains_key(&vk)
                        && !state.held_gamepad_vks.contains_key(&vk)
                        && let Some(removed) = state.held_keys.remove(&vk)
                    {
                        out.push(InputEvent::Key {
                            vk,
                            down: false,
                            ext: removed.ext || ext,
                        });
                    }
                }
            }

            // 2. Per-session gamepad dead-man watchdog.
            let mut vigem_reset = false;
            let mut vigem_report: Option<VirtualGamepadReport> = None;
            if state.next_watchdog_at.is_some_and(|t| now >= t) {
                if !state.has_gamepad_active() {
                    state.next_watchdog_at = None;
                } else {
                    let expired_sessions: Vec<SessionId> = state
                        .session_gamepad_last_at
                        .iter()
                        .filter(|&(_, last)| now.duration_since(*last) > self.watchdog_duration)
                        .map(|(&sid, _)| sid)
                        .collect();
                    for sid in expired_sessions {
                        let was_vigem = state.vigem_session == Some(sid);
                        release_session_gamepad_locked(&mut state, sid, &mut out);
                        if was_vigem && self.virtual_gamepad.is_connected() {
                            vigem_reset = true;
                        }
                    }
                    if !state.has_gamepad_active() {
                        state.next_watchdog_at = None;
                    } else if state.session_gamepad_last_at.is_empty()
                        && state
                            .last_gamepad_at
                            .is_some_and(|last| now.duration_since(last) > self.watchdog_duration)
                    {
                        release_gamepad_locked(&mut state, &mut out);
                        vigem_reset = self.virtual_gamepad.is_connected();
                    } else {
                        state.next_watchdog_at = Some(now + WATCHDOG_POLL_INTERVAL);
                    }
                }
            }

            // 3. 250 Hz virtual analog steering resampler (only when a VirtualGamepad is attached).
            if state.next_vigem_at.is_some_and(|t| now >= t) {
                if !self.virtual_gamepad.is_connected() {
                    state.next_vigem_at = None;
                } else {
                    let smoothed_lx = state.steer_resampler.sample(now);
                    vigem_report = Some(encode_virtual_gamepad_report(
                        &state.last_gamepad_input,
                        smoothed_lx,
                    ));
                    let silent = state.last_gamepad_at.is_none_or(|last| {
                        now.duration_since(last).as_secs_f64() > STEER_FAILSAFE_SEC
                    });
                    let gp = &state.last_gamepad_input;
                    let gp_neutral = gp.btn == 0
                        && gp.ly == 0.0
                        && gp.rx == 0.0
                        && gp.ry == 0.0
                        && gp.lt == 0.0
                        && gp.rt == 0.0
                        && gp.dx == 0.0
                        && gp.dy == 0.0;
                    if silent && gp_neutral && smoothed_lx == 0.0 {
                        state.next_vigem_at = None;
                    } else {
                        let scheduled = state.next_vigem_at.unwrap_or(now) + LOOK_TICK_INTERVAL;
                        state.next_vigem_at = Some(if scheduled <= now {
                            now + LOOK_TICK_INTERVAL
                        } else {
                            scheduled
                        });
                    }
                }
            }

            // 4. 250 Hz continuous right-stick camera look ticker.
            if state.next_look_at.is_some_and(|t| now >= t) {
                if state.gamepad_look_rx == 0.0 && state.gamepad_look_ry == 0.0 {
                    state.stop_look_locked();
                } else {
                    let prev_tick = state.look_last_tick.unwrap_or(now);
                    let dt = now
                        .duration_since(prev_tick)
                        .as_secs_f64()
                        .clamp(0.001, 0.05);
                    state.look_last_tick = Some(now);

                    let fx =
                        state.gamepad_look_rx * self.look_max_px_per_sec * dt + state.look_rem_x;
                    let fy =
                        state.gamepad_look_ry * self.look_max_px_per_sec * dt + state.look_rem_y;
                    let ix = fx.trunc() as i32;
                    let iy = fy.trunc() as i32;
                    state.look_rem_x = fx - f64::from(ix);
                    state.look_rem_y = fy - f64::from(iy);
                    if ix != 0 || iy != 0 {
                        out.push(InputEvent::Move { dx: ix, dy: iy });
                    }
                    let scheduled = state.next_look_at.unwrap_or(now) + LOOK_TICK_INTERVAL;
                    state.next_look_at = Some(if scheduled <= now {
                        now + LOOK_TICK_INTERVAL
                    } else {
                        scheduled
                    });
                }
            }

            drop(state);
            if vigem_reset {
                self.virtual_gamepad.reset();
            } else if let Some(report) = vigem_report {
                self.virtual_gamepad.update(&report);
            }
            self.emit_events(out);
        }
    }
}

/// Separate brightness guard shared with detached WMI worker threads.
#[derive(Debug)]
struct BrightnessGuard {
    busy: Arc<AtomicBool>,
}

impl BrightnessGuard {
    fn new() -> Self {
        Self {
            busy: Arc::new(AtomicBool::new(false)),
        }
    }

    fn spawn(&self, delta: i32) {
        if self
            .busy
            .compare_exchange(false, true, Ordering::AcqRel, Ordering::Acquire)
            .is_err()
        {
            return;
        }
        let clamped = delta.clamp(-100, 100);
        let busy = Arc::clone(&self.busy);
        let spawned = thread::Builder::new()
            .name("flippad-brightness".into())
            .spawn(move || {
                platform::adjust_brightness(clamped);
                busy.store(false, Ordering::Release);
            });
        if spawned.is_err() {
            self.busy.store(false, Ordering::Release);
        }
    }
}

/// Thread-safe Win32 input controller with dry-run event recording.
#[derive(Debug)]
pub struct WinInputController {
    inner: Arc<ControllerInner>,
    brightness: Arc<BrightnessGuard>,
}

impl Default for WinInputController {
    fn default() -> Self {
        Self::new(InputConfig::default())
    }
}

impl Drop for WinInputController {
    fn drop(&mut self) {
        self.close();
    }
}

impl WinInputController {
    pub fn new(config: InputConfig) -> Self {
        let record_events = config.dry_run;
        Self::build(
            config,
            None,
            Arc::new(NoopVirtualGamepad),
            false,
            record_events,
        )
    }

    /// Creates a controller that records events (even when `dry_run` is `false`)
    /// without invoking live OS input/clipboard/power APIs.
    pub fn new_recording(config: InputConfig) -> Self {
        Self::build(config, None, Arc::new(NoopVirtualGamepad), true, true)
    }

    /// Creates a controller with an event observer callback and optional OS suppression
    /// (used for testing 250 Hz camera look ticks and dead-man watchdog behavior safely).
    pub fn new_with_callback(
        config: InputConfig,
        on_event: EventCallback,
        suppress_os: bool,
    ) -> Self {
        let record_events = config.dry_run || suppress_os;
        Self::build(
            config,
            Some(on_event),
            Arc::new(NoopVirtualGamepad),
            suppress_os,
            record_events,
        )
    }

    /// Creates a controller wired to a runtime-attached [`VirtualGamepad`] backend.
    pub fn new_with_virtual_gamepad(
        config: InputConfig,
        virtual_gamepad: Arc<dyn VirtualGamepad>,
        suppress_os: bool,
    ) -> Self {
        let record_events = config.dry_run || suppress_os;
        Self::build(config, None, virtual_gamepad, suppress_os, record_events)
    }

    /// Returns `true` only when a real ViGEmBus / virtual gamepad backend is currently attached.
    pub fn is_vigem_connected(&self) -> bool {
        self.inner.virtual_gamepad.is_connected()
    }

    /// Cumulative count of `SendInput` calls that failed or injected fewer events than requested
    /// (typically due to UIPI when the foreground window is elevated).
    pub fn send_input_failures(&self) -> u64 {
        platform::send_input_failures()
    }

    fn build(
        config: InputConfig,
        on_event: Option<EventCallback>,
        virtual_gamepad: Arc<dyn VirtualGamepad>,
        suppress_os: bool,
        record_events: bool,
    ) -> Self {
        let watchdog_ms = if config.gamepad_watchdog_ms == 0 {
            DEFAULT_WATCHDOG_MS
        } else {
            config.gamepad_watchdog_ms
        };
        let look_max_px_per_sec =
            if config.look_max_px_per_sec.is_finite() && config.look_max_px_per_sec > 0.0 {
                config.look_max_px_per_sec
            } else {
                DEFAULT_LOOK_MAX_PX_PER_SEC
            };

        let mut telemetry = TelemetryState::default();
        if !config.dry_run
            && !suppress_os
            && let Some((idle, kernel, user)) = platform::read_system_times()
        {
            telemetry.prev_idle = idle;
            telemetry.prev_kernel = kernel;
            telemetry.prev_user = user;
        }

        let inner = Arc::new(ControllerInner {
            config,
            watchdog_duration: Duration::from_millis(watchdog_ms),
            look_max_px_per_sec,
            suppress_os,
            record_events,
            on_event,
            virtual_gamepad,
            op_lock: Mutex::new(()),
            state: Mutex::new(InputState::default()),
            wake_cv: Condvar::new(),
            wake_event: platform::WakeEvent::new().map(Arc::new),
            events: Mutex::new(VecDeque::new()),
            telemetry: Mutex::new(telemetry),
            dry_clipboard: Mutex::new(String::new()),
            #[cfg(windows)]
            clipboard_os_lock: Mutex::new(()),
        });
        Self {
            inner,
            brightness: Arc::new(BrightnessGuard::new()),
        }
    }

    pub fn is_dry_run(&self) -> bool {
        self.inner.config.dry_run
    }

    pub fn has_held_inputs(&self) -> bool {
        let state = lock_unpoison(&self.inner.state);
        state.prev_mouse_buttons != 0
            || !state.held_keys.is_empty()
            || !state.held_kb_vks.is_empty()
            || !state.held_gamepad_vks.is_empty()
    }

    /// Returns whether the specified virtual key is currently held by the gamepad source.
    pub fn is_gamepad_vk_held(&self, vk: u16) -> bool {
        lock_unpoison(&self.inner.state)
            .held_gamepad_vks
            .contains_key(&vk)
    }

    /// Returns all virtual keys currently held by the gamepad source.
    pub fn held_gamepad_vks(&self) -> Vec<u16> {
        lock_unpoison(&self.inner.state)
            .held_gamepad_vks
            .keys()
            .copied()
            .collect()
    }

    /// Returns the current continuous right-stick look velocity `(rx, ry)`.
    pub fn gamepad_look_velocity(&self) -> (f64, f64) {
        let state = lock_unpoison(&self.inner.state);
        (state.gamepad_look_rx, state.gamepad_look_ry)
    }

    pub fn recorded_events(&self) -> Vec<InputEvent> {
        lock_unpoison(&self.inner.events).iter().cloned().collect()
    }

    pub fn clear_events(&self) {
        lock_unpoison(&self.inner.events).clear();
    }

    pub fn handle_mouse(&self, dx: f64, dy: f64, wheel: f64, pan: f64, btn: Option<u32>) {
        self.handle_mouse_for(DEFAULT_SESSION_ID, dx, dy, wheel, pan, btn);
    }

    pub fn handle_mouse_for(
        &self,
        session_id: SessionId,
        dx: f64,
        dy: f64,
        wheel: f64,
        pan: f64,
        btn: Option<u32>,
    ) {
        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::with_capacity(7);
        {
            let mut state = lock_unpoison(&self.inner.state);
            if state.closed {
                return;
            }
            let (wheel_i, pan_i) = {
                let (rw, rp) = state
                    .session_scroll_rem
                    .get(&session_id)
                    .copied()
                    .unwrap_or((0.0, 0.0));
                let fw = if wheel.is_finite() { wheel } else { 0.0 } + rw;
                let fp = if pan.is_finite() { pan } else { 0.0 } + rp;
                let iw = clamp_trunc_i32(fw, -MAX_WHEEL_STEPS, MAX_WHEEL_STEPS);
                let ip = clamp_trunc_i32(fp, -MAX_WHEEL_STEPS, MAX_WHEEL_STEPS);
                let next_rw = if fw.abs() > f64::from(MAX_WHEEL_STEPS) {
                    0.0
                } else {
                    fw - f64::from(iw)
                };
                let next_rp = if fp.abs() > f64::from(MAX_WHEEL_STEPS) {
                    0.0
                } else {
                    fp - f64::from(ip)
                };
                if next_rw == 0.0 && next_rp == 0.0 {
                    state.session_scroll_rem.remove(&session_id);
                } else {
                    state
                        .session_scroll_rem
                        .insert(session_id, (next_rw, next_rp));
                }
                (iw, ip)
            };
            let (dx_i, dy_i) = {
                let (rem_x, rem_y) = state
                    .session_mouse_rem
                    .get(&session_id)
                    .copied()
                    .unwrap_or((0.0, 0.0));
                let fx = if dx.is_finite() { dx } else { 0.0 } + rem_x;
                let fy = if dy.is_finite() { dy } else { 0.0 } + rem_y;
                let ix = clamp_trunc_i32(fx, -MAX_MOUSE_DELTA, MAX_MOUSE_DELTA);
                let iy = clamp_trunc_i32(fy, -MAX_MOUSE_DELTA, MAX_MOUSE_DELTA);
                let next_rem_x = if fx.abs() > f64::from(MAX_MOUSE_DELTA) {
                    0.0
                } else {
                    fx - f64::from(ix)
                };
                let next_rem_y = if fy.abs() > f64::from(MAX_MOUSE_DELTA) {
                    0.0
                } else {
                    fy - f64::from(iy)
                };
                if next_rem_x == 0.0 && next_rem_y == 0.0 {
                    state.session_mouse_rem.remove(&session_id);
                } else {
                    state
                        .session_mouse_rem
                        .insert(session_id, (next_rem_x, next_rem_y));
                }
                (ix, iy)
            };
            if let Some(b) = btn {
                let masked = b & 0x1F;
                if masked == 0 {
                    state.session_mouse_buttons.remove(&session_id);
                } else {
                    state.session_mouse_buttons.insert(session_id, masked);
                }
            }
            let next_btn = aggregate_mouse_buttons(&state.session_mouse_buttons);
            if dx_i != 0 || dy_i != 0 {
                out.push(InputEvent::Move { dx: dx_i, dy: dy_i });
            }
            if wheel_i != 0 {
                out.push(InputEvent::Wheel {
                    delta: wheel_i * WHEEL_DELTA,
                });
            }
            if pan_i != 0 {
                out.push(InputEvent::HWheel {
                    delta: pan_i * WHEEL_DELTA,
                });
            }
            let diff = diff_bitmask(state.prev_mouse_buttons, next_btn, &MOUSE_BUTTON_BITS);
            for b in diff.up {
                out.push(InputEvent::MouseBtn {
                    btn: b,
                    down: false,
                });
            }
            for b in diff.down {
                out.push(InputEvent::MouseBtn { btn: b, down: true });
            }
            state.prev_mouse_buttons = next_btn;
        }
        self.inner.emit_events(out);
    }

    pub fn handle_key(&self, mod_mask: u8, keys: &[u8]) {
        self.handle_key_for(DEFAULT_SESSION_ID, mod_mask, keys);
    }

    pub fn handle_key_for(&self, session_id: SessionId, mod_mask: u8, keys: &[u8]) {
        let filtered: Vec<u8> = keys
            .iter()
            .copied()
            .filter(|&k| crate::protocol::hid_to_vk(k).is_some())
            .take(6)
            .collect();

        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::new();
        {
            let mut state = lock_unpoison(&self.inner.state);
            if state.closed {
                return;
            }
            let (prev_mod, prev_keys) = state
                .session_kb_state
                .get(&session_id)
                .cloned()
                .unwrap_or_else(|| (0, Vec::new()));
            let diff = diff_keys(prev_mod, &prev_keys, mod_mask, &filtered);
            for k in diff.up {
                apply_key_locked(
                    &mut state,
                    k.vk,
                    false,
                    k.ext,
                    KeySource::Kb,
                    session_id,
                    &mut out,
                );
            }
            for k in diff.down {
                apply_key_locked(
                    &mut state,
                    k.vk,
                    true,
                    k.ext,
                    KeySource::Kb,
                    session_id,
                    &mut out,
                );
            }
            if mod_mask == 0 && filtered.is_empty() {
                state.session_kb_state.remove(&session_id);
            } else {
                state
                    .session_kb_state
                    .insert(session_id, (mod_mask, filtered));
            }
        }
        self.inner.emit_events(out);
    }

    pub fn handle_text(&self, s: &str) {
        if s.is_empty() {
            return;
        }
        let capped = truncate_utf16_no_split(s, MAX_TEXT_UTF16_UNITS);
        if capped.is_empty() {
            return;
        }
        let _op = lock_unpoison(&self.inner.op_lock);
        if lock_unpoison(&self.inner.state).closed {
            return;
        }
        self.inner.emit_event(InputEvent::Text {
            s: capped.to_owned(),
        });
    }

    pub fn handle_consumer(&self, id: u16) {
        if id == 0 {
            return;
        }
        let Some(action) = consumer_action(id) else {
            return;
        };

        let _op = lock_unpoison(&self.inner.op_lock);
        if lock_unpoison(&self.inner.state).closed {
            return;
        }
        match action {
            ConsumerAction::Vk { vk, ext } => {
                self.inner.emit_event(InputEvent::Key {
                    vk,
                    down: true,
                    ext,
                });
                self.inner.emit_event(InputEvent::Key {
                    vk,
                    down: false,
                    ext,
                });
            }
            ConsumerAction::BrightnessDelta(delta) => {
                let cmd = if delta >= 0 {
                    "bright_up"
                } else {
                    "bright_down"
                };
                self.emit_system_event(InputEvent::System {
                    cmd: String::from(cmd),
                });
                if self.inner.effective_os_enabled() {
                    self.brightness.spawn(delta);
                }
            }
            ConsumerAction::Sleep => {
                let mut out = Vec::new();
                {
                    let mut state = lock_unpoison(&self.inner.state);
                    release_all_locked(&mut state, &mut out);
                }
                self.inner.notify_wake();
                self.inner.emit_events(out);
                drop(_op);
                self.emit_system_event(InputEvent::System {
                    cmd: String::from("sleep"),
                });
                if self.inner.effective_os_enabled() {
                    platform::suspend_system();
                }
            }
        }
    }

    /// Emits a `System` event to observers/recorder without re-entering OS dispatch.
    fn emit_system_event(&self, event: InputEvent) {
        if let Some(cb) = &self.inner.on_event {
            cb(&event);
        }
        if self.inner.record_events {
            let mut events = lock_unpoison(&self.inner.events);
            events.push_back(event);
            while events.len() > MAX_RECORDED_EVENTS {
                events.pop_front();
            }
        }
    }

    pub fn handle_gamepad(&self, input: &GamepadInput) {
        self.handle_gamepad_with_motion_for(DEFAULT_SESSION_ID, input, 0, None);
    }

    pub fn handle_gamepad_for(&self, session_id: SessionId, input: &GamepadInput) {
        self.handle_gamepad_with_motion_for(session_id, input, 0, None);
    }

    /// Handles a gamepad snapshot with optional monotonic sample timestamp (`ts_us`) and
    /// normalized steering angular velocity (`vel_norm_per_sec`) for 250 Hz analog resampling.
    pub fn handle_gamepad_with_motion_for(
        &self,
        session_id: SessionId,
        input: &GamepadInput,
        _ts_us: u64,
        vel_norm_per_sec: Option<f64>,
    ) {
        if self.inner.config.gamepad_mode.eq_ignore_ascii_case("off") {
            return;
        }

        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::new();
        let mut should_wake = false;
        let mut immediate_vigem_report: Option<VirtualGamepadReport> = None;
        let vigem_connected = self.inner.virtual_gamepad.is_connected();
        {
            let mut state = lock_unpoison(&self.inner.state);
            if state.closed {
                return;
            }
            let now = Instant::now();
            let seq = input.seq;
            if seq > 0 {
                if let Some(&(last_seq, last_at)) = state.session_gamepad_seq.get(&session_id) {
                    let idle = now.duration_since(last_at);
                    let stale_window_expired = idle > GAMEPAD_SEQ_STALE_WINDOW;
                    let client_restarted = seq == 1 && idle > GAMEPAD_SEQ_RESET_IDLE_WINDOW;
                    if last_seq > 0 && !stale_window_expired && !client_restarted {
                        let diff = if seq > u64::from(u32::MAX) || last_seq > u64::from(u32::MAX) {
                            seq.wrapping_sub(last_seq) as i64
                        } else {
                            i64::from((seq as u32).wrapping_sub(last_seq as u32) as i32)
                        };
                        if diff <= 0 {
                            return;
                        }
                    }
                }
                state.session_gamepad_seq.insert(session_id, (seq, now));
            }
            if vigem_connected {
                // Keep exclusive ownership for the active ViGEm session until it releases or times out.
                if let Some(owner) = state.vigem_session
                    && owner != session_id
                    && state
                        .session_gamepad_last_at
                        .get(&owner)
                        .is_some_and(|last| {
                            now.duration_since(*last) <= self.inner.watchdog_duration
                        })
                {
                    return;
                }
                state.vigem_session = Some(session_id);
                state.last_gamepad_at = Some(now);
                state.session_gamepad_last_at.insert(session_id, now);
                state.last_gamepad_input = input.clone();
                state.steer_resampler.push(now, input.lx, vel_norm_per_sec);
                let steer_lx = if !input.lx.is_finite() || input.lx == 0.0 {
                    0.0
                } else {
                    state.steer_resampler.sample_with_delay(now, Duration::ZERO)
                };
                immediate_vigem_report = Some(encode_virtual_gamepad_report(input, steer_lx));
                if !self.inner.config.dry_run {
                    let nz = |v: f64| v.is_finite() && v != 0.0;
                    let any_active = nz(input.lx)
                        || nz(input.ly)
                        || nz(input.rx)
                        || nz(input.ry)
                        || nz(input.lt)
                        || nz(input.rt)
                        || nz(input.dx)
                        || nz(input.dy)
                        || input.btn != 0;
                    if any_active {
                        if state.next_vigem_at.is_none() {
                            state.next_vigem_at = Some(now + LOOK_TICK_INTERVAL);
                            should_wake = true;
                        }
                    } else {
                        state.next_vigem_at = None;
                        state.session_gamepad_last_at.remove(&session_id);
                    }
                    if state.next_watchdog_at.is_none() && state.has_gamepad_active() {
                        state.next_watchdog_at = Some(now + WATCHDOG_POLL_INTERVAL);
                        should_wake = true;
                    }
                    if should_wake || state.has_background_work() {
                        let _ = self.inner.ensure_worker_locked(&mut state);
                    }
                }
            } else {
                state.last_gamepad_at = Some(now);
                state.session_gamepad_last_at.insert(session_id, now);
                state.last_gamepad_input = input.clone();
                let prev_dir = state
                    .session_gamepad_stick_dir
                    .get(&session_id)
                    .copied()
                    .unwrap_or((0, 0));
                let (next, next_dir) = gamepad_to_keyboard_state_with_hysteresis(input, prev_dir);
                if next_dir == (0, 0) {
                    state.session_gamepad_stick_dir.remove(&session_id);
                } else {
                    state.session_gamepad_stick_dir.insert(session_id, next_dir);
                }
                let mut next_map: HashMap<u16, bool> = HashMap::with_capacity(next.keys.len());
                for k in &next.keys {
                    next_map.entry(k.vk).or_insert(k.ext);
                }

                let mut up_list: Vec<(u16, bool)> = state
                    .held_gamepad_vks
                    .iter()
                    .filter(|(vk, (_, sessions))| {
                        sessions.contains(&session_id) && !next_map.contains_key(vk)
                    })
                    .map(|(&vk, &(ext, _))| (vk, ext))
                    .collect();
                let mut down_list: Vec<(u16, bool)> = next_map
                    .iter()
                    .filter(|(vk, _)| {
                        !state
                            .held_gamepad_vks
                            .get(vk)
                            .is_some_and(|(_, sessions)| sessions.contains(&session_id))
                    })
                    .map(|(&vk, &ext)| (vk, ext))
                    .collect();

                // Release non-modifiers before modifiers; press modifiers before non-modifiers.
                up_list.sort_by_key(|&(vk, _)| (is_modifier_vk(vk), vk));
                down_list.sort_by_key(|&(vk, _)| (!is_modifier_vk(vk), vk));

                for (vk, ext) in up_list {
                    apply_key_locked(
                        &mut state,
                        vk,
                        false,
                        ext,
                        KeySource::Gamepad,
                        session_id,
                        &mut out,
                    );
                }
                for (vk, ext) in down_list {
                    apply_key_locked(
                        &mut state,
                        vk,
                        true,
                        ext,
                        KeySource::Gamepad,
                        session_id,
                        &mut out,
                    );
                }

                if self.inner.config.dry_run {
                    if next.look_dx != 0 || next.look_dy != 0 {
                        out.push(InputEvent::Move {
                            dx: next.look_dx,
                            dy: next.look_dy,
                        });
                    }
                } else if next.smooth_rx != 0.0 || next.smooth_ry != 0.0 {
                    let was_idle = state.next_look_at.is_none();
                    state.active_look_session = Some(session_id);
                    state.gamepad_look_rx = next.smooth_rx;
                    state.gamepad_look_ry = next.smooth_ry;
                    if was_idle {
                        state.look_last_tick = Some(now);
                        state.next_look_at = Some(now + LOOK_TICK_INTERVAL);
                        should_wake = true;
                    }
                } else if state.active_look_session.is_none_or(|s| s == session_id) {
                    state.stop_look_locked();
                }

                let session_still_holding_gp = state
                    .held_gamepad_vks
                    .values()
                    .any(|(_, sessions)| sessions.contains(&session_id))
                    || state.active_look_session == Some(session_id);
                if !session_still_holding_gp {
                    state.session_gamepad_last_at.remove(&session_id);
                }
                if !self.inner.config.dry_run && state.has_gamepad_active() {
                    if state.next_watchdog_at.is_none() {
                        state.next_watchdog_at = Some(now + WATCHDOG_POLL_INTERVAL);
                        should_wake = true;
                    }
                } else {
                    state.next_watchdog_at = None;
                }

                if (should_wake || state.has_background_work())
                    && !self.inner.ensure_worker_locked(&mut state)
                {
                    state.next_look_at = None;
                    state.next_watchdog_at = None;
                    should_wake = false;
                }
            }
        }
        if let Some(report) = immediate_vigem_report {
            self.inner.virtual_gamepad.update(&report);
        }
        if should_wake {
            self.inner.notify_wake();
        }
        self.inner.emit_events(out);
    }

    /// Stops continuous camera look and releases only gamepad-held keys.
    pub fn release_gamepad_only(&self) {
        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::new();
        let reset_vigem = self.inner.virtual_gamepad.is_connected();
        {
            let mut state = lock_unpoison(&self.inner.state);
            release_gamepad_locked(&mut state, &mut out);
        }
        if reset_vigem {
            self.inner.virtual_gamepad.reset();
        }
        self.inner.notify_wake();
        self.inner.emit_events(out);
    }

    pub fn handle_system(&self, cmd: &str) {
        let normalized = cmd.to_ascii_lowercase();
        match normalized.as_str() {
            "lock" => {
                let op = lock_unpoison(&self.inner.op_lock);
                let mut out = Vec::new();
                {
                    let mut state = lock_unpoison(&self.inner.state);
                    if state.closed {
                        return;
                    }
                    release_all_locked(&mut state, &mut out);
                }
                self.inner.notify_wake();
                self.inner.emit_events(out);
                drop(op);
                self.emit_system_event(InputEvent::System {
                    cmd: String::from("lock"),
                });
                if self.inner.effective_os_enabled() {
                    platform::lock_workstation();
                }
            }
            "sleep" => {
                let op = lock_unpoison(&self.inner.op_lock);
                let mut out = Vec::new();
                {
                    let mut state = lock_unpoison(&self.inner.state);
                    if state.closed {
                        return;
                    }
                    release_all_locked(&mut state, &mut out);
                }
                self.inner.notify_wake();
                self.inner.emit_events(out);
                drop(op);
                self.emit_system_event(InputEvent::System {
                    cmd: String::from("sleep"),
                });
                if self.inner.effective_os_enabled() {
                    platform::suspend_system();
                }
            }
            "desktop" => self.tap_chord(&DESKTOP_CHORD, DEFAULT_CHORD_HOLD_MS),
            "taskmgr" => self.tap_chord(&TASKMGR_CHORD, DEFAULT_CHORD_HOLD_MS),
            "alttab" => self.tap_chord(&ALTTAB_CHORD, DEFAULT_CHORD_HOLD_MS),
            "screenshot" => self.tap_chord(&SCREENSHOT_CHORD, DEFAULT_CHORD_HOLD_MS),
            "vol_up" => self.handle_consumer(0x00E9),
            "vol_down" => self.handle_consumer(0x00EA),
            "mute" => self.handle_consumer(0x00E2),
            "bright_up" => self.handle_consumer(0x006F),
            "bright_down" => self.handle_consumer(0x0070),
            _ => {}
        }
    }

    fn tap_chord(&self, keys: &[(u16, bool)], hold_ms: u64) {
        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::with_capacity(keys.len() * 2);
        let mut should_wake = false;
        {
            let mut state = lock_unpoison(&self.inner.state);
            if state.closed {
                return;
            }
            for &(vk, ext) in keys {
                state.held_keys.entry(vk).or_insert_with(|| {
                    out.push(InputEvent::Key {
                        vk,
                        down: true,
                        ext,
                    });
                    HeldKey {
                        vk,
                        ext,
                        source: KeySource::Chord,
                    }
                });
            }
            let worker_ok = if self.inner.config.dry_run || hold_ms == 0 {
                false
            } else {
                self.inner.ensure_worker_locked(&mut state)
            };
            if !worker_ok {
                for &(vk, ext) in keys.iter().rev() {
                    if !state.held_kb_vks.contains_key(&vk)
                        && !state.held_gamepad_vks.contains_key(&vk)
                        && !state.held_chord_vks.contains_key(&vk)
                        && let Some(removed) = state.held_keys.remove(&vk)
                    {
                        out.push(InputEvent::Key {
                            vk,
                            down: false,
                            ext: removed.ext || ext,
                        });
                    }
                }
            } else {
                for &(vk, ext) in keys {
                    let entry = state.held_chord_vks.entry(vk).or_insert((ext, 0));
                    entry.1 = entry.1.saturating_add(1);
                }
                let generation = state.chord_gen;
                state.pending_chords.push(PendingChord {
                    generation,
                    release_at: Instant::now() + Duration::from_millis(hold_ms),
                    keys: keys.to_vec(),
                });
                should_wake = true;
            }
        }
        if should_wake {
            self.inner.notify_wake();
        }
        self.inner.emit_events(out);
    }

    pub fn get_clipboard(&self) -> String {
        if !self.inner.effective_os_enabled() {
            let text = lock_unpoison(&self.inner.dry_clipboard);
            return truncate_utf16_no_split(&text, MAX_CLIPBOARD_UTF16_UNITS).to_owned();
        }
        #[cfg(windows)]
        {
            let _clip = lock_unpoison(&self.inner.clipboard_os_lock);
            platform::get_clipboard()
        }
        #[cfg(not(windows))]
        {
            String::new()
        }
    }

    pub fn set_clipboard(&self, text: &str) -> bool {
        let safe = truncate_utf16_no_split(text, MAX_CLIPBOARD_UTF16_UNITS);
        if !self.inner.effective_os_enabled() {
            *lock_unpoison(&self.inner.dry_clipboard) = safe.to_owned();
            return true;
        }
        #[cfg(windows)]
        {
            let _clip = lock_unpoison(&self.inner.clipboard_os_lock);
            platform::set_clipboard(safe)
        }
        #[cfg(not(windows))]
        {
            let _ = safe;
            false
        }
    }

    pub fn request_telemetry(&self) -> TelemetrySnapshot {
        let ts = now_epoch_ms();
        if !self.inner.effective_os_enabled() {
            let snap = TelemetrySnapshot {
                cpu: 12,
                ram: 42,
                bat: 100,
                ac: true,
                app: String::from("dry-run"),
                title: String::from("FlipPad Dry-Run"),
                elevated: false,
                ts,
            };
            lock_unpoison(&self.inner.telemetry).last_telemetry = Some(snap.clone());
            return snap;
        }

        let mut tel = lock_unpoison(&self.inner.telemetry);
        let cpu = match platform::read_system_times() {
            Some((idle, kernel, user)) => {
                if tel.prev_kernel == 0 && tel.prev_user == 0 {
                    tel.prev_idle = idle;
                    tel.prev_kernel = kernel;
                    tel.prev_user = user;
                    0
                } else {
                    let d_idle = idle.saturating_sub(tel.prev_idle);
                    let d_kernel = kernel.saturating_sub(tel.prev_kernel);
                    let d_user = user.saturating_sub(tel.prev_user);
                    tel.prev_idle = idle;
                    tel.prev_kernel = kernel;
                    tel.prev_user = user;
                    let total = d_kernel.saturating_add(d_user);
                    if total == 0 || d_idle >= total {
                        0
                    } else {
                        let busy = (total - d_idle) as f64 / total as f64;
                        (busy * 100.0).round().clamp(0.0, 100.0) as i32
                    }
                }
            }
            None => -1,
        };
        let ram = platform::read_ram_percent();
        let (bat, ac) = platform::read_battery_status();
        let (app, title, elevated) = platform::read_foreground_info();

        let snap = TelemetrySnapshot {
            cpu,
            ram,
            bat,
            ac,
            app,
            title,
            elevated,
            ts,
        };
        tel.last_telemetry = Some(snap.clone());
        snap
    }

    /// Releases only the mouse buttons, keyboard keys, and gamepad inputs held by `session_id`.
    pub fn release_session(&self, session_id: SessionId) {
        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::new();
        let reset_vigem = {
            let mut state = lock_unpoison(&self.inner.state);
            let had_vigem = state.vigem_session == Some(session_id);
            release_session_locked(&mut state, session_id, &mut out);
            had_vigem && self.inner.virtual_gamepad.is_connected()
        };
        if reset_vigem {
            self.inner.virtual_gamepad.reset();
        }
        self.inner.notify_wake();
        self.inner.emit_events(out);
    }

    pub fn release_all(&self) {
        let _op = lock_unpoison(&self.inner.op_lock);
        let mut out = Vec::new();
        let reset_vigem = self.inner.virtual_gamepad.is_connected();
        {
            let mut state = lock_unpoison(&self.inner.state);
            release_all_locked(&mut state, &mut out);
        }
        if reset_vigem {
            self.inner.virtual_gamepad.reset();
        }
        self.inner.notify_wake();
        self.inner.emit_events(out);
    }

    pub fn close(&self) {
        let handle = {
            let _op = lock_unpoison(&self.inner.op_lock);
            let mut out = Vec::new();
            let reset_vigem = self.inner.virtual_gamepad.is_connected();
            let handle = {
                let mut state = lock_unpoison(&self.inner.state);
                if state.closed {
                    return;
                }
                release_all_locked(&mut state, &mut out);
                state.closed = true;
                state.worker_handle.take()
            };
            if reset_vigem {
                self.inner.virtual_gamepad.reset();
            }
            self.inner.notify_wake();
            self.inner.emit_events(out);
            handle
        };

        if let Some(join_handle) = handle
            && thread::current().id() != join_handle.thread().id()
        {
            let _ = join_handle.join();
        }
    }
}

/// Formats an [`InputEvent`] using the compact legacy bridge line format.
pub fn format_bridge_command(event: &InputEvent) -> String {
    match event {
        InputEvent::Move { dx, dy } => format!("M {dx} {dy}"),
        InputEvent::Key { vk, down, ext } => {
            format!("K {vk} {} {}", u8::from(*down), u8::from(*ext))
        }
        InputEvent::MouseBtn { btn, down } => format!("B {btn} {}", u8::from(*down)),
        InputEvent::Wheel { delta } => format!("W {delta}"),
        InputEvent::HWheel { delta } => format!("H {delta}"),
        InputEvent::Text { s } => serde_json::json!({ "op": "text", "s": s }).to_string(),
        InputEvent::System { cmd } => serde_json::json!({ "op": "system", "cmd": cmd }).to_string(),
    }
}

/// Requests Per-Monitor V2 DPI awareness on Windows (no-op elsewhere).
pub fn init_dpi_awareness() {
    platform::init_dpi_awareness();
}

fn lock_unpoison<T>(mutex: &Mutex<T>) -> MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

fn clamp_trunc_i32(v: f64, min: i32, max: i32) -> i32 {
    if !v.is_finite() || v == 0.0 {
        return 0;
    }
    let t = v.trunc();
    if t < f64::from(min) {
        min
    } else if t > f64::from(max) {
        max
    } else {
        t as i32
    }
}

/// Truncates `s` to at most `max_units` UTF-16 code units without splitting a surrogate pair.
fn truncate_utf16_no_split(s: &str, max_units: usize) -> &str {
    let mut units = 0usize;
    let mut end = 0usize;
    for ch in s.chars() {
        let len16 = ch.len_utf16();
        if units + len16 > max_units {
            break;
        }
        units += len16;
        end += ch.len_utf8();
    }
    &s[..end]
}

fn now_epoch_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis() as u64)
        .unwrap_or(0)
}

fn aggregate_mouse_buttons(map: &HashMap<SessionId, u32>) -> u32 {
    map.values().fold(0u32, |acc, &mask| acc | (mask & 0x1F))
}

fn apply_key_locked(
    state: &mut InputState,
    vk: u16,
    down: bool,
    ext: bool,
    source: KeySource,
    session_id: SessionId,
    out: &mut Vec<InputEvent>,
) {
    match source {
        KeySource::Kb => {
            if down {
                let entry = state
                    .held_kb_vks
                    .entry(vk)
                    .or_insert_with(|| (ext, HashSet::new()));
                entry.0 = ext;
                entry.1.insert(session_id);
            } else if let Some((_, sessions)) = state.held_kb_vks.get_mut(&vk) {
                sessions.remove(&session_id);
                if sessions.is_empty() {
                    state.held_kb_vks.remove(&vk);
                }
            }
        }
        KeySource::Gamepad => {
            if down {
                let entry = state
                    .held_gamepad_vks
                    .entry(vk)
                    .or_insert_with(|| (ext, HashSet::new()));
                entry.0 = ext;
                entry.1.insert(session_id);
            } else if let Some((_, sessions)) = state.held_gamepad_vks.get_mut(&vk) {
                sessions.remove(&session_id);
                if sessions.is_empty() {
                    state.held_gamepad_vks.remove(&vk);
                }
            }
        }
        KeySource::Chord => {}
    }

    if down {
        if state.held_keys.contains_key(&vk) {
            return;
        }
        state.held_keys.insert(vk, HeldKey { vk, ext, source });
        out.push(InputEvent::Key {
            vk,
            down: true,
            ext,
        });
    } else {
        let still_held = state.held_kb_vks.contains_key(&vk)
            || state.held_gamepad_vks.contains_key(&vk)
            || state.held_chord_vks.contains_key(&vk);
        if still_held {
            return;
        }
        if let Some(removed) = state.held_keys.remove(&vk) {
            out.push(InputEvent::Key {
                vk,
                down: false,
                ext: removed.ext,
            });
        }
    }
}

fn release_session_locked(
    state: &mut InputState,
    session_id: SessionId,
    out: &mut Vec<InputEvent>,
) {
    if state.session_mouse_buttons.remove(&session_id).is_some() {
        let next_btn = aggregate_mouse_buttons(&state.session_mouse_buttons);
        let diff = diff_bitmask(state.prev_mouse_buttons, next_btn, &MOUSE_BUTTON_BITS);
        for b in diff.up {
            out.push(InputEvent::MouseBtn {
                btn: b,
                down: false,
            });
        }
        state.prev_mouse_buttons = next_btn;
    }

    state.session_kb_state.remove(&session_id);
    let mut kb_ups: Vec<(u16, bool)> = state
        .held_kb_vks
        .iter()
        .filter(|(_, (_, sessions))| sessions.contains(&session_id))
        .map(|(&vk, &(ext, _))| (vk, ext))
        .collect();
    kb_ups.sort_by_key(|&(vk, _)| (is_modifier_vk(vk), vk));
    for (vk, ext) in kb_ups {
        apply_key_locked(state, vk, false, ext, KeySource::Kb, session_id, out);
    }

    state.session_mouse_rem.remove(&session_id);
    state.session_scroll_rem.remove(&session_id);
    release_session_gamepad_locked(state, session_id, out);
}

fn release_session_gamepad_locked(
    state: &mut InputState,
    session_id: SessionId,
    out: &mut Vec<InputEvent>,
) {
    state.session_gamepad_last_at.remove(&session_id);
    state.session_gamepad_seq.remove(&session_id);
    state.session_gamepad_stick_dir.remove(&session_id);
    let mut gp_ups: Vec<(u16, bool)> = state
        .held_gamepad_vks
        .iter()
        .filter(|(_, (_, sessions))| sessions.contains(&session_id))
        .map(|(&vk, &(ext, _))| (vk, ext))
        .collect();
    gp_ups.sort_by_key(|&(vk, _)| (is_modifier_vk(vk), vk));
    for (vk, ext) in gp_ups {
        apply_key_locked(state, vk, false, ext, KeySource::Gamepad, session_id, out);
    }

    if state.active_look_session == Some(session_id) {
        state.stop_look_locked();
    }
    if state.vigem_session == Some(session_id) {
        state.vigem_session = None;
        state.next_vigem_at = None;
        state.steer_resampler.reset();
        state.last_gamepad_input = GamepadInput::default();
    }
    if !state.has_gamepad_active() {
        state.next_watchdog_at = None;
    }
}

fn release_gamepad_locked(state: &mut InputState, out: &mut Vec<InputEvent>) {
    state.stop_look_locked();
    state.next_watchdog_at = None;
    state.next_vigem_at = None;
    state.vigem_session = None;
    state.session_gamepad_last_at.clear();
    state.steer_resampler.reset();
    state.last_gamepad_input = GamepadInput::default();
    state.session_gamepad_seq.clear();
    state.session_gamepad_stick_dir.clear();

    if !state.held_gamepad_vks.is_empty() {
        let mut up_list: Vec<(u16, bool)> = state
            .held_gamepad_vks
            .drain()
            .map(|(vk, (ext, _))| (vk, ext))
            .collect();
        up_list.sort_by_key(|&(vk, _)| (is_modifier_vk(vk), vk));
        for (vk, _) in up_list {
            if !state.held_kb_vks.contains_key(&vk)
                && !state.held_chord_vks.contains_key(&vk)
                && let Some(removed) = state.held_keys.remove(&vk)
            {
                out.push(InputEvent::Key {
                    vk,
                    down: false,
                    ext: removed.ext,
                });
            }
        }
    }
}

fn release_all_locked(state: &mut InputState, out: &mut Vec<InputEvent>) {
    state.stop_look_locked();
    state.session_mouse_rem.clear();
    state.session_scroll_rem.clear();
    state.next_watchdog_at = None;
    state.next_vigem_at = None;
    state.vigem_session = None;
    state.session_gamepad_last_at.clear();
    state.steer_resampler.reset();
    state.last_gamepad_input = GamepadInput::default();
    state.pending_chords.clear();
    state.held_chord_vks.clear();
    state.chord_gen = state.chord_gen.wrapping_add(1);
    state.session_gamepad_seq.clear();
    state.session_gamepad_stick_dir.clear();

    if state.prev_mouse_buttons != 0 {
        for bit in MOUSE_BUTTON_BITS {
            if (state.prev_mouse_buttons & bit) != 0 {
                out.push(InputEvent::MouseBtn {
                    btn: bit,
                    down: false,
                });
            }
        }
        state.prev_mouse_buttons = 0;
    }
    state.session_mouse_buttons.clear();

    if !state.held_keys.is_empty() {
        let mut keys: Vec<HeldKey> = state.held_keys.values().copied().collect();
        keys.sort_by_key(|k| (is_modifier_vk(k.vk), k.vk));
        for k in keys {
            out.push(InputEvent::Key {
                vk: k.vk,
                down: false,
                ext: k.ext,
            });
        }
        state.held_keys.clear();
    }

    state.held_gamepad_vks.clear();
    state.held_kb_vks.clear();
    state.session_kb_state.clear();
}

#[cfg(windows)]
mod platform {
    use std::ffi::c_void;
    use std::mem::size_of;
    use std::os::windows::process::CommandExt;
    use std::process::{Command, Stdio};
    use std::ptr;
    use std::sync::atomic::{AtomicU64, Ordering};
    use std::thread;
    use std::time::{Duration, Instant};

    use windows_sys::Win32::Foundation::{
        CloseHandle, FALSE, FILETIME, GetLastError, GlobalFree, HANDLE, HGLOBAL,
    };

    const ERROR_ACCESS_DENIED_CODE: u32 = 5;
    const BRIGHTNESS_CMD_TIMEOUT: Duration = Duration::from_secs(5);
    const SEND_INPUT_CHUNK_SIZE: usize = 128;
    static SEND_INPUT_FAILURES: AtomicU64 = AtomicU64::new(0);
    static LAST_SEND_INPUT_LOG_MS: AtomicU64 = AtomicU64::new(0);

    pub(crate) fn send_input_failures() -> u64 {
        SEND_INPUT_FAILURES.load(Ordering::Relaxed)
    }
    use windows_sys::Win32::Security::{
        GetTokenInformation, TOKEN_ELEVATION, TOKEN_QUERY, TokenElevation,
    };
    use windows_sys::Win32::System::DataExchange::{
        CloseClipboard, EmptyClipboard, GetClipboardData, OpenClipboard, SetClipboardData,
    };
    use windows_sys::Win32::System::Memory::{
        GMEM_MOVEABLE, GlobalAlloc, GlobalLock, GlobalSize, GlobalUnlock,
    };
    use windows_sys::Win32::System::Power::{
        GetSystemPowerStatus, SYSTEM_POWER_STATUS, SetSuspendState,
    };
    use windows_sys::Win32::System::Shutdown::LockWorkStation;
    use windows_sys::Win32::System::SystemInformation::{GlobalMemoryStatusEx, MEMORYSTATUSEX};
    use windows_sys::Win32::System::Threading::{
        CREATE_NO_WINDOW, CREATE_WAITABLE_TIMER_HIGH_RESOLUTION, CreateEventW,
        CreateWaitableTimerExW, GetSystemTimes, INFINITE, OpenProcess, OpenProcessToken,
        PROCESS_NAME_WIN32, PROCESS_QUERY_LIMITED_INFORMATION, QueryFullProcessImageNameW,
        SetEvent, SetWaitableTimerEx, TIMER_ALL_ACCESS, WaitForMultipleObjects,
    };
    use windows_sys::Win32::UI::HiDpi::{
        DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2, SetProcessDpiAwarenessContext,
    };
    use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
        INPUT, INPUT_0, INPUT_KEYBOARD, INPUT_MOUSE, KEYBDINPUT, KEYEVENTF_EXTENDEDKEY,
        KEYEVENTF_KEYUP, KEYEVENTF_SCANCODE, KEYEVENTF_UNICODE, MAPVK_VK_TO_VSC,
        MOUSEEVENTF_HWHEEL, MOUSEEVENTF_LEFTDOWN, MOUSEEVENTF_LEFTUP, MOUSEEVENTF_MIDDLEDOWN,
        MOUSEEVENTF_MIDDLEUP, MOUSEEVENTF_MOVE, MOUSEEVENTF_RIGHTDOWN, MOUSEEVENTF_RIGHTUP,
        MOUSEEVENTF_WHEEL, MOUSEEVENTF_XDOWN, MOUSEEVENTF_XUP, MOUSEINPUT, MapVirtualKeyW,
        SendInput,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        GetForegroundWindow, GetWindowTextW, GetWindowThreadProcessId, SetProcessDPIAware,
        XBUTTON1, XBUTTON2,
    };

    use super::{InputEvent, MAX_CLIPBOARD_UTF16_UNITS, truncate_utf16_no_split};

    pub(crate) struct WakeEvent(HANDLE);

    // SAFETY: Win32 auto-reset event kernel handles are thread-safe for `SetEvent` and waits;
    // `WakeEvent` owns the handle exclusively and closes it once in `Drop`.
    unsafe impl Send for WakeEvent {}
    // SAFETY: See `Send` impl; Win32 event signaling/waiting is thread-safe.
    unsafe impl Sync for WakeEvent {}

    impl WakeEvent {
        pub(crate) fn new() -> Option<Self> {
            // SAFETY: Creates an unnamed auto-reset, initially non-signaled event handle; null is
            // checked and mapped to `None`.
            let h = unsafe { CreateEventW(ptr::null(), FALSE, FALSE, ptr::null()) };
            if h.is_null() { None } else { Some(Self(h)) }
        }

        pub(crate) fn signal(&self) {
            // SAFETY: `self.0` is a valid owned event handle for the lifetime of `self`.
            unsafe {
                SetEvent(self.0);
            }
        }

        pub(crate) fn wait_timeout(&self, timeout: Option<Duration>) {
            let ms = match timeout {
                None => INFINITE,
                Some(d) => d.as_millis().min(u128::from(u32::MAX - 1)) as u32,
            };
            let handles = [self.0];
            // SAFETY: `handles` holds 1 valid live event handle for the duration of the wait.
            unsafe {
                WaitForMultipleObjects(1, handles.as_ptr(), FALSE, ms);
            }
        }
    }

    impl Drop for WakeEvent {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `WakeEvent` exclusively owns this non-null Win32 event handle.
                unsafe {
                    CloseHandle(self.0);
                }
            }
        }
    }

    pub(crate) struct HighResTimer(HANDLE);

    // SAFETY: Win32 waitable timer handles may be moved to and waited on by the worker thread;
    // `HighResTimer` owns the handle exclusively and closes it once in `Drop`.
    unsafe impl Send for HighResTimer {}

    impl HighResTimer {
        pub(crate) fn new() -> Option<Self> {
            // SAFETY: Requests a Windows 10 1803+ high-resolution auto-reset waitable timer; null
            // falls back cleanly to `Condvar::wait_timeout`.
            let h = unsafe {
                CreateWaitableTimerExW(
                    ptr::null(),
                    ptr::null(),
                    CREATE_WAITABLE_TIMER_HIGH_RESOLUTION,
                    TIMER_ALL_ACCESS,
                )
            };
            if h.is_null() { None } else { Some(Self(h)) }
        }

        pub(crate) fn wait_or_wake(&self, wake: &WakeEvent, duration: Duration) {
            let ticks_100ns = (duration.as_nanos() / 100).clamp(1, i64::MAX as u128) as i64;
            let due_time = -ticks_100ns;
            // SAFETY: `self.0` is a valid owned timer handle and `due_time` points to a valid
            // stack `i64` relative interval in negative 100ns units.
            let armed = unsafe {
                SetWaitableTimerEx(self.0, &due_time, 0, None, ptr::null(), ptr::null(), 0)
            };
            if armed == 0 {
                wake.wait_timeout(Some(duration));
                return;
            }
            let handles = [wake.0, self.0];
            // SAFETY: `handles` references 2 live owned Win32 kernel handles (`wake` and `self`)
            // for the synchronous duration of `WaitForMultipleObjects`.
            unsafe {
                WaitForMultipleObjects(2, handles.as_ptr(), FALSE, INFINITE);
            }
        }
    }

    impl Drop for HighResTimer {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `HighResTimer` exclusively owns this non-null Win32 timer handle.
                unsafe {
                    CloseHandle(self.0);
                }
            }
        }
    }

    /// `Win32::System::Ole::CF_UNICODETEXT` (= 13) kept local to avoid an extra crate feature.
    const CF_UNICODETEXT: u32 = 13;

    struct HandleGuard(HANDLE);

    impl Drop for HandleGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `HandleGuard` exclusively owns a valid non-null Win32 kernel handle
                // obtained from `OpenProcess` or `OpenProcessToken`.
                unsafe {
                    CloseHandle(self.0);
                }
            }
        }
    }

    struct ClipboardGuard;

    impl ClipboardGuard {
        fn open() -> Option<Self> {
            // SAFETY: Passing a null owner HWND associates the clipboard with the current task
            // for the brief scope of this guard, which closes it in `Drop`.
            let ok = unsafe { OpenClipboard(ptr::null_mut()) };
            if ok != 0 { Some(Self) } else { None }
        }
    }

    impl Drop for ClipboardGuard {
        fn drop(&mut self) {
            // SAFETY: `ClipboardGuard` is only constructed after a successful `OpenClipboard`.
            unsafe {
                CloseClipboard();
            }
        }
    }

    struct GlobalAllocGuard {
        hmem: HGLOBAL,
        owned: bool,
    }

    impl GlobalAllocGuard {
        fn new(bytes: usize) -> Option<Self> {
            // SAFETY: `GlobalAlloc` with `GMEM_MOVEABLE` allocates `bytes` movable heap bytes;
            // null return is handled safely by returning `None`.
            let hmem = unsafe { GlobalAlloc(GMEM_MOVEABLE, bytes) };
            if hmem.is_null() {
                None
            } else {
                Some(Self { hmem, owned: true })
            }
        }

        fn disarm(&mut self) {
            self.owned = false;
        }
    }

    impl Drop for GlobalAllocGuard {
        fn drop(&mut self) {
            if self.owned && !self.hmem.is_null() {
                // SAFETY: `self.hmem` was returned by `GlobalAlloc` and ownership was not
                // transferred to the OS via `SetClipboardData`.
                unsafe {
                    GlobalFree(self.hmem);
                }
            }
        }
    }

    struct GlobalLockGuard {
        hmem: HGLOBAL,
        ptr: *mut c_void,
    }

    impl GlobalLockGuard {
        fn lock(hmem: HGLOBAL) -> Option<Self> {
            if hmem.is_null() {
                return None;
            }
            // SAFETY: `hmem` is a valid non-null `HGLOBAL` from `GlobalAlloc` or
            // `GetClipboardData`; paired with `GlobalUnlock` in `Drop`.
            let ptr = unsafe { GlobalLock(hmem) };
            if ptr.is_null() {
                None
            } else {
                Some(Self { hmem, ptr })
            }
        }
    }

    impl Drop for GlobalLockGuard {
        fn drop(&mut self) {
            // SAFETY: `GlobalLockGuard` is only constructed after a successful `GlobalLock`.
            unsafe {
                GlobalUnlock(self.hmem);
            }
        }
    }

    fn send_inputs(inputs: &[INPUT]) {
        if inputs.is_empty() {
            return;
        }
        let Ok(cb_size) = i32::try_from(size_of::<INPUT>()) else {
            return;
        };
        for chunk in inputs.chunks(SEND_INPUT_CHUNK_SIZE) {
            let Ok(count) = u32::try_from(chunk.len()) else {
                return;
            };
            // SAFETY: `chunk.as_ptr()` points to `count` initialized `INPUT` structs valid for the
            // synchronous duration of `SendInput`, and `cb_size == size_of::<INPUT>()`.
            let sent = unsafe { SendInput(count, chunk.as_ptr(), cb_size) };
            if sent < count {
                let total = SEND_INPUT_FAILURES.fetch_add(1, Ordering::Relaxed) + 1;
                let now = super::now_epoch_ms();
                let prev = LAST_SEND_INPUT_LOG_MS.load(Ordering::Relaxed);
                if now.saturating_sub(prev) >= 2000
                    && LAST_SEND_INPUT_LOG_MS
                        .compare_exchange(prev, now, Ordering::AcqRel, Ordering::Relaxed)
                        .is_ok()
                {
                    // SAFETY: `GetLastError` reads the calling thread's last-error code.
                    let err = unsafe { GetLastError() };
                    eprintln!(
                        "[input] SendInput injected {sent}/{count} (err={err}, total_failures={total}; UIPI may be blocking an elevated window)"
                    );
                }
            }
        }
    }

    pub(crate) fn dispatch_batch(events: &[InputEvent]) {
        let mut batch: Vec<INPUT> = Vec::with_capacity(events.len());
        let mut cached_enter_scan: Option<u16> = None;

        for event in events {
            match event {
                InputEvent::Move { dx, dy } => {
                    if *dx != 0 || *dy != 0 {
                        batch.push(INPUT {
                            r#type: INPUT_MOUSE,
                            Anonymous: INPUT_0 {
                                mi: MOUSEINPUT {
                                    dx: *dx,
                                    dy: *dy,
                                    mouseData: 0,
                                    dwFlags: MOUSEEVENTF_MOVE,
                                    time: 0,
                                    dwExtraInfo: 0,
                                },
                            },
                        });
                    }
                }
                InputEvent::Wheel { delta } => {
                    if *delta != 0 {
                        batch.push(INPUT {
                            r#type: INPUT_MOUSE,
                            Anonymous: INPUT_0 {
                                mi: MOUSEINPUT {
                                    dx: 0,
                                    dy: 0,
                                    mouseData: *delta as u32,
                                    dwFlags: MOUSEEVENTF_WHEEL,
                                    time: 0,
                                    dwExtraInfo: 0,
                                },
                            },
                        });
                    }
                }
                InputEvent::HWheel { delta } => {
                    if *delta != 0 {
                        batch.push(INPUT {
                            r#type: INPUT_MOUSE,
                            Anonymous: INPUT_0 {
                                mi: MOUSEINPUT {
                                    dx: 0,
                                    dy: 0,
                                    mouseData: *delta as u32,
                                    dwFlags: MOUSEEVENTF_HWHEEL,
                                    time: 0,
                                    dwExtraInfo: 0,
                                },
                            },
                        });
                    }
                }
                InputEvent::MouseBtn { btn, down } => {
                    let flags_opt = match *btn {
                        1 => Some((
                            if *down {
                                MOUSEEVENTF_LEFTDOWN
                            } else {
                                MOUSEEVENTF_LEFTUP
                            },
                            0u32,
                        )),
                        2 => Some((
                            if *down {
                                MOUSEEVENTF_RIGHTDOWN
                            } else {
                                MOUSEEVENTF_RIGHTUP
                            },
                            0u32,
                        )),
                        4 => Some((
                            if *down {
                                MOUSEEVENTF_MIDDLEDOWN
                            } else {
                                MOUSEEVENTF_MIDDLEUP
                            },
                            0u32,
                        )),
                        8 => Some((
                            if *down {
                                MOUSEEVENTF_XDOWN
                            } else {
                                MOUSEEVENTF_XUP
                            },
                            u32::from(XBUTTON1),
                        )),
                        16 => Some((
                            if *down {
                                MOUSEEVENTF_XDOWN
                            } else {
                                MOUSEEVENTF_XUP
                            },
                            u32::from(XBUTTON2),
                        )),
                        _ => None,
                    };
                    if let Some((dw_flags, mouse_data)) = flags_opt {
                        batch.push(INPUT {
                            r#type: INPUT_MOUSE,
                            Anonymous: INPUT_0 {
                                mi: MOUSEINPUT {
                                    dx: 0,
                                    dy: 0,
                                    mouseData: mouse_data,
                                    dwFlags: dw_flags,
                                    time: 0,
                                    dwExtraInfo: 0,
                                },
                            },
                        });
                    }
                }
                InputEvent::Key { vk, down, ext } => {
                    batch.push(build_key_input(*vk, *down, *ext, None));
                }
                InputEvent::Text { s } => {
                    if !s.is_empty() {
                        let enter_scan = *cached_enter_scan.get_or_insert_with(|| {
                            // SAFETY: `MapVirtualKeyW` takes scalar integers with no pointers.
                            unsafe { MapVirtualKeyW(0x0D, MAPVK_VK_TO_VSC) as u16 }
                        });
                        batch.extend(build_text_inputs(s, enter_scan));
                    }
                }
                InputEvent::System { cmd } => {
                    if !batch.is_empty() {
                        send_inputs(&batch);
                        batch.clear();
                    }
                    match cmd.as_str() {
                        "lock" => lock_workstation(),
                        "sleep" => suspend_system(),
                        _ => {}
                    }
                }
            }
        }
        if !batch.is_empty() {
            send_inputs(&batch);
        }
    }

    pub(crate) fn init_dpi_awareness() {
        // SAFETY: `SetProcessDpiAwarenessContext` and `SetProcessDPIAware` take no pointers and
        // are safe to invoke once at startup.
        unsafe {
            if SetProcessDpiAwarenessContext(DPI_AWARENESS_CONTEXT_PER_MONITOR_AWARE_V2) == 0 {
                SetProcessDPIAware();
            }
        }
    }

    pub(crate) fn build_key_input(
        vk: u16,
        down: bool,
        ext: bool,
        scan_override: Option<u16>,
    ) -> INPUT {
        let mut flags = 0u32;
        // RShift (0xA1) must not carry KEYEVENTF_EXTENDEDKEY in SendInput.
        if ext && vk != 0xA1 {
            flags |= KEYEVENTF_EXTENDEDKEY;
        }
        if !down {
            flags |= KEYEVENTF_KEYUP;
        }

        // Media/browser/app-launch (0xA6..=0xB7) and Pause (0x13) are unreliable via scancode.
        let force_vk = vk == 0x13 || (0xA6..=0xB7).contains(&vk);
        let scan = if force_vk {
            0u16
        } else if let Some(s) = scan_override {
            s
        } else {
            // SAFETY: `MapVirtualKeyW` takes scalar integer arguments with no pointers.
            unsafe { MapVirtualKeyW(u32::from(vk), MAPVK_VK_TO_VSC) as u16 }
        };

        let ki = if scan != 0 {
            KEYBDINPUT {
                wVk: 0,
                wScan: scan,
                dwFlags: flags | KEYEVENTF_SCANCODE,
                time: 0,
                dwExtraInfo: 0,
            }
        } else {
            KEYBDINPUT {
                wVk: vk,
                wScan: 0,
                dwFlags: flags,
                time: 0,
                dwExtraInfo: 0,
            }
        };

        INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 { ki },
        }
    }

    pub(crate) fn build_text_inputs(text: &str, enter_scan: u16) -> Vec<INPUT> {
        let units: Vec<u16> = text.encode_utf16().collect();
        let mut inputs = Vec::with_capacity(units.len() * 2);
        let make_ki = |w_vk: u16, w_scan: u16, dw_flags: u32| INPUT {
            r#type: INPUT_KEYBOARD,
            Anonymous: INPUT_0 {
                ki: KEYBDINPUT {
                    wVk: w_vk,
                    wScan: w_scan,
                    dwFlags: dw_flags,
                    time: 0,
                    dwExtraInfo: 0,
                },
            },
        };

        let mut i = 0usize;
        while i < units.len() {
            let ch = units[i];
            if ch == 0x000D {
                if i + 1 < units.len() && units[i + 1] == 0x000A {
                    i += 1;
                }
                inputs.push(make_ki(0x0D, enter_scan, 0));
                inputs.push(make_ki(0x0D, enter_scan, KEYEVENTF_KEYUP));
            } else if ch == 0x000A {
                inputs.push(make_ki(0x0D, enter_scan, 0));
                inputs.push(make_ki(0x0D, enter_scan, KEYEVENTF_KEYUP));
            } else if ch == 0x0009 {
                inputs.push(make_ki(0x09, 0, 0));
                inputs.push(make_ki(0x09, 0, KEYEVENTF_KEYUP));
            } else if ch < 0x0020 || ch == 0x007F {
                // Skip non-printable C0/DEL control codes so NUL/control bytes are never sent as UNICODE.
            } else if (0xD800..=0xDBFF).contains(&ch)
                && i + 1 < units.len()
                && (0xDC00..=0xDFFF).contains(&units[i + 1])
            {
                let low = units[i + 1];
                i += 1;
                inputs.push(make_ki(0, ch, KEYEVENTF_UNICODE));
                inputs.push(make_ki(0, low, KEYEVENTF_UNICODE));
                inputs.push(make_ki(0, ch, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
                inputs.push(make_ki(0, low, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
            } else {
                inputs.push(make_ki(0, ch, KEYEVENTF_UNICODE));
                inputs.push(make_ki(0, ch, KEYEVENTF_UNICODE | KEYEVENTF_KEYUP));
            }
            i += 1;
        }
        inputs
    }

    pub(crate) fn lock_workstation() {
        // SAFETY: `LockWorkStation` takes no arguments and performs a standard user-session lock.
        unsafe {
            LockWorkStation();
        }
    }

    pub(crate) fn suspend_system() {
        // SAFETY: `SetSuspendState` takes scalar booleans matching `(hibernate=false, force=false,
        // disableWakeEvent=false)` so running apps can cleanly handle suspend.
        unsafe {
            SetSuspendState(false, false, false);
        }
    }

    pub(crate) fn adjust_brightness(delta: i32) {
        let safe_delta = delta.clamp(-100, 100);
        // Only a strictly validated integer literal is embedded — zero injection surface.
        let script = format!(
            "try {{ \
             $m = Get-CimInstance -Namespace 'root/WMI' -ClassName 'WmiMonitorBrightness' -ErrorAction Stop | Select-Object -First 1; \
             $mm = Get-CimInstance -Namespace 'root/WMI' -ClassName 'WmiMonitorBrightnessMethods' -ErrorAction Stop | Select-Object -First 1; \
             if ($null -ne $m -and $null -ne $mm) {{ \
               $n = [Math]::Max(0, [Math]::Min(100, [int]$m.CurrentBrightness + ({safe_delta}))); \
               Invoke-CimMethod -InputObject $mm -MethodName 'WmiSetBrightness' -Arguments @{{ Timeout = 1; Brightness = [byte]$n }} | Out-Null \
             }} \
             }} catch {{}}"
        );
        let Some(ps_path) = std::env::var_os("SystemRoot")
            .map(|root| {
                std::path::PathBuf::from(root)
                    .join("System32")
                    .join("WindowsPowerShell")
                    .join("v1.0")
                    .join("powershell.exe")
            })
            .filter(|p| p.is_file())
        else {
            return;
        };
        let mut cmd = Command::new(ps_path);
        cmd.args([
            "-NoProfile",
            "-NonInteractive",
            "-WindowStyle",
            "Hidden",
            "-Command",
            &script,
        ])
        .stdin(Stdio::null())
        .stdout(Stdio::null())
        .stderr(Stdio::null())
        .creation_flags(CREATE_NO_WINDOW);
        if let Ok(mut child) = cmd.spawn() {
            let deadline = Instant::now() + BRIGHTNESS_CMD_TIMEOUT;
            loop {
                match child.try_wait() {
                    Ok(Some(_)) | Err(_) => break,
                    Ok(None) => {
                        if Instant::now() >= deadline {
                            let _ = child.kill();
                            let _ = child.wait();
                            break;
                        }
                        thread::sleep(Duration::from_millis(50));
                    }
                }
            }
        }
    }

    fn get_clipboard_once() -> Option<String> {
        let _clip = ClipboardGuard::open()?;
        // SAFETY: Clipboard is open for this guard scope; returned handle belongs to the OS and
        // must not be freed by us.
        let hmem = unsafe { GetClipboardData(CF_UNICODETEXT) };
        if hmem.is_null() {
            return Some(String::new());
        }
        // SAFETY: `hmem` is a valid non-null clipboard global memory handle while clipboard is open.
        let byte_size = unsafe { GlobalSize(hmem) };
        let max_units = (byte_size / size_of::<u16>()).min(MAX_CLIPBOARD_UTF16_UNITS);
        if max_units == 0 {
            return Some(String::new());
        }
        let Some(lock) = GlobalLockGuard::lock(hmem) else {
            return Some(String::new());
        };
        // SAFETY: `lock.ptr` points to at least `byte_size` bytes (>= `max_units` `u16` values)
        // for the lifetime of `lock` while clipboard remains open.
        let slice = unsafe { std::slice::from_raw_parts(lock.ptr.cast::<u16>(), max_units) };
        let len = slice.iter().position(|&c| c == 0).unwrap_or(slice.len());
        let decoded = String::from_utf16_lossy(&slice[..len]);
        Some(truncate_utf16_no_split(&decoded, MAX_CLIPBOARD_UTF16_UNITS).to_owned())
    }

    pub(crate) fn get_clipboard() -> String {
        for attempt in 0..3u64 {
            if let Some(text) = get_clipboard_once() {
                return text;
            }
            thread::sleep(Duration::from_millis(50 * (attempt + 1)));
        }
        String::new()
    }

    fn set_clipboard_once(utf16_nul: &[u16]) -> bool {
        let Some(byte_len) = utf16_nul.len().checked_mul(size_of::<u16>()) else {
            return false;
        };
        // Allocate and populate the clipboard buffer BEFORE opening/emptying the clipboard
        // so an allocation or lock failure never destroys the user's prior clipboard contents.
        let Some(mut alloc) = GlobalAllocGuard::new(byte_len) else {
            return false;
        };
        {
            let Some(lock) = GlobalLockGuard::lock(alloc.hmem) else {
                return false;
            };
            // SAFETY: `lock.ptr` is writable for `byte_len` bytes, does not overlap `utf16_nul`,
            // and `utf16_nul.len() * size_of::<u16>() == byte_len`.
            unsafe {
                ptr::copy_nonoverlapping(
                    utf16_nul.as_ptr(),
                    lock.ptr.cast::<u16>(),
                    utf16_nul.len(),
                );
            }
        }
        let Some(_clip) = ClipboardGuard::open() else {
            return false;
        };
        // SAFETY: Clipboard is open for this guard scope.
        if unsafe { EmptyClipboard() } == 0 {
            return false;
        }
        // SAFETY: `alloc.hmem` is an unlocked movable allocation owned by us; on non-null return
        // the OS assumes ownership so we disarm `alloc` to avoid double-free.
        let res = unsafe { SetClipboardData(CF_UNICODETEXT, alloc.hmem) };
        if !res.is_null() {
            alloc.disarm();
            true
        } else {
            false
        }
    }

    pub(crate) fn set_clipboard(text: &str) -> bool {
        let safe = truncate_utf16_no_split(text, MAX_CLIPBOARD_UTF16_UNITS);
        let mut utf16_nul: Vec<u16> = safe.encode_utf16().collect();
        utf16_nul.push(0);

        for attempt in 0..3u64 {
            if set_clipboard_once(&utf16_nul) {
                return true;
            }
            thread::sleep(Duration::from_millis(80 * (attempt + 1)));
        }
        false
    }

    fn filetime_to_u64(ft: FILETIME) -> u64 {
        (u64::from(ft.dwHighDateTime) << 32) | u64::from(ft.dwLowDateTime)
    }

    pub(crate) fn read_system_times() -> Option<(u64, u64, u64)> {
        let mut idle = FILETIME {
            dwLowDateTime: 0,
            dwHighDateTime: 0,
        };
        let mut kernel = FILETIME {
            dwLowDateTime: 0,
            dwHighDateTime: 0,
        };
        let mut user = FILETIME {
            dwLowDateTime: 0,
            dwHighDateTime: 0,
        };
        // SAFETY: All three pointers reference valid stack-allocated `FILETIME` structs.
        let ok = unsafe { GetSystemTimes(&mut idle, &mut kernel, &mut user) };
        if ok == 0 {
            None
        } else {
            Some((
                filetime_to_u64(idle),
                filetime_to_u64(kernel),
                filetime_to_u64(user),
            ))
        }
    }

    pub(crate) fn read_ram_percent() -> i32 {
        let Ok(dw_len) = u32::try_from(size_of::<MEMORYSTATUSEX>()) else {
            return -1;
        };
        let mut mem = MEMORYSTATUSEX {
            dwLength: dw_len,
            dwMemoryLoad: 0,
            ullTotalPhys: 0,
            ullAvailPhys: 0,
            ullTotalPageFile: 0,
            ullAvailPageFile: 0,
            ullTotalVirtual: 0,
            ullAvailVirtual: 0,
            ullAvailExtendedVirtual: 0,
        };
        // SAFETY: `mem` is initialized with `dwLength == size_of::<MEMORYSTATUSEX>()` and lives
        // for the synchronous duration of `GlobalMemoryStatusEx`.
        if unsafe { GlobalMemoryStatusEx(&mut mem) } == 0 {
            -1
        } else {
            mem.dwMemoryLoad as i32
        }
    }

    pub(crate) fn read_battery_status() -> (i32, bool) {
        let mut st = SYSTEM_POWER_STATUS {
            ACLineStatus: 0,
            BatteryFlag: 0,
            BatteryLifePercent: 0,
            SystemStatusFlag: 0,
            BatteryLifeTime: 0,
            BatteryFullLifeTime: 0,
        };
        // SAFETY: `st` points to a valid stack-allocated `SYSTEM_POWER_STATUS`.
        if unsafe { GetSystemPowerStatus(&mut st) } == 0 {
            (-1, false)
        } else {
            let bat = if st.BatteryLifePercent == 255 {
                -1
            } else {
                i32::from(st.BatteryLifePercent)
            };
            let ac = st.ACLineStatus == 1;
            (bat, ac)
        }
    }

    pub(crate) fn read_foreground_info() -> (String, String, bool) {
        let mut app = String::new();
        let mut title = String::new();
        let mut elevated = false;

        // SAFETY: `GetForegroundWindow` takes no arguments and returns null or an HWND.
        let hwnd = unsafe { GetForegroundWindow() };
        if hwnd.is_null() {
            return (app, title, elevated);
        }

        let mut title_buf = [0u16; 256];
        // SAFETY: `title_buf` is a writable 256-`u16` buffer and `nmaxcount` matches its length.
        let title_len =
            unsafe { GetWindowTextW(hwnd, title_buf.as_mut_ptr(), title_buf.len() as i32) };
        if title_len > 0 {
            let n = (title_len as usize).min(title_buf.len());
            title = String::from_utf16_lossy(&title_buf[..n]);
        }

        let mut pid = 0u32;
        // SAFETY: `pid` points to a valid stack `u32` and `hwnd` was just returned by Win32.
        unsafe {
            GetWindowThreadProcessId(hwnd, &mut pid);
        }
        if pid == 0 {
            return (app, title, elevated);
        }

        // SAFETY: `OpenProcess` takes scalar flags/PID and returns null or an owned handle that
        // `HandleGuard` closes on drop.
        let h_proc_raw = unsafe { OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, pid) };
        if h_proc_raw.is_null() {
            // Only treat ERROR_ACCESS_DENIED (5) as elevated/UIPI; other errors (e.g. exited PID)
            // must not be misreported as elevated.
            // SAFETY: `GetLastError` reads the calling thread's last-error code.
            let err = unsafe { GetLastError() };
            return (app, title, err == ERROR_ACCESS_DENIED_CODE);
        }
        let h_proc = HandleGuard(h_proc_raw);

        let mut path_buf = [0u16; 512];
        let mut path_len = path_buf.len() as u32;
        // SAFETY: `h_proc.0` is a valid process handle with `PROCESS_QUERY_LIMITED_INFORMATION`,
        // `path_buf` has capacity `path_len` `u16` elements, and `path_len` is valid for write.
        let got_path = unsafe {
            QueryFullProcessImageNameW(
                h_proc.0,
                PROCESS_NAME_WIN32,
                path_buf.as_mut_ptr(),
                &mut path_len,
            )
        };
        if got_path != 0 && path_len > 0 {
            let n = (path_len as usize).min(path_buf.len());
            let full = String::from_utf16_lossy(&path_buf[..n]);
            let basename = full.rsplit(['\\', '/']).next().unwrap_or(&full);
            app = strip_exe_suffix(basename).to_owned();
        }

        let mut h_tok_raw: HANDLE = ptr::null_mut();
        // SAFETY: `h_proc.0` is a valid process handle and `h_tok_raw` receives an owned token
        // handle wrapped immediately in `HandleGuard` on success.
        let got_tok = unsafe { OpenProcessToken(h_proc.0, TOKEN_QUERY, &mut h_tok_raw) };
        if got_tok != 0 && !h_tok_raw.is_null() {
            let h_tok = HandleGuard(h_tok_raw);
            let mut elev = TOKEN_ELEVATION { TokenIsElevated: 0 };
            let mut ret_len = 0u32;
            let elev_size = size_of::<TOKEN_ELEVATION>() as u32;
            // SAFETY: `h_tok.0` is a valid token handle opened with `TOKEN_QUERY`, `elev` is
            // writable for `elev_size` bytes, and `ret_len` points to a valid stack `u32`.
            let got_info = unsafe {
                GetTokenInformation(
                    h_tok.0,
                    TokenElevation,
                    (&mut elev as *mut TOKEN_ELEVATION).cast::<c_void>(),
                    elev_size,
                    &mut ret_len,
                )
            };
            if got_info != 0 {
                elevated = elev.TokenIsElevated != 0;
            }
        }

        (app, title, elevated)
    }

    pub(crate) fn strip_exe_suffix(name: &str) -> &str {
        if name
            .as_bytes()
            .last_chunk::<4>()
            .is_some_and(|suffix| suffix.eq_ignore_ascii_case(b".exe"))
        {
            &name[..name.len() - 4]
        } else {
            name
        }
    }
}

#[cfg(not(windows))]
mod platform {
    use std::time::Duration;

    use super::InputEvent;

    pub(crate) struct WakeEvent;

    impl WakeEvent {
        pub(crate) fn new() -> Option<Self> {
            None
        }

        pub(crate) fn signal(&self) {}

        pub(crate) fn wait_timeout(&self, _timeout: Option<Duration>) {}
    }

    pub(crate) struct HighResTimer;

    impl HighResTimer {
        pub(crate) fn new() -> Option<Self> {
            None
        }

        pub(crate) fn wait_or_wake(&self, _wake: &WakeEvent, _duration: Duration) {}
    }

    pub(crate) fn send_input_failures() -> u64 {
        0
    }
    pub(crate) fn dispatch_batch(_events: &[InputEvent]) {}
    pub(crate) fn init_dpi_awareness() {}
    pub(crate) fn lock_workstation() {}
    pub(crate) fn suspend_system() {}
    pub(crate) fn adjust_brightness(_delta: i32) {}
    pub(crate) fn read_system_times() -> Option<(u64, u64, u64)> {
        None
    }
    pub(crate) fn read_ram_percent() -> i32 {
        -1
    }
    pub(crate) fn read_battery_status() -> (i32, bool) {
        (-1, false)
    }
    pub(crate) fn read_foreground_info() -> (String, String, bool) {
        (String::new(), String::new(), false)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn format_bridge_command_matches_legacy_format() {
        assert_eq!(
            format_bridge_command(&InputEvent::Move { dx: 7, dy: -3 }),
            "M 7 -3"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::Key {
                vk: 0x57,
                down: true,
                ext: false,
            }),
            "K 87 1 0"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::Key {
                vk: 0x26,
                down: false,
                ext: true,
            }),
            "K 38 0 1"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::MouseBtn { btn: 1, down: true }),
            "B 1 1"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::Wheel { delta: 120 }),
            "W 120"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::HWheel { delta: -120 }),
            "H -120"
        );
        assert_eq!(
            format_bridge_command(&InputEvent::Text {
                s: String::from("hi"),
            }),
            r#"{"op":"text","s":"hi"}"#
        );
    }

    #[test]
    fn mouse_clamps_orders_up_before_down_and_preserves_none_btn() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        ctrl.handle_mouse(5000.9, -9999.1, 30.8, -40.2, Some(1 | 8));
        assert_eq!(
            ctrl.recorded_events(),
            vec![
                InputEvent::Move {
                    dx: 2000,
                    dy: -2000,
                },
                InputEvent::Wheel { delta: 24 * 120 },
                InputEvent::HWheel { delta: -24 * 120 },
                InputEvent::MouseBtn { btn: 1, down: true },
                InputEvent::MouseBtn { btn: 8, down: true },
            ]
        );
        ctrl.clear_events();
        // btn=None keeps held buttons; zero deltas emit nothing.
        ctrl.handle_mouse(0.0, 0.0, 0.0, 0.0, None);
        assert!(ctrl.recorded_events().is_empty());
        assert!(ctrl.has_held_inputs());
        // Transition LEFT|BACK -> RIGHT|BACK emits LEFT up before RIGHT down.
        ctrl.handle_mouse(0.0, 0.0, 0.0, 0.0, Some(2 | 8));
        assert_eq!(
            ctrl.recorded_events(),
            vec![
                InputEvent::MouseBtn {
                    btn: 1,
                    down: false,
                },
                InputEvent::MouseBtn { btn: 2, down: true },
            ]
        );
        ctrl.clear_events();
        ctrl.release_all();
        assert_eq!(
            ctrl.recorded_events(),
            vec![
                InputEvent::MouseBtn {
                    btn: 2,
                    down: false,
                },
                InputEvent::MouseBtn {
                    btn: 8,
                    down: false,
                },
            ]
        );
        assert!(!ctrl.has_held_inputs());
    }

    #[test]
    fn held_vk_isolation_between_keyboard_and_gamepad() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        // Hold Space (0x20, HID 0x2C) from keyboard.
        ctrl.handle_key(0, &[0x2C]);
        assert_eq!(
            ctrl.recorded_events(),
            vec![InputEvent::Key {
                vk: 0x20,
                down: true,
                ext: false,
            }]
        );
        // Also hold Space from gamepad button A (bit 1).
        ctrl.handle_gamepad(&GamepadInput {
            btn: 1,
            seq: 1,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x20));
        ctrl.clear_events();

        // Release Space from gamepad: KB still holds 0x20 -> NO OS key-up emitted!
        ctrl.handle_gamepad(&GamepadInput {
            btn: 0,
            seq: 2,
            ..GamepadInput::default()
        });
        assert!(!ctrl.is_gamepad_vk_held(0x20));
        assert!(ctrl.recorded_events().is_empty());

        // Release Space from KB: now OS key-up IS emitted.
        ctrl.handle_key(0, &[]);
        assert_eq!(
            ctrl.recorded_events(),
            vec![InputEvent::Key {
                vk: 0x20,
                down: false,
                ext: false,
            }]
        );
        assert!(!ctrl.has_held_inputs());
    }

    #[test]
    fn gamepad_rejects_stale_out_of_order_seq() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        ctrl.handle_gamepad(&GamepadInput {
            btn: 1,
            seq: 10,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x20));

        ctrl.handle_gamepad(&GamepadInput {
            btn: 0,
            seq: 11,
            ..GamepadInput::default()
        });
        assert!(!ctrl.is_gamepad_vk_held(0x20));

        let before = ctrl.recorded_events().len();
        ctrl.handle_gamepad(&GamepadInput {
            btn: 1,
            seq: 10,
            ..GamepadInput::default()
        });
        assert!(!ctrl.is_gamepad_vk_held(0x20));
        assert_eq!(ctrl.recorded_events().len(), before);

        // release_gamepad_only resets last_gamepad_seq so seq=10 is accepted again.
        ctrl.release_gamepad_only();
        ctrl.handle_gamepad(&GamepadInput {
            btn: 1,
            seq: 10,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x20));

        // Wrap-safe u32 sequence rollover: u32::MAX -> 1 must be accepted.
        ctrl.release_gamepad_only();
        ctrl.handle_gamepad(&GamepadInput {
            btn: 0,
            seq: u64::from(u32::MAX),
            ..GamepadInput::default()
        });
        assert!(!ctrl.is_gamepad_vk_held(0x20));
        ctrl.handle_gamepad(&GamepadInput {
            btn: 1,
            seq: 1,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x20));
    }

    #[test]
    fn gamepad_look_ticker_and_deadman_watchdog_auto_release() {
        let emitted = Arc::new(Mutex::new(Vec::<InputEvent>::new()));
        let emitted_cb = Arc::clone(&emitted);
        let ctrl = WinInputController::new_with_callback(
            InputConfig {
                dry_run: false,
                gamepad_mode: String::from("kb"),
                gamepad_watchdog_ms: 120,
                look_max_px_per_sec: 950.0,
            },
            Arc::new(move |ev| {
                lock_unpoison(&emitted_cb).push(ev.clone());
            }),
            true,
        );

        ctrl.handle_gamepad(&GamepadInput {
            ly: -0.9,
            rx: 0.8,
            seq: 1,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x57));

        thread::sleep(Duration::from_millis(110));
        let move_count = lock_unpoison(&emitted)
            .iter()
            .filter(|ev| matches!(ev, InputEvent::Move { dx, .. } if *dx > 0))
            .count();
        assert!(
            move_count >= 2,
            "expected continuous smooth look moves, got {move_count}"
        );

        thread::sleep(Duration::from_millis(180));
        assert!(ctrl.held_gamepad_vks().is_empty());
        assert_eq!(ctrl.gamepad_look_velocity(), (0.0, 0.0));
        let w_up = lock_unpoison(&emitted).iter().any(|ev| {
            matches!(
                ev,
                InputEvent::Key {
                    vk: 0x57,
                    down: false,
                    ..
                }
            )
        });
        assert!(w_up, "expected watchdog to release W (0x57)");
        ctrl.close();
    }

    #[test]
    fn mouse_remainder_is_scoped_per_session_and_reset_on_release() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        // Session 1 accumulates +0.6 sub-pixel remainder.
        ctrl.handle_mouse_for(1, 0.6, 0.0, 0.0, 0.0, None);
        assert!(ctrl.recorded_events().is_empty());

        // Session 2 sending +0.6 must NOT inherit session 1's remainder (0.6 < 1.0).
        ctrl.handle_mouse_for(2, 0.6, 0.0, 0.0, 0.0, None);
        assert!(ctrl.recorded_events().is_empty());

        // Releasing session 1 clears only session 1's remainder.
        ctrl.release_session(1);
        ctrl.handle_mouse_for(1, 0.6, 0.0, 0.0, 0.0, None);
        assert!(ctrl.recorded_events().is_empty());

        // Session 2 still keeps its own 0.6 remainder -> 0.6 + 0.6 = 1.2 -> emits dx=1.
        ctrl.handle_mouse_for(2, 0.6, 0.0, 0.0, 0.0, None);
        assert_eq!(
            ctrl.recorded_events(),
            vec![InputEvent::Move { dx: 1, dy: 0 }]
        );
    }

    #[test]
    fn gamepad_seq_one_accepted_after_idle_reset_and_hysteresis_holds_key() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        ctrl.handle_gamepad(&GamepadInput {
            seq: 50,
            lx: 0.30,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x44)); // D entered above 0.25

        // Oscillating in 0.22..=0.24 must keep D held without chatter.
        ctrl.handle_gamepad(&GamepadInput {
            seq: 51,
            lx: 0.22,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x44));
        ctrl.handle_gamepad(&GamepadInput {
            seq: 52,
            lx: 0.24,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x44));

        // Dropping below exit threshold 0.19 releases D.
        ctrl.handle_gamepad(&GamepadInput {
            seq: 53,
            lx: 0.18,
            ..GamepadInput::default()
        });
        assert!(!ctrl.is_gamepad_vk_held(0x44));

        // Wait >250ms idle (still <1000ms stale window) then send seq=1 -> must be accepted.
        thread::sleep(Duration::from_millis(280));
        ctrl.handle_gamepad(&GamepadInput {
            seq: 1,
            btn: 1,
            ..GamepadInput::default()
        });
        assert!(ctrl.is_gamepad_vk_held(0x20));
    }

    #[cfg(windows)]
    #[test]
    fn win32_high_res_timer_achieves_near_250hz_cadence() {
        let Some(wake) = platform::WakeEvent::new() else {
            return;
        };
        let Some(timer) = platform::HighResTimer::new() else {
            return;
        };
        let start = Instant::now();
        let mut ticks = 0u32;
        while ticks < 25 {
            timer.wait_or_wake(&wake, LOOK_TICK_INTERVAL);
            ticks += 1;
        }
        let elapsed = start.elapsed();
        // 25 x 4ms = ~100ms (stock 15.625ms OS tick would take ~390ms).
        assert!(
            elapsed < Duration::from_millis(200),
            "expected high-res 4ms ticks to complete 25 ticks in <200ms, took {elapsed:?}"
        );
    }

    #[test]
    fn text_truncation_preserves_surrogate_pairs_and_dry_clipboard_roundtrips() {
        let mut s = "a".repeat(4095);
        s.push('🎮'); // 2 UTF-16 code units -> would exceed 4096 if kept.
        let truncated = truncate_utf16_no_split(&s, MAX_TEXT_UTF16_UNITS);
        assert_eq!(truncated.encode_utf16().count(), 4095);
        assert!(!truncated.contains('🎮'));

        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        let long_clip = format!("{}🎮", "b".repeat(8191));
        assert!(ctrl.set_clipboard(&long_clip));
        assert_eq!(ctrl.get_clipboard().encode_utf16().count(), 8191);

        let tel = ctrl.request_telemetry();
        assert_eq!(tel.cpu, 12);
        assert_eq!(tel.ram, 42);
        assert_eq!(tel.bat, 100);
        assert!(tel.ac);
        assert_eq!(tel.app, "dry-run");
        assert_eq!(tel.title, "FlipPad Dry-Run");
        assert!(!tel.elevated);
    }

    #[test]
    fn system_chords_release_in_reverse_and_skip_held_vks() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        // Hold LShift (HID mod bit 2 -> VK 0xA0) via keyboard.
        ctrl.handle_key(0x02, &[]);
        ctrl.clear_events();

        ctrl.handle_system("screenshot");
        assert_eq!(
            ctrl.recorded_events(),
            vec![
                InputEvent::Key {
                    vk: 0x5B,
                    down: true,
                    ext: true,
                },
                // 0xA0 down skipped because KB already holds LShift.
                InputEvent::Key {
                    vk: 0x53,
                    down: true,
                    ext: false,
                },
                InputEvent::Key {
                    vk: 0x53,
                    down: false,
                    ext: false,
                },
                // 0xA0 up skipped because KB still holds LShift.
                InputEvent::Key {
                    vk: 0x5B,
                    down: false,
                    ext: true,
                },
            ]
        );
    }

    #[test]
    fn release_all_orders_non_modifiers_before_modifiers() {
        let ctrl = WinInputController::new(InputConfig {
            dry_run: true,
            ..InputConfig::default()
        });
        // Hold LCtrl (mod bit 0x01 -> 0xA2) + C (HID 0x06 -> 0x43).
        ctrl.handle_key(0x01, &[0x06]);
        ctrl.clear_events();

        ctrl.release_all();
        assert_eq!(
            ctrl.recorded_events(),
            vec![
                InputEvent::Key {
                    vk: 0x43,
                    down: false,
                    ext: false,
                },
                InputEvent::Key {
                    vk: 0xA2,
                    down: false,
                    ext: false,
                },
            ]
        );
        assert!(!ctrl.has_held_inputs());
    }

    #[cfg(windows)]
    #[test]
    fn win32_input_builders_match_scancode_and_unicode_rules() {
        use windows_sys::Win32::UI::Input::KeyboardAndMouse::{
            KEYEVENTF_EXTENDEDKEY, KEYEVENTF_KEYUP, KEYEVENTF_SCANCODE, KEYEVENTF_UNICODE,
        };

        // RShift (0xA1) must never carry KEYEVENTF_EXTENDEDKEY.
        let rshift = platform::build_key_input(0xA1, true, true, Some(0x36));
        // SAFETY: `build_key_input` always populates the `ki` union variant.
        let rshift_ki = unsafe { rshift.Anonymous.ki };
        assert_eq!(rshift_ki.dwFlags & KEYEVENTF_EXTENDEDKEY, 0);
        assert_eq!(rshift_ki.dwFlags & KEYEVENTF_SCANCODE, KEYEVENTF_SCANCODE);
        assert_eq!(rshift_ki.wVk, 0);
        assert_eq!(rshift_ki.wScan, 0x36);

        // VK_PAUSE (0x13) and media VKs (0xA6..=0xB7) bypass scancode.
        let pause = platform::build_key_input(0x13, true, false, Some(0x45));
        // SAFETY: `build_key_input` always populates the `ki` union variant.
        let pause_ki = unsafe { pause.Anonymous.ki };
        assert_eq!(pause_ki.dwFlags & KEYEVENTF_SCANCODE, 0);
        assert_eq!(pause_ki.wVk, 0x13);

        let vol = platform::build_key_input(0xAF, false, false, Some(0x30));
        // SAFETY: `build_key_input` always populates the `ki` union variant.
        let vol_ki = unsafe { vol.Anonymous.ki };
        assert_eq!(vol_ki.dwFlags, KEYEVENTF_KEYUP);
        assert_eq!(vol_ki.wVk, 0xAF);

        // Fallback to wVk when scan == 0.
        let fallback = platform::build_key_input(0x41, true, false, Some(0));
        // SAFETY: `build_key_input` always populates the `ki` union variant.
        let fb_ki = unsafe { fallback.Anonymous.ki };
        assert_eq!(fb_ki.wVk, 0x41);
        assert_eq!(fb_ki.wScan, 0);
        assert_eq!(fb_ki.dwFlags & KEYEVENTF_SCANCODE, 0);

        // TypeText: \r\n (2), \r (2), 'X' (2), \n (2), emoji surrogate pair (4), 'A' (2) = 14 events.
        let inputs = platform::build_text_inputs("\r\n\rX\n🎮A", 0x1C);
        assert_eq!(inputs.len(), 14);
        // SAFETY: `build_text_inputs` always populates the `ki` union variant.
        let (e0, e1, e2, e3, e6, e7) = unsafe {
            (
                inputs[0].Anonymous.ki,
                inputs[1].Anonymous.ki,
                inputs[2].Anonymous.ki,
                inputs[3].Anonymous.ki,
                inputs[6].Anonymous.ki,
                inputs[7].Anonymous.ki,
            )
        };
        assert_eq!((e0.wVk, e0.wScan, e0.dwFlags), (0x0D, 0x1C, 0));
        assert_eq!(
            (e1.wVk, e1.wScan, e1.dwFlags),
            (0x0D, 0x1C, KEYEVENTF_KEYUP)
        );
        assert_eq!((e2.wVk, e2.wScan, e2.dwFlags), (0x0D, 0x1C, 0));
        assert_eq!(
            (e3.wVk, e3.wScan, e3.dwFlags),
            (0x0D, 0x1C, KEYEVENTF_KEYUP)
        );
        assert_eq!((e6.wVk, e6.wScan, e6.dwFlags), (0x0D, 0x1C, 0));
        assert_eq!(
            (e7.wVk, e7.wScan, e7.dwFlags),
            (0x0D, 0x1C, KEYEVENTF_KEYUP)
        );

        // Surrogate pair emitted high down, low down, high up, low up.
        let mut pair = [0u16; 2];
        '🎮'.encode_utf16(&mut pair);
        // SAFETY: `build_text_inputs` always populates the `ki` union variant.
        let (s0, s1, s2, s3) = unsafe {
            (
                inputs[8].Anonymous.ki,
                inputs[9].Anonymous.ki,
                inputs[10].Anonymous.ki,
                inputs[11].Anonymous.ki,
            )
        };
        assert_eq!((s0.wScan, s0.dwFlags), (pair[0], KEYEVENTF_UNICODE));
        assert_eq!((s1.wScan, s1.dwFlags), (pair[1], KEYEVENTF_UNICODE));
        assert_eq!(
            (s2.wScan, s2.dwFlags),
            (pair[0], KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)
        );
        assert_eq!(
            (s3.wScan, s3.dwFlags),
            (pair[1], KEYEVENTF_UNICODE | KEYEVENTF_KEYUP)
        );

        assert_eq!(platform::strip_exe_suffix("notepad.EXE"), "notepad");
        assert_eq!(platform::strip_exe_suffix("Code"), "Code");
        assert_eq!(platform::strip_exe_suffix("🎮"), "🎮");
    }

    #[test]
    fn vigem_watchdog_resets_when_trigger_held_with_neutral_lx() {
        #[derive(Debug, Default)]
        struct TestPad {
            resets: Mutex<usize>,
        }
        impl VirtualGamepad for TestPad {
            fn is_connected(&self) -> bool {
                true
            }
            fn update(&self, _report: &VirtualGamepadReport) {}
            fn reset(&self) {
                *lock_unpoison(&self.resets) += 1;
            }
        }
        let pad = Arc::new(TestPad::default());
        let ctrl = WinInputController::new_with_virtual_gamepad(
            InputConfig {
                dry_run: false,
                gamepad_mode: String::from("kb"),
                gamepad_watchdog_ms: 120,
                look_max_px_per_sec: 950.0,
            },
            Arc::clone(&pad) as Arc<dyn VirtualGamepad>,
            true,
        );
        ctrl.handle_gamepad(&GamepadInput {
            seq: 1,
            lx: 0.0,
            rt: 1.0,
            btn: 0,
            ..GamepadInput::default()
        });
        thread::sleep(Duration::from_millis(260));
        assert!(
            *lock_unpoison(&pad.resets) >= 1,
            "expected ViGEm watchdog to reset stuck rt=1.0 trigger"
        );
        ctrl.close();
    }
}
