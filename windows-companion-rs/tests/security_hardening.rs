//! Security hardening integration tests ported 1:1 from
//! `windows-companion/test/security-hardening.test.js`.

use std::time::Duration;

use flippad_companion::crypto::{EncryptedSession, verify_ecdh_transcript};
use flippad_companion::input::{InputConfig, InputEvent, WinInputController};
use flippad_companion::protocol::{GamepadInput, resolve_pin_config};
use flippad_companion::server::{FlipPadServer, ServerConfig, parse_args};
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};
use tokio::time::timeout;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

struct HttpResp {
    status: u16,
    body: String,
}

async fn fetch_admin_token(port: u16) -> TestResult<String> {
    let resp = http_raw(port, "GET", "/desktop", &[], None).await?;
    assert_eq!(resp.status, 200);
    let marker = "name=\"flippad-admin-token\" content=\"";
    let start = resp
        .body
        .find(marker)
        .ok_or("missing flippad-admin-token meta tag")?
        + marker.len();
    let end = resp.body[start..].find('"').ok_or("unterminated meta")? + start;
    Ok(resp.body[start..end].to_string())
}

async fn http_raw(
    port: u16,
    method: &str,
    path: &str,
    headers: &[(&str, &str)],
    body: Option<&str>,
) -> TestResult<HttpResp> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let mut req = format!("{method} {path} HTTP/1.1\r\n");
    let has_host = headers.iter().any(|(k, _)| k.eq_ignore_ascii_case("host"));
    if !has_host {
        req.push_str("Host: 127.0.0.1\r\n");
    }
    req.push_str("Connection: close\r\n");
    for (k, v) in headers {
        req.push_str(&format!("{k}: {v}\r\n"));
    }
    if let Some(b) = body {
        req.push_str(&format!("Content-Length: {}\r\n", b.len()));
    }
    req.push_str("\r\n");
    if let Some(b) = body {
        req.push_str(b);
    }
    stream.write_all(req.as_bytes()).await?;

    let mut raw = Vec::new();
    timeout(Duration::from_secs(2), stream.read_to_end(&mut raw)).await??;
    let text = String::from_utf8(raw)?;
    let (head, resp_body) = text
        .split_once("\r\n\r\n")
        .ok_or("missing HTTP header terminator")?;
    let status: u16 = head
        .split("\r\n")
        .next()
        .ok_or("missing HTTP status line")?
        .split_whitespace()
        .nth(1)
        .ok_or("missing HTTP status code")?
        .parse()?;
    Ok(HttpResp {
        status,
        body: resp_body.to_string(),
    })
}

async fn send_udp_and_recv(sock: &UdpSocket, port: u16, msg: &Value) -> TestResult<Value> {
    let payload = serde_json::to_vec(msg)?;
    sock.send_to(&payload, ("127.0.0.1", port)).await?;
    recv_udp_json(sock).await
}

async fn recv_udp_json(sock: &UdpSocket) -> TestResult<Value> {
    let mut buf = [0u8; 65_535];
    let (n, _) = timeout(Duration::from_millis(1500), sock.recv_from(&mut buf)).await??;
    let parsed: Value = serde_json::from_slice(&buf[..n])?;
    Ok(parsed)
}

#[tokio::test]
async fn pairing_admin_api_rejects_csrf_text_plain_and_cross_site() -> TestResult {
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let web_port = srv.ports().web;

    let result: TestResult = async {
        let admin_tok = fetch_admin_token(web_port).await?;
        // 1. Cross-origin Origin: http://evil.com MUST be 403
        let r1 = http_raw(
            web_port,
            "POST",
            "/api/pair/approve",
            &[
                ("Origin", "http://evil.com"),
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "application/json"),
            ],
            Some(r#"{"deviceId":"dev-1"}"#),
        )
        .await?;
        assert_eq!(r1.status, 403);

        // 1b. Missing admin token on loopback admin route MUST be 403
        let r_notok = http_raw(web_port, "GET", "/api/pair/pending", &[], None).await?;
        assert_eq!(r_notok.status, 403);

        // 2. Simple-request Content-Type: text/plain MUST be 415
        let r2 = http_raw(
            web_port,
            "POST",
            "/api/pair/approve",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "text/plain"),
            ],
            Some(r#"{"deviceId":"dev-1"}"#),
        )
        .await?;
        assert_eq!(r2.status, 415);

        // 3. Sec-Fetch-Site: cross-site MUST be 403
        let r3 = http_raw(
            web_port,
            "GET",
            "/api/pair/pending",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Sec-Fetch-Site", "cross-site"),
            ],
            None,
        )
        .await?;
        assert_eq!(r3.status, 403);

        // 3b. Verify /desktop sends strict CSP with NO 'unsafe-inline'
        let mut desktop_sock = TcpStream::connect(("127.0.0.1", web_port)).await?;
        desktop_sock
            .write_all(b"GET /desktop HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
            .await?;
        let mut d_raw = Vec::new();
        timeout(Duration::from_secs(2), desktop_sock.read_to_end(&mut d_raw)).await??;
        let d_text = String::from_utf8(d_raw)?;
        assert!(d_text.starts_with("HTTP/1.1 200"));
        assert!(
            !d_text.to_ascii_lowercase().contains("'unsafe-inline'"),
            "desktop CSP must not contain unsafe-inline"
        );

        // 4. Malformed Host header MUST NOT crash the server
        let r4 = http_raw(
            web_port,
            "GET",
            "/api/info",
            &[("Host", "[bad::host")],
            None,
        )
        .await?;
        assert_eq!(r4.status, 200);

        // 5. WebSocket upgrade with evil Origin MUST be 403
        let mut sock = TcpStream::connect(("127.0.0.1", web_port)).await?;
        sock.write_all(
            b"GET /ws HTTP/1.1\r\n\
              Host: 127.0.0.1\r\n\
              Origin: https://evil.example\r\n\
              Upgrade: websocket\r\n\
              Connection: Upgrade\r\n\
              Sec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\
              Sec-WebSocket-Version: 13\r\n\r\n",
        )
        .await?;
        let mut out = Vec::new();
        timeout(Duration::from_secs(2), sock.read_to_end(&mut out)).await??;
        let ws_status = String::from_utf8(out)?;
        assert!(
            ws_status.starts_with("HTTP/1.1 403"),
            "expected HTTP/1.1 403, got: {ws_status:?}"
        );
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn server_enforces_fail_closed_encryption_null_payload_and_rate_limit() -> TestResult {
    // 1. 5 bad PINs trigger RATE_LIMITED on attempt 6
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("4242")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let udp_port = srv.ports().udp;

    let r1: TestResult = async {
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        for _ in 0..5 {
            let resp = send_udp_and_recv(
                &sock,
                udp_port,
                &json!({ "t": "hello", "name": "Attacker", "pin": "0000" }),
            )
            .await?;
            assert_eq!(resp["t"], "welcome");
            assert_eq!(resp["pinOk"], false);
        }
        let locked = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "Attacker", "pin": "4242" }),
        )
        .await?;
        assert_eq!(locked["t"], "error");
        assert_eq!(locked["code"], "RATE_LIMITED");
        Ok(())
    }
    .await;
    srv.close().await;
    r1?;

    // 2. Separate server instance: plaintext rejected after ECDH + decrypted null doesn't crash
    let mut srv2 = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("9999")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let port2 = srv2.ports().udp;

    let r2: TestResult = async {
        let sock2 = UdpSocket::bind("127.0.0.1:0").await?;
        let mut client_sess = EncryptedSession::new();
        let ready = send_udp_and_recv(
            &sock2,
            port2,
            &json!({
                "t": "hello",
                "name": "Phone",
                "pubKey": client_sess.public_key_spki_b64(),
            }),
        )
        .await?;
        assert_eq!(ready["t"], "ecdh_ready");
        let server_pub = ready["pubKey"]
            .as_str()
            .ok_or("missing ecdh_ready.pubKey")?;
        client_sess.establish_from_peer_spki_b64(server_pub)?;

        let enc_hello = serde_json::to_value(client_sess.encrypt_json(&json!({
            "t": "hello",
            "name": "Phone",
            "pin": "9999",
        }))?)?;
        let welcome =
            client_sess.decrypt_value(&send_udp_and_recv(&sock2, port2, &enc_hello).await?)?;
        assert_eq!(welcome["pinOk"], true);

        // Plaintext mouse packet after encrypted session established -> ENC_REQUIRED
        let plain_resp = send_udp_and_recv(
            &sock2,
            port2,
            &json!({ "t": "mouse", "dx": 5, "dy": 0, "wheel": 0, "pan": 0, "btn": 0 }),
        )
        .await?;
        assert_eq!(plain_resp["t"], "error");
        assert_eq!(plain_resp["code"], "ENC_REQUIRED");

        // Spoofed plaintext hello without pubKey MUST NOT drop auth or session!
        let spoof_hello = send_udp_and_recv(
            &sock2,
            port2,
            &json!({ "t": "hello", "name": "Spoofer", "pin": "0000" }),
        )
        .await?;
        assert_eq!(spoof_hello["t"], "error");
        assert_eq!(spoof_hello["code"], "ENC_REQUIRED");

        let enc_ping =
            serde_json::to_value(client_sess.encrypt_json(&json!({ "t": "ping", "ts": 77 }))?)?;
        let pong =
            client_sess.decrypt_value(&send_udp_and_recv(&sock2, port2, &enc_ping).await?)?;
        assert_eq!(pong["t"], "pong");

        // Decrypted JSON null -> ENC_INVALID (must NOT crash server).
        let null_env = serde_json::to_value(client_sess.encrypt_json(&Value::Null)?)?;
        let null_resp = send_udp_and_recv(&sock2, port2, &null_env).await?;
        assert_eq!(null_resp["t"], "enc");
        let decrypted_err = client_sess.decrypt_value(&null_resp)?;
        assert_eq!(decrypted_err["t"], "error");
        assert_eq!(decrypted_err["code"], "ENC_INVALID");
        Ok(())
    }
    .await;
    srv2.close().await;
    r2
}

#[tokio::test]
async fn round_two_hardening_api_info_approval_revoke_null_path_and_vk_isolation() -> TestResult {
    // 1. Whitespace-only PIN must generate a random 4-digit PIN, never empty string
    let ws_pin = resolve_pin_config(Some("   "), false);
    assert!(
        ws_pin
            .as_deref()
            .is_some_and(|p| p.len() == 4 && p.bytes().all(|b| b.is_ascii_digit()))
    );

    // 2. KB + Gamepad same-VK isolation + cmd="constructor" safety
    let ctl = WinInputController::new(InputConfig {
        dry_run: true,
        ..InputConfig::default()
    });
    // Hold keyboard 'W' (HID 0x1A -> VK 0x57)
    ctl.handle_key(0, &[0x1A]);
    // Press then release gamepad stick up (also maps to VK 0x57)
    ctl.handle_gamepad(&GamepadInput {
        ly: -1.0,
        seq: 1,
        ..GamepadInput::default()
    });
    ctl.handle_gamepad(&GamepadInput {
        ly: 0.0,
        seq: 2,
        ..GamepadInput::default()
    });
    // Keyboard 'W' must still be held (no key-up emitted for VK 0x57)
    assert!(!ctl.recorded_events().iter().any(|e| matches!(
        e,
        InputEvent::Key {
            vk: 0x57,
            down: false,
            ..
        }
    )));
    ctl.handle_system("constructor");
    ctl.release_all();
    ctl.close();

    // 3. Server-level Round-2 checks in approval mode
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let web_port = srv.ports().web;
    let udp_port = srv.ports().udp;
    let required_pin = srv
        .required_pin()
        .ok_or("expected generated required_pin")?
        .to_string();

    let result: TestResult = async {
        let admin_tok = fetch_admin_token(web_port).await?;
        let sock = UdpSocket::bind("127.0.0.1:0").await?;

        // 3a. /api/info MUST NOT leak connectUri or live PIN
        let info_res = http_raw(web_port, "GET", "/api/info", &[], None).await?;
        assert_eq!(info_res.status, 200);
        let info: Value = serde_json::from_str(&info_res.body)?;
        assert!(info.get("connectUri").is_none());
        assert!(!info_res.body.contains(&format!("pin={required_pin}")));

        // 3b. /%00 null-byte path MUST return 400 without crashing server
        let null_path_res = http_raw(web_port, "GET", "/%00", &[], None).await?;
        assert_eq!(null_path_res.status, 400);

        // 3c. In approval mode, presenting required_pin over UDP MUST NOT bypass approval
        let pending = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({
                "t": "hello",
                "name": "SneakyPhone",
                "deviceId": "dev-r2-1",
                "pin": required_pin,
            }),
        )
        .await?;
        assert_eq!(pending["t"], "pair_pending");
        let verify_code = pending["verifyCode"].as_str().ok_or("missing verifyCode")?;

        // Approve device via loopback admin API with admin token + verifyCode
        let app_body = json!({ "deviceId": "dev-r2-1", "verifyCode": verify_code }).to_string();
        let app_res = http_raw(
            web_port,
            "POST",
            "/api/pair/approve",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "application/json"),
            ],
            Some(&app_body),
        )
        .await?;
        assert_eq!(app_res.status, 200);
        let welcome = recv_udp_json(&sock).await?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);

        // 3d. Revoking device MUST immediately terminate its live UDP session
        let rev_res = http_raw(
            web_port,
            "POST",
            "/api/devices/revoke",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "application/json"),
            ],
            Some(r#"{"deviceId":"dev-r2-1"}"#),
        )
        .await?;
        assert_eq!(rev_res.status, 200);

        let after_revoke = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "mouse", "dx": 4, "dy": 0, "wheel": 0, "pan": 0, "btn": 0 }),
        )
        .await?;
        assert_eq!(after_revoke["t"], "error");
        assert_eq!(after_revoke["code"], "AUTH_REQUIRED");
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn ecdh_handshake_transcript_is_ecdsa_signed_and_rejects_mitm() -> TestResult {
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let udp_port = srv.ports().udp;
    let expected_fp = srv.fingerprint().to_string();

    let result: TestResult = async {
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        let client_sess = EncryptedSession::new();
        let welcome = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({
                "t": "hello",
                "name": "VerifiedPhone",
                "pubKey": client_sess.public_key_spki_b64(),
            }),
        )
        .await?;
        assert_eq!(welcome["t"], "ecdh_ready");
        let server_pub = welcome["pubKey"].as_str().ok_or("missing pubKey")?;
        let id_pub = welcome["idPubKey"].as_str().ok_or("missing idPubKey")?;
        let sig = welcome["ecdhSig"].as_str().ok_or("missing ecdhSig")?;
        let host_id = welcome["hostId"].as_str().ok_or("missing hostId")?;

        // 1. Legitimate transcript verifies against host fingerprint
        assert!(verify_ecdh_transcript(
            id_pub,
            &expected_fp,
            host_id,
            client_sess.public_key_spki_b64(),
            server_pub,
            sig,
        ));

        // 2. MITM swapping server ephemeral pubKey fails verification
        let mitm_sess = EncryptedSession::new();
        assert!(!verify_ecdh_transcript(
            id_pub,
            &expected_fp,
            host_id,
            client_sess.public_key_spki_b64(),
            mitm_sess.public_key_spki_b64(),
            sig,
        ));

        // 3. Mismatched pinned fingerprint fails verification
        assert!(!verify_ecdh_transcript(
            id_pub,
            "00:11:22:33:44:55:66:77",
            host_id,
            client_sess.public_key_spki_b64(),
            server_pub,
            sig,
        ));
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn malformed_pubkey_fails_closed_and_remove_unblocks_devices() -> TestResult {
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        pin: Some(String::from("auto")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let web_port = srv.ports().web;
    let udp_port = srv.ports().udp;

    let result: TestResult = async {
        let admin_tok = fetch_admin_token(web_port).await?;
        let sock = UdpSocket::bind("127.0.0.1:0").await?;

        // 1. Malformed pubKey in Phase-1 hello MUST fail closed immediately with ECDH_FAILED
        let ecdh_err = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({
                "t": "hello",
                "name": "BadKeyPhone",
                "deviceId": "dev-bad-ecdh",
                "pubKey": "not-a-valid-spki-key!!!",
            }),
        )
        .await?;
        assert_eq!(ecdh_err["t"], "error");
        assert_eq!(ecdh_err["code"], "ECDH_FAILED");

        // Follow-up input must still require auth (no plaintext downgrade)
        let unauth_input = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "mouse", "dx": 5, "dy": 0, "wheel": 0, "pan": 0, "btn": 0 }),
        )
        .await?;
        assert_eq!(unauth_input["t"], "error");
        assert_eq!(unauth_input["code"], "AUTH_REQUIRED");

        // 2. Block a device, verify rejection, then unblock via /api/devices/remove
        let pending2 = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "BlockablePhone", "deviceId": "dev-block-1" }),
        )
        .await?;
        assert_eq!(pending2["t"], "pair_pending");

        let blk_res = http_raw(
            web_port,
            "POST",
            "/api/pair/reject",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "application/json"),
            ],
            Some(r#"{"deviceId":"dev-block-1","block":true}"#),
        )
        .await?;
        assert_eq!(blk_res.status, 200);
        let rejected = recv_udp_json(&sock).await?;
        assert_eq!(rejected["t"], "pair_rejected");
        assert_eq!(rejected["reason"], "blocked");

        // Still blocked on retry
        let retry_blocked = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "BlockablePhone", "deviceId": "dev-block-1" }),
        )
        .await?;
        assert_eq!(retry_blocked["t"], "pair_rejected");
        assert_eq!(retry_blocked["reason"], "blocked");

        // Unblock via /api/devices/remove
        let rem_res = http_raw(
            web_port,
            "POST",
            "/api/devices/remove",
            &[
                ("X-FlipPad-Admin-Token", &admin_tok),
                ("Content-Type", "application/json"),
            ],
            Some(r#"{"deviceId":"dev-block-1"}"#),
        )
        .await?;
        assert_eq!(rem_res.status, 200);
        let rem_json: Value = serde_json::from_str(&rem_res.body)?;
        assert_eq!(rem_json["ok"], true);

        // Can request pairing cleanly again
        let retry_after_unblock = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "BlockablePhone", "deviceId": "dev-block-1" }),
        )
        .await?;
        assert_eq!(retry_after_unblock["t"], "pair_pending");
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn duplicate_single_value_headers_and_oversized_header_rejected() -> TestResult {
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let web_port = srv.ports().web;

    let result: TestResult = async {
        let dup_origin = http_raw(
            web_port,
            "GET",
            "/api/devices",
            &[
                ("Origin", "http://evil.com"),
                ("Origin", "http://127.0.0.1"),
            ],
            None,
        )
        .await?;
        assert_eq!(dup_origin.status, 400);

        let dup_sfs = http_raw(
            web_port,
            "GET",
            "/api/pair/pending",
            &[
                ("Sec-Fetch-Site", "cross-site"),
                ("Sec-Fetch-Site", "same-origin"),
            ],
            None,
        )
        .await?;
        assert_eq!(dup_sfs.status, 400);

        let dup_cl = http_raw(
            web_port,
            "POST",
            "/api/pair/approve",
            &[
                ("Content-Type", "application/json"),
                ("Content-Length", "999"),
                ("Content-Length", "2"),
            ],
            None,
        )
        .await?;
        assert_eq!(dup_cl.status, 400);

        // Send a header crossing MAX_HTTP_HEADER_BYTES with `\r\n\r\n` arriving in the final read.
        let mut stream = TcpStream::connect(("127.0.0.1", web_port)).await?;
        let prefix = "GET /api/info HTTP/1.1\r\nHost: 127.0.0.1\r\nX-Pad: ";
        let pad_len_1 = 16_000 - prefix.len();
        stream.write_all(prefix.as_bytes()).await?;
        stream.write_all(&vec![b'A'; pad_len_1]).await?;
        stream.flush().await?;
        tokio::time::sleep(Duration::from_millis(20)).await;
        stream.write_all(&vec![b'B'; 450]).await?;
        stream.write_all(b"\r\n\r\n").await?;
        stream.flush().await?;

        let mut raw = Vec::new();
        timeout(Duration::from_secs(2), stream.read_to_end(&mut raw)).await??;
        let resp = String::from_utf8(raw)?;
        assert!(
            resp.starts_with("HTTP/1.1 431"),
            "expected HTTP/1.1 431, got: {resp:?}"
        );
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn pending_pairs_per_ip_cap_preserves_existing_requests() -> TestResult {
    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..ServerConfig::default()
    })
    .await?;
    let udp_port = srv.ports().udp;

    let result: TestResult = async {
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        for i in 1..=3 {
            let resp = send_udp_and_recv(
                &sock,
                udp_port,
                &json!({ "t": "hello", "name": format!("Phone{i}"), "deviceId": format!("dev-cap-{i}") }),
            )
            .await?;
            assert_eq!(resp["t"], "pair_pending");
        }
        let excess = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "Phone4", "deviceId": "dev-cap-4" }),
        )
        .await?;
        assert_eq!(excess["t"], "error");
        assert_eq!(excess["code"], "RATE_LIMITED");

        let pending = srv.pending_pairs();
        let ids: Vec<&str> = pending.iter().map(|p| p.device_id.as_str()).collect();
        assert_eq!(ids, vec!["dev-cap-1", "dev-cap-2", "dev-cap-3"]);
        Ok(())
    }
    .await;

    srv.close().await;
    result
}

#[tokio::test]
async fn no_pin_followed_by_pin_honors_explicit_pin_and_rejects_btn_float_overflow() -> TestResult {
    let cfg = parse_args(["--no-pin", "--pin", "4242"])?;
    assert!(!cfg.no_pin);
    assert_eq!(cfg.pair_mode, "pin");
    assert_eq!(
        resolve_pin_config(cfg.pin.as_deref(), cfg.no_pin).as_deref(),
        Some("4242")
    );

    let mut srv = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: None,
        ..cfg
    })
    .await?;
    assert_eq!(srv.required_pin(), Some("4242"));
    let udp_port = srv.ports().udp;
    let input = srv.input();

    let result: TestResult = async {
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        let welcome = send_udp_and_recv(
            &sock,
            udp_port,
            &json!({ "t": "hello", "name": "PinPhone", "pin": "4242" }),
        )
        .await?;
        assert_eq!(welcome["pinOk"], true);

        input.clear_events();
        let overflow_mouse = serde_json::to_vec(&json!({
            "t": "mouse",
            "dx": 0,
            "dy": 0,
            "wheel": 0,
            "pan": 0,
            "btn": 1e20,
        }))?;
        sock.send_to(&overflow_mouse, ("127.0.0.1", udp_port))
            .await?;

        let overflow_gp = serde_json::to_vec(&json!({
            "t": "gamepad",
            "btn": 1e20,
            "seq": 1e20,
        }))?;
        sock.send_to(&overflow_gp, ("127.0.0.1", udp_port)).await?;

        let pong = send_udp_and_recv(&sock, udp_port, &json!({ "t": "ping", "ts": 1 })).await?;
        assert_eq!(pong["t"], "pong");

        let events = input.recorded_events();
        assert!(
            !events
                .iter()
                .any(|e| matches!(e, InputEvent::MouseBtn { .. })),
            "expected no mouse button events for btn=1e20, got: {events:?}"
        );
        assert!(
            !events.iter().any(|e| matches!(e, InputEvent::Key { .. })),
            "expected no gamepad key events for btn=1e20, got: {events:?}"
        );
        Ok(())
    }
    .await;

    srv.close().await;
    result
}
