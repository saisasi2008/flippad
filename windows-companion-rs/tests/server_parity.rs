//! End-to-end server parity tests ported 1:1 from
//! `windows-companion/test/server.test.js`.

use std::collections::HashMap;
use std::sync::Arc;
use std::time::{Duration, Instant};

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use flippad_companion::input::{InputEvent, WinInputController};
use flippad_companion::protocol::{
    FrameDecoder, MAX_FRAME_SIZE, NetworkInfo, WsDecoder, compute_ws_accept_key, encode_frame,
    gamepad_buttons, hid_modifiers, mouse_buttons,
};
use flippad_companion::server::{FlipPadServer, ServerConfig};
use rand::RngCore as _;
use rand::rngs::OsRng;
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};
use tokio::time::timeout;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

struct HttpResp {
    status: u16,
    headers: HashMap<String, String>,
    body: String,
}

async fn http_get_raw(
    port: u16,
    path: &str,
) -> TestResult<(u16, HashMap<String, String>, Vec<u8>)> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let req = format!("GET {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n");
    stream.write_all(req.as_bytes()).await?;

    let mut raw = Vec::new();
    timeout(Duration::from_secs(2), stream.read_to_end(&mut raw)).await??;
    let sep = raw
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .ok_or("missing HTTP header terminator")?;
    let head = std::str::from_utf8(&raw[..sep])?;
    let mut lines = head.split("\r\n");
    let status: u16 = lines
        .next()
        .ok_or("missing HTTP status line")?
        .split_whitespace()
        .nth(1)
        .ok_or("missing HTTP status code")?
        .parse()?;
    let mut headers = HashMap::new();
    for line in lines {
        if let Some((k, v)) = line.split_once(':') {
            headers.insert(k.trim().to_ascii_lowercase(), v.trim().to_string());
        }
    }
    Ok((status, headers, raw[sep + 4..].to_vec()))
}

async fn http_get(port: u16, path: &str) -> TestResult<HttpResp> {
    let (status, headers, raw_body) = http_get_raw(port, path).await?;
    Ok(HttpResp {
        status,
        headers,
        body: String::from_utf8(raw_body)?,
    })
}

async fn send_udp_and_wait(sock: &UdpSocket, port: u16, obj: &Value) -> TestResult<Value> {
    let payload = serde_json::to_vec(obj)?;
    sock.send_to(&payload, ("127.0.0.1", port)).await?;
    let mut buf = [0u8; 65_535];
    let (n, _) = timeout(Duration::from_millis(1500), sock.recv_from(&mut buf)).await??;
    let parsed: Value = serde_json::from_slice(&buf[..n])?;
    Ok(parsed)
}

async fn wait_for_event_count(input: &Arc<WinInputController>, min_count: usize) -> TestResult {
    let deadline = Instant::now() + Duration::from_millis(1000);
    loop {
        let count = input.recorded_events().len();
        if count >= min_count {
            return Ok(());
        }
        if Instant::now() >= deadline {
            return Err(format!("Expected >= {min_count} events, got {count}").into());
        }
        tokio::time::sleep(Duration::from_millis(10)).await;
    }
}

fn make_masked_client_frame(payload: &[u8], opcode: u8) -> Vec<u8> {
    let mut mask = [0u8; 4];
    OsRng.fill_bytes(&mut mask);
    let mut out = Vec::with_capacity(10 + payload.len());
    out.push(0x80 | opcode);
    if payload.len() < 126 {
        out.push(0x80 | payload.len() as u8);
    } else {
        out.push(0x80 | 126);
        out.extend_from_slice(&(payload.len() as u16).to_be_bytes());
    }
    out.extend_from_slice(&mask);
    for (i, &b) in payload.iter().enumerate() {
        out.push(b ^ mask[i & 3]);
    }
    out
}

async fn recv_tcp_frames_until(
    stream: &mut TcpStream,
    decoder: &mut FrameDecoder,
    received: &mut Vec<Value>,
    target_len: usize,
) -> TestResult {
    let deadline = Instant::now() + Duration::from_millis(1500);
    let mut buf = [0u8; 4096];
    while received.len() < target_len {
        let rem = deadline.saturating_duration_since(Instant::now());
        if rem.is_zero() {
            return Err(format!(
                "TCP reply timeout: expected {target_len} frames, got {}",
                received.len()
            )
            .into());
        }
        let n = timeout(rem, stream.read(&mut buf)).await??;
        if n == 0 {
            return Err("TCP stream closed before expected replies arrived".into());
        }
        for raw in decoder.push(&buf[..n])? {
            received.push(serde_json::from_str(&raw)?);
        }
    }
    Ok(())
}

#[tokio::test]
async fn udp_server_discover_hello_ping_input_battery_and_close_release() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("2468")),
        dry_run: true,
        quiet: true,
        beacon: false,
        net_info: Some(NetworkInfo {
            lan_ips: vec![String::from("192.168.1.50")],
            tailscale_ips: vec![String::from("100.77.88.99")],
            tailscale_ip: Some(String::from("100.77.88.99")),
            primary_ip: String::from("192.168.1.50"),
            broadcast_ips: vec![],
        }),
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();
    let input = server.input();

    let result: TestResult = async {
        let client = UdpSocket::bind("127.0.0.1:0").await?;

        // discover -> announce
        let announce = send_udp_and_wait(&client, ports.udp, &json!({ "t": "discover" })).await?;
        assert_eq!(announce["t"], "announce");
        assert_eq!(announce["os"], "windows");
        assert_eq!(announce["port"], ports.udp);
        assert_eq!(announce["tailscaleIp"], "100.77.88.99");
        assert_eq!(announce["pinRequired"], true);

        // unauthenticated input rejected
        let auth_err = send_udp_and_wait(
            &client,
            ports.udp,
            &json!({ "t": "mouse", "dx": 5, "dy": 5, "wheel": 0, "pan": 0, "btn": 0 }),
        )
        .await?;
        assert_eq!(auth_err["t"], "error");
        assert_eq!(auth_err["code"], "AUTH_REQUIRED");

        // bad PIN rejected
        let bad_welcome = send_udp_and_wait(
            &client,
            ports.udp,
            &json!({ "t": "hello", "name": "Test Phone", "proto": 1, "pin": "9999" }),
        )
        .await?;
        assert_eq!(bad_welcome["t"], "welcome");
        assert_eq!(bad_welcome["pinOk"], false);
        assert_eq!(bad_welcome["tailscaleIp"], "100.77.88.99");

        // valid PIN accepted
        let welcome = send_udp_and_wait(
            &client,
            ports.udp,
            &json!({ "t": "hello", "name": "Test Phone", "proto": 1, "pin": "2468" }),
        )
        .await?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);
        assert_eq!(welcome["os"], "windows");
        assert_eq!(
            welcome["version"],
            flippad_companion::protocol::SERVER_VERSION
        );
        assert!(welcome["vigem"].is_boolean());

        // ping -> pong
        let pong =
            send_udp_and_wait(&client, ports.udp, &json!({ "t": "ping", "ts": 424_242 })).await?;
        assert_eq!(pong, json!({ "t": "pong", "ts": 424_242 }));

        // Fire malformed JSON to ensure server does not crash
        client
            .send_to(b"{not-json", ("127.0.0.1", ports.udp))
            .await?;

        // Fire input messages
        let msgs = [
            json!({
                "t": "mouse",
                "dx": 15,
                "dy": -8,
                "wheel": 2,
                "pan": -1,
                "btn": mouse_buttons::LEFT,
            }),
            json!({ "t": "key", "mod": hid_modifiers::LCTRL, "keys": [0x06] }), // Ctrl+C
            json!({ "t": "key", "mod": 0, "keys": [] }),
            json!({ "t": "text", "s": "FlipPad OK" }),
            json!({ "t": "consumer", "id": 0x00E9 }), // Vol+
            json!({ "t": "consumer", "id": 0 }),      // Release no-op
            json!({ "t": "system", "cmd": "lock" }),
            json!({ "t": "system", "cmd": "desktop" }),
            json!({
                "t": "gamepad",
                "lx": 0,
                "ly": -1,
                "rx": 0,
                "ry": 0,
                "lt": 0,
                "rt": 0,
                "dx": 0,
                "dy": 0,
                "btn": gamepad_buttons::A,
            }),
            json!({ "t": "battery", "lvl": 76 }),
        ];
        for m in &msgs {
            client
                .send_to(&serde_json::to_vec(m)?, ("127.0.0.1", ports.udp))
                .await?;
        }

        wait_for_event_count(&input, 14).await?;
        let ops = input.recorded_events();
        assert!(ops.contains(&InputEvent::Move { dx: 15, dy: -8 }));
        assert!(ops.contains(&InputEvent::Wheel { delta: 240 }));
        assert!(ops.contains(&InputEvent::HWheel { delta: -120 }));
        assert!(ops.contains(&InputEvent::MouseBtn { btn: 1, down: true }));
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0xA2,
                down: true,
                ..
            }
        )));
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0x43,
                down: true,
                ..
            }
        )));
        assert!(ops.contains(&InputEvent::Text {
            s: String::from("FlipPad OK"),
        }));
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0xAF,
                down: true,
                ..
            }
        ))); // Vol+
        assert!(ops.contains(&InputEvent::System {
            cmd: String::from("lock"),
        }));
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0x5B,
                down: true,
                ..
            }
        ))); // LWin (desktop)
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0x57,
                down: true,
                ..
            }
        ))); // W (gamepad ly=-1)
        assert!(ops.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0x20,
                down: true,
                ..
            }
        ))); // Space (gamepad A)

        // Verify battery level via /api/info (polling briefly in case battery datagram is just behind)
        let deadline = Instant::now() + Duration::from_millis(1000);
        loop {
            let info_res = http_get(ports.web, "/api/info").await?;
            let info: Value = serde_json::from_str(&info_res.body)?;
            if info["battery"] == 76 {
                break;
            }
            if Instant::now() >= deadline {
                return Err(format!("Expected battery == 76, got {}", info["battery"]).into());
            }
            tokio::time::sleep(Duration::from_millis(10)).await;
        }
        Ok(())
    }
    .await;

    // Press mouse button again after `system: "lock"` (which intentionally calls release_all)
    // so server.close() is verified to release held mouse buttons and gamepad keys.
    {
        let client = UdpSocket::bind("127.0.0.1:0").await?;
        let _ = send_udp_and_wait(
            &client,
            ports.udp,
            &json!({ "t": "hello", "name": "Close Check", "proto": 1, "pin": "2468" }),
        )
        .await?;
        client
            .send_to(
                &serde_json::to_vec(&json!({
                    "t": "mouse",
                    "dx": 0,
                    "dy": 0,
                    "wheel": 0,
                    "pan": 0,
                    "btn": mouse_buttons::LEFT,
                }))?,
                ("127.0.0.1", ports.udp),
            )
            .await?;
        client
            .send_to(
                &serde_json::to_vec(&json!({
                    "t": "gamepad",
                    "lx": 0,
                    "ly": -1,
                    "rx": 0,
                    "ry": 0,
                    "lt": 0,
                    "rt": 0,
                    "dx": 0,
                    "dy": 0,
                    "btn": gamepad_buttons::A,
                }))?,
                ("127.0.0.1", ports.udp),
            )
            .await?;
        tokio::time::sleep(Duration::from_millis(50)).await;
    }

    // Close releases held mouse button + held gamepad keys
    let before_close = input.recorded_events().len();
    server.close().await;
    result?;

    let all_events = input.recorded_events();
    let release_ops = &all_events[before_close..];
    assert!(release_ops.contains(&InputEvent::MouseBtn {
        btn: 1,
        down: false
    }));
    assert!(release_ops.iter().any(|e| matches!(
        e,
        InputEvent::Key {
            vk: 0x57,
            down: false,
            ..
        }
    )));
    assert!(release_ops.iter().any(|e| matches!(
        e,
        InputEvent::Key {
            vk: 0x20,
            down: false,
            ..
        }
    )));
    Ok(())
}

#[tokio::test]
async fn tcp_usb_adb_framing_loopback_trust_concat_and_oversize_guard() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("7777")), // Loopback USB-ADB must still auto-trust without PIN
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();
    let input = server.input();

    let result: TestResult = async {
        let mut sock = TcpStream::connect(("127.0.0.1", ports.tcp)).await?;
        let mut decoder = FrameDecoder::default();
        let mut received = Vec::new();

        // Contract #3: loopback USB-ADB now requires valid PIN (no blind auto-trust).
        let mut combined = encode_frame(
            &json!({ "t": "hello", "name": "USB Phone", "proto": 1, "pin": "7777" }),
            MAX_FRAME_SIZE,
        )?;
        combined.extend(encode_frame(
            &json!({ "t": "ping", "ts": 112_233 }),
            MAX_FRAME_SIZE,
        )?);
        sock.write_all(&combined[..9]).await?;
        tokio::time::sleep(Duration::from_millis(15)).await;
        sock.write_all(&combined[9..]).await?;

        // Send mouse & system event
        sock.write_all(&encode_frame(
            &json!({ "t": "mouse", "dx": -4, "dy": 9, "wheel": 0, "pan": 0, "btn": 2 }),
            MAX_FRAME_SIZE,
        )?)
        .await?;
        sock.write_all(&encode_frame(
            &json!({ "t": "system", "cmd": "taskmgr" }),
            MAX_FRAME_SIZE,
        )?)
        .await?;

        wait_for_event_count(&input, 3).await?;
        recv_tcp_frames_until(&mut sock, &mut decoder, &mut received, 2).await?;

        assert_eq!(received.len(), 2);
        assert_eq!(received[0]["t"], "welcome");
        assert_eq!(received[0]["pinOk"], true);
        assert_eq!(received[1], json!({ "t": "pong", "ts": 112_233 }));
        let ops = input.recorded_events();
        assert!(ops.contains(&InputEvent::Move { dx: -4, dy: 9 }));
        assert!(ops.contains(&InputEvent::MouseBtn { btn: 2, down: true }));

        // Oversize frame drops offending socket without killing server
        let mut bad_sock = TcpStream::connect(("127.0.0.1", ports.tcp)).await?;
        bad_sock.write_all(&999_999u32.to_be_bytes()).await?;
        let mut tmp = [0u8; 64];
        let close_res = timeout(Duration::from_millis(1500), bad_sock.read(&mut tmp)).await?;
        assert!(matches!(close_res, Ok(0) | Err(_)));

        // Original socket still works after oversize attack
        sock.write_all(&encode_frame(
            &json!({ "t": "ping", "ts": 555 }),
            MAX_FRAME_SIZE,
        )?)
        .await?;
        recv_tcp_frames_until(&mut sock, &mut decoder, &mut received, 3).await?;
        assert!(received.iter().any(|m| m["t"] == "pong" && m["ts"] == 555));
        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[tokio::test]
async fn http_web_ui_traversal_guard_api_info_and_ws_upgrade() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("1357")),
        dry_run: true,
        quiet: true,
        beacon: false,
        net_info: Some(NetworkInfo {
            lan_ips: vec![String::from("192.168.0.10")],
            tailscale_ips: vec![String::from("100.64.5.6")],
            tailscale_ip: Some(String::from("100.64.5.6")),
            primary_ip: String::from("192.168.0.10"),
            broadcast_ips: vec![],
        }),
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();
    let input = server.input();

    let result: TestResult = async {
        let home = http_get(ports.web, "/").await?;
        assert_eq!(home.status, 200);
        assert!(
            home.headers
                .get("content-type")
                .is_some_and(|ct| ct.contains("text/html"))
        );
        assert!(home.body.contains("flippad"));
        assert!(
            home.headers
                .get("content-security-policy")
                .is_some_and(|csp| csp.contains("font-src 'self'"))
        );

        let (font_status, font_headers, font_body) =
            http_get_raw(ports.web, "/fonts/hanken-grotesk-300.woff2").await?;
        assert_eq!(font_status, 200);
        assert!(
            font_headers
                .get("content-type")
                .is_some_and(|ct| ct.contains("font/woff2"))
        );
        assert!(
            font_headers
                .get("cache-control")
                .is_some_and(|cc| cc.contains("immutable"))
        );
        assert!(font_body.starts_with(b"wOF2"));

        let css = http_get(ports.web, "/style.css").await?;
        assert_eq!(css.status, 200);
        assert!(
            css.headers
                .get("content-type")
                .is_some_and(|ct| ct.contains("text/css"))
        );

        let js = http_get(ports.web, "/app.js").await?;
        assert_eq!(js.status, 200);
        assert!(
            js.headers
                .get("content-type")
                .is_some_and(|ct| ct.contains("javascript"))
        );

        let info_res = http_get(ports.web, "/api/info").await?;
        assert_eq!(info_res.status, 200);
        let info: Value = serde_json::from_str(&info_res.body)?;
        assert_eq!(info["os"], "windows");
        assert_eq!(info["tailscaleIp"], "100.64.5.6");
        assert_eq!(info["pinRequired"], true);
        assert_eq!(info["dryRun"], true);

        // Path traversal blocked
        let traversal = http_get(ports.web, "/../server.js").await?;
        assert!(traversal.status == 403 || traversal.status == 404);

        // Malformed percent-escape returns 400 without crashing server
        let malformed = http_get(ports.web, "/%E0%A4%A").await?;
        assert_eq!(malformed.status, 400);

        // WebSocket upgrade + message exchange
        let mut raw_key = [0u8; 16];
        OsRng.fill_bytes(&mut raw_key);
        let ws_key = STANDARD.encode(raw_key);
        let expected_accept = compute_ws_accept_key(&ws_key);

        let mut ws = TcpStream::connect(("127.0.0.1", ports.web)).await?;
        let upgrade_req = format!(
            "GET /ws HTTP/1.1\r\n\
             Host: 127.0.0.1\r\n\
             Connection: Upgrade\r\n\
             Upgrade: websocket\r\n\
             Sec-WebSocket-Key: {ws_key}\r\n\
             Sec-WebSocket-Version: 13\r\n\r\n"
        );
        ws.write_all(upgrade_req.as_bytes()).await?;

        let mut hdr_buf = Vec::new();
        let mut tmp = [0u8; 1024];
        let hdr_end = loop {
            if let Some(pos) = hdr_buf.windows(4).position(|w| w == b"\r\n\r\n") {
                break pos;
            }
            let n = timeout(Duration::from_secs(2), ws.read(&mut tmp)).await??;
            if n == 0 {
                return Err("WebSocket handshake closed prematurely".into());
            }
            hdr_buf.extend_from_slice(&tmp[..n]);
        };
        let hdr_text = std::str::from_utf8(&hdr_buf[..hdr_end])?;
        assert!(hdr_text.starts_with("HTTP/1.1 101"));
        let mut accept_header = None;
        for line in hdr_text.split("\r\n").skip(1) {
            if let Some((k, v)) = line.split_once(':')
                && k.trim().eq_ignore_ascii_case("sec-websocket-accept")
            {
                accept_header = Some(v.trim().to_string());
            }
        }
        assert_eq!(accept_header.as_deref(), Some(expected_accept.as_str()));

        let mut dec = WsDecoder::default();
        let mut frames = Vec::new();
        if hdr_end + 4 < hdr_buf.len() {
            frames.extend(dec.push(&hdr_buf[hdr_end + 4..])?);
        }

        ws.write_all(&make_masked_client_frame(
            br#"{"t":"hello","name":"Web","proto":1,"pin":"1357"}"#,
            0x1,
        ))
        .await?;
        ws.write_all(&make_masked_client_frame(br#"{"t":"ping","ts":8080}"#, 0x1))
            .await?;
        ws.write_all(&make_masked_client_frame(
            br#"{"t":"mouse","dx":7,"dy":3,"wheel":0,"pan":0,"btn":0}"#,
            0x1,
        ))
        .await?;
        ws.write_all(&make_masked_client_frame(b"hi", 0x9)).await?; // WS Ping control frame

        let collect_deadline = Instant::now() + Duration::from_millis(80);
        let mut close_sent = false;
        let mut read_buf = [0u8; 4096];
        loop {
            if !close_sent && Instant::now() >= collect_deadline {
                let _ = ws.write_all(&make_masked_client_frame(b"", 0x8)).await;
                close_sent = true;
            }
            let wait = if close_sent {
                Duration::from_millis(500)
            } else {
                collect_deadline
                    .saturating_duration_since(Instant::now())
                    .max(Duration::from_millis(10))
            };
            match timeout(wait, ws.read(&mut read_buf)).await {
                Ok(Ok(0)) => break,
                Ok(Ok(n)) => {
                    let new_frames = dec.push(&read_buf[..n])?;
                    let saw_close = new_frames.iter().any(|f| f.opcode == 0x8);
                    frames.extend(new_frames);
                    if saw_close {
                        break;
                    }
                }
                Ok(Err(_)) => break,
                Err(_) if close_sent => break,
                Err(_) => continue,
            }
        }

        let text_msgs: Vec<Value> = frames
            .iter()
            .filter(|f| f.opcode == 0x1)
            .map(|f| serde_json::from_slice(&f.payload))
            .collect::<Result<_, _>>()?;
        assert!(text_msgs.len() >= 2, "expected welcome + pong WS frames");
        assert_eq!(text_msgs[0]["t"], "welcome");
        assert_eq!(text_msgs[0]["pinOk"], true);
        assert_eq!(text_msgs[1], json!({ "t": "pong", "ts": 8080 }));
        assert!(frames.iter().any(|f| f.opcode == 0xA && f.payload == b"hi"));
        assert!(
            input
                .recorded_events()
                .contains(&InputEvent::Move { dx: 7, dy: 3 })
        );
        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[tokio::test]
async fn server_supports_telemetry_and_clipboard_sync_over_tcp_and_http() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("9999")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        let tel_res = {
            let desktop = http_get(ports.web, "/desktop").await?;
            let marker = "name=\"flippad-admin-token\" content=\"";
            let start = desktop.body.find(marker).ok_or("missing admin meta token")? + marker.len();
            let end = desktop.body[start..].find('"').ok_or("unterminated meta")? + start;
            let tok = &desktop.body[start..end];
            let mut s = TcpStream::connect(("127.0.0.1", ports.web)).await?;
            let req = format!(
                "GET /api/telemetry HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\nX-FlipPad-Admin-Token: {tok}\r\n\r\n"
            );
            s.write_all(req.as_bytes()).await?;
            let mut raw = Vec::new();
            timeout(Duration::from_secs(2), s.read_to_end(&mut raw)).await??;
            let text = String::from_utf8(raw)?;
            let (head, body) = text.split_once("\r\n\r\n").ok_or("missing header sep")?;
            let status: u16 = head
                .split("\r\n")
                .next()
                .ok_or("missing status line")?
                .split_whitespace()
                .nth(1)
                .ok_or("missing status")?
                .parse()?;
            HttpResp {
                status,
                headers: HashMap::new(),
                body: body.to_string(),
            }
        };
        assert_eq!(tel_res.status, 200);
        let tel_json: Value = serde_json::from_str(&tel_res.body)?;
        assert_eq!(tel_json["app"], "dry-run");
        assert!(tel_json["cpu"].is_number());

        let mut sock = TcpStream::connect(("127.0.0.1", ports.tcp)).await?;
        sock.write_all(&encode_frame(
            &json!({ "t": "hello", "name": "USB Phone", "proto": 1, "pin": "9999" }),
            MAX_FRAME_SIZE,
        )?)
        .await?;
        sock.write_all(&encode_frame(
            &json!({ "t": "clip_set", "text": "hello-flippad" }),
            MAX_FRAME_SIZE,
        )?)
        .await?;
        sock.write_all(&encode_frame(&json!({ "t": "clip_get" }), MAX_FRAME_SIZE)?)
            .await?;
        sock.write_all(&encode_frame(&json!({ "t": "telemetry" }), MAX_FRAME_SIZE)?)
            .await?;

        let mut dec = FrameDecoder::default();
        let mut replies = Vec::new();
        recv_tcp_frames_until(&mut sock, &mut dec, &mut replies, 4).await?;

        assert_eq!(replies[0]["t"], "welcome");
        assert_eq!(replies[0]["pinOk"], true);
        assert_eq!(replies[1]["t"], "clip_ack");
        assert_eq!(replies[1]["ok"], true);
        assert_eq!(replies[2]["t"], "clipboard");
        assert_eq!(replies[2]["text"], "hello-flippad");
        assert_eq!(replies[3]["t"], "telemetry");
        assert_eq!(replies[3]["ram"], 42);
        Ok(())
    }
    .await;

    server.close().await;
    result
}
