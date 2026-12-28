//! Hardened, zero-new-dependency in-app self-updater for `FlipPad.exe`.
//!
//! Security properties:
//! - Hardcoded GitHub API endpoint (`https://api.github.com/repos/saisasi2008/flippad/releases/latest`).
//! - Strict HTTPS-only allowlist for redirects and asset downloads (exact host match,
//!   no IP literals, no userinfo `@`, no non-443 ports, max 5 redirects with per-hop validation).
//! - Uses Windows SChannel (`schannel`) with full OS root store and hostname verification
//!   (never disables cert or hostname validation).
//! - Exact asset name selection (`FlipPad-Rust-Setup-x64.exe`, `SHA256SUMS.txt`), skipping
//!   draft and prerelease GitHub releases.
//! - Stream-hashes the downloaded installer and verifies SHA-256 in constant time (`subtle`),
//!   deleting the temp directory immediately on any mismatch or error, and re-verifies
//!   immediately before launch to prevent TOCTOU swaps.
//! - Stages updates in a freshly created `%TEMP%\flippad-update-<uuid>\` directory (never
//!   follows symlinks) and launches the installer directly without any shell interpreter.
//! - Auto-download/install only runs after the user explicitly opens the app
//!   (`POST /api/update/open`) or clicks Install Now (`POST /api/update/install`), with a
//!   cancellable 3-second pre-launch countdown in `auto` mode.
//! - Persists `<data_dir>/updater.json` atomically via temp file + rename; defaults to `"notify"`.

use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{self, BufReader, Read, Write as _};
use std::net::{IpAddr, SocketAddr, TcpStream, ToSocketAddrs as _};
use std::path::{Path, PathBuf};
use std::process::Command;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant, SystemTime};

use base64::Engine as _;
use base64::engine::general_purpose::STANDARD as BASE64_STD;
use p256::PublicKey;
use p256::ecdsa::signature::Verifier as _;
use p256::ecdsa::{DerSignature, VerifyingKey};
use p256::pkcs8::DecodePublicKey as _;
use serde::{Deserialize, Serialize};
use serde_json::Value;
use sha2::{Digest as _, Sha256};
use subtle::ConstantTimeEq as _;
use tokio::sync::Notify;
use tokio::task::JoinHandle;
use uuid::Uuid;

use crate::crypto::{
    atomic_write_json, current_epoch_ms, format_iso8601_utc_now, parse_iso8601_utc_ms,
};

pub const LATEST_RELEASE_API_URL: &str =
    "https://api.github.com/repos/saisasi2008/flippad/releases/latest";
pub const REPO_URL_PREFIX: &str = "https://github.com/saisasi2008/flippad/";
pub const INSTALLER_ASSET_NAME: &str = "FlipPad-Rust-Setup-x64.exe";
pub const CHECKSUMS_ASSET_NAME: &str = "SHA256SUMS.txt";
pub const CHECKSUMS_SIG_ASSET_NAME: &str = "SHA256SUMS.txt.sig";
pub const UPDATER_CONFIG_FILE: &str = "updater.json";

/// Pinned ECDSA P-256 (SPKI DER, base64) public key verifying `SHA256SUMS.txt.sig`.
/// Fingerprint: `E7:9C:5D:E7:D3:DF:0C:0B`. Private key lives strictly in GitHub Secrets
/// (`FLIPPAD_RELEASE_SIGNING_KEY_PEM`) and local offline backup — never in the repository.
pub const RELEASE_SIGNING_PUBKEY_SPKI_B64: &str = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBAGGjGI04VrXnaAR8xz7MwPqJ7v6MkEzMsF16sQXlz2C4TU1lhpF/njMn2R8ePq8KjghWYfgnun5CXginPrVmA==";

pub const MAX_API_BYTES: usize = 512 * 1024;
pub const MAX_CHECKSUMS_BYTES: usize = 64 * 1024;
pub const MAX_CHECKSUMS_SIG_BYTES: usize = 4 * 1024;
pub const MAX_INSTALLER_BYTES: usize = 64 * 1024 * 1024;
pub const MAX_REDIRECTS: usize = 5;
pub const MAX_RELEASE_NOTES_CHARS: usize = 1200;
pub const AUTO_COUNTDOWN_SECS: u8 = 3;

const ALLOWED_DOWNLOAD_HOSTS: &[&str] = &[
    "github.com",
    "objects.githubusercontent.com",
    "release-assets.githubusercontent.com",
    "github-releases.githubusercontent.com",
];
const API_HOST: &str = "api.github.com";

const HTTP_CONNECT_TIMEOUT: Duration = Duration::from_secs(15);
const HTTP_PER_ADDR_CONNECT_CAP: Duration = Duration::from_secs(3);
const HTTP_IO_TIMEOUT: Duration = Duration::from_secs(15);
const METADATA_OVERALL_TIMEOUT: Duration = Duration::from_secs(30);
const INSTALLER_OVERALL_TIMEOUT: Duration = Duration::from_secs(5 * 60);
const MAX_RESPONSE_HEADER_BYTES: usize = 32 * 1024;
const MAX_CHUNK_LINE_BYTES: usize = 4096;
const MAX_TRAILER_LINES: usize = 64;

const CHECK_INTERVAL: Duration = Duration::from_secs(12 * 60 * 60);
const OPEN_CHECK_COOLDOWN_MS: i64 = 5 * 60 * 1000;
const STALE_TEMP_MAX_AGE: Duration = Duration::from_secs(24 * 60 * 60);
const UPDATE_DIR_VERSION_FILE: &str = "flippad-version.txt";
const INSTALL_SHUTDOWN_DELAY: Duration = Duration::from_millis(350);
const UPDATE_DIR_PREFIX: &str = "flippad-update-";
const INSTALLER_ARGS: &[&str] = &["/SILENT", "/CLOSEAPPLICATIONS", "/NORESTART", "/RELAUNCH=1"];
const SHUTDOWN_TASK_TIMEOUT: Duration = Duration::from_secs(2);

/// Callback invoked when a check discovers an available or ready update.
pub type UpdateNotifyCallback = Arc<dyn Fn(String, String) + Send + Sync>;

/// Callback returning the number of active authenticated clients.
pub type ActiveClientsFn = Arc<dyn Fn() -> usize + Send + Sync>;

/// Callback requesting graceful server shutdown after launching the installer.
pub type RequestShutdownFn = Arc<dyn Fn() + Send + Sync>;

/// Per-operation cancellation token shared between async workers and blocking HTTP reads.
#[derive(Clone)]
struct CancelToken {
    flag: Arc<AtomicBool>,
    notify: Arc<Notify>,
}

impl CancelToken {
    fn new() -> Self {
        Self {
            flag: Arc::new(AtomicBool::new(false)),
            notify: Arc::new(Notify::new()),
        }
    }

    fn cancel(&self) {
        self.flag.store(true, Ordering::Release);
        self.notify.notify_waiters();
    }

    fn is_cancelled(&self) -> bool {
        self.flag.load(Ordering::Acquire)
    }
}

/// User-selectable update policy persisted in `<data_dir>/updater.json`.
#[derive(Debug, Default, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum UpdateMode {
    Auto,
    #[default]
    Notify,
    Manual,
}

impl UpdateMode {
    pub fn parse(raw: &str) -> Option<Self> {
        match raw.trim().to_ascii_lowercase().as_str() {
            "auto" => Some(Self::Auto),
            "notify" => Some(Self::Notify),
            "manual" => Some(Self::Manual),
            _ => None,
        }
    }

    pub fn as_str(self) -> &'static str {
        match self {
            Self::Auto => "auto",
            Self::Notify => "notify",
            Self::Manual => "manual",
        }
    }
}

/// Lifecycle state reported by `GET /api/update/status`.
#[derive(Debug, Default, Clone, Copy, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "snake_case")]
pub enum UpdateState {
    #[default]
    Idle,
    Checking,
    UpToDate,
    Available,
    Downloading,
    Verifying,
    Ready,
    Installing,
    Error,
}

impl UpdateState {
    pub fn as_str(self) -> &'static str {
        match self {
            Self::Idle => "idle",
            Self::Checking => "checking",
            Self::UpToDate => "up_to_date",
            Self::Available => "available",
            Self::Downloading => "downloading",
            Self::Verifying => "verifying",
            Self::Ready => "ready",
            Self::Installing => "installing",
            Self::Error => "error",
        }
    }

    pub fn is_busy(self) -> bool {
        matches!(
            self,
            Self::Checking | Self::Downloading | Self::Verifying | Self::Installing
        )
    }
}

/// JSON payload returned by all `/api/update/*` endpoints.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdateStatus {
    pub current_version: String,
    pub mode: UpdateMode,
    pub state: UpdateState,
    pub latest_version: Option<String>,
    pub release_url: Option<String>,
    pub release_notes: Option<String>,
    pub checked_at: Option<String>,
    pub download_bytes: u64,
    pub total_bytes: Option<u64>,
    pub error: Option<String>,
    pub auto_blocked_reason: Option<String>,
    pub cancelled: bool,
    pub countdown_sec: Option<u8>,
}

/// Strict `major.minor.patch` version (prerelease/build metadata rejected).
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord)]
pub struct SemVer {
    pub major: u64,
    pub minor: u64,
    pub patch: u64,
}

impl SemVer {
    pub fn to_version_string(self) -> String {
        format!("{}.{}.{}", self.major, self.minor, self.patch)
    }
}

/// Parsed HTTPS URL that passed strict host/port/userinfo/scheme validation.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ValidatedUrl {
    pub host: String,
    pub port: u16,
    pub target: String,
}

/// Persisted `<data_dir>/updater.json` shape.
#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
#[serde(rename_all = "camelCase")]
pub struct UpdaterConfigFile {
    #[serde(default)]
    pub mode: UpdateMode,
    #[serde(default)]
    pub last_checked_at: Option<String>,
}

impl Default for UpdaterConfigFile {
    fn default() -> Self {
        Self {
            mode: UpdateMode::Notify,
            last_checked_at: None,
        }
    }
}

/// Outcome of calling [`UpdateManager::trigger_check`] or [`UpdateManager::trigger_open`].
#[derive(Debug, Clone)]
pub struct CheckTriggerResult {
    pub started: bool,
    pub status: UpdateStatus,
}

/// Outcome of calling [`UpdateManager::trigger_install`].
#[derive(Debug, Clone)]
pub struct InstallTriggerResult {
    pub http_status: u16,
    pub status: UpdateStatus,
}

#[derive(Debug, Clone)]
struct PendingRelease {
    version: String,
    release_url: Option<String>,
    release_notes: Option<String>,
    installer_url: ValidatedUrl,
    installer_size: Option<u64>,
    checksums_url: ValidatedUrl,
    checksums_sig_url: ValidatedUrl,
}

#[derive(Debug, Clone)]
struct StagedInstaller {
    dir: PathBuf,
    path: PathBuf,
    version: String,
    sha256: [u8; 32],
}

struct UpdaterInner {
    mode: UpdateMode,
    state: UpdateState,
    latest_version: Option<String>,
    release_url: Option<String>,
    release_notes: Option<String>,
    checked_at: Option<String>,
    total_bytes: Option<u64>,
    error: Option<String>,
    auto_blocked_reason: Option<String>,
    cancelled: bool,
    countdown_sec: Option<u8>,
    pending_release: Option<PendingRelease>,
    staged_installer: Option<StagedInstaller>,
    install_when_ready: bool,
    force_immediate_install: bool,
    notified_version: Option<String>,
    active_cancel: Option<CancelToken>,
    worker_handle: Option<JoinHandle<()>>,
    scheduler_handle: Option<JoinHandle<()>>,
    notify_cb: Option<UpdateNotifyCallback>,
}

/// Manages update discovery, verification, staging, persistence, and scheduling.
pub struct UpdateManager {
    current_version: String,
    config_path: Option<PathBuf>,
    dry_run: bool,
    active_clients_fn: ActiveClientsFn,
    shutdown_fn: RequestShutdownFn,
    download_bytes: AtomicU64,
    closed: AtomicBool,
    close_notify: Notify,
    config_notify: Notify,
    config_write_lock: Mutex<()>,
    state: Mutex<UpdaterInner>,
}

impl UpdateManager {
    /// Creates a new `UpdateManager`, loading `<data_dir>/updater.json` if configured.
    /// Does not spawn background tasks until [`Self::start_scheduler`] is called.
    pub fn new(
        current_version: &str,
        data_dir: Option<PathBuf>,
        dry_run: bool,
        active_clients_fn: ActiveClientsFn,
        shutdown_fn: RequestShutdownFn,
    ) -> Self {
        let config_path = data_dir.map(|d| d.join(UPDATER_CONFIG_FILE));
        let loaded = config_path
            .as_deref()
            .map(load_updater_config)
            .unwrap_or_default();
        Self {
            current_version: normalize_version_label(current_version),
            config_path,
            dry_run,
            active_clients_fn,
            shutdown_fn,
            download_bytes: AtomicU64::new(0),
            closed: AtomicBool::new(false),
            close_notify: Notify::new(),
            config_notify: Notify::new(),
            config_write_lock: Mutex::new(()),
            state: Mutex::new(UpdaterInner {
                mode: loaded.mode,
                state: UpdateState::Idle,
                latest_version: None,
                release_url: None,
                release_notes: None,
                checked_at: loaded.last_checked_at,
                total_bytes: None,
                error: None,
                auto_blocked_reason: None,
                cancelled: false,
                countdown_sec: None,
                pending_release: None,
                staged_installer: None,
                install_when_ready: false,
                force_immediate_install: false,
                notified_version: None,
                active_cancel: None,
                worker_handle: None,
                scheduler_handle: None,
                notify_cb: None,
            }),
        }
    }

    /// Registers an optional tray balloon notification callback.
    pub fn set_notify_callback(&self, cb: UpdateNotifyCallback) {
        let mut inner = lock_unpoisoned(&self.state);
        inner.notify_cb = Some(cb);
    }

    /// Returns a snapshot of the current update status.
    pub fn status_snapshot(&self) -> UpdateStatus {
        let inner = lock_unpoisoned(&self.state);
        self.build_status_locked(&inner)
    }

    /// Persists a new update mode (`auto` | `notify` | `manual`) atomically.
    pub fn set_mode(&self, mode: UpdateMode) -> Result<UpdateStatus, String> {
        let status = {
            let mut inner = lock_unpoisoned(&self.state);
            inner.mode = mode;
            if mode != UpdateMode::Auto {
                inner.auto_blocked_reason = None;
                if !inner.force_immediate_install {
                    inner.install_when_ready = false;
                }
                if inner.countdown_sec.is_some() {
                    if let Some(tok) = inner.active_cancel.take() {
                        tok.cancel();
                    }
                    inner.countdown_sec = None;
                    inner.install_when_ready = false;
                    inner.force_immediate_install = false;
                    if inner.staged_installer.is_some() {
                        inner.state = UpdateState::Ready;
                    } else if inner.pending_release.is_some() {
                        inner.state = UpdateState::Available;
                    } else {
                        inner.state = UpdateState::Idle;
                    }
                }
            }
            self.build_status_locked(&inner)
        };
        self.persist_config_snapshot()?;
        self.config_notify.notify_waiters();
        Ok(status)
    }

    /// Starts startup temp-dir cleanup and passive periodic notifications (never downloads
    /// or auto-installs silently while minimized in tray). No-op when `dry_run` or `data_dir`
    /// is `None`.
    pub fn start_scheduler(self: &Arc<Self>) {
        if self.dry_run || self.config_path.is_none() || self.closed.load(Ordering::Acquire) {
            return;
        }
        let mut inner = lock_unpoisoned(&self.state);
        if inner.scheduler_handle.is_some() {
            return;
        }
        let active_dir = inner.staged_installer.as_ref().map(|s| s.dir.clone());
        let current_version = self.current_version.clone();
        tokio::task::spawn_blocking(move || {
            for delay_ms in [0u64, 1_000, 3_000] {
                if delay_ms > 0 {
                    std::thread::sleep(Duration::from_millis(delay_ms));
                }
                cleanup_stale_update_dirs_for_version(
                    &std::env::temp_dir(),
                    STALE_TEMP_MAX_AGE,
                    Some(&current_version),
                    active_dir.as_deref(),
                );
            }
        });
        let mgr = Arc::clone(self);
        inner.scheduler_handle = Some(tokio::spawn(run_scheduler_loop(mgr)));
    }

    /// Called by `POST /api/update/open` when the user opens the Control Window (`desktop.html`).
    ///
    /// - `manual`: no-op (`started = false`, HTTP 200).
    /// - `notify`: checks if not busy/recently checked; leaves state at `available` so UI shows modal.
    /// - `auto`: clears session cancel, checks → downloads → verifies → 3s cancellable countdown →
    ///   launches verified installer when `active_clients == 0` (disabled in `dry_run` / ephemeral).
    pub fn trigger_open(self: &Arc<Self>) -> CheckTriggerResult {
        if self.closed.load(Ordering::Acquire) {
            return CheckTriggerResult {
                started: false,
                status: self.status_snapshot(),
            };
        }

        let (mode, state, checked_at, pending_rel, staged_opt, countdown_active) = {
            let inner = lock_unpoisoned(&self.state);
            (
                inner.mode,
                inner.state,
                inner.checked_at.clone(),
                inner.pending_release.clone(),
                inner.staged_installer.clone(),
                inner.countdown_sec.is_some(),
            )
        };

        if mode == UpdateMode::Manual {
            return CheckTriggerResult {
                started: false,
                status: self.status_snapshot(),
            };
        }

        if state.is_busy() || countdown_active {
            return CheckTriggerResult {
                started: false,
                status: self.status_snapshot(),
            };
        }

        // Opening the app starts a fresh session (clears any previous cancel suppression).
        lock_unpoisoned(&self.state).cancelled = false;

        match mode {
            UpdateMode::Manual => CheckTriggerResult {
                started: false,
                status: self.status_snapshot(),
            },
            UpdateMode::Notify => {
                if matches!(state, UpdateState::Available | UpdateState::Ready) {
                    return CheckTriggerResult {
                        started: false,
                        status: self.status_snapshot(),
                    };
                }
                if state == UpdateState::UpToDate
                    && is_recently_checked(checked_at.as_deref(), OPEN_CHECK_COOLDOWN_MS)
                {
                    return CheckTriggerResult {
                        started: false,
                        status: self.status_snapshot(),
                    };
                }
                self.spawn_check(false, false)
            }
            UpdateMode::Auto => {
                if self.dry_run || self.config_path.is_none() {
                    return CheckTriggerResult {
                        started: false,
                        status: self.status_snapshot(),
                    };
                }
                if state == UpdateState::Ready
                    && let Some(staged) = staged_opt
                {
                    let token = CancelToken::new();
                    let status = {
                        let mut inner = lock_unpoisoned(&self.state);
                        if inner.mode != UpdateMode::Auto
                            || inner.countdown_sec.is_some()
                            || inner.state.is_busy()
                        {
                            return CheckTriggerResult {
                                started: false,
                                status: self.build_status_locked(&inner),
                            };
                        }
                        if let Some(prev) = inner.active_cancel.take() {
                            prev.cancel();
                        }
                        inner.active_cancel = Some(token.clone());
                        inner.error = None;
                        inner.auto_blocked_reason = None;
                        inner.countdown_sec = Some(AUTO_COUNTDOWN_SECS);
                        self.build_status_locked(&inner)
                    };
                    let mgr = Arc::clone(self);
                    let handle = tokio::spawn(run_countdown_and_launch(mgr, staged, token, true));
                    lock_unpoisoned(&self.state).worker_handle = Some(handle);
                    return CheckTriggerResult {
                        started: true,
                        status,
                    };
                }
                if state == UpdateState::Available
                    && let Some(rel) = pending_rel
                {
                    let token = CancelToken::new();
                    let status = {
                        let mut inner = lock_unpoisoned(&self.state);
                        if inner.mode != UpdateMode::Auto
                            || inner.state.is_busy()
                            || inner.countdown_sec.is_some()
                        {
                            return CheckTriggerResult {
                                started: false,
                                status: self.build_status_locked(&inner),
                            };
                        }
                        if let Some(prev) = inner.active_cancel.take() {
                            prev.cancel();
                        }
                        inner.state = UpdateState::Downloading;
                        inner.error = None;
                        inner.auto_blocked_reason = None;
                        inner.countdown_sec = None;
                        inner.total_bytes = rel.installer_size;
                        inner.install_when_ready = true;
                        inner.force_immediate_install = false;
                        inner.active_cancel = Some(token.clone());
                        self.download_bytes.store(0, Ordering::Release);
                        self.build_status_locked(&inner)
                    };
                    let mgr = Arc::clone(self);
                    let handle = tokio::spawn(run_download_task(mgr, rel, true, true, token));
                    lock_unpoisoned(&self.state).worker_handle = Some(handle);
                    return CheckTriggerResult {
                        started: true,
                        status,
                    };
                }
                if state == UpdateState::UpToDate
                    && is_recently_checked(checked_at.as_deref(), OPEN_CHECK_COOLDOWN_MS)
                {
                    return CheckTriggerResult {
                        started: false,
                        status: self.status_snapshot(),
                    };
                }
                self.spawn_check(false, true)
            }
        }
    }

    /// Triggers an explicit check-only refresh unless an operation is already running.
    pub fn trigger_check(self: &Arc<Self>) -> CheckTriggerResult {
        self.spawn_check(false, false)
    }

    /// Cancels any active check, download, verification, or pre-launch countdown, deletes
    /// staged/partial temp files, marks `cancelled: true`, and transitions back to
    /// `available` (if release metadata exists) or `idle`.
    pub fn trigger_cancel(&self) -> UpdateStatus {
        let (tok, staged_to_remove, status) = {
            let mut inner = lock_unpoisoned(&self.state);
            if inner.state == UpdateState::Installing && inner.countdown_sec.is_none() {
                return self.build_status_locked(&inner);
            }
            let tok = inner.active_cancel.take();
            let staged_to_remove = inner.staged_installer.take();
            inner.cancelled = true;
            inner.countdown_sec = None;
            inner.install_when_ready = false;
            inner.force_immediate_install = false;
            inner.auto_blocked_reason = None;
            inner.error = None;
            self.download_bytes.store(0, Ordering::Release);
            inner.state = if inner.pending_release.is_some() {
                UpdateState::Available
            } else {
                UpdateState::Idle
            };
            (tok, staged_to_remove, self.build_status_locked(&inner))
        };
        if let Some(token) = tok {
            token.cancel();
        }
        if let Some(staged) = staged_to_remove {
            let _ = fs::remove_dir_all(&staged.dir);
        }
        status
    }

    /// Triggers immediate download/verification (if needed) and installer launch for an
    /// available or staged update (explicit user action clears `cancelled` and skips countdown).
    pub fn trigger_install(self: &Arc<Self>) -> InstallTriggerResult {
        if self.dry_run || self.config_path.is_none() {
            let mut inner = lock_unpoisoned(&self.state);
            inner.error = Some(String::from(
                "Updates are disabled in dry-run or ephemeral mode.",
            ));
            let status = self.build_status_locked(&inner);
            return InstallTriggerResult {
                http_status: 409,
                status,
            };
        }

        let action = {
            let mut inner = lock_unpoisoned(&self.state);
            inner.cancelled = false;
            match inner.state {
                UpdateState::Installing => {
                    return InstallTriggerResult {
                        http_status: 200,
                        status: self.build_status_locked(&inner),
                    };
                }
                UpdateState::Downloading | UpdateState::Verifying => {
                    inner.install_when_ready = true;
                    inner.force_immediate_install = true;
                    inner.auto_blocked_reason = None;
                    return InstallTriggerResult {
                        http_status: 202,
                        status: self.build_status_locked(&inner),
                    };
                }
                UpdateState::Checking => {
                    return InstallTriggerResult {
                        http_status: 200,
                        status: self.build_status_locked(&inner),
                    };
                }
                UpdateState::Ready => {
                    if let Some(tok) = inner.active_cancel.take() {
                        tok.cancel();
                    }
                    inner.countdown_sec = None;
                    if let Some(staged) = inner.staged_installer.clone() {
                        inner.state = UpdateState::Installing;
                        inner.error = None;
                        inner.auto_blocked_reason = None;
                        InstallAction::LaunchStaged(staged)
                    } else if let Some(rel) = inner.pending_release.clone() {
                        let token = CancelToken::new();
                        inner.state = UpdateState::Downloading;
                        inner.error = None;
                        inner.auto_blocked_reason = None;
                        inner.total_bytes = rel.installer_size;
                        inner.install_when_ready = true;
                        inner.active_cancel = Some(token.clone());
                        self.download_bytes.store(0, Ordering::Release);
                        InstallAction::DownloadAndInstall(rel, token)
                    } else {
                        InstallAction::Unavailable
                    }
                }
                UpdateState::Available | UpdateState::Error => {
                    if let Some(rel) = inner.pending_release.clone() {
                        let token = CancelToken::new();
                        inner.state = UpdateState::Downloading;
                        inner.error = None;
                        inner.auto_blocked_reason = None;
                        inner.countdown_sec = None;
                        inner.total_bytes = rel.installer_size;
                        inner.install_when_ready = true;
                        inner.active_cancel = Some(token.clone());
                        self.download_bytes.store(0, Ordering::Release);
                        InstallAction::DownloadAndInstall(rel, token)
                    } else {
                        InstallAction::Unavailable
                    }
                }
                UpdateState::Idle | UpdateState::UpToDate => InstallAction::Unavailable,
            }
        };

        match action {
            InstallAction::LaunchStaged(staged) => {
                let status = self.status_snapshot();
                let mgr = Arc::clone(self);
                let handle = tokio::spawn(launch_now_async(mgr, staged));
                lock_unpoisoned(&self.state).worker_handle = Some(handle);
                InstallTriggerResult {
                    http_status: 200,
                    status,
                }
            }
            InstallAction::DownloadAndInstall(rel, token) => {
                let mgr = Arc::clone(self);
                let handle = tokio::spawn(run_download_task(mgr, rel, true, false, token));
                let mut inner = lock_unpoisoned(&self.state);
                inner.worker_handle = Some(handle);
                InstallTriggerResult {
                    http_status: 202,
                    status: self.build_status_locked(&inner),
                }
            }
            InstallAction::Unavailable => {
                let mut inner = lock_unpoisoned(&self.state);
                inner.error = Some(String::from("No update is currently available to install."));
                InstallTriggerResult {
                    http_status: 409,
                    status: self.build_status_locked(&inner),
                }
            }
        }
    }

    /// Cancels background tasks cleanly during server shutdown.
    pub async fn shutdown(&self) {
        if self.closed.swap(true, Ordering::AcqRel) {
            return;
        }
        self.close_notify.notify_waiters();
        self.config_notify.notify_waiters();
        let (tok, sched, worker) = {
            let mut inner = lock_unpoisoned(&self.state);
            (
                inner.active_cancel.take(),
                inner.scheduler_handle.take(),
                inner.worker_handle.take(),
            )
        };
        if let Some(token) = tok {
            token.cancel();
        }
        if let Some(mut handle) = sched
            && tokio::time::timeout(SHUTDOWN_TASK_TIMEOUT, &mut handle)
                .await
                .is_err()
        {
            handle.abort();
        }
        if let Some(mut handle) = worker
            && tokio::time::timeout(SHUTDOWN_TASK_TIMEOUT, &mut handle)
                .await
                .is_err()
        {
            handle.abort();
        }
    }

    fn spawn_check(
        self: &Arc<Self>,
        from_scheduler: bool,
        auto_after_open: bool,
    ) -> CheckTriggerResult {
        let mut inner = lock_unpoisoned(&self.state);
        if inner.state.is_busy() || self.closed.load(Ordering::Acquire) {
            return CheckTriggerResult {
                started: false,
                status: self.build_status_locked(&inner),
            };
        }
        let token = CancelToken::new();
        inner.state = UpdateState::Checking;
        inner.error = None;
        inner.auto_blocked_reason = None;
        inner.countdown_sec = None;
        inner.active_cancel = Some(token.clone());
        self.download_bytes.store(0, Ordering::Release);
        inner.total_bytes = None;
        let status = self.build_status_locked(&inner);
        let mgr = Arc::clone(self);
        inner.worker_handle = Some(tokio::spawn(run_check_task(
            mgr,
            from_scheduler,
            auto_after_open,
            token,
        )));
        CheckTriggerResult {
            started: true,
            status,
        }
    }

    fn build_status_locked(&self, inner: &UpdaterInner) -> UpdateStatus {
        UpdateStatus {
            current_version: self.current_version.clone(),
            mode: inner.mode,
            state: inner.state,
            latest_version: inner.latest_version.clone(),
            release_url: inner.release_url.clone(),
            release_notes: inner.release_notes.clone(),
            checked_at: inner.checked_at.clone(),
            download_bytes: self.download_bytes.load(Ordering::Acquire),
            total_bytes: inner.total_bytes,
            error: inner.error.clone(),
            auto_blocked_reason: inner.auto_blocked_reason.clone(),
            cancelled: inner.cancelled,
            countdown_sec: inner.countdown_sec,
        }
    }

    fn persist_config_snapshot(&self) -> Result<(), String> {
        let Some(ref path) = self.config_path else {
            return Ok(());
        };
        let _write_guard = lock_unpoisoned(&self.config_write_lock);
        let cfg = {
            let inner = lock_unpoisoned(&self.state);
            UpdaterConfigFile {
                mode: inner.mode,
                last_checked_at: inner.checked_at.clone(),
            }
        };
        save_updater_config(path, &cfg)
    }

    fn persist_checked_at(&self, checked_at: String) {
        {
            let mut inner = lock_unpoisoned(&self.state);
            inner.checked_at = Some(checked_at);
        }
        let _ = self.persist_config_snapshot();
    }

    fn fire_notify(&self, title: String, body: String) {
        let cb = lock_unpoisoned(&self.state).notify_cb.clone();
        if let Some(callback) = cb {
            callback(title, body);
        }
    }
}

enum InstallAction {
    LaunchStaged(StagedInstaller),
    DownloadAndInstall(PendingRelease, CancelToken),
    Unavailable,
}

fn is_recently_checked(checked_at: Option<&str>, cooldown_ms: i64) -> bool {
    let Some(raw) = checked_at else {
        return false;
    };
    let Some(checked_ms) = parse_iso8601_utc_ms(raw) else {
        return false;
    };
    let now_ms = current_epoch_ms();
    now_ms >= checked_ms && now_ms.saturating_sub(checked_ms) < cooldown_ms
}

/// Passive periodic check-only scheduler for `notify` mode (12h interval).
/// Never downloads or auto-installs in the background; `auto` mode only runs after
/// `POST /api/update/open` is called when the user opens the app.
async fn run_scheduler_loop(mgr: Arc<UpdateManager>) {
    loop {
        if sleep_until_cancel_or_config(&mgr, CHECK_INTERVAL).await {
            break;
        }
        let (mode, state) = {
            let inner = lock_unpoisoned(&mgr.state);
            (inner.mode, inner.state)
        };
        if mode == UpdateMode::Notify && !state.is_busy() {
            let _ = mgr.spawn_check(true, false);
        }
    }
}

async fn sleep_until_cancel_or_config(mgr: &UpdateManager, dur: Duration) -> bool {
    let close_n = mgr.close_notify.notified();
    let cfg_n = mgr.config_notify.notified();
    tokio::pin!(close_n);
    tokio::pin!(cfg_n);
    close_n.as_mut().enable();
    cfg_n.as_mut().enable();
    if mgr.closed.load(Ordering::Acquire) {
        return true;
    }
    tokio::select! {
        biased;
        () = close_n => true,
        () = cfg_n => mgr.closed.load(Ordering::Acquire),
        () = tokio::time::sleep(dur) => mgr.closed.load(Ordering::Acquire),
    }
}

async fn sleep_cancellable(mgr: &UpdateManager, token: &CancelToken, dur: Duration) -> bool {
    let close_n = mgr.close_notify.notified();
    let tok_n = token.notify.notified();
    tokio::pin!(close_n);
    tokio::pin!(tok_n);
    close_n.as_mut().enable();
    tok_n.as_mut().enable();
    if mgr.closed.load(Ordering::Acquire) || token.is_cancelled() {
        return true;
    }
    tokio::select! {
        biased;
        () = close_n => true,
        () = tok_n => true,
        () = tokio::time::sleep(dur) => mgr.closed.load(Ordering::Acquire) || token.is_cancelled(),
    }
}

async fn run_check_task(
    mgr: Arc<UpdateManager>,
    from_scheduler: bool,
    auto_after_open: bool,
    token: CancelToken,
) {
    let current_ver = mgr.current_version.clone();
    let mgr_cancel = Arc::clone(&mgr);
    let tok_cancel = token.clone();
    let fetch_res = tokio::task::spawn_blocking(move || {
        let cancel = || mgr_cancel.closed.load(Ordering::Acquire) || tok_cancel.is_cancelled();
        let bytes = https_get_api_bytes(
            LATEST_RELEASE_API_URL,
            &current_ver,
            MAX_API_BYTES,
            METADATA_OVERALL_TIMEOUT,
            &cancel,
        )?;
        parse_release_json(&bytes, &current_ver)
    })
    .await;

    if mgr.closed.load(Ordering::Acquire) || token.is_cancelled() {
        return;
    }

    let checked_at = format_iso8601_utc_now();
    mgr.persist_checked_at(checked_at);

    let parsed = match fetch_res {
        Ok(res) => res,
        Err(_) => Err(String::from("Update check task failed unexpectedly.")),
    };

    match parsed {
        Ok(None) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled() {
                return;
            }
            inner.state = UpdateState::UpToDate;
            inner.latest_version = None;
            inner.release_url = None;
            inner.release_notes = None;
            inner.pending_release = None;
            inner.error = None;
            inner.auto_blocked_reason = None;
            inner.countdown_sec = None;
            inner.total_bytes = None;
            inner.active_cancel = None;
        }
        Ok(Some(release)) => {
            let version = release.version.clone();
            let (should_auto_download, already_staged, should_notify) = {
                let mut inner = lock_unpoisoned(&mgr.state);
                if token.is_cancelled() {
                    return;
                }
                let already_staged = inner
                    .staged_installer
                    .as_ref()
                    .filter(|s| s.version == version)
                    .cloned();
                if already_staged.is_none()
                    && let Some(old_staged) = inner.staged_installer.take()
                {
                    let _ = fs::remove_dir_all(&old_staged.dir);
                }
                inner.latest_version = Some(version.clone());
                inner.release_url = release.release_url.clone();
                inner.release_notes = release.release_notes.clone();
                inner.total_bytes = release.installer_size;
                inner.error = None;
                inner.auto_blocked_reason = None;
                inner.countdown_sec = None;
                inner.pending_release = Some(release.clone());

                let do_auto = auto_after_open
                    && inner.mode == UpdateMode::Auto
                    && !inner.cancelled
                    && !mgr.dry_run
                    && mgr.config_path.is_some();
                let notify = inner.notified_version.as_deref() != Some(version.as_str());

                if already_staged.is_some() {
                    inner.state = UpdateState::Ready;
                } else if do_auto {
                    inner.state = UpdateState::Downloading;
                    inner.install_when_ready = true;
                    mgr.download_bytes.store(0, Ordering::Release);
                } else {
                    inner.state = UpdateState::Available;
                    inner.active_cancel = None;
                    if notify {
                        inner.notified_version = Some(version.clone());
                    }
                }
                (do_auto, already_staged, notify)
            };

            if let Some(staged) = already_staged {
                if should_auto_download {
                    run_countdown_and_launch(mgr, staged, token, true).await;
                } else if from_scheduler && should_notify {
                    mgr.fire_notify(
                        String::from("FlipPad Update Ready"),
                        format!("FlipPad v{version} is ready to install."),
                    );
                }
            } else if should_auto_download {
                run_download_task(mgr, release, true, true, token).await;
            } else if should_notify {
                mgr.fire_notify(
                    String::from("FlipPad Update Available"),
                    format!("FlipPad v{version} is available."),
                );
            }
        }
        Err(err) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled() {
                return;
            }
            inner.state = UpdateState::Error;
            inner.error = Some(err);
            inner.active_cancel = None;
        }
    }
}

async fn run_download_task(
    mgr: Arc<UpdateManager>,
    rel: PendingRelease,
    force_install: bool,
    is_auto: bool,
    token: CancelToken,
) {
    if force_install {
        lock_unpoisoned(&mgr.state).install_when_ready = true;
    }
    let mgr_worker = Arc::clone(&mgr);
    let current_ver = mgr.current_version.clone();
    let rel_clone = rel.clone();
    let tok_worker = token.clone();
    let download_res = tokio::task::spawn_blocking(move || {
        download_and_verify_release(&mgr_worker, &current_ver, &rel_clone, &tok_worker)
    })
    .await;

    if mgr.closed.load(Ordering::Acquire) || token.is_cancelled() {
        if let Ok(Ok(staged)) = download_res {
            let _ = fs::remove_dir_all(&staged.dir);
        }
        return;
    }

    let staged = match download_res {
        Ok(Ok(s)) => s,
        Ok(Err(err)) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled() {
                return;
            }
            inner.state = UpdateState::Error;
            inner.error = Some(err);
            inner.install_when_ready = false;
            inner.force_immediate_install = false;
            inner.active_cancel = None;
            return;
        }
        Err(_) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled() {
                return;
            }
            inner.state = UpdateState::Error;
            inner.error = Some(String::from("Update download task failed unexpectedly."));
            inner.install_when_ready = false;
            inner.force_immediate_install = false;
            inner.active_cancel = None;
            return;
        }
    };

    let (install_now, force_immediate, auto_mode) = {
        let mut inner = lock_unpoisoned(&mgr.state);
        if token.is_cancelled() {
            let _ = fs::remove_dir_all(&staged.dir);
            return;
        }
        if let Some(old_staged) = inner.staged_installer.replace(staged.clone())
            && old_staged.dir != staged.dir
        {
            let _ = fs::remove_dir_all(&old_staged.dir);
        }
        let install_now = inner.install_when_ready;
        let force_immediate = inner.force_immediate_install;
        inner.install_when_ready = false;
        inner.force_immediate_install = false;
        let auto_mode = inner.mode == UpdateMode::Auto;
        inner.state = UpdateState::Ready;
        inner.error = None;
        (install_now, force_immediate, auto_mode)
    };

    if is_auto && auto_mode && !force_immediate {
        run_countdown_and_launch(mgr, staged, token, true).await;
    } else if install_now || force_immediate {
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled()
                || (is_auto && !force_immediate && inner.mode != UpdateMode::Auto)
            {
                return;
            }
            inner.countdown_sec = None;
            inner.auto_blocked_reason = None;
            inner.state = UpdateState::Installing;
            inner.active_cancel = None;
        }
        launch_now_async(mgr, staged).await;
    } else {
        lock_unpoisoned(&mgr.state).active_cancel = None;
    }
}

async fn run_countdown_and_launch(
    mgr: Arc<UpdateManager>,
    staged: StagedInstaller,
    token: CancelToken,
    is_auto: bool,
) {
    if is_auto && (mgr.active_clients_fn)() > 0 {
        let version = staged.version.clone();
        let should_notify = {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled() {
                return;
            }
            inner.state = UpdateState::Ready;
            inner.countdown_sec = None;
            inner.auto_blocked_reason =
                Some(String::from("Waiting for active connection to finish"));
            inner.active_cancel = None;
            let notify = inner.notified_version.as_deref() != Some(version.as_str());
            if notify {
                inner.notified_version = Some(version.clone());
            }
            notify
        };
        if should_notify {
            mgr.fire_notify(
                String::from("FlipPad Update Ready"),
                format!("FlipPad v{version} is ready to install when idle."),
            );
        }
        return;
    }

    for sec in (1..=AUTO_COUNTDOWN_SECS).rev() {
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            if token.is_cancelled()
                || mgr.closed.load(Ordering::Acquire)
                || (is_auto && inner.mode != UpdateMode::Auto)
            {
                inner.countdown_sec = None;
                if inner.state != UpdateState::Installing {
                    inner.state = UpdateState::Ready;
                }
                return;
            }
            inner.state = UpdateState::Ready;
            inner.countdown_sec = Some(sec);
            inner.auto_blocked_reason = None;
        }
        if sleep_cancellable(&mgr, &token, Duration::from_secs(1)).await {
            return;
        }
    }

    if is_auto && (mgr.active_clients_fn)() > 0 {
        let mut inner = lock_unpoisoned(&mgr.state);
        if token.is_cancelled() {
            return;
        }
        inner.state = UpdateState::Ready;
        inner.countdown_sec = None;
        inner.auto_blocked_reason = Some(String::from("Waiting for active connection to finish"));
        inner.active_cancel = None;
        return;
    }

    {
        let mut inner = lock_unpoisoned(&mgr.state);
        if token.is_cancelled()
            || mgr.closed.load(Ordering::Acquire)
            || (is_auto && inner.mode != UpdateMode::Auto)
        {
            inner.countdown_sec = None;
            inner.state = UpdateState::Ready;
            inner.active_cancel = None;
            return;
        }
        inner.countdown_sec = None;
        inner.auto_blocked_reason = None;
        inner.state = UpdateState::Installing;
        inner.active_cancel = None;
    }
    launch_now_async(mgr, staged).await;
}

async fn launch_now_async(mgr: Arc<UpdateManager>, staged: StagedInstaller) {
    let staged_clone = staged.clone();
    let launch_res =
        tokio::task::spawn_blocking(move || launch_verified_installer_blocking(&staged_clone))
            .await;
    match launch_res {
        Ok(Ok(())) => {
            tokio::time::sleep(INSTALL_SHUTDOWN_DELAY).await;
            (mgr.shutdown_fn)();
        }
        Ok(Err(err)) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            if err.integrity_failure {
                let _ = fs::remove_dir_all(&staged.dir);
                inner.staged_installer = None;
                inner.state = UpdateState::Error;
            } else {
                inner.state = UpdateState::Ready;
            }
            inner.error = Some(err.message);
            inner.countdown_sec = None;
        }
        Err(_) => {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Ready;
            inner.error = Some(String::from("Installer launch task failed."));
            inner.countdown_sec = None;
        }
    }
}

struct TempDirGuard {
    dir: PathBuf,
    keep: bool,
}

impl TempDirGuard {
    fn create_unique(temp_root: &Path) -> Result<Self, String> {
        let dir_name = format!("{UPDATE_DIR_PREFIX}{}", Uuid::new_v4());
        let dir = temp_root.join(dir_name);
        fs::create_dir(&dir)
            .map_err(|e| format!("Failed to create temporary update directory: {e}"))?;
        let meta = fs::symlink_metadata(&dir)
            .map_err(|e| format!("Failed to inspect temporary update directory: {e}"))?;
        if !meta.file_type().is_dir() || meta.file_type().is_symlink() {
            let _ = fs::remove_dir_all(&dir);
            return Err(String::from(
                "Temporary update directory failed safety check.",
            ));
        }
        Ok(Self { dir, keep: false })
    }

    fn path(&self) -> &Path {
        &self.dir
    }

    fn defuse(mut self) -> PathBuf {
        self.keep = true;
        self.dir.clone()
    }
}

impl Drop for TempDirGuard {
    fn drop(&mut self) {
        if !self.keep {
            let _ = fs::remove_dir_all(&self.dir);
        }
    }
}

fn download_and_verify_release(
    mgr: &UpdateManager,
    current_version: &str,
    rel: &PendingRelease,
    token: &CancelToken,
) -> Result<StagedInstaller, String> {
    let cancel = || mgr.closed.load(Ordering::Acquire) || token.is_cancelled();

    // Fetch SHA256SUMS.txt and its detached ECDSA P-256 signature (fail closed before downloading installer).
    let sums_bytes = https_get_bytes(
        &rel.checksums_url,
        current_version,
        "text/plain",
        MAX_CHECKSUMS_BYTES,
        METADATA_OVERALL_TIMEOUT,
        &cancel,
    )?;
    if cancel() {
        return Err(String::from("Update cancelled."));
    }
    let sig_bytes = https_get_bytes(
        &rel.checksums_sig_url,
        current_version,
        "application/octet-stream",
        MAX_CHECKSUMS_SIG_BYTES,
        METADATA_OVERALL_TIMEOUT,
        &cancel,
    )?;
    if cancel() {
        return Err(String::from("Update cancelled."));
    }
    verify_checksums_signature(&sums_bytes, &sig_bytes, RELEASE_SIGNING_PUBKEY_SPKI_B64)?;
    let sums_text = std::str::from_utf8(&sums_bytes)
        .map_err(|_| String::from("SHA256SUMS.txt is not valid UTF-8."))?;
    verify_sha256sums_manifest(sums_text, &rel.version, current_version, current_epoch_ms())?;
    let expected_sha256 = parse_sha256sums(sums_text, INSTALLER_ASSET_NAME)?;

    // Stage installer in a freshly created unique temp dir.
    let temp_guard = TempDirGuard::create_unique(&std::env::temp_dir())?;
    let installer_path = temp_guard.path().join(INSTALLER_ASSET_NAME);
    if installer_path.parent() != Some(temp_guard.path()) {
        return Err(String::from("Staged installer path check failed."));
    }

    let mut file = fs::OpenOptions::new()
        .write(true)
        .create_new(true)
        .open(&installer_path)
        .map_err(|e| format!("Failed to create staged installer file: {e}"))?;

    let mut hasher = Sha256::new();
    let mut hashing_writer = HashingWriter {
        inner: &mut file,
        hasher: &mut hasher,
    };

    let mut last_total: Option<u64> = None;
    let mut on_progress = |downloaded: u64, total: Option<u64>| {
        if cancel() {
            return;
        }
        mgr.download_bytes.store(downloaded, Ordering::Release);
        if total != last_total {
            last_total = total;
            if total.is_some() {
                lock_unpoisoned(&mgr.state).total_bytes = total;
            }
        }
    };

    https_get_to_writer(
        &rel.installer_url,
        current_version,
        "application/octet-stream",
        MAX_INSTALLER_BYTES,
        INSTALLER_OVERALL_TIMEOUT,
        &mut hashing_writer,
        &mut on_progress,
        &cancel,
    )?;

    if cancel() {
        return Err(String::from("Update cancelled."));
    }

    file.flush()
        .map_err(|e| format!("Failed to flush staged installer: {e}"))?;
    let _ = file.sync_all();
    drop(file);

    // Transition to Verifying and validate digest in constant time.
    {
        let mut inner = lock_unpoisoned(&mgr.state);
        if token.is_cancelled() {
            return Err(String::from("Update cancelled."));
        }
        inner.state = UpdateState::Verifying;
    }
    let actual_digest = hasher.finalize();
    if !bool::from(actual_digest[..].ct_eq(&expected_sha256)) {
        return Err(String::from(
            "SHA-256 verification failed for downloaded installer.",
        ));
    }

    verify_staged_file_safety(&temp_guard.dir, &installer_path)?;
    // Marker enables immediate post-install cleanup on relaunch without waiting 24h.
    let _ = fs::write(
        temp_guard.path().join(UPDATE_DIR_VERSION_FILE),
        rel.version.as_bytes(),
    );
    let dir = temp_guard.defuse();
    Ok(StagedInstaller {
        dir,
        path: installer_path,
        version: rel.version.clone(),
        sha256: expected_sha256,
    })
}

struct HashingWriter<'a, W> {
    inner: &'a mut W,
    hasher: &'a mut Sha256,
}

impl<W: io::Write> io::Write for HashingWriter<'_, W> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        let written = self.inner.write(buf)?;
        if written > 0 {
            self.hasher.update(&buf[..written]);
        }
        Ok(written)
    }

    fn flush(&mut self) -> io::Result<()> {
        self.inner.flush()
    }
}

struct LaunchError {
    message: String,
    integrity_failure: bool,
}

fn verify_staged_file_safety(dir: &Path, path: &Path) -> Result<(), String> {
    if path.parent() != Some(dir) {
        return Err(String::from(
            "Installer path does not match staging directory.",
        ));
    }
    if path.file_name().and_then(|n| n.to_str()) != Some(INSTALLER_ASSET_NAME) {
        return Err(String::from("Unexpected staged installer file name."));
    }
    let dir_name = dir
        .file_name()
        .and_then(|n| n.to_str())
        .ok_or_else(|| String::from("Invalid staging directory name."))?;
    if !is_flippad_update_dir_name(dir_name) {
        return Err(String::from("Staging directory failed naming check."));
    }
    let dir_meta = fs::symlink_metadata(dir)
        .map_err(|e| format!("Failed to inspect staging directory: {e}"))?;
    if !dir_meta.file_type().is_dir() || dir_meta.file_type().is_symlink() {
        return Err(String::from(
            "Staging directory is not a regular directory.",
        ));
    }
    let file_meta = fs::symlink_metadata(path)
        .map_err(|e| format!("Failed to inspect staged installer: {e}"))?;
    if !file_meta.file_type().is_file() || file_meta.file_type().is_symlink() {
        return Err(String::from("Staged installer is not a regular file."));
    }
    if file_meta.len() == 0 || file_meta.len() > MAX_INSTALLER_BYTES as u64 {
        return Err(String::from("Staged installer size is out of bounds."));
    }
    Ok(())
}

fn verify_file_sha256_constant_time(path: &Path, expected: &[u8; 32]) -> Result<File, String> {
    let mut opts = fs::OpenOptions::new();
    opts.read(true);
    #[cfg(windows)]
    {
        use std::os::windows::fs::OpenOptionsExt as _;
        // Deny FILE_SHARE_WRITE while verifying and spawning so another process cannot swap the
        // installer between hash completion and elevated execution.
        opts.share_mode(0x0000_0001 | 0x0000_0004); // FILE_SHARE_READ | FILE_SHARE_DELETE
    }
    let file = opts
        .open(path)
        .map_err(|e| format!("Failed to reopen staged installer: {e}"))?;
    let mut reader = BufReader::with_capacity(64 * 1024, &file);
    let mut hasher = Sha256::new();
    let mut total: u64 = 0;
    let mut buf = [0u8; 16 * 1024];
    loop {
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Failed to hash staged installer: {e}"))?;
        if n == 0 {
            break;
        }
        total = total.saturating_add(n as u64);
        if total > MAX_INSTALLER_BYTES as u64 {
            return Err(String::from("Staged installer exceeds size cap."));
        }
        hasher.update(&buf[..n]);
    }
    let actual = hasher.finalize();
    if !bool::from(actual[..].ct_eq(expected)) {
        return Err(String::from(
            "Staged installer failed pre-launch SHA-256 verification.",
        ));
    }
    Ok(file)
}

fn launch_verified_installer_blocking(staged: &StagedInstaller) -> Result<(), LaunchError> {
    verify_staged_file_safety(&staged.dir, &staged.path).map_err(|msg| LaunchError {
        message: msg,
        integrity_failure: true,
    })?;
    let _write_lock_guard = verify_file_sha256_constant_time(&staged.path, &staged.sha256)
        .map_err(|msg| LaunchError {
            message: msg,
            integrity_failure: true,
        })?;

    match Command::new(&staged.path).args(INSTALLER_ARGS).spawn() {
        Ok(_child) => Ok(()),
        #[cfg(windows)]
        Err(err) if err.raw_os_error() == Some(740) => {
            // ERROR_ELEVATION_REQUIRED: installer manifest specifies `PrivilegesRequired=admin`.
            // Use ShellExecuteW("runas") directly (no cmd.exe / PowerShell / shell interpreter).
            launch_elevated_windows(&staged.path, &staged.dir).map_err(|msg| LaunchError {
                message: msg,
                integrity_failure: false,
            })
        }
        Err(err) => Err(LaunchError {
            message: format!("Failed to start installer: {err}"),
            integrity_failure: false,
        }),
    }
}

#[cfg(windows)]
fn launch_elevated_windows(path: &Path, work_dir: &Path) -> Result<(), String> {
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt as _;
    use std::ptr;

    use windows_sys::Win32::UI::Shell::ShellExecuteW;
    use windows_sys::Win32::UI::WindowsAndMessaging::SW_SHOWNORMAL;
    use windows_sys::core::w;

    fn os_to_wide_nul(s: &OsStr) -> Vec<u16> {
        s.encode_wide()
            .filter(|&c| c != 0)
            .chain(std::iter::once(0))
            .collect()
    }

    let wide_path = os_to_wide_nul(path.as_os_str());
    let wide_params = os_to_wide_nul(OsStr::new(
        "/SILENT /CLOSEAPPLICATIONS /NORESTART /RELAUNCH=1",
    ));
    let wide_dir = os_to_wide_nul(work_dir.as_os_str());
    // SAFETY: All wide string pointers refer to valid NUL-terminated UTF-16 buffers that stay
    // alive for the synchronous `ShellExecuteW` call. No shell interpreter is invoked.
    let rc = unsafe {
        ShellExecuteW(
            ptr::null_mut(),
            w!("runas"),
            wide_path.as_ptr(),
            wide_params.as_ptr(),
            wide_dir.as_ptr(),
            SW_SHOWNORMAL,
        )
    };
    if (rc as isize) > 32 {
        Ok(())
    } else {
        Err(String::from(
            "Administrator permission was declined or the installer could not start.",
        ))
    }
}

/// Returns `true` only if `name` matches `flippad-update-<canonical-uuid>`.
pub fn is_flippad_update_dir_name(name: &str) -> bool {
    let Some(suffix) = name.strip_prefix(UPDATE_DIR_PREFIX) else {
        return false;
    };
    suffix.len() == 36 && Uuid::parse_str(suffix).is_ok()
}

/// Removes stale `flippad-update-<uuid>` directories older than `max_age` directly under `temp_root`.
pub fn cleanup_stale_update_dirs(temp_root: &Path, max_age: Duration, skip_dir: Option<&Path>) {
    cleanup_stale_update_dirs_for_version(temp_root, max_age, None, skip_dir);
}

/// Removes `flippad-update-<uuid>` directories directly under `temp_root` if either:
/// - they contain a valid `flippad-version.txt` whose semver is `<= current_version`
///   (meaning that update or a newer one is already installed), or
/// - they are older than `max_age` (aborted/orphaned downloads).
pub fn cleanup_stale_update_dirs_for_version(
    temp_root: &Path,
    max_age: Duration,
    current_version: Option<&str>,
    skip_dir: Option<&Path>,
) {
    let Ok(entries) = fs::read_dir(temp_root) else {
        return;
    };
    let current_ver = current_version.and_then(parse_semver);
    let now = SystemTime::now();
    for entry in entries.flatten() {
        let name = entry.file_name();
        let Some(name_str) = name.to_str() else {
            continue;
        };
        if !is_flippad_update_dir_name(name_str) {
            continue;
        }
        let path = entry.path();
        if skip_dir.is_some_and(|s| s == path.as_path()) {
            continue;
        }
        let Ok(meta) = fs::symlink_metadata(&path) else {
            continue;
        };
        if !meta.file_type().is_dir() || meta.file_type().is_symlink() {
            continue;
        }
        let already_installed = current_ver.is_some_and(|cur| {
            let marker = path.join(UPDATE_DIR_VERSION_FILE);
            let Ok(m_meta) = fs::symlink_metadata(&marker) else {
                return false;
            };
            if !m_meta.file_type().is_file() || m_meta.file_type().is_symlink() || m_meta.len() > 64
            {
                return false;
            }
            fs::read_to_string(&marker)
                .ok()
                .and_then(|s| parse_semver(s.trim()))
                .is_some_and(|staged_ver| staged_ver <= cur)
        });
        if already_installed {
            let _ = fs::remove_dir_all(&path);
            continue;
        }
        let Ok(modified) = meta.modified() else {
            continue;
        };
        let Ok(age) = now.duration_since(modified) else {
            continue;
        };
        if age > max_age {
            let _ = fs::remove_dir_all(&path);
        }
    }
}

/// Loads `<data_dir>/updater.json`, falling back safely to default `Notify` mode on any error.
pub fn load_updater_config(path: &Path) -> UpdaterConfigFile {
    let Ok(raw) = fs::read_to_string(path) else {
        return UpdaterConfigFile::default();
    };
    let Ok(val) = serde_json::from_str::<Value>(&raw) else {
        eprintln!(
            "[updater] Corrupt config at {}; falling back to notify mode.",
            path.display()
        );
        return UpdaterConfigFile::default();
    };
    let mode = val
        .get("mode")
        .and_then(Value::as_str)
        .and_then(UpdateMode::parse)
        .unwrap_or(UpdateMode::Notify);
    let last_checked_at = val
        .get("lastCheckedAt")
        .and_then(Value::as_str)
        .map(str::trim)
        .filter(|s| !s.is_empty() && s.len() <= 64)
        .map(str::to_string);
    UpdaterConfigFile {
        mode,
        last_checked_at,
    }
}

/// Atomically writes `<data_dir>/updater.json` via temp file + rename.
pub fn save_updater_config(path: &Path, cfg: &UpdaterConfigFile) -> Result<(), String> {
    let bytes = serde_json::to_vec_pretty(cfg)
        .map_err(|e| format!("Failed to serialize updater config: {e}"))?;
    atomic_write_json(path, &bytes).map_err(|e| format!("Failed to write updater config: {e}"))
}

/// Parses a strict `major.minor.patch` version (optional single leading `v`/`V`).
/// Rejects empty, negative, leading-zero, overflow, and prerelease/build suffixes.
pub fn parse_semver(raw: &str) -> Option<SemVer> {
    let trimmed = raw.trim();
    let without_v = trimmed
        .strip_prefix('v')
        .or_else(|| trimmed.strip_prefix('V'))
        .unwrap_or(trimmed);
    if without_v.is_empty() {
        return None;
    }
    let mut parts = without_v.split('.');
    let major = parse_semver_component(parts.next()?)?;
    let minor = parse_semver_component(parts.next()?)?;
    let patch = parse_semver_component(parts.next()?)?;
    if parts.next().is_some() {
        return None;
    }
    Some(SemVer {
        major,
        minor,
        patch,
    })
}

fn parse_semver_component(part: &str) -> Option<u64> {
    if part.is_empty() || !part.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    if part.len() > 1 && part.starts_with('0') {
        return None;
    }
    part.parse::<u64>().ok()
}

/// Returns `true` iff both inputs are valid strict semver strings and `remote > current`.
pub fn is_newer(remote: &str, current: &str) -> bool {
    match (parse_semver(remote), parse_semver(current)) {
        (Some(r), Some(c)) => r > c,
        _ => false,
    }
}

fn normalize_version_label(raw: &str) -> String {
    parse_semver(raw)
        .map(SemVer::to_version_string)
        .unwrap_or_else(|| raw.trim().trim_start_matches(['v', 'V']).to_string())
}

/// Validates an HTTPS download/redirect URL against the strict GitHub host allowlist.
pub fn validate_download_url(raw: &str) -> Result<ValidatedUrl, String> {
    validate_https_url(raw, ALLOWED_DOWNLOAD_HOSTS)
}

fn validate_api_url(raw: &str) -> Result<ValidatedUrl, String> {
    validate_https_url(raw, &[API_HOST])
}

fn validate_https_url(raw: &str, allowed_hosts: &[&str]) -> Result<ValidatedUrl, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty()
        || trimmed.contains('\r')
        || trimmed.contains('\n')
        || trimmed.contains('\0')
        || trimmed.contains('\\')
        || trimmed.bytes().any(|b| b <= 0x20 || b == 0x7F)
    {
        return Err(String::from("Invalid or unsafe URL characters."));
    }
    let Some(rest) = trimmed
        .get(..8)
        .filter(|s| s.eq_ignore_ascii_case("https://"))
        .and_then(|_| trimmed.get(8..))
    else {
        return Err(String::from("Only HTTPS URLs are allowed."));
    };

    let split_idx = rest.find(['/', '?', '#']).unwrap_or(rest.len());
    let authority = &rest[..split_idx];
    let tail = &rest[split_idx..];

    if authority.is_empty() || authority.contains('@') {
        return Err(String::from("URL authority is empty or contains userinfo."));
    }
    if authority.contains('[') || authority.contains(']') {
        return Err(String::from("IPv6 literal hosts are not allowed."));
    }

    let host_raw = match authority.split_once(':') {
        Some((h, port_str)) => {
            if port_str != "443" {
                return Err(String::from("Only default HTTPS port 443 is allowed."));
            }
            h
        }
        None => authority,
    };
    let host_lower = host_raw.to_ascii_lowercase();
    if host_lower.is_empty() || host_lower.parse::<IpAddr>().is_ok() {
        return Err(String::from("IP literal or empty hosts are not allowed."));
    }
    let Some(&canonical_host) = allowed_hosts
        .iter()
        .find(|&&allowed| allowed == host_lower.as_str())
    else {
        return Err(format!(
            "Host '{host_lower}' is not in the update allowlist."
        ));
    };

    let without_fragment = tail.split('#').next().unwrap_or("");
    let target = if without_fragment.is_empty() {
        String::from("/")
    } else if without_fragment.starts_with('?') {
        format!("/{without_fragment}")
    } else {
        without_fragment.to_string()
    };

    if canonical_host == "github.com"
        && !target.starts_with("/saisasi2008/flippad/releases/download/")
    {
        return Err(String::from(
            "github.com download URL must point to saisasi2008/flippad release assets.",
        ));
    }

    Ok(ValidatedUrl {
        host: canonical_host.to_string(),
        port: 443,
        target,
    })
}

fn resolve_redirect_url(current: &ValidatedUrl, location: &str) -> Result<ValidatedUrl, String> {
    let loc = location.trim();
    if loc.is_empty() {
        return Err(String::from("Empty redirect Location header."));
    }
    if loc.starts_with('/') && !loc.starts_with("//") {
        let joined = format!("https://{}{loc}", current.host);
        return validate_download_url(&joined);
    }
    validate_download_url(loc)
}

/// Verifies a detached ECDSA-SHA256 ASN.1 DER signature over raw `SHA256SUMS.txt` bytes
/// against a pinned P-256 SPKI public key (base64). Accepts either raw DER signature bytes
/// (as emitted by `openssl dgst -sha256 -sign`) or base64-encoded DER bytes.
pub fn verify_checksums_signature(
    sums_bytes: &[u8],
    sig_bytes: &[u8],
    pubkey_spki_b64: &str,
) -> Result<(), String> {
    if sums_bytes.is_empty() {
        return Err(String::from("SHA256SUMS.txt is empty."));
    }
    if sig_bytes.is_empty() {
        return Err(String::from("SHA256SUMS.txt.sig is empty."));
    }
    let pub_der = BASE64_STD
        .decode(pubkey_spki_b64.trim())
        .map_err(|_| String::from("Invalid pinned release signing public key."))?;
    let pub_key = PublicKey::from_public_key_der(&pub_der)
        .map_err(|_| String::from("Invalid pinned P-256 release signing key."))?;
    let verifier = VerifyingKey::from(&pub_key);

    let der_owned;
    let der_slice = if sig_bytes.first() == Some(&0x30) {
        sig_bytes
    } else if let Ok(text) = std::str::from_utf8(sig_bytes) {
        let compact: String = text.chars().filter(|c| !c.is_ascii_whitespace()).collect();
        der_owned = BASE64_STD
            .decode(compact)
            .map_err(|_| String::from("Release checksum signature is not valid DER or base64."))?;
        &der_owned
    } else {
        return Err(String::from("Release checksum signature is malformed."));
    };

    let sig = DerSignature::from_bytes(der_slice)
        .map_err(|_| String::from("Release checksum signature is not valid ASN.1 DER."))?;
    verifier.verify(sums_bytes, &sig).map_err(|_| {
        String::from("Release checksum signature verification failed (tampered or untrusted key).")
    })
}

/// Verifies the signed manifest comment headers at the top of `SHA256SUMS.txt`
/// (Contract #6) to block signed-asset rollback and expired releases:
/// - `# flippad-product: flippad`
/// - `# flippad-version: <X.Y.Z>` (must match `expected_version` and be strictly newer than `current_version`)
/// - `# flippad-created: <RFC3339 UTC>` (must be valid timestamp)
/// - `# flippad-expires: <RFC3339 UTC>` (must be >= `now_epoch_ms`)
pub fn verify_sha256sums_manifest(
    contents: &str,
    expected_version: &str,
    current_version: &str,
    now_epoch_ms: i64,
) -> Result<(), String> {
    let mut product: Option<&str> = None;
    let mut version: Option<&str> = None;
    let mut created: Option<&str> = None;
    let mut expires: Option<&str> = None;

    for raw_line in contents.lines() {
        let line = raw_line.trim_end_matches('\r').trim();
        let Some(comment) = line.strip_prefix('#') else {
            continue;
        };
        let Some((k, v)) = comment.split_once(':') else {
            continue;
        };
        let key = k.trim().to_ascii_lowercase();
        let val = v.trim();
        match key.as_str() {
            "flippad-product" => product = Some(val),
            "flippad-version" => version = Some(val),
            "flippad-created" => created = Some(val),
            "flippad-expires" => expires = Some(val),
            _ => {}
        }
    }

    if product != Some("flippad") {
        return Err(String::from(
            "Signed SHA256SUMS.txt missing valid '# flippad-product: flippad' header.",
        ));
    }
    let Some(manifest_ver) = version else {
        return Err(String::from(
            "Signed SHA256SUMS.txt missing '# flippad-version' header.",
        ));
    };
    let manifest_sv = parse_semver(manifest_ver)
        .ok_or_else(|| String::from("Signed SHA256SUMS.txt version header is invalid semver."))?;
    let expected_sv = parse_semver(expected_version)
        .ok_or_else(|| String::from("Expected release version is invalid semver."))?;
    if manifest_sv != expected_sv {
        return Err(format!(
            "Signed SHA256SUMS.txt version ({}) does not match release version ({}).",
            manifest_sv.to_version_string(),
            expected_sv.to_version_string()
        ));
    }
    if !is_newer(&manifest_sv.to_version_string(), current_version) {
        return Err(String::from(
            "Signed SHA256SUMS.txt version is not newer than installed version (rollback blocked).",
        ));
    }
    let created_str = created
        .ok_or_else(|| String::from("Signed SHA256SUMS.txt missing '# flippad-created' header."))?;
    let created_ms = parse_iso8601_utc_ms(created_str)
        .ok_or_else(|| String::from("Signed SHA256SUMS.txt '# flippad-created' is invalid."))?;
    let expires_str = expires
        .ok_or_else(|| String::from("Signed SHA256SUMS.txt missing '# flippad-expires' header."))?;
    let expires_ms = parse_iso8601_utc_ms(expires_str)
        .ok_or_else(|| String::from("Signed SHA256SUMS.txt '# flippad-expires' is invalid."))?;
    if expires_ms <= created_ms {
        return Err(String::from(
            "Signed SHA256SUMS.txt expiry must be after creation time.",
        ));
    }
    if now_epoch_ms > expires_ms {
        return Err(String::from("Signed SHA256SUMS.txt manifest has expired."));
    }
    Ok(())
}

/// Parses a GNU `SHA256SUMS.txt` file and returns the exact 32-byte digest for `target_filename`.
pub fn parse_sha256sums(contents: &str, target_filename: &str) -> Result<[u8; 32], String> {
    let mut found: Option<[u8; 32]> = None;
    for raw_line in contents.lines() {
        let line = raw_line.trim_end_matches('\r').trim_start();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let Some(ws_pos) = line.find([' ', '\t']) else {
            continue;
        };
        let hash_hex = &line[..ws_pos];
        let rest = line[ws_pos..].trim_start_matches([' ', '\t']);
        let name = rest.strip_prefix('*').unwrap_or(rest);
        if name != target_filename {
            continue;
        }
        if hash_hex.len() != 64 || !hash_hex.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(format!("Invalid SHA-256 hex entry for {target_filename}."));
        }
        let decoded = hex::decode(hash_hex)
            .map_err(|_| format!("Failed to decode SHA-256 hex for {target_filename}."))?;
        let digest: [u8; 32] = decoded
            .try_into()
            .map_err(|_| format!("Unexpected SHA-256 length for {target_filename}."))?;
        if found.is_some() {
            return Err(format!("Duplicate SHA-256 entry for {target_filename}."));
        }
        found = Some(digest);
    }
    found.ok_or_else(|| format!("Missing SHA-256 entry for {target_filename}."))
}

fn sanitize_release_notes(raw: Option<&str>) -> Option<String> {
    let text = raw?;
    let normalized = text.replace("\r\n", "\n").replace('\r', "\n");
    let cleaned: String = normalized
        .chars()
        .filter(|&c| c == '\n' || c == '\t' || !c.is_control())
        .collect();
    let trimmed = cleaned.trim();
    if trimmed.is_empty() {
        return None;
    }
    let char_count = trimmed.chars().count();
    if char_count <= MAX_RELEASE_NOTES_CHARS {
        Some(trimmed.to_string())
    } else {
        let mut out: String = trimmed.chars().take(MAX_RELEASE_NOTES_CHARS - 1).collect();
        out.push('…');
        Some(out)
    }
}

fn sanitize_release_url(raw: Option<&str>) -> Option<String> {
    let url = raw?.trim();
    if url.starts_with(REPO_URL_PREFIX)
        && !url.contains('@')
        && !url.contains("..")
        && !url.contains('\\')
        && !url.bytes().any(|b| b <= 0x20 || b == 0x7F)
    {
        Some(url.to_string())
    } else {
        None
    }
}

fn parse_release_json(raw: &[u8], current_version: &str) -> Result<Option<PendingRelease>, String> {
    let val: Value =
        serde_json::from_slice(raw).map_err(|_| String::from("Invalid release JSON payload."))?;
    if val.get("draft").and_then(Value::as_bool) == Some(true)
        || val.get("prerelease").and_then(Value::as_bool) == Some(true)
    {
        return Ok(None);
    }
    let tag_name = val
        .get("tag_name")
        .and_then(Value::as_str)
        .ok_or_else(|| String::from("Release metadata missing tag_name."))?;
    let remote_semver =
        parse_semver(tag_name).ok_or_else(|| String::from("Release tag is not valid semver."))?;
    let remote_str = remote_semver.to_version_string();
    if !is_newer(&remote_str, current_version) {
        return Ok(None);
    }

    let assets = val
        .get("assets")
        .and_then(Value::as_array)
        .ok_or_else(|| String::from("Release metadata missing assets list."))?;

    let mut installer_url: Option<ValidatedUrl> = None;
    let mut installer_size: Option<u64> = None;
    let mut checksums_url: Option<ValidatedUrl> = None;
    let mut checksums_sig_url: Option<ValidatedUrl> = None;

    for asset in assets {
        let Some(name) = asset.get("name").and_then(Value::as_str) else {
            continue;
        };
        if name == INSTALLER_ASSET_NAME {
            let dl_url = asset
                .get("browser_download_url")
                .and_then(Value::as_str)
                .ok_or_else(|| String::from("Installer asset missing download URL."))?;
            let size = asset.get("size").and_then(Value::as_u64);
            if let Some(sz) = size
                && (sz == 0 || sz > MAX_INSTALLER_BYTES as u64)
            {
                return Err(String::from("Installer asset size exceeds limit."));
            }
            installer_url = Some(validate_download_url(dl_url)?);
            installer_size = size;
        } else if name == CHECKSUMS_ASSET_NAME {
            let dl_url = asset
                .get("browser_download_url")
                .and_then(Value::as_str)
                .ok_or_else(|| String::from("Checksums asset missing download URL."))?;
            if let Some(sz) = asset.get("size").and_then(Value::as_u64)
                && (sz == 0 || sz > MAX_CHECKSUMS_BYTES as u64)
            {
                return Err(String::from("Checksums asset size exceeds limit."));
            }
            checksums_url = Some(validate_download_url(dl_url)?);
        } else if name == CHECKSUMS_SIG_ASSET_NAME {
            let dl_url = asset
                .get("browser_download_url")
                .and_then(Value::as_str)
                .ok_or_else(|| String::from("Checksums signature asset missing download URL."))?;
            if let Some(sz) = asset.get("size").and_then(Value::as_u64)
                && (sz == 0 || sz > MAX_CHECKSUMS_SIG_BYTES as u64)
            {
                return Err(String::from(
                    "Checksums signature asset size exceeds limit.",
                ));
            }
            checksums_sig_url = Some(validate_download_url(dl_url)?);
        }
    }

    let installer_url = installer_url
        .ok_or_else(|| format!("Release v{remote_str} is missing {INSTALLER_ASSET_NAME}."))?;
    let checksums_url = checksums_url
        .ok_or_else(|| format!("Release v{remote_str} is missing {CHECKSUMS_ASSET_NAME}."))?;
    let checksums_sig_url = checksums_sig_url
        .ok_or_else(|| format!("Release v{remote_str} is missing {CHECKSUMS_SIG_ASSET_NAME}."))?;

    Ok(Some(PendingRelease {
        version: remote_str,
        release_url: sanitize_release_url(val.get("html_url").and_then(Value::as_str)),
        release_notes: sanitize_release_notes(val.get("body").and_then(Value::as_str)),
        installer_url,
        installer_size,
        checksums_url,
        checksums_sig_url,
    }))
}

/// Decodes an HTTP/1.1 `Transfer-Encoding: chunked` body up to `max_bytes`.
pub fn decode_chunked_body(raw: &[u8], max_bytes: usize) -> Result<Vec<u8>, String> {
    let mut reader = BufReader::new(io::Cursor::new(raw));
    let mut out = Vec::new();
    let mut noop = |_n: u64| {};
    stream_chunked_to_writer(&mut reader, &mut out, max_bytes, &mut noop, &|| false)?;
    Ok(out)
}

fn read_line_crlf_capped<R: io::BufRead>(
    reader: &mut R,
    max_len: usize,
) -> Result<Option<String>, String> {
    let mut bytes = Vec::new();
    loop {
        let avail = reader
            .fill_buf()
            .map_err(|e| format!("Failed reading HTTP stream: {e}"))?;
        if avail.is_empty() {
            if bytes.is_empty() {
                return Ok(None);
            }
            return Err(String::from("Unexpected EOF while reading HTTP line."));
        }
        if let Some(pos) = avail.iter().position(|&b| b == b'\n') {
            if bytes.len().saturating_add(pos + 1) > max_len {
                return Err(String::from("HTTP line exceeds maximum length."));
            }
            bytes.extend_from_slice(&avail[..=pos]);
            reader.consume(pos + 1);
            break;
        }
        if bytes.len().saturating_add(avail.len()) > max_len {
            return Err(String::from("HTTP line exceeds maximum length."));
        }
        bytes.extend_from_slice(avail);
        let len = avail.len();
        reader.consume(len);
    }
    if bytes.len() < 2 || bytes[bytes.len() - 2] != b'\r' || bytes[bytes.len() - 1] != b'\n' {
        return Err(String::from("Malformed HTTP CRLF line ending."));
    }
    bytes.truncate(bytes.len() - 2);
    String::from_utf8(bytes)
        .map(Some)
        .map_err(|_| String::from("Non-UTF-8 HTTP line."))
}

fn stream_chunked_to_writer<R, W>(
    reader: &mut R,
    writer: &mut W,
    max_bytes: usize,
    on_progress: &mut dyn FnMut(u64),
    cancel: &dyn Fn() -> bool,
) -> Result<u64, String>
where
    R: io::BufRead,
    W: io::Write,
{
    let mut total: u64 = 0;
    let mut buf = [0u8; 16 * 1024];
    loop {
        if cancel() {
            return Err(String::from("Download cancelled."));
        }
        let line = read_line_crlf_capped(reader, MAX_CHUNK_LINE_BYTES)?
            .ok_or_else(|| String::from("Unexpected EOF reading chunk size."))?;
        let size_token = line.split(';').next().unwrap_or("").trim();
        if size_token.is_empty() || !size_token.bytes().all(|b| b.is_ascii_hexdigit()) {
            return Err(String::from("Invalid chunk size encoding."));
        }
        let chunk_len = usize::from_str_radix(size_token, 16)
            .map_err(|_| String::from("Chunk size overflow."))?;

        if chunk_len == 0 {
            let mut trailer_count = 0usize;
            loop {
                match read_line_crlf_capped(reader, MAX_CHUNK_LINE_BYTES)? {
                    Some(trailer) if trailer.is_empty() => break,
                    Some(_) => {
                        trailer_count += 1;
                        if trailer_count > MAX_TRAILER_LINES {
                            return Err(String::from("Too many chunked trailer headers."));
                        }
                    }
                    None => break,
                }
            }
            return Ok(total);
        }

        if total.saturating_add(chunk_len as u64) > max_bytes as u64 {
            return Err(String::from("Response body exceeds maximum allowed size."));
        }

        let mut remaining = chunk_len;
        while remaining > 0 {
            if cancel() {
                return Err(String::from("Download cancelled."));
            }
            let want = remaining.min(buf.len());
            let n = reader
                .read(&mut buf[..want])
                .map_err(|e| format!("Failed reading chunk body: {e}"))?;
            if n == 0 {
                return Err(String::from("Unexpected EOF inside chunk body."));
            }
            writer
                .write_all(&buf[..n])
                .map_err(|e| format!("Failed writing chunk body: {e}"))?;
            remaining -= n;
            total = total.saturating_add(n as u64);
            on_progress(total);
        }

        let mut crlf = [0u8; 2];
        reader
            .read_exact(&mut crlf)
            .map_err(|_| String::from("Missing CRLF after chunk body."))?;
        if crlf != *b"\r\n" {
            return Err(String::from("Malformed CRLF after chunk body."));
        }
    }
}

fn stream_content_length_to_writer<R, W>(
    reader: &mut R,
    writer: &mut W,
    expected_len: usize,
    on_progress: &mut dyn FnMut(u64),
    cancel: &dyn Fn() -> bool,
) -> Result<u64, String>
where
    R: Read,
    W: io::Write,
{
    let mut remaining = expected_len;
    let mut total: u64 = 0;
    let mut buf = [0u8; 16 * 1024];
    while remaining > 0 {
        if cancel() {
            return Err(String::from("Download cancelled."));
        }
        let want = remaining.min(buf.len());
        let n = reader
            .read(&mut buf[..want])
            .map_err(|e| format!("Failed reading HTTP body: {e}"))?;
        if n == 0 {
            return Err(String::from(
                "Connection closed before Content-Length completed.",
            ));
        }
        writer
            .write_all(&buf[..n])
            .map_err(|e| format!("Failed writing HTTP body: {e}"))?;
        remaining -= n;
        total = total.saturating_add(n as u64);
        on_progress(total);
    }
    Ok(total)
}

fn stream_eof_to_writer<R, W>(
    reader: &mut R,
    writer: &mut W,
    max_bytes: usize,
    on_progress: &mut dyn FnMut(u64),
    cancel: &dyn Fn() -> bool,
) -> Result<u64, String>
where
    R: Read,
    W: io::Write,
{
    let mut total: u64 = 0;
    let mut buf = [0u8; 16 * 1024];
    loop {
        if cancel() {
            return Err(String::from("Download cancelled."));
        }
        let n = reader
            .read(&mut buf)
            .map_err(|e| format!("Failed reading HTTP body: {e}"))?;
        if n == 0 {
            return Ok(total);
        }
        if total.saturating_add(n as u64) > max_bytes as u64 {
            return Err(String::from("Response body exceeds maximum allowed size."));
        }
        writer
            .write_all(&buf[..n])
            .map_err(|e| format!("Failed writing HTTP body: {e}"))?;
        total = total.saturating_add(n as u64);
        on_progress(total);
    }
}

fn read_response_headers<R: io::BufRead>(
    reader: &mut R,
    cancel: &dyn Fn() -> bool,
) -> Result<(u16, HashMap<String, String>), String> {
    if cancel() {
        return Err(String::from("Update request cancelled or timed out."));
    }
    let status_line =
        read_line_crlf_capped(reader, 4096)?.ok_or_else(|| String::from("Empty HTTP response."))?;
    let mut parts = status_line.split_whitespace();
    let version = parts
        .next()
        .ok_or_else(|| String::from("Missing HTTP version."))?;
    if !version.starts_with("HTTP/1.") {
        return Err(format!("Unsupported HTTP version: {version}"));
    }
    let code_str = parts
        .next()
        .ok_or_else(|| String::from("Missing HTTP status code."))?;
    let status_code = code_str
        .parse::<u16>()
        .map_err(|_| String::from("Invalid HTTP status code."))?;

    let mut total_bytes = status_line.len() + 2;
    let mut headers = HashMap::new();
    loop {
        if cancel() {
            return Err(String::from("Update request cancelled or timed out."));
        }
        let line = read_line_crlf_capped(reader, 8192)?
            .ok_or_else(|| String::from("Unexpected EOF in HTTP headers."))?;
        total_bytes = total_bytes.saturating_add(line.len() + 2);
        if total_bytes > MAX_RESPONSE_HEADER_BYTES {
            return Err(String::from("HTTP response headers exceed limit."));
        }
        if line.is_empty() {
            break;
        }
        let Some((name, val)) = line.split_once(':') else {
            return Err(String::from("Malformed HTTP response header line."));
        };
        let key = name.trim().to_ascii_lowercase();
        let value = val.trim().to_string();
        if matches!(
            key.as_str(),
            "content-length" | "transfer-encoding" | "location"
        ) && headers.contains_key(&key)
        {
            return Err(format!("Duplicate '{key}' header in HTTP response."));
        }
        headers.insert(key, value);
    }
    Ok((status_code, headers))
}

fn https_get_api_bytes(
    api_url: &str,
    current_version: &str,
    max_bytes: usize,
    overall_timeout: Duration,
    cancel: &dyn Fn() -> bool,
) -> Result<Vec<u8>, String> {
    let initial = validate_api_url(api_url)?;
    let mut out = Vec::new();
    let mut noop = |_d: u64, _t: Option<u64>| {};
    https_get_with_redirects(
        initial,
        current_version,
        "application/vnd.github+json",
        max_bytes,
        overall_timeout,
        &mut out,
        &mut noop,
        cancel,
    )?;
    Ok(out)
}

fn https_get_bytes(
    url: &ValidatedUrl,
    current_version: &str,
    accept: &str,
    max_bytes: usize,
    overall_timeout: Duration,
    cancel: &dyn Fn() -> bool,
) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    let mut noop = |_d: u64, _t: Option<u64>| {};
    https_get_with_redirects(
        url.clone(),
        current_version,
        accept,
        max_bytes,
        overall_timeout,
        &mut out,
        &mut noop,
        cancel,
    )?;
    Ok(out)
}

#[allow(clippy::too_many_arguments)]
fn https_get_to_writer<W: io::Write>(
    url: &ValidatedUrl,
    current_version: &str,
    accept: &str,
    max_bytes: usize,
    overall_timeout: Duration,
    writer: &mut W,
    on_progress: &mut dyn FnMut(u64, Option<u64>),
    cancel: &dyn Fn() -> bool,
) -> Result<u64, String> {
    https_get_with_redirects(
        url.clone(),
        current_version,
        accept,
        max_bytes,
        overall_timeout,
        writer,
        on_progress,
        cancel,
    )
}

/// Interleaves IPv4 and IPv6 addresses starting with the OS-preferred family so a broken
/// dual-stack family fails over quickly to the other family without burning all slots first.
fn interleave_addr_families(addrs: Vec<SocketAddr>) -> Vec<SocketAddr> {
    let Some(first) = addrs.first().copied() else {
        return addrs;
    };
    let prefer_v6 = first.is_ipv6();
    let mut primary = Vec::new();
    let mut secondary = Vec::new();
    for addr in addrs {
        if addr.is_ipv6() == prefer_v6 {
            primary.push(addr);
        } else {
            secondary.push(addr);
        }
    }
    let mut p = primary.into_iter();
    let mut s = secondary.into_iter();
    let mut out = Vec::new();
    loop {
        match (p.next(), s.next()) {
            (Some(a), Some(b)) => {
                out.push(a);
                out.push(b);
            }
            (Some(a), None) => {
                out.push(a);
                out.extend(p);
                break;
            }
            (None, Some(b)) => {
                out.push(b);
                out.extend(s);
                break;
            }
            (None, None) => break,
        }
    }
    out
}

/// Bounds each non-final connect attempt so one blackholed CDN IP cannot exhaust the entire
/// connect timeout before subsequent healthy addresses are tried.
fn per_addr_connect_timeout(remaining: Duration, addrs_left: usize) -> Duration {
    if addrs_left <= 1 {
        return remaining;
    }
    let fair_share = remaining / (addrs_left as u32);
    fair_share
        .min(HTTP_PER_ADDR_CONNECT_CAP)
        .min(remaining)
        .max(remaining.min(Duration::from_millis(1)))
}

fn connect_addrs_with_timeout<T, F>(
    host: &str,
    addrs: Vec<SocketAddr>,
    timeout: Duration,
    cancel: &dyn Fn() -> bool,
    mut connect_fn: F,
) -> Result<T, String>
where
    F: FnMut(&SocketAddr, Duration) -> io::Result<T>,
{
    if addrs.is_empty() {
        return Err(format!("No addresses resolved for {host}."));
    }
    let ordered = interleave_addr_families(addrs);
    let total = ordered.len();
    let deadline = Instant::now() + timeout;
    let mut saw_timeout = false;
    let mut last_err = String::from("Connection failed.");
    for (idx, addr) in ordered.iter().enumerate() {
        if cancel() {
            return Err(String::from("Update request cancelled."));
        }
        let remaining = deadline.saturating_duration_since(Instant::now());
        if remaining.is_zero() {
            return Err(format!("Timed out connecting to {host}."));
        }
        let attempt_timeout = per_addr_connect_timeout(remaining, total - idx);
        match connect_fn(addr, attempt_timeout) {
            Ok(conn) => return Ok(conn),
            Err(e) => {
                if e.kind() == io::ErrorKind::TimedOut {
                    saw_timeout = true;
                }
                last_err = e.to_string();
            }
        }
    }
    if saw_timeout {
        Err(format!("Timed out connecting to {host}."))
    } else {
        Err(format!("Failed to connect to {host}: {last_err}"))
    }
}

#[cfg(windows)]
fn connect_tcp_with_timeout(
    host: &str,
    port: u16,
    timeout: Duration,
    cancel: &dyn Fn() -> bool,
) -> Result<TcpStream, String> {
    let addrs: Vec<_> = (host, port)
        .to_socket_addrs()
        .map_err(|e| format!("DNS lookup failed for {host}: {e}"))?
        .collect();
    let stream =
        connect_addrs_with_timeout(host, addrs, timeout, cancel, |addr, attempt_timeout| {
            TcpStream::connect_timeout(addr, attempt_timeout)
        })?;
    let _ = stream.set_read_timeout(Some(HTTP_IO_TIMEOUT));
    let _ = stream.set_write_timeout(Some(HTTP_IO_TIMEOUT));
    let _ = stream.set_nodelay(true);
    Ok(stream)
}

#[cfg(windows)]
#[allow(clippy::too_many_arguments)]
fn https_get_with_redirects<W: io::Write>(
    initial_url: ValidatedUrl,
    current_version: &str,
    accept: &str,
    max_bytes: usize,
    overall_timeout: Duration,
    writer: &mut W,
    on_progress: &mut dyn FnMut(u64, Option<u64>),
    cancel: &dyn Fn() -> bool,
) -> Result<u64, String> {
    use schannel::schannel_cred::{Direction, Protocol, SchannelCred};
    use schannel::tls_stream::Builder as TlsBuilder;

    let deadline = Instant::now() + overall_timeout;
    let mut current = initial_url;

    for hop in 0..=MAX_REDIRECTS {
        if cancel() {
            return Err(String::from("Update request cancelled."));
        }
        if Instant::now() >= deadline {
            return Err(String::from("Update request timed out."));
        }

        let remaining_connect = deadline
            .saturating_duration_since(Instant::now())
            .min(HTTP_CONNECT_TIMEOUT);
        let tcp = connect_tcp_with_timeout(&current.host, current.port, remaining_connect, cancel)?;

        // Strict Windows SChannel TLS 1.2/1.3: verifies OS root trust chain and exact hostname via SNI.
        let mut cred_builder = SchannelCred::builder();
        cred_builder.enabled_protocols(&[Protocol::Tls12, Protocol::Tls13]);
        let cred = cred_builder
            .acquire(Direction::Outbound)
            .map_err(|e| format!("Failed to initialize Windows TLS credentials: {e}"))?;
        let mut tls_stream = TlsBuilder::new()
            .domain(&current.host)
            .use_sni(true)
            .connect(cred, tcp)
            .map_err(|e| format!("TLS handshake failed for {}: {e}", current.host))?;

        let safe_ua_ver: String = current_version
            .chars()
            .filter(|c| c.is_ascii_graphic() || *c == '.')
            .take(32)
            .collect();
        let req = format!(
            "GET {} HTTP/1.1\r\n\
             Host: {}\r\n\
             User-Agent: FlipPad-Companion/{}\r\n\
             Accept: {}\r\n\
             Accept-Encoding: identity\r\n\
             Connection: close\r\n\r\n",
            current.target, current.host, safe_ua_ver, accept
        );
        tls_stream
            .write_all(req.as_bytes())
            .map_err(|e| format!("Failed sending HTTPS request: {e}"))?;
        tls_stream
            .flush()
            .map_err(|e| format!("Failed flushing HTTPS request: {e}"))?;

        let deadline_cancel = || cancel() || Instant::now() >= deadline;
        let mut reader = BufReader::with_capacity(16 * 1024, tls_stream);
        let (status, headers) = read_response_headers(&mut reader, &deadline_cancel)?;

        if matches!(status, 301 | 302 | 303 | 307 | 308) {
            if hop == MAX_REDIRECTS {
                return Err(String::from("Too many redirects while contacting GitHub."));
            }
            let location = headers
                .get("location")
                .ok_or_else(|| String::from("Redirect response missing Location header."))?;
            current = resolve_redirect_url(&current, location)?;
            continue;
        }

        if status != 200 {
            return Err(format!("GitHub returned HTTP {status}."));
        }

        let has_te = headers.get("transfer-encoding");
        let has_cl = headers.get("content-length");
        if has_te.is_some() && has_cl.is_some() {
            return Err(String::from(
                "Ambiguous HTTP response framing (both Transfer-Encoding and Content-Length).",
            ));
        }

        if let Some(te) = has_te {
            if !te.eq_ignore_ascii_case("chunked") {
                return Err(format!("Unsupported Transfer-Encoding: {te}"));
            }
            on_progress(0, None);
            let mut progress_cb = |n: u64| on_progress(n, None);
            return stream_chunked_to_writer(
                &mut reader,
                writer,
                max_bytes,
                &mut progress_cb,
                &deadline_cancel,
            );
        }

        if let Some(cl_raw) = has_cl {
            if cl_raw.is_empty() || !cl_raw.bytes().all(|b| b.is_ascii_digit()) {
                return Err(String::from("Invalid Content-Length header."));
            }
            let content_len = cl_raw
                .parse::<usize>()
                .map_err(|_| String::from("Invalid Content-Length header."))?;
            if content_len > max_bytes {
                return Err(String::from("Response body exceeds maximum allowed size."));
            }
            let total_u64 = content_len as u64;
            on_progress(0, Some(total_u64));
            let mut progress_cb = |n: u64| on_progress(n, Some(total_u64));
            return stream_content_length_to_writer(
                &mut reader,
                writer,
                content_len,
                &mut progress_cb,
                &deadline_cancel,
            );
        }

        on_progress(0, None);
        let mut progress_cb = |n: u64| on_progress(n, None);
        return stream_eof_to_writer(
            &mut reader,
            writer,
            max_bytes,
            &mut progress_cb,
            &deadline_cancel,
        );
    }

    Err(String::from("Exceeded maximum redirect hops."))
}

#[cfg(not(windows))]
#[allow(clippy::too_many_arguments)]
fn https_get_with_redirects<W: io::Write>(
    _initial_url: ValidatedUrl,
    _current_version: &str,
    _accept: &str,
    _max_bytes: usize,
    _overall_timeout: Duration,
    _writer: &mut W,
    _on_progress: &mut dyn FnMut(u64, Option<u64>),
    _cancel: &dyn Fn() -> bool,
) -> Result<u64, String> {
    Err(String::from("unsupported on this OS"))
}

fn lock_unpoisoned<T>(mutex: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    mutex.lock().unwrap_or_else(|e| e.into_inner())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample_pending_release(version: &str) -> PendingRelease {
        PendingRelease {
            version: version.to_string(),
            release_url: Some(format!("{REPO_URL_PREFIX}releases/tag/v{version}")),
            release_notes: Some(String::from("Bug fixes")),
            installer_url: ValidatedUrl {
                host: String::from("github.com"),
                port: 443,
                target: format!(
                    "/saisasi2008/flippad/releases/download/v{version}/{INSTALLER_ASSET_NAME}"
                ),
            },
            installer_size: Some(4096),
            checksums_url: ValidatedUrl {
                host: String::from("github.com"),
                port: 443,
                target: format!(
                    "/saisasi2008/flippad/releases/download/v{version}/{CHECKSUMS_ASSET_NAME}"
                ),
            },
            checksums_sig_url: ValidatedUrl {
                host: String::from("github.com"),
                port: 443,
                target: format!(
                    "/saisasi2008/flippad/releases/download/v{version}/{CHECKSUMS_SIG_ASSET_NAME}"
                ),
            },
        }
    }

    #[test]
    fn parse_semver_and_is_newer_edge_cases() {
        assert_eq!(
            parse_semver("1.0.3"),
            Some(SemVer {
                major: 1,
                minor: 0,
                patch: 3
            })
        );
        assert_eq!(
            parse_semver("v1.10.0"),
            Some(SemVer {
                major: 1,
                minor: 10,
                patch: 0
            })
        );
        assert_eq!(
            parse_semver(" V2.3.4 "),
            Some(SemVer {
                major: 2,
                minor: 3,
                patch: 4
            })
        );

        assert!(is_newer("v1.0.4", "1.0.3"));
        assert!(is_newer("1.10.0", "1.2.0"));
        assert!(is_newer("2.0.0", "1.99.99"));
        assert!(!is_newer("1.0.3", "1.0.3"));
        assert!(!is_newer("1.0.2", "1.0.3"));
        assert!(!is_newer("1.0.4-beta.1", "1.0.3"));
        assert!(!is_newer("1.0.4+build.1", "1.0.3"));

        for bad in [
            "",
            "v",
            "vv1.0.3",
            "1.0",
            "1.0.3.4",
            "-1.0.0",
            "1.-2.3",
            "+1.0.0",
            "01.0.3",
            "1.02.3",
            "99999999999999999999999999.0.0",
            "1.0.3-alpha",
            "1.0.3+meta",
            "abc",
        ] {
            assert_eq!(parse_semver(bad), None, "expected None for {bad:?}");
        }
    }

    #[test]
    fn parse_sha256sums_handles_formats_and_rejects_bad_entries() {
        let lower_hex = "a".repeat(64);
        let upper_hex = "B".repeat(64);
        let sample = format!(
            "# comment\n\
             {lower_hex}  {INSTALLER_ASSET_NAME}\n\
             {upper_hex} *other-file.exe\n"
        );
        assert_eq!(
            parse_sha256sums(&sample, INSTALLER_ASSET_NAME),
            Ok([0xAAu8; 32])
        );
        assert_eq!(
            parse_sha256sums(&sample, "other-file.exe"),
            Ok([0xBBu8; 32])
        );
        assert!(parse_sha256sums(&sample, "missing.exe").is_err());

        let short_hex = "a".repeat(63);
        assert!(
            parse_sha256sums(
                &format!("{short_hex}  {INSTALLER_ASSET_NAME}\n"),
                INSTALLER_ASSET_NAME
            )
            .is_err()
        );
        let non_hex = "z".repeat(64);
        assert!(
            parse_sha256sums(
                &format!("{non_hex}  {INSTALLER_ASSET_NAME}\n"),
                INSTALLER_ASSET_NAME
            )
            .is_err()
        );
        let dup =
            format!("{lower_hex}  {INSTALLER_ASSET_NAME}\n{upper_hex} *{INSTALLER_ASSET_NAME}\n");
        assert!(parse_sha256sums(&dup, INSTALLER_ASSET_NAME).is_err());
    }

    #[test]
    fn validate_download_url_enforces_strict_allowlist() {
        let ok_hosts = [
            "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/FlipPad-Rust-Setup-x64.exe",
            "https://GITHUB.COM:443/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt",
            "https://objects.githubusercontent.com/github-production-release-asset/abc?X=1#frag",
            "https://release-assets.githubusercontent.com/a/b",
            "https://github-releases.githubusercontent.com/a/b",
        ];
        for url in ok_hosts {
            assert!(
                validate_download_url(url).is_ok(),
                "expected allowed URL: {url}"
            );
        }

        let bad_urls = [
            "https://github.com/evil/repo/releases/download/v1.0.4/FlipPad-Rust-Setup-x64.exe",
            "http://github.com/saisasi2008/flippad/releases/download/v1.0.4/FlipPad-Rust-Setup-x64.exe",
            "https://api.github.com/repos/saisasi2008/flippad/releases/latest",
            "https://github.com.evil.com/file.exe",
            "https://evilgithub.com/file.exe",
            "https://sub.github.com/file.exe",
            "https://127.0.0.1/file.exe",
            "https://192.168.1.10/file.exe",
            "https://[::1]/file.exe",
            "https://user:pass@github.com/file.exe",
            "https://github.com@evil.com/file.exe",
            "https://github.com:8443/file.exe",
            "https://github.com:80/file.exe",
            "https://github.com:0443/file.exe",
            "https://github.com:/file.exe",
            "ftp://github.com/file.exe",
            "https://github.com/file\r\nInjected: 1",
        ];
        for url in bad_urls {
            assert!(
                validate_download_url(url).is_err(),
                "expected rejected URL: {url}"
            );
        }
    }

    #[test]
    fn decode_chunked_body_handles_split_chunks_trailers_and_caps() {
        let valid =
            b"4;ext=1\r\nWiki\r\n5\r\npedia\r\nE\r\n in\r\n\r\nchunks.\r\n0\r\nX-Trailer: ok\r\n\r\n";
        let decoded = decode_chunked_body(valid, 1024);
        assert_eq!(decoded.as_deref(), Ok(&b"Wikipedia in\r\n\r\nchunks."[..]));

        assert!(decode_chunked_body(valid, 10).is_err());
        assert!(decode_chunked_body(b"5\r\nabc\r\n0\r\n\r\n", 1024).is_err());
        assert!(decode_chunked_body(b"zz\r\n\r\n", 1024).is_err());
    }

    #[test]
    fn updater_config_persists_atomically_and_falls_back_to_notify() {
        let dir = std::env::temp_dir().join(format!("flippad-updater-cfg-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&dir);
        let path = dir.join(UPDATER_CONFIG_FILE);

        let def = load_updater_config(&path);
        assert_eq!(def.mode, UpdateMode::Notify);
        assert_eq!(def.last_checked_at, None);

        let saved = UpdaterConfigFile {
            mode: UpdateMode::Auto,
            last_checked_at: Some(String::from("2026-12-26T14:40:00.000Z")),
        };
        assert!(save_updater_config(&path, &saved).is_ok());
        assert_eq!(load_updater_config(&path), saved);

        assert!(fs::write(&path, "{broken json").is_ok());
        assert_eq!(load_updater_config(&path).mode, UpdateMode::Notify);

        assert!(
            fs::write(
                &path,
                r#"{"mode":"yolo","lastCheckedAt":"2026-01-01T00:00:00Z"}"#
            )
            .is_ok()
        );
        let fallback = load_updater_config(&path);
        assert_eq!(fallback.mode, UpdateMode::Notify);
        assert_eq!(
            fallback.last_checked_at.as_deref(),
            Some("2026-01-01T00:00:00Z")
        );

        let _ = fs::remove_dir_all(&dir);
    }

    #[test]
    fn parse_release_json_skips_draft_prerelease_and_validates_assets() {
        let base = |draft: bool, prerelease: bool, tag: &str, url: &str| {
            serde_json::to_vec(&serde_json::json!({
                "tag_name": tag,
                "draft": draft,
                "prerelease": prerelease,
                "html_url": "https://github.com/saisasi2008/flippad/releases/tag/v1.0.4",
                "body": "Notes here",
                "assets": [
                    {
                        "name": INSTALLER_ASSET_NAME,
                        "size": 1024,
                        "browser_download_url": url
                    },
                    {
                        "name": CHECKSUMS_ASSET_NAME,
                        "size": 128,
                        "browser_download_url": "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt"
                    },
                    {
                        "name": CHECKSUMS_SIG_ASSET_NAME,
                        "size": 72,
                        "browser_download_url": "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt.sig"
                    }
                ]
            }))
            .unwrap_or_default()
        };

        let ok_url = "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/FlipPad-Rust-Setup-x64.exe";
        assert!(matches!(
            parse_release_json(&base(true, false, "v1.0.4", ok_url), "1.0.3"),
            Ok(None)
        ));
        assert!(matches!(
            parse_release_json(&base(false, true, "v1.0.4", ok_url), "1.0.3"),
            Ok(None)
        ));
        assert!(matches!(
            parse_release_json(&base(false, false, "v1.0.3", ok_url), "1.0.3"),
            Ok(None)
        ));
        assert!(
            parse_release_json(&base(false, false, "v1.0.4", ok_url), "1.0.3")
                .is_ok_and(|o| o.is_some())
        );
        assert!(
            parse_release_json(
                &base(false, false, "v1.0.4", "https://evil.example/a.exe"),
                "1.0.3"
            )
            .is_err()
        );

        let long_notes = "x".repeat(2000);
        let truncated = sanitize_release_notes(Some(&long_notes)).unwrap_or_default();
        assert_eq!(truncated.chars().count(), MAX_RELEASE_NOTES_CHARS);
        assert!(truncated.ends_with('…'));

        // Missing SHA256SUMS.txt.sig must fail closed.
        let missing_sig = serde_json::to_vec(&serde_json::json!({
            "tag_name": "v1.0.4",
            "draft": false,
            "prerelease": false,
            "assets": [
                { "name": INSTALLER_ASSET_NAME, "size": 1024, "browser_download_url": ok_url },
                { "name": CHECKSUMS_ASSET_NAME, "size": 128, "browser_download_url": "https://github.com/saisasi2008/flippad/releases/download/v1.0.4/SHA256SUMS.txt" }
            ]
        }))
        .unwrap_or_default();
        assert!(parse_release_json(&missing_sig, "1.0.3").is_err());
    }

    #[test]
    fn sha256sums_manifest_blocks_rollback_expired_and_wrong_product() {
        let now_ms = parse_iso8601_utc_ms("2026-12-28T00:00:00.000Z").unwrap_or(0);
        let valid = "\
# flippad-product: flippad\n\
# flippad-version: 1.0.14\n\
# flippad-created: 2026-12-20T00:00:00.000Z\n\
# flippad-expires: 2027-03-20T00:00:00.000Z\n\
aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  FlipPad-Rust-Setup-x64.exe\n";
        assert!(verify_sha256sums_manifest(valid, "1.0.14", "1.0.13", now_ms).is_ok());
        // Rollback / version mismatch rejected.
        assert!(verify_sha256sums_manifest(valid, "99.0.0", "1.0.13", now_ms).is_err());
        assert!(verify_sha256sums_manifest(valid, "1.0.14", "1.0.14", now_ms).is_err());
        // Expired rejected.
        let future_ms = parse_iso8601_utc_ms("2027-03-21T00:00:00.000Z").unwrap_or(0);
        assert!(verify_sha256sums_manifest(valid, "1.0.14", "1.0.13", future_ms).is_err());
        // Missing headers / wrong product rejected.
        assert!(
            verify_sha256sums_manifest(
                "aaa  FlipPad-Rust-Setup-x64.exe\n",
                "1.0.14",
                "1.0.13",
                now_ms
            )
            .is_err()
        );
        assert!(
            verify_sha256sums_manifest(
                &valid.replace("flippad-product: flippad", "flippad-product: other"),
                "1.0.14",
                "1.0.13",
                now_ms
            )
            .is_err()
        );
    }

    #[test]
    fn checksums_signature_verifies_der_b64_and_rejects_tamper() {
        use p256::ecdsa::SigningKey;
        use p256::ecdsa::signature::Signer as _;
        use p256::pkcs8::EncodePublicKey as _;

        // Ensure the pinned production public key decodes cleanly as valid P-256 SPKI.
        let pinned_der = BASE64_STD
            .decode(RELEASE_SIGNING_PUBKEY_SPKI_B64)
            .unwrap_or_default();
        assert!(PublicKey::from_public_key_der(&pinned_der).is_ok());

        let sk = SigningKey::random(&mut rand::rngs::OsRng);
        let pk_b64 = sk
            .verifying_key()
            .to_public_key_der()
            .map(|d| BASE64_STD.encode(d.as_bytes()))
            .unwrap_or_default();
        let sums = b"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa  FlipPad-Rust-Setup-x64.exe\n";
        let sig: DerSignature = sk.sign(sums);

        assert!(verify_checksums_signature(sums, sig.as_bytes(), &pk_b64).is_ok());
        let sig_b64 = format!("{}\n", BASE64_STD.encode(sig.as_bytes()));
        assert!(verify_checksums_signature(sums, sig_b64.as_bytes(), &pk_b64).is_ok());

        let tampered = b"bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb  FlipPad-Rust-Setup-x64.exe\n";
        assert!(verify_checksums_signature(tampered, sig.as_bytes(), &pk_b64).is_err());
        assert!(
            verify_checksums_signature(sums, sig.as_bytes(), RELEASE_SIGNING_PUBKEY_SPKI_B64)
                .is_err()
        );
        assert!(verify_checksums_signature(sums, b"", &pk_b64).is_err());
    }

    #[test]
    fn cleanup_stale_update_dirs_matches_exact_uuid_prefix_only() {
        let root = std::env::temp_dir().join(format!("flippad-cleanup-test-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&root);
        let valid_name = format!("{UPDATE_DIR_PREFIX}{}", Uuid::new_v4());
        let valid_dir = root.join(&valid_name);
        let other_dir = root.join("flippad-update-not-a-uuid");
        let _ = fs::create_dir(&valid_dir);
        let _ = fs::create_dir(&other_dir);

        assert!(is_flippad_update_dir_name(&valid_name));
        assert!(!is_flippad_update_dir_name("flippad-update-not-a-uuid"));
        assert!(!is_flippad_update_dir_name("other-prefix"));

        std::thread::sleep(Duration::from_millis(20));
        cleanup_stale_update_dirs(&root, Duration::ZERO, None);
        assert!(!valid_dir.exists());
        assert!(other_dir.exists());

        // Immediate post-update cleanup removes <= current_version and keeps > current_version.
        let installed_dir = root.join(format!("{UPDATE_DIR_PREFIX}{}", Uuid::new_v4()));
        let newer_dir = root.join(format!("{UPDATE_DIR_PREFIX}{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&installed_dir);
        let _ = fs::create_dir_all(&newer_dir);
        let _ = fs::write(installed_dir.join(UPDATE_DIR_VERSION_FILE), b"1.0.6");
        let _ = fs::write(newer_dir.join(UPDATE_DIR_VERSION_FILE), b"1.0.7");
        cleanup_stale_update_dirs_for_version(
            &root,
            Duration::from_secs(3600),
            Some("1.0.6"),
            None,
        );
        assert!(!installed_dir.exists());
        assert!(newer_dir.exists());

        let _ = fs::remove_dir_all(&root);
    }

    #[test]
    fn stream_cancel_aborts_immediately() {
        let data = b"10\r\n0123456789abcdef\r\n0\r\n\r\n";
        let mut reader = BufReader::new(io::Cursor::new(&data[..]));
        let mut out = Vec::new();
        let mut noop = |_n: u64| {};
        let res = stream_chunked_to_writer(&mut reader, &mut out, 1024, &mut noop, &|| true);
        assert!(res.is_err());
        assert!(out.is_empty());

        let mut out2 = Vec::new();
        let res2 = stream_content_length_to_writer(
            &mut io::Cursor::new(&b"abcdef"[..]),
            &mut out2,
            6,
            &mut noop,
            &|| true,
        );
        assert!(res2.is_err());
        assert!(out2.is_empty());
    }

    #[tokio::test]
    async fn trigger_cancel_aborts_countdown_deletes_temp_dir_and_sets_cancelled() {
        let cfg_dir = std::env::temp_dir().join(format!("flippad-upd-cancel-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&cfg_dir);
        let temp_guard = TempDirGuard::create_unique(&std::env::temp_dir());
        assert!(temp_guard.is_ok());
        let Ok(guard) = temp_guard else {
            return;
        };
        let staged_dir = guard.defuse();
        let staged_file = staged_dir.join(INSTALLER_ASSET_NAME);
        assert!(fs::write(&staged_file, b"fake-installer").is_ok());

        let shutdown_called = Arc::new(AtomicBool::new(false));
        let shutdown_ref = Arc::clone(&shutdown_called);
        let mgr = Arc::new(UpdateManager::new(
            "1.0.3",
            Some(cfg_dir.clone()),
            false,
            Arc::new(|| 0),
            Arc::new(move || shutdown_ref.store(true, Ordering::Release)),
        ));
        assert!(mgr.set_mode(UpdateMode::Auto).is_ok());
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Ready;
            inner.latest_version = Some(String::from("1.0.4"));
            inner.pending_release = Some(sample_pending_release("1.0.4"));
            inner.staged_installer = Some(StagedInstaller {
                dir: staged_dir.clone(),
                path: staged_file.clone(),
                version: String::from("1.0.4"),
                sha256: [0u8; 32],
            });
        }

        // Open in auto mode starts the 3s cancellable countdown.
        let open_res = mgr.trigger_open();
        assert!(open_res.started);
        assert_eq!(open_res.status.countdown_sec, Some(AUTO_COUNTDOWN_SECS));
        assert!(!open_res.status.cancelled);

        tokio::time::sleep(Duration::from_millis(80)).await;
        let cancelled = mgr.trigger_cancel();
        assert!(cancelled.cancelled);
        assert_eq!(cancelled.countdown_sec, None);
        assert_eq!(cancelled.state, UpdateState::Available);
        assert!(!staged_dir.exists());

        mgr.shutdown().await;
        assert!(!shutdown_called.load(Ordering::Acquire));
        let _ = fs::remove_dir_all(&cfg_dir);
    }

    #[tokio::test]
    async fn double_trigger_open_in_auto_ready_does_not_bypass_cancel() {
        let cfg_dir = std::env::temp_dir().join(format!("flippad-upd-double-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&cfg_dir);
        let Ok(guard) = TempDirGuard::create_unique(&std::env::temp_dir()) else {
            return;
        };
        let staged_dir = guard.defuse();
        let staged_file = staged_dir.join(INSTALLER_ASSET_NAME);
        assert!(fs::write(&staged_file, b"fake-installer").is_ok());

        let shutdown_called = Arc::new(AtomicBool::new(false));
        let shutdown_ref = Arc::clone(&shutdown_called);
        let mgr = Arc::new(UpdateManager::new(
            "1.0.3",
            Some(cfg_dir.clone()),
            false,
            Arc::new(|| 0),
            Arc::new(move || shutdown_ref.store(true, Ordering::Release)),
        ));
        assert!(mgr.set_mode(UpdateMode::Auto).is_ok());
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Ready;
            inner.latest_version = Some(String::from("1.0.4"));
            inner.pending_release = Some(sample_pending_release("1.0.4"));
            inner.staged_installer = Some(StagedInstaller {
                dir: staged_dir.clone(),
                path: staged_file,
                version: String::from("1.0.4"),
                sha256: [0u8; 32],
            });
        }

        let r1 = mgr.trigger_open();
        assert!(r1.started);
        let r2 = mgr.trigger_open();
        assert!(
            !r2.started,
            "second trigger_open during countdown must no-op"
        );
        let _ = mgr.trigger_cancel();
        tokio::time::sleep(Duration::from_millis(120)).await;
        assert!(!shutdown_called.load(Ordering::Acquire));
        assert!(!staged_dir.exists());

        mgr.shutdown().await;
        let _ = fs::remove_dir_all(&cfg_dir);
    }

    #[tokio::test]
    async fn trigger_install_mid_download_sets_force_immediate_install() {
        let cfg_dir = std::env::temp_dir().join(format!("flippad-upd-force-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&cfg_dir);
        let mgr = Arc::new(UpdateManager::new(
            "1.0.3",
            Some(cfg_dir.clone()),
            false,
            Arc::new(|| 1),
            Arc::new(|| {}),
        ));
        assert!(mgr.set_mode(UpdateMode::Auto).is_ok());
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Downloading;
            inner.pending_release = Some(sample_pending_release("1.0.4"));
        }
        let res = mgr.trigger_install();
        assert_eq!(res.http_status, 202);
        assert!(lock_unpoisoned(&mgr.state).force_immediate_install);
        mgr.shutdown().await;
        let _ = fs::remove_dir_all(&cfg_dir);
    }

    #[test]
    fn concurrent_config_writes_preserve_latest_mode() {
        let dir = std::env::temp_dir().join(format!("flippad-upd-race-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&dir);
        let mgr = Arc::new(UpdateManager::new(
            "1.0.3",
            Some(dir.clone()),
            false,
            Arc::new(|| 0),
            Arc::new(|| {}),
        ));
        let mut threads = Vec::new();
        for i in 0..8 {
            let m = Arc::clone(&mgr);
            threads.push(std::thread::spawn(move || {
                for j in 0..10 {
                    m.persist_checked_at(format!("2026-12-27T00:{i:02}:{j:02}.000Z"));
                }
            }));
        }
        assert!(mgr.set_mode(UpdateMode::Manual).is_ok());
        for t in threads {
            let _ = t.join();
        }
        let loaded = load_updater_config(&dir.join(UPDATER_CONFIG_FILE));
        assert_eq!(loaded.mode, UpdateMode::Manual);
        assert!(loaded.last_checked_at.is_some());
        let _ = fs::remove_dir_all(&dir);
    }

    #[tokio::test]
    async fn trigger_open_respects_manual_notify_and_auto_modes() {
        let cfg_dir = std::env::temp_dir().join(format!("flippad-upd-open-{}", Uuid::new_v4()));
        let _ = fs::create_dir_all(&cfg_dir);
        let mgr = Arc::new(UpdateManager::new(
            "1.0.3",
            Some(cfg_dir.clone()),
            true,
            Arc::new(|| 0),
            Arc::new(|| {}),
        ));

        // Manual mode -> strict no-op.
        assert!(mgr.set_mode(UpdateMode::Manual).is_ok());
        let manual_res = mgr.trigger_open();
        assert!(!manual_res.started);
        assert_eq!(manual_res.status.state, UpdateState::Idle);

        // Notify mode with already-available update -> returns immediately without downloading.
        assert!(mgr.set_mode(UpdateMode::Notify).is_ok());
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Available;
            inner.latest_version = Some(String::from("1.0.4"));
            inner.pending_release = Some(sample_pending_release("1.0.4"));
        }
        let notify_avail = mgr.trigger_open();
        assert!(!notify_avail.started);
        assert_eq!(notify_avail.status.state, UpdateState::Available);

        // Notify mode with recent up_to_date check -> skips redundant network call.
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::UpToDate;
            inner.pending_release = None;
            inner.checked_at = Some(format_iso8601_utc_now());
        }
        let notify_recent = mgr.trigger_open();
        assert!(!notify_recent.started);
        assert_eq!(notify_recent.status.state, UpdateState::UpToDate);

        // Auto mode in dry-run -> never starts download/install.
        assert!(mgr.set_mode(UpdateMode::Auto).is_ok());
        {
            let mut inner = lock_unpoisoned(&mgr.state);
            inner.state = UpdateState::Available;
            inner.pending_release = Some(sample_pending_release("1.0.4"));
        }
        let auto_dry = mgr.trigger_open();
        assert!(!auto_dry.started);
        assert_eq!(auto_dry.status.state, UpdateState::Available);

        mgr.shutdown().await;
        let _ = fs::remove_dir_all(&cfg_dir);
    }

    #[test]
    fn interleave_addr_families_alternates_v4_and_v6_preserving_order() {
        let a = "[2001:db8::1]:443".parse::<SocketAddr>().expect("valid v6");
        let b = "[2001:db8::2]:443".parse::<SocketAddr>().expect("valid v6");
        let c = "185.199.109.133:443"
            .parse::<SocketAddr>()
            .expect("valid v4");
        let d = "185.199.108.133:443"
            .parse::<SocketAddr>()
            .expect("valid v4");
        let out = interleave_addr_families(vec![a, b, c, d]);
        assert_eq!(out, vec![a, c, b, d]);
    }

    #[test]
    fn per_addr_connect_timeout_caps_non_final_and_keeps_budget_for_last() {
        assert_eq!(
            per_addr_connect_timeout(Duration::from_secs(15), 4),
            Duration::from_secs(3)
        );
        assert_eq!(
            per_addr_connect_timeout(Duration::from_secs(15), 1),
            Duration::from_secs(15)
        );
        assert_eq!(
            per_addr_connect_timeout(Duration::from_millis(800), 4),
            Duration::from_millis(200)
        );
    }

    #[test]
    fn connect_addrs_fails_over_after_timeout_and_honors_cancel() {
        let addrs: Vec<SocketAddr> = [
            "185.199.109.133:443",
            "185.199.108.133:443",
            "185.199.110.133:443",
        ]
        .into_iter()
        .map(|s| s.parse().expect("valid addr"))
        .collect();

        // First IP times out with a bounded <=3s slice; second IP succeeds immediately.
        let mut seen = Vec::new();
        let connected = connect_addrs_with_timeout(
            "release-assets.githubusercontent.com",
            addrs.clone(),
            Duration::from_secs(15),
            &|| false,
            |addr, timeout| {
                seen.push((*addr, timeout));
                if addr == &addrs[0] {
                    Err(io::Error::new(io::ErrorKind::TimedOut, "simulated timeout"))
                } else {
                    Ok(*addr)
                }
            },
        );
        assert_eq!(connected, Ok(addrs[1]));
        assert_eq!(seen.len(), 2);
        assert!(seen[0].1 <= HTTP_PER_ADDR_CONNECT_CAP);

        // Cancel stops failover between attempts.
        let cancelled = AtomicBool::new(false);
        let mut calls = 0usize;
        let cancel_res: Result<(), String> = connect_addrs_with_timeout(
            "release-assets.githubusercontent.com",
            addrs.clone(),
            Duration::from_secs(15),
            &|| cancelled.load(Ordering::Acquire),
            |_, _| {
                calls += 1;
                cancelled.store(true, Ordering::Release);
                Err(io::Error::new(io::ErrorKind::TimedOut, "simulated timeout"))
            },
        );
        assert_eq!(calls, 1);
        assert_eq!(cancel_res, Err(String::from("Update request cancelled.")));

        // All timeouts report timeout; all connection refused reports last error.
        let all_timeout: Result<(), String> = connect_addrs_with_timeout(
            "release-assets.githubusercontent.com",
            addrs.clone(),
            Duration::from_secs(15),
            &|| false,
            |_, _| Err(io::Error::new(io::ErrorKind::TimedOut, "dead")),
        );
        assert_eq!(
            all_timeout,
            Err(String::from(
                "Timed out connecting to release-assets.githubusercontent.com."
            ))
        );

        let all_refused: Result<(), String> = connect_addrs_with_timeout(
            "release-assets.githubusercontent.com",
            addrs,
            Duration::from_secs(15),
            &|| false,
            |_, _| Err(io::Error::new(io::ErrorKind::ConnectionRefused, "refused")),
        );
        assert!(all_refused.err().is_some_and(|e| {
            e.starts_with("Failed to connect to release-assets.githubusercontent.com:")
        }));
    }
}
