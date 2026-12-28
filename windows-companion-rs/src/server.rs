//! Async UDP, TCP USB-ADB, HTTP admin/static API, and RFC 6455 WebSocket
//! server for FlipPad Companion.

use std::collections::{HashMap, HashSet};
use std::fmt;
use std::net::{IpAddr, Ipv4Addr, SocketAddr};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use tokio::io::{AsyncReadExt, AsyncWriteExt};
use tokio::net::{TcpListener, TcpStream, UdpSocket};
use tokio::sync::{Notify, Semaphore, mpsc};
use tokio::task::JoinHandle;

use crate::crypto::{
    CryptoError, EncryptedSession, HostIdentity, compute_verify_code, decode_base64_strict,
    default_data_dir, format_fingerprint, load_or_create_host_identity, sign_ecdh_transcript,
};
use crate::dsu::{DsuGamepadState, DsuMotionSample, DsuServer};
use crate::input::{InputConfig, WinInputController};
use crate::protocol::{
    DEFAULT_DSU_PORT, DEFAULT_HTTPS_PORT, DEFAULT_PORT, DEFAULT_WEB_PORT, FrameDecoder,
    GamepadInput, MAX_FRAME_SIZE, NetworkInfo, SERVER_VERSION, WsDecoder, compute_ws_accept_key,
    detect_network_interfaces, encode_frame, encode_ws_frame, is_loopback_address, parse_message,
    resolve_pin_config, verify_pin,
};
use crate::qr::{build_connect_uri, render_ascii_qr, render_svg_qr};
use crate::registry::{DeviceRegistry, SanitizedDevice};

const ASSET_INDEX_HTML: &[u8] = include_bytes!("../web/index.html");
const ASSET_DESKTOP_HTML: &[u8] = include_bytes!("../web/desktop.html");
const ASSET_DESKTOP_CSS: &[u8] = include_bytes!("../web/desktop.css");
const ASSET_DESKTOP_JS: &[u8] = include_bytes!("../web/desktop.js");
const ASSET_APP_JS: &[u8] = include_bytes!("../web/app.js");
const ASSET_STYLE_CSS: &[u8] = include_bytes!("../web/style.css");
const ASSET_MANIFEST_JSON: &[u8] = include_bytes!("../web/manifest.json");
const ASSET_DESKTOP_MANIFEST_JSON: &[u8] = include_bytes!("../web/desktop-manifest.json");
const ASSET_ICON_SVG: &[u8] = include_bytes!("../web/icon.svg");
const ASSET_ICON_192_PNG: &[u8] = include_bytes!("../web/icon-192.png");
const ASSET_ICON_512_PNG: &[u8] = include_bytes!("../web/icon-512.png");
const ASSET_FAVICON_ICO: &[u8] = include_bytes!("../web/favicon.ico");
const ASSET_SW_JS: &[u8] = include_bytes!("../web/sw.js");
const ASSET_FONT_HANKEN_300: &[u8] = include_bytes!("../web/fonts/hanken-grotesk-300.woff2");
const ASSET_FONT_HANKEN_400: &[u8] = include_bytes!("../web/fonts/hanken-grotesk-400.woff2");
const ASSET_FONT_HANKEN_500: &[u8] = include_bytes!("../web/fonts/hanken-grotesk-500.woff2");
const ASSET_FONT_HANKEN_600: &[u8] = include_bytes!("../web/fonts/hanken-grotesk-600.woff2");
const ASSET_FONT_MONO_400: &[u8] = include_bytes!("../web/fonts/red-hat-mono-400.woff2");
const ASSET_FONT_MONO_500: &[u8] = include_bytes!("../web/fonts/red-hat-mono-500.woff2");
const REPO_URL: &str = "https://github.com/saisasi2008/flippad";
const ADB_POLL_INTERVAL: Duration = Duration::from_secs(4);
const NET_PROFILE_POLL_INTERVAL: Duration = Duration::from_secs(20);

const PAIR_PENDING_TTL_MS: u64 = 30_000;
const PAIR_TICKET_TTL_MS: u64 = 60_000;
const MAX_PAIR_TICKETS: usize = 16;
const PAIR_TICKET_BYTES_LEN: usize = 16;
const MAX_PENDING_PAIRS: usize = 32;
const MAX_PENDING_PAIRS_PER_IP: usize = 3;
const MAX_UDP_SESSIONS: usize = 256;
const MAX_PIN_FAILURES: usize = 128;
const MAX_TCP_CLIENTS: usize = 64;
const MAX_TCP_CLIENTS_PER_IP: usize = 8;
const MAX_WS_CLIENTS: usize = 64;
const MAX_WS_CLIENTS_PER_IP: usize = 8;
const MAX_USB_AOA_CLIENTS: usize = 16;
const MAX_HTTP_CONNECTIONS: usize = 64;
const MAX_HTTP_NON_LOOPBACK: usize = 48;
const MAX_HTTP_PER_IP: usize = 8;
const TCP_AUTH_IDLE_TIMEOUT: Duration = Duration::from_secs(15);
const WS_AUTH_TIMEOUT_MS: u64 = 30_000;
const MAX_SLOW_UDP_OPS: usize = 4;
const MAX_CMD_STDOUT_BYTES: usize = 256 * 1024;
const MAX_DEVICE_ID_LEN: usize = 64;
const MAX_REGISTRY_DEVICES: usize = 128;
const ADMIN_COOKIE_NAME: &str = "flippad_admin";
const ADMIN_TOKEN_HEADER: &str = "x-flippad-admin-token";
const ADMIN_TOKEN_PLACEHOLDER: &str = "__FLIPPAD_ADMIN_TOKEN__";
const MOTION_ACCEL_CLAMP: f32 = 32.0;
const MAX_HTTP_HEADER_BYTES: usize = 16_384;
const MAX_HTTP_BODY_BYTES: usize = 16_384;
const MAX_UDP_PACKET_BYTES: usize = 65_535;
const MAX_OUTBOUND_QUEUE: usize = 64;
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(10);
const HTTP_REQUEST_TIMEOUT: Duration = Duration::from_secs(15);
const STREAM_WRITE_TIMEOUT: Duration = Duration::from_secs(5);
const SHUTDOWN_TASK_TIMEOUT: Duration = Duration::from_secs(2);
const BEACON_INTERVAL: Duration = Duration::from_millis(2_500);
const UDP_WATCHDOG_INTERVAL: Duration = Duration::from_millis(2_000);
const UDP_IDLE_RELEASE_MS: u64 = 5_000;
const UDP_SESSION_EXPIRE_MS: u64 = 300_000;
const STREAM_IDLE_RELEASE_MS: u64 = 10_000;
const WS_HEARTBEAT_INTERVAL_MS: u64 = 4_000;
const WS_IDLE_TIMEOUT_MS: u64 = 12_000;
const NET_PROFILE_CMD_TIMEOUT: Duration = Duration::from_secs(5);
const MAX_RATE_LIMIT_MS: u64 = 300_000;
const BASE_RATE_LIMIT_MS: u64 = 30_000;
const PIN_LOCKOUT_THRESHOLD: u32 = 5;

const CSP_HEADER: &str = "default-src 'self'; font-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self' ws: wss:; base-uri 'none'; frame-ancestors 'none'";
const CSP_DESKTOP_HEADER: &str = "default-src 'self'; font-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; connect-src 'self'; base-uri 'none'; frame-ancestors 'none'";
const PERMISSIONS_POLICY_HEADER: &str =
    "accelerometer=(self), gyroscope=(self), magnetometer=(self)";
const QR_FG_COLOR: &str = "#111214";
const QR_BG_COLOR: &str = "#F6F6F3";

/// Error returned when starting or configuring [`FlipPadServer`].
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ServerError(pub String);

impl fmt::Display for ServerError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for ServerError {}

/// Runtime configuration for [`FlipPadServer`] and CLI flags.
#[derive(Debug, Clone)]
pub struct ServerConfig {
    pub host: String,
    pub tcp_host: String,
    pub port: u16,
    pub tcp_port: u16,
    pub web_port: u16,
    pub https_port: Option<u16>,
    /// Optional loopback-only Cemuhook DSU port (`None` in `default()` for parallel tests;
    /// `Some(DEFAULT_DSU_PORT)` in `parse_args()` unless `--no-dsu` or `--dsu-port 0`).
    pub dsu_port: Option<u16>,
    pub pin: Option<String>,
    pub no_pin: bool,
    pub pair_mode: String,
    pub gamepad_mode: String,
    pub dry_run: bool,
    pub quiet: bool,
    pub beacon: bool,
    pub data_dir: Option<PathBuf>,
    pub net_info: Option<NetworkInfo>,
    pub show_help: bool,
    pub minimized: bool,
    pub console: bool,
}

impl Default for ServerConfig {
    fn default() -> Self {
        Self {
            host: String::from("0.0.0.0"),
            tcp_host: String::from("127.0.0.1"),
            port: DEFAULT_PORT,
            tcp_port: DEFAULT_PORT,
            web_port: DEFAULT_WEB_PORT,
            https_port: None,
            dsu_port: None,
            pin: Some(String::from("auto")),
            no_pin: false,
            pair_mode: String::from("pin"),
            gamepad_mode: String::from("kb"),
            dry_run: false,
            quiet: false,
            beacon: true,
            data_dir: None,
            net_info: None,
            show_help: false,
            minimized: false,
            console: false,
        }
    }
}

/// Actual bound ports (useful when starting with ephemeral port `0`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BoundPorts {
    pub udp: u16,
    pub tcp: u16,
    pub web: u16,
    pub https: Option<u16>,
}

/// Pending 1-tap pairing approval request exposed to the tray and `/api/pair/pending`.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct PendingPairInfo {
    pub device_id: String,
    pub name: String,
    pub ip: String,
    pub verify_code: String,
    pub created_at: u64,
    pub expires_at: u64,
    #[serde(default)]
    pub encrypted: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Transport {
    Udp,
    TcpAdb,
    UsbAoa,
    Ws,
}

impl Transport {
    fn as_str(self) -> &'static str {
        match self {
            Self::Udp => "udp",
            Self::TcpAdb => "tcp-adb",
            Self::UsbAoa => "usb-aoa",
            Self::Ws => "ws",
        }
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum SessionKey {
    Udp(SocketAddr),
    Tcp(u64),
    UsbAoa(u64),
    Ws(u64),
}

enum OutboundMsg {
    Json(Value),
    Close,
}

#[derive(Clone)]
enum ReplySink {
    Udp {
        socket: Arc<UdpSocket>,
        addr: SocketAddr,
    },
    Channel {
        tx: mpsc::Sender<OutboundMsg>,
    },
}

impl ReplySink {
    async fn send_json(&self, value: Value) {
        match self {
            Self::Udp { socket, addr } => {
                if let Ok(payload) = serde_json::to_vec(&value) {
                    let _ = socket.send_to(&payload, *addr).await;
                }
            }
            Self::Channel { tx } => {
                let _ = tx.try_send(OutboundMsg::Json(value));
            }
        }
    }

    fn try_send_close(&self) {
        if let Self::Channel { tx } = self {
            let _ = tx.try_send(OutboundMsg::Close);
        }
    }
}

struct ClientCtx {
    input_session_id: u64,
    transport: Transport,
    remote: String,
    remote_ip: String,
    authenticated: bool,
    name: Option<String>,
    session: Option<EncryptedSession>,
    pending_session: Option<EncryptedSession>,
    pending_peer_pub: Option<String>,
    device_id: Option<String>,
    connected_at: u64,
    last_seen: u64,
    last_auth_at: u64,
}

struct ConnectedClient {
    ctx: Arc<Mutex<ClientCtx>>,
    sink: ReplySink,
    kicked: Arc<AtomicBool>,
    kick_notify: Arc<Notify>,
}

struct PendingPairEntry {
    info: PendingPairInfo,
    remote: String,
    insert_seq: u64,
    session_key: SessionKey,
    msg: Value,
    encrypted_reply: bool,
    ctx: Arc<Mutex<ClientCtx>>,
    sink: ReplySink,
}

struct PinFailure {
    count: u32,
    lock_until: u64,
    last_attempt: u64,
}

struct PairTicketEntry {
    device_id: Option<String>,
    name: Option<String>,
    source_ip: Option<String>,
    expires_at: u64,
}

struct HelloOutcome {
    reply: Value,
    close_after: bool,
    displaced_sinks: Vec<(ReplySink, &'static str)>,
}

struct HttpConnLimiter {
    non_loopback_total: usize,
    per_ip: HashMap<String, usize>,
}

struct HttpConnGuard {
    limiter: Arc<Mutex<HttpConnLimiter>>,
    ip: String,
    is_loopback: bool,
}

impl Drop for HttpConnGuard {
    fn drop(&mut self) {
        if self.is_loopback {
            return;
        }
        let mut lim = lock_unpoisoned(&self.limiter);
        lim.non_loopback_total = lim.non_loopback_total.saturating_sub(1);
        if let Some(count) = lim.per_ip.get_mut(&self.ip) {
            *count = count.saturating_sub(1);
            if *count == 0 {
                lim.per_ip.remove(&self.ip);
            }
        }
    }
}

struct ServerState {
    registry: DeviceRegistry,
    battery: Option<u8>,
    last_gamepad: DsuGamepadState,
    last_client: Option<String>,
    udp_sessions: HashMap<SocketAddr, Arc<Mutex<ClientCtx>>>,
    pending_pairs: HashMap<String, PendingPairEntry>,
    pair_tickets: HashMap<String, PairTicketEntry>,
    next_pending_seq: u64,
    pin_failures: HashMap<String, PinFailure>,
    tcp_clients: HashMap<u64, ConnectedClient>,
    usb_aoa_clients: HashMap<u64, ConnectedClient>,
    ws_clients: HashMap<u64, ConnectedClient>,
}

const NET_INFO_CACHE_TTL: Duration = Duration::from_secs(3);

struct SharedServer {
    host_name: String,
    host_id: String,
    identity: HostIdentity,
    admin_token: String,
    required_pin: Option<String>,
    pair_mode: String,
    gamepad_mode: String,
    dry_run: bool,
    quiet: bool,
    ports: BoundPorts,
    static_net_info: bool,
    net_info_cache: Mutex<(Instant, NetworkInfo)>,
    network_profile: Mutex<Option<String>>,
    lan_firewall_warning: AtomicBool,
    https_error: Mutex<Option<String>>,
    tls: Option<Arc<crate::tls::TlsManager>>,
    dsu: Option<Arc<DsuServer>>,
    updater: Arc<crate::updater::UpdateManager>,
    started_at: Instant,
    input: Arc<WinInputController>,
    state: Mutex<ServerState>,
    http_limiter: Arc<Mutex<HttpConnLimiter>>,
    slow_udp_sem: Arc<Semaphore>,
    messages_received: AtomicU64,
    usb_adb_devices: AtomicU64,
    usb_aoa_devices: AtomicU64,
    next_client_id: AtomicU64,
    closed: AtomicBool,
    close_notify: Notify,
    shutdown_flag: AtomicBool,
    shutdown_notify: Notify,
}

impl SharedServer {
    fn log(&self, line: &str) {
        if !self.quiet {
            println!("{line}");
        }
    }

    fn current_net_info(&self) -> NetworkInfo {
        let mut guard = lock_unpoisoned(&self.net_info_cache);
        if !self.static_net_info && guard.0.elapsed() >= NET_INFO_CACHE_TTL {
            guard.1 = detect_network_interfaces();
            guard.0 = Instant::now();
        }
        guard.1.clone()
    }

    fn connect_uri(&self) -> String {
        let net_info = self.current_net_info();
        let pin_opt = if self.pair_mode == "approval" {
            None
        } else {
            self.required_pin.as_deref()
        };
        build_connect_uri(
            if net_info.primary_ip.is_empty() {
                None
            } else {
                Some(net_info.primary_ip.as_str())
            },
            net_info.tailscale_ip.as_deref(),
            self.ports.udp,
            self.ports.web,
            pin_opt,
            Some(self.identity.fingerprint.as_str()),
            Some(self.host_name.as_str()),
        )
    }

    fn announce_payload(&self, net_info: &NetworkInfo) -> Value {
        json!({
            "t": "announce",
            "hostId": self.host_id,
            "hostName": self.host_name,
            "ip": net_info.primary_ip,
            "port": self.ports.udp,
            "webPort": self.ports.web,
            "os": "windows",
            "tailscaleIp": net_info.tailscale_ip,
            "pinRequired": self.required_pin.is_some(),
            "fp": self.identity.fingerprint,
            "encSupported": true,
        })
    }

    fn ca_fingerprint(&self) -> Option<String> {
        self.tls.as_ref().map(|t| t.ca_fingerprint().to_string())
    }

    fn guard_admin_origin_and_host(
        &self,
        headers: &HashMap<String, String>,
    ) -> Result<(), (u16, &'static str, &'static str)> {
        let Some(host) = headers.get("host").map(String::as_str) else {
            return Err((
                403,
                "Forbidden",
                r#"{"ok":false,"error":"Host header required"}"#,
            ));
        };
        if !is_loopback_host_header(host) {
            return Err((403, "Forbidden", r#"{"ok":false,"error":"Host rejected"}"#));
        }
        if let Some(sfs) = headers.get("sec-fetch-site") {
            let lower = sfs.to_ascii_lowercase();
            if !lower.is_empty() && lower != "same-origin" && lower != "none" {
                return Err((
                    403,
                    "Forbidden",
                    r#"{"ok":false,"error":"Cross-site request blocked"}"#,
                ));
            }
        }
        let origin = headers.get("origin").map(String::as_str);
        let net_info = self.current_net_info();
        if !is_allowed_origin_with_ports(origin, true, &net_info, self.ports.web, self.ports.https)
        {
            return Err((
                403,
                "Forbidden",
                r#"{"ok":false,"error":"Origin rejected"}"#,
            ));
        }
        Ok(())
    }

    fn active_clients_count(&self) -> usize {
        let now = now_ms();
        let st = lock_unpoisoned(&self.state);
        let active_streams = st
            .tcp_clients
            .values()
            .chain(st.usb_aoa_clients.values())
            .chain(st.ws_clients.values())
            .filter(|c| lock_unpoisoned(&c.ctx).authenticated)
            .count();
        let active_udp = st
            .udp_sessions
            .values()
            .filter(|ctx_arc| {
                let ctx = lock_unpoisoned(ctx_arc);
                ctx.authenticated
                    && ctx.last_auth_at > 0
                    && now.saturating_sub(ctx.last_auth_at) <= UDP_IDLE_RELEASE_MS * 2
            })
            .count();
        active_streams + active_udp
    }

    fn request_shutdown(&self) {
        self.shutdown_flag.store(true, Ordering::Release);
        self.shutdown_notify.notify_waiters();
    }

    async fn close_shared(&self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        self.close_notify.notify_waiters();
        self.updater.shutdown().await;

        {
            let mut st = lock_unpoisoned(&self.state);
            for client in st.tcp_clients.values() {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
            }
            for client in st.usb_aoa_clients.values() {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
            }
            for client in st.ws_clients.values() {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
            }
            st.tcp_clients.clear();
            st.usb_aoa_clients.clear();
            st.ws_clients.clear();
            st.udp_sessions.clear();
            st.pending_pairs.clear();
        }

        if let Some(dsu) = &self.dsu {
            dsu.reset_all();
            dsu.close();
        }
        self.input.release_all();
        self.input.close();
    }

    fn verify_admin_token(&self, headers: &HashMap<String, String>) -> bool {
        use subtle::ConstantTimeEq as _;
        let expected = self.admin_token.as_bytes();
        if let Some(header_tok) = headers.get(ADMIN_TOKEN_HEADER).map(String::as_str) {
            let candidate = header_tok.trim().as_bytes();
            if candidate.len() == expected.len() && bool::from(expected.ct_eq(candidate)) {
                return true;
            }
        }
        if let Some(cookie_hdr) = headers.get("cookie").map(String::as_str) {
            for part in cookie_hdr.split(';') {
                if let Some((k, v)) = part.trim().split_once('=')
                    && k.trim() == ADMIN_COOKIE_NAME
                {
                    let candidate = v.trim().as_bytes();
                    if candidate.len() == expected.len() && bool::from(expected.ct_eq(candidate)) {
                        return true;
                    }
                }
            }
        }
        false
    }

    fn info_payload(&self, include_private: bool) -> Value {
        let net_info = self.current_net_info();
        let (paired_devices_count, battery, last_client) = {
            let st = lock_unpoisoned(&self.state);
            let count = st
                .registry
                .list_devices()
                .iter()
                .filter(|d| !d.revoked && !d.blocked)
                .count();
            (count, st.battery, st.last_client.clone())
        };
        let active_clients = self.active_clients_count();
        let mut obj = json!({
            "hostId": self.host_id,
            "hostName": self.host_name,
            "os": "windows",
            "version": SERVER_VERSION,
            "fingerprint": self.identity.fingerprint,
            "encSupported": true,
            "port": self.ports.udp,
            "tcpPort": self.ports.tcp,
            "webPort": self.ports.web,
            "httpsEnabled": self.ports.https.is_some() && self.tls.is_some(),
            "httpsPort": self.ports.https,
            "caFingerprint": self.ca_fingerprint(),
            "primaryIp": net_info.primary_ip,
            "pinRequired": self.required_pin.is_some(),
            "pairMode": self.pair_mode,
            "connected": active_clients > 0,
            "activeClients": active_clients,
            "vigem": self.input.is_vigem_connected(),
            "dsuEnabled": self.dsu.is_some(),
            "dsuPort": self.dsu.as_ref().map(|d| d.port()),
            "gamepadMode": self.gamepad_mode,
            "dryRun": self.dry_run,
            "repoUrl": REPO_URL,
        });
        if include_private && let Some(map) = obj.as_object_mut() {
            map.insert(String::from("lanIps"), json!(net_info.lan_ips));
            map.insert(String::from("tailscaleIp"), json!(net_info.tailscale_ip));
            map.insert(
                String::from("networkProfile"),
                json!(lock_unpoisoned(&self.network_profile).clone()),
            );
            map.insert(
                String::from("lanFirewallWarning"),
                json!(self.lan_firewall_warning.load(Ordering::Relaxed)),
            );
            map.insert(
                String::from("httpsError"),
                json!(lock_unpoisoned(&self.https_error).clone()),
            );
            map.insert(
                String::from("pairedDevicesCount"),
                json!(paired_devices_count),
            );
            map.insert(
                String::from("usbAdbDevices"),
                json!(self.usb_adb_devices.load(Ordering::Relaxed)),
            );
            map.insert(
                String::from("usbAoaDevices"),
                json!(self.usb_aoa_devices.load(Ordering::Relaxed)),
            );
            map.insert(String::from("battery"), json!(battery));
            map.insert(String::from("lastClient"), json!(last_client));
            map.insert(
                String::from("messagesReceived"),
                json!(self.messages_received.load(Ordering::Relaxed)),
            );
            map.insert(
                String::from("uptimeSec"),
                json!(self.started_at.elapsed().as_secs()),
            );
        }
        obj
    }

    fn list_pending_pairs(&self) -> Vec<PendingPairInfo> {
        let (items, expired_sinks) = {
            let mut st = lock_unpoisoned(&self.state);
            let expired_sinks = prune_pending_pairs(&mut st);
            let mut items: Vec<(u64, PendingPairInfo)> = st
                .pending_pairs
                .values()
                .map(|p| (p.insert_seq, p.info.clone()))
                .collect();
            items.sort_by_key(|(seq, _)| *seq);
            (
                items.into_iter().map(|(_, info)| info).collect(),
                expired_sinks,
            )
        };
        notify_expired_sinks_best_effort(expired_sinks, "timeout");
        items
    }

    fn is_device_trusted(&self, device_id: &str) -> bool {
        let id = device_id.trim();
        if id.is_empty() {
            return false;
        }
        let st = lock_unpoisoned(&self.state);
        st.registry
            .list_devices()
            .iter()
            .any(|d| d.device_id == id && !d.revoked && !d.blocked)
    }

    fn mint_pair_ticket(
        &self,
        device_id: Option<String>,
        name: Option<String>,
        source_ip: Option<String>,
    ) -> Result<(String, u64), &'static str> {
        use base64::Engine as _;
        use base64::engine::general_purpose::URL_SAFE_NO_PAD;
        use rand::RngCore as _;
        use rand::rngs::OsRng;

        let now = now_ms();
        let mut st = lock_unpoisoned(&self.state);
        prune_pair_tickets(&mut st.pair_tickets, now);
        let clean_dev_id = device_id
            .map(|s| s.trim().to_string())
            .filter(|s| !s.is_empty());
        if let Some(ref did) = clean_dev_id {
            if !is_valid_device_id(did) {
                return Err("Invalid deviceId");
            }
            if st.registry.is_blocked(did) || st.registry.is_revoked(did) {
                return Err("Device is blocked or revoked");
            }
        }
        if let Some(ref ip) = source_ip
            && st
                .pair_tickets
                .values()
                .filter(|e| e.source_ip.as_deref() == Some(ip.as_str()))
                .count()
                >= 2
        {
            return Err("Too many active tickets for this client");
        }
        if st.pair_tickets.len() >= MAX_PAIR_TICKETS {
            return Err("Ticket queue full; retry shortly");
        }
        let mut raw = [0u8; PAIR_TICKET_BYTES_LEN];
        OsRng.fill_bytes(&mut raw);
        let ticket = URL_SAFE_NO_PAD.encode(raw);
        let expires_at = now.saturating_add(PAIR_TICKET_TTL_MS);
        let clean_name = name
            .map(|s| sanitize_device_name(Some(&s), "FlipPad Client"))
            .filter(|s| !s.is_empty());
        st.pair_tickets.insert(
            ticket.clone(),
            PairTicketEntry {
                device_id: clean_dev_id,
                name: clean_name,
                source_ip,
                expires_at,
            },
        );
        Ok((ticket, PAIR_TICKET_TTL_MS / 1000))
    }

    #[allow(clippy::too_many_arguments)]
    fn finalize_authentication(
        &self,
        st: &mut ServerState,
        ctx_arc: &Arc<Mutex<ClientCtx>>,
        msg: &Value,
        trusted_device: Option<(SanitizedDevice, bool)>,
        candidate_session: Option<EncryptedSession>,
        net_info: &NetworkInfo,
        allow_existing_trusted: bool,
    ) -> Value {
        let now = now_ms();
        let peer_pub = msg
            .get("pubKey")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());

        let (
            remote,
            transport_str,
            existing_pending_session,
            existing_active_pub,
            pending_peer_pub,
        ) = {
            let ctx = lock_unpoisoned(ctx_arc);
            (
                ctx.remote.clone(),
                ctx.transport.as_str(),
                ctx.pending_session
                    .as_ref()
                    .map(|s| s.public_key_spki_b64().to_string()),
                ctx.session
                    .as_ref()
                    .filter(|s| s.is_established())
                    .map(|s| s.public_key_spki_b64().to_string()),
                ctx.pending_peer_pub.clone(),
            )
        };

        let mut next_session: Option<EncryptedSession> = candidate_session;
        let mut server_pub_key: Option<String> = None;
        let mut ecdh_sig: Option<String> = None;
        let mut derived_pub_fp: Option<String> = None;

        if next_session.is_none()
            && let Some(client_pub) = peer_pub
        {
            // Complete ECDH + transcript signing BEFORE mutating auth state or persisting tokens.
            let mut session = EncryptedSession::new();
            let establish = session.establish_from_peer_spki_b64(client_pub);
            let signed = establish.and_then(|()| {
                let spub = session.public_key_spki_b64().to_string();
                let sig = sign_ecdh_transcript(
                    &self.identity,
                    &self.host_id,
                    Some(&self.identity.fingerprint),
                    client_pub,
                    &spub,
                )?;
                let fp = decode_base64_strict(client_pub)
                    .ok()
                    .map(|der| format_fingerprint(&der));
                Ok((spub, sig, fp))
            });
            match signed {
                Ok((spub, sig, fp)) => {
                    next_session = Some(session);
                    server_pub_key = Some(spub);
                    ecdh_sig = Some(sig);
                    derived_pub_fp = fp;
                }
                Err(err) => {
                    self.log(&format!(
                        "[crypto] ECDH handshake failed for {remote}: {err}"
                    ));
                    return json!({
                        "t": "error",
                        "code": "ECDH_FAILED",
                        "msg": "ECDH key exchange failed",
                    });
                }
            }
        } else if next_session.is_some() {
            derived_pub_fp = msg
                .get("clientPubKey")
                .and_then(Value::as_str)
                .or(pending_peer_pub.as_deref())
                .and_then(|b64| decode_base64_strict(b64).ok())
                .map(|der| format_fingerprint(&der));
        }

        let safe_name = sanitize_device_name(msg.get("name").and_then(Value::as_str), &remote);
        let mut issued_auth_token: Option<String> = None;
        let mut assigned_device_id: Option<String> = None;

        if let Some((trusted, matched_grace)) = trusted_device {
            if msg.get("rotateToken").and_then(Value::as_bool) == Some(true) {
                issued_auth_token = st
                    .registry
                    .rotate_token_preserving_grace(&trusted.device_id, matched_grace);
            }
            assigned_device_id = Some(trusted.device_id);
        } else {
            let raw_dev_id = msg
                .get("deviceId")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty());
            if let Some(dev_id) = raw_dev_id {
                if !is_valid_device_id(dev_id) {
                    return json!({
                        "t": "error",
                        "code": "INVALID_DEVICE_ID",
                        "msg": "Invalid deviceId format",
                    });
                }
                let already_active = st
                    .registry
                    .list_devices()
                    .iter()
                    .any(|d| d.device_id == dev_id && !d.revoked && !d.blocked);
                if already_active {
                    if allow_existing_trusted {
                        issued_auth_token =
                            st.registry.rotate_token_preserving_grace(dev_id, false);
                        assigned_device_id = Some(dev_id.to_string());
                    } else {
                        return json!({
                            "t": "error",
                            "code": "DEVICE_ID_CONFLICT",
                            "msg": "deviceId is already paired to another trusted device",
                        });
                    }
                } else {
                    if st.registry.list_devices().len() >= MAX_REGISTRY_DEVICES {
                        return json!({
                            "t": "error",
                            "code": "REGISTRY_FULL",
                            "msg": "Paired device limit reached; remove unused devices first",
                        });
                    }
                    // Save pending_peer_pub in registry when Phase 2 came via ECDH-first without inline pubKey.
                    let pub_for_reg = if next_session.is_some()
                        || existing_pending_session.is_some()
                        || existing_active_pub.is_some()
                    {
                        peer_pub
                            .or_else(|| {
                                msg.get("clientPubKey")
                                    .and_then(Value::as_str)
                                    .map(str::trim)
                                    .filter(|s| !s.is_empty())
                            })
                            .or(pending_peer_pub.as_deref())
                            .or(existing_pending_session.as_deref())
                            .or(existing_active_pub.as_deref())
                    } else {
                        peer_pub
                    };
                    let (dev, token) = st.registry.pair_device(
                        Some(dev_id),
                        Some(&safe_name),
                        pub_for_reg,
                        derived_pub_fp.as_deref(),
                    );
                    issued_auth_token = Some(token);
                    assigned_device_id = Some(dev.device_id);
                }
            }
        }

        let has_ecdh = next_session.is_some()
            || existing_pending_session.is_some()
            || existing_active_pub.is_some();
        {
            let mut ctx = lock_unpoisoned(ctx_arc);
            ctx.authenticated = true;
            ctx.last_auth_at = now;
            if let Some(sess) = next_session {
                ctx.session = Some(sess);
                ctx.pending_session = None;
                ctx.pending_peer_pub = None;
            }
            ctx.name = Some(safe_name.clone());
            if let Some(dev_id) = assigned_device_id {
                ctx.device_id = Some(dev_id);
            }
        }

        st.last_client = Some(format!("{safe_name} ({transport_str})"));

        let enc_suffix = if has_ecdh { " [P-256 AES-GCM]" } else { "" };
        self.log(&format!(
            "[pair] Connected: {safe_name} via {transport_str} [{remote}]{enc_suffix}"
        ));

        let mut welcome = json!({
            "t": "welcome",
            "hostId": self.host_id,
            "hostName": self.host_name,
            "os": "windows",
            "version": SERVER_VERSION,
            "tailscaleIp": net_info.tailscale_ip,
            "vigem": self.input.is_vigem_connected(),
            "fp": self.identity.fingerprint,
            "pinOk": true,
        });
        if let (Some(obj), Some(spub), Some(sig)) =
            (welcome.as_object_mut(), server_pub_key, ecdh_sig)
        {
            obj.insert(String::from("pubKey"), Value::String(spub));
            obj.insert(
                String::from("idPubKey"),
                Value::String(self.identity.public_key_spki_b64.clone()),
            );
            obj.insert(String::from("ecdhSig"), Value::String(sig));
        }
        if let (Some(obj), Some(token)) = (welcome.as_object_mut(), issued_auth_token) {
            obj.insert(String::from("authToken"), Value::String(token));
        }
        welcome
    }

    fn disconnect_device_sessions_locked(
        &self,
        st: &mut ServerState,
        device_id: &str,
        exclude_key: Option<SessionKey>,
    ) -> Vec<u64> {
        let id = device_id.trim();
        if id.is_empty() {
            return Vec::new();
        }
        let mut kicked_any = false;
        let mut kicked_sessions = Vec::new();
        if st.pending_pairs.remove(id).is_some() {
            kicked_any = true;
        }

        let udp_remove: Vec<SocketAddr> = st
            .udp_sessions
            .iter()
            .filter_map(|(addr, ctx_arc)| {
                if exclude_key == Some(SessionKey::Udp(*addr)) {
                    return None;
                }
                let ctx = lock_unpoisoned(ctx_arc);
                if ctx.device_id.as_deref() == Some(id) {
                    Some(*addr)
                } else {
                    None
                }
            })
            .collect();
        for addr in udp_remove {
            if let Some(ctx_arc) = st.udp_sessions.remove(&addr) {
                let mut ctx = lock_unpoisoned(&ctx_arc);
                ctx.authenticated = false;
                ctx.session = None;
                kicked_sessions.push(ctx.input_session_id);
                kicked_any = true;
            }
        }

        for (cid, client) in &st.tcp_clients {
            if exclude_key == Some(SessionKey::Tcp(*cid)) {
                continue;
            }
            let matched_sid = {
                let ctx = lock_unpoisoned(&client.ctx);
                if ctx.device_id.as_deref() == Some(id) {
                    Some(ctx.input_session_id)
                } else {
                    None
                }
            };
            if let Some(sid) = matched_sid {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
                kicked_sessions.push(sid);
                kicked_any = true;
            }
        }

        for (cid, client) in &st.usb_aoa_clients {
            if exclude_key == Some(SessionKey::UsbAoa(*cid)) {
                continue;
            }
            let matched_sid = {
                let ctx = lock_unpoisoned(&client.ctx);
                if ctx.device_id.as_deref() == Some(id) {
                    Some(ctx.input_session_id)
                } else {
                    None
                }
            };
            if let Some(sid) = matched_sid {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
                kicked_sessions.push(sid);
                kicked_any = true;
            }
        }

        for (cid, client) in &st.ws_clients {
            if exclude_key == Some(SessionKey::Ws(*cid)) {
                continue;
            }
            let matched_sid = {
                let ctx = lock_unpoisoned(&client.ctx);
                if ctx.device_id.as_deref() == Some(id) {
                    Some(ctx.input_session_id)
                } else {
                    None
                }
            };
            if let Some(sid) = matched_sid {
                client.kicked.store(true, Ordering::Release);
                client.sink.try_send_close();
                client.kick_notify.notify_waiters();
                kicked_sessions.push(sid);
                kicked_any = true;
            }
        }

        if kicked_any {
            self.log(&format!(
                "[pair] Disconnected live session(s) for revoked/blocked device {id}"
            ));
        }
        kicked_sessions
    }

    async fn approve_pair(&self, device_id: &str) -> bool {
        self.approve_pair_verified(device_id, None).await
    }

    async fn approve_pair_verified(
        &self,
        device_id: &str,
        expected_verify_code: Option<&str>,
    ) -> bool {
        let id = device_id.trim();
        let net_info = self.current_net_info();
        let outcome = {
            let mut st = lock_unpoisoned(&self.state);
            let expired_sinks = prune_pending_pairs(&mut st);
            let code_ok = match st.pending_pairs.get(id) {
                Some(pending_entry) if !pending_entry.info.verify_code.is_empty() => {
                    expected_verify_code
                        .map(str::trim)
                        .filter(|s| !s.is_empty())
                        .is_some_and(|expected| pending_entry.info.verify_code == expected)
                }
                Some(_) => true,
                None => false,
            };
            if !code_ok {
                Err(expired_sinks)
            } else if let Some(entry) = st.pending_pairs.remove(id) {
                let cand = if entry.encrypted_reply {
                    lock_unpoisoned(&entry.ctx).pending_session.take()
                } else {
                    None
                };
                let reply = self.finalize_authentication(
                    &mut st, &entry.ctx, &entry.msg, None, cand, &net_info, false,
                );
                Ok((
                    entry.ctx,
                    entry.sink,
                    entry.encrypted_reply,
                    reply,
                    expired_sinks,
                ))
            } else {
                Err(expired_sinks)
            }
        };
        match outcome {
            Ok((ctx_arc, sink, enc_reply, reply, expired_sinks)) => {
                notify_rejected_sinks(expired_sinks, "timeout").await;
                send_reply(&sink, &ctx_arc, enc_reply, reply).await;
                true
            }
            Err(expired_sinks) => {
                notify_rejected_sinks(expired_sinks, "timeout").await;
                false
            }
        }
    }

    async fn reject_pair(&self, device_id: &str, block: bool) -> bool {
        let id = device_id.trim();
        let outcome = {
            let mut st = lock_unpoisoned(&self.state);
            let expired_sinks = prune_pending_pairs(&mut st);
            if let Some(entry) = st.pending_pairs.remove(id) {
                let mut kicked_sessions = Vec::new();
                if block {
                    st.registry
                        .block_device(&entry.info.device_id, Some(&entry.info.name));
                    let exclude = match entry.session_key {
                        SessionKey::Udp(_) => None,
                        other => Some(other),
                    };
                    kicked_sessions = self.disconnect_device_sessions_locked(
                        &mut st,
                        &entry.info.device_id,
                        exclude,
                    );
                }
                {
                    let mut ctx = lock_unpoisoned(&entry.ctx);
                    ctx.authenticated = false;
                    ctx.session = None;
                }
                let reason = if block { "blocked" } else { "denied" };
                Ok((
                    entry.ctx,
                    entry.sink,
                    entry.encrypted_reply,
                    reason,
                    kicked_sessions,
                    entry.info.name,
                    entry.remote,
                    expired_sinks,
                ))
            } else {
                Err(expired_sinks)
            }
        };
        let (ctx_arc, sink, enc_reply, reason, kicked_sessions, name, remote, expired_sinks) =
            match outcome {
                Ok(tuple) => tuple,
                Err(expired_sinks) => {
                    notify_rejected_sinks(expired_sinks, "timeout").await;
                    return false;
                }
            };
        notify_rejected_sinks(expired_sinks, "timeout").await;
        for sid in kicked_sessions {
            self.input.release_session(sid);
        }
        send_reply(
            &sink,
            &ctx_arc,
            enc_reply,
            json!({ "t": "pair_rejected", "reason": reason }),
        )
        .await;
        if block {
            sink.try_send_close();
        }
        let action = if block { "Blocked" } else { "Denied" };
        self.log(&format!(
            "[pair] {action} pairing request from {name} [{remote}]"
        ));
        true
    }

    async fn handle_message(
        self: &Arc<Self>,
        raw_msg: Value,
        ctx_arc: &Arc<Mutex<ClientCtx>>,
        session_key: SessionKey,
        sink: &ReplySink,
    ) {
        let Some(raw_obj) = raw_msg.as_object() else {
            return;
        };
        let Some(raw_type) = raw_obj.get("t").and_then(Value::as_str) else {
            return;
        };
        let raw_type = raw_type.to_string();
        self.messages_received.fetch_add(1, Ordering::Relaxed);

        let mut msg = raw_msg;
        let mut encrypted_reply = false;
        let mut used_pending_session = false;

        if raw_type == "enc" {
            let decrypt_result = {
                let mut ctx = lock_unpoisoned(ctx_arc);
                let try_pending = ctx
                    .pending_session
                    .as_ref()
                    .is_some_and(EncryptedSession::is_established);
                if try_pending {
                    let pending_res = ctx.pending_session.as_mut().map(|s| s.decrypt_value(&msg));
                    match pending_res {
                        Some(Ok(decrypted)) => {
                            used_pending_session = true;
                            Some((Ok(decrypted), ctx.remote.clone()))
                        }
                        _ => match ctx.session.as_mut() {
                            Some(session) if session.is_established() => {
                                Some((session.decrypt_value(&msg), ctx.remote.clone()))
                            }
                            _ => pending_res.map(|r| (r, ctx.remote.clone())),
                        },
                    }
                } else {
                    match ctx.session.as_mut() {
                        Some(session) if session.is_established() => {
                            Some((session.decrypt_value(&msg), ctx.remote.clone()))
                        }
                        _ => None,
                    }
                }
            };
            match decrypt_result {
                None => {
                    sink.send_json(json!({
                        "t": "error",
                        "code": "ENC_NOT_READY",
                        "msg": "Establish P-256 session via hello first",
                    }))
                    .await;
                    return;
                }
                Some((Err(CryptoError::Replay), _)) => {
                    // Silently drop replayed UDP/stream frames.
                    return;
                }
                Some((Err(err), remote)) => {
                    self.log(&format!(
                        "[crypto] Rejected encrypted packet from {remote}: {err}"
                    ));
                    sink.send_json(json!({
                        "t": "error",
                        "code": "ENC_INVALID",
                        "msg": "Encrypted frame rejected",
                    }))
                    .await;
                    return;
                }
                Some((Ok(decrypted), remote)) => {
                    encrypted_reply = true;
                    let valid = decrypted
                        .as_object()
                        .and_then(|o| o.get("t"))
                        .and_then(Value::as_str)
                        .is_some();
                    if !valid {
                        self.log(&format!(
                            "[crypto] Malformed decrypted message from {remote}"
                        ));
                        send_reply_with_pending(
                            sink,
                            ctx_arc,
                            true,
                            used_pending_session,
                            json!({
                                "t": "error",
                                "code": "ENC_INVALID",
                                "msg": "Malformed encrypted payload",
                            }),
                        )
                        .await;
                        return;
                    }
                    msg = decrypted;
                }
            }
        } else {
            let (established, is_ecdh_init) = {
                let ctx = lock_unpoisoned(ctx_arc);
                let est = ctx
                    .session
                    .as_ref()
                    .is_some_and(EncryptedSession::is_established);
                let init = raw_type == "hello" && is_phase1_ecdh_hello(&msg);
                (est, init)
            };
            if established && raw_type != "discover" && !is_ecdh_init {
                sink.send_json(json!({
                    "t": "error",
                    "code": "ENC_REQUIRED",
                    "msg": "Encrypted frame required",
                }))
                .await;
                return;
            }
        }

        let Some(msg_type) = msg.get("t").and_then(Value::as_str).map(str::to_string) else {
            return;
        };

        match msg_type.as_str() {
            "discover" => {
                send_reply(
                    sink,
                    ctx_arc,
                    encrypted_reply,
                    self.announce_payload(&self.current_net_info()),
                )
                .await;
                return;
            }
            "hello" => {
                if !encrypted_reply && is_phase1_ecdh_hello(&msg) {
                    let reply = self.handle_ecdh_init(&msg, ctx_arc);
                    sink.send_json(reply).await;
                    return;
                }
                let net_info = self.current_net_info();
                let outcome = self.handle_hello(
                    &msg,
                    ctx_arc,
                    session_key,
                    sink,
                    encrypted_reply,
                    used_pending_session,
                    &net_info,
                );
                if matches!(session_key, SessionKey::Udp(_)) && !outcome.displaced_sinks.is_empty()
                {
                    let displaced = outcome.displaced_sinks;
                    tokio::spawn(async move {
                        for (old_sink, reason) in displaced {
                            old_sink
                                .send_json(json!({ "t": "pair_rejected", "reason": reason }))
                                .await;
                        }
                    });
                } else {
                    for (old_sink, reason) in outcome.displaced_sinks {
                        old_sink
                            .send_json(json!({ "t": "pair_rejected", "reason": reason }))
                            .await;
                    }
                }
                send_reply_with_pending(
                    sink,
                    ctx_arc,
                    encrypted_reply,
                    used_pending_session,
                    outcome.reply,
                )
                .await;
                if outcome.close_after && matches!(session_key, SessionKey::Ws(_)) {
                    sink.try_send_close();
                }
                return;
            }
            "ping" => {
                {
                    let mut ctx = lock_unpoisoned(ctx_arc);
                    if ctx.authenticated {
                        ctx.last_auth_at = now_ms();
                    }
                }
                let ts = msg
                    .get("ts")
                    .filter(|v| v.is_number())
                    .cloned()
                    .unwrap_or_else(|| Value::from(now_ms()));
                send_reply(
                    sink,
                    ctx_arc,
                    encrypted_reply,
                    json!({ "t": "pong", "ts": ts }),
                )
                .await;
                return;
            }
            "announce" | "ecdh_ready" | "error" | "pair_pending" | "pair_rejected" => {
                // Silently drop server-originated frames to avoid self-echo storms.
                return;
            }
            _ => {}
        }

        // Strict lock ordering: ALWAYS acquire self.state BEFORE ctx_arc to prevent AB-BA deadlock.
        let (is_trusted, input_session_id) = {
            let st = lock_unpoisoned(&self.state);
            let mut ctx = lock_unpoisoned(ctx_arc);
            let device_blocked_or_revoked = ctx
                .device_id
                .as_deref()
                .is_some_and(|did| st.registry.is_blocked(did) || st.registry.is_revoked(did));
            let trusted =
                !device_blocked_or_revoked && (ctx.authenticated || self.pair_mode == "open");
            if trusted {
                ctx.last_auth_at = now_ms();
            } else if device_blocked_or_revoked {
                ctx.authenticated = false;
            }
            (trusted, ctx.input_session_id)
        };
        if !is_trusted {
            send_reply(
                sink,
                ctx_arc,
                encrypted_reply,
                json!({
                    "t": "error",
                    "code": "AUTH_REQUIRED",
                    "msg": "Pair via ECDH handshake and valid credentials first",
                }),
            )
            .await;
            return;
        }

        match msg_type.as_str() {
            "mouse" => {
                let dx = finite_f64(&msg, "dx");
                let dy = finite_f64(&msg, "dy");
                let wheel = finite_f64(&msg, "wheel");
                let pan = finite_f64(&msg, "pan");
                let btn = strict_u32_field(&msg, "btn").map(|v| v & 0x1F);
                self.input
                    .handle_mouse_for(input_session_id, dx, dy, wheel, pan, btn);
            }
            "key" => {
                let mod_mask = strict_u32_field(&msg, "mod")
                    .map(|v| (v & 0xFF) as u8)
                    .unwrap_or(0);
                let mut keys = Vec::with_capacity(6);
                if let Some(arr) = msg.get("keys").and_then(Value::as_array) {
                    for item in arr {
                        if keys.len() >= 6 {
                            break;
                        }
                        if let Some(code) = extract_hid_key(item) {
                            keys.push(code);
                        }
                    }
                }
                self.input.handle_key_for(input_session_id, mod_mask, &keys);
            }
            "text" => {
                if let Some(s) = msg.get("s").and_then(Value::as_str)
                    && !s.is_empty()
                {
                    self.input.handle_text(s);
                }
            }
            "consumer" => {
                if let Some(id) = msg
                    .get("id")
                    .or_else(|| msg.get("code"))
                    .and_then(Value::as_f64)
                    && id.is_finite()
                    && id.fract() == 0.0
                    && (1.0..=65535.0).contains(&id)
                {
                    self.input.handle_consumer(id as u16);
                }
            }
            "gamepad" => {
                let gp = GamepadInput {
                    lx: finite_f64(&msg, "lx"),
                    ly: finite_f64(&msg, "ly"),
                    rx: finite_f64(&msg, "rx"),
                    ry: finite_f64(&msg, "ry"),
                    lt: finite_f64(&msg, "lt"),
                    rt: finite_f64(&msg, "rt"),
                    dx: finite_f64(&msg, "dx"),
                    dy: finite_f64(&msg, "dy"),
                    btn: strict_u32_field(&msg, "btn").unwrap_or(0),
                    seq: strict_u64_field(&msg, "seq").unwrap_or(0),
                };
                let ts_us = strict_u64_field(&msg, "ts").unwrap_or(0);
                let vel_norm_per_sec = msg
                    .get("omegaZ")
                    .and_then(Value::as_f64)
                    .filter(|v| v.is_finite())
                    .map(|oz| {
                        let lock_deg = msg
                            .get("lockDeg")
                            .and_then(Value::as_f64)
                            .filter(|d| d.is_finite() && *d >= 5.0)
                            .unwrap_or(42.0);
                        oz / lock_deg
                    });
                self.input.handle_gamepad_with_motion_for(
                    input_session_id,
                    &gp,
                    ts_us,
                    vel_norm_per_sec,
                );
                if let Some(dsu) = &self.dsu {
                    let usb = matches!(
                        lock_unpoisoned(ctx_arc).transport,
                        Transport::TcpAdb | Transport::UsbAoa
                    );
                    let pad = {
                        let mut st = lock_unpoisoned(&self.state);
                        let pad = DsuGamepadState {
                            lx: gp.lx,
                            ly: gp.ly,
                            rx: gp.rx,
                            ry: gp.ry,
                            lt: gp.lt,
                            rt: gp.rt,
                            dx: gp.dx,
                            dy: gp.dy,
                            btn: gp.btn,
                            battery: st.battery,
                            usb,
                        };
                        st.last_gamepad = pad;
                        pad
                    };
                    dsu.update_gamepad(pad);
                }
            }
            "motion" => {
                if let Some(sample) = parse_motion_sample(&msg)
                    && let Some(dsu) = &self.dsu
                {
                    dsu.update_motion(sample);
                }
            }
            "battery" => {
                if let Some(raw_lvl) = msg.get("lvl").and_then(Value::as_f64)
                    && raw_lvl.is_finite()
                {
                    let lvl = raw_lvl.round().clamp(0.0, 100.0) as u8;
                    let (log_line, dsu_pad) = {
                        let mut st = lock_unpoisoned(&self.state);
                        if st.battery != Some(lvl) {
                            st.battery = Some(lvl);
                            st.last_gamepad.battery = Some(lvl);
                            let client_suffix = st
                                .last_client
                                .as_deref()
                                .map(|c| format!(" | Client: {c}"))
                                .unwrap_or_default();
                            (
                                Some(format!("[status] Phone battery: {lvl}%{client_suffix}")),
                                Some(st.last_gamepad),
                            )
                        } else {
                            (None, None)
                        }
                    };
                    if let (Some(dsu), Some(pad)) = (&self.dsu, dsu_pad) {
                        dsu.update_gamepad(pad);
                    }
                    if let Some(line) = log_line {
                        self.log(&line);
                    }
                }
            }
            "system" => {
                if let Some(cmd) = msg.get("cmd").and_then(Value::as_str) {
                    self.input.handle_system(cmd);
                }
            }
            "telemetry" => {
                let input = Arc::clone(&self.input);
                let sink_c = sink.clone();
                let ctx_c = Arc::clone(ctx_arc);
                if matches!(session_key, SessionKey::Udp(_)) {
                    if let Ok(permit) = Arc::clone(&self.slow_udp_sem).try_acquire_owned() {
                        tokio::spawn(async move {
                            let _permit = permit;
                            if let Ok(snap) =
                                tokio::task::spawn_blocking(move || input.request_telemetry()).await
                                && let Ok(mut val) = serde_json::to_value(snap)
                                && let Some(obj) = val.as_object_mut()
                            {
                                obj.insert(
                                    String::from("t"),
                                    Value::String(String::from("telemetry")),
                                );
                                send_reply(&sink_c, &ctx_c, encrypted_reply, val).await;
                            }
                        });
                    }
                } else if let Ok(snap) =
                    tokio::task::spawn_blocking(move || input.request_telemetry()).await
                    && let Ok(mut val) = serde_json::to_value(snap)
                    && let Some(obj) = val.as_object_mut()
                {
                    obj.insert(String::from("t"), Value::String(String::from("telemetry")));
                    send_reply(&sink_c, &ctx_c, encrypted_reply, val).await;
                }
            }
            "clip_get" => {
                let input = Arc::clone(&self.input);
                let sink_c = sink.clone();
                let ctx_c = Arc::clone(ctx_arc);
                if matches!(session_key, SessionKey::Udp(_)) {
                    if let Ok(permit) = Arc::clone(&self.slow_udp_sem).try_acquire_owned() {
                        tokio::spawn(async move {
                            let _permit = permit;
                            let text = tokio::task::spawn_blocking(move || input.get_clipboard())
                                .await
                                .unwrap_or_default();
                            send_reply(
                                &sink_c,
                                &ctx_c,
                                encrypted_reply,
                                json!({ "t": "clipboard", "text": text }),
                            )
                            .await;
                        });
                    }
                } else {
                    let text = tokio::task::spawn_blocking(move || input.get_clipboard())
                        .await
                        .unwrap_or_default();
                    send_reply(
                        &sink_c,
                        &ctx_c,
                        encrypted_reply,
                        json!({ "t": "clipboard", "text": text }),
                    )
                    .await;
                }
            }
            "clip_set" => {
                if let Some(text) = msg.get("text").and_then(Value::as_str) {
                    let owned = text.to_string();
                    let input = Arc::clone(&self.input);
                    let sink_c = sink.clone();
                    let ctx_c = Arc::clone(ctx_arc);
                    if matches!(session_key, SessionKey::Udp(_)) {
                        if let Ok(permit) = Arc::clone(&self.slow_udp_sem).try_acquire_owned() {
                            tokio::spawn(async move {
                                let _permit = permit;
                                let ok = tokio::task::spawn_blocking(move || {
                                    input.set_clipboard(&owned)
                                })
                                .await
                                .unwrap_or(false);
                                send_reply(
                                    &sink_c,
                                    &ctx_c,
                                    encrypted_reply,
                                    json!({ "t": "clip_ack", "ok": ok }),
                                )
                                .await;
                            });
                        }
                    } else {
                        let ok = tokio::task::spawn_blocking(move || input.set_clipboard(&owned))
                            .await
                            .unwrap_or(false);
                        send_reply(
                            &sink_c,
                            &ctx_c,
                            encrypted_reply,
                            json!({ "t": "clip_ack", "ok": ok }),
                        )
                        .await;
                    }
                } else {
                    send_reply(
                        sink,
                        ctx_arc,
                        encrypted_reply,
                        json!({ "t": "clip_ack", "ok": false }),
                    )
                    .await;
                }
            }
            "handoff_req" => {
                let (transport, dev_id, name, remote_ip) = {
                    let ctx = lock_unpoisoned(ctx_arc);
                    (
                        ctx.transport,
                        ctx.device_id.clone(),
                        ctx.name.clone(),
                        ctx.remote_ip.clone(),
                    )
                };
                if transport != Transport::Ws {
                    send_reply(
                        sink,
                        ctx_arc,
                        encrypted_reply,
                        json!({
                            "t": "error",
                            "code": "INVALID_TRANSPORT",
                            "msg": "handoff_req is only supported over WebSocket",
                        }),
                    )
                    .await;
                } else {
                    match self.mint_pair_ticket(dev_id, name, Some(remote_ip)) {
                        Ok((ticket, expires_in_sec)) => {
                            send_reply(
                                sink,
                                ctx_arc,
                                encrypted_reply,
                                json!({
                                    "t": "handoff_ticket",
                                    "ticket": ticket,
                                    "expiresInSec": expires_in_sec,
                                    "httpsPort": self.ports.https,
                                }),
                            )
                            .await;
                        }
                        Err(err_msg) => {
                            send_reply(
                                sink,
                                ctx_arc,
                                encrypted_reply,
                                json!({
                                    "t": "error",
                                    "code": "RATE_LIMITED",
                                    "msg": err_msg,
                                }),
                            )
                            .await;
                        }
                    }
                }
            }
            other => {
                send_reply(
                    sink,
                    ctx_arc,
                    encrypted_reply,
                    json!({
                        "t": "error",
                        "code": "UNKNOWN_TYPE",
                        "msg": format!("Unsupported message type: {other}"),
                    }),
                )
                .await;
            }
        }
    }

    fn handle_ecdh_init(&self, msg: &Value, ctx_arc: &Arc<Mutex<ClientCtx>>) -> Value {
        let Some(client_pub) = msg
            .get("pubKey")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty())
        else {
            return json!({
                "t": "error",
                "code": "ECDH_FAILED",
                "msg": "Missing client public key",
            });
        };
        let remote = lock_unpoisoned(ctx_arc).remote.clone();
        let mut session = EncryptedSession::new();
        let signed = session
            .establish_from_peer_spki_b64(client_pub)
            .and_then(|()| {
                let spub = session.public_key_spki_b64().to_string();
                let sig = sign_ecdh_transcript(
                    &self.identity,
                    &self.host_id,
                    Some(&self.identity.fingerprint),
                    client_pub,
                    &spub,
                )?;
                Ok((spub, sig))
            });
        match signed {
            Ok((spub, sig)) => {
                // Store as candidate session so active authenticated state is never clobbered
                // by an unauthenticated or spoofed plaintext Phase-1 hello.
                let mut ctx = lock_unpoisoned(ctx_arc);
                ctx.pending_session = Some(session);
                ctx.pending_peer_pub = Some(client_pub.to_string());
                json!({
                    "t": "ecdh_ready",
                    "hostId": self.host_id,
                    "hostName": self.host_name,
                    "version": SERVER_VERSION,
                    "fp": self.identity.fingerprint,
                    "pubKey": spub,
                    "idPubKey": self.identity.public_key_spki_b64,
                    "ecdhSig": sig,
                    "pinRequired": self.required_pin.is_some(),
                    "pairMode": self.pair_mode,
                    "encRequired": true,
                })
            }
            Err(err) => {
                self.log(&format!("[crypto] ECDH init failed for {remote}: {err}"));
                json!({
                    "t": "error",
                    "code": "ECDH_FAILED",
                    "msg": "ECDH key exchange failed",
                })
            }
        }
    }

    #[allow(clippy::too_many_arguments)]
    fn handle_hello(
        &self,
        msg: &Value,
        ctx_arc: &Arc<Mutex<ClientCtx>>,
        session_key: SessionKey,
        sink: &ReplySink,
        encrypted_reply: bool,
        used_pending_session: bool,
        net_info: &NetworkInfo,
    ) -> HelloOutcome {
        let (remote, remote_ip, transport) = {
            let ctx = lock_unpoisoned(ctx_arc);
            (ctx.remote.clone(), ctx.remote_ip.clone(), ctx.transport)
        };
        let mut displaced_sinks: Vec<(ReplySink, &'static str)> = Vec::new();
        let preserve_active_session = {
            let ctx = lock_unpoisoned(ctx_arc);
            !encrypted_reply
                && ctx.authenticated
                && ctx
                    .session
                    .as_ref()
                    .is_some_and(EncryptedSession::is_established)
        };

        if let Some(proto) = msg.get("proto")
            && strict_u32_field(msg, "proto") != Some(1)
            && !proto.is_null()
        {
            return HelloOutcome {
                reply: json!({
                    "t": "error",
                    "code": "PROTO_UNSUPPORTED",
                    "msg": "Unsupported protocol version",
                }),
                close_after: false,
                displaced_sinks,
            };
        }

        let raw_dev_id = msg
            .get("deviceId")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        if let Some(did) = raw_dev_id
            && !is_valid_device_id(did)
        {
            return HelloOutcome {
                reply: json!({
                    "t": "error",
                    "code": "INVALID_DEVICE_ID",
                    "msg": "Invalid deviceId format",
                }),
                close_after: false,
                displaced_sinks,
            };
        }
        let dev_id = raw_dev_id.unwrap_or(&remote).to_string();
        let raw_auth_token = msg
            .get("authToken")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let raw_pair_ticket = msg
            .get("pairTicket")
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        let anon_id = if raw_dev_id.is_none() {
            let fallback_name: String =
                sanitize_device_name(msg.get("name").and_then(Value::as_str), "client")
                    .chars()
                    .map(|c| {
                        if c.is_ascii_alphanumeric() || c == '-' || c == '_' {
                            c.to_ascii_lowercase()
                        } else {
                            '-'
                        }
                    })
                    .collect();
            Some(format!("anon-{remote_ip}-{fallback_name}"))
        } else {
            None
        };
        let rate_key = if transport == Transport::UsbAoa {
            raw_dev_id.unwrap_or(&remote).to_string()
        } else {
            remote_ip.clone()
        };

        let clear_auth_on_fail = |ctx_arc: &Arc<Mutex<ClientCtx>>| {
            if !preserve_active_session && !used_pending_session {
                lock_unpoisoned(ctx_arc).authenticated = false;
            }
        };

        let mut st = lock_unpoisoned(&self.state);
        // Only take `pending_session` right when promoting into `ctx.session` or `PendingPairEntry`;
        // keeping it in `ctx.pending_session` during `pair_pending` / error replies ensures
        // `send_reply_with_pending` still encrypts the Phase-2 response!
        let has_pending_session = used_pending_session
            && lock_unpoisoned(ctx_arc)
                .pending_session
                .as_ref()
                .is_some_and(EncryptedSession::is_established);

        // 1. Check blocklist first (including anon fallback key so pair_mode switches cannot bypass).
        if st.registry.is_blocked(&dev_id)
            || anon_id
                .as_deref()
                .is_some_and(|aid| st.registry.is_blocked(aid))
        {
            clear_auth_on_fail(ctx_arc);
            return HelloOutcome {
                reply: json!({ "t": "pair_rejected", "reason": "blocked" }),
                close_after: true,
                displaced_sinks,
            };
        }

        // Validate any client-supplied pubKey eagerly before entering approval/pairing so
        // malformed keys always fail closed with ECDH_FAILED (even if deviceId is also set).
        let raw_pub_key = msg
            .get("pubKey")
            .or_else(|| msg.get("clientPubKey"))
            .and_then(Value::as_str)
            .map(str::trim)
            .filter(|s| !s.is_empty());
        if let Some(pub_b64) = raw_pub_key {
            use p256::pkcs8::DecodePublicKey as _;
            let valid_spki = decode_base64_strict(pub_b64)
                .ok()
                .and_then(|der| p256::PublicKey::from_public_key_der(&der).ok())
                .is_some();
            if !valid_spki {
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({
                        "t": "error",
                        "code": "ECDH_FAILED",
                        "msg": "Invalid client P-256 public key",
                    }),
                    close_after: false,
                    displaced_sinks,
                };
            }
        }
        // 2. Verify trusted authToken (+ pinned public key if paired with one) BEFORE IP lockout check.
        let pending_peer_for_verify = lock_unpoisoned(ctx_arc).pending_peer_pub.clone();
        let pub_for_verify = raw_pub_key.or(pending_peer_for_verify.as_deref());
        let trusted_device = match (raw_dev_id, raw_auth_token) {
            (Some(d), Some(tok)) => {
                st.registry
                    .verify_token_with_key_detailed(d, tok, pub_for_verify)
            }
            _ => None,
        };
        if trusted_device.is_some() {
            st.pin_failures.remove(&rate_key);
            if let Some(old_sink) = take_displaced_pending(&mut st, &dev_id, session_key) {
                displaced_sinks.push((old_sink, "replaced"));
            }
            let cand = if has_pending_session {
                lock_unpoisoned(ctx_arc).pending_session.take()
            } else {
                None
            };
            let reply = self.finalize_authentication(
                &mut st,
                ctx_arc,
                msg,
                trusted_device,
                cand,
                net_info,
                false,
            );
            return HelloOutcome {
                reply,
                close_after: false,
                displaced_sinks,
            };
        }

        // 2b. If a known revoked device presents an authToken (or tries to reconnect in approval mode),
        // reject explicitly instead of falling back into a fresh approval popup or rate-limit loop.
        if raw_dev_id.is_some()
            && st.registry.is_revoked(&dev_id)
            && (raw_auth_token.is_some() || self.pair_mode == "approval")
        {
            clear_auth_on_fail(ctx_arc);
            return HelloOutcome {
                reply: json!({ "t": "pair_rejected", "reason": "revoked" }),
                close_after: true,
                displaced_sinks,
            };
        }

        // 3. Enforce bounded per-IP exponential-backoff rate limit on failed PIN/ticket attempts.
        let now = now_ms();
        prune_pin_failures(&mut st.pin_failures, now);
        let prev_count = if let Some(fail) = st.pin_failures.get(&rate_key) {
            if fail.lock_until > now {
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({
                        "t": "error",
                        "code": "RATE_LIMITED",
                        "msg": "Too many failed pairing attempts; try again shortly",
                    }),
                    close_after: false,
                    displaced_sinks,
                };
            }
            fail.count
        } else if st.pin_failures.len() >= MAX_PIN_FAILURES {
            // All tracked slots hold active lockouts — fail closed rather than evicting them.
            clear_auth_on_fail(ctx_arc);
            return HelloOutcome {
                reply: json!({
                    "t": "error",
                    "code": "RATE_LIMITED",
                    "msg": "Too many failed pairing attempts; try again shortly",
                }),
                close_after: false,
                displaced_sinks,
            };
        } else {
            0
        };

        // 3b. Redeem one-time HTTP->HTTPS handoff pairing ticket (60s TTL, single-use).
        if let Some(ticket) = raw_pair_ticket {
            prune_pair_tickets(&mut st.pair_tickets, now);
            let Some(entry) = st.pair_tickets.remove(ticket) else {
                record_pin_failure(&mut st.pin_failures, rate_key, prev_count, now);
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({ "t": "pair_rejected", "reason": "ticket_invalid" }),
                    close_after: true,
                    displaced_sinks,
                };
            };
            if let Some(ref bound_ip) = entry.source_ip
                && bound_ip != &remote_ip
            {
                record_pin_failure(&mut st.pin_failures, rate_key, prev_count, now);
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({ "t": "pair_rejected", "reason": "ticket_invalid" }),
                    close_after: true,
                    displaced_sinks,
                };
            }
            let generated_id;
            let carried_dev_id: Option<&str> = match entry.device_id.as_deref() {
                Some(id) => Some(id),
                None if raw_dev_id.is_some() => raw_dev_id,
                None => {
                    generated_id = format!("ticket-{}", uuid::Uuid::new_v4());
                    Some(generated_id.as_str())
                }
            };
            let carried_name = entry
                .name
                .as_deref()
                .or_else(|| msg.get("name").and_then(Value::as_str));
            if let Some(cid) = carried_dev_id {
                if st.registry.is_blocked(cid) {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({ "t": "pair_rejected", "reason": "blocked" }),
                        close_after: true,
                        displaced_sinks,
                    };
                }
                if st.registry.is_revoked(cid) {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({ "t": "pair_rejected", "reason": "revoked" }),
                        close_after: true,
                        displaced_sinks,
                    };
                }
                if let Some(old_sink) = take_displaced_pending(&mut st, cid, session_key) {
                    displaced_sinks.push((old_sink, "replaced"));
                }
            }
            if let Some(old_sink) = take_displaced_pending(&mut st, &dev_id, session_key) {
                displaced_sinks.push((old_sink, "replaced"));
            }
            let mut ticket_msg = msg.clone();
            if let Some(obj) = ticket_msg.as_object_mut() {
                if let Some(cid) = carried_dev_id {
                    obj.insert(String::from("deviceId"), Value::String(cid.to_string()));
                }
                if let Some(cname) = carried_name {
                    obj.insert(String::from("name"), Value::String(cname.to_string()));
                }
            }
            st.pin_failures.remove(&rate_key);
            let cand = if has_pending_session {
                lock_unpoisoned(ctx_arc).pending_session.take()
            } else {
                None
            };
            let allow_existing_ticket_dev = entry.device_id.is_some();
            let reply = self.finalize_authentication(
                &mut st,
                ctx_arc,
                &ticket_msg,
                None,
                cand,
                net_info,
                allow_existing_ticket_dev,
            );
            return HelloOutcome {
                reply,
                close_after: false,
                displaced_sinks,
            };
        }

        // 4. In approval mode, require trusted authToken or 1-tap PC approval (no 4-digit PIN bypass).
        let allow_pin_auth = self.pair_mode != "approval";
        let provided_pin = msg.get("pin").and_then(Value::as_str);
        let pin_ok = self.pair_mode == "open"
            || (allow_pin_auth
                && verify_pin(
                    provided_pin,
                    self.required_pin.as_deref(),
                    transport.as_str(),
                    &remote_ip,
                ));

        if pin_ok {
            if st.registry.is_revoked(&dev_id)
                || anon_id
                    .as_deref()
                    .is_some_and(|aid| st.registry.is_revoked(aid))
            {
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({ "t": "pair_rejected", "reason": "revoked" }),
                    close_after: true,
                    displaced_sinks,
                };
            }
            st.pin_failures.remove(&rate_key);
            if let Some(old_sink) = take_displaced_pending(&mut st, &dev_id, session_key) {
                displaced_sinks.push((old_sink, "replaced"));
            }
            let cand = if has_pending_session {
                lock_unpoisoned(ctx_arc).pending_session.take()
            } else {
                None
            };
            let reply =
                self.finalize_authentication(&mut st, ctx_arc, msg, None, cand, net_info, false);
            return HelloOutcome {
                reply,
                close_after: false,
                displaced_sinks,
            };
        }

        // 5. Queue 1-tap approval request for UDP, USB AOA, and WebSocket/TCP clients without a PIN in approval mode.
        let stream_approval_eligible = matches!(transport, Transport::Ws | Transport::TcpAdb)
            && provided_pin.is_none_or(|p| p.trim().is_empty());
        if self.pair_mode == "approval"
            && (matches!(transport, Transport::Udp | Transport::UsbAoa) || stream_approval_eligible)
        {
            for s in prune_pending_pairs(&mut st) {
                displaced_sinks.push((s, "timeout"));
            }
            let dev_id = if let Some(explicit_id) = raw_dev_id {
                let already_active = st
                    .registry
                    .list_devices()
                    .iter()
                    .any(|d| d.device_id == explicit_id && !d.revoked && !d.blocked);
                if already_active {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({
                            "t": "error",
                            "code": "DEVICE_ID_CONFLICT",
                            "msg": "deviceId is already paired to another trusted device",
                        }),
                        close_after: false,
                        displaced_sinks,
                    };
                }
                explicit_id.to_string()
            } else {
                let aid = anon_id.unwrap_or_else(|| format!("anon-{remote_ip}-client"));
                if st.registry.is_blocked(&aid) {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({ "t": "pair_rejected", "reason": "blocked" }),
                        close_after: true,
                        displaced_sinks,
                    };
                }
                if st.registry.is_revoked(&aid) {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({ "t": "pair_rejected", "reason": "revoked" }),
                        close_after: true,
                        displaced_sinks,
                    };
                }
                aid
            };
            let replacing_own = st
                .pending_pairs
                .get(&dev_id)
                .is_some_and(|e| e.info.ip == remote_ip);
            let other_holds_id = st.pending_pairs.contains_key(&dev_id) && !replacing_own;
            if other_holds_id {
                clear_auth_on_fail(ctx_arc);
                return HelloOutcome {
                    reply: json!({
                        "t": "error",
                        "code": "RATE_LIMITED",
                        "msg": "Pairing request already pending for this device",
                    }),
                    close_after: false,
                    displaced_sinks,
                };
            }
            if !replacing_own {
                let same_ip_count = st
                    .pending_pairs
                    .values()
                    .filter(|e| e.info.ip == remote_ip)
                    .count();
                if same_ip_count >= MAX_PENDING_PAIRS_PER_IP
                    || st.pending_pairs.len() >= MAX_PENDING_PAIRS
                {
                    clear_auth_on_fail(ctx_arc);
                    return HelloOutcome {
                        reply: json!({
                            "t": "error",
                            "code": "RATE_LIMITED",
                            "msg": "Too many pending pairing requests; approve or wait for existing requests to expire",
                        }),
                        close_after: false,
                        displaced_sinks,
                    };
                }
            }
            // Only drop prior pending entry on same stream connection; preserve multi-device UDP NAT caps.
            if matches!(
                transport,
                Transport::TcpAdb | Transport::Ws | Transport::UsbAoa
            ) {
                st.pending_pairs
                    .retain(|k, entry| entry.session_key != session_key || k == &dev_id);
            }
            let safe_name = sanitize_device_name(msg.get("name").and_then(Value::as_str), &remote);
            let pub_fp = raw_pub_key.and_then(|pub_b64| {
                let der = decode_base64_strict(pub_b64).ok()?;
                use p256::pkcs8::DecodePublicKey as _;
                let _pk = p256::PublicKey::from_public_key_der(&der).ok()?;
                Some(format_fingerprint(&der))
            });
            let encrypted = encrypted_reply || has_pending_session || pub_fp.is_some();
            let verify_seed = pub_fp.as_deref().unwrap_or(&dev_id);

            let verify_code = compute_verify_code(&self.identity.fingerprint, verify_seed);
            let created_at = now_ms();
            let expires_at = created_at.saturating_add(PAIR_PENDING_TTL_MS);
            let mut normalized_msg = msg.clone();
            if let Some(obj) = normalized_msg.as_object_mut() {
                obj.insert(String::from("deviceId"), Value::String(dev_id.clone()));
                obj.insert(String::from("name"), Value::String(safe_name.clone()));
                if let Some(pp) = pending_peer_for_verify.as_deref() {
                    obj.entry(String::from("clientPubKey"))
                        .or_insert_with(|| Value::String(pp.to_string()));
                }
                if let Some(fp) = pub_fp {
                    obj.insert(String::from("fp"), Value::String(fp));
                } else {
                    obj.remove("fp");
                }
            }
            let seq = st.next_pending_seq;
            st.next_pending_seq = st.next_pending_seq.wrapping_add(1);
            // Keep `ctx.pending_session` alive until `send_reply_with_pending` encrypts `pair_pending`;
            // `approve_pair_verified` promotes it via `pending_session.take()`.
            if let Some(old_entry) = st.pending_pairs.insert(
                dev_id.clone(),
                PendingPairEntry {
                    info: PendingPairInfo {
                        device_id: dev_id,
                        name: safe_name.clone(),
                        ip: remote_ip,
                        verify_code: verify_code.clone(),
                        created_at,
                        expires_at,
                        encrypted,
                    },
                    remote: remote.clone(),
                    insert_seq: seq,
                    session_key,
                    msg: normalized_msg,
                    encrypted_reply,
                    ctx: Arc::clone(ctx_arc),
                    sink: sink.clone(),
                },
            ) && old_entry.session_key != session_key
            {
                displaced_sinks.push((old_entry.sink, "replaced"));
            }

            self.log(&format!(
                "[pair] Waiting for user approval: \"{safe_name}\" [{remote}] code={verify_code}"
            ));
            return HelloOutcome {
                reply: json!({
                    "t": "pair_pending",
                    "hostId": self.host_id,
                    "hostName": self.host_name,
                    "fp": self.identity.fingerprint,
                    "verifyCode": verify_code,
                    "timeoutSec": PAIR_PENDING_TTL_MS / 1000,
                }),
                close_after: false,
                displaced_sinks,
            };
        }

        // 6. Record failed PIN attempt with exponential backoff lockout after 5 failures.
        let next_count = record_pin_failure(&mut st.pin_failures, rate_key, prev_count, now);
        clear_auth_on_fail(ctx_arc);
        self.log(&format!(
            "[pair] Rejected PIN/token from {remote} via {} (attempt {next_count})",
            transport.as_str()
        ));
        HelloOutcome {
            reply: json!({
                "t": "welcome",
                "hostId": self.host_id,
                "hostName": self.host_name,
                "os": "windows",
                "version": SERVER_VERSION,
                "tailscaleIp": net_info.tailscale_ip,
                "vigem": self.input.is_vigem_connected(),
                "fp": self.identity.fingerprint,
                "pinOk": false,
            }),
            close_after: false,
            displaced_sinks,
        }
    }

    fn release_if_no_stream_clients(&self) {
        let should_release = {
            let now = now_ms();
            let st = lock_unpoisoned(&self.state);
            let has_active_udp = st.udp_sessions.values().any(|ctx_arc| {
                let ctx = lock_unpoisoned(ctx_arc);
                ctx.authenticated
                    && ctx.last_auth_at > 0
                    && now.saturating_sub(ctx.last_auth_at) <= UDP_IDLE_RELEASE_MS
            });
            st.tcp_clients.is_empty()
                && st.usb_aoa_clients.is_empty()
                && st.ws_clients.is_empty()
                && !has_active_udp
        };
        if should_release {
            self.input.release_all();
        }
    }

    fn print_banner(&self) {
        let net_info = self.current_net_info();
        let mut lines = Vec::new();
        lines.push(String::from(
            "======================================================",
        ));
        let dry = if self.dry_run { " [DRY-RUN]" } else { "" };
        lines.push(format!(
            "  FLIPPAD WINDOWS COMPANION v{SERVER_VERSION}{dry}"
        ));
        lines.push(String::from(
            "======================================================",
        ));
        lines.push(format!("  Host      : {} (Windows)", self.host_name));
        lines.push(format!("  TOFU FP   : {}", self.identity.fingerprint));
        if let Some(ca_fp) = self.ca_fingerprint() {
            lines.push(format!("  CA SHA256 : {ca_fp}"));
        }
        lines.push(format!(
            "  UDP Wi-Fi : :{} (P-256 AES-GCM + LAN Beacon)",
            self.ports.udp
        ));
        lines.push(format!(
            "  TCP ADB   : :{} (ECDH + paired auth)",
            self.ports.tcp
        ));
        lines.push(String::from(
            "  USB AOA   : Auto (Zero USB Debugging, Direct Bulk)",
        ));
        if let Some(dsu) = &self.dsu {
            lines.push(format!(
                "  DSU Gyro  : 127.0.0.1:{} (Cemuhook v1001, zero-driver)",
                dsu.port()
            ));
        }
        if !net_info.lan_ips.is_empty() {
            lines.push(format!("  LAN IP(s) : {}", net_info.lan_ips.join(", ")));
            lines.push(format!(
                "  Web UI    : http://{}:{}",
                net_info.primary_ip, self.ports.web
            ));
            if let Some(https_port) = self.ports.https {
                lines.push(format!(
                    "  HTTPS UI  : https://{}:{https_port}",
                    net_info.primary_ip
                ));
                lines.push(format!(
                    "  CA Setup  : http://{}:{}/cert",
                    net_info.primary_ip, self.ports.web
                ));
            }
            lines.push(format!(
                "  QR SVG    : http://{}:{}/api/qr",
                net_info.primary_ip, self.ports.web
            ));
        } else {
            lines.push(format!("  Web UI    : http://127.0.0.1:{}", self.ports.web));
            if let Some(https_port) = self.ports.https {
                lines.push(format!("  HTTPS UI  : https://127.0.0.1:{https_port}"));
            }
        }
        lines.push(format!(
            "  Control   : http://127.0.0.1:{}/desktop",
            self.ports.web
        ));
        if let Some(ts_ip) = &net_info.tailscale_ip {
            lines.push(format!("  Tailscale : {ts_ip}"));
            lines.push(format!("  TS Web UI : http://{ts_ip}:{}", self.ports.web));
            if let Some(https_port) = self.ports.https {
                lines.push(format!("  TS HTTPS  : https://{ts_ip}:{https_port}"));
            }
        }
        lines.push(format!("  Pair Mode : {}", self.pair_mode));
        if self.pair_mode != "approval" {
            let pin_label = self
                .required_pin
                .as_deref()
                .unwrap_or("DISABLED (--no-pin)");
            lines.push(format!("  Pair PIN  : {pin_label}"));
        }
        lines.push(format!(
            "  ADB Cmd   : adb reverse tcp:{} tcp:{}",
            self.ports.tcp, self.ports.tcp
        ));
        lines.push(String::from(
            "======================================================",
        ));
        if let Ok(qr) = render_ascii_qr(&self.connect_uri(), 1) {
            lines.push(String::from("  SCAN QR TO CONNECT (ZERO IP TYPING):"));
            lines.push(qr);
        }
        lines.push(String::from(
            "  Press Ctrl+C to stop cleanly and release held keys.",
        ));
        self.log(&lines.join("\n"));
    }
}

/// Running FlipPad Companion server handle.
pub struct FlipPadServer {
    ports: BoundPorts,
    fingerprint: String,
    host_id: String,
    required_pin: Option<String>,
    pair_mode: String,
    connect_uri: String,
    input: Arc<WinInputController>,
    shared: Arc<SharedServer>,
    tasks: Vec<JoinHandle<()>>,
}

impl FlipPadServer {
    pub async fn start(config: ServerConfig) -> Result<Self, ServerError> {
        let pair_mode =
            if config.no_pin && (config.pair_mode.is_empty() || config.pair_mode == "pin") {
                String::from("open")
            } else if config.pair_mode.is_empty() {
                String::from("pin")
            } else {
                config.pair_mode.clone()
            };
        if !matches!(pair_mode.as_str(), "approval" | "pin" | "open") {
            return Err(ServerError(format!(
                "Invalid pair mode '{pair_mode}' (expected approval | pin | open)"
            )));
        }
        if !matches!(config.gamepad_mode.as_str(), "kb" | "off") {
            return Err(ServerError(format!(
                "Invalid gamepad mode '{}' (expected kb | off)",
                config.gamepad_mode
            )));
        }
        let required_pin = if pair_mode == "open" {
            None
        } else {
            resolve_pin_config(config.pin.as_deref(), config.no_pin)
        };
        let admin_token = generate_admin_token();
        let static_net_info = config.net_info.is_some();
        let net_info = config
            .net_info
            .clone()
            .unwrap_or_else(detect_network_interfaces);
        let host_name = detect_hostname();

        let effective_data_dir = match config.data_dir.clone() {
            Some(dir) => Some(dir),
            None if config.dry_run => None,
            None => Some(default_data_dir()),
        };
        let identity = load_or_create_host_identity(effective_data_dir.as_deref())
            .map_err(|e| ServerError(format!("failed to load host identity: {e}")))?;
        let host_id = identity.host_id();
        let fingerprint = identity.fingerprint.clone();
        let registry = DeviceRegistry::load(effective_data_dir.as_deref());

        let input = Arc::new(WinInputController::new(InputConfig {
            dry_run: config.dry_run,
            gamepad_mode: config.gamepad_mode.clone(),
            ..InputConfig::default()
        }));

        let udp_socket = Arc::new(
            UdpSocket::bind((config.host.as_str(), config.port))
                .await
                .map_err(|e| ServerError(format!("UDP bind failed: {e}")))?,
        );
        let _ = udp_socket.set_broadcast(true);
        let udp_port = udp_socket
            .local_addr()
            .map_err(|e| ServerError(format!("UDP local_addr failed: {e}")))?
            .port();

        let tcp_listener = TcpListener::bind((config.tcp_host.as_str(), config.tcp_port))
            .await
            .map_err(|e| ServerError(format!("TCP bind failed: {e}")))?;
        let tcp_port = tcp_listener
            .local_addr()
            .map_err(|e| ServerError(format!("TCP local_addr failed: {e}")))?
            .port();

        let http_listener = TcpListener::bind((config.host.as_str(), config.web_port))
            .await
            .map_err(|e| ServerError(format!("HTTP bind failed: {e}")))?;
        let web_port = http_listener
            .local_addr()
            .map_err(|e| ServerError(format!("HTTP local_addr failed: {e}")))?
            .port();

        let mut init_https_error: Option<String> = None;
        let (https_listener, tls_manager, https_port) = if let Some(requested_https_port) =
            config.https_port
        {
            #[cfg(windows)]
            {
                match crate::tls::TlsManager::new(
                    effective_data_dir.as_deref(),
                    &host_id,
                    &host_name,
                    &net_info,
                ) {
                    Ok(mgr) => {
                        match TcpListener::bind((config.host.as_str(), requested_https_port)).await
                        {
                            Ok(listener) => match listener.local_addr() {
                                Ok(addr) => {
                                    (Some(listener), Some(Arc::new(mgr)), Some(addr.port()))
                                }
                                Err(err) => {
                                    let msg = format!(
                                        "HTTPS local_addr failed ({err}); running HTTP-only"
                                    );
                                    init_https_error = Some(msg.clone());
                                    if !config.quiet {
                                        eprintln!("[tls] {msg}");
                                    }
                                    (None, None, None)
                                }
                            },
                            Err(err) => {
                                let msg = format!(
                                    "Could not bind HTTPS port {requested_https_port} ({err}); running HTTP-only"
                                );
                                init_https_error = Some(msg.clone());
                                if !config.quiet {
                                    eprintln!("[tls] {msg}");
                                }
                                (None, None, None)
                            }
                        }
                    }
                    Err(err) => {
                        let msg = format!("TLS initialization failed ({err}); running HTTP-only");
                        init_https_error = Some(msg.clone());
                        if !config.quiet {
                            eprintln!("[tls] {msg}");
                        }
                        (None, None, None)
                    }
                }
            }
            #[cfg(not(windows))]
            {
                let _ = requested_https_port;
                init_https_error = Some(String::from("Local HTTPS requires Windows SChannel"));
                (
                    None::<TcpListener>,
                    None::<Arc<crate::tls::TlsManager>>,
                    None,
                )
            }
        } else {
            (None, None, None)
        };

        let dsu_server = match config.dsu_port {
            Some(requested_port) => match DsuServer::start(requested_port) {
                Ok(srv) => Some(Arc::new(srv)),
                Err(err) => {
                    if !config.quiet {
                        eprintln!(
                            "[dsu] Could not bind 127.0.0.1:{requested_port} ({err}); continuing without DSU server"
                        );
                    }
                    None
                }
            },
            None => None,
        };

        let ports = BoundPorts {
            udp: udp_port,
            tcp: tcp_port,
            web: web_port,
            https: https_port,
        };

        let updater_data_dir = effective_data_dir.clone();
        let updater_dry_run = config.dry_run;
        let shared = Arc::new_cyclic(|weak_shared: &std::sync::Weak<SharedServer>| {
            let weak_for_clients = std::sync::Weak::clone(weak_shared);
            let weak_for_shutdown = std::sync::Weak::clone(weak_shared);
            let updater = Arc::new(crate::updater::UpdateManager::new(
                SERVER_VERSION,
                updater_data_dir,
                updater_dry_run,
                Arc::new(move || {
                    weak_for_clients
                        .upgrade()
                        .map(|s| s.active_clients_count())
                        .unwrap_or(0)
                }),
                Arc::new(move || {
                    if let Some(s) = weak_for_shutdown.upgrade() {
                        s.request_shutdown();
                    }
                }),
            ));
            SharedServer {
                host_name,
                host_id: host_id.clone(),
                identity,
                admin_token: admin_token.clone(),
                required_pin: required_pin.clone(),
                pair_mode: pair_mode.clone(),
                gamepad_mode: config.gamepad_mode,
                dry_run: config.dry_run,
                quiet: config.quiet,
                ports,
                static_net_info,
                net_info_cache: Mutex::new((Instant::now(), net_info)),
                network_profile: Mutex::new(None),
                lan_firewall_warning: AtomicBool::new(false),
                https_error: Mutex::new(init_https_error.clone()),
                tls: tls_manager,
                dsu: dsu_server,
                updater,
                started_at: Instant::now(),
                input: Arc::clone(&input),
                state: Mutex::new(ServerState {
                    registry,
                    battery: None,
                    last_gamepad: DsuGamepadState::default(),
                    last_client: None,
                    udp_sessions: HashMap::new(),
                    pending_pairs: HashMap::new(),
                    pair_tickets: HashMap::new(),
                    next_pending_seq: 1,
                    pin_failures: HashMap::new(),
                    tcp_clients: HashMap::new(),
                    usb_aoa_clients: HashMap::new(),
                    ws_clients: HashMap::new(),
                }),
                http_limiter: Arc::new(Mutex::new(HttpConnLimiter {
                    non_loopback_total: 0,
                    per_ip: HashMap::new(),
                })),
                slow_udp_sem: Arc::new(Semaphore::new(MAX_SLOW_UDP_OPS)),
                messages_received: AtomicU64::new(0),
                usb_adb_devices: AtomicU64::new(0),
                usb_aoa_devices: AtomicU64::new(0),
                next_client_id: AtomicU64::new(1),
                closed: AtomicBool::new(false),
                close_notify: Notify::new(),
                shutdown_flag: AtomicBool::new(false),
                shutdown_notify: Notify::new(),
            }
        });
        shared.updater.start_scheduler();

        let connect_uri = shared.connect_uri();
        let mut tasks = Vec::new();

        tasks.push(tokio::spawn(run_udp_loop(
            Arc::clone(&shared),
            Arc::clone(&udp_socket),
        )));
        tasks.push(tokio::spawn(run_udp_watchdog(Arc::clone(&shared))));
        if config.beacon {
            tasks.push(tokio::spawn(run_udp_beacon(
                Arc::clone(&shared),
                Arc::clone(&udp_socket),
            )));
        }
        tasks.push(tokio::spawn(run_tcp_accept_loop(
            Arc::clone(&shared),
            tcp_listener,
        )));
        tasks.push(tokio::spawn(run_http_accept_loop(
            Arc::clone(&shared),
            http_listener,
        )));
        if let Some(listener) = https_listener {
            tasks.push(tokio::spawn(run_https_accept_loop(
                Arc::clone(&shared),
                listener,
            )));
        }
        if !config.dry_run {
            tasks.push(tokio::spawn(run_adb_reverse_watcher(Arc::clone(&shared))));
            tasks.push(tokio::spawn(run_usb_aoa_watcher(Arc::clone(&shared))));
            if !static_net_info {
                tasks.push(tokio::spawn(run_network_profile_watcher(Arc::clone(
                    &shared,
                ))));
            }
        }

        if !config.quiet {
            shared.print_banner();
        }

        Ok(Self {
            ports,
            fingerprint,
            host_id,
            required_pin,
            pair_mode,
            connect_uri,
            input,
            shared,
            tasks,
        })
    }

    pub fn ports(&self) -> BoundPorts {
        self.ports
    }

    pub fn dsu_port(&self) -> Option<u16> {
        self.shared.dsu.as_ref().map(|d| d.port())
    }

    pub fn fingerprint(&self) -> &str {
        &self.fingerprint
    }

    pub fn host_id(&self) -> &str {
        &self.host_id
    }

    pub fn required_pin(&self) -> Option<&str> {
        self.required_pin.as_deref()
    }

    pub fn pair_mode(&self) -> &str {
        &self.pair_mode
    }

    pub fn admin_token(&self) -> &str {
        &self.shared.admin_token
    }

    pub fn connect_uri(&self) -> &str {
        &self.connect_uri
    }

    pub fn current_connect_uri(&self) -> String {
        self.shared.connect_uri()
    }

    pub fn input(&self) -> Arc<WinInputController> {
        Arc::clone(&self.input)
    }

    pub fn updater(&self) -> Arc<crate::updater::UpdateManager> {
        Arc::clone(&self.shared.updater)
    }

    pub fn pending_pairs(&self) -> Vec<PendingPairInfo> {
        self.shared.list_pending_pairs()
    }

    pub fn is_device_trusted(&self, device_id: &str) -> bool {
        self.shared.is_device_trusted(device_id)
    }

    pub async fn approve_pair(&self, device_id: &str) -> bool {
        self.shared.approve_pair(device_id).await
    }

    pub async fn approve_pair_verified(
        &self,
        device_id: &str,
        expected_verify_code: Option<&str>,
    ) -> bool {
        self.shared
            .approve_pair_verified(device_id, expected_verify_code)
            .await
    }

    pub async fn reject_pair(&self, device_id: &str, block: bool) -> bool {
        self.shared.reject_pair(device_id, block).await
    }

    pub async fn shutdown_requested(&self) {
        wait_flag_notify(&self.shared.shutdown_flag, &self.shared.shutdown_notify).await;
    }

    pub async fn close(&mut self) {
        self.shared.close_shared().await;
        let handles = std::mem::take(&mut self.tasks);
        for handle in handles {
            let mut h = handle;
            if tokio::time::timeout(SHUTDOWN_TASK_TIMEOUT, &mut h)
                .await
                .is_err()
            {
                h.abort();
            }
        }
    }

    /// Idempotent shared teardown safe to invoke even while other `Arc<FlipPadServer>`
    /// clones are briefly alive (for example, inside a pairing dialog thread).
    pub async fn close_shared(&self) {
        self.shared.close_shared().await;
    }
}

/// Parses FlipPad Companion CLI arguments (`parseArgs` parity; defaults `pair_mode` to `"approval"`).
pub fn parse_args<I, S>(args: I) -> Result<ServerConfig, ServerError>
where
    I: IntoIterator<Item = S>,
    S: Into<String>,
{
    let mut opts = ServerConfig {
        pair_mode: String::from("approval"),
        https_port: Some(DEFAULT_HTTPS_PORT),
        dsu_port: Some(DEFAULT_DSU_PORT),
        ..ServerConfig::default()
    };
    let mut iter = args.into_iter().map(Into::into);

    while let Some(arg) = iter.next() {
        let mut next_val = |flag: &str| -> Result<String, ServerError> {
            iter.next()
                .ok_or_else(|| ServerError(format!("Missing value for {flag}")))
        };
        match arg.as_str() {
            "--host" => opts.host = next_val("--host")?,
            "--tcp-host" => opts.tcp_host = next_val("--tcp-host")?,
            "--port" => opts.port = parse_port(&next_val("--port")?, "--port")?,
            "--tcp-port" => opts.tcp_port = parse_port(&next_val("--tcp-port")?, "--tcp-port")?,
            "--web-port" => opts.web_port = parse_port(&next_val("--web-port")?, "--web-port")?,
            "--https-port" => {
                let p = parse_port(&next_val("--https-port")?, "--https-port")?;
                opts.https_port = if p == 0 { None } else { Some(p) };
            }
            "--no-https" => opts.https_port = None,
            "--dsu-port" => {
                let p = parse_port(&next_val("--dsu-port")?, "--dsu-port")?;
                opts.dsu_port = if p == 0 { None } else { Some(p) };
            }
            "--no-dsu" => opts.dsu_port = None,
            "--pin" => {
                opts.pin = Some(next_val("--pin")?);
                opts.no_pin = false;
                opts.pair_mode = String::from("pin");
            }
            "--no-pin" => {
                opts.no_pin = true;
                opts.pair_mode = String::from("open");
            }
            "--pair-mode" => {
                let mode = next_val("--pair-mode")?.trim().to_ascii_lowercase();
                if !matches!(mode.as_str(), "approval" | "pin" | "open") {
                    return Err(ServerError(format!(
                        "Invalid value for --pair-mode: {mode} (expected approval | pin | open)"
                    )));
                }
                if mode == "open" {
                    opts.no_pin = true;
                }
                opts.pair_mode = mode;
            }
            "--gamepad-mode" => {
                let mode = next_val("--gamepad-mode")?.trim().to_ascii_lowercase();
                if !matches!(mode.as_str(), "kb" | "off") {
                    return Err(ServerError(format!(
                        "Invalid value for --gamepad-mode: {mode} (expected kb | off)"
                    )));
                }
                opts.gamepad_mode = mode;
            }
            "--dry-run" => opts.dry_run = true,
            "--no-beacon" => opts.beacon = false,
            "--quiet" => opts.quiet = true,
            "--minimized" => opts.minimized = true,
            "--console" => opts.console = true,
            "--help" | "-h" => opts.show_help = true,
            other => return Err(ServerError(format!("Unknown option: {other}"))),
        }
    }
    Ok(opts)
}

/// Prints CLI usage summary.
pub fn print_help() {
    println!(
        "FlipPad Companion v{SERVER_VERSION}\n\
         Usage: FlipPad.exe [options]\n\
           --host <ip>         Bind host for UDP/HTTP/WS (default: 0.0.0.0)\n\
           --tcp-host <ip>     Bind host for TCP USB-ADB (default: 127.0.0.1)\n\
           --port <num>        UDP port (default: {DEFAULT_PORT})\n\
           --tcp-port <num>    TCP USB-ADB port (default: {DEFAULT_PORT})\n\
           --web-port <num>    HTTP/WebSocket port (default: {DEFAULT_WEB_PORT})\n\
           --https-port <num>  HTTPS/WSS port (default: {DEFAULT_HTTPS_PORT}; 0 disables)\n\
           --no-https          Disable local HTTPS/WSS server\n\
           --dsu-port <num>    Local Cemuhook DSU port (default: {DEFAULT_DSU_PORT}; 0 disables)\n\
           --no-dsu            Disable local Cemuhook DSU gyro server\n\
           --pin <auto|PIN>    Pairing PIN for Wi-Fi/WS (default: auto)\n\
           --no-pin            Disable PIN requirement for Wi-Fi/WS\n\
           --pair-mode <m>     approval | pin | open (default: approval)\n\
           --gamepad-mode <m>  kb | off (default: kb)\n\
           --dry-run           Record translated events without OS input\n\
           --no-beacon         Disable periodic UDP LAN discovery beacons\n\
           --quiet             Suppress startup banner and normal logs\n\
           --minimized         Start minimized in the system tray\n\
           --console           Attach or allocate a console window\n\
           -h, --help          Show this help message"
    );
}

fn parse_port(raw: &str, flag: &str) -> Result<u16, ServerError> {
    raw.parse::<u16>()
        .map_err(|_| ServerError(format!("Invalid port for {flag}: {raw}")))
}

fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

fn now_ms() -> u64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_millis().min(u128::from(u64::MAX)) as u64)
        .unwrap_or(0)
}

fn detect_hostname() -> String {
    std::env::var("COMPUTERNAME")
        .or_else(|_| std::env::var("HOSTNAME"))
        .ok()
        .map(|s| s.trim().to_string())
        .filter(|s| !s.is_empty())
        .unwrap_or_else(|| String::from("FlipPad-PC"))
}

fn generate_admin_token() -> String {
    use rand::RngCore as _;
    use rand::rngs::OsRng;
    let mut raw = [0u8; 32];
    OsRng.fill_bytes(&mut raw);
    hex::encode(raw)
}

fn is_valid_device_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= MAX_DEVICE_ID_LEN
        && id
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'.' | b'_' | b':' | b'-'))
}

fn is_phase1_ecdh_hello(msg: &Value) -> bool {
    let has_pub = msg
        .get("pubKey")
        .and_then(Value::as_str)
        .is_some_and(|s| !s.trim().is_empty());
    let has_secret_fields = msg.get("pin").is_some_and(|v| !v.is_null())
        || msg.get("authToken").is_some_and(|v| !v.is_null())
        || msg.get("pairTicket").is_some_and(|v| !v.is_null())
        || msg.get("rotateToken").is_some_and(|v| !v.is_null())
        || msg.get("deviceId").is_some_and(|v| !v.is_null());
    has_pub && !has_secret_fields
}

fn sanitize_device_name(raw: Option<&str>, fallback: &str) -> String {
    let replaced: String =
        raw.unwrap_or("")
            .chars()
            .map(|c| match c {
                c if c.is_control()
                    || matches!(
                        c,
                        '\u{200E}' | '\u{200F}' | '\u{202A}'..='\u{202E}' | '\u{2066}'..='\u{2069}'
                    ) =>
                {
                    ' '
                }
                '"' | '\'' | ',' | ';' | ':' | '.' | '!' | '?' | '(' | ')' | '[' | ']' | '<'
                | '>' => ' ',
                other => other,
            })
            .collect();
    let collapsed = replaced.split_whitespace().collect::<Vec<_>>().join(" ");
    let truncated: String = collapsed.chars().take(32).collect();
    let trimmed = truncated.trim();
    if trimmed.is_empty() {
        fallback.to_string()
    } else {
        trimmed.to_string()
    }
}

fn finite_f64(msg: &Value, key: &str) -> f64 {
    msg.get(key)
        .and_then(Value::as_f64)
        .filter(|v| v.is_finite())
        .unwrap_or(0.0)
}

fn strict_finite_f32(msg: &Value, key: &str) -> Option<f32> {
    let f = msg.get(key)?.as_f64()?;
    if f.is_finite() && f.abs() <= f64::from(f32::MAX) {
        Some(f as f32)
    } else {
        None
    }
}

fn parse_motion_sample(msg: &Value) -> Option<DsuMotionSample> {
    let ax = strict_finite_f32(msg, "ax")?.clamp(-MOTION_ACCEL_CLAMP, MOTION_ACCEL_CLAMP);
    let ay = strict_finite_f32(msg, "ay")?.clamp(-MOTION_ACCEL_CLAMP, MOTION_ACCEL_CLAMP);
    let az = strict_finite_f32(msg, "az")?.clamp(-MOTION_ACCEL_CLAMP, MOTION_ACCEL_CLAMP);
    let gx = strict_finite_f32(msg, "gx")?.clamp(-4000.0, 4000.0);
    let gy = strict_finite_f32(msg, "gy")?.clamp(-4000.0, 4000.0);
    let gz = strict_finite_f32(msg, "gz")?.clamp(-4000.0, 4000.0);
    let ts_us = strict_u64_field(msg, "ts").unwrap_or(0);
    Some(DsuMotionSample {
        ts_us,
        ax,
        ay,
        az,
        gx,
        gy,
        gz,
    })
}

fn strict_u32_field(msg: &Value, key: &str) -> Option<u32> {
    let val = msg.get(key)?;
    if let Some(u) = val.as_u64() {
        return u32::try_from(u).ok();
    }
    let f = val.as_f64()?;
    if f.is_finite() && f.fract() == 0.0 && f >= 0.0 && f <= f64::from(u32::MAX) {
        Some(f as u32)
    } else {
        None
    }
}

fn strict_u64_field(msg: &Value, key: &str) -> Option<u64> {
    let val = msg.get(key)?;
    if let Some(u) = val.as_u64() {
        return Some(u);
    }
    let f = val.as_f64()?;
    // `u64::MAX as f64` rounds up to 2^64, so strict `<` avoids saturation on `as u64`.
    if f.is_finite() && f.fract() == 0.0 && f >= 0.0 && f < (1u128 << 64) as f64 {
        Some(f as u64)
    } else {
        None
    }
}

fn extract_hid_key(val: &Value) -> Option<u8> {
    let n = val.as_f64()?;
    if n.is_finite() && n.fract() == 0.0 && (1.0..=231.0).contains(&n) {
        Some(n as u8)
    } else {
        None
    }
}

fn prune_pending_pairs(st: &mut ServerState) -> Vec<ReplySink> {
    let now = now_ms();
    let expired_keys: Vec<String> = st
        .pending_pairs
        .iter()
        .filter(|(_, entry)| entry.info.expires_at <= now)
        .map(|(k, _)| k.clone())
        .collect();
    let mut expired_sinks = Vec::with_capacity(expired_keys.len());
    for key in expired_keys {
        if let Some(entry) = st.pending_pairs.remove(&key) {
            lock_unpoisoned(&entry.ctx).authenticated = false;
            expired_sinks.push(entry.sink);
        }
    }
    expired_sinks
}

fn prune_pair_tickets(tickets: &mut HashMap<String, PairTicketEntry>, now: u64) {
    tickets.retain(|_, entry| entry.expires_at > now);
}

fn take_displaced_pending(
    st: &mut ServerState,
    device_id: &str,
    current_session_key: SessionKey,
) -> Option<ReplySink> {
    let entry = st.pending_pairs.remove(device_id)?;
    if entry.session_key != current_session_key {
        Some(entry.sink)
    } else {
        None
    }
}

fn record_pin_failure(
    failures: &mut HashMap<String, PinFailure>,
    remote_ip: String,
    prev_count: u32,
    now: u64,
) -> u32 {
    let next_count = prev_count.saturating_add(1);
    let lock_ms = if next_count >= PIN_LOCKOUT_THRESHOLD {
        let exp = (next_count - PIN_LOCKOUT_THRESHOLD).min(10);
        BASE_RATE_LIMIT_MS
            .saturating_mul(1u64 << exp)
            .min(MAX_RATE_LIMIT_MS)
    } else {
        0
    };
    if !failures.contains_key(&remote_ip)
        && failures.len() >= MAX_PIN_FAILURES
        && !evict_oldest_pin_failure(failures, now)
    {
        return next_count;
    }
    failures.insert(
        remote_ip,
        PinFailure {
            count: next_count,
            lock_until: if lock_ms > 0 {
                now.saturating_add(lock_ms)
            } else {
                0
            },
            last_attempt: now,
        },
    );
    next_count
}

async fn notify_rejected_sinks(sinks: Vec<ReplySink>, reason: &'static str) {
    for sink in sinks {
        sink.send_json(json!({ "t": "pair_rejected", "reason": reason }))
            .await;
    }
}

fn notify_expired_sinks_best_effort(sinks: Vec<ReplySink>, reason: &'static str) {
    if sinks.is_empty() {
        return;
    }
    let msg = json!({ "t": "pair_rejected", "reason": reason });
    let mut udp_sinks = Vec::new();
    for sink in sinks {
        match sink {
            ReplySink::Channel { tx } => {
                let _ = tx.try_send(OutboundMsg::Json(msg.clone()));
            }
            udp @ ReplySink::Udp { .. } => udp_sinks.push(udp),
        }
    }
    if !udp_sinks.is_empty()
        && let Ok(handle) = tokio::runtime::Handle::try_current()
    {
        handle.spawn(notify_rejected_sinks(udp_sinks, reason));
    }
}

fn prune_pin_failures(failures: &mut HashMap<String, PinFailure>, now: u64) {
    failures.retain(|_, info| info.lock_until == 0 || info.lock_until > now);
    while failures.len() > MAX_PIN_FAILURES {
        if !evict_oldest_pin_failure(failures, now) {
            break;
        }
    }
}

/// Evicts the oldest non-locked failure entry (or expired lockout); never evicts an
/// active lockout (`lock_until > now`). Returns `false` if all slots are actively locked.
fn evict_oldest_pin_failure(failures: &mut HashMap<String, PinFailure>, now: u64) -> bool {
    let oldest = failures
        .iter()
        .filter(|(_, info)| info.lock_until <= now)
        .min_by_key(|(_, info)| info.last_attempt)
        .map(|(k, _)| k.clone());
    if let Some(k) = oldest {
        failures.remove(&k);
        true
    } else {
        false
    }
}

async fn send_reply(
    sink: &ReplySink,
    ctx_arc: &Arc<Mutex<ClientCtx>>,
    encrypted: bool,
    obj: Value,
) {
    send_reply_with_pending(sink, ctx_arc, encrypted, false, obj).await;
}

async fn send_reply_with_pending(
    sink: &ReplySink,
    ctx_arc: &Arc<Mutex<ClientCtx>>,
    encrypted: bool,
    use_pending: bool,
    obj: Value,
) {
    if !encrypted {
        sink.send_json(obj).await;
        return;
    }
    let enc_val = {
        let mut ctx = lock_unpoisoned(ctx_arc);
        let target_session = if use_pending && ctx.pending_session.is_some() {
            ctx.pending_session.as_mut()
        } else {
            ctx.session.as_mut()
        };
        match target_session {
            Some(session) if session.is_established() => session
                .encrypt_json(&obj)
                .ok()
                .and_then(|env| serde_json::to_value(env).ok()),
            _ => None,
        }
    };
    // Never fall back to plaintext on an encrypted reply path.
    if let Some(env_json) = enc_val {
        sink.send_json(env_json).await;
    }
}

async fn wait_flag_notify(flag: &AtomicBool, notify: &Notify) {
    loop {
        let notified = notify.notified();
        tokio::pin!(notified);
        notified.as_mut().enable();
        if flag.load(Ordering::Acquire) {
            return;
        }
        notified.await;
    }
}

async fn run_udp_loop(shared: Arc<SharedServer>, socket: Arc<UdpSocket>) {
    let mut buf = vec![0u8; MAX_UDP_PACKET_BYTES];
    loop {
        let recv_res = tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            res = socket.recv_from(&mut buf) => res,
        };
        let (len, peer) = match recv_res {
            Ok(pair) => pair,
            Err(err) => {
                if !shared.closed.load(Ordering::Acquire) {
                    shared.log(&format!("[udp] Socket error: {err}"));
                }
                continue;
            }
        };
        let Ok(raw) = std::str::from_utf8(&buf[..len]) else {
            continue;
        };
        let Some(msg) = parse_message(raw) else {
            continue;
        };
        if let Some(t) = msg.get("t").and_then(Value::as_str)
            && matches!(t, "announce" | "error" | "pair_pending" | "pair_rejected")
        {
            // Drop beacons and server-originated frames before session tracking.
            continue;
        }

        let now = now_ms();
        let (ctx_arc, evicted_sid) = {
            let mut st = lock_unpoisoned(&shared.state);
            if let Some(existing) = st.udp_sessions.get(&peer) {
                lock_unpoisoned(existing).last_seen = now;
                (Arc::clone(existing), None)
            } else {
                let ip = peer.ip().to_string();
                let input_session_id = shared.next_client_id.fetch_add(1, Ordering::Relaxed);
                let ctx = Arc::new(Mutex::new(ClientCtx {
                    input_session_id,
                    transport: Transport::Udp,
                    remote: peer.to_string(),
                    remote_ip: ip,
                    authenticated: shared.pair_mode == "open",
                    name: None,
                    session: None,
                    pending_session: None,
                    pending_peer_pub: None,
                    device_id: None,
                    connected_at: now,
                    last_seen: now,
                    last_auth_at: 0,
                }));
                st.udp_sessions.insert(peer, Arc::clone(&ctx));
                let mut evicted = None;
                if st.udp_sessions.len() > MAX_UDP_SESSIONS {
                    // Prefer evicting oldest unauthenticated session so spoofed floods cannot kick active controllers.
                    let evict = st
                        .udp_sessions
                        .iter()
                        .filter(|(k, s)| **k != peer && !lock_unpoisoned(s).authenticated)
                        .min_by_key(|(_, s)| lock_unpoisoned(s).last_seen)
                        .map(|(k, _)| *k)
                        .or_else(|| {
                            st.udp_sessions
                                .iter()
                                .filter(|(k, _)| **k != peer)
                                .min_by_key(|(_, s)| lock_unpoisoned(s).last_seen)
                                .map(|(k, _)| *k)
                        });
                    if let Some(k) = evict
                        && let Some(old_ctx) = st.udp_sessions.remove(&k)
                    {
                        evicted = Some(lock_unpoisoned(&old_ctx).input_session_id);
                    }
                }
                (ctx, evicted)
            }
        };
        if let Some(sid) = evicted_sid {
            shared.input.release_session(sid);
        }

        let sink = ReplySink::Udp {
            socket: Arc::clone(&socket),
            addr: peer,
        };
        shared
            .handle_message(msg, &ctx_arc, SessionKey::Udp(peer), &sink)
            .await;
    }
}

async fn run_udp_beacon(shared: Arc<SharedServer>, socket: Arc<UdpSocket>) {
    let mut ticker = tokio::time::interval(BEACON_INTERVAL);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = ticker.tick() => {
                let net_info = shared.current_net_info();
                if let Ok(payload) = serde_json::to_vec(&shared.announce_payload(&net_info)) {
                    let mut targets: Vec<Ipv4Addr> = vec![Ipv4Addr::BROADCAST];
                    let mut seen: HashSet<Ipv4Addr> = HashSet::new();
                    seen.insert(Ipv4Addr::BROADCAST);
                    for raw_ip in &net_info.broadcast_ips {
                        if let Ok(ip) = raw_ip.parse::<Ipv4Addr>()
                            && seen.insert(ip)
                        {
                            targets.push(ip);
                        }
                    }
                    for bcast in &targets {
                        let dest = SocketAddr::new(IpAddr::V4(*bcast), shared.ports.udp);
                        let _ = socket.send_to(&payload, dest).await;
                    }
                }
            }
        }
    }
}

async fn run_udp_watchdog(shared: Arc<SharedServer>) {
    let mut ticker = tokio::time::interval(UDP_WATCHDOG_INTERVAL);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = ticker.tick() => {
                let expired_sinks = {
                    let mut st = lock_unpoisoned(&shared.state);
                    let now = now_ms();
                    prune_pair_tickets(&mut st.pair_tickets, now);
                    prune_pending_pairs(&mut st)
                };
                if !expired_sinks.is_empty() {
                    notify_rejected_sinks(expired_sinks, "timeout").await;
                }
                let expired_udp_sids: Vec<u64> = {
                    let mut st = lock_unpoisoned(&shared.state);
                    let now = now_ms();
                    let expired_keys: Vec<SocketAddr> = st
                        .udp_sessions
                        .iter()
                        .filter_map(|(addr, ctx_arc)| {
                            let ctx = lock_unpoisoned(ctx_arc);
                            if now.saturating_sub(ctx.last_seen) > UDP_SESSION_EXPIRE_MS {
                                Some(*addr)
                            } else {
                                None
                            }
                        })
                        .collect();
                    let mut sids = Vec::with_capacity(expired_keys.len());
                    for addr in expired_keys {
                        if let Some(old_ctx) = st.udp_sessions.remove(&addr) {
                            sids.push(lock_unpoisoned(&old_ctx).input_session_id);
                        }
                    }
                    sids
                };
                for sid in expired_udp_sids {
                    shared.input.release_session(sid);
                }
                if !shared.input.has_held_inputs() {
                    if let Some(dsu) = &shared.dsu
                        && shared.active_clients_count() == 0
                    {
                        dsu.reset_all();
                    }
                    continue;
                }
                let stale_udp_sessions: Vec<u64> = {
                    let st = lock_unpoisoned(&shared.state);
                    let now = now_ms();
                    st.udp_sessions
                        .values()
                        .filter_map(|ctx_arc| {
                            let ctx = lock_unpoisoned(ctx_arc);
                            if ctx.authenticated
                                && ctx.last_auth_at > 0
                                && now.saturating_sub(ctx.last_auth_at) > UDP_IDLE_RELEASE_MS
                            {
                                Some(ctx.input_session_id)
                            } else {
                                None
                            }
                        })
                        .collect()
                };
                let mut released_any = false;
                for sid in stale_udp_sessions {
                    shared.input.release_session(sid);
                    released_any = true;
                }
                let stale_stream_sessions: Vec<u64> = {
                    let st = lock_unpoisoned(&shared.state);
                    let now = now_ms();
                    st.tcp_clients
                        .values()
                        .chain(st.usb_aoa_clients.values())
                        .chain(st.ws_clients.values())
                        .filter_map(|client| {
                            let ctx = lock_unpoisoned(&client.ctx);
                            if ctx.authenticated
                                && ctx.last_seen > 0
                                && now.saturating_sub(ctx.last_seen) > STREAM_IDLE_RELEASE_MS
                            {
                                Some(ctx.input_session_id)
                            } else {
                                None
                            }
                        })
                        .collect()
                };
                for sid in stale_stream_sessions {
                    shared.input.release_session(sid);
                    released_any = true;
                }
                if released_any && let Some(dsu) = &shared.dsu {
                    dsu.reset_all();
                }
            }
        }
    }
}

fn find_adb_executable() -> Option<PathBuf> {
    #[cfg(windows)]
    {
        let mut candidates = Vec::new();
        if let Some(local) = std::env::var_os("LOCALAPPDATA") {
            candidates.push(
                PathBuf::from(local)
                    .join("Android")
                    .join("Sdk")
                    .join("platform-tools")
                    .join("adb.exe"),
            );
        }
        if let Some(sdk) =
            std::env::var_os("ANDROID_HOME").or_else(|| std::env::var_os("ANDROID_SDK_ROOT"))
        {
            candidates.push(PathBuf::from(sdk).join("platform-tools").join("adb.exe"));
        }
        candidates.push(PathBuf::from(r"C:\platform-tools\adb.exe"));
        if let Some(path_var) = std::env::var_os("PATH") {
            for dir in std::env::split_paths(&path_var) {
                candidates.push(dir.join("adb.exe"));
            }
        }
        candidates.into_iter().find(|p| p.is_file())
    }
    #[cfg(not(windows))]
    {
        if let Some(path_var) = std::env::var_os("PATH") {
            for dir in std::env::split_paths(&path_var) {
                let p = dir.join("adb");
                if p.is_file() {
                    return Some(p);
                }
            }
        }
        None
    }
}

const ADB_CMD_TIMEOUT: Duration = Duration::from_secs(5);

fn run_command_with_timeout(cmd: &mut std::process::Command, timeout: Duration) -> Option<String> {
    use std::io::Read as _;

    cmd.stdin(std::process::Stdio::null())
        .stdout(std::process::Stdio::piped())
        .stderr(std::process::Stdio::null());
    #[cfg(windows)]
    {
        use std::os::windows::process::CommandExt as _;
        const CREATE_NO_WINDOW: u32 = 0x0800_0000;
        cmd.creation_flags(CREATE_NO_WINDOW);
    }
    let mut child = cmd.spawn().ok()?;
    let reader_handle = child.stdout.take().map(|stdout| {
        let (tx, rx) = std::sync::mpsc::sync_channel(1);
        std::thread::spawn(move || {
            let mut buf = Vec::new();
            let _ = stdout
                .take(MAX_CMD_STDOUT_BYTES as u64)
                .read_to_end(&mut buf);
            let _ = tx.send(buf);
        });
        rx
    });
    let deadline = Instant::now() + timeout;
    let succeeded = loop {
        match child.try_wait() {
            Ok(Some(status)) => break status.success(),
            Ok(None) => {
                if Instant::now() >= deadline {
                    let _ = child.kill();
                    let _ = child.wait();
                    break false;
                }
                std::thread::sleep(Duration::from_millis(50));
            }
            Err(_) => break false,
        }
    };
    if !succeeded {
        return None;
    }
    let bytes = reader_handle
        .and_then(|rx| rx.recv_timeout(Duration::from_millis(500)).ok())
        .unwrap_or_default();
    String::from_utf8(bytes).ok()
}

fn run_adb_command(adb_path: &std::path::Path, args: &[&str]) -> Option<String> {
    let mut cmd = std::process::Command::new(adb_path);
    cmd.args(args);
    run_command_with_timeout(&mut cmd, ADB_CMD_TIMEOUT)
}

fn parse_adb_ready_serials(stdout: &str) -> HashSet<String> {
    let mut serials = HashSet::new();
    for line in stdout.lines().skip(1) {
        let mut parts = line.split_whitespace();
        if let (Some(serial), Some(state)) = (parts.next(), parts.next())
            && state == "device"
        {
            serials.insert(serial.to_string());
        }
    }
    serials
}

fn parse_network_profile_for_ip(raw_json: &str, primary_ip: &str) -> Option<String> {
    let trimmed = raw_json.trim();
    if trimmed.is_empty() || primary_ip.is_empty() {
        return None;
    }
    let val: Value = serde_json::from_str(trimmed).ok()?;
    let entries: Vec<&Value> = match &val {
        Value::Array(arr) => arr.iter().collect(),
        Value::Object(_) => vec![&val],
        _ => return None,
    };
    for entry in entries {
        let ips_match = match entry.get("ips") {
            Some(Value::Array(arr)) => arr.iter().any(|v| v.as_str() == Some(primary_ip)),
            Some(Value::String(s)) => s == primary_ip,
            _ => false,
        };
        if !ips_match {
            continue;
        }
        let cat = entry
            .get("cat")
            .and_then(Value::as_str)?
            .trim()
            .to_ascii_lowercase();
        if cat.starts_with("public") {
            return Some(String::from("public"));
        }
        if cat.starts_with("private") {
            return Some(String::from("private"));
        }
        if cat.starts_with("domain") {
            return Some(String::from("domain"));
        }
        return None;
    }
    None
}

#[cfg(windows)]
fn query_windows_network_profile(primary_ip: &str) -> Option<String> {
    if primary_ip.is_empty() || primary_ip == "127.0.0.1" {
        return None;
    }
    let ps_exe = std::env::var_os("SystemRoot")
        .map(|root| {
            PathBuf::from(root)
                .join("System32")
                .join("WindowsPowerShell")
                .join("v1.0")
                .join("powershell.exe")
        })
        .filter(|p| p.is_file())?;
    let script = "Get-NetConnectionProfile -ErrorAction SilentlyContinue | ForEach-Object { $p = $_; $ips = (Get-NetIPAddress -InterfaceIndex $p.InterfaceIndex -AddressFamily IPv4 -ErrorAction SilentlyContinue).IPAddress; [pscustomobject]@{ cat = [string]$p.NetworkCategory; ips = @($ips) } } | ConvertTo-Json -Compress";
    let mut cmd = std::process::Command::new(ps_exe);
    cmd.args(["-NoProfile", "-NonInteractive", "-Command", script]);
    let stdout = run_command_with_timeout(&mut cmd, NET_PROFILE_CMD_TIMEOUT)?;
    parse_network_profile_for_ip(&stdout, primary_ip)
}

#[cfg(not(windows))]
fn query_windows_network_profile(_primary_ip: &str) -> Option<String> {
    None
}

async fn run_network_profile_watcher(shared: Arc<SharedServer>) {
    let mut ticker = tokio::time::interval(NET_PROFILE_POLL_INTERVAL);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = ticker.tick() => {
                let net_info = shared.current_net_info();
                if let Some(tls) = shared.tls.clone() {
                    let net_clone = net_info.clone();
                    let refresh_res = tokio::task::spawn_blocking(move || {
                        tls.refresh_if_needed(&net_clone)
                    })
                    .await;
                    match refresh_res {
                        Ok(Ok(true)) => shared.log("[tls] Refreshed leaf certificate SANs"),
                        Ok(Ok(false)) => {}
                        Ok(Err(err)) => shared.log(&format!("[tls] Leaf cert refresh failed: {err}")),
                        Err(_) => {}
                    }
                }
                let primary_ip = net_info.primary_ip;
                let profile = tokio::task::spawn_blocking(move || {
                    query_windows_network_profile(&primary_ip)
                })
                .await
                .ok()
                .flatten();
                let is_public = profile.as_deref() == Some("public");
                shared.lan_firewall_warning.store(is_public, Ordering::Relaxed);
                *lock_unpoisoned(&shared.network_profile) = profile;
            }
        }
    }
}

async fn run_adb_reverse_watcher(shared: Arc<SharedServer>) {
    let Some(adb_path) = find_adb_executable() else {
        return;
    };
    let mut ticker = tokio::time::interval(ADB_POLL_INTERVAL);
    ticker.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    let mut bridged_serials: HashSet<String> = HashSet::new();
    let tcp_port = shared.ports.tcp;

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = ticker.tick() => {
                let adb_clone = adb_path.clone();
                let Ok(Some(stdout)) = tokio::task::spawn_blocking(move || {
                    run_adb_command(&adb_clone, &["devices"])
                }).await else {
                    shared.usb_adb_devices.store(0, Ordering::Relaxed);
                    continue;
                };
                let current = parse_adb_ready_serials(&stdout);
                shared.usb_adb_devices.store(current.len() as u64, Ordering::Relaxed);
                bridged_serials.retain(|s| current.contains(s));
                for serial in current {
                    if bridged_serials.contains(&serial) {
                        continue;
                    }
                    let adb_rev = adb_path.clone();
                    let ser_clone = serial.clone();
                    let port_spec = format!("tcp:{tcp_port}");
                    let ok = tokio::task::spawn_blocking(move || {
                        run_adb_command(
                            &adb_rev,
                            &["-s", &ser_clone, "reverse", &port_spec, &port_spec],
                        )
                        .is_some()
                    })
                    .await
                    .unwrap_or(false);
                    if ok {
                        shared.log(&format!(
                            "[adb] Auto-bridged USB device {serial} -> tcp:{tcp_port}"
                        ));
                        bridged_serials.insert(serial);
                    }
                }
            }
        }
    }
}

async fn run_tcp_accept_loop(shared: Arc<SharedServer>, listener: TcpListener) {
    loop {
        let accepted = tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            res = listener.accept() => res,
        };
        let (stream, peer) = match accepted {
            Ok(pair) => pair,
            Err(err) => {
                if !shared.closed.load(Ordering::Acquire) {
                    shared.log(&format!("[tcp] Accept error: {err}"));
                }
                continue;
            }
        };
        let ip = peer.ip().to_string();
        let loopback = is_loopback_address(&ip);
        let at_cap = {
            let st = lock_unpoisoned(&shared.state);
            st.tcp_clients.len() >= MAX_TCP_CLIENTS
                || (!loopback
                    && st
                        .tcp_clients
                        .values()
                        .filter(|c| lock_unpoisoned(&c.ctx).remote_ip == ip)
                        .count()
                        >= MAX_TCP_CLIENTS_PER_IP)
        };
        if at_cap {
            drop(stream);
            continue;
        }
        let shared_c = Arc::clone(&shared);
        tokio::spawn(async move {
            handle_tcp_client(shared_c, stream, peer).await;
        });
    }
}

async fn handle_tcp_client(shared: Arc<SharedServer>, mut stream: TcpStream, peer: SocketAddr) {
    let _ = stream.set_nodelay(true);
    let ip = peer.ip().to_string();
    let loopback = is_loopback_address(&ip);
    let client_id = shared.next_client_id.fetch_add(1, Ordering::Relaxed);
    let now = now_ms();
    let ctx_arc = Arc::new(Mutex::new(ClientCtx {
        input_session_id: client_id,
        transport: Transport::TcpAdb,
        remote: peer.to_string(),
        remote_ip: ip.clone(),
        // Contract #3: remove blind tcp-adb loopback auto-trust; require 2-step ECDH + auth.
        authenticated: shared.pair_mode == "open",
        name: None,
        session: None,
        pending_session: None,
        pending_peer_pub: None,
        device_id: None,
        connected_at: now,
        last_seen: now,
        last_auth_at: 0,
    }));
    let (tx, mut rx) = mpsc::channel::<OutboundMsg>(MAX_OUTBOUND_QUEUE);
    let sink = ReplySink::Channel { tx };
    let kicked = Arc::new(AtomicBool::new(false));
    let kick_notify = Arc::new(Notify::new());

    {
        let mut st = lock_unpoisoned(&shared.state);
        let ip_count = if loopback {
            0
        } else {
            st.tcp_clients
                .values()
                .filter(|c| lock_unpoisoned(&c.ctx).remote_ip == ip)
                .count()
        };
        if shared.closed.load(Ordering::Acquire)
            || st.tcp_clients.len() >= MAX_TCP_CLIENTS
            || (!loopback && ip_count >= MAX_TCP_CLIENTS_PER_IP)
        {
            return;
        }
        st.tcp_clients.insert(
            client_id,
            ConnectedClient {
                ctx: Arc::clone(&ctx_arc),
                sink: sink.clone(),
                kicked: Arc::clone(&kicked),
                kick_notify: Arc::clone(&kick_notify),
            },
        );
    }

    let mut decoder = FrameDecoder::new(MAX_FRAME_SIZE);
    let mut read_buf = vec![0u8; 8192];

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = wait_flag_notify(&kicked, &kick_notify) => break,
            outbound = rx.recv() => {
                match outbound {
                    Some(OutboundMsg::Json(val)) => {
                        match encode_frame(&val, MAX_FRAME_SIZE) {
                            Ok(frame) => {
                                if tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&frame)).await.is_err() {
                                    break;
                                }
                            }
                            Err(err) => {
                                shared.log(&format!("[tcp] Encode error: {err}"));
                            }
                        }
                    }
                    Some(OutboundMsg::Close) | None => break,
                }
            }
            read_res = tokio::time::timeout(TCP_AUTH_IDLE_TIMEOUT, stream.read(&mut read_buf)) => {
                let n = match read_res {
                    Ok(Ok(0)) => break,
                    Ok(Ok(n)) => n,
                    Ok(Err(_)) => break,
                    Err(_) => {
                        let is_auth = lock_unpoisoned(&ctx_arc).authenticated;
                        if !is_auth {
                            break;
                        }
                        continue;
                    }
                };
                lock_unpoisoned(&ctx_arc).last_seen = now_ms();
                let frames = match decoder.push(&read_buf[..n]) {
                    Ok(f) => f,
                    Err(err) => {
                        shared.log(&format!("[tcp] Framing guard triggered ({peer}): {err}"));
                        break;
                    }
                };
                for raw in frames {
                    if let Some(msg) = parse_message(&raw) {
                        shared.handle_message(msg, &ctx_arc, SessionKey::Tcp(client_id), &sink).await;
                    }
                }
            }
        }
    }

    let _ = stream.shutdown().await;
    lock_unpoisoned(&shared.state)
        .tcp_clients
        .remove(&client_id);
    shared.input.release_session(client_id);
    if let Some(dsu) = &shared.dsu {
        dsu.reset_all();
    }
    shared.release_if_no_stream_clients();
}

async fn run_usb_aoa_watcher(shared: Arc<SharedServer>) {
    let mut cooldowns: HashMap<String, Instant> = HashMap::new();
    let open_failures: Arc<Mutex<HashMap<String, u32>>> = Arc::new(Mutex::new(HashMap::new()));
    let active_keys: Arc<Mutex<std::collections::HashSet<String>>> =
        Arc::new(Mutex::new(std::collections::HashSet::new()));
    let mut interval = tokio::time::interval(Duration::from_millis(1200));
    interval.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = interval.tick() => {
                let snapshot = lock_unpoisoned(&active_keys).clone();
                let scan = match crate::usb_aoa::scan_and_switch_aoa(&mut cooldowns, &snapshot).await {
                    Ok(res) => res,
                    Err(_) => continue,
                };
                shared
                    .usb_aoa_devices
                    .store(scan.total_aoa_visible as u64, Ordering::Relaxed);
                lock_unpoisoned(&open_failures)
                    .retain(|k, _| scan.visible_aoa_keys.contains(k));
                if scan.switched_count > 0 {
                    shared.log(&format!(
                        "[usb-aoa] Switched {} Android device(s) into Accessory mode (zero USB debugging)",
                        scan.switched_count
                    ));
                }
                for dev_info in scan.ready_devices {
                    let key = crate::usb_aoa::device_key(&dev_info);
                    { let mut guard = lock_unpoisoned(&active_keys); if !guard.insert(key.clone()) { continue; } }
                    let shared_c = Arc::clone(&shared);
                    let active_c = Arc::clone(&active_keys);
                    let failures_c = Arc::clone(&open_failures);
                    tokio::spawn(async move {
                        struct ActiveKeyGuard {
                            keys: Arc<Mutex<std::collections::HashSet<String>>>,
                            key: String,
                        }
                        impl Drop for ActiveKeyGuard {
                            fn drop(&mut self) {
                                lock_unpoisoned(&self.keys).remove(&self.key);
                            }
                        }
                        let _active_guard = ActiveKeyGuard {
                            keys: active_c,
                            key: key.clone(),
                        };
                        handle_usb_aoa_device(shared_c, dev_info, key, failures_c).await;
                    });
                }
            }
        }
    }
}

async fn handle_usb_aoa_device(
    shared: Arc<SharedServer>,
    dev_info: nusb::DeviceInfo,
    dev_key: String,
    open_failures: Arc<Mutex<HashMap<String, u32>>>,
) {
    let mut endpoints = match crate::usb_aoa::open_aoa_endpoints(&dev_info).await {
        Ok(ep) => {
            lock_unpoisoned(&open_failures).remove(&dev_key);
            ep
        }
        Err(err) => {
            let attempts = {
                let mut map = lock_unpoisoned(&open_failures);
                let count = map.entry(dev_key.clone()).or_insert(0);
                *count = count.saturating_add(1);
                *count
            };
            // Suppress transient WinUSB bind failures right after re-enumeration; log on 3rd failure.
            if attempts == 3 {
                shared.log(&format!(
                    "[usb-aoa] Could not open {dev_key}: {err} (ensure WinUSB is bound for VID 18D1 PID 2D00/2D01)"
                ));
            }
            return;
        }
    };

    let client_id = shared.next_client_id.fetch_add(1, Ordering::Relaxed);
    let now = now_ms();
    let ctx_arc = Arc::new(Mutex::new(ClientCtx {
        input_session_id: client_id,
        transport: Transport::UsbAoa,
        remote: format!("usb-aoa://{}", endpoints.label),
        remote_ip: String::from("usb-aoa"),
        authenticated: shared.pair_mode == "open",
        name: Some(endpoints.label.clone()),
        session: None,
        pending_session: None,
        pending_peer_pub: None,
        device_id: Some(dev_key.clone()),
        connected_at: now,
        last_seen: now,
        last_auth_at: now,
    }));
    let (tx, mut rx) = mpsc::channel::<OutboundMsg>(MAX_OUTBOUND_QUEUE);
    let sink = ReplySink::Channel { tx };
    let kicked = Arc::new(AtomicBool::new(false));
    let kick_notify = Arc::new(Notify::new());

    {
        let mut st = lock_unpoisoned(&shared.state);
        if shared.closed.load(Ordering::Acquire) || st.usb_aoa_clients.len() >= MAX_USB_AOA_CLIENTS
        {
            return;
        }
        st.usb_aoa_clients.insert(
            client_id,
            ConnectedClient {
                ctx: Arc::clone(&ctx_arc),
                sink: sink.clone(),
                kicked: Arc::clone(&kicked),
                kick_notify: Arc::clone(&kick_notify),
            },
        );
    }

    shared.log(&format!(
        "[usb-aoa] Connected {} ({dev_key}, bulk read={}B)",
        endpoints.label, endpoints.read_len
    ));

    let mut decoder = FrameDecoder::new(MAX_FRAME_SIZE);
    endpoints
        .ep_in
        .submit(crate::usb_aoa::make_bulk_in_buffer(endpoints.read_len));

    loop {
        tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            _ = wait_flag_notify(&kicked, &kick_notify) => break,
            // Prioritize incoming USB controller frames ahead of outbound messages.
            completion = endpoints.ep_in.next_complete() => {
                if completion.status.is_err() {
                    break;
                }
                let decoded_frames = if !completion.buffer.is_empty() {
                    lock_unpoisoned(&ctx_arc).last_seen = now_ms();
                    match decoder.push(&completion.buffer[..]) {
                        Ok(f) => Some(f),
                        Err(err) => {
                            shared.log(&format!("[usb-aoa] Framing guard triggered ({dev_key}): {err}"));
                            break;
                        }
                    }
                } else {
                    None
                };
                // Reuse buffer and resubmit immediately so the USB bus stays pipelined during handle_message.
                endpoints.ep_in.submit(crate::usb_aoa::reuse_bulk_in_buffer(
                    completion.buffer,
                    endpoints.read_len,
                ));
                if let Some(frames) = decoded_frames {
                    for raw in frames {
                        if let Some(msg) = parse_message(&raw) {
                            shared.handle_message(msg, &ctx_arc, SessionKey::UsbAoa(client_id), &sink).await;
                        }
                    }
                }
            }
            outbound = rx.recv() => {
                match outbound {
                    Some(OutboundMsg::Json(val)) => {
                        match encode_frame(&val, MAX_FRAME_SIZE) {
                            Ok(frame) => {
                                let send_zlp = crate::usb_aoa::needs_zlp(frame.len(), endpoints.out_mps);
                                endpoints.ep_out.submit(nusb::transfer::Buffer::from(frame));
                                let mut write_ok = matches!(
                                    tokio::time::timeout(STREAM_WRITE_TIMEOUT, endpoints.ep_out.next_complete()).await,
                                    Ok(comp) if comp.status.is_ok()
                                );
                                if write_ok && send_zlp {
                                    endpoints.ep_out.submit(nusb::transfer::Buffer::from(Vec::<u8>::new()));
                                    write_ok = matches!(
                                        tokio::time::timeout(STREAM_WRITE_TIMEOUT, endpoints.ep_out.next_complete()).await,
                                        Ok(comp) if comp.status.is_ok()
                                    );
                                }
                                if !write_ok {
                                    endpoints.ep_out.cancel_all();
                                    while endpoints.ep_out.pending() > 0 {
                                        if tokio::time::timeout(Duration::from_millis(200), endpoints.ep_out.next_complete()).await.is_err() {
                                            break;
                                        }
                                    }
                                    break;
                                }
                            }
                            Err(err) => {
                                shared.log(&format!("[usb-aoa] Encode error: {err}"));
                            }
                        }
                    }
                    Some(OutboundMsg::Close) | None => break,
                }
            }
        }
    }

    endpoints.ep_in.cancel_all();
    while endpoints.ep_in.pending() > 0 {
        if tokio::time::timeout(Duration::from_millis(200), endpoints.ep_in.next_complete())
            .await
            .is_err()
        {
            break;
        }
    }
    endpoints.ep_out.cancel_all();
    while endpoints.ep_out.pending() > 0 {
        if tokio::time::timeout(Duration::from_millis(200), endpoints.ep_out.next_complete())
            .await
            .is_err()
        {
            break;
        }
    }
    lock_unpoisoned(&shared.state)
        .usb_aoa_clients
        .remove(&client_id);
    shared.input.release_session(client_id);
    if let Some(dsu) = &shared.dsu {
        dsu.reset_all();
    }
    shared.release_if_no_stream_clients();
    shared.log(&format!(
        "[usb-aoa] Disconnected {} ({dev_key})",
        endpoints.label
    ));
}

fn try_acquire_http_slot(shared: &SharedServer, peer: SocketAddr) -> Option<HttpConnGuard> {
    let ip = peer.ip().to_string();
    let is_loopback = is_loopback_address(&ip);
    if !is_loopback {
        let mut lim = lock_unpoisoned(&shared.http_limiter);
        let cur = lim.per_ip.get(&ip).copied().unwrap_or(0);
        if lim.non_loopback_total >= MAX_HTTP_NON_LOOPBACK || cur >= MAX_HTTP_PER_IP {
            return None;
        }
        lim.non_loopback_total += 1;
        lim.per_ip.insert(ip.clone(), cur + 1);
    }
    Some(HttpConnGuard {
        limiter: Arc::clone(&shared.http_limiter),
        ip,
        is_loopback,
    })
}

async fn run_http_accept_loop(shared: Arc<SharedServer>, listener: TcpListener) {
    let sem = Arc::new(Semaphore::new(MAX_HTTP_CONNECTIONS));
    loop {
        let accepted = tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            res = listener.accept() => res,
        };
        let (stream, peer) = match accepted {
            Ok(pair) => pair,
            Err(err) => {
                if !shared.closed.load(Ordering::Acquire) {
                    shared.log(&format!("[http] Accept error: {err}"));
                }
                continue;
            }
        };
        let Some(ip_guard) = try_acquire_http_slot(&shared, peer) else {
            drop(stream);
            continue;
        };
        let Ok(permit) = Arc::clone(&sem).try_acquire_owned() else {
            drop(stream);
            continue;
        };
        let _ = stream.set_nodelay(true);
        let shared_c = Arc::clone(&shared);
        tokio::spawn(async move {
            let _ip_guard = ip_guard;
            handle_http_connection(shared_c, stream, peer, permit).await;
        });
    }
}

async fn run_https_accept_loop(shared: Arc<SharedServer>, listener: TcpListener) {
    let sem = Arc::new(Semaphore::new(MAX_HTTP_CONNECTIONS));
    loop {
        let accepted = tokio::select! {
            biased;
            _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
            res = listener.accept() => res,
        };
        let (stream, peer) = match accepted {
            Ok(pair) => pair,
            Err(err) => {
                if !shared.closed.load(Ordering::Acquire) {
                    shared.log(&format!("[https] Accept error: {err}"));
                }
                continue;
            }
        };
        let Some(ip_guard) = try_acquire_http_slot(&shared, peer) else {
            drop(stream);
            continue;
        };
        let Ok(permit) = Arc::clone(&sem).try_acquire_owned() else {
            drop(stream);
            continue;
        };
        let Some(acceptor) = shared.tls.as_ref().and_then(|t| t.acceptor()) else {
            drop(stream);
            continue;
        };
        let _ = stream.set_nodelay(true);
        let shared_c = Arc::clone(&shared);
        tokio::spawn(async move {
            let _ip_guard = ip_guard;
            let tls_stream =
                match tokio::time::timeout(HTTP_IO_TIMEOUT, acceptor.accept(stream)).await {
                    Ok(Ok(s)) => s,
                    Ok(Err(err)) => {
                        shared_c.log(&format!("[https] TLS handshake failed ({peer}): {err}"));
                        return;
                    }
                    Err(_) => return,
                };
            handle_http_connection(shared_c, tls_stream, peer, permit).await;
        });
    }
}

struct ParsedHttpRequest {
    method: String,
    target: String,
    headers: HashMap<String, String>,
    trailing: Vec<u8>,
}

enum HttpReadError {
    BadRequest,
    HeaderTooLarge,
    Io,
}

fn is_single_value_header(key: &str) -> bool {
    matches!(
        key,
        "host"
            | "origin"
            | "sec-fetch-site"
            | "content-type"
            | "content-length"
            | "transfer-encoding"
            | "upgrade"
            | "sec-websocket-key"
            | "sec-websocket-version"
    )
}

async fn read_http_request<S>(stream: &mut S) -> Result<ParsedHttpRequest, HttpReadError>
where
    S: tokio::io::AsyncRead + Unpin,
{
    read_http_request_with_timeout(stream, HTTP_REQUEST_TIMEOUT).await
}

async fn read_http_request_with_timeout<S>(
    stream: &mut S,
    overall_timeout: Duration,
) -> Result<ParsedHttpRequest, HttpReadError>
where
    S: tokio::io::AsyncRead + Unpin,
{
    tokio::time::timeout(overall_timeout, async {
        let mut buf = Vec::with_capacity(2048);
        let mut tmp = [0u8; 2048];
        let mut scan_from = 0usize;
        let header_end = loop {
            if let Some(rel) = find_header_end(&buf[scan_from..]) {
                let pos = scan_from + rel;
                if pos > MAX_HTTP_HEADER_BYTES {
                    return Err(HttpReadError::HeaderTooLarge);
                }
                break pos;
            }
            if buf.len() >= MAX_HTTP_HEADER_BYTES {
                return Err(HttpReadError::HeaderTooLarge);
            }
            scan_from = buf.len().saturating_sub(3);
            let read_res = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp)).await;
            let n = match read_res {
                Ok(Ok(0)) => return Err(HttpReadError::Io),
                Ok(Ok(n)) => n,
                Ok(Err(_)) | Err(_) => return Err(HttpReadError::Io),
            };
            buf.extend_from_slice(&tmp[..n]);
        };

        let header_bytes = &buf[..header_end];
        let trailing = buf[header_end + 4..].to_vec();
        let header_str =
            std::str::from_utf8(header_bytes).map_err(|_| HttpReadError::BadRequest)?;
        let mut lines = header_str.split("\r\n");
        let request_line = lines.next().ok_or(HttpReadError::BadRequest)?;
        let mut parts = request_line.split(' ');
        let method = parts.next().ok_or(HttpReadError::BadRequest)?;
        let target = parts.next().ok_or(HttpReadError::BadRequest)?;
        let version = parts.next().ok_or(HttpReadError::BadRequest)?;
        if parts.next().is_some()
            || method.is_empty()
            || !matches!(version, "HTTP/1.0" | "HTTP/1.1")
        {
            return Err(HttpReadError::BadRequest);
        }

        let mut headers = HashMap::new();
        for line in lines {
            let Some((name, val)) = line.split_once(':') else {
                return Err(HttpReadError::BadRequest);
            };
            if name.is_empty() || name.bytes().any(|b| b.is_ascii_whitespace()) {
                return Err(HttpReadError::BadRequest);
            }
            let key = name.to_ascii_lowercase();
            let value = val.trim().to_string();
            if is_single_value_header(&key) && headers.contains_key(&key) {
                return Err(HttpReadError::BadRequest);
            }
            headers.insert(key, value);
        }

        Ok(ParsedHttpRequest {
            method: method.to_string(),
            target: target.to_string(),
            headers,
            trailing,
        })
    })
    .await
    .map_err(|_| HttpReadError::Io)?
}

fn find_header_end(buf: &[u8]) -> Option<usize> {
    buf.windows(4).position(|w| w == b"\r\n\r\n")
}

async fn read_http_body<S>(
    stream: &mut S,
    headers: &HashMap<String, String>,
    trailing: Vec<u8>,
) -> Result<Vec<u8>, ()>
where
    S: tokio::io::AsyncRead + Unpin,
{
    read_http_body_with_timeout(stream, headers, trailing, HTTP_REQUEST_TIMEOUT).await
}

async fn read_http_body_with_timeout<S>(
    stream: &mut S,
    headers: &HashMap<String, String>,
    trailing: Vec<u8>,
    overall_timeout: Duration,
) -> Result<Vec<u8>, ()>
where
    S: tokio::io::AsyncRead + Unpin,
{
    tokio::time::timeout(overall_timeout, async {
        let has_te = headers.contains_key("transfer-encoding");
        let has_cl = headers.contains_key("content-length");
        if has_te && has_cl {
            return Err(());
        }
        let is_chunked = headers.get("transfer-encoding").is_some_and(|v| {
            v.split(',')
                .all(|tok| tok.trim().eq_ignore_ascii_case("chunked"))
        });
        if has_te && !is_chunked {
            return Err(());
        }
        if is_chunked {
            return read_chunked_body(stream, trailing).await;
        }

        let content_length = match headers.get("content-length") {
            Some(raw) => {
                if raw.is_empty() || !raw.bytes().all(|b| b.is_ascii_digit()) {
                    return Err(());
                }
                raw.parse::<usize>().map_err(|_| ())?
            }
            None => 0,
        };
        if content_length > MAX_HTTP_BODY_BYTES {
            return Err(());
        }
        let mut body = trailing;
        if body.len() > content_length {
            body.truncate(content_length);
        }
        let mut tmp = [0u8; 2048];
        while body.len() < content_length {
            let need = (content_length - body.len()).min(tmp.len());
            let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp[..need]))
                .await
                .map_err(|_| ())?
                .map_err(|_| ())?;
            if n == 0 {
                return Err(());
            }
            body.extend_from_slice(&tmp[..n]);
        }
        Ok(body)
    })
    .await
    .map_err(|_| ())?
}

async fn read_chunked_body<S>(stream: &mut S, mut buf: Vec<u8>) -> Result<Vec<u8>, ()>
where
    S: tokio::io::AsyncRead + Unpin,
{
    let mut out = Vec::new();
    let mut tmp = [0u8; 2048];
    loop {
        let line_end = loop {
            if let Some(pos) = buf.windows(2).position(|w| w == b"\r\n") {
                break pos;
            }
            if buf.len() > MAX_HTTP_BODY_BYTES + 128 {
                return Err(());
            }
            let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp))
                .await
                .map_err(|_| ())?
                .map_err(|_| ())?;
            if n == 0 {
                return Err(());
            }
            buf.extend_from_slice(&tmp[..n]);
        };
        let size_token = std::str::from_utf8(&buf[..line_end]).map_err(|_| ())?;
        let hex_part = size_token.split(';').next().unwrap_or("").trim();
        if hex_part.is_empty() || !hex_part.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(());
        }
        let chunk_len = usize::from_str_radix(hex_part, 16).map_err(|_| ())?;
        buf.drain(..line_end + 2);

        if chunk_len == 0 {
            return Ok(out);
        }
        if out.len().saturating_add(chunk_len) > MAX_HTTP_BODY_BYTES {
            return Err(());
        }
        while buf.len() < chunk_len + 2 {
            let n = tokio::time::timeout(HTTP_IO_TIMEOUT, stream.read(&mut tmp))
                .await
                .map_err(|_| ())?
                .map_err(|_| ())?;
            if n == 0 {
                return Err(());
            }
            buf.extend_from_slice(&tmp[..n]);
        }
        if &buf[chunk_len..chunk_len + 2] != b"\r\n" {
            return Err(());
        }
        out.extend_from_slice(&buf[..chunk_len]);
        buf.drain(..chunk_len + 2);
    }
}

async fn write_http_response<S>(
    stream: &mut S,
    status_code: u16,
    reason: &str,
    content_type: &str,
    cache_control: &str,
    body: &[u8],
    head_only: bool,
) where
    S: tokio::io::AsyncWrite + Unpin,
{
    write_http_response_with_headers(
        stream,
        status_code,
        reason,
        content_type,
        cache_control,
        &[],
        body,
        head_only,
    )
    .await;
}

#[allow(clippy::too_many_arguments)]
async fn write_http_response_with_headers<S>(
    stream: &mut S,
    status_code: u16,
    reason: &str,
    content_type: &str,
    cache_control: &str,
    extra_headers: &[(&str, &str)],
    body: &[u8],
    head_only: bool,
) where
    S: tokio::io::AsyncWrite + Unpin,
{
    let mut extras = String::new();
    let mut has_custom_csp = false;
    for (k, v) in extra_headers {
        if k.eq_ignore_ascii_case("content-security-policy") {
            has_custom_csp = true;
        }
        extras.push_str(k);
        extras.push_str(": ");
        extras.push_str(v);
        extras.push_str("\r\n");
    }
    let default_csp_line = if has_custom_csp {
        String::new()
    } else {
        format!("Content-Security-Policy: {CSP_HEADER}\r\n")
    };
    // Intentionally omit Strict-Transport-Security (HSTS): HSTS ignores port numbers
    // and would permanently break HTTP :37285 on the same LAN IP.
    let header = format!(
        "HTTP/1.1 {status_code} {reason}\r\n\
         Content-Type: {content_type}\r\n\
         Cache-Control: {cache_control}\r\n\
         {extras}\
         X-Content-Type-Options: nosniff\r\n\
         X-Frame-Options: DENY\r\n\
         Referrer-Policy: no-referrer\r\n\
         Permissions-Policy: {PERMISSIONS_POLICY_HEADER}\r\n\
         {default_csp_line}\
         Content-Length: {}\r\n\
         Connection: close\r\n\r\n",
        body.len()
    );
    let _ = tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(header.as_bytes())).await;
    if !head_only && !body.is_empty() {
        let _ = tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(body)).await;
    }
    let _ = stream.shutdown().await;
}

async fn write_json_response<S>(
    stream: &mut S,
    status_code: u16,
    reason: &str,
    body: &str,
    head_only: bool,
) where
    S: tokio::io::AsyncWrite + Unpin,
{
    write_http_response(
        stream,
        status_code,
        reason,
        "application/json; charset=utf-8",
        "no-store",
        body.as_bytes(),
        head_only,
    )
    .await;
}

async fn handle_http_connection<S>(
    shared: Arc<SharedServer>,
    mut stream: S,
    peer: SocketAddr,
    permit: tokio::sync::OwnedSemaphorePermit,
) where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + Send + 'static,
{
    let req = match read_http_request(&mut stream).await {
        Ok(r) => r,
        Err(HttpReadError::HeaderTooLarge) => {
            write_http_response(
                &mut stream,
                431,
                "Request Header Fields Too Large",
                "text/plain; charset=utf-8",
                "no-store",
                b"Request Header Fields Too Large",
                false,
            )
            .await;
            return;
        }
        Err(HttpReadError::BadRequest) => {
            write_http_response(
                &mut stream,
                400,
                "Bad Request",
                "text/plain; charset=utf-8",
                "no-store",
                b"Bad Request",
                false,
            )
            .await;
            return;
        }
        Err(HttpReadError::Io) => return,
    };

    // Parse request target against fixed localhost base — never trust Host header.
    let Some(pathname) = extract_and_decode_path(&req.target) else {
        write_http_response(
            &mut stream,
            400,
            "Bad Request",
            "text/plain; charset=utf-8",
            "no-store",
            b"Bad Request",
            false,
        )
        .await;
        return;
    };

    let head_only = req.method == "HEAD";
    let remote_ip = peer.ip().to_string();
    let net_info = shared.current_net_info();

    // Check RFC 6455 WebSocket upgrade.
    let has_upgrade = req.headers.get("upgrade").is_some_and(|v| !v.is_empty());
    if has_upgrade || pathname == "/ws" {
        let host_ok = req.headers.get("host").is_some_and(|h| {
            is_loopback_host_header(h)
                || is_allowed_lan_host_header(h, &net_info, shared.ports.web, shared.ports.https)
        });
        if !host_ok {
            let _ = tokio::time::timeout(
                STREAM_WRITE_TIMEOUT,
                stream.write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n"),
            )
            .await;
            let _ = stream.shutdown().await;
            return;
        }
        let upgrade_ok = req
            .headers
            .get("upgrade")
            .is_some_and(|v| v.eq_ignore_ascii_case("websocket"));
        let connection_ok = req.headers.get("connection").is_some_and(|v| {
            v.split(',')
                .any(|tok| tok.trim().eq_ignore_ascii_case("upgrade"))
        });
        let version_ok = req
            .headers
            .get("sec-websocket-version")
            .is_some_and(|v| v.trim() == "13");
        let ws_key = req
            .headers
            .get("sec-websocket-key")
            .map(|s| s.trim())
            .filter(|s| !s.is_empty());
        let Some(ws_key) = ws_key.filter(|_| upgrade_ok && connection_ok && version_ok) else {
            let _ = tokio::time::timeout(
                STREAM_WRITE_TIMEOUT,
                stream.write_all(b"HTTP/1.1 400 Bad Request\r\n\r\n"),
            )
            .await;
            let _ = stream.shutdown().await;
            return;
        };
        if let Some(sfs) = req.headers.get("sec-fetch-site") {
            let lower = sfs.to_ascii_lowercase();
            if !lower.is_empty() && lower != "same-origin" && lower != "none" {
                let _ = tokio::time::timeout(
                    STREAM_WRITE_TIMEOUT,
                    stream.write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n"),
                )
                .await;
                let _ = stream.shutdown().await;
                return;
            }
        }
        let origin = req.headers.get("origin").map(String::as_str);
        if !is_allowed_origin_with_ports(
            origin,
            false,
            &net_info,
            shared.ports.web,
            shared.ports.https,
        ) {
            let _ = tokio::time::timeout(
                STREAM_WRITE_TIMEOUT,
                stream.write_all(b"HTTP/1.1 403 Forbidden\r\n\r\n"),
            )
            .await;
            let _ = stream.shutdown().await;
            return;
        }
        let ws_key_owned = ws_key.to_string();
        let trailing = req.trailing;
        drop(permit);
        handle_ws_connection(shared, stream, peer, &ws_key_owned, trailing).await;
        return;
    }

    match (pathname.as_str(), req.method.as_str()) {
        ("/cert", "GET") | ("/cert", "HEAD") => {
            let html = render_cert_setup_page(shared.as_ref(), &net_info);
            write_http_response(
                &mut stream,
                200,
                "OK",
                "text/html; charset=utf-8",
                "no-store",
                html.as_bytes(),
                head_only,
            )
            .await;
        }
        ("/flippad-ca.crt", "GET") | ("/flippad-ca.crt", "HEAD") => {
            let der_opt = {
                #[cfg(windows)]
                {
                    shared.tls.as_ref().map(|tls| tls.ca_cert_der().to_vec())
                }
                #[cfg(not(windows))]
                {
                    None::<Vec<u8>>
                }
            };
            match der_opt {
                Some(der) => {
                    write_http_response_with_headers(
                        &mut stream,
                        200,
                        "OK",
                        "application/x-x509-ca-cert",
                        "no-store",
                        &[(
                            "Content-Disposition",
                            "attachment; filename=\"FlipPad-CA.crt\"",
                        )],
                        &der,
                        head_only,
                    )
                    .await;
                }
                None => {
                    write_http_response(
                        &mut stream,
                        404,
                        "Not Found",
                        "text/plain; charset=utf-8",
                        "no-store",
                        b"HTTPS CA is not enabled on this server",
                        head_only,
                    )
                    .await;
                }
            }
        }
        // Public LAN info endpoint: never exposes PIN or connectUri; private fields loopback-only.
        ("/api/info", "GET") | ("/api/info", "HEAD") => {
            let is_local = is_loopback_address(&remote_ip)
                && req
                    .headers
                    .get("host")
                    .is_some_and(|h| is_loopback_host_header(h));
            let body = shared.info_payload(is_local).to_string();
            write_json_response(&mut stream, 200, "OK", &body, head_only).await;
        }
        ("/api/qr", "GET") | ("/api/qr", "HEAD") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, false)
                .await
            {
                return;
            }
            let mode = extract_query_param(&req.target, "mode").unwrap_or_default();
            let qr_payload = match mode.as_str() {
                "web" => {
                    let tls_param = extract_query_param(&req.target, "tls");
                    let has_lan = !net_info.primary_ip.is_empty();
                    let host = if has_lan {
                        net_info.primary_ip.as_str()
                    } else {
                        "127.0.0.1"
                    };
                    let use_https = match tls_param.as_deref() {
                        Some("0") | Some("false") => false,
                        Some("1") | Some("true") => shared.ports.https.is_some(),
                        _ => shared.ports.https.is_some() && has_lan,
                    };
                    if let (true, Some(https_port)) = (use_https, shared.ports.https) {
                        format!("https://{host}:{https_port}/")
                    } else {
                        format!("http://{host}:{}/", shared.ports.web)
                    }
                }
                "cert" => {
                    let host = if net_info.primary_ip.is_empty() {
                        "127.0.0.1"
                    } else {
                        net_info.primary_ip.as_str()
                    };
                    format!("http://{host}:{}/cert", shared.ports.web)
                }
                "download" => format!("{REPO_URL}/releases/latest"),
                _ => shared.connect_uri(),
            };
            match render_svg_qr(&qr_payload, 3, QR_FG_COLOR, QR_BG_COLOR) {
                Ok(svg) => {
                    write_http_response(
                        &mut stream,
                        200,
                        "OK",
                        "image/svg+xml; charset=utf-8",
                        "no-store",
                        svg.as_bytes(),
                        head_only,
                    )
                    .await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false,"error":"QR generation failed"}"#,
                        head_only,
                    )
                    .await;
                }
            }
        }
        ("/api/devices", "GET") | ("/api/devices", "HEAD") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, true).await
            {
                return;
            }
            let devices = lock_unpoisoned(&shared.state).registry.list_devices();
            let body = json!({ "devices": devices }).to_string();
            write_json_response(&mut stream, 200, "OK", &body, head_only).await;
        }
        ("/api/devices/revoke", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body.get("deviceId").and_then(Value::as_str).unwrap_or("");
            let (ok, kicked_sessions, devices, snap) = {
                let mut st = lock_unpoisoned(&shared.state);
                let ok = st.registry.revoke_device(device_id);
                let kicked_sessions = if ok {
                    shared.disconnect_device_sessions_locked(&mut st, device_id, None)
                } else {
                    Vec::new()
                };
                let snap = if ok {
                    st.registry.snapshot_for_save()
                } else {
                    None
                };
                (ok, kicked_sessions, st.registry.list_devices(), snap)
            };
            if let Some(s) = snap {
                let _ = tokio::task::spawn_blocking(move || s.write()).await;
            }
            for sid in kicked_sessions {
                shared.input.release_session(sid);
            }
            if let Some(dsu) = &shared.dsu {
                dsu.reset_all();
            }
            let resp = json!({ "ok": ok, "devices": devices }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, false).await;
        }
        ("/api/devices/remove", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body.get("deviceId").and_then(Value::as_str).unwrap_or("");
            let (ok, kicked_sessions, devices, snap) = {
                let mut st = lock_unpoisoned(&shared.state);
                let ok = st.registry.remove_device(device_id);
                let kicked_sessions = if ok {
                    shared.disconnect_device_sessions_locked(&mut st, device_id, None)
                } else {
                    Vec::new()
                };
                let snap = if ok {
                    st.registry.snapshot_for_save()
                } else {
                    None
                };
                (ok, kicked_sessions, st.registry.list_devices(), snap)
            };
            if let Some(s) = snap {
                let _ = tokio::task::spawn_blocking(move || s.write()).await;
            }
            for sid in kicked_sessions {
                shared.input.release_session(sid);
            }
            if let Some(dsu) = &shared.dsu {
                dsu.reset_all();
            }
            let resp = json!({ "ok": ok, "devices": devices }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, false).await;
        }
        ("/api/devices/rename", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body.get("deviceId").and_then(Value::as_str).unwrap_or("");
            let name = body.get("name").and_then(Value::as_str).unwrap_or("");
            let dev = lock_unpoisoned(&shared.state)
                .registry
                .rename_device(device_id, name);
            let resp = json!({ "ok": dev.is_some(), "device": dev }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, false).await;
        }
        ("/api/pair/pending", "GET") | ("/api/pair/pending", "HEAD") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, true).await
            {
                return;
            }
            let pending = shared.list_pending_pairs();
            let resp = json!({ "pending": pending }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, head_only).await;
        }
        ("/api/pair/approve", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body.get("deviceId").and_then(Value::as_str).unwrap_or("");
            let verify_code = body
                .get("verifyCode")
                .and_then(Value::as_str)
                .map(str::trim)
                .filter(|s| !s.is_empty());
            if verify_code.is_none() {
                write_json_response(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"verifyCode is required"}"#,
                    false,
                )
                .await;
                return;
            }
            let ok = shared.approve_pair_verified(device_id, verify_code).await;
            let pending = shared.list_pending_pairs();
            let resp = json!({ "ok": ok, "pending": pending }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, false).await;
        }
        ("/api/pair/reject", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body.get("deviceId").and_then(Value::as_str).unwrap_or("");
            let block = body.get("block").and_then(Value::as_bool).unwrap_or(false);
            let ok = shared.reject_pair(device_id, block).await;
            let pending = shared.list_pending_pairs();
            let resp = json!({ "ok": ok, "pending": pending }).to_string();
            write_json_response(&mut stream, 200, "OK", &resp, false).await;
        }
        ("/api/pair/ticket", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let device_id = body
                .get("deviceId")
                .and_then(Value::as_str)
                .map(str::to_string);
            let name = body.get("name").and_then(Value::as_str).map(str::to_string);
            match shared.mint_pair_ticket(device_id, name, None) {
                Ok((ticket, expires_in_sec)) => {
                    let resp = json!({
                        "ok": true,
                        "ticket": ticket,
                        "expiresInSec": expires_in_sec,
                        "httpsPort": shared.ports.https,
                    })
                    .to_string();
                    write_json_response(&mut stream, 200, "OK", &resp, false).await;
                }
                Err(err_msg) => {
                    let resp = json!({ "ok": false, "error": err_msg }).to_string();
                    write_json_response(&mut stream, 400, "Bad Request", &resp, false).await;
                }
            }
        }
        ("/api/telemetry", "GET") | ("/api/telemetry", "HEAD") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, true).await
            {
                return;
            }
            let input = Arc::clone(&shared.input);
            match tokio::task::spawn_blocking(move || input.request_telemetry()).await {
                Ok(snap) => match serde_json::to_string(&snap) {
                    Ok(body) => {
                        write_json_response(&mut stream, 200, "OK", &body, head_only).await;
                    }
                    Err(_) => {
                        write_json_response(
                            &mut stream,
                            500,
                            "Internal Server Error",
                            r#"{"ok":false}"#,
                            head_only,
                        )
                        .await;
                    }
                },
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        head_only,
                    )
                    .await;
                }
            }
        }
        ("/api/input/release", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            shared.input.release_all();
            if let Some(dsu) = &shared.dsu {
                dsu.reset_all();
            }
            write_json_response(&mut stream, 200, "OK", r#"{"ok":true}"#, false).await;
        }
        ("/api/system/open-network-settings", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            if !shared.dry_run {
                crate::tray::open_wifi_settings();
            }
            write_json_response(&mut stream, 200, "OK", r#"{"ok":true}"#, false).await;
        }
        ("/api/update/status", "GET") | ("/api/update/status", "HEAD") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, true).await
            {
                return;
            }
            let status = shared.updater.status_snapshot();
            match serde_json::to_string(&status) {
                Ok(body) => {
                    write_json_response(&mut stream, 200, "OK", &body, head_only).await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        head_only,
                    )
                    .await;
                }
            }
        }
        ("/api/update/config", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            let Some(body) = parse_json_request_body(&mut stream, &req.headers, req.trailing).await
            else {
                return;
            };
            let Some(mode) = body
                .get("mode")
                .and_then(Value::as_str)
                .and_then(crate::updater::UpdateMode::parse)
            else {
                write_json_response(
                    &mut stream,
                    400,
                    "Bad Request",
                    r#"{"ok":false,"error":"Invalid update mode"}"#,
                    false,
                )
                .await;
                return;
            };
            match shared.updater.set_mode(mode) {
                Ok(status) => match serde_json::to_string(&status) {
                    Ok(resp) => {
                        write_json_response(&mut stream, 200, "OK", &resp, false).await;
                    }
                    Err(_) => {
                        write_json_response(
                            &mut stream,
                            500,
                            "Internal Server Error",
                            r#"{"ok":false}"#,
                            false,
                        )
                        .await;
                    }
                },
                Err(err) => {
                    let resp = json!({ "ok": false, "error": err }).to_string();
                    write_json_response(&mut stream, 500, "Internal Server Error", &resp, false)
                        .await;
                }
            }
        }
        ("/api/update/check", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            if parse_json_request_body(&mut stream, &req.headers, req.trailing)
                .await
                .is_none()
            {
                return;
            }
            let result = shared.updater.trigger_check();
            let (code, reason) = if result.started {
                (202, "Accepted")
            } else {
                (200, "OK")
            };
            match serde_json::to_string(&result.status) {
                Ok(resp) => {
                    write_json_response(&mut stream, code, reason, &resp, false).await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        false,
                    )
                    .await;
                }
            }
        }
        ("/api/update/open", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            if parse_json_request_body(&mut stream, &req.headers, req.trailing)
                .await
                .is_none()
            {
                return;
            }
            let result = shared.updater.trigger_open();
            let (code, reason) = if result.started {
                (202, "Accepted")
            } else {
                (200, "OK")
            };
            match serde_json::to_string(&result.status) {
                Ok(resp) => {
                    write_json_response(&mut stream, code, reason, &resp, false).await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        false,
                    )
                    .await;
                }
            }
        }
        ("/api/update/cancel", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            if parse_json_request_body(&mut stream, &req.headers, req.trailing)
                .await
                .is_none()
            {
                return;
            }
            let status = shared.updater.trigger_cancel();
            match serde_json::to_string(&status) {
                Ok(resp) => {
                    write_json_response(&mut stream, 200, "OK", &resp, false).await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        false,
                    )
                    .await;
                }
            }
        }
        ("/api/update/install", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            if parse_json_request_body(&mut stream, &req.headers, req.trailing)
                .await
                .is_none()
            {
                return;
            }
            let result = shared.updater.trigger_install();
            let reason = match result.http_status {
                202 => "Accepted",
                409 => "Conflict",
                _ => "OK",
            };
            match serde_json::to_string(&result.status) {
                Ok(resp) => {
                    write_json_response(&mut stream, result.http_status, reason, &resp, false)
                        .await;
                }
                Err(_) => {
                    write_json_response(
                        &mut stream,
                        500,
                        "Internal Server Error",
                        r#"{"ok":false}"#,
                        false,
                    )
                    .await;
                }
            }
        }
        ("/api/shutdown", "POST") => {
            if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, true, true).await
            {
                return;
            }
            shared.request_shutdown();
            write_json_response(&mut stream, 200, "OK", r#"{"ok":true}"#, false).await;
        }
        _ => {
            if is_path_traversal(&pathname) {
                write_http_response(
                    &mut stream,
                    403,
                    "Forbidden",
                    "text/plain; charset=utf-8",
                    "no-store",
                    b"Forbidden",
                    head_only,
                )
                .await;
                return;
            }
            if matches!(pathname.as_str(), "/desktop" | "/desktop.html") {
                if !guard_local_admin(&shared, &mut stream, &req.headers, &remote_ip, false, false)
                    .await
                {
                    return;
                }
                let html = String::from_utf8_lossy(ASSET_DESKTOP_HTML)
                    .replace(ADMIN_TOKEN_PLACEHOLDER, &shared.admin_token);
                let set_cookie = format!(
                    "{ADMIN_COOKIE_NAME}={}; HttpOnly; SameSite=Strict; Path=/",
                    shared.admin_token
                );
                let extra_headers = [
                    ("Content-Security-Policy", CSP_DESKTOP_HEADER),
                    ("Set-Cookie", set_cookie.as_str()),
                ];
                write_http_response_with_headers(
                    &mut stream,
                    200,
                    "OK",
                    "text/html; charset=utf-8",
                    "no-store",
                    &extra_headers,
                    html.as_bytes(),
                    head_only,
                )
                .await;
                return;
            }
            let asset = match pathname.as_str() {
                "/" | "/index.html" => Some((ASSET_INDEX_HTML, "text/html; charset=utf-8")),
                "/desktop.css" => Some((ASSET_DESKTOP_CSS, "text/css; charset=utf-8")),
                "/desktop.js" => Some((ASSET_DESKTOP_JS, "application/javascript; charset=utf-8")),
                "/app.js" => Some((ASSET_APP_JS, "application/javascript; charset=utf-8")),
                "/style.css" => Some((ASSET_STYLE_CSS, "text/css; charset=utf-8")),
                "/manifest.json" => Some((
                    ASSET_MANIFEST_JSON,
                    "application/manifest+json; charset=utf-8",
                )),
                "/desktop-manifest.json" => Some((
                    ASSET_DESKTOP_MANIFEST_JSON,
                    "application/manifest+json; charset=utf-8",
                )),
                "/icon.svg" => Some((ASSET_ICON_SVG, "image/svg+xml; charset=utf-8")),
                "/icon-192.png" => Some((ASSET_ICON_192_PNG, "image/png")),
                "/icon-512.png" => Some((ASSET_ICON_512_PNG, "image/png")),
                "/favicon.ico" => Some((ASSET_FAVICON_ICO, "image/x-icon")),
                "/sw.js" => Some((ASSET_SW_JS, "application/javascript; charset=utf-8")),
                "/fonts/hanken-grotesk-300.woff2" => Some((ASSET_FONT_HANKEN_300, "font/woff2")),
                "/fonts/hanken-grotesk-400.woff2" => Some((ASSET_FONT_HANKEN_400, "font/woff2")),
                "/fonts/hanken-grotesk-500.woff2" => Some((ASSET_FONT_HANKEN_500, "font/woff2")),
                "/fonts/hanken-grotesk-600.woff2" => Some((ASSET_FONT_HANKEN_600, "font/woff2")),
                "/fonts/red-hat-mono-400.woff2" => Some((ASSET_FONT_MONO_400, "font/woff2")),
                "/fonts/red-hat-mono-500.woff2" => Some((ASSET_FONT_MONO_500, "font/woff2")),
                _ => None,
            };
            match asset {
                Some((bytes, content_type)) => {
                    let cache_control = if pathname.starts_with("/fonts/") {
                        "public, max-age=31536000, immutable"
                    } else if matches!(
                        pathname.as_str(),
                        "/" | "/index.html" | "/desktop.css" | "/desktop.js" | "/sw.js" | "/cert"
                    ) {
                        "no-store"
                    } else {
                        "no-cache"
                    };
                    write_http_response_with_headers(
                        &mut stream,
                        200,
                        "OK",
                        content_type,
                        cache_control,
                        &[],
                        bytes,
                        head_only,
                    )
                    .await;
                }
                None => {
                    write_http_response(
                        &mut stream,
                        404,
                        "Not Found",
                        "text/plain; charset=utf-8",
                        "no-store",
                        b"Not Found",
                        head_only,
                    )
                    .await;
                }
            }
        }
    }
}

async fn parse_json_request_body<S>(
    stream: &mut S,
    headers: &HashMap<String, String>,
    trailing: Vec<u8>,
) -> Option<Value>
where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin,
{
    let raw = match read_http_body(stream, headers, trailing).await {
        Ok(b) => b,
        Err(()) => {
            write_json_response(stream, 400, "Bad Request", r#"{"ok":false}"#, false).await;
            return None;
        }
    };
    let text = match std::str::from_utf8(&raw) {
        Ok(s) => s.trim(),
        Err(_) => {
            write_json_response(stream, 400, "Bad Request", r#"{"ok":false}"#, false).await;
            return None;
        }
    };
    if text.is_empty() {
        return Some(Value::Object(serde_json::Map::new()));
    }
    match serde_json::from_str::<Value>(text) {
        Ok(val) if val.is_object() => Some(val),
        _ => {
            write_json_response(stream, 400, "Bad Request", r#"{"ok":false}"#, false).await;
            None
        }
    }
}

async fn guard_local_admin<S>(
    shared: &SharedServer,
    stream: &mut S,
    headers: &HashMap<String, String>,
    remote_ip: &str,
    require_json_post: bool,
    require_admin_token: bool,
) -> bool
where
    S: tokio::io::AsyncWrite + Unpin,
{
    if !is_loopback_address(remote_ip) {
        write_json_response(
            stream,
            403,
            "Forbidden",
            r#"{"ok":false,"error":"Local desktop access only"}"#,
            false,
        )
        .await;
        return false;
    }
    let guard_res = shared.guard_admin_origin_and_host(headers);
    if let Err((code, reason, body)) = guard_res {
        write_json_response(stream, code, reason, body, false).await;
        return false;
    }
    if require_admin_token && !shared.verify_admin_token(headers) {
        write_json_response(
            stream,
            403,
            "Forbidden",
            r#"{"ok":false,"error":"Invalid or missing admin token"}"#,
            false,
        )
        .await;
        return false;
    }
    if require_json_post {
        let ct = headers
            .get("content-type")
            .map(|s| s.to_ascii_lowercase())
            .unwrap_or_default();
        let media_type = ct.split(';').next().unwrap_or("").trim();
        if media_type != "application/json" {
            write_json_response(
                stream,
                415,
                "Unsupported Media Type",
                r#"{"ok":false,"error":"Content-Type must be application/json"}"#,
                false,
            )
            .await;
            return false;
        }
    }
    true
}

fn is_allowed_lan_host_header(
    raw: &str,
    net_info: &NetworkInfo,
    web_port: u16,
    https_port: Option<u16>,
) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.contains('@') || trimmed.chars().any(char::is_whitespace) {
        return false;
    }
    let (host, port_opt) = if let Some(after_open) = trimmed.strip_prefix('[') {
        let Some((addr, tail)) = after_open.split_once(']') else {
            return false;
        };
        let p = if let Some(ps) = tail.strip_prefix(':') {
            if ps.is_empty() || !ps.bytes().all(|b| b.is_ascii_digit()) {
                return false;
            }
            ps.parse::<u16>().ok()
        } else if !tail.is_empty() {
            return false;
        } else {
            None
        };
        (format!("[{}]", addr.to_ascii_lowercase()), p)
    } else if let Some((h, ps)) = trimmed.split_once(':') {
        if h.is_empty() || ps.is_empty() || !ps.bytes().all(|b| b.is_ascii_digit()) {
            return false;
        }
        (h.to_ascii_lowercase(), ps.parse::<u16>().ok())
    } else {
        (trimmed.to_ascii_lowercase(), None)
    };
    if let Some(p) = port_opt
        && p != web_port
        && https_port != Some(p)
    {
        return false;
    }
    net_info
        .lan_ips
        .iter()
        .any(|ip| ip.eq_ignore_ascii_case(&host))
        || net_info
            .tailscale_ips
            .iter()
            .any(|ip| ip.eq_ignore_ascii_case(&host))
}

fn is_loopback_host_header(raw: &str) -> bool {
    let trimmed = raw.trim();
    if trimmed.is_empty() || trimmed.contains('@') || trimmed.chars().any(char::is_whitespace) {
        return false;
    }
    let host_only = if let Some(after_open) = trimmed.strip_prefix('[') {
        let Some((addr, tail)) = after_open.split_once(']') else {
            return false;
        };
        if let Some(port) = tail.strip_prefix(':') {
            if port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) {
                return false;
            }
        } else if !tail.is_empty() {
            return false;
        }
        format!("[{}]", addr.to_ascii_lowercase())
    } else if let Some((host, port)) = trimmed.split_once(':') {
        if host.is_empty() || port.is_empty() || !port.bytes().all(|b| b.is_ascii_digit()) {
            return false;
        }
        host.to_ascii_lowercase()
    } else {
        trimmed.to_ascii_lowercase()
    };
    matches!(host_only.as_str(), "localhost" | "127.0.0.1" | "[::1]")
}

fn is_allowed_origin_with_ports(
    origin_header: Option<&str>,
    loopback_only: bool,
    net_info: &NetworkInfo,
    web_port: u16,
    https_port: Option<u16>,
) -> bool {
    let Some(raw) = origin_header.map(str::trim).filter(|s| !s.is_empty()) else {
        return true;
    };
    let Some((scheme, host, port_opt)) = extract_origin_parts(raw) else {
        return false;
    };
    let port_ok = match scheme.as_str() {
        "http" => port_opt.unwrap_or(80) == web_port,
        "https" => https_port.is_some_and(|hp| port_opt.unwrap_or(443) == hp),
        _ => false,
    };
    if !port_ok {
        return false;
    }
    if matches!(host.as_str(), "localhost" | "127.0.0.1" | "[::1]" | "::1") {
        return true;
    }
    if loopback_only {
        return false;
    }
    net_info
        .lan_ips
        .iter()
        .any(|ip| ip.eq_ignore_ascii_case(&host))
        || net_info
            .tailscale_ips
            .iter()
            .any(|ip| ip.eq_ignore_ascii_case(&host))
}

fn extract_origin_parts(origin: &str) -> Option<(String, String, Option<u16>)> {
    let (scheme, rest) = origin.split_once("://")?;
    let scheme_lower = scheme.to_ascii_lowercase();
    if scheme_lower != "http" && scheme_lower != "https" {
        return None;
    }
    let authority = rest.split(['/', '?', '#']).next()?;
    if authority.is_empty() || authority.contains('@') || authority.chars().any(char::is_whitespace)
    {
        return None;
    }
    if let Some(after_open) = authority.strip_prefix('[') {
        let (addr, tail) = after_open.split_once(']')?;
        if addr.is_empty() {
            return None;
        }
        let port = if let Some(p_str) = tail.strip_prefix(':') {
            if p_str.is_empty() || !p_str.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            Some(p_str.parse::<u16>().ok()?)
        } else if !tail.is_empty() {
            return None;
        } else {
            None
        };
        return Some((
            scheme_lower,
            format!("[{}]", addr.to_ascii_lowercase()),
            port,
        ));
    }
    match authority.split_once(':') {
        Some((host, p_str)) => {
            if host.is_empty() || p_str.is_empty() || !p_str.bytes().all(|b| b.is_ascii_digit()) {
                return None;
            }
            Some((
                scheme_lower,
                host.to_ascii_lowercase(),
                Some(p_str.parse::<u16>().ok()?),
            ))
        }
        None => Some((scheme_lower, authority.to_ascii_lowercase(), None)),
    }
}

fn extract_and_decode_path(target: &str) -> Option<String> {
    let raw_path = if let Some(after_scheme) = target
        .strip_prefix("http://")
        .or_else(|| target.strip_prefix("https://"))
    {
        match after_scheme.find('/') {
            Some(idx) => &after_scheme[idx..],
            None => "/",
        }
    } else if target.starts_with('/') {
        target
    } else {
        return None;
    };

    let without_query = raw_path.split(['?', '#']).next().unwrap_or("/");
    let decoded = percent_decode_strict(without_query)?;
    if decoded.contains('\0') {
        return None;
    }
    Some(decoded)
}

fn extract_query_param(target: &str, key: &str) -> Option<String> {
    let query = target.split_once('?')?.1.split('#').next().unwrap_or("");
    for pair in query.split('&') {
        let Some((k, v)) = pair.split_once('=') else {
            continue;
        };
        if k == key {
            return percent_decode_strict(v).map(|s| s.trim().to_ascii_lowercase());
        }
    }
    None
}

fn percent_decode_strict(input: &str) -> Option<String> {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%' {
            if i + 2 >= bytes.len() {
                return None;
            }
            let hi = hex_nibble(bytes[i + 1])?;
            let lo = hex_nibble(bytes[i + 2])?;
            out.push((hi << 4) | lo);
            i += 3;
        } else {
            out.push(bytes[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

fn html_escape(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    for ch in input.chars() {
        match ch {
            '&' => out.push_str("&amp;"),
            '<' => out.push_str("&lt;"),
            '>' => out.push_str("&gt;"),
            '"' => out.push_str("&quot;"),
            '\'' => out.push_str("&#39;"),
            _ => out.push(ch),
        }
    }
    out
}

fn render_cert_setup_page(shared: &SharedServer, net_info: &NetworkInfo) -> String {
    let host_name = html_escape(&shared.host_name);
    let host = if net_info.primary_ip.is_empty() {
        "127.0.0.1"
    } else {
        net_info.primary_ip.as_str()
    };
    let https_port = shared.ports.https;
    let ca_fp = shared.ca_fingerprint();
    let https_enabled = https_port.is_some() && ca_fp.is_some();
    let https_url = https_port
        .map(|p| format!("https://{host}:{p}/"))
        .unwrap_or_else(|| format!("http://{host}:{}/", shared.ports.web));
    let http_url = format!("http://{host}:{}/", shared.ports.web);
    let fp_block = if let Some(fp) = ca_fp {
        let escaped_fp = html_escape(&fp);
        format!(
            r#"<div class="fp-box">
  <div class="fp-label">CA SHA-256 FINGERPRINT (VERIFY ON PHONE)</div>
  <code class="fp-val">{escaped_fp}</code>
</div>"#
        )
    } else {
        String::from(
            r#"<div class="fp-box warn">
  <div class="fp-label">LOCAL HTTPS IS DISABLED</div>
  <div class="fp-note">Start FlipPad Companion without <code>--no-https</code> to generate the local CA certificate and enable mobile motion sensors.</div>
</div>"#,
        )
    };
    let dl_button = if https_enabled {
        r#"<a class="btn primary" href="/flippad-ca.crt" download="FlipPad-CA.crt">Download FlipPad CA (.crt)</a>"#.to_string()
    } else {
        String::from(r#"<span class="btn disabled">CA Certificate Unavailable</span>"#)
    };
    let open_label = if https_enabled {
        "Open HTTPS Controller"
    } else {
        "Open HTTP Controller"
    };
    let chrome_origin = html_escape(http_url.trim_end_matches('/'));

    format!(
        r#"<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1">
<title>FlipPad Local HTTPS Setup</title>
<style>
@font-face{{font-family:'Hanken Grotesk';font-weight:300;font-style:normal;font-display:swap;src:url('/fonts/hanken-grotesk-300.woff2') format('woff2')}}
@font-face{{font-family:'Hanken Grotesk';font-weight:400;font-style:normal;font-display:swap;src:url('/fonts/hanken-grotesk-400.woff2') format('woff2')}}
@font-face{{font-family:'Hanken Grotesk';font-weight:500;font-style:normal;font-display:swap;src:url('/fonts/hanken-grotesk-500.woff2') format('woff2')}}
@font-face{{font-family:'Hanken Grotesk';font-weight:600;font-style:normal;font-display:swap;src:url('/fonts/hanken-grotesk-600.woff2') format('woff2')}}
@font-face{{font-family:'Red Hat Mono';font-weight:400;font-style:normal;font-display:swap;src:url('/fonts/red-hat-mono-400.woff2') format('woff2')}}
@font-face{{font-family:'Red Hat Mono';font-weight:500;font-style:normal;font-display:swap;src:url('/fonts/red-hat-mono-500.woff2') format('woff2')}}
:root{{--studio:#e8eae8;--chassis-top:#caccc7;--chassis-bot:#bfc1bc;--channel:#16181a;--ceramic:#f4f4f1;--ceramic-lo:#e9eae6;--oled:#101114;--oled-ink:#f2f2ee;--oled-micro:#9b9e9d;--ink:#161719;--label:#333538;--muted:#4e5154;--engraved:#434642;--amber-ink:#b83800;--amber-led:#ff5a1a;--rule:rgba(75,78,80,.28);--sans:'Hanken Grotesk',system-ui,-apple-system,sans-serif;--mono:'Red Hat Mono',ui-monospace,Consolas,monospace}}
*{{box-sizing:border-box}}
body{{margin:0;min-height:100vh;background:radial-gradient(circle at 18% 0%,#f2f3f1 0%,var(--studio) 56%,#dde0dd 100%);color:var(--ink);font:400 15px/1.55 var(--sans);padding:20px 14px 40px}}
.chassis{{max-width:650px;margin:0 auto;padding:8px;border-radius:16px;background:linear-gradient(180deg,var(--chassis-top) 0%,var(--chassis-bot) 100%);box-shadow:0 20px 44px -14px rgba(18,22,20,.24),0 4px 12px -2px rgba(18,22,20,.12),inset 0 1px 0 rgba(255,255,255,.58),inset 0 -1.5px 0 rgba(17,18,20,.24)}}
.stack{{background:var(--channel);border-radius:12px;padding:5px;display:flex;flex-direction:column;gap:5px}}
.oled{{background:linear-gradient(180deg,#17181c 0%,var(--oled) 30%,#0c0d10 100%);color:var(--oled-ink);border-radius:10px;padding:18px 20px;box-shadow:inset 0 2px 7px rgba(0,0,0,.78),inset 0 0 0 1px rgba(0,0,0,.88);display:flex;align-items:center;gap:14px}}
.badge{{width:42px;height:42px;flex-shrink:0;border-radius:9px;background:#1a1c20;border:1px solid rgba(242,242,238,.28);display:grid;place-items:center;font:500 13px/1 var(--mono);color:var(--oled-ink);position:relative}}
.badge::after{{content:'';position:absolute;top:5px;right:5px;width:5px;height:5px;border-radius:50%;background:var(--amber-led);box-shadow:0 0 6px rgba(255,90,26,.65)}}
h1{{margin:0;font:300 24px/1.15 var(--sans);letter-spacing:-.02em;text-transform:lowercase}}
.sub{{margin:4px 0 0;font:400 12px/1.35 var(--mono);color:var(--oled-micro)}}
.card{{background:linear-gradient(180deg,#f7f7f5 0%,var(--ceramic) 100%);border-radius:10px;padding:16px 18px;box-shadow:inset 0 1px 0 rgba(255,255,255,.85),inset 0 -1px 0 rgba(17,18,20,.12)}}
.card h2{{margin:0 0 10px;font:600 12px/1.2 var(--sans);letter-spacing:.08em;text-transform:uppercase;color:var(--amber-ink);border-bottom:1px solid var(--rule);padding-bottom:7px}}
.fp-box{{background:linear-gradient(180deg,#17181c 0%,var(--oled) 40%,#0c0d10 100%);border-radius:8px;padding:12px 14px;margin:14px 0;box-shadow:inset 0 2px 6px rgba(0,0,0,.72)}}
.fp-box.warn{{box-shadow:inset 0 2px 6px rgba(0,0,0,.72),inset 0 0 0 1px rgba(255,132,77,.48)}}
.fp-label{{font:500 11px/1.2 var(--mono);letter-spacing:.08em;color:#ff844d;margin-bottom:6px;text-transform:uppercase}}
.fp-val{{display:block;font:500 12.5px/1.45 var(--mono);word-break:break-all;color:var(--oled-ink)}}
.fp-note{{font:400 13px/1.45 var(--sans);color:#c5c7c4}}
.actions{{display:flex;flex-wrap:wrap;gap:10px;margin-top:12px}}
.btn{{display:inline-flex;align-items:center;justify-content:center;min-height:44px;padding:0 16px;border-radius:7px;text-decoration:none;font:600 13px/1 var(--sans);letter-spacing:.02em;border:1px solid rgba(17,18,20,.22);color:var(--ink);background:linear-gradient(180deg,#eceeeb 0%,#cfd2cd 100%);box-shadow:inset 0 1px 0 rgba(255,255,255,.78),0 2px 4px rgba(17,18,20,.1)}}
.btn:focus-visible{{outline:2px solid var(--amber-ink);outline-offset:2px}}
.btn.primary{{background:linear-gradient(180deg,#c94105 0%,var(--amber-ink) 100%);border-color:#8d2b00;color:#fff;box-shadow:inset 0 1px 0 rgba(255,255,255,.28),0 2px 5px rgba(17,18,20,.18)}}
.btn.disabled{{opacity:.5;cursor:not-allowed}}
ol{{margin:0;padding-left:20px}}
li{{margin:7px 0;color:var(--label);font-size:14px}}
code{{font:500 12px/1.3 var(--mono);background:var(--ceramic-lo);border-radius:4px;padding:1px 5px;color:var(--ink);word-break:break-all}}
.note{{font-size:13px;color:var(--muted);margin:12px 0 0}}
.back{{margin-top:10px;font-size:13px;color:var(--muted)}}
.back a{{color:var(--amber-ink);font-weight:600}}
.engraved{{margin:8px 6px 2px;text-align:right;font:500 11px/1 var(--mono);color:var(--engraved);letter-spacing:.06em;text-shadow:0 1px 0 rgba(255,255,255,.35)}}
</style>
</head>
<body>
<div class="chassis">
  <div class="stack">
    <div class="oled">
      <div class="badge">FP</div>
      <div>
        <h1>flippad local https</h1>
        <p class="sub">host: {host_name} &middot; unlocks gyro, tilt wheel, wake lock &amp; pwa</p>
      </div>
    </div>
    <div class="card">
      <p style="margin:0;font-size:14px;color:var(--label)">Mobile browsers block motion sensors on plain HTTP LAN addresses. Installing this PC's local FlipPad certificate unlocks HTTPS + WSS for this PC only.</p>
      {fp_block}
      <div class="actions">
        {dl_button}
        <a class="btn" href="{https_url}">{open_label}</a>
      </div>
      <p class="note">Before tapping Install/Trust, confirm this SHA-256 fingerprint matches the <strong>HTTPS CA Fingerprint</strong> shown in the FlipPad Control Window on your PC. Restricted to local/private networks only (<code>localhost</code>, <code>.local</code>, RFC1918 LAN, and Tailscale). Private CA key stays only on your PC.</p>
    </div>
    <div class="card">
      <h2>Android (Chrome)</h2>
      <ol>
        <li>Tap <strong>Download FlipPad CA (.crt)</strong> above.</li>
        <li>Open <strong>Settings &rarr; Security &amp; privacy &rarr; Encryption &amp; credentials &rarr; Install a certificate &rarr; CA certificate</strong>.</li>
        <li>Tap <strong>Install anyway</strong>, choose <code>FlipPad-CA.crt</code>, and confirm.</li>
        <li>Tap <strong>Open HTTPS Controller</strong> above. (Android may show a standard &ldquo;Network may be monitored&rdquo; notice for any user CA.)</li>
      </ol>
    </div>
    <div class="card">
      <h2>iPhone / iPad (Safari)</h2>
      <ol>
        <li>Tap <strong>Download FlipPad CA (.crt)</strong> and tap <strong>Allow</strong> to download the profile.</li>
        <li>Open <strong>Settings &rarr; General &rarr; VPN &amp; Device Management</strong> and install the FlipPad Local CA profile.</li>
        <li>Open <strong>Settings &rarr; General &rarr; About &rarr; Certificate Trust Settings</strong> and enable <strong>Full Trust</strong> for FlipPad Local CA.</li>
        <li>Open <strong>Settings &rarr; Safari &rarr; Motion &amp; Orientation Access</strong> and ensure it is enabled.</li>
        <li>Tap <strong>Open HTTPS Controller</strong> above.</li>
      </ol>
    </div>
    <div class="card">
      <h2>Optional Fallback (Android Chrome without CA)</h2>
      <p style="margin:0;font-size:14px;color:var(--label)">If you prefer not to install a certificate on Android Chrome, open <code>chrome://flags/#unsafely-treat-insecure-origin-as-secure</code>, add <code>{chrome_origin}</code>, set it to <strong>Enabled</strong>, and relaunch Chrome.</p>
      <p class="back">Or return to <a href="{http_url}">HTTP Controller ({chrome_origin})</a> (touchpad, keyboard &amp; gamepad buttons work without HTTPS).</p>
    </div>
  </div>
  <div class="engraved">flippad [v{SERVER_VERSION}]</div>
</div>
</body>
</html>
"#
    )
}

fn is_path_traversal(pathname: &str) -> bool {
    pathname.contains('\\') || pathname.split('/').any(|seg| seg == "..")
}

async fn handle_ws_connection<S>(
    shared: Arc<SharedServer>,
    mut stream: S,
    peer: SocketAddr,
    ws_key: &str,
    head: Vec<u8>,
) where
    S: tokio::io::AsyncRead + tokio::io::AsyncWrite + Unpin + Send + 'static,
{
    let client_id = shared.next_client_id.fetch_add(1, Ordering::Relaxed);
    let ip = peer.ip().to_string();
    let loopback = is_loopback_address(&ip);
    let now = now_ms();
    let ctx_arc = Arc::new(Mutex::new(ClientCtx {
        input_session_id: client_id,
        transport: Transport::Ws,
        remote: peer.to_string(),
        remote_ip: ip.clone(),
        authenticated: shared.pair_mode == "open",
        name: None,
        session: None,
        pending_session: None,
        pending_peer_pub: None,
        device_id: None,
        connected_at: now,
        last_seen: now,
        last_auth_at: 0,
    }));
    let (tx, mut rx) = mpsc::channel::<OutboundMsg>(MAX_OUTBOUND_QUEUE);
    let sink = ReplySink::Channel { tx };
    let kicked = Arc::new(AtomicBool::new(false));
    let kick_notify = Arc::new(Notify::new());

    let registered = {
        let mut st = lock_unpoisoned(&shared.state);
        let ip_count = if loopback {
            0
        } else {
            st.ws_clients
                .values()
                .filter(|c| lock_unpoisoned(&c.ctx).remote_ip == ip)
                .count()
        };
        if shared.closed.load(Ordering::Acquire)
            || st.ws_clients.len() >= MAX_WS_CLIENTS
            || (!loopback && ip_count >= MAX_WS_CLIENTS_PER_IP)
        {
            false
        } else {
            st.ws_clients.insert(
                client_id,
                ConnectedClient {
                    ctx: Arc::clone(&ctx_arc),
                    sink: sink.clone(),
                    kicked: Arc::clone(&kicked),
                    kick_notify: Arc::clone(&kick_notify),
                },
            );
            true
        }
    };
    if !registered {
        let _ = tokio::time::timeout(
            STREAM_WRITE_TIMEOUT,
            stream.write_all(b"HTTP/1.1 503 Service Unavailable\r\n\r\n"),
        )
        .await;
        let _ = stream.shutdown().await;
        return;
    }

    let accept = compute_ws_accept_key(ws_key);
    let handshake = format!(
        "HTTP/1.1 101 Switching Protocols\r\n\
         Upgrade: websocket\r\n\
         Connection: Upgrade\r\n\
         Sec-WebSocket-Accept: {accept}\r\n\r\n"
    );
    if tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(handshake.as_bytes()))
        .await
        .is_err()
    {
        lock_unpoisoned(&shared.state).ws_clients.remove(&client_id);
        shared.input.release_session(client_id);
        shared.release_if_no_stream_clients();
        return;
    }

    let mut decoder = WsDecoder::new_server(MAX_FRAME_SIZE);
    let mut should_close = false;

    if !head.is_empty() {
        should_close = !process_ws_chunk(
            &shared,
            &mut decoder,
            &head,
            &mut stream,
            &ctx_arc,
            client_id,
            &sink,
            &peer,
        )
        .await;
    }

    let mut heartbeat = tokio::time::interval(Duration::from_millis(WS_HEARTBEAT_INTERVAL_MS));
    heartbeat.set_missed_tick_behavior(tokio::time::MissedTickBehavior::Skip);
    heartbeat.tick().await;
    let mut read_buf = vec![0u8; 8192];
    if !should_close {
        loop {
            tokio::select! {
                biased;
                _ = wait_flag_notify(&shared.closed, &shared.close_notify) => break,
                _ = wait_flag_notify(&kicked, &kick_notify) => break,
                _ = heartbeat.tick() => {
                    let (idle_ms, is_auth, age_ms) = {
                        let ctx = lock_unpoisoned(&ctx_arc);
                        let now = now_ms();
                        (
                            now.saturating_sub(ctx.last_seen),
                            ctx.authenticated,
                            now.saturating_sub(ctx.connected_at),
                        )
                    };
                    if idle_ms > WS_IDLE_TIMEOUT_MS || (!is_auth && age_ms > WS_AUTH_TIMEOUT_MS) {
                        shared.input.release_session(client_id);
                        break;
                    }
                    let ping = encode_ws_frame(&[], 0x9);
                    if tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&ping)).await.is_err() {
                        break;
                    }
                }
                outbound = rx.recv() => {
                    match outbound {
                        Some(OutboundMsg::Json(val)) => {
                            let payload = val.to_string();
                            let frame = encode_ws_frame(payload.as_bytes(), 0x1);
                            if tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&frame)).await.is_err() {
                                break;
                            }
                        }
                        Some(OutboundMsg::Close) => {
                            let close_frame = encode_ws_frame(&[], 0x8);
                            let _ = tokio::time::timeout(
                                STREAM_WRITE_TIMEOUT,
                                stream.write_all(&close_frame),
                            )
                            .await;
                            break;
                        }
                        None => break,
                    }
                }
                read_res = stream.read(&mut read_buf) => {
                    let n = match read_res {
                        Ok(0) => break,
                        Ok(n) => n,
                        Err(_) => break,
                    };
                    lock_unpoisoned(&ctx_arc).last_seen = now_ms();
                    if !process_ws_chunk(
                        &shared,
                        &mut decoder,
                        &read_buf[..n],
                        &mut stream,
                        &ctx_arc,
                        client_id,
                        &sink,
                        &peer,
                    ).await {
                        break;
                    }
                }
            }
        }
    }

    let _ = stream.shutdown().await;
    lock_unpoisoned(&shared.state).ws_clients.remove(&client_id);
    shared.input.release_session(client_id);
    if let Some(dsu) = &shared.dsu {
        dsu.reset_all();
    }
    shared.release_if_no_stream_clients();
}

#[allow(clippy::too_many_arguments)]
async fn process_ws_chunk<S>(
    shared: &Arc<SharedServer>,
    decoder: &mut WsDecoder,
    chunk: &[u8],
    stream: &mut S,
    ctx_arc: &Arc<Mutex<ClientCtx>>,
    client_id: u64,
    sink: &ReplySink,
    peer: &SocketAddr,
) -> bool
where
    S: tokio::io::AsyncWrite + Unpin,
{
    let frames = match decoder.push(chunk) {
        Ok(f) => f,
        Err(err) => {
            shared.log(&format!("[ws] Frame guard ({peer}): {err}"));
            let close_frame = encode_ws_frame(&[], 0x8);
            let _ =
                tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&close_frame)).await;
            return false;
        }
    };
    for frame in frames {
        match frame.opcode {
            0x8 => {
                let close_frame = encode_ws_frame(&[], 0x8);
                let _ = tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&close_frame))
                    .await;
                return false;
            }
            0x9 => {
                let pong = encode_ws_frame(&frame.payload, 0xA);
                if tokio::time::timeout(STREAM_WRITE_TIMEOUT, stream.write_all(&pong))
                    .await
                    .is_err()
                {
                    return false;
                }
            }
            0x1 => {
                if let Ok(text) = std::str::from_utf8(&frame.payload)
                    && let Some(msg) = parse_message(text)
                {
                    shared
                        .handle_message(msg, ctx_arc, SessionKey::Ws(client_id), sink)
                        .await;
                }
            }
            _ => {}
        }
    }
    true
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn strict_int_helpers_reject_overflow_negative_and_fractional() {
        assert_eq!(strict_u32_field(&json!({ "v": 0 }), "v"), Some(0));
        assert_eq!(strict_u32_field(&json!({ "v": 31 }), "v"), Some(31));
        assert_eq!(strict_u32_field(&json!({ "v": 1.0 }), "v"), Some(1));
        assert_eq!(
            strict_u32_field(&json!({ "v": u32::MAX }), "v"),
            Some(u32::MAX)
        );
        assert_eq!(
            strict_u32_field(&json!({ "v": u64::from(u32::MAX) + 1 }), "v"),
            None
        );
        assert_eq!(strict_u32_field(&json!({ "v": 1e20 }), "v"), None);
        assert_eq!(strict_u32_field(&json!({ "v": -1 }), "v"), None);
        assert_eq!(strict_u32_field(&json!({ "v": 1.5 }), "v"), None);

        assert_eq!(
            strict_u64_field(&json!({ "v": u64::MAX }), "v"),
            Some(u64::MAX)
        );
        assert_eq!(strict_u64_field(&json!({ "v": 42.0 }), "v"), Some(42));
        assert_eq!(strict_u64_field(&json!({ "v": 1e20 }), "v"), None);
        assert_eq!(strict_u64_field(&json!({ "v": -5 }), "v"), None);
        assert_eq!(strict_u64_field(&json!({ "v": 2.25 }), "v"), None);
    }

    #[test]
    fn parse_adb_serials_and_query_params() {
        let sample = "List of devices attached\nabc12345\tdevice\noffline1\toffline\nunauth1\tunauthorized\n\n";
        let serials = parse_adb_ready_serials(sample);
        assert_eq!(serials.len(), 1);
        assert!(serials.contains("abc12345"));

        assert_eq!(
            extract_query_param("/api/qr?mode=web&t=123", "mode").as_deref(),
            Some("web")
        );
        assert_eq!(
            extract_query_param("/api/qr?mode=DOWNLOAD", "mode").as_deref(),
            Some("download")
        );
        assert_eq!(extract_query_param("/api/qr", "mode"), None);
    }

    #[test]
    fn parse_network_profile_matches_primary_ip_only() {
        let multi =
            r#"[{"cat":"Public","ips":["192.168.1.42"]},{"cat":"Private","ips":"100.64.0.12"}]"#;
        assert_eq!(
            parse_network_profile_for_ip(multi, "192.168.1.42").as_deref(),
            Some("public")
        );
        assert_eq!(
            parse_network_profile_for_ip(multi, "100.64.0.12").as_deref(),
            Some("private")
        );
        assert_eq!(parse_network_profile_for_ip(multi, "10.0.0.5"), None);

        let single = r#"{"cat":"DomainAuthenticated","ips":["10.0.0.5"]}"#;
        assert_eq!(
            parse_network_profile_for_ip(single, "10.0.0.5").as_deref(),
            Some("domain")
        );
        assert_eq!(parse_network_profile_for_ip("   ", "192.168.1.42"), None);
    }

    #[tokio::test]
    async fn read_http_request_and_body_enforce_overall_deadline()
    -> Result<(), Box<dyn std::error::Error>> {
        let listener = TcpListener::bind("127.0.0.1:0").await?;
        let addr = listener.local_addr()?;

        // Slow header trickle exceeding overall deadline.
        let trickle_hdr = tokio::spawn(async move {
            let Ok(mut client) = TcpStream::connect(addr).await else {
                return;
            };
            let _ = client.write_all(b"GET /api/info ").await;
            for _ in 0..8 {
                tokio::time::sleep(Duration::from_millis(30)).await;
                if client.write_all(b"X").await.is_err() {
                    return;
                }
            }
        });
        let (mut srv_stream, _) = listener.accept().await?;
        let res = read_http_request_with_timeout(&mut srv_stream, Duration::from_millis(120)).await;
        assert!(matches!(res, Err(HttpReadError::Io)));
        drop(srv_stream);
        let _ = trickle_hdr.await;

        // Slow body trickle exceeding overall deadline.
        let trickle_body = tokio::spawn(async move {
            let Ok(mut client) = TcpStream::connect(addr).await else {
                return;
            };
            for _ in 0..8 {
                tokio::time::sleep(Duration::from_millis(30)).await;
                if client.write_all(b"a").await.is_err() {
                    return;
                }
            }
        });
        let (mut srv_stream2, _) = listener.accept().await?;
        let mut headers = HashMap::new();
        headers.insert(String::from("content-length"), String::from("100"));
        let body_res = read_http_body_with_timeout(
            &mut srv_stream2,
            &headers,
            Vec::new(),
            Duration::from_millis(120),
        )
        .await;
        assert!(body_res.is_err());
        drop(srv_stream2);
        let _ = trickle_body.await;
        Ok(())
    }

    #[tokio::test]
    async fn pending_pairs_global_cap_does_not_evict_legitimate_peer()
    -> Result<(), Box<dyn std::error::Error>> {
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

        let udp = Arc::new(UdpSocket::bind("127.0.0.1:0").await?);
        let make_ctx = |ip: &str, port: u16| -> Arc<Mutex<ClientCtx>> {
            Arc::new(Mutex::new(ClientCtx {
                input_session_id: u64::from(port),
                transport: Transport::Udp,
                remote: format!("{ip}:{port}"),
                remote_ip: ip.to_string(),
                authenticated: false,
                name: None,
                session: None,
                pending_session: None,
                pending_peer_pub: None,
                device_id: None,
                connected_at: now_ms(),
                last_seen: now_ms(),
                last_auth_at: 0,
            }))
        };
        let sink = ReplySink::Udp {
            socket: Arc::clone(&udp),
            addr: "127.0.0.1:9".parse()?,
        };
        let net_info = srv.shared.current_net_info();

        // Legitimate peer queues first.
        let legit_ctx = make_ctx("192.168.1.50", 40000);
        let legit_reply = srv
            .shared
            .handle_hello(
                &json!({ "t": "hello", "name": "LegitPhone", "deviceId": "legit-peer" }),
                &legit_ctx,
                SessionKey::Udp("192.168.1.50:40000".parse()?),
                &sink,
                false,
                false,
                &net_info,
            )
            .reply;
        assert_eq!(legit_reply["t"], "pair_pending");

        // Attacker IPs fill the remaining MAX_PENDING_PAIRS - 1 slots.
        for i in 1..MAX_PENDING_PAIRS {
            let ip = format!("10.0.0.{i}");
            let ctx = make_ctx(&ip, 41000);
            let resp = srv
                .shared
                .handle_hello(
                    &json!({
                        "t": "hello",
                        "name": format!("Flood{i}"),
                        "deviceId": format!("flood-{i}"),
                    }),
                    &ctx,
                    SessionKey::Udp(format!("{ip}:41000").parse()?),
                    &sink,
                    false,
                    false,
                    &net_info,
                )
                .reply;
            assert_eq!(resp["t"], "pair_pending");
        }

        // Next request from a fresh IP MUST be refused, leaving legit-peer untouched.
        let extra_ctx = make_ctx("10.0.1.1", 42000);
        let overflow_resp = srv
            .shared
            .handle_hello(
                &json!({ "t": "hello", "name": "Extra", "deviceId": "flood-extra" }),
                &extra_ctx,
                SessionKey::Udp("10.0.1.1:42000".parse()?),
                &sink,
                false,
                false,
                &net_info,
            )
            .reply;
        assert_eq!(overflow_resp["t"], "error");
        assert_eq!(overflow_resp["code"], "RATE_LIMITED");

        // Cross-IP spoof using legit-peer's deviceId MUST NOT overwrite it.
        let spoof_ctx = make_ctx("10.0.1.2", 42001);
        let spoof_resp = srv
            .shared
            .handle_hello(
                &json!({ "t": "hello", "name": "Spoofer", "deviceId": "legit-peer" }),
                &spoof_ctx,
                SessionKey::Udp("10.0.1.2:42001".parse()?),
                &sink,
                false,
                false,
                &net_info,
            )
            .reply;
        assert_eq!(spoof_resp["t"], "error");
        assert_eq!(spoof_resp["code"], "RATE_LIMITED");

        let pending = srv.pending_pairs();
        assert_eq!(pending.len(), MAX_PENDING_PAIRS);
        assert!(
            pending
                .iter()
                .any(|p| p.device_id == "legit-peer" && p.ip == "192.168.1.50")
        );

        srv.close().await;
        Ok(())
    }

    async fn raw_http_call(
        port: u16,
        request: &str,
    ) -> Result<(u16, String), Box<dyn std::error::Error>> {
        let mut stream = TcpStream::connect(("127.0.0.1", port)).await?;
        stream.write_all(request.as_bytes()).await?;
        let mut resp = Vec::new();
        stream.read_to_end(&mut resp).await?;
        let text = String::from_utf8(resp)?;
        let status_line = text.lines().next().unwrap_or("");
        let code = status_line
            .split_whitespace()
            .nth(1)
            .and_then(|s| s.parse::<u16>().ok())
            .unwrap_or(0);
        let body = text
            .split_once("\r\n\r\n")
            .map(|(_, b)| b.to_string())
            .unwrap_or_default();
        Ok((code, body))
    }

    #[tokio::test]
    async fn update_api_enforces_local_admin_and_validates_mode()
    -> Result<(), Box<dyn std::error::Error>> {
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
            ..ServerConfig::default()
        })
        .await?;
        let web_port = srv.ports().web;
        let tok = srv.admin_token().to_string();

        // Missing admin token rejected with 403.
        let (code, _) = raw_http_call(
            web_port,
            &format!("GET /api/update/status HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\n\r\n"),
        )
        .await?;
        assert_eq!(code, 403);

        // Default status on loopback with admin token.
        let (code, body) = raw_http_call(
            web_port,
            &format!(
                "GET /api/update/status HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(code, 200);
        let status: Value = serde_json::from_str(&body)?;
        assert_eq!(status["currentVersion"], SERVER_VERSION);
        assert_eq!(status["mode"], "notify");
        assert_eq!(status["state"], "idle");
        assert_eq!(status["cancelled"], false);
        assert!(status["countdownSec"].is_null());

        // Cross-site GET rejected.
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "GET /api/update/status HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nSec-Fetch-Site: cross-site\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(code, 403);

        // Cross-site POST /api/update/config rejected.
        let payload = r#"{"mode":"manual"}"#;
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/config HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nOrigin: https://evil.example\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{payload}",
                payload.len()
            ),
        )
        .await?;
        assert_eq!(code, 403);

        // Non-JSON content-type rejected.
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/config HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: text/plain\r\nContent-Length: {}\r\n\r\n{payload}",
                payload.len()
            ),
        )
        .await?;
        assert_eq!(code, 415);

        // Invalid mode rejected with 400.
        let bad = r#"{"mode":"bogus"}"#;
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/config HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{bad}",
                bad.len()
            ),
        )
        .await?;
        assert_eq!(code, 400);

        // Valid loopback JSON accepted.
        let (code, body) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/config HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: application/json\r\nContent-Length: {}\r\n\r\n{payload}",
                payload.len()
            ),
        )
        .await?;
        assert_eq!(code, 200);
        let updated: Value = serde_json::from_str(&body)?;
        assert_eq!(updated["mode"], "manual");

        // Valid loopback POST /api/update/open in manual mode -> no-op 200.
        let (code, body) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/open HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{{}}"
            ),
        )
        .await?;
        assert_eq!(code, 200);
        let open_resp: Value = serde_json::from_str(&body)?;
        assert_eq!(open_resp["state"], "idle");

        // Cross-site POST /api/update/cancel rejected.
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/cancel HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nSec-Fetch-Site: cross-site\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{{}}"
            ),
        )
        .await?;
        assert_eq!(code, 403);

        // Valid loopback POST /api/update/cancel sets cancelled: true.
        let (code, body) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/cancel HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{{}}"
            ),
        )
        .await?;
        assert_eq!(code, 200);
        let cancel_resp: Value = serde_json::from_str(&body)?;
        assert_eq!(cancel_resp["cancelled"], true);

        // Install rejected in dry-run mode (never executes installer).
        let (code, body) = raw_http_call(
            web_port,
            &format!(
                "POST /api/update/install HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nX-FlipPad-Admin-Token: {tok}\r\nContent-Type: application/json\r\nContent-Length: 2\r\n\r\n{{}}"
            ),
        )
        .await?;
        assert_eq!(code, 409);
        let install_resp: Value = serde_json::from_str(&body)?;
        assert!(install_resp["error"].as_str().is_some());

        srv.close().await;
        Ok(())
    }

    #[test]
    fn motion_validation_and_dsu_cli_flags() -> Result<(), Box<dyn std::error::Error>> {
        assert!(parse_motion_sample(&json!({ "t": "motion", "ax": 0.0 })).is_none());
        assert!(
            parse_motion_sample(&json!({
                "t": "motion", "ax": "bad", "ay": 0, "az": 1, "gx": 0, "gy": 0, "gz": 0
            }))
            .is_none()
        );
        let clamped = parse_motion_sample(&json!({
            "t": "motion", "ts": 55_000, "ax": 99.0, "ay": -99.0, "az": 1.0,
            "gx": 9999.0, "gy": -9999.0, "gz": 12.5
        }))
        .ok_or("expected valid clamped motion sample")?;
        assert_eq!(clamped.ts_us, 55_000);
        assert_eq!(clamped.ax, 32.0);
        assert_eq!(clamped.ay, -32.0);
        assert_eq!(clamped.az, 1.0);
        assert_eq!(clamped.gx, 4000.0);
        assert_eq!(clamped.gy, -4000.0);
        assert_eq!(clamped.gz, 12.5);

        let default_cfg = ServerConfig::default();
        assert_eq!(default_cfg.dsu_port, None);
        let cli_default = parse_args(Vec::<String>::new())?;
        assert_eq!(cli_default.dsu_port, Some(DEFAULT_DSU_PORT));
        let cli_disabled = parse_args(["--no-dsu"])?;
        assert_eq!(cli_disabled.dsu_port, None);
        let cli_zero = parse_args(["--dsu-port", "0"])?;
        assert_eq!(cli_zero.dsu_port, None);
        let cli_custom = parse_args(["--dsu-port", "26761"])?;
        assert_eq!(cli_custom.dsu_port, Some(26_761));
        Ok(())
    }

    #[tokio::test]
    async fn permissions_policy_header_and_motion_dsu_forwarding()
    -> Result<(), Box<dyn std::error::Error>> {
        let mut srv = FlipPadServer::start(ServerConfig {
            host: String::from("127.0.0.1"),
            tcp_host: String::from("127.0.0.1"),
            port: 0,
            tcp_port: 0,
            web_port: 0,
            dsu_port: Some(0),
            pin: Some(String::from("1234")),
            dry_run: true,
            quiet: true,
            beacon: false,
            data_dir: None,
            ..ServerConfig::default()
        })
        .await?;
        let web_port = srv.ports().web;
        let udp_port = srv.ports().udp;
        let dsu_port = srv.dsu_port().ok_or("expected DSU server port")?;

        // Check Permissions-Policy header and absence of HSTS + /api/info DSU fields.
        let mut stream = TcpStream::connect(("127.0.0.1", web_port)).await?;
        stream
            .write_all(
                format!("GET /api/info HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\n\r\n").as_bytes(),
            )
            .await?;
        let mut raw_resp = Vec::new();
        stream.read_to_end(&mut raw_resp).await?;
        let resp_text = String::from_utf8(raw_resp)?;
        let (hdr, body) = resp_text
            .split_once("\r\n\r\n")
            .ok_or("missing HTTP header terminator")?;
        assert!(
            hdr.contains(
                "Permissions-Policy: accelerometer=(self), gyroscope=(self), magnetometer=(self)"
            ),
            "missing Permissions-Policy header in:\n{hdr}"
        );
        assert!(
            !hdr.to_ascii_lowercase()
                .contains("strict-transport-security"),
            "HSTS must not be emitted"
        );
        let info: Value = serde_json::from_str(body)?;
        assert_eq!(info["dsuEnabled"], true);
        assert_eq!(info["dsuPort"], dsu_port);

        // Unauthenticated motion packet must receive AUTH_REQUIRED.
        let client_udp = UdpSocket::bind("127.0.0.1:0").await?;
        let motion_pkt = serde_json::to_vec(&json!({
            "t": "motion", "ts": 1000, "ax": 0.1, "ay": 0.2, "az": 0.9,
            "gx": 1.0, "gy": 2.0, "gz": 3.0
        }))?;
        client_udp
            .send_to(&motion_pkt, ("127.0.0.1", udp_port))
            .await?;
        let mut rbuf = [0u8; 2048];
        let (n, _) =
            tokio::time::timeout(Duration::from_secs(1), client_udp.recv_from(&mut rbuf)).await??;
        let err_resp: Value = serde_json::from_slice(&rbuf[..n])?;
        assert_eq!(err_resp["code"], "AUTH_REQUIRED");

        // Authenticate and verify motion reaches a subscribed DSU client.
        let hello = serde_json::to_vec(&json!({ "t": "hello", "name": "Phone", "pin": "1234" }))?;
        client_udp.send_to(&hello, ("127.0.0.1", udp_port)).await?;
        let _ =
            tokio::time::timeout(Duration::from_secs(1), client_udp.recv_from(&mut rbuf)).await??;

        let dsu_client = UdpSocket::bind("127.0.0.1:0").await?;
        let mut reg = Vec::with_capacity(28);
        reg.extend_from_slice(b"DSUC");
        reg.extend_from_slice(&1001u16.to_le_bytes());
        reg.extend_from_slice(&12u16.to_le_bytes());
        reg.extend_from_slice(&0u32.to_le_bytes());
        reg.extend_from_slice(&1u32.to_le_bytes());
        reg.extend_from_slice(&0x0010_0002u32.to_le_bytes());
        reg.extend_from_slice(&[1, 0, 0, 0, 0, 0, 0, 0]);
        let reg_crc = crate::dsu::crc32_ieee(&reg);
        reg[8..12].copy_from_slice(&reg_crc.to_le_bytes());
        dsu_client.send_to(&reg, ("127.0.0.1", dsu_port)).await?;
        // Consume immediate registration snapshot.
        let (n, _) =
            tokio::time::timeout(Duration::from_secs(1), dsu_client.recv_from(&mut rbuf)).await??;
        assert_eq!(n, 100);

        // Send authenticated motion packet.
        client_udp
            .send_to(&motion_pkt, ("127.0.0.1", udp_port))
            .await?;
        let (n, _) =
            tokio::time::timeout(Duration::from_secs(1), dsu_client.recv_from(&mut rbuf)).await??;
        assert_eq!(n, 100);
        assert_eq!(
            f32::from_le_bytes([rbuf[76], rbuf[77], rbuf[78], rbuf[79]]),
            0.1
        );
        assert_eq!(
            f32::from_le_bytes([rbuf[96], rbuf[97], rbuf[98], rbuf[99]]),
            3.0
        );

        srv.close().await;
        Ok(())
    }

    #[tokio::test]
    async fn admin_endpoints_reject_dns_rebinding_host_and_cross_port_origin()
    -> Result<(), Box<dyn std::error::Error>> {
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
            ..ServerConfig::default()
        })
        .await?;
        let web_port = srv.ports().web;

        // DNS rebinding: evil.com resolving to 127.0.0.1 with same-origin Sec-Fetch-Site.
        for path in ["/api/qr", "/api/devices"] {
            let (code, _) = raw_http_call(
                web_port,
                &format!(
                    "GET {path} HTTP/1.1\r\nHost: evil.com:{web_port}\r\nSec-Fetch-Site: same-origin\r\n\r\n"
                ),
            )
            .await?;
            assert_eq!(code, 403, "expected 403 for DNS rebinding on {path}");
        }

        // Cross-port Origin rejected on admin endpoint and /ws.
        let (code, _) = raw_http_call(
            web_port,
            &format!(
                "GET /api/devices HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nOrigin: http://127.0.0.1:9999\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(code, 403);

        let (ws_cross_port, _) = raw_http_call(
            web_port,
            &format!(
                "GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nOrigin: http://127.0.0.1:9999\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(ws_cross_port, 403);

        let (ws_cross_site, _) = raw_http_call(
            web_port,
            &format!(
                "GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nSec-Fetch-Site: cross-site\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\nSec-WebSocket-Version: 13\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(ws_cross_site, 403);

        // Missing Sec-WebSocket-Version: 13 rejected with 400.
        let (ws_no_ver, _) = raw_http_call(
            web_port,
            &format!(
                "GET /ws HTTP/1.1\r\nHost: 127.0.0.1:{web_port}\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Key: dGhlIHNhbXBsZSBub25jZQ==\r\n\r\n"
            ),
        )
        .await?;
        assert_eq!(ws_no_ver, 400);

        srv.close().await;
        Ok(())
    }

    #[tokio::test]
    async fn active_pin_lockout_survives_spoofed_ip_flood() -> Result<(), Box<dyn std::error::Error>>
    {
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
        let udp = Arc::new(UdpSocket::bind("127.0.0.1:0").await?);
        let sink = ReplySink::Udp {
            socket: Arc::clone(&udp),
            addr: "127.0.0.1:9".parse()?,
        };
        let make_ctx = |ip: &str, id: u64| -> Arc<Mutex<ClientCtx>> {
            Arc::new(Mutex::new(ClientCtx {
                input_session_id: id,
                transport: Transport::Udp,
                remote: format!("{ip}:40000"),
                remote_ip: ip.to_string(),
                authenticated: false,
                name: None,
                session: None,
                pending_session: None,
                pending_peer_pub: None,
                device_id: None,
                connected_at: now_ms(),
                last_seen: now_ms(),
                last_auth_at: 0,
            }))
        };
        let net_info = srv.shared.current_net_info();

        let ctx_a = make_ctx("192.168.1.99", 1);
        for _ in 0..PIN_LOCKOUT_THRESHOLD {
            let _ = srv.shared.handle_hello(
                &json!({ "t": "hello", "name": "A", "pin": "0000" }),
                &ctx_a,
                SessionKey::Udp("192.168.1.99:40000".parse()?),
                &sink,
                false,
                false,
                &net_info,
            );
        }
        // Flood from 129 distinct spoofed IPs (5 attempts each would also lock).
        for i in 0..129u32 {
            let ip = format!("10.2.{}.{}", (i / 250) + 1, (i % 250) + 1);
            let ctx = make_ctx(&ip, u64::from(i) + 10);
            let _ = srv.shared.handle_hello(
                &json!({ "t": "hello", "name": "Flood", "pin": "0000" }),
                &ctx,
                SessionKey::Udp(format!("{ip}:40000").parse()?),
                &sink,
                false,
                false,
                &net_info,
            );
        }
        let locked = srv
            .shared
            .handle_hello(
                &json!({ "t": "hello", "name": "A", "pin": "4242" }),
                &ctx_a,
                SessionKey::Udp("192.168.1.99:40000".parse()?),
                &sink,
                false,
                false,
                &net_info,
            )
            .reply;
        assert_eq!(locked["t"], "error");
        assert_eq!(locked["code"], "RATE_LIMITED");

        srv.close().await;
        Ok(())
    }

    #[tokio::test]
    async fn silent_stream_idle_releases_held_inputs_and_close_shared_works_with_extra_arc()
    -> Result<(), Box<dyn std::error::Error>> {
        let srv = Arc::new(
            FlipPadServer::start(ServerConfig {
                host: String::from("127.0.0.1"),
                tcp_host: String::from("127.0.0.1"),
                port: 0,
                tcp_port: 0,
                web_port: 0,
                dsu_port: Some(0),
                dry_run: true,
                quiet: true,
                beacon: false,
                data_dir: None,
                ..ServerConfig::default()
            })
            .await?,
        );
        let input = srv.input();
        let sid = 9001u64;
        input.handle_mouse_for(sid, 0.0, 0.0, 0.0, 0.0, Some(1));
        assert!(input.has_held_inputs());
        {
            let ctx = Arc::new(Mutex::new(ClientCtx {
                input_session_id: sid,
                transport: Transport::Ws,
                remote: String::from("127.0.0.1:50000"),
                remote_ip: String::from("127.0.0.1"),
                authenticated: true,
                name: Some(String::from("Silent")),
                session: None,
                pending_session: None,
                pending_peer_pub: None,
                device_id: None,
                connected_at: now_ms().saturating_sub(STREAM_IDLE_RELEASE_MS + 1000),
                last_seen: now_ms().saturating_sub(STREAM_IDLE_RELEASE_MS + 1000),
                last_auth_at: now_ms().saturating_sub(STREAM_IDLE_RELEASE_MS + 1000),
            }));
            let (tx, _rx) = mpsc::channel(4);
            lock_unpoisoned(&srv.shared.state).ws_clients.insert(
                sid,
                ConnectedClient {
                    ctx,
                    sink: ReplySink::Channel { tx },
                    kicked: Arc::new(AtomicBool::new(false)),
                    kick_notify: Arc::new(Notify::new()),
                },
            );
        }
        let stale: Vec<u64> = {
            let st = lock_unpoisoned(&srv.shared.state);
            let now = now_ms();
            st.ws_clients
                .values()
                .filter_map(|c| {
                    let ctx = lock_unpoisoned(&c.ctx);
                    (now.saturating_sub(ctx.last_seen) > STREAM_IDLE_RELEASE_MS)
                        .then_some(ctx.input_session_id)
                })
                .collect()
        };
        for s in stale {
            input.release_session(s);
        }
        assert!(!input.has_held_inputs());

        // Hold an extra Arc clone while calling close_shared(); server must still close DSU & input.
        let _extra_arc = Arc::clone(&srv);
        srv.close_shared().await;
        assert!(srv.shared.closed.load(Ordering::Acquire));
        Ok(())
    }

    #[tokio::test]
    async fn http_body_rejects_dual_te_cl_and_signed_chunk_size()
    -> Result<(), Box<dyn std::error::Error>> {
        let mut h = HashMap::new();
        h.insert(String::from("transfer-encoding"), String::from("chunked"));
        h.insert(String::from("content-length"), String::from("4"));
        let mut cursor = std::io::Cursor::new(b"test".to_vec());
        assert!(read_http_body(&mut cursor, &h, Vec::new()).await.is_err());

        let mut h2 = HashMap::new();
        h2.insert(String::from("transfer-encoding"), String::from("chunked"));
        let mut cursor2 = std::io::Cursor::new(b"+4\r\ntest\r\n0\r\n\r\n".to_vec());
        assert!(read_http_body(&mut cursor2, &h2, Vec::new()).await.is_err());
        Ok(())
    }

    #[cfg(windows)]
    #[test]
    fn command_timeout_helper_kills_hanging_process() {
        let mut cmd = std::process::Command::new("ping");
        cmd.args(["-n", "10", "127.0.0.1"]);
        let start = Instant::now();
        let res = run_command_with_timeout(&mut cmd, Duration::from_millis(250));
        assert!(res.is_none());
        assert!(start.elapsed() < Duration::from_secs(3));
    }
}
