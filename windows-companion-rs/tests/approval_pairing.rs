//! 1-tap approval pairing test ported 1:1 from
//! `windows-companion/test/approval-pairing.test.js`.

use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use flippad_companion::crypto::EncryptedSession;
use flippad_companion::protocol::{WsDecoder, compute_ws_accept_key};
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
    body: String,
}

async fn fetch_admin_token(port: u16) -> TestResult<String> {
    let resp = http_request_with_headers(port, "GET", "/desktop", &[], None).await?;
    assert_eq!(resp.status, 200, "GET /desktop failed: {}", resp.status);
    let marker = "name=\"flippad-admin-token\" content=\"";
    let start = resp
        .body
        .find(marker)
        .ok_or("missing flippad-admin-token meta tag in /desktop")?
        + marker.len();
    let end = resp.body[start..]
        .find('"')
        .ok_or("unterminated flippad-admin-token meta tag")?
        + start;
    let token = resp.body[start..end].to_string();
    assert!(!token.is_empty() && token != "__FLIPPAD_ADMIN_TOKEN__");
    Ok(token)
}

async fn http_request(
    port: u16,
    method: &str,
    path: &str,
    body_obj: Option<&Value>,
) -> TestResult<HttpResp> {
    let token = fetch_admin_token(port).await?;
    http_request_with_headers(
        port,
        method,
        path,
        &[("X-FlipPad-Admin-Token", &token)],
        body_obj,
    )
    .await
}

async fn http_request_with_headers(
    port: u16,
    method: &str,
    path: &str,
    extra_headers: &[(&str, &str)],
    body_obj: Option<&Value>,
) -> TestResult<HttpResp> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let body = body_obj.map(Value::to_string).unwrap_or_default();
    let mut hdrs = String::new();
    for (k, v) in extra_headers {
        hdrs.push_str(&format!("{k}: {v}\r\n"));
    }
    let req = if body_obj.is_some() {
        format!(
            "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\nContent-Type: application/json\r\n{hdrs}Content-Length: {}\r\n\r\n{body}",
            body.len()
        )
    } else {
        format!("{method} {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n{hdrs}\r\n")
    };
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

async fn recv_udp_json(sock: &UdpSocket) -> TestResult<Value> {
    let mut buf = [0u8; 65_535];
    let (n, _) = timeout(Duration::from_millis(1500), sock.recv_from(&mut buf)).await??;
    let parsed: Value = serde_json::from_slice(&buf[..n])?;
    Ok(parsed)
}

fn is_verify_code(code: &str) -> bool {
    let bytes = code.as_bytes();
    bytes.len() == 9
        && bytes[4] == b'-'
        && bytes
            .iter()
            .enumerate()
            .all(|(i, &b)| i == 4 || b.is_ascii_digit() || (b'A'..=b'F').contains(&b))
}

#[tokio::test]
async fn one_tap_approval_pairing_queues_allows_and_blocks() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        let mut phone_session = EncryptedSession::new();
        let sock = UdpSocket::bind("127.0.0.1:0").await?;

        // 1. Unpaired phone sends credential-free Phase-1 hello (ECDH init)
        let ecdh_init = serde_json::to_vec(&json!({
            "t": "hello",
            "name": "Test Phone",
            "proto": 1,
            "pubKey": phone_session.public_key_spki_b64(),
        }))?;
        sock.send_to(&ecdh_init, ("127.0.0.1", ports.udp)).await?;
        let ready = recv_udp_json(&sock).await?;
        assert_eq!(ready["t"], "ecdh_ready");
        let server_pub = ready["pubKey"]
            .as_str()
            .ok_or("missing ecdh_ready.pubKey")?;
        phone_session.establish_from_peer_spki_b64(server_pub)?;

        // Phase-2 hello strictly inside enc -> receives encrypted pair_pending with verifyCode
        let enc_hello = serde_json::to_vec(&phone_session.encrypt_json(&json!({
            "t": "hello",
            "name": "Test Phone",
            "proto": 1,
            "deviceId": "test-approval-1",
            "fp": "11:22:33:44:55:66:77:88",
        }))?)?;
        sock.send_to(&enc_hello, ("127.0.0.1", ports.udp)).await?;
        let pending_env = recv_udp_json(&sock).await?;
        assert_eq!(pending_env["t"], "enc");
        let pending_reply = phone_session.decrypt_value(&pending_env)?;
        assert_eq!(pending_reply["t"], "pair_pending");
        let verify_code = pending_reply["verifyCode"]
            .as_str()
            .ok_or("missing verifyCode")?;
        assert!(
            is_verify_code(verify_code),
            "unexpected verifyCode format: {verify_code}"
        );

        // 2. Desktop UI polls /api/pair/pending and sees the phone
        let list_res = http_request(ports.web, "GET", "/api/pair/pending", None).await?;
        assert_eq!(list_res.status, 200);
        let list_json: Value = serde_json::from_str(&list_res.body)?;
        let pending_items = list_json["pending"]
            .as_array()
            .ok_or("missing pending array")?;
        assert_eq!(pending_items.len(), 1);
        assert_eq!(pending_items[0]["deviceId"], "test-approval-1");
        assert_eq!(pending_items[0]["verifyCode"], verify_code);

        // 2b. Approving with missing or wrong verifyCode MUST fail (return ok: false).
        let bad_approve = http_request(
            ports.web,
            "POST",
            "/api/pair/approve",
            Some(&json!({ "deviceId": "test-approval-1", "verifyCode": "0000-0000" })),
        )
        .await?;
        assert_eq!(bad_approve.status, 200);
        assert_eq!(
            serde_json::from_str::<Value>(&bad_approve.body)?["ok"],
            false
        );

        // 3. User clicks ALLOW with matching verifyCode -> server pushes ENCRYPTED welcome over UDP
        let approve_res = http_request(
            ports.web,
            "POST",
            "/api/pair/approve",
            Some(&json!({ "deviceId": "test-approval-1", "verifyCode": verify_code })),
        )
        .await?;
        assert_eq!(approve_res.status, 200);
        let approve_json: Value = serde_json::from_str(&approve_res.body)?;
        assert_eq!(approve_json["ok"], true);

        let welcome_env = recv_udp_json(&sock).await?;
        assert_eq!(welcome_env["t"], "enc");
        let welcome = phone_session.decrypt_value(&welcome_env)?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);
        assert!(welcome["authToken"].as_str().is_some_and(|s| !s.is_empty()));

        // 4. Phone sends encrypted ping -> receives encrypted pong
        let enc_ping =
            serde_json::to_vec(&phone_session.encrypt_json(&json!({ "t": "ping", "ts": 12345 }))?)?;
        sock.send_to(&enc_ping, ("127.0.0.1", ports.udp)).await?;
        let enc_pong = recv_udp_json(&sock).await?;
        assert_eq!(enc_pong["t"], "enc");
        let plain_pong = phone_session.decrypt_value(&enc_pong)?;
        assert_eq!(plain_pong["t"], "pong");
        assert_eq!(plain_pong["ts"], 12345);

        // 5. Second phone gets blocked -> future hello is immediately rejected
        let sock2 = UdpSocket::bind("127.0.0.1:0").await?;
        let stranger_hello = serde_json::to_vec(&json!({
            "t": "hello",
            "name": "Stranger Phone",
            "proto": 1,
            "deviceId": "stranger-99",
        }))?;
        sock2
            .send_to(&stranger_hello, ("127.0.0.1", ports.udp))
            .await?;
        assert_eq!(recv_udp_json(&sock2).await?["t"], "pair_pending");

        let rej_res = http_request(
            ports.web,
            "POST",
            "/api/pair/reject",
            Some(&json!({ "deviceId": "stranger-99", "block": true })),
        )
        .await?;
        assert_eq!(rej_res.status, 200);
        let rej = recv_udp_json(&sock2).await?;
        assert_eq!(rej["t"], "pair_rejected");
        assert_eq!(rej["reason"], "blocked");

        // Retrying after block is immediately rejected without queuing
        sock2
            .send_to(&stranger_hello, ("127.0.0.1", ports.udp))
            .await?;
        assert_eq!(recv_udp_json(&sock2).await?["reason"], "blocked");
        Ok(())
    }
    .await;

    server.close().await;
    result
}

struct TestWs {
    stream: TcpStream,
    decoder: WsDecoder,
    queued: Vec<Value>,
}

impl TestWs {
    async fn connect(port: u16) -> TestResult<Self> {
        let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
        let mut key_raw = [0u8; 16];
        OsRng.fill_bytes(&mut key_raw);
        let ws_key = STANDARD.encode(key_raw);
        let req = format!(
            "GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {ws_key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        );
        stream.write_all(req.as_bytes()).await?;

        let mut head = Vec::new();
        let mut buf = [0u8; 2048];
        let split_at = loop {
            let n = timeout(Duration::from_secs(2), stream.read(&mut buf)).await??;
            if n == 0 {
                return Err("WS handshake closed early".into());
            }
            head.extend_from_slice(&buf[..n]);
            if let Some(pos) = head.windows(4).position(|w| w == b"\r\n\r\n") {
                break pos;
            }
        };
        let header_text = std::str::from_utf8(&head[..split_at])?;
        assert!(
            header_text.starts_with("HTTP/1.1 101"),
            "unexpected WS response: {header_text}"
        );
        let expected_accept = compute_ws_accept_key(&ws_key);
        assert!(
            header_text
                .to_ascii_lowercase()
                .contains(&expected_accept.to_ascii_lowercase()),
            "missing matching Sec-WebSocket-Accept"
        );

        let mut decoder = WsDecoder::new(64 * 1024);
        let mut queued = Vec::new();
        let trailing = &head[split_at + 4..];
        if !trailing.is_empty() {
            for frame in decoder.push(trailing)? {
                if frame.opcode == 1 {
                    queued.push(serde_json::from_slice(&frame.payload)?);
                }
            }
        }
        Ok(Self {
            stream,
            decoder,
            queued,
        })
    }

    async fn send_json(&mut self, msg: &Value) -> TestResult {
        let payload = serde_json::to_vec(msg)?;
        let mut mask = [0u8; 4];
        OsRng.fill_bytes(&mut mask);
        let mut frame = Vec::with_capacity(10 + payload.len());
        frame.push(0x81);
        if payload.len() < 126 {
            frame.push(0x80 | payload.len() as u8);
        } else {
            frame.push(0x80 | 126);
            frame.extend_from_slice(&(payload.len() as u16).to_be_bytes());
        }
        frame.extend_from_slice(&mask);
        for (i, &b) in payload.iter().enumerate() {
            frame.push(b ^ mask[i & 3]);
        }
        self.stream.write_all(&frame).await?;
        Ok(())
    }

    async fn recv_json(&mut self) -> TestResult<Value> {
        if !self.queued.is_empty() {
            return Ok(self.queued.remove(0));
        }
        let mut buf = [0u8; 4096];
        loop {
            let n = timeout(Duration::from_millis(1500), self.stream.read(&mut buf)).await??;
            if n == 0 {
                return Err("WS connection closed before JSON message".into());
            }
            for frame in self.decoder.push(&buf[..n])? {
                if frame.opcode == 1 {
                    self.queued.push(serde_json::from_slice(&frame.payload)?);
                }
            }
            if !self.queued.is_empty() {
                return Ok(self.queued.remove(0));
            }
        }
    }
}

#[tokio::test]
async fn ws_approval_persists_device_id_and_reconnects_without_reprompt() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        // 1. Browser connects with persistent deviceId and no PIN -> queued for 1-tap approval.
        let mut ws1 = TestWs::connect(ports.web).await?;
        ws1.send_json(&json!({
            "t": "hello",
            "name": "FlipPad Web",
            "proto": 1,
            "deviceId": "web-test-persist-1",
        }))
        .await?;
        let pending = ws1.recv_json().await?;
        assert_eq!(pending["t"], "pair_pending");

        // 2. Desktop approves once with matching verifyCode -> receives welcome with pinOk=true and persistent authToken.
        let verify_code = pending["verifyCode"].as_str().ok_or("missing verifyCode")?;
        let approve_res = http_request(
            ports.web,
            "POST",
            "/api/pair/approve",
            Some(&json!({ "deviceId": "web-test-persist-1", "verifyCode": verify_code })),
        )
        .await?;
        assert_eq!(approve_res.status, 200);
        let welcome = ws1.recv_json().await?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);
        let auth_token = welcome["authToken"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("missing authToken in WS welcome")?
            .to_string();
        drop(ws1);

        // 3. Reconnect with same deviceId + authToken -> immediate welcome without pending popup.
        let mut ws2 = TestWs::connect(ports.web).await?;
        ws2.send_json(&json!({
            "t": "hello",
            "name": "FlipPad Web",
            "proto": 1,
            "deviceId": "web-test-persist-1",
            "authToken": auth_token,
        }))
        .await?;
        let welcome2 = ws2.recv_json().await?;
        assert_eq!(welcome2["t"], "welcome");
        assert_eq!(welcome2["pinOk"], true);

        let list_res = http_request(ports.web, "GET", "/api/pair/pending", None).await?;
        assert_eq!(list_res.status, 200);
        let list_json: Value = serde_json::from_str(&list_res.body)?;
        assert_eq!(
            list_json["pending"].as_array().map(Vec::len),
            Some(0),
            "trusted browser reconnect should not queue another approval request"
        );
        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[tokio::test]
async fn ws_anonymous_approval_deduplicates_pending_and_honors_block() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        // Two anonymous reconnects from different ephemeral TCP ports collapse into 1 pending row.
        let mut ws1 = TestWs::connect(ports.web).await?;
        ws1.send_json(&json!({ "t": "hello", "name": "FlipPad Web", "proto": 1 }))
            .await?;
        assert_eq!(ws1.recv_json().await?["t"], "pair_pending");
        drop(ws1);

        let mut ws2 = TestWs::connect(ports.web).await?;
        ws2.send_json(&json!({ "t": "hello", "name": "FlipPad Web", "proto": 1 }))
            .await?;
        assert_eq!(ws2.recv_json().await?["t"], "pair_pending");

        let list_res = http_request(ports.web, "GET", "/api/pair/pending", None).await?;
        assert_eq!(list_res.status, 200);
        let list_json: Value = serde_json::from_str(&list_res.body)?;
        let pending = list_json["pending"]
            .as_array()
            .ok_or("missing pending array")?;
        assert_eq!(pending.len(), 1);
        let anon_id = pending[0]["deviceId"]
            .as_str()
            .ok_or("missing fallback deviceId")?
            .to_string();
        assert_eq!(anon_id, "anon-127.0.0.1-flippad-web");

        // Block that fallback ID -> future anonymous reconnects are immediately rejected.
        let rej_res = http_request(
            ports.web,
            "POST",
            "/api/pair/reject",
            Some(&json!({ "deviceId": anon_id, "block": true })),
        )
        .await?;
        assert_eq!(rej_res.status, 200);
        assert_eq!(ws2.recv_json().await?["reason"], "blocked");
        drop(ws2);

        let mut ws3 = TestWs::connect(ports.web).await?;
        ws3.send_json(&json!({ "t": "hello", "name": "FlipPad Web", "proto": 1 }))
            .await?;
        let rej2 = ws3.recv_json().await?;
        assert_eq!(rej2["t"], "pair_rejected");
        assert_eq!(rej2["reason"], "blocked");

        let list_after = http_request(ports.web, "GET", "/api/pair/pending", None).await?;
        let after_json: Value = serde_json::from_str(&list_after.body)?;
        assert_eq!(after_json["pending"].as_array().map(Vec::len), Some(0));
        Ok(())
    }
    .await;

    server.close().await;
    result
}
