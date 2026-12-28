//! End-to-end HTTPS/WSS (Windows SChannel), CA distribution, HSTS absence,
//! one-time pair/handoff ticket, revoked approval, plaintext Web fingerprint,
//! consumer `id`/`code`, QR SVG, origin/Sec-Fetch-Site, and `pending_pairs`
//! replacement integration tests.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::time::Duration;

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD;
use flippad_companion::input::InputEvent;
use flippad_companion::protocol::{NetworkInfo, WsDecoder, compute_ws_accept_key};
use flippad_companion::server::{FlipPadServer, ServerConfig};
use rand::RngCore as _;
use rand::rngs::OsRng;
use serde_json::{Value, json};
use sha2::{Digest as _, Sha256};
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};
use tokio::net::TcpStream;
use tokio::time::timeout;

type TestResult<T = ()> = Result<T, Box<dyn std::error::Error>>;

struct TempDir(PathBuf);

impl TempDir {
    fn new(prefix: &str) -> TestResult<Self> {
        let path = std::env::temp_dir().join(format!("{prefix}-{}", uuid::Uuid::new_v4()));
        std::fs::create_dir_all(&path)?;
        Ok(Self(path))
    }

    fn path(&self) -> &Path {
        &self.0
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

fn test_net_info() -> NetworkInfo {
    NetworkInfo {
        primary_ip: String::from("192.168.1.42"),
        lan_ips: vec![String::from("192.168.1.42")],
        tailscale_ip: None,
        tailscale_ips: Vec::new(),
        broadcast_ips: Vec::new(),
    }
}

fn sha256_colon_hex(bytes: &[u8]) -> String {
    let digest = Sha256::digest(bytes);
    digest
        .iter()
        .map(|b| format!("{b:02X}"))
        .collect::<Vec<_>>()
        .join(":")
}

struct HttpResp {
    status: u16,
    headers: HashMap<String, String>,
    body: Vec<u8>,
}

impl HttpResp {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .get(&name.to_ascii_lowercase())
            .map(String::as_str)
    }

    fn body_utf8(&self) -> TestResult<&str> {
        Ok(std::str::from_utf8(&self.body)?)
    }

    fn assert_no_hsts(&self, label: &str) {
        assert!(
            self.header("strict-transport-security").is_none(),
            "{label} must NOT send Strict-Transport-Security (HSTS breaks HTTP port)"
        );
    }
}

async fn send_http<S>(
    stream: &mut S,
    host_header: &str,
    method: &str,
    path: &str,
    extra_headers: &[(&str, &str)],
    body_opt: Option<&[u8]>,
) -> TestResult<HttpResp>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    let mut req =
        format!("{method} {path} HTTP/1.1\r\nHost: {host_header}\r\nConnection: close\r\n");
    for (k, v) in extra_headers {
        req.push_str(k);
        req.push_str(": ");
        req.push_str(v);
        req.push_str("\r\n");
    }
    if let Some(body) = body_opt {
        req.push_str(&format!("Content-Length: {}\r\n", body.len()));
    }
    req.push_str("\r\n");

    stream.write_all(req.as_bytes()).await?;
    if let Some(body) = body_opt {
        stream.write_all(body).await?;
    }
    stream.flush().await?;

    let mut raw = Vec::new();
    let mut buf = [0u8; 4096];
    loop {
        match timeout(Duration::from_secs(3), stream.read(&mut buf)).await? {
            Ok(0) => break,
            Ok(n) => raw.extend_from_slice(&buf[..n]),
            // SChannel may surface UnexpectedEof when peer closes right after Content-Length.
            Err(e) if e.kind() == std::io::ErrorKind::UnexpectedEof => break,
            Err(e) => return Err(e.into()),
        }
    }

    let split_at = raw
        .windows(4)
        .position(|w| w == b"\r\n\r\n")
        .ok_or("missing HTTP header terminator")?;
    let head = std::str::from_utf8(&raw[..split_at])?;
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
    let body = raw[split_at + 4..].to_vec();
    Ok(HttpResp {
        status,
        headers,
        body,
    })
}

async fn http_req(
    port: u16,
    method: &str,
    path: &str,
    extra_headers: &[(&str, &str)],
    json_body: Option<&Value>,
) -> TestResult<HttpResp> {
    let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
    let body_bytes = json_body.map(Value::to_string).map(String::into_bytes);
    let mut hdrs = extra_headers.to_vec();
    let has_ct = hdrs
        .iter()
        .any(|(k, _)| k.eq_ignore_ascii_case("content-type"));
    if json_body.is_some() && !has_ct {
        hdrs.push(("Content-Type", "application/json"));
    }
    send_http(
        &mut stream,
        &format!("127.0.0.1:{port}"),
        method,
        path,
        &hdrs,
        body_bytes.as_deref(),
    )
    .await
}

struct TestWs<S> {
    stream: S,
    decoder: WsDecoder,
    queued: Vec<Value>,
}

impl<S> TestWs<S>
where
    S: AsyncRead + AsyncWrite + Unpin,
{
    async fn handshake(mut stream: S, host_header: &str) -> TestResult<Self> {
        let mut key_raw = [0u8; 16];
        OsRng.fill_bytes(&mut key_raw);
        let ws_key = STANDARD.encode(key_raw);
        let req = format!(
            "GET /ws HTTP/1.1\r\nHost: {host_header}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: {ws_key}\r\nSec-WebSocket-Version: 13\r\n\r\n"
        );
        stream.write_all(req.as_bytes()).await?;
        stream.flush().await?;

        let mut head = Vec::new();
        let mut buf = [0u8; 2048];
        let split_at = loop {
            let n = timeout(Duration::from_secs(3), stream.read(&mut buf)).await??;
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
        assert!(
            !header_text
                .to_ascii_lowercase()
                .contains("strict-transport-security"),
            "WS upgrade response must NOT include HSTS"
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
        self.stream.flush().await?;
        Ok(())
    }

    async fn recv_json(&mut self) -> TestResult<Value> {
        if !self.queued.is_empty() {
            return Ok(self.queued.remove(0));
        }
        let mut buf = [0u8; 4096];
        loop {
            let n = timeout(Duration::from_secs(2), self.stream.read(&mut buf)).await??;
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

async fn connect_ws(port: u16) -> TestResult<TestWs<TcpStream>> {
    let stream = TcpStream::connect(("127.0.0.1", port)).await?;
    TestWs::handshake(stream, &format!("127.0.0.1:{port}")).await
}

#[cfg(windows)]
mod tls_client {
    use std::io::{self, Read, Write};
    use std::pin::Pin;
    use std::ptr::null_mut;
    use std::task::{Context, Poll};

    use schannel::cert_context::CertContext;
    use schannel::cert_store::{CertAdd, CertStore, Memory};
    use schannel::schannel_cred::{Direction, Protocol, SchannelCred};
    use schannel::tls_stream::{self, HandshakeError, MidHandshakeTlsStream};
    use tokio::io::{AsyncRead, AsyncWrite, ReadBuf};
    use tokio::net::TcpStream;

    pub struct AllowStd {
        inner: TcpStream,
        context: *mut (),
    }

    // SAFETY: `context` is only set for the synchronous duration of a `poll_*` call
    // on the owning task and cleared by `ContextGuard::drop` before returning.
    unsafe impl Send for AllowStd {}
    // SAFETY: Same invariant as `Send`; `AllowStd` is never polled concurrently.
    unsafe impl Sync for AllowStd {}

    impl AllowStd {
        fn with_context<F, R>(&mut self, f: F) -> io::Result<R>
        where
            F: FnOnce(&mut Context<'_>, Pin<&mut TcpStream>) -> Poll<io::Result<R>>,
        {
            if self.context.is_null() {
                return Err(io::Error::other("AllowStd polled outside task context"));
            }
            // SAFETY: `self.context` holds a live `&mut Context<'_>` set by the caller
            // and cleared before returning from `poll`.
            let cx = unsafe { &mut *(self.context.cast::<Context<'_>>()) };
            match f(cx, Pin::new(&mut self.inner)) {
                Poll::Ready(r) => r,
                Poll::Pending => Err(io::Error::from(io::ErrorKind::WouldBlock)),
            }
        }
    }

    impl Read for AllowStd {
        fn read(&mut self, buf: &mut [u8]) -> io::Result<usize> {
            let mut rbuf = ReadBuf::new(buf);
            self.with_context(|cx, stream| stream.poll_read(cx, &mut rbuf))?;
            Ok(rbuf.filled().len())
        }
    }

    impl Write for AllowStd {
        fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
            self.with_context(|cx, stream| stream.poll_write(cx, buf))
        }

        fn flush(&mut self) -> io::Result<()> {
            self.with_context(|cx, stream| stream.poll_flush(cx))
        }
    }

    struct ContextGuard<'a>(&'a mut tls_stream::TlsStream<AllowStd>);

    impl Drop for ContextGuard<'_> {
        fn drop(&mut self) {
            self.0.get_mut().context = null_mut();
        }
    }

    pub struct ClientTlsStream(tls_stream::TlsStream<AllowStd>);

    impl ClientTlsStream {
        fn with_context<F, R>(&mut self, cx: &mut Context<'_>, f: F) -> Poll<io::Result<R>>
        where
            F: FnOnce(&mut tls_stream::TlsStream<AllowStd>) -> io::Result<R>,
        {
            self.0.get_mut().context = (cx as *mut Context<'_>).cast::<()>();
            let guard = ContextGuard(&mut self.0);
            let res = f(guard.0);
            drop(guard);
            match res {
                Ok(v) => Poll::Ready(Ok(v)),
                Err(ref e) if e.kind() == io::ErrorKind::WouldBlock => Poll::Pending,
                Err(e) => Poll::Ready(Err(e)),
            }
        }
    }

    impl AsyncRead for ClientTlsStream {
        fn poll_read(
            mut self: Pin<&mut Self>,
            cx: &mut Context<'_>,
            buf: &mut ReadBuf<'_>,
        ) -> Poll<io::Result<()>> {
            self.with_context(cx, |s| {
                let slice = buf.initialize_unfilled();
                let n = s.read(slice)?;
                buf.advance(n);
                Ok(())
            })
        }
    }

    impl AsyncWrite for ClientTlsStream {
        fn poll_write(
            mut self: Pin<&mut Self>,
            cx: &mut Context<'_>,
            buf: &[u8],
        ) -> Poll<io::Result<usize>> {
            self.with_context(cx, |s| s.write(buf))
        }

        fn poll_flush(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
            self.with_context(cx, Write::flush)
        }

        fn poll_shutdown(mut self: Pin<&mut Self>, cx: &mut Context<'_>) -> Poll<io::Result<()>> {
            let res = self.with_context(cx, |s| {
                if let Err(err) = s.shutdown() {
                    if err.kind() != io::ErrorKind::WouldBlock {
                        return Ok(());
                    }
                    return Err(err);
                }
                Ok(())
            });
            match res {
                Poll::Pending => Poll::Pending,
                Poll::Ready(Ok(())) => Pin::new(&mut self.0.get_mut().inner).poll_shutdown(cx),
                Poll::Ready(Err(err)) => Poll::Ready(Err(err)),
            }
        }
    }

    pub async fn connect_trusting_ca(
        port: u16,
        domain: &str,
        ca_der: &[u8],
    ) -> io::Result<ClientTlsStream> {
        let stream = TcpStream::connect(("127.0.0.1", port)).await?;
        let ca_cert = CertContext::new(ca_der)?;
        let mut store = Memory::new()?.into_store();
        store.add_cert(&ca_cert, CertAdd::ReplaceExisting)?;

        let mut cred_builder = SchannelCred::builder();
        cred_builder.enabled_protocols(&[Protocol::Tls12, Protocol::Tls13]);
        let cred = cred_builder.acquire(Direction::Outbound)?;

        let allow_std = AllowStd {
            inner: stream,
            context: null_mut(),
        };

        enum Hs {
            Start(Option<Box<(SchannelCred, AllowStd, String, CertStore)>>),
            Mid(Option<Box<MidHandshakeTlsStream<AllowStd>>>),
        }

        let mut hs = Hs::Start(Some(Box::new((cred, allow_std, domain.to_string(), store))));
        std::future::poll_fn(|cx| {
            let cx_ptr = (cx as *mut Context<'_>).cast::<()>();
            let res = match &mut hs {
                Hs::Start(opt) => {
                    let Some(boxed) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("already polled")));
                    };
                    let (cred, mut allow_std, domain, store) = *boxed;
                    allow_std.context = cx_ptr;
                    let ca_cert_cb = ca_cert.clone();
                    let mut builder = tls_stream::Builder::new();
                    builder.cert_store(store).domain(&domain).use_sni(true);
                    builder.verify_callback(move |res| {
                        let status = res.result();
                        // Verify peer cert chain terminates in the exact CA fetched from /flippad-ca.crt.
                        if let Some(chain) = res.chain()
                            && chain.certificates().any(|c| c == ca_cert_cb)
                        {
                            return status.or_else(|e| {
                                if e.raw_os_error() == Some(0x800B_0109u32 as i32) {
                                    Ok(())
                                } else {
                                    Err(e)
                                }
                            });
                        }
                        status
                    });
                    builder.connect(cred, allow_std)
                }
                Hs::Mid(opt) => {
                    let Some(mut mid) = opt.take() else {
                        return Poll::Ready(Err(io::Error::other("already polled")));
                    };
                    mid.get_mut().context = cx_ptr;
                    mid.handshake()
                }
            };
            match res {
                Ok(mut s) => {
                    s.get_mut().context = null_mut();
                    Poll::Ready(Ok(ClientTlsStream(s)))
                }
                Err(HandshakeError::Interrupted(mut mid)) => {
                    mid.get_mut().context = null_mut();
                    hs = Hs::Mid(Some(Box::new(mid)));
                    Poll::Pending
                }
                Err(HandshakeError::Failure(err)) => Poll::Ready(Err(err)),
            }
        })
        .await
    }
}

#[cfg(windows)]
async fn https_req(
    https_port: u16,
    ca_der: &[u8],
    method: &str,
    path: &str,
    extra_headers: &[(&str, &str)],
    json_body: Option<&Value>,
) -> TestResult<HttpResp> {
    let mut tls = tls_client::connect_trusting_ca(https_port, "127.0.0.1", ca_der).await?;
    let body_bytes = json_body.map(Value::to_string).map(String::into_bytes);
    let mut hdrs = extra_headers.to_vec();
    let has_ct = hdrs
        .iter()
        .any(|(k, _)| k.eq_ignore_ascii_case("content-type"));
    if json_body.is_some() && !has_ct {
        hdrs.push(("Content-Type", "application/json"));
    }
    send_http(
        &mut tls,
        &format!("127.0.0.1:{https_port}"),
        method,
        path,
        &hdrs,
        body_bytes.as_deref(),
    )
    .await
}

async fn fetch_admin_token(port: u16) -> TestResult<String> {
    let resp = http_req(port, "GET", "/desktop", &[], None).await?;
    assert_eq!(resp.status, 200);
    let body = resp.body_utf8()?;
    let marker = "name=\"flippad-admin-token\" content=\"";
    let start = body.find(marker).ok_or("missing admin meta token")? + marker.len();
    let end = body[start..].find('"').ok_or("unterminated meta")? + start;
    Ok(body[start..end].to_string())
}

#[cfg(windows)]
#[tokio::test]
async fn https_ca_endpoints_hsts_absence_wss_and_qr() -> TestResult {
    let temp = TempDir::new("flippad-https-tls-ca")?;
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        https_port: Some(0),
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: Some(temp.path().to_path_buf()),
        net_info: Some(test_net_info()),
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        let https_port = ports.https.ok_or("HTTPS port was not bound")?;

        // 1. /api/info exposes httpsEnabled, matching httpsPort, and non-empty caFingerprint.
        let info_resp = http_req(ports.web, "GET", "/api/info", &[], None).await?;
        assert_eq!(info_resp.status, 200);
        info_resp.assert_no_hsts("GET /api/info");
        let info: Value = serde_json::from_slice(&info_resp.body)?;
        assert_eq!(info["httpsEnabled"], true);
        assert_eq!(info["httpsPort"], https_port);
        let ca_fp = info["caFingerprint"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("missing caFingerprint in /api/info")?
            .to_string();
        assert_eq!(ca_fp.split(':').count(), 32);

        // 2. GET /flippad-ca.crt headers & SHA-256 match /api/info.caFingerprint.
        let ca_resp = http_req(ports.web, "GET", "/flippad-ca.crt", &[], None).await?;
        assert_eq!(ca_resp.status, 200);
        ca_resp.assert_no_hsts("GET /flippad-ca.crt");
        assert_eq!(
            ca_resp.header("content-type"),
            Some("application/x-x509-ca-cert")
        );
        assert_eq!(
            ca_resp.header("content-disposition"),
            Some("attachment; filename=\"FlipPad-CA.crt\"")
        );
        assert_eq!(ca_resp.header("cache-control"), Some("no-store"));
        assert!(!ca_resp.body.is_empty());
        assert_eq!(sha256_colon_hex(&ca_resp.body), ca_fp);
        let ca_der = ca_resp.body;

        // 3. GET /cert contains CA SHA-256 fingerprint and /flippad-ca.crt link; no-store, no HSTS.
        let cert_resp = http_req(ports.web, "GET", "/cert", &[], None).await?;
        assert_eq!(cert_resp.status, 200);
        cert_resp.assert_no_hsts("GET /cert");
        assert_eq!(cert_resp.header("cache-control"), Some("no-store"));
        let cert_html = cert_resp.body_utf8()?;
        assert!(
            cert_html.contains(&ca_fp),
            "/cert page missing CA SHA-256 fingerprint"
        );
        assert!(
            cert_html.contains("/flippad-ca.crt"),
            "/cert page missing /flippad-ca.crt link"
        );

        // 4. GET /, /desktop, /sw.js return Cache-Control: no-store and NO HSTS.
        for path in ["/", "/desktop", "/sw.js"] {
            let resp = http_req(ports.web, "GET", path, &[], None).await?;
            assert_eq!(resp.status, 200, "unexpected status for {path}");
            assert_eq!(
                resp.header("cache-control"),
                Some("no-store"),
                "expected no-store for {path}"
            );
            resp.assert_no_hsts(path);
        }

        // 5. Real SChannel TLS loopback GET /api/info (verified against /flippad-ca.crt).
        let tls_info_resp = https_req(https_port, &ca_der, "GET", "/api/info", &[], None).await?;
        assert_eq!(tls_info_resp.status, 200);
        tls_info_resp.assert_no_hsts("HTTPS GET /api/info");
        let tls_info: Value = serde_json::from_slice(&tls_info_resp.body)?;
        assert_eq!(tls_info["httpsEnabled"], true);
        assert_eq!(tls_info["httpsPort"], https_port);
        assert_eq!(tls_info["caFingerprint"], ca_fp);

        // Also check no-store / no HSTS over HTTPS for /, /desktop, /sw.js.
        for path in ["/", "/desktop", "/sw.js"] {
            let resp = https_req(https_port, &ca_der, "GET", path, &[], None).await?;
            assert_eq!(resp.status, 200, "HTTPS unexpected status for {path}");
            assert_eq!(resp.header("cache-control"), Some("no-store"));
            resp.assert_no_hsts(&format!("HTTPS {path}"));
        }

        // 6. Real SChannel WSS upgrade + ping/pong echo.
        let tls_ws_stream =
            tls_client::connect_trusting_ca(https_port, "127.0.0.1", &ca_der).await?;
        let mut wss = TestWs::handshake(tls_ws_stream, &format!("127.0.0.1:{https_port}")).await?;
        wss.send_json(&json!({ "t": "ping", "ts": 987654 })).await?;
        let pong = wss.recv_json().await?;
        assert_eq!(pong["t"], "pong");
        assert_eq!(pong["ts"], 987654);

        // 7. QR SVG endpoints for web TLS=1, web TLS=0, and cert.
        for qr_path in [
            "/api/qr?mode=web&tls=1",
            "/api/qr?mode=web&tls=0",
            "/api/qr?mode=cert",
        ] {
            let qr_resp = http_req(ports.web, "GET", qr_path, &[], None).await?;
            assert_eq!(qr_resp.status, 200, "unexpected status for {qr_path}");
            qr_resp.assert_no_hsts(qr_path);
            let ct = qr_resp.header("content-type").unwrap_or_default();
            assert!(
                ct.starts_with("image/svg+xml"),
                "expected SVG content-type for {qr_path}, got {ct}"
            );
            let svg = qr_resp.body_utf8()?;
            assert!(
                svg.contains("<svg") && svg.contains("</svg>"),
                "invalid SVG for {qr_path}"
            );
        }

        // 8. HTTPS Origin / Sec-Fetch-Site checks on POST /api/pair/ticket.
        let admin_tok = fetch_admin_token(ports.web).await?;
        let https_origin = format!("https://127.0.0.1:{https_port}");
        let ok_https_ticket = https_req(
            https_port,
            &ca_der,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", &https_origin),
                ("Sec-Fetch-Site", "same-origin"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({ "name": "TLS Admin Tab" })),
        )
        .await?;
        assert_eq!(ok_https_ticket.status, 200);
        ok_https_ticket.assert_no_hsts("HTTPS POST /api/pair/ticket");

        let bad_origin_https = https_req(
            https_port,
            &ca_der,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", "https://evil.example"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(bad_origin_https.status, 403);

        let lan_origin_https = https_req(
            https_port,
            &ca_der,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", &format!("https://192.168.1.42:{https_port}")),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(lan_origin_https.status, 403);

        let bad_sfs_https = https_req(
            https_port,
            &ca_der,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", &https_origin),
                ("Sec-Fetch-Site", "cross-site"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(bad_sfs_https.status, 403);

        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[cfg(windows)]
#[tokio::test]
async fn pair_ticket_single_use_and_ws_handoff_preserves_device_id() -> TestResult {
    let temp = TempDir::new("flippad-https-ticket")?;
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        https_port: Some(0),
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: Some(temp.path().to_path_buf()),
        net_info: Some(test_net_info()),
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        let https_port = ports.https.ok_or("HTTPS port was not bound")?;
        let admin_tok = fetch_admin_token(ports.web).await?;
        let ca_der = http_req(ports.web, "GET", "/flippad-ca.crt", &[], None)
            .await?
            .body;

        // Cross-site and wrong Content-Type rejected on HTTP POST /api/pair/ticket.
        let cross_site = http_req(
            ports.web,
            "POST",
            "/api/pair/ticket",
            &[
                ("Sec-Fetch-Site", "cross-site"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(cross_site.status, 403);

        let bad_origin = http_req(
            ports.web,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", "http://attacker.example"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(bad_origin.status, 403);

        let bad_ct = http_req(
            ports.web,
            "POST",
            "/api/pair/ticket",
            &[
                ("Content-Type", "text/plain"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({})),
        )
        .await?;
        assert_eq!(bad_ct.status, 415);

        // Mint ticket via valid loopback admin request.
        let http_origin = format!("http://127.0.0.1:{}", ports.web);
        let ticket_resp = http_req(
            ports.web,
            "POST",
            "/api/pair/ticket",
            &[
                ("Origin", &http_origin),
                ("Sec-Fetch-Site", "same-origin"),
                ("X-FlipPad-Admin-Token", &admin_tok),
            ],
            Some(&json!({ "deviceId": "ticket-dev-1", "name": "Handoff Phone" })),
        )
        .await?;
        assert_eq!(ticket_resp.status, 200);
        let ticket_json: Value = serde_json::from_slice(&ticket_resp.body)?;
        assert_eq!(ticket_json["ok"], true);
        assert_eq!(ticket_json["expiresInSec"], 60);
        assert_eq!(ticket_json["httpsPort"], https_port);
        let ticket = ticket_json["ticket"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("missing ticket")?
            .to_string();

        // Redeem ticket on WS -> authenticated welcome with authToken.
        let mut ws1 = connect_ws(ports.web).await?;
        ws1.send_json(&json!({
            "t": "hello",
            "name": "Handoff Phone",
            "proto": 1,
            "deviceId": "ticket-dev-1",
            "pairTicket": ticket,
        }))
        .await?;
        let welcome1 = ws1.recv_json().await?;
        assert_eq!(welcome1["t"], "welcome");
        assert_eq!(welcome1["pinOk"], true);
        let auth_token = welcome1["authToken"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("missing authToken from ticket redeem")?
            .to_string();
        assert!(!auth_token.is_empty());

        // Reusing the same ticket MUST fail (single-use).
        let mut ws_reuse = connect_ws(ports.web).await?;
        ws_reuse
            .send_json(&json!({
                "t": "hello",
                "name": "Replay Tab",
                "proto": 1,
                "deviceId": "ticket-dev-replay",
                "pairTicket": ticket,
            }))
            .await?;
        let reuse_reply = ws_reuse.recv_json().await?;
        assert_eq!(reuse_reply["t"], "pair_rejected");
        assert_eq!(reuse_reply["reason"], "ticket_invalid");
        drop(ws_reuse);

        // Request HTTP->HTTPS handoff ticket over authenticated WS.
        ws1.send_json(&json!({ "t": "handoff_req" })).await?;
        let handoff = ws1.recv_json().await?;
        assert_eq!(handoff["t"], "handoff_ticket");
        assert_eq!(handoff["expiresInSec"], 60);
        assert_eq!(handoff["httpsPort"], https_port);
        let handoff_ticket = handoff["ticket"]
            .as_str()
            .filter(|s| !s.is_empty())
            .ok_or("missing handoff_ticket.ticket")?
            .to_string();

        // Redeem handoff ticket over real SChannel WSS with a different client-sent deviceId
        // (server must carry over the original `ticket-dev-1` and NOT duplicate `/api/devices`).
        let tls_stream = tls_client::connect_trusting_ca(https_port, "127.0.0.1", &ca_der).await?;
        let mut wss2 = TestWs::handshake(tls_stream, &format!("127.0.0.1:{https_port}")).await?;
        wss2.send_json(&json!({
            "t": "hello",
            "name": "Handoff Phone WSS",
            "proto": 1,
            "deviceId": "should-be-overridden",
            "pairTicket": handoff_ticket,
        }))
        .await?;
        let welcome2 = wss2.recv_json().await?;
        assert_eq!(welcome2["t"], "welcome");
        assert_eq!(welcome2["pinOk"], true);

        let devices_resp = http_req(
            ports.web,
            "GET",
            "/api/devices",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            None,
        )
        .await?;
        assert_eq!(devices_resp.status, 200);
        let devices_json: Value = serde_json::from_slice(&devices_resp.body)?;
        let devices = devices_json["devices"]
            .as_array()
            .ok_or("missing devices array")?;
        assert_eq!(
            devices.len(),
            1,
            "handoff ticket must preserve deviceId without creating duplicate rows: {devices:?}"
        );
        assert_eq!(devices[0]["deviceId"], "ticket-dev-1");
        Ok(())
    }
    .await;

    server.close().await;
    result
}

#[tokio::test]
async fn revoked_device_plaintext_fp_consumer_id_code_and_pending_replace() -> TestResult {
    let temp = TempDir::new("flippad-https-approval-misc")?;
    let mut server = FlipPadServer::start(ServerConfig {
        host: String::from("127.0.0.1"),
        tcp_host: String::from("127.0.0.1"),
        port: 0,
        tcp_port: 0,
        web_port: 0,
        https_port: Some(0),
        pair_mode: String::from("approval"),
        pin: Some(String::from("7777")),
        dry_run: true,
        quiet: true,
        beacon: false,
        data_dir: Some(temp.path().to_path_buf()),
        net_info: Some(test_net_info()),
        ..ServerConfig::default()
    })
    .await?;
    let ports = server.ports();

    let result: TestResult = async {
        let admin_tok = fetch_admin_token(ports.web).await?;
        // 1. replacing_own: second pending WS with same deviceId from same IP sends "replaced" to tab 1.
        let mut tab1 = connect_ws(ports.web).await?;
        tab1.send_json(&json!({
            "t": "hello",
            "name": "Web Tab 1",
            "proto": 1,
            "deviceId": "plain-web-1",
        }))
        .await?;
        assert_eq!(tab1.recv_json().await?["t"], "pair_pending");

        let mut tab2 = connect_ws(ports.web).await?;
        tab2.send_json(&json!({
            "t": "hello",
            "name": "Web Tab 2",
            "proto": 1,
            "deviceId": "plain-web-1",
        }))
        .await?;
        let tab2_pending = tab2.recv_json().await?;
        assert_eq!(tab2_pending["t"], "pair_pending");
        let tab2_verify = tab2_pending["verifyCode"]
            .as_str()
            .ok_or("missing verifyCode")?
            .to_string();

        let displaced = tab1.recv_json().await?;
        assert_eq!(displaced["t"], "pair_rejected");
        assert_eq!(displaced["reason"], "replaced");
        drop(tab1);

        let pending_resp = http_req(
            ports.web,
            "GET",
            "/api/pair/pending",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            None,
        )
        .await?;
        let pending_json: Value = serde_json::from_slice(&pending_resp.body)?;
        assert_eq!(pending_json["pending"].as_array().map(Vec::len), Some(1));

        // 2. Approve plaintext Web client -> fingerprint MUST be null (no fake dev_id/IP:port).
        let approve = http_req(
            ports.web,
            "POST",
            "/api/pair/approve",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            Some(&json!({ "deviceId": "plain-web-1", "verifyCode": tab2_verify })),
        )
        .await?;
        assert_eq!(approve.status, 200);
        let welcome = tab2.recv_json().await?;
        assert_eq!(welcome["t"], "welcome");
        let auth_token = welcome["authToken"]
            .as_str()
            .ok_or("missing authToken")?
            .to_string();

        let devices_resp = http_req(
            ports.web,
            "GET",
            "/api/devices",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            None,
        )
        .await?;
        let devices_json: Value = serde_json::from_slice(&devices_resp.body)?;
        let dev = &devices_json["devices"][0];
        assert_eq!(dev["deviceId"], "plain-web-1");
        assert!(
            dev["fingerprint"].is_null(),
            "plaintext Web client must have fingerprint: null, got {}",
            dev["fingerprint"]
        );

        // 3. `consumer` accepts both `id` (0x00E2 -> VK 0xAD MUTE) and `code` (0x00CD -> VK 0xB3 PLAY_PAUSE).
        server.input().clear_events();
        tab2.send_json(&json!({ "t": "consumer", "id": 0x00E2 }))
            .await?;
        tab2.send_json(&json!({ "t": "consumer", "code": 0x00CD }))
            .await?;
        let deadline = tokio::time::Instant::now() + Duration::from_secs(2);
        let events = loop {
            let ev = server.input().recorded_events();
            let has_mute = ev.iter().any(|e| {
                matches!(
                    e,
                    InputEvent::Key {
                        vk: 0xAD,
                        down: true,
                        ..
                    }
                )
            });
            let has_play = ev.iter().any(|e| {
                matches!(
                    e,
                    InputEvent::Key {
                        vk: 0xB3,
                        down: true,
                        ..
                    }
                )
            });
            if has_mute && has_play {
                break ev;
            }
            if tokio::time::Instant::now() >= deadline {
                return Err(format!("timed out waiting for consumer events, got: {ev:?}").into());
            }
            tokio::time::sleep(Duration::from_millis(20)).await;
        };
        assert!(events.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0xAD,
                down: false,
                ..
            }
        )));
        assert!(events.iter().any(|e| matches!(
            e,
            InputEvent::Key {
                vk: 0xB3,
                down: false,
                ..
            }
        )));
        drop(tab2);

        // 4. Revoke device -> retrying in approval mode (with or without authToken) gets
        //    pair_rejected { reason: "revoked" }, queues NO popup, and never resets revoked: false.
        let revoke = http_req(
            ports.web,
            "POST",
            "/api/devices/revoke",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            Some(&json!({ "deviceId": "plain-web-1" })),
        )
        .await?;
        assert_eq!(revoke.status, 200);

        let mut ws_revoked_tok = connect_ws(ports.web).await?;
        ws_revoked_tok
            .send_json(&json!({
                "t": "hello",
                "name": "Web Tab Revoked",
                "proto": 1,
                "deviceId": "plain-web-1",
                "authToken": auth_token,
            }))
            .await?;
        let rej1 = ws_revoked_tok.recv_json().await?;
        assert_eq!(rej1["t"], "pair_rejected");
        assert_eq!(rej1["reason"], "revoked");
        drop(ws_revoked_tok);

        let mut ws_revoked_notok = connect_ws(ports.web).await?;
        ws_revoked_notok
            .send_json(&json!({
                "t": "hello",
                "name": "Web Tab Revoked",
                "proto": 1,
                "deviceId": "plain-web-1",
            }))
            .await?;
        let rej2 = ws_revoked_notok.recv_json().await?;
        assert_eq!(rej2["t"], "pair_rejected");
        assert_eq!(rej2["reason"], "revoked");
        drop(ws_revoked_notok);

        let pending_after = http_req(
            ports.web,
            "GET",
            "/api/pair/pending",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            None,
        )
        .await?;
        let pending_after_json: Value = serde_json::from_slice(&pending_after.body)?;
        assert_eq!(
            pending_after_json["pending"].as_array().map(Vec::len),
            Some(0),
            "revoked device must never queue a fresh approval popup"
        );

        let devices_after = http_req(
            ports.web,
            "GET",
            "/api/devices",
            &[("X-FlipPad-Admin-Token", &admin_tok)],
            None,
        )
        .await?;
        let devices_after_json: Value = serde_json::from_slice(&devices_after.body)?;
        assert_eq!(devices_after_json["devices"][0]["revoked"], true);
        Ok(())
    }
    .await;

    server.close().await;
    result
}
