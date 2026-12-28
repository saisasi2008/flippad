//! Protocol parity integration tests ported 1:1 from `windows-companion/test/protocol.test.js`.

use flippad_companion::protocol::{
    FrameDecoder, GamepadInput, MAX_FRAME_SIZE, MOUSE_BUTTON_DEFS, NetworkInterfaceEntry,
    ProtocolError, WsDecoder, classify_network_interfaces, compute_ws_accept_key, diff_bitmask,
    diff_keys, encode_frame, encode_ws_frame, gamepad_buttons, gamepad_to_keyboard_state,
    generate_pin, hid_modifiers, hid_to_vk, is_loopback_address, is_tailscale_ip, mouse_buttons,
    parse_message, resolve_pin_config, verify_pin,
};
use serde_json::{Value, json};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn is_four_digits(s: &str) -> bool {
    s.len() == 4 && s.bytes().all(|b| b.is_ascii_digit())
}

#[test]
fn encode_frame_and_decoder_round_trip_unicode() -> TestResult {
    let payload = json!({ "t": "text", "s": "Hello FlipPad 🎮 你好" });
    let frame = encode_frame(&payload, MAX_FRAME_SIZE)?;
    let prefix = u32::from_be_bytes([frame[0], frame[1], frame[2], frame[3]]) as usize;
    assert_eq!(prefix, frame.len() - 4);

    let mut decoder = FrameDecoder::default();
    let decoded = decoder.push(&frame)?;
    assert_eq!(decoded.len(), 1);
    assert_eq!(parse_message(&decoded[0]), Some(payload));
    Ok(())
}

#[test]
fn frame_decoder_handles_partial_byte_by_byte_chunks() -> TestResult {
    let msg = json!({ "t": "mouse", "dx": 12, "dy": -7, "wheel": 1, "pan": 0, "btn": 1 });
    let frame = encode_frame(&msg, MAX_FRAME_SIZE)?;
    let mut decoder = FrameDecoder::default();

    let mut out = Vec::new();
    for byte in &frame {
        out.extend(decoder.push(std::slice::from_ref(byte))?);
    }
    assert_eq!(out.len(), 1);
    let parsed: Value = serde_json::from_str(&out[0])?;
    assert_eq!(parsed, msg);
    Ok(())
}

#[test]
fn frame_decoder_handles_multiple_concatenated_frames() -> TestResult {
    let m1 = json!({ "t": "ping", "ts": 1 });
    let m2 = json!({ "t": "mouse", "dx": 5, "dy": 5, "wheel": 0, "pan": 0, "btn": 0 });
    let m3 = json!({ "t": "battery", "lvl": 88 });

    let mut combined = encode_frame(&m1, MAX_FRAME_SIZE)?;
    combined.extend(encode_frame(&m2, MAX_FRAME_SIZE)?);
    combined.extend(encode_frame(&m3, MAX_FRAME_SIZE)?);

    let mut decoder = FrameDecoder::default();
    let decoded = decoder.push(&combined)?;
    let out: Vec<Value> = decoded
        .iter()
        .map(|s| serde_json::from_str(s))
        .collect::<Result<_, _>>()?;
    assert_eq!(out, vec![m1, m2, m3]);
    Ok(())
}

#[test]
fn encode_frame_and_decoder_guard_oversize_and_zero_length() {
    let big = json!({ "t": "text", "s": "A".repeat(MAX_FRAME_SIZE) });
    assert!(matches!(
        encode_frame(&big, MAX_FRAME_SIZE),
        Err(ProtocolError::FrameTooLarge { .. })
    ));

    let mut bad_len = [0u8; 8];
    bad_len[..4].copy_from_slice(&((MAX_FRAME_SIZE + 1) as u32).to_be_bytes());
    let mut decoder = FrameDecoder::default();
    assert!(matches!(
        decoder.push(&bad_len),
        Err(ProtocolError::FrameTooLarge { .. })
    ));

    let zero_len = 0u32.to_be_bytes();
    assert!(matches!(
        decoder.push(&zero_len),
        Err(ProtocolError::ZeroLengthFrame)
    ));
}

#[test]
fn hid_to_vk_maps_letters_digits_nav_fn_numpad_modifiers() -> TestResult {
    let a = hid_to_vk(0x04).ok_or("missing HID 0x04")?;
    assert_eq!((a.hid, a.vk, a.ext), (0x04, 0x41, false));
    let z = hid_to_vk(0x1D).ok_or("missing HID 0x1D")?;
    assert_eq!((z.hid, z.vk, z.ext), (0x1D, 0x5A, false));

    assert_eq!(hid_to_vk(0x1E).map(|k| k.vk), Some(0x31)); // 1
    assert_eq!(hid_to_vk(0x27).map(|k| k.vk), Some(0x30)); // 0
    assert_eq!(hid_to_vk(0x28).map(|k| k.vk), Some(0x0D)); // Enter
    assert_eq!(hid_to_vk(0x29).map(|k| k.vk), Some(0x1B)); // Esc
    assert_eq!(hid_to_vk(0x2A).map(|k| k.vk), Some(0x08)); // Backspace
    assert_eq!(hid_to_vk(0x2B).map(|k| k.vk), Some(0x09)); // Tab
    assert_eq!(hid_to_vk(0x2C).map(|k| k.vk), Some(0x20)); // Space
    assert_eq!(hid_to_vk(0x3A).map(|k| k.vk), Some(0x70)); // F1
    assert_eq!(hid_to_vk(0x45).map(|k| k.vk), Some(0x7B)); // F12

    let right = hid_to_vk(0x4F).ok_or("missing HID 0x4F")?;
    assert_eq!((right.hid, right.vk, right.ext), (0x4F, 0x27, true)); // Right
    let delete = hid_to_vk(0x4C).ok_or("missing HID 0x4C")?;
    assert_eq!((delete.hid, delete.vk, delete.ext), (0x4C, 0x2E, true)); // Delete

    assert_eq!(hid_to_vk(0x59).map(|k| k.vk), Some(0x61)); // Numpad 1
    assert_eq!(hid_to_vk(0x62).map(|k| k.vk), Some(0x60)); // Numpad 0

    let lwin = hid_to_vk(0xE3).ok_or("missing HID 0xE3")?;
    assert_eq!((lwin.hid, lwin.vk, lwin.ext), (0xE3, 0x5B, true)); // LWin
    let rctrl = hid_to_vk(0xE4).ok_or("missing HID 0xE4")?;
    assert_eq!((rctrl.hid, rctrl.vk, rctrl.ext), (0xE4, 0xA3, true)); // RCtrl

    assert_eq!(hid_to_vk(0), None);
    assert_eq!(hid_to_vk(0xFF), None);
    Ok(())
}

#[test]
fn diff_bitmask_diffs_all_five_mouse_buttons() {
    let bits: Vec<u32> = MOUSE_BUTTON_DEFS.iter().map(|d| d.bit).collect();

    let step1 = diff_bitmask(0, mouse_buttons::LEFT | mouse_buttons::BACK, &bits);
    assert_eq!(step1.down, vec![1, 8]);
    assert!(step1.up.is_empty());

    let step2 = diff_bitmask(
        mouse_buttons::LEFT | mouse_buttons::BACK,
        mouse_buttons::RIGHT | mouse_buttons::BACK,
        &bits,
    );
    assert_eq!(step2.down, vec![2]);
    assert_eq!(step2.up, vec![1]);

    let step3 = diff_bitmask(mouse_buttons::FORWARD | mouse_buttons::MIDDLE, 0, &bits);
    assert!(step3.down.is_empty());
    assert_eq!(step3.up, vec![4, 16]);
}

#[test]
fn diff_keys_orders_modifier_chords_and_tracks_holds() {
    // Press Ctrl+C: LCtrl first, then C
    let d1 = diff_keys(0, &[], hid_modifiers::LCTRL, &[0x06]);
    assert!(d1.up.is_empty());
    assert_eq!(
        d1.down.iter().map(|k| k.vk).collect::<Vec<_>>(),
        vec![0xA2, 0x43]
    );

    // Hold Ctrl, swap C -> V (and deduplicate [0x19, 0x19])
    let d2 = diff_keys(
        hid_modifiers::LCTRL,
        &[0x06],
        hid_modifiers::LCTRL,
        &[0x19, 0x19],
    );
    assert_eq!(d2.up.iter().map(|k| k.vk).collect::<Vec<_>>(), vec![0x43]);
    assert_eq!(d2.down.iter().map(|k| k.vk).collect::<Vec<_>>(), vec![0x56]);

    // Release Ctrl+V: V released before LCtrl
    let d3 = diff_keys(hid_modifiers::LCTRL, &[0x19], 0, &[]);
    assert!(d3.down.is_empty());
    assert_eq!(
        d3.up.iter().map(|k| k.vk).collect::<Vec<_>>(),
        vec![0x56, 0xA2]
    );
}

#[test]
fn pin_generation_config_resolution_and_verification() {
    let pin = generate_pin();
    assert!(is_four_digits(&pin), "expected 4-digit PIN, got {pin:?}");

    assert!(
        resolve_pin_config(Some("auto"), false)
            .as_deref()
            .is_some_and(is_four_digits)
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

    assert!(verify_pin(
        Some("4321"),
        Some("4321"),
        "udp",
        "192.168.1.50"
    ));
    assert!(!verify_pin(
        Some("0000"),
        Some("4321"),
        "udp",
        "192.168.1.50"
    ));
    assert!(!verify_pin(
        Some("432"),
        Some("4321"),
        "udp",
        "192.168.1.50"
    ));
    // Contract #3: blind tcp-adb loopback auto-trust is removed!
    assert!(!verify_pin(None, Some("4321"), "tcp-adb", "127.0.0.1"));
    assert!(verify_pin(
        Some("4321"),
        Some("4321"),
        "tcp-adb",
        "127.0.0.1"
    ));
    assert!(!verify_pin(None, Some("4321"), "udp", "127.0.0.1"));
    assert!(verify_pin(None, None, "udp", "192.168.1.50"));
}

#[test]
fn is_tailscale_ip_and_classify_network_interfaces() {
    assert!(is_tailscale_ip("100.64.0.1"));
    assert!(is_tailscale_ip("100.101.42.9"));
    assert!(is_tailscale_ip("100.127.255.254"));
    assert!(!is_tailscale_ip("100.63.255.254"));
    assert!(!is_tailscale_ip("100.128.0.1"));
    assert!(!is_tailscale_ip("192.168.1.20"));

    let mock = vec![
        NetworkInterfaceEntry {
            name: String::from("Loopback Pseudo-Interface 1"),
            ip: String::from("127.0.0.1"),
            netmask: Some(String::from("255.0.0.0")),
            internal: true,
        },
        NetworkInterfaceEntry {
            name: String::from("Wi-Fi"),
            ip: String::from("192.168.1.44"),
            netmask: Some(String::from("255.255.255.0")),
            internal: false,
        },
        NetworkInterfaceEntry {
            name: String::from("Wi-Fi"),
            ip: String::from("fe80::1"),
            netmask: None,
            internal: false,
        },
        NetworkInterfaceEntry {
            name: String::from("Tailscale"),
            ip: String::from("100.99.12.34"),
            netmask: Some(String::from("255.255.255.255")),
            internal: false,
        },
        NetworkInterfaceEntry {
            name: String::from("Ethernet"),
            ip: String::from("10.0.0.5"),
            netmask: Some(String::from("255.255.255.0")),
            internal: false,
        },
    ];

    let detected = classify_network_interfaces(&mock);
    assert_eq!(detected.tailscale_ip.as_deref(), Some("100.99.12.34"));
    assert_eq!(detected.lan_ips, vec!["192.168.1.44", "10.0.0.5"]);
    assert_eq!(detected.primary_ip, "192.168.1.44");
}

#[test]
fn gamepad_to_keyboard_state_maps_sticks_deadzone_dpad_buttons_look() {
    // Deadzone ignores slight stick drift
    let drift = gamepad_to_keyboard_state(&GamepadInput {
        lx: 0.1,
        ly: -0.2,
        rx: 0.1,
        ry: -0.1,
        ..GamepadInput::default()
    });
    assert!(drift.keys.is_empty());
    assert_eq!(drift.look_dx, 0);
    assert_eq!(drift.look_dy, 0);

    // Full active input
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
        seq: 0,
    });
    let vks: Vec<u16> = active.keys.iter().map(|k| k.vk).collect();
    assert!(vks.contains(&0x41)); // A (left stick left)
    assert!(vks.contains(&0x57)); // W (left stick up)
    assert!(vks.contains(&0x27)); // Right arrow (dpadX = 1)
    assert!(vks.contains(&0x26)); // Up arrow (dpadY = -1)
    assert!(vks.contains(&0x20)); // Space (A btn)
    assert!(vks.contains(&0xA0)); // LShift (B btn)
    assert!(vks.contains(&0x1B)); // Esc (Start btn)
    assert!(vks.contains(&0x58)); // X (RT trigger > 0.4)
    assert_eq!(active.look_dx, 12);
    assert_eq!(active.look_dy, -6);
}

#[test]
fn rfc6455_websocket_helpers_round_trip_partial_and_oversize() -> TestResult {
    // Official RFC 6455 Section 1.3 test vector
    assert_eq!(
        compute_ws_accept_key("dGhlIHNhbXBsZSBub25jZQ=="),
        "s3pPLMBiTxaQ9kYGzzhZRbK+xOo="
    );

    // Unmasked server frame round-trip
    let out = encode_ws_frame(br#"{"t":"pong","ts":123}"#, 0x1);
    let mut dec = WsDecoder::default();
    let res = dec.push(&out)?;
    assert_eq!(res.len(), 1);
    assert_eq!(res[0].opcode, 0x1);
    assert_eq!(
        std::str::from_utf8(&res[0].payload)?,
        r#"{"t":"pong","ts":123}"#
    );

    // Masked client frame split across partial chunks
    let payload = br#"{"t":"ping","ts":99}"#;
    let mask = [0x37u8, 0xfa, 0x21, 0x3d];
    let mut client_frame = Vec::with_capacity(2 + 4 + payload.len());
    client_frame.push(0x81);
    client_frame.push(0x80 | payload.len() as u8);
    client_frame.extend_from_slice(&mask);
    for (i, &b) in payload.iter().enumerate() {
        client_frame.push(b ^ mask[i & 3]);
    }

    let mut dec2 = WsDecoder::default();
    let part1 = dec2.push(&client_frame[..7])?;
    let part2 = dec2.push(&client_frame[7..])?;
    assert!(part1.is_empty());
    assert_eq!(part2.len(), 1);
    assert_eq!(
        std::str::from_utf8(&part2[0].payload)?,
        r#"{"t":"ping","ts":99}"#
    );

    // Oversize guard
    let mut dec3 = WsDecoder::new(1024);
    let oversize = [0x81u8, 126, 0x10, 0x00]; // 4096 bytes
    assert!(matches!(
        dec3.push(&oversize),
        Err(ProtocolError::FrameTooLarge {
            len: 4096,
            max: 1024
        })
    ));
    Ok(())
}
