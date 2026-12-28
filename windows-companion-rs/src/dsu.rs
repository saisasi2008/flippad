//! Zero-driver Cemuhook DSU (v1001) UDP server bound strictly to `127.0.0.1`.
//!
//! Exposes authenticated FlipPad motion (`accel` in `g`, `gyro` in `deg/s`) and
//! live gamepad state to emulators such as Cemu, Dolphin, Ryujinx, RPCS3,
//! RetroArch, DuckStation, and PCSX2 without installing any kernel driver or
//! requiring administrator privileges.

use std::collections::HashMap;
use std::io;
use std::net::{Ipv4Addr, SocketAddr, UdpSocket};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard};
use std::thread::{self, JoinHandle};
use std::time::{Duration, Instant};

use rand::RngCore as _;
use rand::rngs::OsRng;

use crate::protocol::{gamepad_buttons, normalize_axis, normalize_trigger};

pub const DSU_PROTOCOL_VERSION: u16 = 1001;
pub const DSU_MSG_VERSION: u32 = 0x0010_0000;
pub const DSU_MSG_INFO: u32 = 0x0010_0001;
pub const DSU_MSG_DATA: u32 = 0x0010_0002;
pub const DSU_HEADER_LEN: usize = 16;
pub const DSU_VERSION_PACKET_LEN: usize = 24;
pub const DSU_INFO_PACKET_LEN: usize = 32;
pub const DSU_DATA_PACKET_LEN: usize = 100;
pub const DSU_CLIENT_MAGIC: &[u8; 4] = b"DSUC";
pub const DSU_SERVER_MAGIC: &[u8; 4] = b"DSUS";
/// Locally-administered neutral MAC address (`"FLIP\0"`).
pub const DSU_MAC: [u8; 6] = [0x02, 0x46, 0x4C, 0x49, 0x50, 0x00];
pub const DSU_MAX_CLIENTS: usize = 8;
pub const DSU_CLIENT_TIMEOUT: Duration = Duration::from_secs(5);
const DSU_RECV_TIMEOUT: Duration = Duration::from_millis(100);
const DSU_EXPIRY_POLL_INTERVAL: Duration = Duration::from_secs(1);
const DSU_MAX_PACKET_BYTES: usize = 512;

/// Calibrated IMU sample forwarded to subscribed DSU clients.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct DsuMotionSample {
    /// Source timestamp in microseconds (falls back to monotonic elapsed time when `0`).
    pub ts_us: u64,
    /// Linear acceleration in `g` (`~1.0` resting upright).
    pub ax: f32,
    pub ay: f32,
    pub az: f32,
    /// Angular velocity pitch, yaw, roll in `deg/s`.
    pub gx: f32,
    pub gy: f32,
    pub gz: f32,
}

/// Live gamepad snapshot encoded into Cemuhook `0x100002` packets.
#[derive(Debug, Clone, Copy, Default, PartialEq)]
pub struct DsuGamepadState {
    pub lx: f64,
    pub ly: f64,
    pub rx: f64,
    pub ry: f64,
    pub lt: f64,
    pub rt: f64,
    pub dx: f64,
    pub dy: f64,
    pub btn: u32,
    pub battery: Option<u8>,
    pub usb: bool,
}

const fn make_crc32_table() -> [u32; 256] {
    let mut table = [0u32; 256];
    let mut i = 0usize;
    while i < 256 {
        let mut crc = i as u32;
        let mut bit = 0;
        while bit < 8 {
            if (crc & 1) != 0 {
                crc = (crc >> 1) ^ 0xEDB8_8320;
            } else {
                crc >>= 1;
            }
            bit += 1;
        }
        table[i] = crc;
        i += 1;
    }
    table
}

const CRC32_TABLE: [u32; 256] = make_crc32_table();

/// Computes standard IEEE 802.3 CRC32 (matches `"123456789"` -> `0xCBF43926`).
pub fn crc32_ieee(data: &[u8]) -> u32 {
    crc32_update(0xFFFF_FFFF, data) ^ 0xFFFF_FFFF
}

fn crc32_update(mut crc: u32, data: &[u8]) -> u32 {
    for &byte in data {
        let idx = ((crc ^ u32::from(byte)) & 0xFF) as usize;
        crc = (crc >> 8) ^ CRC32_TABLE[idx];
    }
    crc
}

fn crc32_with_zeroed_field(packet: &[u8]) -> u32 {
    if packet.len() < DSU_HEADER_LEN {
        return 0;
    }
    let mut crc = 0xFFFF_FFFFu32;
    crc = crc32_update(crc, &packet[..8]);
    crc = crc32_update(crc, &[0, 0, 0, 0]);
    crc = crc32_update(crc, &packet[12..]);
    crc ^ 0xFFFF_FFFF
}

fn write_header(buf: &mut [u8], server_id: u32, event_type: u32) {
    let payload_len = (buf.len() - DSU_HEADER_LEN) as u16;
    buf[0..4].copy_from_slice(DSU_SERVER_MAGIC);
    buf[4..6].copy_from_slice(&DSU_PROTOCOL_VERSION.to_le_bytes());
    buf[6..8].copy_from_slice(&payload_len.to_le_bytes());
    buf[8..12].copy_from_slice(&[0, 0, 0, 0]);
    buf[12..16].copy_from_slice(&server_id.to_le_bytes());
    buf[16..20].copy_from_slice(&event_type.to_le_bytes());
}

fn finalize_crc(buf: &mut [u8]) {
    let crc = crc32_with_zeroed_field(buf);
    buf[8..12].copy_from_slice(&crc.to_le_bytes());
}

fn map_battery_byte(battery: Option<u8>) -> u8 {
    match battery {
        None => 0xEF, // Full/unknown desktop-tethered default
        Some(pct) if pct >= 95 => 0xEF,
        Some(pct) if pct >= 80 => 0x05,
        Some(pct) if pct >= 60 => 0x04,
        Some(pct) if pct >= 40 => 0x03,
        Some(pct) if pct >= 20 => 0x02,
        Some(pct) if pct >= 5 => 0x01,
        Some(_) => 0x00,
    }
}

fn axis_to_u8(v: f64, invert: bool) -> u8 {
    let n = normalize_axis(v);
    let s = if invert { -n } else { n };
    if s >= 0.0 {
        (128.0 + s * 127.0).round().clamp(128.0, 255.0) as u8
    } else {
        (128.0 + s * 128.0).round().clamp(0.0, 127.0) as u8
    }
}

fn trigger_to_u8(v: f64, digital_pressed: bool) -> u8 {
    if digital_pressed {
        return 255;
    }
    let n = normalize_trigger(v);
    (n * 255.0).round().clamp(0.0, 255.0) as u8
}

fn sanitize_f32(v: f32, limit: f32) -> f32 {
    if v.is_finite() {
        v.clamp(-limit, limit)
    } else {
        0.0
    }
}

/// Encodes a `0x100000` protocol version response (24 bytes).
pub fn encode_version_packet(server_id: u32) -> [u8; DSU_VERSION_PACKET_LEN] {
    let mut pkt = [0u8; DSU_VERSION_PACKET_LEN];
    write_header(&mut pkt, server_id, DSU_MSG_VERSION);
    pkt[20..22].copy_from_slice(&DSU_PROTOCOL_VERSION.to_le_bytes());
    finalize_crc(&mut pkt);
    pkt
}

/// Encodes a `0x100001` controller info response (32 bytes).
/// Slot `0` is reported as connected with full gyro; slots `1..=3` as disconnected.
pub fn encode_info_packet(
    server_id: u32,
    slot: u8,
    pad: &DsuGamepadState,
) -> [u8; DSU_INFO_PACKET_LEN] {
    let mut pkt = [0u8; DSU_INFO_PACKET_LEN];
    write_header(&mut pkt, server_id, DSU_MSG_INFO);
    pkt[20] = slot;
    if slot == 0 {
        pkt[21] = 2; // Connected
        pkt[22] = 2; // Full gyro model
        pkt[23] = if pad.usb { 1 } else { 2 }; // 1=USB, 2=Bluetooth
        pkt[24..30].copy_from_slice(&DSU_MAC);
        pkt[30] = map_battery_byte(pad.battery);
    }
    pkt[31] = 0;
    finalize_crc(&mut pkt);
    pkt
}

/// Encodes a `0x100002` controller + motion data packet (100 bytes).
pub fn encode_data_packet(
    server_id: u32,
    packet_num: u32,
    pad: &DsuGamepadState,
    motion_ts_us: u64,
    motion: &DsuMotionSample,
) -> [u8; DSU_DATA_PACKET_LEN] {
    let mut pkt = [0u8; DSU_DATA_PACKET_LEN];
    write_header(&mut pkt, server_id, DSU_MSG_DATA);

    // Shared 11-byte slot header at [20..31].
    pkt[20] = 0; // slot 0
    pkt[21] = 2; // connected
    pkt[22] = 2; // full gyro
    pkt[23] = if pad.usb { 1 } else { 2 };
    pkt[24..30].copy_from_slice(&DSU_MAC);
    pkt[30] = map_battery_byte(pad.battery);

    // Connected flag + packet counter.
    pkt[31] = 1;
    pkt[32..36].copy_from_slice(&packet_num.to_le_bytes());

    let d_left = pad.dx < -0.5;
    let d_right = pad.dx > 0.5;
    let d_up = pad.dy < -0.5;
    let d_down = pad.dy > 0.5;

    let back = (pad.btn & gamepad_buttons::BACK) != 0;
    let l3 = (pad.btn & gamepad_buttons::LS) != 0;
    let r3 = (pad.btn & gamepad_buttons::RS) != 0;
    let start = (pad.btn & gamepad_buttons::START) != 0;

    // FlipPad uses Xbox face naming (A=south, B=east, X=west, Y=north),
    // while Cemuhook DSU uses Nintendo/physical positions (B=south, A=east, Y=west, X=north).
    let face_south = (pad.btn & gamepad_buttons::A) != 0;
    let face_east = (pad.btn & gamepad_buttons::B) != 0;
    let face_west = (pad.btn & gamepad_buttons::X) != 0;
    let face_north = (pad.btn & gamepad_buttons::Y) != 0;

    let l1 = (pad.btn & gamepad_buttons::LB) != 0;
    let r1 = (pad.btn & gamepad_buttons::RB) != 0;
    let l2_analog = trigger_to_u8(pad.lt, (pad.btn & gamepad_buttons::LT_BTN) != 0);
    let r2_analog = trigger_to_u8(pad.rt, (pad.btn & gamepad_buttons::RT_BTN) != 0);
    let l2 = l2_analog >= 90;
    let r2 = r2_analog >= 90;
    let home = (pad.btn & gamepad_buttons::HOME) != 0;

    // [36]: DLeft, DDown, DRight, DUp, Options, R3, L3, Share (MSB -> LSB).
    pkt[36] = (u8::from(d_left) << 7)
        | (u8::from(d_down) << 6)
        | (u8::from(d_right) << 5)
        | (u8::from(d_up) << 4)
        | (u8::from(start) << 3)
        | (u8::from(r3) << 2)
        | (u8::from(l3) << 1)
        | u8::from(back);

    // [37]: West(Y), South(B), East(A), North(X), R1, L1, R2, L2 (MSB -> LSB).
    pkt[37] = (u8::from(face_west) << 7)
        | (u8::from(face_south) << 6)
        | (u8::from(face_east) << 5)
        | (u8::from(face_north) << 4)
        | (u8::from(r1) << 3)
        | (u8::from(l1) << 2)
        | (u8::from(r2) << 1)
        | u8::from(l2);

    pkt[38] = u8::from(home);
    pkt[39] = 0; // Touch button

    // Sticks: LX, LY (+up), RX, RY (+up); FlipPad uses negative Y for up.
    pkt[40] = axis_to_u8(pad.lx, false);
    pkt[41] = axis_to_u8(pad.ly, true);
    pkt[42] = axis_to_u8(pad.rx, false);
    pkt[43] = axis_to_u8(pad.ry, true);

    // 12 analog buttons at [44..56].
    pkt[44] = if d_left { 255 } else { 0 };
    pkt[45] = if d_down { 255 } else { 0 };
    pkt[46] = if d_right { 255 } else { 0 };
    pkt[47] = if d_up { 255 } else { 0 };
    pkt[48] = if face_west { 255 } else { 0 };
    pkt[49] = if face_south { 255 } else { 0 };
    pkt[50] = if face_east { 255 } else { 0 };
    pkt[51] = if face_north { 255 } else { 0 };
    pkt[52] = if r1 { 255 } else { 0 };
    pkt[53] = if l1 { 255 } else { 0 };
    pkt[54] = r2_analog;
    pkt[55] = l2_analog;

    // [56..68]: 2 x 6-byte empty touch structs (already zeroed).
    // [68..76]: motion timestamp in microseconds (only updated when accel changes).
    pkt[68..76].copy_from_slice(&motion_ts_us.to_le_bytes());

    // [76..88]: acceleration X/Y/Z (f32 LE, in g, clamped to +-32g matching WireCodec/server).
    // Note: FlipPad Android `MotionEngine.kt` transmits calibrated screen-remapped axes
    // (+X right, +Y up, +Z out of screen); passed straight through without altering wire signs.
    // (Cemuhook/Dolphin DS4 reference maps left=+X, down=+Y/up=-Y, fwd=+Z.)
    pkt[76..80].copy_from_slice(&sanitize_f32(motion.ax, 32.0).to_le_bytes());
    pkt[80..84].copy_from_slice(&sanitize_f32(motion.ay, 32.0).to_le_bytes());
    pkt[84..88].copy_from_slice(&sanitize_f32(motion.az, 32.0).to_le_bytes());

    // [88..100]: gyroscope pitch/yaw/roll (f32 LE, in deg/s; pitch+, yaw+, roll+).
    pkt[88..92].copy_from_slice(&sanitize_f32(motion.gx, 4000.0).to_le_bytes());
    pkt[92..96].copy_from_slice(&sanitize_f32(motion.gy, 4000.0).to_le_bytes());
    pkt[96..100].copy_from_slice(&sanitize_f32(motion.gz, 4000.0).to_le_bytes());

    finalize_crc(&mut pkt);
    pkt
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum ClientRequest {
    Version,
    Info(Vec<u8>),
    DataRegister {
        reg_flags: u8,
        slot: u8,
        mac: [u8; 6],
    },
}

fn parse_client_packet(packet: &[u8]) -> Option<ClientRequest> {
    if packet.len() < 20 || &packet[0..4] != DSU_CLIENT_MAGIC {
        return None;
    }
    let version = u16::from_le_bytes([packet[4], packet[5]]);
    if version != DSU_PROTOCOL_VERSION {
        return None;
    }
    let payload_len = usize::from(u16::from_le_bytes([packet[6], packet[7]]));
    let total_len = DSU_HEADER_LEN.checked_add(payload_len)?;
    if payload_len < 4 || total_len != packet.len() {
        return None;
    }
    let expected_crc = u32::from_le_bytes([packet[8], packet[9], packet[10], packet[11]]);
    if crc32_with_zeroed_field(packet) != expected_crc {
        return None;
    }
    let event_type = u32::from_le_bytes([packet[16], packet[17], packet[18], packet[19]]);
    match event_type {
        DSU_MSG_VERSION => Some(ClientRequest::Version),
        DSU_MSG_INFO => {
            if packet.len() < 24 {
                return None;
            }
            let count = i32::from_le_bytes([packet[20], packet[21], packet[22], packet[23]]);
            if !(0..=4).contains(&count) {
                return None;
            }
            let n = count as usize;
            if packet.len() != 24 + n {
                return None;
            }
            let mut seen_mask = 0u8;
            let mut slots = Vec::with_capacity(n);
            for &slot in &packet[24..24 + n] {
                if slot > 3 {
                    return None;
                }
                let bit = 1u8 << slot;
                if (seen_mask & bit) != 0 {
                    continue;
                }
                seen_mask |= bit;
                slots.push(slot);
            }
            Some(ClientRequest::Info(slots))
        }
        DSU_MSG_DATA => {
            if packet.len() != 28 {
                return None;
            }
            let reg_flags = packet[20];
            if (reg_flags & !0x03) != 0 {
                return None;
            }
            let slot = packet[21];
            if (reg_flags & 0x01) != 0 && slot > 3 {
                return None;
            }
            let mut mac = [0u8; 6];
            mac.copy_from_slice(&packet[22..28]);
            Some(ClientRequest::DataRegister {
                reg_flags,
                slot,
                mac,
            })
        }
        _ => None,
    }
}

fn registration_matches_slot0(reg_flags: u8, slot: u8, mac: [u8; 6]) -> bool {
    if reg_flags == 0 {
        return true;
    }
    ((reg_flags & 0x01) != 0 && slot == 0) || ((reg_flags & 0x02) != 0 && mac == DSU_MAC)
}

struct DsuState {
    started_at: Instant,
    clients: HashMap<SocketAddr, Instant>,
    packet_num: u32,
    gamepad: DsuGamepadState,
    last_gamepad_at: Option<Instant>,
    motion: DsuMotionSample,
    last_accel_bits: Option<[u32; 3]>,
    last_motion_at: Option<Instant>,
    last_raw_motion_ts_us: Option<u64>,
    motion_ts_us: u64,
}

impl DsuState {
    fn new() -> Self {
        Self {
            started_at: Instant::now(),
            clients: HashMap::new(),
            packet_num: 0,
            gamepad: DsuGamepadState::default(),
            last_gamepad_at: None,
            motion: DsuMotionSample::default(),
            last_accel_bits: None,
            last_motion_at: None,
            last_raw_motion_ts_us: None,
            motion_ts_us: 0,
        }
    }

    fn prune_expired(&mut self, now: Instant, timeout: Duration) {
        self.clients
            .retain(|_, last_seen| now.saturating_duration_since(*last_seen) < timeout);
    }

    fn register_client(&mut self, addr: SocketAddr, now: Instant, timeout: Duration) {
        self.prune_expired(now, timeout);
        if !self.clients.contains_key(&addr)
            && self.clients.len() >= DSU_MAX_CLIENTS
            && let Some(oldest) = self
                .clients
                .iter()
                .min_by_key(|(_, seen)| **seen)
                .map(|(k, _)| *k)
        {
            self.clients.remove(&oldest);
        }
        self.clients.insert(addr, now);
    }

    fn apply_motion(&mut self, raw: DsuMotionSample, now: Instant) {
        let canon = |v: f32, limit: f32| {
            let s = sanitize_f32(v, limit);
            if s == 0.0 { 0.0 } else { s }
        };
        let sanitized = DsuMotionSample {
            ts_us: raw.ts_us,
            ax: canon(raw.ax, 32.0),
            ay: canon(raw.ay, 32.0),
            az: canon(raw.az, 32.0),
            gx: canon(raw.gx, 4000.0),
            gy: canon(raw.gy, 4000.0),
            gz: canon(raw.gz, 4000.0),
        };
        let accel_bits = [
            sanitized.ax.to_bits(),
            sanitized.ay.to_bits(),
            sanitized.az.to_bits(),
        ];
        // Cemuhook spec: update motion timestamp ONLY when acceleration changes,
        // and enforce monotonic non-regression (unless idle > 1 s for client reconnect).
        if self.last_accel_bits != Some(accel_bits) {
            self.last_accel_bits = Some(accel_bits);
            let reconnected = self
                .last_motion_at
                .is_some_and(|prev| now.saturating_duration_since(prev) > Duration::from_secs(1));
            let host_us = now
                .duration_since(self.started_at)
                .as_micros()
                .min(u128::from(u64::MAX)) as u64;
            let candidate_ts = if sanitized.ts_us > 0 {
                // Detect mismatched clock epochs (e.g. Unix epoch vs monotonic uptime) and fall back cleanly.
                let epoch_jump = self.last_raw_motion_ts_us.is_some_and(|prev| {
                    sanitized.ts_us.abs_diff(prev) > 60_000_000 && !reconnected
                });
                self.last_raw_motion_ts_us = Some(sanitized.ts_us);
                if epoch_jump { host_us } else { sanitized.ts_us }
            } else {
                self.last_raw_motion_ts_us = None;
                host_us
            };
            if self.motion_ts_us == 0 || candidate_ts > self.motion_ts_us || reconnected {
                self.motion_ts_us = candidate_ts;
            }
        }
        self.last_motion_at = Some(now);
        self.motion = sanitized;
    }

    fn reset_inputs_neutral(&mut self) {
        let battery = self.gamepad.battery;
        self.gamepad = DsuGamepadState {
            battery,
            usb: false,
            ..DsuGamepadState::default()
        };
        self.last_gamepad_at = None;
        self.motion = DsuMotionSample::default();
        self.last_accel_bits = None;
        self.last_raw_motion_ts_us = None;
    }

    fn next_data_snapshot(
        &mut self,
        server_id: u32,
        now: Instant,
        timeout: Duration,
    ) -> Option<(Vec<SocketAddr>, [u8; DSU_DATA_PACKET_LEN])> {
        self.prune_expired(now, timeout);
        if self.clients.is_empty() {
            return None;
        }
        let targets: Vec<SocketAddr> = self.clients.keys().copied().collect();
        let pkt_num = self.packet_num;
        self.packet_num = self.packet_num.wrapping_add(1);
        let pkt = encode_data_packet(
            server_id,
            pkt_num,
            &self.gamepad,
            self.motion_ts_us,
            &self.motion,
        );
        Some((targets, pkt))
    }
}

fn lock_unpoison<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(|e| e.into_inner())
}

/// Loopback-only Cemuhook DSU (`v1001`) UDP server handle.
pub struct DsuServer {
    port: u16,
    server_id: u32,
    client_timeout: Duration,
    socket: Arc<UdpSocket>,
    state: Arc<Mutex<DsuState>>,
    closed: Arc<AtomicBool>,
    worker: Mutex<Option<JoinHandle<()>>>,
}

impl std::fmt::Debug for DsuServer {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("DsuServer")
            .field("port", &self.port)
            .field("server_id", &self.server_id)
            .finish_non_exhaustive()
    }
}

impl Drop for DsuServer {
    fn drop(&mut self) {
        self.close();
    }
}

impl DsuServer {
    /// Binds strictly to `127.0.0.1:<port>` (pass `0` for an ephemeral loopback port).
    pub fn start(port: u16) -> io::Result<Self> {
        Self::start_with_timeout(port, DSU_CLIENT_TIMEOUT)
    }

    pub fn start_with_timeout(port: u16, client_timeout: Duration) -> io::Result<Self> {
        let socket = UdpSocket::bind((Ipv4Addr::LOCALHOST, port))?;
        socket.set_read_timeout(Some(DSU_RECV_TIMEOUT))?;
        let bound_port = socket.local_addr()?.port();
        let mut server_id = OsRng.next_u32();
        if server_id == 0 {
            server_id = 0x4650_4453;
        }
        let socket = Arc::new(socket);
        let state = Arc::new(Mutex::new(DsuState::new()));
        let closed = Arc::new(AtomicBool::new(false));

        let worker_sock = Arc::clone(&socket);
        let worker_state = Arc::clone(&state);
        let worker_closed = Arc::clone(&closed);
        let worker = thread::Builder::new()
            .name("flippad-dsu".into())
            .spawn(move || {
                run_dsu_loop(
                    worker_sock,
                    worker_state,
                    worker_closed,
                    server_id,
                    client_timeout,
                );
            })?;

        Ok(Self {
            port: bound_port,
            server_id,
            client_timeout,
            socket,
            state,
            closed,
            worker: Mutex::new(Some(worker)),
        })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    pub fn has_clients(&self) -> bool {
        let mut st = lock_unpoison(&self.state);
        st.prune_expired(Instant::now(), self.client_timeout);
        !st.clients.is_empty()
    }

    pub fn update_motion(&self, sample: DsuMotionSample) {
        if self.closed.load(Ordering::Acquire) {
            return;
        }
        let snapshot = {
            let now = Instant::now();
            let mut st = lock_unpoison(&self.state);
            st.apply_motion(sample, now);
            st.next_data_snapshot(self.server_id, now, self.client_timeout)
        };
        if let Some((targets, pkt)) = snapshot {
            for addr in targets {
                if let Err(err) = self.socket.send_to(&pkt, addr)
                    && err.kind() == io::ErrorKind::ConnectionReset
                {
                    lock_unpoison(&self.state).clients.remove(&addr);
                }
            }
        }
    }

    pub fn update_gamepad(&self, pad: DsuGamepadState) {
        if self.closed.load(Ordering::Acquire) {
            return;
        }
        let snapshot = {
            let now = Instant::now();
            let mut st = lock_unpoison(&self.state);
            st.gamepad = pad;
            st.last_gamepad_at = Some(now);
            st.next_data_snapshot(self.server_id, now, self.client_timeout)
        };
        if let Some((targets, pkt)) = snapshot {
            for addr in targets {
                if let Err(err) = self.socket.send_to(&pkt, addr)
                    && err.kind() == io::ErrorKind::ConnectionReset
                {
                    lock_unpoison(&self.state).clients.remove(&addr);
                }
            }
        }
    }

    /// Resets DSU gamepad axes/buttons/motion to neutral (preserving battery level)
    /// and pushes one neutral snapshot to all active local subscribers.
    pub fn reset_all(&self) {
        if self.closed.load(Ordering::Acquire) {
            return;
        }
        let snapshot = {
            let now = Instant::now();
            let mut st = lock_unpoison(&self.state);
            st.reset_inputs_neutral();
            st.next_data_snapshot(self.server_id, now, self.client_timeout)
        };
        if let Some((targets, pkt)) = snapshot {
            for addr in targets {
                if let Err(err) = self.socket.send_to(&pkt, addr)
                    && err.kind() == io::ErrorKind::ConnectionReset
                {
                    lock_unpoison(&self.state).clients.remove(&addr);
                }
            }
        }
    }

    pub fn close(&self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        let handle = lock_unpoison(&self.worker).take();
        if let Some(join) = handle
            && thread::current().id() != join.thread().id()
        {
            let _ = join.join();
        }
    }
}

fn run_dsu_loop(
    socket: Arc<UdpSocket>,
    state: Arc<Mutex<DsuState>>,
    closed: Arc<AtomicBool>,
    server_id: u32,
    client_timeout: Duration,
) {
    let mut buf = [0u8; DSU_MAX_PACKET_BYTES];
    let mut last_prune = Instant::now();

    while !closed.load(Ordering::Acquire) {
        match socket.recv_from(&mut buf) {
            Ok((len, peer)) => {
                if !peer.ip().is_loopback() {
                    continue;
                }
                let Some(req) = parse_client_packet(&buf[..len]) else {
                    continue;
                };
                let now = Instant::now();
                match req {
                    ClientRequest::Version => {
                        let pkt = encode_version_packet(server_id);
                        let _ = socket.send_to(&pkt, peer);
                    }
                    ClientRequest::Info(slots) => {
                        let pad = lock_unpoison(&state).gamepad;
                        for slot in slots {
                            let pkt = encode_info_packet(server_id, slot, &pad);
                            let _ = socket.send_to(&pkt, peer);
                        }
                    }
                    ClientRequest::DataRegister {
                        reg_flags,
                        slot,
                        mac,
                    } => {
                        if !registration_matches_slot0(reg_flags, slot, mac) {
                            continue;
                        }
                        let pkt = {
                            let mut st = lock_unpoison(&state);
                            st.register_client(peer, now, client_timeout);
                            let pkt_num = st.packet_num;
                            st.packet_num = st.packet_num.wrapping_add(1);
                            encode_data_packet(
                                server_id,
                                pkt_num,
                                &st.gamepad,
                                st.motion_ts_us,
                                &st.motion,
                            )
                        };
                        let _ = socket.send_to(&pkt, peer);
                    }
                }
            }
            Err(ref e)
                if e.kind() == io::ErrorKind::WouldBlock
                    || e.kind() == io::ErrorKind::TimedOut
                    || e.kind() == io::ErrorKind::ConnectionReset => {}
            Err(_) => {
                if closed.load(Ordering::Acquire) {
                    break;
                }
                thread::sleep(Duration::from_millis(5));
            }
        }
        let now = Instant::now();
        if now.duration_since(last_prune) >= DSU_EXPIRY_POLL_INTERVAL {
            let stale_snapshot = {
                let mut st = lock_unpoison(&state);
                st.prune_expired(now, client_timeout);
                let gamepad_stale = st.last_gamepad_at.is_some_and(|last| {
                    now.saturating_duration_since(last) >= Duration::from_secs(1)
                });
                let non_neutral = st.gamepad.btn != 0
                    || st.gamepad.lx != 0.0
                    || st.gamepad.ly != 0.0
                    || st.gamepad.rx != 0.0
                    || st.gamepad.ry != 0.0
                    || st.gamepad.lt != 0.0
                    || st.gamepad.rt != 0.0
                    || st.gamepad.dx != 0.0
                    || st.gamepad.dy != 0.0;
                if gamepad_stale && non_neutral {
                    st.reset_inputs_neutral();
                    st.next_data_snapshot(server_id, now, client_timeout)
                } else {
                    None
                }
            };
            if let Some((targets, pkt)) = stale_snapshot {
                for addr in targets {
                    let _ = socket.send_to(&pkt, addr);
                }
            }
            last_prune = now;
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn build_client_request(client_id: u32, event_type: u32, payload: &[u8]) -> Vec<u8> {
        let len = (4 + payload.len()) as u16;
        let mut pkt = Vec::with_capacity(20 + payload.len());
        pkt.extend_from_slice(DSU_CLIENT_MAGIC);
        pkt.extend_from_slice(&DSU_PROTOCOL_VERSION.to_le_bytes());
        pkt.extend_from_slice(&len.to_le_bytes());
        pkt.extend_from_slice(&[0, 0, 0, 0]);
        pkt.extend_from_slice(&client_id.to_le_bytes());
        pkt.extend_from_slice(&event_type.to_le_bytes());
        pkt.extend_from_slice(payload);
        finalize_crc(&mut pkt);
        pkt
    }

    #[test]
    fn crc32_ieee_matches_known_vector() {
        assert_eq!(crc32_ieee(b"123456789"), 0xCBF4_3926);
        assert_eq!(crc32_ieee(b""), 0x0000_0000);
    }

    #[test]
    fn packet_lengths_offsets_and_motion_timestamp_rule() {
        let server_id = 0x1122_3344;
        let ver = encode_version_packet(server_id);
        assert_eq!(ver.len(), 24);
        assert_eq!(&ver[0..4], b"DSUS");
        assert_eq!(u16::from_le_bytes([ver[4], ver[5]]), 1001);
        assert_eq!(u16::from_le_bytes([ver[6], ver[7]]), 8);
        assert_eq!(
            u32::from_le_bytes([ver[16], ver[17], ver[18], ver[19]]),
            DSU_MSG_VERSION
        );
        assert_eq!(u16::from_le_bytes([ver[20], ver[21]]), 1001);
        assert_eq!(
            u32::from_le_bytes([ver[8], ver[9], ver[10], ver[11]]),
            crc32_with_zeroed_field(&ver)
        );

        let pad = DsuGamepadState {
            lx: -1.0,
            ly: -1.0, // FlipPad up -> DSU 255
            rx: 0.0,
            ry: 1.0, // FlipPad down -> DSU 0
            lt: 0.5,
            rt: 1.0,
            dx: -1.0,
            dy: 1.0,
            btn: gamepad_buttons::A | gamepad_buttons::START | gamepad_buttons::HOME,
            battery: Some(85),
            usb: true,
        };

        let info0 = encode_info_packet(server_id, 0, &pad);
        assert_eq!(info0.len(), 32);
        assert_eq!(u16::from_le_bytes([info0[6], info0[7]]), 16);
        assert_eq!(info0[20], 0);
        assert_eq!(info0[21], 2); // connected
        assert_eq!(info0[22], 2); // full gyro
        assert_eq!(info0[23], 1); // USB
        assert_eq!(&info0[24..30], &DSU_MAC);
        assert_eq!(info0[30], 0x05);

        let info1 = encode_info_packet(server_id, 1, &pad);
        assert_eq!(info1.len(), 32);
        assert_eq!(info1[20], 1);
        assert_eq!(info1[21], 0); // disconnected

        let motion = DsuMotionSample {
            ts_us: 123_456,
            ax: 0.1,
            ay: -0.2,
            az: 0.98,
            gx: 12.5,
            gy: -34.0,
            gz: 5.25,
        };
        let data = encode_data_packet(server_id, 7, &pad, motion.ts_us, &motion);
        assert_eq!(data.len(), 100);
        assert_eq!(u16::from_le_bytes([data[6], data[7]]), 84);
        assert_eq!(
            u32::from_le_bytes([data[16], data[17], data[18], data[19]]),
            DSU_MSG_DATA
        );
        assert_eq!(data[31], 1);
        assert_eq!(
            u32::from_le_bytes([data[32], data[33], data[34], data[35]]),
            7
        );
        // DLeft(bit7) | DDown(bit6) | Options/Start(bit3)
        assert_eq!(data[36], 0b1100_1000);
        // South/A->bit6 | R2(bit1) | L2(bit0)
        assert_eq!(data[37], 0b0100_0011);
        assert_eq!(data[38], 1); // HOME
        assert_eq!(&data[40..44], &[0, 255, 128, 0]);
        assert_eq!(data[44], 255); // DLeft analog
        assert_eq!(data[45], 255); // DDown analog
        assert_eq!(data[49], 255); // South analog
        assert_eq!(data[54], 255); // R2 analog
        assert_eq!(data[55], 128); // L2 analog
        assert_eq!(
            u64::from_le_bytes([
                data[68], data[69], data[70], data[71], data[72], data[73], data[74], data[75]
            ]),
            123_456
        );
        assert_eq!(
            f32::from_le_bytes([data[76], data[77], data[78], data[79]]),
            0.1
        );
        assert_eq!(
            f32::from_le_bytes([data[88], data[89], data[90], data[91]]),
            12.5
        );
        assert_eq!(
            u32::from_le_bytes([data[8], data[9], data[10], data[11]]),
            crc32_with_zeroed_field(&data)
        );

        // Motion timestamp rule: gyro-only change does NOT advance motion_ts_us.
        let mut st = DsuState::new();
        let t0 = Instant::now();
        st.apply_motion(
            DsuMotionSample {
                ts_us: 1_000,
                ax: 0.0,
                ay: 0.0,
                az: 1.0,
                gx: 1.0,
                gy: 0.0,
                gz: 0.0,
            },
            t0,
        );
        assert_eq!(st.motion_ts_us, 1_000);
        st.apply_motion(
            DsuMotionSample {
                ts_us: 2_000,
                ax: 0.0,
                ay: 0.0,
                az: 1.0,
                gx: 45.0,
                gy: -10.0,
                gz: 3.0,
            },
            t0 + Duration::from_millis(10),
        );
        assert_eq!(st.motion_ts_us, 1_000);
        assert_eq!(st.motion.gx, 45.0);
        st.apply_motion(
            DsuMotionSample {
                ts_us: 3_000,
                ax: 0.05,
                ay: 0.0,
                az: 1.0,
                gx: 45.0,
                gy: -10.0,
                gz: 3.0,
            },
            t0 + Duration::from_millis(20),
        );
        assert_eq!(st.motion_ts_us, 3_000);

        // Out-of-order motion packet with smaller ts_us MUST NOT regress motion_ts_us.
        st.apply_motion(
            DsuMotionSample {
                ts_us: 2_500,
                ax: 0.12,
                ay: 0.0,
                az: 1.0,
                gx: 1.0,
                gy: 0.0,
                gz: 0.0,
            },
            t0 + Duration::from_millis(25),
        );
        assert_eq!(st.motion_ts_us, 3_000);

        // After >1 s idle (client reconnect/restart), smaller ts_us resets cleanly.
        st.apply_motion(
            DsuMotionSample {
                ts_us: 500,
                ax: 0.2,
                ay: 0.0,
                az: 1.0,
                gx: 0.0,
                gy: 0.0,
                gz: 0.0,
            },
            t0 + Duration::from_millis(1_500),
        );
        assert_eq!(st.motion_ts_us, 500);

        // 5s expiry constant check.
        let addr: SocketAddr = "127.0.0.1:45000".parse().unwrap_or_else(|_| unreachable!());
        st.register_client(addr, t0, DSU_CLIENT_TIMEOUT);
        assert_eq!(st.clients.len(), 1);
        st.prune_expired(t0 + Duration::from_secs(4), DSU_CLIENT_TIMEOUT);
        assert_eq!(st.clients.len(), 1);
        st.prune_expired(t0 + Duration::from_secs(5), DSU_CLIENT_TIMEOUT);
        assert!(st.clients.is_empty());
    }

    #[test]
    fn loopback_udp_round_trip_bad_crc_and_expiry() -> io::Result<()> {
        let srv = DsuServer::start_with_timeout(0, Duration::from_millis(150))?;
        let dsu_addr = SocketAddr::from((Ipv4Addr::LOCALHOST, srv.port()));
        let client = UdpSocket::bind((Ipv4Addr::LOCALHOST, 0))?;
        client.set_read_timeout(Some(Duration::from_millis(400)))?;

        // 1. Bad CRC MUST be rejected silently.
        let mut bad = build_client_request(1, DSU_MSG_VERSION, &[]);
        bad[8] ^= 0xFF;
        client.send_to(&bad, dsu_addr)?;
        let mut buf = [0u8; 256];
        client.set_read_timeout(Some(Duration::from_millis(120)))?;
        assert!(client.recv_from(&mut buf).is_err());

        // 2. Version handshake (24B).
        client.set_read_timeout(Some(Duration::from_millis(400)))?;
        client.send_to(&build_client_request(1, DSU_MSG_VERSION, &[]), dsu_addr)?;
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 24);
        assert_eq!(&buf[0..4], b"DSUS");
        assert_eq!(u16::from_le_bytes([buf[20], buf[21]]), 1001);

        // 3. Info request for slot 0 (32B).
        let info_req = build_client_request(1, DSU_MSG_INFO, &[1, 0, 0, 0, 0]);
        client.send_to(&info_req, dsu_addr)?;
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 32);
        assert_eq!(buf[21], 2);
        assert_eq!(&buf[24..30], &DSU_MAC);

        // 4. Register for slot 0 data (100B immediate snapshot + update push).
        let reg = build_client_request(1, DSU_MSG_DATA, &[1, 0, 0, 0, 0, 0, 0, 0]);
        client.send_to(&reg, dsu_addr)?;
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 100);
        assert!(srv.has_clients());

        srv.update_motion(DsuMotionSample {
            ts_us: 99_000,
            ax: 0.25,
            ay: -0.5,
            az: 0.75,
            gx: 10.0,
            gy: 20.0,
            gz: -30.0,
        });
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 100);
        assert_eq!(
            f32::from_le_bytes([buf[76], buf[77], buf[78], buf[79]]),
            0.25
        );
        assert_eq!(
            f32::from_le_bytes([buf[96], buf[97], buf[98], buf[99]]),
            -30.0
        );

        // Verify reset_all clears stuck buttons/axes and emits neutral snapshot.
        srv.update_gamepad(DsuGamepadState {
            lx: 1.0,
            btn: gamepad_buttons::A,
            battery: Some(77),
            usb: true,
            ..DsuGamepadState::default()
        });
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 100);
        assert_eq!(buf[37] & 0b0100_0000, 0b0100_0000);
        srv.reset_all();
        let (n, _) = client.recv_from(&mut buf)?;
        assert_eq!(n, 100);
        assert_eq!(buf[37], 0);
        assert_eq!(buf[40], 128);
        assert_eq!(buf[23], 2); // usb=false after reset
        assert_eq!(buf[30], 0x04); // battery 77 preserved

        // 5. After timeout expires, client stops receiving updates.
        thread::sleep(Duration::from_millis(220));
        assert!(!srv.has_clients());
        srv.update_motion(DsuMotionSample {
            ts_us: 100_000,
            ax: 0.5,
            ay: 0.0,
            az: 0.5,
            gx: 0.0,
            gy: 0.0,
            gz: 0.0,
        });
        client.set_read_timeout(Some(Duration::from_millis(100)))?;
        assert!(client.recv_from(&mut buf).is_err());

        // Strict validation: trailing bytes, out-of-range slot, and bad reg_flags rejected.
        let mut trailing = build_client_request(1, DSU_MSG_INFO, &[1, 0, 0, 0, 0, 0xFF]);
        assert!(parse_client_packet(&trailing).is_none());
        trailing = build_client_request(1, DSU_MSG_INFO, &[1, 0, 0, 0, 4]);
        assert!(parse_client_packet(&trailing).is_none());
        let dup = build_client_request(1, DSU_MSG_INFO, &[4, 0, 0, 0, 0, 0, 0, 0]);
        assert_eq!(
            parse_client_packet(&dup),
            Some(ClientRequest::Info(vec![0]))
        );
        let bad_flags = build_client_request(1, DSU_MSG_DATA, &[0x80, 0, 0, 0, 0, 0, 0, 0]);
        assert!(parse_client_packet(&bad_flags).is_none());

        srv.close();
        Ok(())
    }
}
