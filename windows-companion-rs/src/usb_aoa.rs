//! Android Open Accessory (AOA 1.0 / 2.0) direct USB host transport.
//!
//! Enables zero-USB-Debugging, zero-USB-Tethering, zero-Root wired connections
//! between the Android FlipPad app and the Windows Companion over USB Bulk
//! IN/OUT endpoints using pure-Rust `nusb` (WinUSB on Windows).

use std::collections::{HashMap, HashSet};
use std::time::{Duration, Instant};

use nusb::descriptors::TransferType;
use nusb::transfer::{
    Buffer, Bulk, ControlIn, ControlOut, ControlType, Direction, In, Out, Recipient,
};
use nusb::{DeviceInfo, Endpoint, Interface};

/// Google USB Vendor ID used by Android devices once switched into AOA mode.
pub const AOA_VID: u16 = 0x18D1;

/// Android Open Accessory Product IDs under Google VID `0x18D1`:
/// - `0x2D00`: Accessory
/// - `0x2D01`: Accessory + ADB
/// - `0x2D04`: Accessory + Audio
/// - `0x2D05`: Accessory + Audio + ADB
pub const AOA_PIDS: [u16; 4] = [0x2D00, 0x2D01, 0x2D04, 0x2D05];

/// AOA EP0 vendor control request: query supported AOA protocol version (IN, 2 bytes LE).
pub const AOA_REQ_GET_PROTOCOL: u8 = 51;
/// AOA EP0 vendor control request: send identifying UTF-8 NUL-terminated string (OUT, index 0..=5).
pub const AOA_REQ_SEND_STRING: u8 = 52;
/// AOA EP0 vendor control request: switch Android device into Accessory mode (OUT, 0 bytes).
pub const AOA_REQ_START: u8 = 53;

/// FlipPad AOA identity strings (must match `android/app/src/main/res/xml/accessory_filter.xml`).
/// Index 3 (`version`) is mandatory on Android <= 10 to avoid Settings/SystemUI crashes.
pub const AOA_STRINGS: [(u16, &str); 6] = [
    (0, "FlipPad"),
    (1, "FlipPad Companion"),
    (2, "FlipPad Direct USB Controller"),
    (3, "1.0"),
    (4, "flippad://connect"),
    (5, "FLIPPAD-AOA-01"),
];

/// Recommended 16 KiB read buffer size matching Android `f_accessory` transfer framing.
pub const AOA_READ_BUFFER_BYTES: usize = 16_384;

/// Timeout for EP0 AOA control transfers during accessory handshake.
const CONTROL_TIMEOUT: Duration = Duration::from_millis(800);

/// Cooldown before retrying an AOA handshake on the same non-AOA device.
const SWITCH_COOLDOWN: Duration = Duration::from_secs(5);
const MAX_SWITCH_COOLDOWN: Duration = Duration::from_secs(300);

/// Known Android smartphone/tablet OEM USB Vendor IDs so we never probe keyboards,
/// mice, audio interfaces, or hubs with vendor-specific EP0 requests.
const ANDROID_OEM_VIDS: &[u16] = &[
    0x18D1, // Google / Pixel / AOSP
    0x04E8, // Samsung
    0x2717, // Xiaomi
    0x2A70, // OnePlus
    0x22D9, // OPPO / Realme
    0x2D95, // Vivo
    0x22B8, // Motorola
    0x054C, // Sony
    0x1004, // LG
    0x12D1, // Huawei
    0x351B, // Honor
    0x0B05, // ASUS
    0x2B4C, // Nothing
    0x17EF, // Lenovo
    0x0E8D, // MediaTek / Transsion / Tecno / Infinix
    0x05C6, // Qualcomm Reference / OEMs
    0x0BB4, // HTC
    0x0421, // Nokia / HMD
    0x19D2, // ZTE / Nubia
    0x2AE5, // Fairphone
    0x2E17, // Essential
    0x1532, // Razer Phone
    0x2916, // Yota / misc Android
];

/// Returns `true` if `(vid, pid)` is an Android device already enumerated in AOA mode.
pub fn is_aoa_device(vid: u16, pid: u16) -> bool {
    vid == AOA_VID && AOA_PIDS.contains(&pid)
}

/// Returns `true` if `vid` belongs to a known Android OEM (and is not already an AOA PID).
pub fn is_candidate_android_vid(vid: u16) -> bool {
    ANDROID_OEM_VIDS.contains(&vid)
}

/// Encodes an AOA identifying string as UTF-8 bytes with a trailing NUL terminator (`\0`).
pub fn encode_aoa_string(value: &str) -> Vec<u8> {
    let mut bytes = Vec::with_capacity(value.len().saturating_add(1));
    bytes.extend_from_slice(value.as_bytes());
    bytes.push(0);
    bytes
}

/// Parses the 2-byte little-endian AOA protocol version returned by request `51`.
/// Returns `Some(version)` only when `version >= 1`.
pub fn parse_aoa_protocol_version(bytes: &[u8]) -> Option<u16> {
    if bytes.len() < 2 {
        return None;
    }
    let version = u16::from_le_bytes([bytes[0], bytes[1]]);
    if version >= 1 { Some(version) } else { None }
}

/// Strips control characters and caps length for safe inclusion in keys and logs.
fn sanitize_usb_text(raw: &str, max_chars: usize) -> String {
    raw.chars()
        .filter(|c| !c.is_control())
        .take(max_chars)
        .collect::<String>()
        .trim()
        .to_string()
}

/// Returns `true` if a non-AOA USB device class is obviously a non-phone peripheral
/// (audio, HID, printer, mass storage, hub, video) so we avoid probing keyboards/mice/SSDs.
fn is_excluded_usb_class(class: u8) -> bool {
    matches!(class, 0x01 | 0x03 | 0x07 | 0x08 | 0x09 | 0x0E)
}

/// Rounds `target` up to a non-zero multiple of `max_packet_size` (minimum `AOA_READ_BUFFER_BYTES`).
/// `nusb` requires Bulk IN transfer sizes to be a non-zero multiple of the endpoint's max packet size.
pub fn align_read_len(target: usize, max_packet_size: usize) -> usize {
    let mps = max_packet_size.clamp(64, 1024);
    let base = target.max(AOA_READ_BUFFER_BYTES);
    let rem = base % mps;
    if rem == 0 {
        base
    } else {
        base.saturating_add(mps.saturating_sub(rem))
    }
}

/// Returns `true` when an outbound Bulk OUT transfer length is an exact non-zero
/// multiple of the endpoint's `max_packet_size`, requiring a Zero-Length Packet (ZLP)
/// so Android's `f_accessory` driver terminates `read()` immediately without stalling.
pub fn needs_zlp(frame_len: usize, out_max_packet_size: usize) -> bool {
    frame_len > 0 && out_max_packet_size > 0 && frame_len.is_multiple_of(out_max_packet_size)
}

/// Stable deduplication key for a connected USB device.
/// Prefers serial number, then physical `bus_id` + `port_chain` (stable across re-enumeration).
pub fn device_key(info: &DeviceInfo) -> String {
    let serial = sanitize_usb_text(info.serial_number().unwrap_or(""), 128);
    if !serial.is_empty() {
        return format!(
            "{:04x}:{:04x}:{serial}",
            info.vendor_id(),
            info.product_id()
        );
    }
    let ports = info.port_chain();
    if !ports.is_empty() {
        let chain: String = ports
            .iter()
            .map(u8::to_string)
            .collect::<Vec<_>>()
            .join(".");
        format!(
            "{:04x}:{:04x}:bus{}-port{chain}",
            info.vendor_id(),
            info.product_id(),
            info.bus_id()
        )
    } else {
        format!(
            "{:04x}:{:04x}:bus{}-addr{}",
            info.vendor_id(),
            info.product_id(),
            info.bus_id(),
            info.device_address()
        )
    }
}

/// Opened AOA Bulk IN / Bulk OUT endpoints ready for full-duplex framed I/O.
pub struct AoaEndpoints {
    /// Kept alive so the claimed USB interface remains open for the session lifetime.
    pub _interface: Interface,
    pub ep_in: Endpoint<Bulk, In>,
    pub ep_out: Endpoint<Bulk, Out>,
    pub read_len: usize,
    pub out_mps: usize,
    pub label: String,
}

/// Result of a single AOA scan pass.
pub struct AoaScanResult {
    /// Connected devices currently enumerated in AOA mode that do not yet have an active session.
    pub ready_devices: Vec<DeviceInfo>,
    /// Number of newly detected Android devices that accepted the AOA switch handshake.
    pub switched_count: usize,
    /// Total number of AOA devices currently visible on the USB bus.
    pub total_aoa_visible: usize,
    /// All AOA device keys currently visible on the USB bus (used to prune failure trackers).
    pub visible_aoa_keys: HashSet<String>,
}

/// Attempts the standard AOA 1.0/2.0 EP0 control handshake (`51` -> `52` x6 -> `53`)
/// to transition a normal Android device into Google Accessory mode (`0x18D1:0x2D00/2D01`).
pub async fn switch_device_to_aoa(dev_info: &DeviceInfo) -> Result<u16, String> {
    let device = dev_info.open().await.map_err(|e| {
        format!(
            "open {:04x}:{:04x} failed: {e}",
            dev_info.vendor_id(),
            dev_info.product_id()
        )
    })?;

    // Ensure configuration is active before claiming an interface on normal Android devices.
    let active_cfg = match device.active_configuration() {
        Ok(c) => Some(c),
        Err(_) => {
            if device.set_configuration(1).await.is_ok() {
                device.active_configuration().ok()
            } else {
                None
            }
        }
    };

    // On Windows (WinUSB), nusb 0.2 exposes EP0 control transfers on a claimed Interface handle
    // rather than on Device. Claiming interface 0 (or the first available interface) works
    // across normal Android MTP/PTP/ADB modes and is dropped immediately after AOA START.
    #[cfg(windows)]
    let iface = {
        let iface_num = active_cfg
            .as_ref()
            .and_then(|cfg| {
                cfg.interface_alt_settings()
                    .next()
                    .map(|a| a.interface_number())
            })
            .unwrap_or(0);
        device
            .claim_interface(iface_num)
            .await
            .map_err(|e| format!("claim_interface({iface_num}) for AOA failed: {e}"))?
    };
    #[cfg(not(windows))]
    let _ = active_cfg;
    #[cfg(not(windows))]
    let iface = &device;

    let proto_bytes = iface
        .control_in(
            ControlIn {
                control_type: ControlType::Vendor,
                recipient: Recipient::Device,
                request: AOA_REQ_GET_PROTOCOL,
                value: 0,
                index: 0,
                length: 2,
            },
            CONTROL_TIMEOUT,
        )
        .await
        .map_err(|e| format!("AOA GET_PROTOCOL failed: {e}"))?;

    let version = parse_aoa_protocol_version(&proto_bytes)
        .ok_or_else(|| format!("AOA unsupported (protocol bytes: {proto_bytes:?})"))?;

    for &(index, text) in &AOA_STRINGS {
        let payload = encode_aoa_string(text);
        iface
            .control_out(
                ControlOut {
                    control_type: ControlType::Vendor,
                    recipient: Recipient::Device,
                    request: AOA_REQ_SEND_STRING,
                    value: 0,
                    index,
                    data: &payload,
                },
                CONTROL_TIMEOUT,
            )
            .await
            .map_err(|e| format!("AOA SEND_STRING[{index}] failed: {e}"))?;
    }

    iface
        .control_out(
            ControlOut {
                control_type: ControlType::Vendor,
                recipient: Recipient::Device,
                request: AOA_REQ_START,
                value: 0,
                index: 0,
                data: &[],
            },
            CONTROL_TIMEOUT,
        )
        .await
        .map_err(|e| format!("AOA START failed: {e}"))?;

    Ok(version)
}

/// Opens an already-enumerated AOA device (`0x18D1:0x2D00/2D01/2D04/2D05`), claims its
/// Accessory interface, and returns the Bulk IN and Bulk OUT endpoints.
pub async fn open_aoa_endpoints(dev_info: &DeviceInfo) -> Result<AoaEndpoints, String> {
    let device = dev_info.open().await.map_err(|e| {
        format!(
            "open AOA device {:04x}:{:04x} failed: {e}",
            dev_info.vendor_id(),
            dev_info.product_id()
        )
    })?;

    let cfg = match device.active_configuration() {
        Ok(c) => c,
        Err(_) => {
            device
                .set_configuration(1)
                .await
                .map_err(|e| format!("set_configuration(1) failed: {e}"))?;
            device
                .active_configuration()
                .map_err(|e| format!("active_configuration failed: {e}"))?
        }
    };

    let mut preferred: Option<(u8, u8, u8, usize, usize)> = None;
    for alt in cfg.interface_alt_settings() {
        if alt.alternate_setting() != 0 {
            continue;
        }
        // Official AOA Accessory interface: vendor-specific class 0xFF / subclass 0xFF / protocol 0x00.
        // Never claim ADB (0xFF / 0x42 / 0x01) or unrelated interfaces on composite PIDs.
        if !(alt.class() == 0xFF && alt.subclass() == 0xFF && alt.protocol() == 0x00) {
            continue;
        }
        let mut bulk_in: Option<(u8, usize)> = None;
        let mut bulk_out: Option<(u8, usize)> = None;
        for ep in alt.endpoints() {
            if ep.transfer_type() == TransferType::Bulk {
                match ep.direction() {
                    Direction::In => {
                        if bulk_in.is_none() {
                            bulk_in = Some((ep.address(), ep.max_packet_size()));
                        }
                    }
                    Direction::Out => {
                        if bulk_out.is_none() {
                            bulk_out = Some((ep.address(), ep.max_packet_size()));
                        }
                    }
                }
            }
        }
        if let (Some((in_addr, in_mps)), Some((out_addr, out_mps))) = (bulk_in, bulk_out) {
            preferred = Some((
                alt.interface_number(),
                in_addr,
                out_addr,
                in_mps,
                out_mps.clamp(64, 1024),
            ));
            break;
        }
    }

    let (iface_num, in_addr, out_addr, in_mps, out_mps) = preferred.ok_or_else(|| {
        String::from("No official AOA (0xFF/0xFF/0x00) Bulk IN/OUT interface found")
    })?;

    let interface = device
        .claim_interface(iface_num)
        .await
        .map_err(|e| format!("claim_interface({iface_num}) failed: {e}"))?;

    let ep_in = interface
        .endpoint::<Bulk, In>(in_addr)
        .map_err(|e| format!("open Bulk IN 0x{in_addr:02x} failed: {e}"))?;
    let ep_out = interface
        .endpoint::<Bulk, Out>(out_addr)
        .map_err(|e| format!("open Bulk OUT 0x{out_addr:02x} failed: {e}"))?;

    let read_len = align_read_len(AOA_READ_BUFFER_BYTES, in_mps);
    let label = dev_info
        .product_string()
        .map(|s| sanitize_usb_text(s, 64))
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| {
            format!(
                "USB-AOA {:04x}:{:04x}",
                dev_info.vendor_id(),
                dev_info.product_id()
            )
        });

    Ok(AoaEndpoints {
        _interface: interface,
        ep_in,
        ep_out,
        read_len,
        out_mps,
        label,
    })
}

/// Scans connected USB devices:
/// 1. Collects AOA-mode devices not yet in `active_keys`.
/// 2. Attempts AOA switch handshake on candidate Android OEM devices outside their cooldown window.
pub async fn scan_and_switch_aoa(
    cooldowns: &mut HashMap<String, Instant>,
    active_keys: &HashSet<String>,
) -> Result<AoaScanResult, String> {
    let devices: Vec<DeviceInfo> = nusb::list_devices()
        .await
        .map_err(|e| format!("USB list_devices failed: {e}"))?
        .collect();

    let now = Instant::now();
    cooldowns.retain(|_, until| *until > now);

    let mut ready_devices = Vec::new();
    let mut switched_count = 0usize;
    let mut total_aoa_visible = 0usize;
    let mut visible_aoa_keys = HashSet::new();
    let mut candidates = Vec::new();

    for info in devices {
        let vid = info.vendor_id();
        let pid = info.product_id();
        let key = device_key(&info);

        if is_aoa_device(vid, pid) {
            total_aoa_visible = total_aoa_visible.saturating_add(1);
            visible_aoa_keys.insert(key.clone());
            if !active_keys.contains(&key) {
                ready_devices.push(info);
            }
            continue;
        }

        if !is_candidate_android_vid(vid) || is_excluded_usb_class(info.class()) {
            continue;
        }
        if cooldowns.get(&key).is_some_and(|until| *until > now) {
            continue;
        }
        candidates.push((key, info));
    }

    // Probe candidate Android OEM devices after collecting all already-ready AOA devices
    // so slow EP0 timeouts never delay ready AOA enumeration.
    for (key, info) in candidates {
        let backoff = if cooldowns.contains_key(&key) {
            MAX_SWITCH_COOLDOWN
        } else {
            SWITCH_COOLDOWN
        };
        cooldowns.insert(key.clone(), now + backoff);
        if switch_device_to_aoa(&info).await.is_ok() {
            switched_count = switched_count.saturating_add(1);
        } else {
            cooldowns.insert(key, now + MAX_SWITCH_COOLDOWN);
        }
    }

    Ok(AoaScanResult {
        ready_devices,
        switched_count,
        total_aoa_visible,
        visible_aoa_keys,
    })
}

/// Allocates a Bulk IN `Buffer` of `read_len` bytes ready for `ep_in.submit(...)`.
pub fn make_bulk_in_buffer(read_len: usize) -> Buffer {
    let mut buf = Buffer::new(read_len);
    buf.set_requested_len(read_len);
    buf
}

/// Reuses a completed Bulk IN `Buffer` without reallocating 16 KiB on every packet.
pub fn reuse_bulk_in_buffer(mut buf: Buffer, read_len: usize) -> Buffer {
    buf.clear();
    buf.set_requested_len(read_len);
    buf
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::protocol::{FrameDecoder, MAX_FRAME_SIZE, encode_frame};
    use serde_json::json;

    #[test]
    fn aoa_pid_detection_matches_official_spec() {
        assert!(is_aoa_device(0x18D1, 0x2D00));
        assert!(is_aoa_device(0x18D1, 0x2D01));
        assert!(is_aoa_device(0x18D1, 0x2D04));
        assert!(is_aoa_device(0x18D1, 0x2D05));
        assert!(!is_aoa_device(0x18D1, 0x4EE7)); // Pixel normal MTP/ADB PID
        assert!(!is_aoa_device(0x04E8, 0x2D00)); // Wrong VID
    }

    #[test]
    fn oem_vid_filter_accepts_android_oems_and_rejects_random_peripherals() {
        assert!(is_candidate_android_vid(0x18D1)); // Google
        assert!(is_candidate_android_vid(0x04E8)); // Samsung
        assert!(is_candidate_android_vid(0x2717)); // Xiaomi
        assert!(is_candidate_android_vid(0x2A70)); // OnePlus
        assert!(!is_candidate_android_vid(0x046D)); // Logitech mouse/keyboard
        assert!(!is_candidate_android_vid(0x8086)); // Intel hub
    }

    #[test]
    fn aoa_string_encoding_is_nul_terminated_and_matches_filter() {
        assert_eq!(AOA_STRINGS[0], (0, "FlipPad"));
        assert_eq!(AOA_STRINGS[1], (1, "FlipPad Companion"));
        assert_eq!(AOA_STRINGS[3], (3, "1.0"));
        assert_eq!(encode_aoa_string("FlipPad"), b"FlipPad\0");
        assert_eq!(encode_aoa_string("1.0"), b"1.0\0");
    }

    #[test]
    fn protocol_version_parser_handles_aoa_1_and_2() {
        assert_eq!(parse_aoa_protocol_version(&[1, 0]), Some(1));
        assert_eq!(parse_aoa_protocol_version(&[2, 0]), Some(2));
        assert_eq!(parse_aoa_protocol_version(&[0, 0]), None);
        assert_eq!(parse_aoa_protocol_version(&[1]), None);
        assert_eq!(parse_aoa_protocol_version(&[]), None);
    }

    #[test]
    fn align_read_len_always_returns_valid_mps_multiple() {
        assert_eq!(align_read_len(16_384, 512), 16_384);
        assert_eq!(align_read_len(16_384, 1024), 16_384);
        assert_eq!(align_read_len(16_384, 64), 16_384);
        assert_eq!(align_read_len(100, 512), 16_384);
        assert_eq!(align_read_len(16_400, 512), 16_896);
    }

    #[test]
    fn zlp_detection_triggers_only_on_exact_nonzero_mps_multiples() {
        assert!(needs_zlp(512, 512));
        assert!(needs_zlp(1024, 512));
        assert!(needs_zlp(64, 64));
        assert!(!needs_zlp(0, 512));
        assert!(!needs_zlp(513, 512));
        assert!(!needs_zlp(512, 0));
    }

    #[test]
    fn aoa_framed_json_roundtrips_with_frame_decoder() {
        let mut decoder = FrameDecoder::new(MAX_FRAME_SIZE);
        let msg = json!({ "t": "mouse", "dx": 12.5, "dy": -4.0, "btn": 1 });
        let Ok(encoded) = encode_frame(&msg, MAX_FRAME_SIZE) else {
            panic!("encode_frame failed");
        };
        let Ok(frames) = decoder.push(&encoded) else {
            panic!("decoder.push failed");
        };
        assert_eq!(frames.len(), 1);
        let parsed: serde_json::Value = match serde_json::from_str(&frames[0]) {
            Ok(v) => v,
            Err(e) => panic!("json parse failed: {e}"),
        };
        assert_eq!(parsed["t"], "mouse");
        assert_eq!(parsed["dx"], 12.5);
    }
}
