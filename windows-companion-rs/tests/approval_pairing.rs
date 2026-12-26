//! 1-tap approval pairing test ported 1:1 from
//! `windows-companion/test/approval-pairing.test.js`.

use std::time::Duration;

use flippad_companion::crypto::EncryptedSession;
use flippad_companion::server::{FlipPadServer, ServerConfig};
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpStream, UdpSocket};
use tokio::time::timeout;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

struct HttpResp {
    status: u16,
    body: String,
}

async fn http_request(
    port: u16,
    method: &str,
    path: &str,
    body_obj: Option<&Value>,
) -> TestResult<HttpResp> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let body = body_obj.map(Value::to_string).unwrap_or_default();
    let req = if body_obj.is_some() {
        format!(
            "{method} {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{body}",
            body.len()
        )
    } else {
        format!("{method} {path} HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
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

        // 1. Unpaired phone taps Connect (no PIN) -> receives pair_pending with verifyCode
        let hello = serde_json::to_vec(&json!({
            "t": "hello",
            "name": "Test Phone",
            "proto": 1,
            "deviceId": "test-approval-1",
            "pubKey": phone_session.public_key_spki_b64(),
            "fp": "11:22:33:44:55:66:77:88",
        }))?;
        sock.send_to(&hello, ("127.0.0.1", ports.udp)).await?;
        let pending_reply = recv_udp_json(&sock).await?;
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

        // 3. User clicks ALLOW -> server pushes E2E welcome over UDP immediately
        let approve_res = http_request(
            ports.web,
            "POST",
            "/api/pair/approve",
            Some(&json!({ "deviceId": "test-approval-1" })),
        )
        .await?;
        assert_eq!(approve_res.status, 200);
        let approve_json: Value = serde_json::from_str(&approve_res.body)?;
        assert_eq!(approve_json["ok"], true);

        let welcome = recv_udp_json(&sock).await?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);
        let server_pub = welcome["pubKey"].as_str().ok_or("missing welcome.pubKey")?;
        assert!(welcome["authToken"].as_str().is_some_and(|s| !s.is_empty()));

        // 4. Phone completes ECDH and sends encrypted ping -> receives encrypted pong
        phone_session.establish_from_peer_spki_b64(server_pub)?;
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
