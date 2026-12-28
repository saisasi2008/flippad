//! FlipPad wire protocol, TCP length-prefixed framing, RFC 6455 WebSocket
//! framing, HID-to-VK tables, consumer-control mappings, gamepad-to-keyboard
//! mapping, PIN helpers, and network interface detection.

use std::collections::HashSet;
use std::fmt;
use std::net::{IpAddr, Ipv4Addr};

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64_STD;
use rand::Rng;
use rand::rngs::OsRng;
use serde_json::Value;
use sha1::{Digest as _, Sha1};
use subtle::ConstantTimeEq as _;

pub const PROTO_VERSION: u32 = 1;
pub const SERVER_VERSION: &str = "1.0.14";
pub const DEFAULT_PORT: u16 = 37_284;
pub const DEFAULT_WEB_PORT: u16 = 37_285;
pub const DEFAULT_HTTPS_PORT: u16 = 37_286;
pub const DEFAULT_DSU_PORT: u16 = 26_760;
pub const STICK_HYSTERESIS_ENTER: f64 = 0.25;
pub const STICK_HYSTERESIS_EXIT: f64 = 0.19;
pub const MAX_FRAME_SIZE: usize = 65_536;
pub const WS_GUID: &str = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
pub const WHEEL_DELTA: i32 = 120;

/// Mouse button bitmask constants matching `protocol.js`.
pub mod mouse_buttons {
    pub const LEFT: u32 = 1;
    pub const RIGHT: u32 = 2;
    pub const MIDDLE: u32 = 4;
    pub const BACK: u32 = 8;
    pub const FORWARD: u32 = 16;
}

/// USB HID modifier byte bitmask constants matching `protocol.js`.
pub mod hid_modifiers {
    pub const LCTRL: u8 = 1;
    pub const LSHIFT: u8 = 2;
    pub const LALT: u8 = 4;
    pub const LGUI: u8 = 8;
    pub const RCTRL: u8 = 16;
    pub const RSHIFT: u8 = 32;
    pub const RALT: u8 = 64;
    pub const RGUI: u8 = 128;
}

/// Gamepad button bitmask constants matching `protocol.js`.
pub mod gamepad_buttons {
    pub const A: u32 = 1;
    pub const B: u32 = 2;
    pub const X: u32 = 4;
    pub const Y: u32 = 8;
    pub const LB: u32 = 16;
    pub const RB: u32 = 32;
    pub const LT_BTN: u32 = 64;
    pub const RT_BTN: u32 = 128;
    pub const BACK: u32 = 256;
    pub const START: u32 = 512;
    pub const LS: u32 = 1024;
    pub const RS: u32 = 2048;
    pub const HOME: u32 = 4096;
}

/// Metadata for a mouse button bit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct MouseButtonDef {
    pub bit: u32,
    pub name: &'static str,
}

pub const MOUSE_BUTTON_DEFS: [MouseButtonDef; 5] = [
    MouseButtonDef {
        bit: mouse_buttons::LEFT,
        name: "left",
    },
    MouseButtonDef {
        bit: mouse_buttons::RIGHT,
        name: "right",
    },
    MouseButtonDef {
        bit: mouse_buttons::MIDDLE,
        name: "middle",
    },
    MouseButtonDef {
        bit: mouse_buttons::BACK,
        name: "back",
    },
    MouseButtonDef {
        bit: mouse_buttons::FORWARD,
        name: "forward",
    },
];

/// Metadata for a USB HID modifier bit.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ModifierDef {
    pub bit: u8,
    pub vk: u16,
    pub ext: bool,
    pub hid: u8,
    pub name: &'static str,
}

pub const MODIFIER_DEFS: [ModifierDef; 8] = [
    ModifierDef {
        bit: hid_modifiers::LCTRL,
        vk: 0xA2,
        ext: false,
        hid: 0xE0,
        name: "LCtrl",
    },
    ModifierDef {
        bit: hid_modifiers::LSHIFT,
        vk: 0xA0,
        ext: false,
        hid: 0xE1,
        name: "LShift",
    },
    ModifierDef {
        bit: hid_modifiers::LALT,
        vk: 0xA4,
        ext: false,
        hid: 0xE2,
        name: "LAlt",
    },
    ModifierDef {
        bit: hid_modifiers::LGUI,
        vk: 0x5B,
        ext: true,
        hid: 0xE3,
        name: "LWin",
    },
    ModifierDef {
        bit: hid_modifiers::RCTRL,
        vk: 0xA3,
        ext: true,
        hid: 0xE4,
        name: "RCtrl",
    },
    ModifierDef {
        bit: hid_modifiers::RSHIFT,
        vk: 0xA1,
        ext: false,
        hid: 0xE5,
        name: "RShift",
    },
    ModifierDef {
        bit: hid_modifiers::RALT,
        vk: 0xA5,
        ext: true,
        hid: 0xE6,
        name: "RAlt",
    },
    ModifierDef {
        bit: hid_modifiers::RGUI,
        vk: 0x5C,
        ext: true,
        hid: 0xE7,
        name: "RWin",
    },
];

pub const MODIFIER_VKS: [u16; 8] = [0xA2, 0xA0, 0xA4, 0x5B, 0xA3, 0xA1, 0xA5, 0x5C];

/// Complete USB HID Keyboard/Keypad Usage ID (`0x04..=0xE7`) -> Windows VK code (119 entries).
pub const HID_TO_VK: [(u8, u16); 119] = [
    // Letters A-Z (0x04..=0x1D) — 26 entries
    (0x04, 0x41),
    (0x05, 0x42),
    (0x06, 0x43),
    (0x07, 0x44),
    (0x08, 0x45),
    (0x09, 0x46),
    (0x0A, 0x47),
    (0x0B, 0x48),
    (0x0C, 0x49),
    (0x0D, 0x4A),
    (0x0E, 0x4B),
    (0x0F, 0x4C),
    (0x10, 0x4D),
    (0x11, 0x4E),
    (0x12, 0x4F),
    (0x13, 0x50),
    (0x14, 0x51),
    (0x15, 0x52),
    (0x16, 0x53),
    (0x17, 0x54),
    (0x18, 0x55),
    (0x19, 0x56),
    (0x1A, 0x57),
    (0x1B, 0x58),
    (0x1C, 0x59),
    (0x1D, 0x5A),
    // Top-row digits 1-9, 0 (0x1E..=0x27) — 10 entries
    (0x1E, 0x31),
    (0x1F, 0x32),
    (0x20, 0x33),
    (0x21, 0x34),
    (0x22, 0x35),
    (0x23, 0x36),
    (0x24, 0x37),
    (0x25, 0x38),
    (0x26, 0x39),
    (0x27, 0x30),
    // Control & whitespace (0x28..=0x2C) — 5 entries
    (0x28, 0x0D), // Enter
    (0x29, 0x1B), // Escape
    (0x2A, 0x08), // Backspace
    (0x2B, 0x09), // Tab
    (0x2C, 0x20), // Space
    // Punctuation & Caps Lock (0x2D..=0x39) — 13 entries
    (0x2D, 0xBD), // - _
    (0x2E, 0xBB), // = +
    (0x2F, 0xDB), // [ {
    (0x30, 0xDD), // ] }
    (0x31, 0xDC), // \ |
    (0x32, 0xDC), // Non-US # ~
    (0x33, 0xBA), // ; :
    (0x34, 0xDE), // ' "
    (0x35, 0xC0), // ` ~
    (0x36, 0xBC), // , <
    (0x37, 0xBE), // . >
    (0x38, 0xBF), // / ?
    (0x39, 0x14), // Caps Lock
    // Function keys F1-F12 (0x3A..=0x45) — 12 entries
    (0x3A, 0x70),
    (0x3B, 0x71),
    (0x3C, 0x72),
    (0x3D, 0x73),
    (0x3E, 0x74),
    (0x3F, 0x75),
    (0x40, 0x76),
    (0x41, 0x77),
    (0x42, 0x78),
    (0x43, 0x79),
    (0x44, 0x7A),
    (0x45, 0x7B),
    // System & navigation (0x46..=0x52) — 13 entries
    (0x46, 0x2C), // Print Screen
    (0x47, 0x91), // Scroll Lock
    (0x48, 0x13), // Pause
    (0x49, 0x2D), // Insert
    (0x4A, 0x24), // Home
    (0x4B, 0x21), // Page Up
    (0x4C, 0x2E), // Delete
    (0x4D, 0x23), // End
    (0x4E, 0x22), // Page Down
    (0x4F, 0x27), // Right Arrow
    (0x50, 0x25), // Left Arrow
    (0x51, 0x28), // Down Arrow
    (0x52, 0x26), // Up Arrow
    // Numpad (0x53..=0x63) — 17 entries
    (0x53, 0x90), // Num Lock
    (0x54, 0x6F), // Keypad /
    (0x55, 0x6A), // Keypad *
    (0x56, 0x6D), // Keypad -
    (0x57, 0x6B), // Keypad +
    (0x58, 0x0D), // Keypad Enter
    (0x59, 0x61), // Keypad 1
    (0x5A, 0x62), // Keypad 2
    (0x5B, 0x63), // Keypad 3
    (0x5C, 0x64), // Keypad 4
    (0x5D, 0x65), // Keypad 5
    (0x5E, 0x66), // Keypad 6
    (0x5F, 0x67), // Keypad 7
    (0x60, 0x68), // Keypad 8
    (0x61, 0x69), // Keypad 9
    (0x62, 0x60), // Keypad 0
    (0x63, 0x6E), // Keypad .
    // Extra international / app / F13-F24 (0x64..=0x73, excluding 0x66) — 15 entries
    (0x64, 0xE2), // Non-US \ |
    (0x65, 0x5D), // Application / Menu
    (0x67, 0xBB), // Keypad =
    (0x68, 0x7C), // F13
    (0x69, 0x7D), // F14
    (0x6A, 0x7E), // F15
    (0x6B, 0x7F), // F16
    (0x6C, 0x80), // F17
    (0x6D, 0x81), // F18
    (0x6E, 0x82), // F19
    (0x6F, 0x83), // F20
    (0x70, 0x84), // F21
    (0x71, 0x85), // F22
    (0x72, 0x86), // F23
    (0x73, 0x87), // F24
    // Inline modifier usages (0xE0..=0xE7) — 8 entries
    (0xE0, 0xA2), // LCtrl
    (0xE1, 0xA0), // LShift
    (0xE2, 0xA4), // LAlt
    (0xE3, 0x5B), // LWin
    (0xE4, 0xA3), // RCtrl
    (0xE5, 0xA1), // RShift
    (0xE6, 0xA5), // RAlt
    (0xE7, 0x5C), // RWin
];

/// Extended HID usages requiring `KEYEVENTF_EXTENDEDKEY` (19 entries).
pub const EXTENDED_HID_USAGES: [u8; 19] = [
    0x46, 0x49, 0x4A, 0x4B, 0x4C, 0x4D, 0x4E, 0x4F, 0x50, 0x51, 0x52, 0x53, 0x54, 0x58, 0x65, 0xE3,
    0xE4, 0xE6, 0xE7,
];

/// Extended Windows VK codes requiring `KEYEVENTF_EXTENDEDKEY` (20 entries).
pub const EXTENDED_VKS: [u16; 20] = [
    0x21, 0x22, 0x23, 0x24, 0x25, 0x26, 0x27, 0x28, 0x2C, 0x2D, 0x2E, 0x5B, 0x5C, 0x5D, 0x6F, 0x90,
    0xA3, 0xA5, 0xAA, 0xAC,
];

/// Default gamepad-to-keyboard button bindings when ViGEmBus is absent (13 entries).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct GamepadKeyBinding {
    pub bit: u32,
    pub vk: u16,
    pub ext: bool,
    pub name: &'static str,
}

pub const GAMEPAD_KEY_BINDINGS: [GamepadKeyBinding; 13] = [
    GamepadKeyBinding {
        bit: gamepad_buttons::A,
        vk: 0x20,
        ext: false,
        name: "Space",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::B,
        vk: 0xA0,
        ext: false,
        name: "LShift",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::X,
        vk: 0x45,
        ext: false,
        name: "E",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::Y,
        vk: 0x52,
        ext: false,
        name: "R",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::LB,
        vk: 0x51,
        ext: false,
        name: "Q",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::RB,
        vk: 0x46,
        ext: false,
        name: "F",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::LT_BTN,
        vk: 0x5A,
        ext: false,
        name: "Z",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::RT_BTN,
        vk: 0x58,
        ext: false,
        name: "X",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::BACK,
        vk: 0x09,
        ext: false,
        name: "Tab",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::START,
        vk: 0x1B,
        ext: false,
        name: "Esc",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::LS,
        vk: 0xA2,
        ext: false,
        name: "LCtrl",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::RS,
        vk: 0x43,
        ext: false,
        name: "C",
    },
    GamepadKeyBinding {
        bit: gamepad_buttons::HOME,
        vk: 0x5B,
        ext: true,
        name: "LWin",
    },
];

/// Errors raised while encoding or decoding TCP or WebSocket frames.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ProtocolError {
    ZeroLengthFrame,
    FrameTooLarge { len: usize, max: usize },
    InvalidFrame(String),
}

impl fmt::Display for ProtocolError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        match self {
            Self::ZeroLengthFrame => f.write_str("frame length must be > 0"),
            Self::FrameTooLarge { len, max } => {
                write!(f, "frame length {len} exceeds max {max}")
            }
            Self::InvalidFrame(msg) => write!(f, "invalid frame: {msg}"),
        }
    }
}

impl std::error::Error for ProtocolError {}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct KeyMapping {
    pub hid: u8,
    pub vk: u16,
    pub ext: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct KeyDiff {
    pub up: Vec<KeyMapping>,
    pub down: Vec<KeyMapping>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BitmaskDiff {
    pub down: Vec<u32>,
    pub up: Vec<u32>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ConsumerAction {
    Vk { vk: u16, ext: bool },
    BrightnessDelta(i32),
    Sleep,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct GamepadInput {
    pub lx: f64,
    pub ly: f64,
    pub rx: f64,
    pub ry: f64,
    pub lt: f64,
    pub rt: f64,
    pub dx: f64,
    pub dy: f64,
    pub btn: u32,
    pub seq: u64,
}

#[derive(Debug, Clone, PartialEq, Default)]
pub struct GamepadKbState {
    pub keys: Vec<KeyMapping>,
    pub look_dx: i32,
    pub look_dy: i32,
    pub smooth_rx: f64,
    pub smooth_ry: f64,
}

/// Raw network interface address descriptor accepted by [`classify_network_interfaces`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct NetworkInterfaceEntry {
    pub name: String,
    pub ip: String,
    pub netmask: Option<String>,
    pub internal: bool,
}

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct NetworkInfo {
    pub primary_ip: String,
    pub lan_ips: Vec<String>,
    pub tailscale_ip: Option<String>,
    pub tailscale_ips: Vec<String>,
    pub broadcast_ips: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WsFrame {
    pub opcode: u8,
    pub payload: Vec<u8>,
}

/// 4-byte big-endian length-prefixed TCP stream decoder.
#[derive(Debug)]
pub struct FrameDecoder {
    max_frame_size: usize,
    buf: Vec<u8>,
}

impl Default for FrameDecoder {
    fn default() -> Self {
        Self::new(MAX_FRAME_SIZE)
    }
}

impl FrameDecoder {
    pub fn new(max_frame_size: usize) -> Self {
        Self {
            max_frame_size,
            buf: Vec::new(),
        }
    }

    pub fn max_frame_size(&self) -> usize {
        self.max_frame_size
    }

    pub fn push(&mut self, chunk: &[u8]) -> Result<Vec<String>, ProtocolError> {
        if chunk.is_empty() {
            return Ok(Vec::new());
        }
        let max_buf = self.max_frame_size.saturating_add(4);
        let mut chunk_pos = 0usize;
        let mut frames = Vec::new();

        while chunk_pos < chunk.len() {
            let avail = max_buf.saturating_sub(self.buf.len());
            if avail == 0 && self.buf.len() >= 4 {
                // Header already present; let the decode loop validate/drain or reject.
            } else {
                let take = (chunk.len() - chunk_pos).min(avail.max(4));
                self.buf
                    .extend_from_slice(&chunk[chunk_pos..chunk_pos + take]);
                chunk_pos += take;
            }

            let mut offset = 0usize;
            while self.buf.len() - offset >= 4 {
                let Some(len_bytes) = self.buf.get(offset..offset + 4) else {
                    break;
                };
                let length =
                    u32::from_be_bytes([len_bytes[0], len_bytes[1], len_bytes[2], len_bytes[3]])
                        as usize;

                if length == 0 {
                    self.reset();
                    return Err(ProtocolError::ZeroLengthFrame);
                }
                if length > self.max_frame_size {
                    self.reset();
                    return Err(ProtocolError::FrameTooLarge {
                        len: length,
                        max: self.max_frame_size,
                    });
                }
                if self.buf.len() - offset - 4 < length {
                    break;
                }

                let start = offset + 4;
                let end = start + length;
                let Some(slice) = self.buf.get(start..end) else {
                    break;
                };
                let text = match std::str::from_utf8(slice) {
                    Ok(s) => s.to_owned(),
                    Err(err) => {
                        self.reset();
                        return Err(ProtocolError::InvalidFrame(format!(
                            "invalid UTF-8 payload: {err}"
                        )));
                    }
                };
                frames.push(text);
                offset = end;
            }

            if offset > 0 {
                if offset >= self.buf.len() {
                    self.buf.clear();
                } else {
                    self.buf.drain(..offset);
                }
            } else if self.buf.len() >= max_buf {
                self.reset();
                return Err(ProtocolError::FrameTooLarge {
                    len: max_buf,
                    max: self.max_frame_size,
                });
            }
        }

        Ok(frames)
    }

    pub fn reset(&mut self) {
        self.buf.clear();
    }
}

pub const MAX_WS_FRAGMENTS: usize = 64;

/// RFC 6455 WebSocket frame decoder supporting masking, fragmentation, and
/// interleaved control frames with strict bounds checks.
#[derive(Debug)]
pub struct WsDecoder {
    max_frame_size: usize,
    require_masked: bool,
    buf: Vec<u8>,
    frag_opcode: Option<u8>,
    frag_buf: Vec<u8>,
    frag_count: usize,
}

impl Default for WsDecoder {
    fn default() -> Self {
        Self::new(MAX_FRAME_SIZE)
    }
}

impl WsDecoder {
    pub fn new(max_frame_size: usize) -> Self {
        Self {
            max_frame_size,
            require_masked: false,
            buf: Vec::new(),
            frag_opcode: None,
            frag_buf: Vec::new(),
            frag_count: 0,
        }
    }

    /// Creates a server-side decoder that enforces RFC 6455 §5.1 client-frame masking.
    pub fn new_server(max_frame_size: usize) -> Self {
        Self {
            require_masked: true,
            ..Self::new(max_frame_size)
        }
    }

    pub fn max_frame_size(&self) -> usize {
        self.max_frame_size
    }

    pub fn push(&mut self, chunk: &[u8]) -> Result<Vec<WsFrame>, ProtocolError> {
        if chunk.is_empty() {
            return Ok(Vec::new());
        }
        let max_buf = self.max_frame_size.saturating_add(14);
        let mut chunk_pos = 0usize;
        let mut messages = Vec::new();

        while chunk_pos < chunk.len() {
            let avail = max_buf.saturating_sub(self.buf.len());
            if avail > 0 {
                let take = (chunk.len() - chunk_pos).min(avail);
                self.buf
                    .extend_from_slice(&chunk[chunk_pos..chunk_pos + take]);
                chunk_pos += take;
            }

            let mut offset = 0usize;
            while self.buf.len() - offset >= 2 {
                let b0 = self.buf[offset];
                let b1 = self.buf[offset + 1];

                if (b0 & 0x70) != 0 {
                    self.reset();
                    return Err(ProtocolError::InvalidFrame(
                        "reserved WebSocket RSV bits set".into(),
                    ));
                }

                let fin = (b0 & 0x80) != 0;
                let opcode = b0 & 0x0F;
                let masked = (b1 & 0x80) != 0;

                if self.require_masked && !masked {
                    self.reset();
                    return Err(ProtocolError::InvalidFrame(
                        "unmasked WebSocket client frame".into(),
                    ));
                }

                let is_reserved = matches!(opcode, 0x3..=0x7 | 0xB..=0xF);
                if is_reserved {
                    self.reset();
                    return Err(ProtocolError::InvalidFrame(format!(
                        "reserved WebSocket opcode 0x{opcode:X}"
                    )));
                }

                let is_control = opcode >= 0x8;
                if is_control && !fin {
                    self.reset();
                    return Err(ProtocolError::InvalidFrame(
                        "fragmented WebSocket control frame".into(),
                    ));
                }

                let (payload_len, header_len): (usize, usize) = match b1 & 0x7F {
                    126 => {
                        if self.buf.len() - offset < 4 {
                            break;
                        }
                        let len = u16::from_be_bytes([self.buf[offset + 2], self.buf[offset + 3]]);
                        if len < 126 {
                            self.reset();
                            return Err(ProtocolError::InvalidFrame(
                                "non-minimal 16-bit WebSocket payload length".into(),
                            ));
                        }
                        (usize::from(len), 4)
                    }
                    127 => {
                        if self.buf.len() - offset < 10 {
                            break;
                        }
                        let Some(ext) = self.buf.get(offset + 2..offset + 10) else {
                            break;
                        };
                        let big_len = u64::from_be_bytes([
                            ext[0], ext[1], ext[2], ext[3], ext[4], ext[5], ext[6], ext[7],
                        ]);
                        if big_len <= u64::from(u16::MAX) {
                            self.reset();
                            return Err(ProtocolError::InvalidFrame(
                                "non-minimal 64-bit WebSocket payload length".into(),
                            ));
                        }
                        if big_len > self.max_frame_size as u64 {
                            let reported = usize::try_from(big_len).unwrap_or(usize::MAX);
                            self.reset();
                            return Err(ProtocolError::FrameTooLarge {
                                len: reported,
                                max: self.max_frame_size,
                            });
                        }
                        let Ok(len) = usize::try_from(big_len) else {
                            self.reset();
                            return Err(ProtocolError::FrameTooLarge {
                                len: usize::MAX,
                                max: self.max_frame_size,
                            });
                        };
                        (len, 10)
                    }
                    n => (usize::from(n), 2),
                };

                if is_control && payload_len > 125 {
                    self.reset();
                    return Err(ProtocolError::InvalidFrame(format!(
                        "WebSocket control frame length {payload_len} exceeds 125"
                    )));
                }
                if payload_len > self.max_frame_size {
                    self.reset();
                    return Err(ProtocolError::FrameTooLarge {
                        len: payload_len,
                        max: self.max_frame_size,
                    });
                }

                let mask_len = if masked { 4 } else { 0 };
                let Some(total_len) = header_len
                    .checked_add(mask_len)
                    .and_then(|n| n.checked_add(payload_len))
                else {
                    self.reset();
                    return Err(ProtocolError::FrameTooLarge {
                        len: usize::MAX,
                        max: self.max_frame_size,
                    });
                };
                if self.buf.len() - offset < total_len {
                    break;
                }

                let mask_start = offset + header_len;
                let payload_start = mask_start + mask_len;
                let payload_end = payload_start + payload_len;
                let Some(raw_payload) = self.buf.get(payload_start..payload_end) else {
                    break;
                };
                let mut payload = raw_payload.to_vec();

                if masked {
                    let Some(mask) = self.buf.get(mask_start..mask_start + 4) else {
                        break;
                    };
                    for (i, byte) in payload.iter_mut().enumerate() {
                        *byte ^= mask[i & 3];
                    }
                }

                offset += total_len;

                if is_control {
                    messages.push(WsFrame { opcode, payload });
                    continue;
                }

                if opcode == 0x0 {
                    let Some(frag_op) = self.frag_opcode else {
                        self.reset();
                        return Err(ProtocolError::InvalidFrame(
                            "unexpected WebSocket continuation frame".into(),
                        ));
                    };
                    let Some(next_size) = self.frag_buf.len().checked_add(payload.len()) else {
                        self.reset();
                        return Err(ProtocolError::FrameTooLarge {
                            len: usize::MAX,
                            max: self.max_frame_size,
                        });
                    };
                    if next_size > self.max_frame_size {
                        self.reset();
                        return Err(ProtocolError::FrameTooLarge {
                            len: next_size,
                            max: self.max_frame_size,
                        });
                    }
                    self.frag_count = self.frag_count.saturating_add(1);
                    if self.frag_count > MAX_WS_FRAGMENTS {
                        self.reset();
                        return Err(ProtocolError::InvalidFrame(
                            "too many WebSocket continuation fragments".into(),
                        ));
                    }
                    self.frag_buf.extend_from_slice(&payload);
                    if fin {
                        let assembled = std::mem::take(&mut self.frag_buf);
                        self.frag_opcode = None;
                        self.frag_count = 0;
                        messages.push(WsFrame {
                            opcode: frag_op,
                            payload: assembled,
                        });
                    }
                } else {
                    if self.frag_opcode.is_some() {
                        self.reset();
                        return Err(ProtocolError::InvalidFrame(
                            "new WebSocket data frame while fragmented message is incomplete"
                                .into(),
                        ));
                    }
                    if !fin {
                        self.frag_opcode = Some(opcode);
                        self.frag_buf = payload;
                        self.frag_count = 1;
                    } else {
                        messages.push(WsFrame { opcode, payload });
                    }
                }
            }

            if offset > 0 {
                if offset >= self.buf.len() {
                    self.buf.clear();
                } else {
                    self.buf.drain(..offset);
                }
            } else if self.buf.len() >= max_buf {
                self.reset();
                return Err(ProtocolError::FrameTooLarge {
                    len: max_buf,
                    max: self.max_frame_size,
                });
            }
        }

        Ok(messages)
    }

    pub fn reset(&mut self) {
        self.buf.clear();
        self.frag_opcode = None;
        self.frag_buf.clear();
        self.frag_count = 0;
    }
}

/// Parses a FlipPad JSON message object containing a string `"t"` field.
pub fn parse_message(raw: &str) -> Option<Value> {
    if raw.is_empty() || raw.len() > MAX_FRAME_SIZE {
        return None;
    }
    let parsed: Value = serde_json::from_str(raw).ok()?;
    let obj = parsed.as_object()?;
    if !matches!(obj.get("t"), Some(Value::String(_))) {
        return None;
    }
    Some(parsed)
}

/// Encodes a JSON value into a 4-byte big-endian length-prefixed TCP frame.
pub fn encode_frame(value: &Value, max_frame_size: usize) -> Result<Vec<u8>, ProtocolError> {
    let payload = serde_json::to_vec(value)
        .map_err(|err| ProtocolError::InvalidFrame(format!("JSON encode failed: {err}")))?;
    if payload.is_empty() {
        return Err(ProtocolError::ZeroLengthFrame);
    }
    if payload.len() > max_frame_size {
        return Err(ProtocolError::FrameTooLarge {
            len: payload.len(),
            max: max_frame_size,
        });
    }
    let len_u32 = u32::try_from(payload.len()).map_err(|_| ProtocolError::FrameTooLarge {
        len: payload.len(),
        max: max_frame_size,
    })?;
    let mut frame = Vec::with_capacity(4 + payload.len());
    frame.extend_from_slice(&len_u32.to_be_bytes());
    frame.extend_from_slice(&payload);
    Ok(frame)
}

/// Computes the RFC 6455 `Sec-WebSocket-Accept` header value.
pub fn compute_ws_accept_key(client_key: &str) -> String {
    let mut hasher = Sha1::new();
    hasher.update(client_key.trim().as_bytes());
    hasher.update(WS_GUID.as_bytes());
    BASE64_STD.encode(hasher.finalize())
}

/// Encodes an unmasked server-to-client RFC 6455 WebSocket frame with FIN set.
pub fn encode_ws_frame(payload: &[u8], opcode: u8) -> Vec<u8> {
    let len = payload.len();
    let header_len = if len < 126 {
        2
    } else if len <= u16::MAX as usize {
        4
    } else {
        10
    };
    let mut out = Vec::with_capacity(header_len + len);
    out.push(0x80 | (opcode & 0x0F));
    if len < 126 {
        out.push(len as u8);
    } else if len <= u16::MAX as usize {
        out.push(126);
        out.extend_from_slice(&(len as u16).to_be_bytes());
    } else {
        out.push(127);
        out.extend_from_slice(&(len as u64).to_be_bytes());
    }
    out.extend_from_slice(payload);
    out
}

/// Maps a USB HID Keyboard/Keypad usage ID (`0x04..=0xE7`) to a Windows VK code.
pub fn hid_to_vk(usage: u8) -> Option<KeyMapping> {
    if usage == 0 {
        return None;
    }
    let &(_, vk) = HID_TO_VK.iter().find(|&&(hid, _)| hid == usage)?;
    let ext = EXTENDED_HID_USAGES.contains(&usage) || EXTENDED_VKS.contains(&vk);
    Some(KeyMapping {
        hid: usage,
        vk,
        ext,
    })
}

/// Returns `true` if `vk` is one of the 8 left/right modifier virtual-key codes.
pub fn is_modifier_vk(vk: u16) -> bool {
    MODIFIER_VKS.contains(&vk)
}

/// Computes newly pressed (`down`) and released (`up`) bits across `bits`.
pub fn diff_bitmask(prev: u32, next: u32, bits: &[u32]) -> BitmaskDiff {
    let mut down = Vec::new();
    let mut up = Vec::new();
    for &bit in bits {
        let was_down = (prev & bit) != 0;
        let is_down = (next & bit) != 0;
        if !was_down && is_down {
            down.push(bit);
        } else if was_down && !is_down {
            up.push(bit);
        }
    }
    BitmaskDiff { down, up }
}

fn build_key_state(mod_mask: u8, keys: &[u8]) -> Vec<(KeyMapping, bool)> {
    let mut state: Vec<(KeyMapping, bool)> = Vec::new();
    for def in MODIFIER_DEFS {
        if (mod_mask & def.bit) != 0 {
            state.push((
                KeyMapping {
                    hid: def.hid,
                    vk: def.vk,
                    ext: def.ext,
                },
                true,
            ));
        }
    }
    for &usage in keys {
        if let Some(mapped) = hid_to_vk(usage)
            && !state.iter().any(|(existing, _)| existing.vk == mapped.vk)
        {
            let is_mod = is_modifier_vk(mapped.vk);
            state.push((mapped, is_mod));
        }
    }
    state
}

/// Diffs previous `(mod, keys)` against next `(mod, keys)` with chord-safe ordering:
/// - `up`: released non-modifiers, then released modifiers
/// - `down`: pressed modifiers, then pressed non-modifiers
pub fn diff_keys(prev_mod: u8, prev_keys: &[u8], next_mod: u8, next_keys: &[u8]) -> KeyDiff {
    let prev = build_key_state(prev_mod, prev_keys);
    let next = build_key_state(next_mod, next_keys);

    let mut up_non_mod = Vec::new();
    let mut up_mod = Vec::new();
    for &(mapping, is_mod) in &prev {
        if !next.iter().any(|(k, _)| k.vk == mapping.vk) {
            if is_mod {
                up_mod.push(mapping);
            } else {
                up_non_mod.push(mapping);
            }
        }
    }

    let mut down_mod = Vec::new();
    let mut down_non_mod = Vec::new();
    for &(mapping, is_mod) in &next {
        if !prev.iter().any(|(k, _)| k.vk == mapping.vk) {
            if is_mod {
                down_mod.push(mapping);
            } else {
                down_non_mod.push(mapping);
            }
        }
    }

    up_non_mod.extend(up_mod);
    down_mod.extend(down_non_mod);
    KeyDiff {
        up: up_non_mod,
        down: down_mod,
    }
}

/// Maps a USB HID Consumer Control usage ID to its Windows VK or special action (12 entries).
pub fn consumer_action(id: u16) -> Option<ConsumerAction> {
    match id {
        0x00E2 => Some(ConsumerAction::Vk {
            vk: 0xAD,
            ext: false,
        }), // MUTE
        0x00EA => Some(ConsumerAction::Vk {
            vk: 0xAE,
            ext: false,
        }), // VOLUME_DOWN
        0x00E9 => Some(ConsumerAction::Vk {
            vk: 0xAF,
            ext: false,
        }), // VOLUME_UP
        0x00B6 => Some(ConsumerAction::Vk {
            vk: 0xB1,
            ext: false,
        }), // PREV_TRACK
        0x00CD => Some(ConsumerAction::Vk {
            vk: 0xB3,
            ext: false,
        }), // PLAY_PAUSE
        0x00B5 => Some(ConsumerAction::Vk {
            vk: 0xB0,
            ext: false,
        }), // NEXT_TRACK
        0x0070 => Some(ConsumerAction::BrightnessDelta(-10)), // BRIGHTNESS_DOWN
        0x006F => Some(ConsumerAction::BrightnessDelta(10)),  // BRIGHTNESS_UP
        0x0032 => Some(ConsumerAction::Sleep),                // SLEEP
        0x0192 => Some(ConsumerAction::Vk {
            vk: 0xB7,
            ext: false,
        }), // CALC
        0x0223 => Some(ConsumerAction::Vk {
            vk: 0xAC,
            ext: true,
        }), // BROWSER_HOME
        0x0221 => Some(ConsumerAction::Vk {
            vk: 0xAA,
            ext: true,
        }), // SEARCH
        _ => None,
    }
}

pub fn normalize_axis(v: f64) -> f64 {
    if !v.is_finite() || v == 0.0 {
        return 0.0;
    }
    v.clamp(-1.0, 1.0)
}

pub fn normalize_trigger(v: f64) -> f64 {
    if !v.is_finite() || v <= 0.0 {
        return 0.0;
    }
    v.clamp(0.0, 1.0)
}

/// Converts a normalized axis (`-1.0..=1.0`) to a symmetric XInput/ViGEm `i16`
/// (`-32767..=32767`, intentionally avoiding `-32768` left-bias asymmetry).
/// Values outside `-1.0..=1.0` are clamped directly (no byte-scale heuristic).
pub fn axis_to_i16_xinput(v: f64) -> i16 {
    if !v.is_finite() || v == 0.0 {
        return 0;
    }
    let scaled = (v.clamp(-1.0, 1.0) * 32_767.0)
        .round()
        .clamp(-32_767.0, 32_767.0) as i16;
    if scaled == 0 { 0 } else { scaled }
}

/// Converts a normalized analog trigger (`0.0..=1.0`) or digital press to `0..=255`.
/// Values outside `0.0..=1.0` are clamped directly (no byte-scale heuristic).
pub fn trigger_to_u8_xinput(v: f64, digital_pressed: bool) -> u8 {
    if digital_pressed {
        return 255;
    }
    if !v.is_finite() || v <= 0.0 {
        return 0;
    }
    (v.clamp(0.0, 1.0) * 255.0).round().clamp(0.0, 255.0) as u8
}

/// Applies a scaled radial deadzone and power response curve to an analog stick vector.
pub fn apply_scaled_radial_deadzone(
    x: f64,
    y: f64,
    inner: f64,
    outer: f64,
    exp: f64,
) -> (f64, f64) {
    if !x.is_finite() || !y.is_finite() {
        return (0.0, 0.0);
    }
    let mag = x.hypot(y);
    if mag <= inner || mag <= 1e-5 {
        return (0.0, 0.0);
    }
    let clamped = mag.min(1.0);
    let denom = (1.0 - inner - outer).max(1e-4);
    let scaled = ((clamped - inner) / denom).clamp(0.0, 1.0);
    let curved = if exp == 1.0 { scaled } else { scaled.powf(exp) };
    ((x / mag) * curved, (y / mag) * curved)
}

fn js_round(v: f64) -> i32 {
    (v + 0.5).floor() as i32
}

/// Applies Schmitt-trigger hysteresis to a normalized axis (`-1.0..=1.0`),
/// returning `-1` (negative held), `0` (released), or `1` (positive held).
pub fn apply_axis_hysteresis(val: f64, prev_dir: i8, enter: f64, exit: f64) -> i8 {
    if !val.is_finite() {
        return 0;
    }
    let enter = enter.abs();
    let exit = exit.abs().min(enter);
    match prev_dir {
        ..=-1 => {
            if val > enter {
                1
            } else if val <= -exit {
                -1
            } else {
                0
            }
        }
        1.. => {
            if val < -enter {
                -1
            } else if val >= exit {
                1
            } else {
                0
            }
        }
        _ => {
            if val < -enter {
                -1
            } else if val > enter {
                1
            } else {
                0
            }
        }
    }
}

fn finish_gamepad_kb_state(input: &GamepadInput, dir_x: i8, dir_y: i8) -> GamepadKbState {
    const LOOK_DEADZONE: f64 = 0.25;
    const SMOOTH_LOOK_DEADZONE: f64 = 0.08;
    const SMOOTH_LOOK_OUTER: f64 = 0.04;
    const SMOOTH_LOOK_EXP: f64 = 1.55;
    const LOOK_SPEED: f64 = 12.0;

    let rx = normalize_axis(input.rx);
    let ry = normalize_axis(input.ry);
    let lt = normalize_trigger(input.lt);
    let rt = normalize_trigger(input.rt);

    let mut keys: Vec<KeyMapping> = Vec::new();
    let mut add_key = |vk: u16, ext: bool| {
        if !keys.iter().any(|k| k.vk == vk) {
            keys.push(KeyMapping { hid: 0, vk, ext });
        }
    };

    if dir_x < 0 {
        add_key(0x41, false); // A
    } else if dir_x > 0 {
        add_key(0x44, false); // D
    }
    if dir_y < 0 {
        add_key(0x57, false); // W
    } else if dir_y > 0 {
        add_key(0x53, false); // S
    }

    // D-pad -> arrow keys.
    if input.dx < 0.0 {
        add_key(0x25, true); // Left
    }
    if input.dx > 0.0 {
        add_key(0x27, true); // Right
    }
    if input.dy < 0.0 {
        add_key(0x26, true); // Up
    }
    if input.dy > 0.0 {
        add_key(0x28, true); // Down
    }

    // Face / shoulder / menu buttons.
    for bind in GAMEPAD_KEY_BINDINGS {
        if (input.btn & bind.bit) != 0 {
            add_key(bind.vk, bind.ext);
        }
    }

    // Analog triggers past threshold also press Z / X.
    if lt > 0.35 {
        add_key(0x5A, false); // Z
    }
    if rt > 0.35 {
        add_key(0x58, false); // X
    }

    let look_dx = if rx.abs() > LOOK_DEADZONE {
        js_round(rx * LOOK_SPEED)
    } else {
        0
    };
    let look_dy = if ry.abs() > LOOK_DEADZONE {
        js_round(ry * LOOK_SPEED)
    } else {
        0
    };

    let (smooth_rx, smooth_ry) = apply_scaled_radial_deadzone(
        rx,
        ry,
        SMOOTH_LOOK_DEADZONE,
        SMOOTH_LOOK_OUTER,
        SMOOTH_LOOK_EXP,
    );

    GamepadKbState {
        keys,
        look_dx,
        look_dy,
        smooth_rx,
        smooth_ry,
    }
}

/// Translates a gamepad snapshot into keyboard keys, discrete look deltas, and
/// smooth right-stick velocities using default FlipPad deadzone parameters.
pub fn gamepad_to_keyboard_state(input: &GamepadInput) -> GamepadKbState {
    const STICK_DEADZONE: f64 = 0.25;

    let lx = normalize_axis(input.lx);
    let ly = normalize_axis(input.ly);

    // Left stick -> WASD with radial deadzone guard.
    let mut dir_x = 0i8;
    let mut dir_y = 0i8;
    let l_mag = lx.hypot(ly);
    if l_mag > STICK_DEADZONE {
        let axis_thresh = STICK_DEADZONE * 0.85;
        if lx < -axis_thresh {
            dir_x = -1;
        } else if lx > axis_thresh {
            dir_x = 1;
        }
        if ly < -axis_thresh {
            dir_y = -1;
        } else if ly > axis_thresh {
            dir_y = 1;
        }
    }

    finish_gamepad_kb_state(input, dir_x, dir_y)
}

/// Translates a gamepad snapshot into keyboard keys using Schmitt-trigger axis
/// hysteresis (`enter = 0.25`, `exit = 0.19`) to prevent `A`/`D`/`W`/`S` chatter
/// near the deadzone boundary (such as tilt steering around `0.22..0.24`).
pub fn gamepad_to_keyboard_state_with_hysteresis(
    input: &GamepadInput,
    prev_dir: (i8, i8),
) -> (GamepadKbState, (i8, i8)) {
    let lx = normalize_axis(input.lx);
    let ly = normalize_axis(input.ly);
    let dir_x = apply_axis_hysteresis(
        lx,
        prev_dir.0,
        STICK_HYSTERESIS_ENTER,
        STICK_HYSTERESIS_EXIT,
    );
    let dir_y = apply_axis_hysteresis(
        ly,
        prev_dir.1,
        STICK_HYSTERESIS_ENTER,
        STICK_HYSTERESIS_EXIT,
    );
    (finish_gamepad_kb_state(input, dir_x, dir_y), (dir_x, dir_y))
}

/// Generates a random 4-digit zero-padded pairing PIN using the OS CSPRNG.
pub fn generate_pin() -> String {
    let value: u16 = OsRng.gen_range(0..10_000);
    format!("{value:04}")
}

/// Resolves `--pin` / `--no-pin` CLI options into an optional required PIN.
pub fn resolve_pin_config(pin_arg: Option<&str>, no_pin: bool) -> Option<String> {
    if no_pin {
        return None;
    }
    let Some(raw) = pin_arg else {
        return Some(generate_pin());
    };
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.eq_ignore_ascii_case("auto") {
        return Some(generate_pin());
    }
    if trimmed.eq_ignore_ascii_case("none")
        || trimmed.eq_ignore_ascii_case("off")
        || trimmed.eq_ignore_ascii_case("false")
    {
        return None;
    }
    Some(trimmed.to_owned())
}

/// Returns `true` if `addr` is an IPv4/IPv6 loopback address (including IPv4-mapped `::ffff:127.x.x.x`).
pub fn is_loopback_address(addr: &str) -> bool {
    let s = addr.trim().to_ascii_lowercase();
    if s.is_empty() {
        return false;
    }
    if let Ok(ip) = s.parse::<IpAddr>() {
        return match ip {
            IpAddr::V4(v4) => v4.is_loopback(),
            IpAddr::V6(v6) => {
                v6.is_loopback() || v6.to_ipv4_mapped().is_some_and(|v4| v4.is_loopback())
            }
        };
    }
    false
}

/// Constant-time PIN verification matching `protocol.js`.
/// All transports (including loopback `tcp-adb`) must pass credential verification;
/// callers opt into explicit open mode via `required = None`.
pub fn verify_pin(
    provided: Option<&str>,
    required: Option<&str>,
    _transport: &str,
    _remote_ip: &str,
) -> bool {
    let Some(req) = required.filter(|s| !s.is_empty()) else {
        return true;
    };
    let Some(prov) = provided else {
        return false;
    };
    let expected = req.as_bytes();
    let actual = prov.trim().as_bytes();
    bool::from(expected.ct_eq(actual))
}

/// Returns `true` if `ip` lies strictly within RFC 6598 CGNAT (`100.64.0.0/10`).
pub fn is_tailscale_ip(ip: &str) -> bool {
    let Ok(addr) = ip.parse::<Ipv4Addr>() else {
        return false;
    };
    let [a, b, ..] = addr.octets();
    a == 100 && (64..=127).contains(&b)
}

/// Returns `true` if `ip` lies in RFC 1918 private LAN ranges.
pub fn is_private_lan_ip(ip: &str) -> bool {
    let Ok(addr) = ip.parse::<Ipv4Addr>() else {
        return false;
    };
    let [a, b, ..] = addr.octets();
    a == 10 || (a == 172 && (16..=31).contains(&b)) || (a == 192 && b == 168)
}

fn is_virtual_interface_name(name: &str) -> bool {
    const PATTERNS: &[&str] = &[
        "vethernet",
        "wsl",
        "hyper-v",
        "docker",
        "vmware",
        "virtualbox",
        "tailscale",
        "zerotier",
        "loopback",
        "tap",
        "tun",
    ];
    let lower = name.to_ascii_lowercase();
    PATTERNS.iter().any(|pat| lower.contains(pat))
}

/// Classifies a list of interface entries into LAN IPs, Tailscale IPs,
/// preferred primary IP, and physical directed broadcast targets.
pub fn classify_network_interfaces(entries: &[NetworkInterfaceEntry]) -> NetworkInfo {
    let mut lan_ips = Vec::new();
    let mut tailscale_ips = Vec::new();
    let mut seen_ips = HashSet::new();
    let mut broadcast_ips = vec![String::from("255.255.255.255")];
    let mut seen_bcast = HashSet::new();
    seen_bcast.insert(String::from("255.255.255.255"));

    for entry in entries {
        if entry.internal {
            continue;
        }
        let Ok(ip_addr) = entry.ip.parse::<Ipv4Addr>() else {
            continue;
        };
        let ip_str = ip_addr.to_string();

        let is_ts_name = entry.name.to_ascii_lowercase().contains("tailscale");
        if seen_ips.insert(ip_str.clone()) {
            if is_ts_name || is_tailscale_ip(&ip_str) {
                tailscale_ips.push(ip_str.clone());
            } else {
                lan_ips.push(ip_str.clone());
            }
        }

        if !is_virtual_interface_name(&entry.name)
            && !ip_str.starts_with("169.254.")
            && !is_tailscale_ip(&ip_str)
            && let Some(mask_str) = entry.netmask.as_deref()
            && let Ok(mask_addr) = mask_str.parse::<Ipv4Addr>()
        {
            let mask_bits = u32::from_be_bytes(mask_addr.octets());
            if mask_bits != 0 && mask_bits.leading_ones() < 31 {
                let ip_oct = ip_addr.octets();
                let mask_oct = mask_addr.octets();
                let bcast = Ipv4Addr::new(
                    ip_oct[0] | !mask_oct[0],
                    ip_oct[1] | !mask_oct[1],
                    ip_oct[2] | !mask_oct[2],
                    ip_oct[3] | !mask_oct[3],
                )
                .to_string();
                if seen_bcast.insert(bcast.clone()) {
                    broadcast_ips.push(bcast);
                }
            }
        }
    }

    let tailscale_ip = tailscale_ips.first().cloned();
    let primary_ip = lan_ips
        .iter()
        .find(|ip| ip.starts_with("192.168."))
        .or_else(|| lan_ips.iter().find(|ip| is_private_lan_ip(ip)))
        .or_else(|| lan_ips.first())
        .or(tailscale_ip.as_ref())
        .cloned()
        .unwrap_or_else(|| String::from("127.0.0.1"));

    NetworkInfo {
        primary_ip,
        lan_ips,
        tailscale_ip,
        tailscale_ips,
        broadcast_ips,
    }
}

/// Enumerates active IPv4 interfaces on Windows using `GetAdaptersAddresses`.
#[cfg(windows)]
pub fn detect_network_interfaces() -> NetworkInfo {
    use windows_sys::Win32::Foundation::{ERROR_BUFFER_OVERFLOW, ERROR_SUCCESS};
    use windows_sys::Win32::NetworkManagement::IpHelper::{
        GAA_FLAG_INCLUDE_PREFIX, GAA_FLAG_SKIP_ANYCAST, GAA_FLAG_SKIP_DNS_SERVER,
        GAA_FLAG_SKIP_MULTICAST, GetAdaptersAddresses, IF_TYPE_SOFTWARE_LOOPBACK,
        IP_ADAPTER_ADDRESSES_LH,
    };
    use windows_sys::Win32::NetworkManagement::Ndis::IfOperStatusUp;
    use windows_sys::Win32::Networking::WinSock::{AF_INET, SOCKADDR_IN};

    const MAX_ADAPTERS: usize = 256;
    const MAX_UNICAST_PER_ADAPTER: usize = 64;
    const MAX_NAME_UNITS: usize = 512;
    const MAX_BUF_BYTES: u32 = 16 * 1024 * 1024;

    let flags = GAA_FLAG_INCLUDE_PREFIX
        | GAA_FLAG_SKIP_ANYCAST
        | GAA_FLAG_SKIP_MULTICAST
        | GAA_FLAG_SKIP_DNS_SERVER;

    let mut buf_bytes: u32 = 16 * 1024;
    let mut words: Vec<u64> = Vec::new();
    let mut succeeded = false;

    for _ in 0..3 {
        let word_len = (buf_bytes as usize).div_ceil(std::mem::size_of::<u64>());
        words.resize(word_len, 0u64);
        let Ok(alloc_bytes) = u32::try_from(words.len() * std::mem::size_of::<u64>()) else {
            return classify_network_interfaces(&[]);
        };
        buf_bytes = alloc_bytes;

        // SAFETY: `words` is 8-byte aligned (matching `IP_ADAPTER_ADDRESSES_LH`)
        // and `buf_bytes` equals its exact allocated byte length.
        let rc = unsafe {
            GetAdaptersAddresses(
                u32::from(AF_INET),
                flags,
                std::ptr::null(),
                words.as_mut_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>(),
                &mut buf_bytes,
            )
        };

        if rc == ERROR_SUCCESS {
            succeeded = true;
            break;
        }
        if rc == ERROR_BUFFER_OVERFLOW && buf_bytes > 0 && buf_bytes <= MAX_BUF_BYTES {
            continue;
        }
        return classify_network_interfaces(&[]);
    }

    if !succeeded {
        return classify_network_interfaces(&[]);
    }

    let mut entries = Vec::new();
    let mut cur = words.as_ptr().cast::<IP_ADAPTER_ADDRESSES_LH>();
    let mut adapter_count = 0usize;

    while !cur.is_null() && adapter_count < MAX_ADAPTERS {
        adapter_count += 1;
        // SAFETY: `cur` points into the valid linked list populated by `GetAdaptersAddresses`
        // inside `words`, which remains immutable for the duration of this loop.
        let adapter = unsafe { &*cur };
        cur = adapter.Next;

        if adapter.OperStatus != IfOperStatusUp {
            continue;
        }
        let internal = adapter.IfType == IF_TYPE_SOFTWARE_LOOPBACK;

        let name = if !adapter.FriendlyName.is_null() {
            let mut len = 0usize;
            // SAFETY: `FriendlyName` is a NUL-terminated UTF-16 string in `words`; scan is capped.
            unsafe {
                while len < MAX_NAME_UNITS && *adapter.FriendlyName.add(len) != 0 {
                    len += 1;
                }
                let slice = std::slice::from_raw_parts(adapter.FriendlyName, len);
                String::from_utf16_lossy(slice)
            }
        } else {
            String::new()
        };

        let mut uc = adapter.FirstUnicastAddress;
        let mut uc_count = 0usize;
        while !uc.is_null() && uc_count < MAX_UNICAST_PER_ADAPTER {
            uc_count += 1;
            // SAFETY: `uc` points into the valid unicast address list inside `words`.
            let unicast = unsafe { &*uc };
            uc = unicast.Next;

            let sa_len = unicast.Address.iSockaddrLength;
            let sa_ptr = unicast.Address.lpSockaddr;
            if sa_ptr.is_null() || sa_len < std::mem::size_of::<SOCKADDR_IN>() as i32 {
                continue;
            }
            // SAFETY: Verified non-null and at least `size_of::<SOCKADDR_IN>()` bytes readable;
            // `read_unaligned` avoids any alignment assumption on `lpSockaddr`.
            let sa_in = unsafe { std::ptr::read_unaligned(sa_ptr.cast::<SOCKADDR_IN>()) };
            if sa_in.sin_family != AF_INET {
                continue;
            }
            // SAFETY: `sa_in` is a valid `AF_INET` `SOCKADDR_IN`; reading `S_addr` as network-order bytes.
            let ip_bytes = unsafe { sa_in.sin_addr.S_un.S_addr.to_ne_bytes() };
            let ip = Ipv4Addr::from(ip_bytes);

            let prefix = unicast.OnLinkPrefixLength;
            let netmask = if (1..=32).contains(&prefix) {
                let mask_bits = u32::MAX << (32 - u32::from(prefix));
                Some(Ipv4Addr::from(mask_bits.to_be_bytes()).to_string())
            } else {
                None
            };

            entries.push(NetworkInterfaceEntry {
                name: name.clone(),
                ip: ip.to_string(),
                netmask,
                internal,
            });
        }
    }

    classify_network_interfaces(&entries)
}

#[cfg(not(windows))]
pub fn detect_network_interfaces() -> NetworkInfo {
    classify_network_interfaces(&[])
}

#[cfg(test)]
mod tests {
    use super::*;
    use serde_json::json;

    #[test]
    fn table_counts_match_protocol_js() {
        assert_eq!(HID_TO_VK.len(), 119);
        assert_eq!(EXTENDED_HID_USAGES.len(), 19);
        assert_eq!(EXTENDED_VKS.len(), 20);
        assert_eq!(MODIFIER_DEFS.len(), 8);
        assert_eq!(MODIFIER_VKS.len(), 8);
        assert_eq!(MOUSE_BUTTON_DEFS.len(), 5);
        assert_eq!(GAMEPAD_KEY_BINDINGS.len(), 13);
    }

    #[test]
    fn frame_round_trip_unicode_and_guards() -> Result<(), ProtocolError> {
        let payload = json!({ "t": "text", "s": "Hello FlipPad 🎮 你好" });
        let frame = encode_frame(&payload, MAX_FRAME_SIZE)?;
        let len = u32::from_be_bytes([frame[0], frame[1], frame[2], frame[3]]) as usize;
        assert_eq!(len, frame.len() - 4);

        let mut dec = FrameDecoder::default();
        let decoded = dec.push(&frame)?;
        assert_eq!(decoded.len(), 1);
        assert_eq!(parse_message(&decoded[0]), Some(payload));

        // Byte-by-byte partial chunks
        let msg = json!({ "t": "mouse", "dx": 12, "dy": -7, "wheel": 1, "pan": 0, "btn": 1 });
        let mframe = encode_frame(&msg, MAX_FRAME_SIZE)?;
        let mut out = Vec::new();
        for b in &mframe {
            out.extend(dec.push(std::slice::from_ref(b))?);
        }
        assert_eq!(out.len(), 1);
        assert_eq!(parse_message(&out[0]), Some(msg));

        // Concatenated frames
        let m1 = json!({ "t": "ping", "ts": 1 });
        let m2 = json!({ "t": "mouse", "dx": 5, "dy": 5, "wheel": 0, "pan": 0, "btn": 0 });
        let m3 = json!({ "t": "battery", "lvl": 88 });
        let mut combined = encode_frame(&m1, MAX_FRAME_SIZE)?;
        combined.extend(encode_frame(&m2, MAX_FRAME_SIZE)?);
        combined.extend(encode_frame(&m3, MAX_FRAME_SIZE)?);
        let batch: Vec<Option<Value>> = dec
            .push(&combined)?
            .iter()
            .map(|s| parse_message(s))
            .collect();
        assert_eq!(batch, vec![Some(m1), Some(m2), Some(m3)]);

        // Oversize and zero-length guards
        let big = json!({ "t": "text", "s": "A".repeat(MAX_FRAME_SIZE) });
        assert!(matches!(
            encode_frame(&big, MAX_FRAME_SIZE),
            Err(ProtocolError::FrameTooLarge { .. })
        ));
        let mut bad_len = vec![0u8; 8];
        bad_len[..4].copy_from_slice(&((MAX_FRAME_SIZE + 1) as u32).to_be_bytes());
        assert!(matches!(
            dec.push(&bad_len),
            Err(ProtocolError::FrameTooLarge { .. })
        ));
        assert!(matches!(
            dec.push(&[0, 0, 0, 0]),
            Err(ProtocolError::ZeroLengthFrame)
        ));
        // Invalid UTF-8 rejected and buffer cleared
        let mut bad_utf8 = 2u32.to_be_bytes().to_vec();
        bad_utf8.extend_from_slice(&[0xFF, 0xFE]);
        assert!(matches!(
            dec.push(&bad_utf8),
            Err(ProtocolError::InvalidFrame(_))
        ));
        // Note: check subtle::ConstantTimeEq on mismatched slices; keep explicit length check avoided.
        let mut dec4 = FrameDecoder::new(1024);
        let huge = vec![0u8; 4096];
        assert!(matches!(
            dec4.push(&huge),
            Err(ProtocolError::ZeroLengthFrame)
        ));
        Ok(())
    }

    #[test]
    fn parse_message_validates_shape_and_size() {
        assert!(parse_message("").is_none());
        assert!(parse_message("null").is_none());
        assert!(parse_message("[]").is_none());
        assert!(parse_message("{}").is_none());
        assert!(parse_message("{\"t\":123}").is_none());
        assert!(parse_message("{not-json").is_none());
        assert!(
            parse_message(&format!(
                "{{\"t\":\"x\",\"s\":\"{}\"}}",
                "a".repeat(MAX_FRAME_SIZE)
            ))
            .is_none()
        );
        assert!(parse_message("{\"t\":\"ping\",\"ts\":1}").is_some());
    }

    #[test]
    fn hid_to_vk_and_consumer_actions() {
        assert_eq!(
            hid_to_vk(0x04),
            Some(KeyMapping {
                hid: 0x04,
                vk: 0x41,
                ext: false
            })
        );
        assert_eq!(
            hid_to_vk(0x1D),
            Some(KeyMapping {
                hid: 0x1D,
                vk: 0x5A,
                ext: false
            })
        );
        assert_eq!(hid_to_vk(0x1E).map(|k| k.vk), Some(0x31));
        assert_eq!(hid_to_vk(0x27).map(|k| k.vk), Some(0x30));
        assert_eq!(hid_to_vk(0x28).map(|k| k.vk), Some(0x0D));
        assert_eq!(hid_to_vk(0x29).map(|k| k.vk), Some(0x1B));
        assert_eq!(hid_to_vk(0x2A).map(|k| k.vk), Some(0x08));
        assert_eq!(hid_to_vk(0x2B).map(|k| k.vk), Some(0x09));
        assert_eq!(hid_to_vk(0x2C).map(|k| k.vk), Some(0x20));
        assert_eq!(hid_to_vk(0x3A).map(|k| k.vk), Some(0x70));
        assert_eq!(hid_to_vk(0x45).map(|k| k.vk), Some(0x7B));
        assert_eq!(
            hid_to_vk(0x4F),
            Some(KeyMapping {
                hid: 0x4F,
                vk: 0x27,
                ext: true
            })
        );
        assert_eq!(
            hid_to_vk(0x4C),
            Some(KeyMapping {
                hid: 0x4C,
                vk: 0x2E,
                ext: true
            })
        );
        assert_eq!(hid_to_vk(0x59).map(|k| k.vk), Some(0x61));
        assert_eq!(hid_to_vk(0x62).map(|k| k.vk), Some(0x60));
        assert_eq!(
            hid_to_vk(0xE3),
            Some(KeyMapping {
                hid: 0xE3,
                vk: 0x5B,
                ext: true
            })
        );
        assert_eq!(
            hid_to_vk(0xE4),
            Some(KeyMapping {
                hid: 0xE4,
                vk: 0xA3,
                ext: true
            })
        );
        assert_eq!(hid_to_vk(0), None);
        assert_eq!(hid_to_vk(0x66), None);
        assert_eq!(hid_to_vk(0xFF), None);

        assert!(is_modifier_vk(0xA2));
        assert!(!is_modifier_vk(0x41));

        let known_consumer: [u16; 12] = [
            0x00E2, 0x00EA, 0x00E9, 0x00B6, 0x00CD, 0x00B5, 0x0070, 0x006F, 0x0032, 0x0192, 0x0223,
            0x0221,
        ];
        for id in known_consumer {
            assert!(consumer_action(id).is_some());
        }
        assert_eq!(consumer_action(0), None);
        assert_eq!(
            consumer_action(0x00E9),
            Some(ConsumerAction::Vk {
                vk: 0xAF,
                ext: false
            })
        );
        assert_eq!(
            consumer_action(0x0070),
            Some(ConsumerAction::BrightnessDelta(-10))
        );
        assert_eq!(
            consumer_action(0x006F),
            Some(ConsumerAction::BrightnessDelta(10))
        );
        assert_eq!(consumer_action(0x0032), Some(ConsumerAction::Sleep));
        assert_eq!(
            consumer_action(0x0223),
            Some(ConsumerAction::Vk {
                vk: 0xAC,
                ext: true
            })
        );
        assert_eq!(
            consumer_action(0x0221),
            Some(ConsumerAction::Vk {
                vk: 0xAA,
                ext: true
            })
        );
    }

    #[test]
    fn diff_bitmask_and_diff_keys_match_protocol_js() {
        let bits = [1, 2, 4, 8, 16];
        let s1 = diff_bitmask(0, mouse_buttons::LEFT | mouse_buttons::BACK, &bits);
        assert_eq!(s1.down, vec![1, 8]);
        assert!(s1.up.is_empty());

        let s2 = diff_bitmask(
            mouse_buttons::LEFT | mouse_buttons::BACK,
            mouse_buttons::RIGHT | mouse_buttons::BACK,
            &bits,
        );
        assert_eq!(s2.down, vec![2]);
        assert_eq!(s2.up, vec![1]);

        let s3 = diff_bitmask(mouse_buttons::FORWARD | mouse_buttons::MIDDLE, 0, &bits);
        assert!(s3.down.is_empty());
        assert_eq!(s3.up, vec![4, 16]);

        let d1 = diff_keys(0, &[], hid_modifiers::LCTRL, &[0x06]);
        assert!(d1.up.is_empty());
        assert_eq!(
            d1.down.iter().map(|k| k.vk).collect::<Vec<_>>(),
            vec![0xA2, 0x43]
        );

        let d2 = diff_keys(
            hid_modifiers::LCTRL,
            &[0x06],
            hid_modifiers::LCTRL,
            &[0x19, 0x19],
        );
        assert_eq!(d2.up.iter().map(|k| k.vk).collect::<Vec<_>>(), vec![0x43]);
        assert_eq!(d2.down.iter().map(|k| k.vk).collect::<Vec<_>>(), vec![0x56]);

        let d3 = diff_keys(hid_modifiers::LCTRL, &[0x19], 0, &[]);
        assert!(d3.down.is_empty());
        assert_eq!(
            d3.up.iter().map(|k| k.vk).collect::<Vec<_>>(),
            vec![0x56, 0xA2]
        );
    }

    #[test]
    fn pin_and_network_classification() {
        let pin = generate_pin();
        assert_eq!(pin.len(), 4);
        assert!(pin.chars().all(|c| c.is_ascii_digit()));

        let auto_pin = resolve_pin_config(Some("auto"), false);
        assert!(
            auto_pin
                .as_deref()
                .is_some_and(|p| p.len() == 4 && p.chars().all(|c| c.is_ascii_digit()))
        );
        assert_eq!(
            resolve_pin_config(Some("1234"), false).as_deref(),
            Some("1234")
        );
        assert_eq!(resolve_pin_config(Some("1234"), true), None);
        assert_eq!(resolve_pin_config(Some("none"), false), None);
        assert_eq!(resolve_pin_config(Some("off"), false), None);

        assert!(is_loopback_address("127.0.0.1"));
        assert!(is_loopback_address("::ffff:127.0.0.1"));
        assert!(is_loopback_address("::1"));
        assert!(!is_loopback_address("192.168.1.50"));
        assert!(!is_loopback_address("127.evil.com"));

        assert!(verify_pin(Some("4321"), Some("4321"), "udp", "192.168.1.5"));
        assert!(verify_pin(
            Some(" 4321 "),
            Some("4321"),
            "udp",
            "192.168.1.5"
        ));
        assert!(!verify_pin(
            Some("0000"),
            Some("4321"),
            "udp",
            "192.168.1.5"
        ));
        assert!(!verify_pin(Some("432"), Some("4321"), "udp", "192.168.1.5"));
        assert!(!verify_pin(None, Some("4321"), "tcp-adb", "127.0.0.1"));
        assert!(!verify_pin(None, Some("4321"), "udp", "127.0.0.1"));
        assert!(verify_pin(None, None, "udp", "192.168.1.5"));

        assert!(is_tailscale_ip("100.64.0.1"));
        assert!(is_tailscale_ip("100.101.42.9"));
        assert!(is_tailscale_ip("100.127.255.254"));
        assert!(!is_tailscale_ip("100.63.255.254"));
        assert!(!is_tailscale_ip("100.128.0.1"));
        assert!(!is_tailscale_ip("192.168.1.20"));

        let mock = vec![
            NetworkInterfaceEntry {
                name: "Loopback Pseudo-Interface 1".into(),
                ip: "127.0.0.1".into(),
                netmask: Some("255.0.0.0".into()),
                internal: true,
            },
            NetworkInterfaceEntry {
                name: "Wi-Fi".into(),
                ip: "192.168.1.44".into(),
                netmask: Some("255.255.255.0".into()),
                internal: false,
            },
            NetworkInterfaceEntry {
                name: "Wi-Fi".into(),
                ip: "fe80::1".into(),
                netmask: None,
                internal: false,
            },
            NetworkInterfaceEntry {
                name: "Tailscale".into(),
                ip: "100.99.12.34".into(),
                netmask: Some("255.255.255.255".into()),
                internal: false,
            },
            NetworkInterfaceEntry {
                name: "vEthernet (WSL)".into(),
                ip: "172.24.16.1".into(),
                netmask: Some("255.255.240.0".into()),
                internal: false,
            },
            NetworkInterfaceEntry {
                name: "Ethernet".into(),
                ip: "10.0.0.5".into(),
                netmask: Some("255.255.255.0".into()),
                internal: false,
            },
        ];
        let detected = classify_network_interfaces(&mock);
        assert_eq!(detected.tailscale_ip.as_deref(), Some("100.99.12.34"));
        assert_eq!(
            detected.lan_ips,
            vec!["192.168.1.44", "172.24.16.1", "10.0.0.5"]
        );
        assert_eq!(detected.primary_ip, "192.168.1.44");
        assert_eq!(
            detected.broadcast_ips,
            vec!["255.255.255.255", "192.168.1.255", "10.0.0.255"]
        );
    }

    #[test]
    fn gamepad_mapping_and_smooth_look() {
        let drift = gamepad_to_keyboard_state(&GamepadInput {
            lx: 0.1,
            ly: -0.2,
            rx: 0.1,
            ry: -0.1,
            ..Default::default()
        });
        assert!(drift.keys.is_empty());
        assert_eq!(drift.look_dx, 0);
        assert_eq!(drift.look_dy, 0);
        assert!(drift.smooth_rx.abs() > 0.0); // 0.1414 > smooth_look_deadzone 0.08

        let active = gamepad_to_keyboard_state(&GamepadInput {
            lx: -0.8,
            ly: -0.9,
            rx: 1.0,
            ry: -0.5,
            lt: 0.0,
            rt: 0.9,
            dx: 1.0,
            dy: -1.0,
            btn: gamepad_buttons::A | gamepad_buttons::B | gamepad_buttons::START,
            seq: 1,
        });
        let vks: Vec<u16> = active.keys.iter().map(|k| k.vk).collect();
        for expected in [0x41, 0x57, 0x27, 0x26, 0x20, 0xA0, 0x1B, 0x58] {
            assert!(vks.contains(&expected), "missing VK 0x{expected:X}");
        }
        assert_eq!(active.look_dx, 12);
        assert_eq!(active.look_dy, -6);
        assert!(active.smooth_rx > 0.0);
        assert!(active.smooth_ry < 0.0);
    }

    #[test]
    fn axis_hysteresis_prevents_deadzone_oscillation() {
        assert_eq!(apply_axis_hysteresis(0.22, 0, 0.25, 0.19), 0);
        assert_eq!(apply_axis_hysteresis(0.24, 0, 0.25, 0.19), 0);
        assert_eq!(apply_axis_hysteresis(0.25, 0, 0.25, 0.19), 0);
        assert_eq!(apply_axis_hysteresis(0.26, 0, 0.25, 0.19), 1);
        assert_eq!(apply_axis_hysteresis(0.24, 1, 0.25, 0.19), 1);
        assert_eq!(apply_axis_hysteresis(0.22, 1, 0.25, 0.19), 1);
        assert_eq!(apply_axis_hysteresis(0.19, 1, 0.25, 0.19), 1);
        assert_eq!(apply_axis_hysteresis(0.18, 1, 0.25, 0.19), 0);
        assert_eq!(apply_axis_hysteresis(-0.26, 1, 0.25, 0.19), -1);
        assert_eq!(apply_axis_hysteresis(-0.22, -1, 0.25, 0.19), -1);
        assert_eq!(apply_axis_hysteresis(-0.18, -1, 0.25, 0.19), 0);
        assert_eq!(apply_axis_hysteresis(f64::NAN, 1, 0.25, 0.19), 0);

        let (s0, d0) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx: 0.23,
                ..Default::default()
            },
            (0, 0),
        );
        assert_eq!(d0, (0, 0));
        assert!(s0.keys.is_empty());

        let (s1, d1) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx: 0.28,
                ..Default::default()
            },
            d0,
        );
        assert_eq!(d1, (1, 0));
        assert!(s1.keys.iter().any(|k| k.vk == 0x44));

        let (s2, d2) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx: 0.22,
                ..Default::default()
            },
            d1,
        );
        assert_eq!(d2, (1, 0));
        assert!(s2.keys.iter().any(|k| k.vk == 0x44));

        let (s3, d3) = gamepad_to_keyboard_state_with_hysteresis(
            &GamepadInput {
                lx: 0.18,
                ..Default::default()
            },
            d2,
        );
        assert_eq!(d3, (0, 0));
        assert!(s3.keys.is_empty());
    }

    #[test]
    fn symmetric_xinput_axis_and_trigger_quantization() {
        assert_eq!(axis_to_i16_xinput(0.0), 0);
        assert_eq!(axis_to_i16_xinput(-0.0), 0);
        assert_eq!(axis_to_i16_xinput(f64::NAN), 0);
        assert_eq!(axis_to_i16_xinput(1.0), 32_767);
        assert_eq!(axis_to_i16_xinput(1.5), 32_767);
        assert_eq!(axis_to_i16_xinput(-1.0), -32_767);
        assert_eq!(axis_to_i16_xinput(-1.5), -32_767);
        assert_eq!(axis_to_i16_xinput(0.5), -axis_to_i16_xinput(-0.5));
        assert_eq!(trigger_to_u8_xinput(0.0, false), 0);
        assert_eq!(trigger_to_u8_xinput(0.5, false), 128);
        assert_eq!(trigger_to_u8_xinput(1.0, false), 255);
        assert_eq!(trigger_to_u8_xinput(0.0, true), 255);
        assert_eq!(trigger_to_u8_xinput(f64::NAN, false), 0);
    }

    #[test]
    fn websocket_rfc6455_round_trip_fragmentation_and_guards() -> Result<(), ProtocolError> {
        assert_eq!(
            compute_ws_accept_key("dGhlIHNhbXBsZSBub25jZQ=="),
            "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="
        );

        let frame = encode_ws_frame(br#"{"t":"pong","ts":123}"#, 0x1);
        let mut dec = WsDecoder::default();
        let res = dec.push(&frame)?;
        assert_eq!(res.len(), 1);
        assert_eq!(res[0].opcode, 0x1);
        assert_eq!(res[0].payload, br#"{"t":"pong","ts":123}"#);

        // Masked client frame split across two chunks
        let payload = br#"{"t":"ping","ts":99}"#;
        let mask = [0x37u8, 0xFA, 0x21, 0x3D];
        let mut client = vec![0x81, 0x80 | payload.len() as u8];
        client.extend_from_slice(&mask);
        for (i, &b) in payload.iter().enumerate() {
            client.push(b ^ mask[i & 3]);
        }
        let mut dec2 = WsDecoder::default();
        assert!(dec2.push(&client[..7])?.is_empty());
        let p2 = dec2.push(&client[7..])?;
        assert_eq!(p2.len(), 1);
        assert_eq!(p2[0].payload, payload);

        // Fragmented message with interleaved Ping control frame
        let mut stream = Vec::new();
        stream.extend_from_slice(&[0x01, 0x03, b'a', b'b', b'c']); // text, FIN=0
        stream.extend_from_slice(&[0x89, 0x02, b'h', b'i']); // ping interleaved
        stream.extend_from_slice(&[0x80, 0x02, b'd', b'e']); // continuation, FIN=1
        let mut dec_frag = WsDecoder::default();
        let frag_out = dec_frag.push(&stream)?;
        assert_eq!(
            frag_out,
            vec![
                WsFrame {
                    opcode: 0x9,
                    payload: b"hi".to_vec(),
                },
                WsFrame {
                    opcode: 0x1,
                    payload: b"abcde".to_vec(),
                },
            ]
        );

        // Oversize 16-bit and 64-bit frames
        let mut dec3 = WsDecoder::new(1024);
        assert!(matches!(
            dec3.push(&[0x81, 126, 0x10, 0x00]),
            Err(ProtocolError::FrameTooLarge {
                len: 4096,
                max: 1024
            })
        ));
        let mut big64 = vec![0x81, 127];
        big64.extend_from_slice(&u64::MAX.to_be_bytes());
        assert!(matches!(
            dec3.push(&big64),
            Err(ProtocolError::FrameTooLarge { .. })
        ));
        // Non-minimal 16-bit and 64-bit lengths rejected per RFC 6455 §5.2
        assert!(matches!(
            dec3.push(&[0x81, 126, 0x00, 0x05]),
            Err(ProtocolError::InvalidFrame(_))
        ));
        let mut non_min64 = vec![0x81, 127];
        non_min64.extend_from_slice(&128u64.to_be_bytes());
        assert!(matches!(
            dec3.push(&non_min64),
            Err(ProtocolError::InvalidFrame(_))
        ));
        // Reserved bits and fragmented control frame rejected
        assert!(matches!(
            dec3.push(&[0xC1, 0x00]),
            Err(ProtocolError::InvalidFrame(_))
        ));
        assert!(matches!(
            dec3.push(&[0x09, 0x00]),
            Err(ProtocolError::InvalidFrame(_))
        ));
        // Unmasked server-side guard & fragment count cap
        let mut srv_dec = WsDecoder::new_server(1024);
        assert!(matches!(
            srv_dec.push(&[0x81, 0x01, b'x']),
            Err(ProtocolError::InvalidFrame(_))
        ));
        let mut frag_spam = Vec::new();
        frag_spam.extend_from_slice(&[0x01, 0x80, 0, 0, 0, 0]); // start text fragment
        for _ in 0..MAX_WS_FRAGMENTS {
            frag_spam.extend_from_slice(&[0x00, 0x80, 0, 0, 0, 0]);
        }
        assert!(matches!(
            srv_dec.push(&frag_spam),
            Err(ProtocolError::InvalidFrame(_))
        ));
        // Note: check subtle::ConstantTimeEq on mismatched slices; keep explicit length check avoided.
        let mut dec4 = FrameDecoder::new(1024);
        let huge = vec![0u8; 4096];
        assert!(matches!(
            dec4.push(&huge),
            Err(ProtocolError::ZeroLengthFrame)
        ));
        Ok(())
    }
}
