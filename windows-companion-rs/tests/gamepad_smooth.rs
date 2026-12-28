//! Smooth gamepad, watchdog, and anti-replay tests ported 1:1 from
//! `windows-companion/test/gamepad-smooth.test.js`.

use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use flippad_companion::crypto::{CryptoError, EncryptedSession};
use flippad_companion::input::{
    InputConfig, InputEvent, SteerResampler, VirtualGamepad, VirtualGamepadReport,
    WinInputController, format_bridge_command,
};
use flippad_companion::protocol::{
    GamepadInput, gamepad_buttons, gamepad_to_keyboard_state_with_hysteresis,
};
use serde_json::json;

type TestResult = Result<(), Box<dyn std::error::Error>>;

#[test]
fn formats_hot_path_bridge_commands_compactly() {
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
fn rejects_out_of_order_stale_gamepad_packets_via_monotonic_seq() {
    let events = Arc::new(Mutex::new(Vec::new()));
    let events_cb = Arc::clone(&events);
    let ctrl = WinInputController::new_with_callback(
        InputConfig {
            dry_run: true,
            ..InputConfig::default()
        },
        Arc::new(move |ev| {
            if let Ok(mut guard) = events_cb.lock() {
                guard.push(ev.clone());
            }
        }),
        true,
    );

    // Seq 10: press A (Space = 0x20)
    ctrl.handle_gamepad(&GamepadInput {
        seq: 10,
        btn: gamepad_buttons::A,
        ..GamepadInput::default()
    });
    assert!(ctrl.is_gamepad_vk_held(0x20));

    // Seq 11: release A
    ctrl.handle_gamepad(&GamepadInput {
        seq: 11,
        ..GamepadInput::default()
    });
    assert!(!ctrl.is_gamepad_vk_held(0x20));

    // Stale delayed Seq 10 arrives out of order -> MUST be ignored so Space doesn't re-stick
    let before_count = events.lock().map(|g| g.len()).unwrap_or(0);
    ctrl.handle_gamepad(&GamepadInput {
        seq: 10,
        btn: gamepad_buttons::A,
        ..GamepadInput::default()
    });
    assert!(!ctrl.is_gamepad_vk_held(0x20));
    let after_count = events.lock().map(|g| g.len()).unwrap_or(0);
    assert_eq!(after_count, before_count);

    ctrl.close();
}

#[test]
fn dead_man_watchdog_auto_releases_stuck_gamepad_keys_and_look() {
    let emitted = Arc::new(Mutex::new(Vec::new()));
    let emitted_cb = Arc::clone(&emitted);
    let ctrl = WinInputController::new_with_callback(
        InputConfig {
            // Keep dry_run = false so the 60 Hz camera look ticker and dead-man watchdog run,
            // while suppress_os = true blocks all live OS APIs.
            dry_run: false,
            gamepad_watchdog_ms: 120,
            ..InputConfig::default()
        },
        Arc::new(move |ev| {
            if let Ok(mut guard) = emitted_cb.lock() {
                guard.push(ev.clone());
            }
        }),
        true,
    );

    // Hold W (ly = -0.9) and right stick look (rx = 0.8)
    ctrl.handle_gamepad(&GamepadInput {
        seq: 1,
        ly: -0.9,
        rx: 0.8,
        ..GamepadInput::default()
    });
    assert!(ctrl.is_gamepad_vk_held(0x57)); // W held

    // Poll up to 500ms: continuous 60 Hz look ticker should emit multiple smooth move events
    let look_deadline = Instant::now() + Duration::from_millis(500);
    let move_count = loop {
        let count = emitted
            .lock()
            .expect("emitted lock")
            .iter()
            .filter(|e| matches!(e, InputEvent::Move { dx, .. } if *dx > 0))
            .count();
        if count >= 2 || Instant::now() >= look_deadline {
            break count;
        }
        std::thread::sleep(Duration::from_millis(10));
    };
    assert!(
        move_count >= 2,
        "Expected continuous smooth look moves, got {move_count}"
    );

    // Poll up to 1000ms for 120ms watchdog -> W MUST auto-release and look MUST stop
    let wd_deadline = Instant::now() + Duration::from_millis(1000);
    while !ctrl.held_gamepad_vks().is_empty() && Instant::now() < wd_deadline {
        std::thread::sleep(Duration::from_millis(15));
    }
    assert!(ctrl.held_gamepad_vks().is_empty());
    assert_eq!(ctrl.gamepad_look_velocity().0, 0.0);
    let w_up = emitted.lock().expect("emitted lock").iter().any(|e| {
        matches!(
            e,
            InputEvent::Key {
                vk: 0x57,
                down: false,
                ..
            }
        )
    });
    assert!(w_up, "Expected watchdog to release W key");

    ctrl.close();
}

#[test]
fn encrypted_session_sliding_anti_replay_window_allows_reordering() -> TestResult {
    let mut client = EncryptedSession::new();
    let mut server = EncryptedSession::new();
    let server_pub = server.public_key_spki_b64().to_string();
    let client_pub = client.public_key_spki_b64().to_string();
    client.establish_from_peer_spki_b64(&server_pub)?;
    server.establish_from_peer_spki_b64(&client_pub)?;

    let e1 = client.encrypt_json(&json!({ "t": "gamepad", "seq": 1 }))?;
    let e2 = client.encrypt_json(&json!({ "t": "gamepad", "seq": 2 }))?;
    let e3 = client.encrypt_json(&json!({ "t": "gamepad", "seq": 3 }))?;

    // Out-of-order arrival: 3 arrives before 1 and 2 -> all 3 MUST decrypt cleanly
    assert_eq!(server.decrypt_envelope(&e3)?["seq"], 3);
    assert_eq!(server.decrypt_envelope(&e1)?["seq"], 1);
    assert_eq!(server.decrypt_envelope(&e2)?["seq"], 2);

    // Exact replay of e2 -> MUST fail with CryptoError::Replay
    assert_eq!(server.decrypt_envelope(&e2), Err(CryptoError::Replay));
    Ok(())
}

#[derive(Debug, Default)]
struct MockVirtualGamepad {
    connected: bool,
    reports: Mutex<Vec<VirtualGamepadReport>>,
    resets: Mutex<usize>,
}

impl VirtualGamepad for MockVirtualGamepad {
    fn is_connected(&self) -> bool {
        self.connected
    }

    fn update(&self, report: &VirtualGamepadReport) {
        if let Ok(mut g) = self.reports.lock() {
            g.push(*report);
        }
    }

    fn reset(&self) {
        if let Ok(mut r) = self.resets.lock() {
            *r += 1;
        }
    }
}

#[test]
fn default_controller_reports_vigem_false_and_mock_backend_is_symmetric() {
    let default_ctrl = WinInputController::new_recording(InputConfig {
        dry_run: true,
        ..InputConfig::default()
    });
    assert!(!default_ctrl.is_vigem_connected());
    default_ctrl.close();

    let mock = Arc::new(MockVirtualGamepad {
        connected: true,
        ..MockVirtualGamepad::default()
    });
    let ctrl = WinInputController::new_with_virtual_gamepad(
        InputConfig {
            dry_run: true,
            ..InputConfig::default()
        },
        Arc::clone(&mock) as Arc<dyn VirtualGamepad>,
        true,
    );
    assert!(ctrl.is_vigem_connected());

    ctrl.handle_gamepad_with_motion_for(
        1,
        &GamepadInput {
            seq: 1,
            lx: -1.0,
            rt: 1.0,
            ..GamepadInput::default()
        },
        10_000,
        None,
    );
    ctrl.handle_gamepad_with_motion_for(
        1,
        &GamepadInput {
            seq: 2,
            lx: 1.0,
            lt: 0.5,
            ..GamepadInput::default()
        },
        20_000,
        None,
    );
    ctrl.handle_gamepad_with_motion_for(
        1,
        &GamepadInput {
            seq: 3,
            lx: 0.0,
            ..GamepadInput::default()
        },
        30_000,
        None,
    );

    let reports = mock.reports.lock().map(|g| g.clone()).unwrap_or_default();
    assert_eq!(reports.len(), 3);
    assert_eq!(reports[0].lx, -32_767);
    assert_eq!(reports[0].rt, 255);
    assert_eq!(reports[1].lx, 32_767);
    assert_eq!(reports[1].lt, 128);
    assert_eq!(reports[2].lx, 0);

    ctrl.release_gamepad_only();
    assert!(mock.resets.lock().map(|r| *r >= 1).unwrap_or(false));
    ctrl.close();
}

#[test]
fn steer_resampler_interpolates_caps_extrapolation_and_snaps_to_zero() {
    let t0 = Instant::now();
    let mut r = SteerResampler::new(Duration::from_millis(4));

    assert!(r.push(t0, 0.2, Some(2.0)));
    assert!(r.push(t0 + Duration::from_millis(10), 0.4, Some(2.0)));

    // Out-of-order sample inside reorder window must be dropped.
    assert!(!r.push(t0 + Duration::from_millis(5), -0.9, None));

    // Midpoint interpolation: now = t0 + 9ms, delay = 4ms -> target = t0 + 5ms -> 0.30.
    let mid = r.sample(t0 + Duration::from_millis(9));
    assert!((mid - 0.3).abs() < 1e-6, "expected 0.30 interp, got {mid}");

    // Bounded extrapolation capped at 12ms even if target is 40ms past last sample.
    let at_12ms = r.sample(t0 + Duration::from_millis(10 + 4 + 12));
    let at_40ms = r.sample(t0 + Duration::from_millis(10 + 4 + 40));
    assert!(
        (at_12ms - at_40ms).abs() < 1e-9,
        "extrapolation must cap at 12ms"
    );
    assert!(
        at_12ms > 0.4 && at_12ms < 0.43,
        "unexpected extrap {at_12ms}"
    );

    // 150ms silence failsafe resets cleanly to 0.0.
    assert_eq!(r.sample(t0 + Duration::from_millis(10 + 160)), 0.0);

    // 0.0 overshoot guard when velocity points back through center.
    let t1 = t0 + Duration::from_millis(500);
    r.reset();
    assert!(r.push(t1, 0.05, Some(-10.0)));
    assert_eq!(r.sample(t1 + Duration::from_millis(4 + 10)), 0.0);

    // Instant snap to 0.0 with zero trailing interpolation tail.
    let t2 = t0 + Duration::from_millis(1000);
    r.reset();
    assert!(r.push(t2, 0.6, Some(4.0)));
    assert!(r.push(t2 + Duration::from_millis(8), 0.0, None));
    assert_eq!(r.sample(t2 + Duration::from_millis(10)), 0.0);
}

#[test]
fn kb_hysteresis_suppresses_steering_chatter_near_deadzone() {
    let mut dir = (0i8, 0i8);
    // Oscillate inside [0.20, 0.24] while centered -> zero A/D chatter.
    for lx in [0.21, 0.24, 0.20, 0.23, -0.22, -0.24, 0.22] {
        let (st, next) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx,
                ..GamepadInput::default()
            },
            dir,
        );
        dir = next;
        assert_eq!(dir.0, 0, "unexpected chatter at lx={lx}");
        assert!(st.keys.is_empty());
    }
    // Cross enter=0.25 -> latches D, holds through [0.20..0.24], drops only below exit=0.19.
    let (_, next) = gamepad_to_keyboard_state_with_hysteresis(
        &GamepadInput {
            lx: 0.27,
            ..GamepadInput::default()
        },
        dir,
    );
    dir = next;
    assert_eq!(dir.0, 1);
    for lx in [0.24, 0.20, 0.23, 0.19] {
        let (_, next) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx,
                ..GamepadInput::default()
            },
            dir,
        );
        dir = next;
        assert_eq!(dir.0, 1, "dropped too early at lx={lx}");
    }
    let (_, next) = gamepad_to_keyboard_state_with_hysteresis(
        &GamepadInput {
            lx: 0.17,
            ..GamepadInput::default()
        },
        dir,
    );
    assert_eq!(next.0, 0);
}
