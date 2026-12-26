//! Smooth gamepad, watchdog, and anti-replay tests ported 1:1 from
//! `windows-companion/test/gamepad-smooth.test.js`.

use std::sync::{Arc, Mutex};
use std::time::Duration;

use flippad_companion::crypto::{CryptoError, EncryptedSession};
use flippad_companion::input::{
    InputConfig, InputEvent, WinInputController, format_bridge_command,
};
use flippad_companion::protocol::{GamepadInput, gamepad_buttons};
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

    // Wait ~120ms: continuous 60 Hz look ticker should emit multiple smooth move events
    std::thread::sleep(Duration::from_millis(120));
    let move_count = emitted
        .lock()
        .map(|g| {
            g.iter()
                .filter(|e| matches!(e, InputEvent::Move { dx, .. } if *dx > 0))
                .count()
        })
        .unwrap_or(0);
    assert!(
        move_count >= 2,
        "Expected continuous smooth look moves, got {move_count}"
    );

    // Wait past 120ms watchdog (plus 50ms check interval) -> W MUST auto-release and look MUST stop
    std::thread::sleep(Duration::from_millis(150));
    assert!(ctrl.held_gamepad_vks().is_empty());
    assert_eq!(ctrl.gamepad_look_velocity().0, 0.0);
    let w_up = emitted
        .lock()
        .map(|g| {
            g.iter().any(|e| {
                matches!(
                    e,
                    InputEvent::Key {
                        vk: 0x57,
                        down: false,
                        ..
                    }
                )
            })
        })
        .unwrap_or(false);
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
