//! Encrypted E2E server tests ported 1:1 from
//! `windows-companion/test/encrypted-e2e.test.js`.

use std::collections::HashMap;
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
    headers: HashMap<String, String>,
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
    let mut lines = head.split("\r\n");
    let status_line = lines.next().ok_or("missing HTTP status line")?;
    let status: u16 = status_line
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
    Ok(HttpResp {
        status,
        headers,
        body: resp_body.to_string(),
    })
}

async fn send_udp_and_recv(sock: &UdpSocket, port: u16, msg: &Value) -> TestResult<Value> {
    let payload = serde_json::to_vec(msg)?;
    sock.send_to(&payload, ("127.0.0.1", port)).await?;
    let mut buf = [0u8; 65_535];
    let (n, _) = timeout(Duration::from_millis(1500), sock.recv_from(&mut buf)).await??;
    let parsed: Value = serde_json::from_slice(&buf[..n])?;
    Ok(parsed)
}

#[tokio::test]
async fn server_negotiates_ecdh_udp_session_auth_token_qr_and_devices() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("4242")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();
    let host_fp = server.fingerprint().to_string();

    let result: TestResult = async {
        // 1. /api/qr returns valid SVG QR code
        let qr_res = http_request(ports.web, "GET", "/api/qr", None).await?;
        assert_eq!(qr_res.status, 200);
        assert!(
            qr_res
                .headers
                .get("content-type")
                .is_some_and(|ct| ct.contains("image/svg+xml"))
        );
        assert!(qr_res.body.starts_with("<svg "));

        // 2. UDP encrypted handshake + encrypted telemetry round-trip
        let mut phone_session = EncryptedSession::new();
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        let welcome = send_udp_and_recv(
            &sock,
            ports.udp,
            &json!({
                "t": "hello",
                "name": "Test Phone",
                "proto": 1,
                "pin": "4242",
                "deviceId": "test-phone-1",
                "pubKey": phone_session.public_key_spki_b64(),
            }),
        )
        .await?;
        assert_eq!(welcome["t"], "welcome");
        assert_eq!(welcome["pinOk"], true);
        let server_pub = welcome["pubKey"].as_str().ok_or("missing welcome.pubKey")?;
        let auth_token = welcome["authToken"]
            .as_str()
            .ok_or("missing welcome.authToken")?;
        assert_eq!(welcome["fp"], host_fp);

        phone_session.establish_from_peer_spki_b64(server_pub)?;

        // Send encrypted telemetry request and verify encrypted reply
        let enc_req =
            serde_json::to_value(phone_session.encrypt_json(&json!({ "t": "telemetry" }))?)?;
        let enc_reply = send_udp_and_recv(&sock, ports.udp, &enc_req).await?;
        assert_eq!(enc_reply["t"], "enc");
        let plain_reply = phone_session.decrypt_value(&enc_reply)?;
        assert_eq!(plain_reply["t"], "telemetry");
        assert_eq!(plain_reply["app"], "dry-run");

        // Plaintext downgrade (omitting pubKey for an ECDH-paired device) must be rejected.
        let sock_downgrade = UdpSocket::bind("127.0.0.1:0").await?;
        let downgraded = send_udp_and_recv(
            &sock_downgrade,
            ports.udp,
            &json!({
                "t": "hello",
                "name": "Test Phone",
                "proto": 1,
                "deviceId": "test-phone-1",
                "authToken": auth_token,
            }),
        )
        .await?;
        assert_eq!(downgraded["pinOk"], false);

        // Reconnect using persistent authToken + fresh ephemeral ECDH pubKey + rotateToken WITHOUT PIN.
        let sock2 = UdpSocket::bind("127.0.0.1:0").await?;
        let phone_session2 = EncryptedSession::new();
        let welcome2 = send_udp_and_recv(
            &sock2,
            ports.udp,
            &json!({
                "t": "hello",
                "name": "Test Phone",
                "proto": 1,
                "deviceId": "test-phone-1",
                "authToken": auth_token,
                "pubKey": phone_session2.public_key_spki_b64(),
                "rotateToken": true,
            }),
        )
        .await?;
        assert_eq!(welcome2["pinOk"], true);
        let rotated_token = welcome2["authToken"]
            .as_str()
            .ok_or("missing rotated welcome.authToken")?;
        assert_ne!(rotated_token, auth_token);

        // Presenting the rotated token retires the old token immediately.
        let sock3 = UdpSocket::bind("127.0.0.1:0").await?;
        let phone_session3 = EncryptedSession::new();
        let welcome3 = send_udp_and_recv(
            &sock3,
            ports.udp,
            &json!({
                "t": "hello",
                "name": "Test Phone",
                "proto": 1,
                "deviceId": "test-phone-1",
                "authToken": rotated_token,
                "pubKey": phone_session3.public_key_spki_b64(),
            }),
        )
        .await?;
        assert_eq!(welcome3["pinOk"], true);
        let stale_reply = send_udp_and_recv(
            &sock3,
            ports.udp,
            &json!({
                "t": "hello",
                "name": "Test Phone",
                "proto": 1,
                "deviceId": "test-phone-1",
                "authToken": auth_token,
                "pubKey": EncryptedSession::new().public_key_spki_b64(),
            }),
        )
        .await?;
        assert_eq!(stale_reply["pinOk"], false);

        // 3. /api/devices lists and revokes paired device
        let dev_list = http_request(ports.web, "GET", "/api/devices", None).await?;
        assert_eq!(dev_list.status, 200);
        let parsed: Value = serde_json::from_str(&dev_list.body)?;
        let devices = parsed["devices"]
            .as_array()
            .ok_or("missing devices array")?;
        assert_eq!(devices.len(), 1);
        assert_eq!(devices[0]["deviceId"], "test-phone-1");

        let revoke_res = http_request(
            ports.web,
            "POST",
            "/api/devices/revoke",
            Some(&json!({ "deviceId": "test-phone-1" })),
        )
        .await?;
        let revoke_json: Value = serde_json::from_str(&revoke_res.body)?;
        assert_eq!(revoke_json["ok"], true);
        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[tokio::test]
async fn server_silently_drops_udp_announce_and_error_frames() -> TestResult {
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        pin: Some(String::from("4829")),
        dry_run: true,
        quiet: true,
        beacon: false,
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();
    let host_id = server.host_id().to_string();

    let result: TestResult = async {
        let sock = UdpSocket::bind("127.0.0.1:0").await?;
        let announce = serde_json::to_vec(&json!({
            "t": "announce",
            "hostId": host_id,
            "hostName": "Test-PC",
            "ip": "127.0.0.1",
            "port": ports.udp,
        }))?;
        let err_frame = serde_json::to_vec(&json!({
            "t": "error",
            "code": "AUTH_REQUIRED",
            "msg": "echo",
        }))?;
        sock.send_to(&announce, ("127.0.0.1", ports.udp)).await?;
        sock.send_to(&err_frame, ("127.0.0.1", ports.udp)).await?;

        let mut buf = [0u8; 4096];
        let recv = timeout(Duration::from_millis(150), sock.recv_from(&mut buf)).await;
        assert!(
            recv.is_err(),
            "announce/error frames must never elicit a UDP reply"
        );

        let info_res = http_request(ports.web, "GET", "/api/info", None).await?;
        assert_eq!(info_res.status, 200);
        let info: Value = serde_json::from_str(&info_res.body)?;
        assert_eq!(
            info["messagesReceived"], 0,
            "UDP announce/error frames must be dropped before session tracking"
        );
        Ok(())
    }
    .await;

    server.close().await;
    result
}
