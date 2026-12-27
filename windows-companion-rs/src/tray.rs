//! Windows system tray host, single-instance mutex, Edge `--app` launcher,
//! elevated firewall helper, and native pairing approval dialog.

use std::sync::Arc;

use crate::server::{FlipPadServer, PendingPairInfo};

/// Configuration for the system tray event loop.
#[derive(Debug, Clone)]
pub struct TrayConfig {
    pub web_port: u16,
    pub minimized: bool,
}

/// Decision returned by the native pairing approval dialog.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PairingDecision {
    Allow,
    Deny,
    Defer,
}

#[cfg(windows)]
mod platform {
    use std::cell::RefCell;
    use std::collections::HashMap;
    use std::ffi::OsStr;
    use std::os::windows::ffi::OsStrExt;
    use std::path::PathBuf;
    use std::ptr;
    use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
    use std::sync::{Arc, Mutex, Weak};
    use std::time::{Duration, Instant};

    use tokio::runtime::Handle;
    use tokio::sync::watch;
    use windows_sys::Win32::Foundation::{
        CloseHandle, ERROR_ALREADY_EXISTS, FALSE, GetLastError, HANDLE, HINSTANCE, HWND, LPARAM,
        LRESULT, POINT, TRUE, WPARAM,
    };
    use windows_sys::Win32::Graphics::Gdi::{CreateBitmap, DeleteObject, HBITMAP};
    use windows_sys::Win32::System::Console::{ATTACH_PARENT_PROCESS, AllocConsole, AttachConsole};
    use windows_sys::Win32::System::LibraryLoader::GetModuleHandleW;
    use windows_sys::Win32::System::Threading::CreateMutexW;
    use windows_sys::Win32::UI::Shell::{
        NIF_ICON, NIF_INFO, NIF_MESSAGE, NIF_TIP, NIIF_INFO, NIIF_WARNING, NIM_ADD, NIM_DELETE,
        NIM_MODIFY, NOTIFYICONDATAW, Shell_NotifyIconW, ShellExecuteW,
    };
    use windows_sys::Win32::UI::WindowsAndMessaging::{
        AppendMenuW, CREATESTRUCTW, CreateIconIndirect, CreatePopupMenu, CreateWindowExW,
        DefWindowProcW, DestroyIcon, DestroyMenu, DestroyWindow, DispatchMessageW, GWLP_USERDATA,
        GetCursorPos, GetMessageW, GetWindowLongPtrW, HICON, HMENU, ICONINFO, IDC_ARROW, IDNO,
        IDYES, KillTimer, LoadCursorW, MB_DEFBUTTON3, MB_ICONERROR, MB_ICONQUESTION,
        MB_SETFOREGROUND, MB_TOPMOST, MB_YESNOCANCEL, MF_SEPARATOR, MF_STRING, MSG, MessageBoxW,
        PostMessageW, PostQuitMessage, RegisterClassExW, RegisterWindowMessageW, SW_HIDE,
        SW_SHOWNORMAL, SetForegroundWindow, SetMenuDefaultItem, SetTimer, SetWindowLongPtrW,
        TPM_BOTTOMALIGN, TPM_LEFTALIGN, TPM_NONOTIFY, TPM_RETURNCMD, TPM_RIGHTBUTTON,
        TrackPopupMenu, TranslateMessage, UnregisterClassW, WM_CLOSE, WM_CONTEXTMENU, WM_DESTROY,
        WM_LBUTTONDBLCLK, WM_NCCREATE, WM_NULL, WM_RBUTTONUP, WM_TIMER, WM_USER, WNDCLASSEXW,
        WS_EX_TOOLWINDOW, WS_OVERLAPPED,
    };
    use windows_sys::core::{PCWSTR, w};

    use super::{PairingDecision, TrayConfig};
    use crate::server::{FlipPadServer, PendingPairInfo};

    const TRAY_ICON_ID: u32 = 1;
    const WM_TRAY_ICON: u32 = WM_USER + 1;
    const WM_APP_SHUTDOWN: u32 = WM_USER + 2;
    const WM_APP_BALLOON: u32 = WM_USER + 3;
    const ID_PAIR_POLL_TIMER: usize = 1;
    const PAIR_POLL_INTERVAL_MS: u32 = 1_200;
    /// Matches `PAIR_PENDING_TTL_MS` (30s) in `server.rs` so a device retrying right after
    /// expiry does not hit a leftover suppression window before re-prompting.
    const PAIR_PROMPT_COOLDOWN: Duration = Duration::from_secs(30);

    const IDM_OPEN_CONTROL: usize = 1001;
    const IDM_OPEN_WEB: usize = 1002;
    const IDM_RELEASE_INPUTS: usize = 1003;
    const IDM_CHECK_UPDATES: usize = 1006;
    const IDM_FIREWALL: usize = 1004;
    const IDM_QUIT: usize = 1005;

    const TRAY_CLASS_NAME: PCWSTR = w!("FlipPadTrayWindow");
    const TRAY_WINDOW_TITLE: PCWSTR = w!("FlipPad Companion");
    const TRAY_TOOLTIP: &str = "FlipPad Companion (Running \u{2014} Ready on Wi-Fi)";
    const MUTEX_NAME: PCWSTR = w!("Global\\FlipPadCompanionSingleInstance");

    /// RAII guard for the `Global\FlipPadCompanionSingleInstance` mutex.
    #[derive(Debug)]
    pub struct SingleInstanceGuard {
        handle: HANDLE,
    }

    impl Drop for SingleInstanceGuard {
        fn drop(&mut self) {
            if !self.handle.is_null() {
                // SAFETY: `self.handle` is a valid mutex handle owned exclusively by this guard
                // and closed exactly once when dropped.
                unsafe {
                    let _ = CloseHandle(self.handle);
                }
                self.handle = ptr::null_mut();
            }
        }
    }

    struct IconGuard(HICON);

    impl Drop for IconGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `self.0` is an HICON created by `CreateIconIndirect` and owned solely
                // by this guard.
                unsafe {
                    let _ = DestroyIcon(self.0);
                }
                self.0 = ptr::null_mut();
            }
        }
    }

    struct BitmapGuard(HBITMAP);

    impl Drop for BitmapGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `self.0` is a GDI bitmap handle created by `CreateBitmap` and not
                // selected into any DC.
                unsafe {
                    let _ = DeleteObject(self.0.cast());
                }
                self.0 = ptr::null_mut();
            }
        }
    }

    struct MenuGuard(HMENU);

    impl Drop for MenuGuard {
        fn drop(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `self.0` is a popup menu created by `CreatePopupMenu` and owned solely
                // by this guard.
                unsafe {
                    let _ = DestroyMenu(self.0);
                }
                self.0 = ptr::null_mut();
            }
        }
    }

    struct WindowGuard(HWND);

    impl WindowGuard {
        fn handle(&self) -> HWND {
            self.0
        }

        fn destroy(&mut self) {
            if !self.0.is_null() {
                // SAFETY: `self.0` is a live window created on the current thread by
                // `CreateWindowExW` and destroyed at most once.
                unsafe {
                    let _ = DestroyWindow(self.0);
                }
                self.0 = ptr::null_mut();
            }
        }
    }

    impl Drop for WindowGuard {
        fn drop(&mut self) {
            self.destroy();
        }
    }

    struct WindowClassGuard {
        class_name: PCWSTR,
        hinstance: HINSTANCE,
        registered: bool,
    }

    impl Drop for WindowClassGuard {
        fn drop(&mut self) {
            if self.registered {
                // SAFETY: `self.class_name` is a static NUL-terminated UTF-16 literal registered
                // with `self.hinstance`, and all windows using it are destroyed before this drops.
                unsafe {
                    let _ = UnregisterClassW(self.class_name, self.hinstance);
                }
                self.registered = false;
            }
        }
    }

    struct DialogOpenResetGuard(Arc<AtomicBool>);

    impl Drop for DialogOpenResetGuard {
        fn drop(&mut self) {
            self.0.store(false, Ordering::SeqCst);
        }
    }

    struct BalloonMessage {
        title: String,
        body: String,
        warning: bool,
    }

    struct PromptTracker {
        last_prompt_by_device: HashMap<String, Instant>,
    }

    struct TrayState {
        web_port: u16,
        taskbar_created_msg: u32,
        nid: RefCell<NOTIFYICONDATAW>,
        icon_added: AtomicBool,
        menu_open: AtomicBool,
        dialog_open: Arc<AtomicBool>,
        prompt_tracker: RefCell<PromptTracker>,
        pending_balloon: Arc<Mutex<Option<BalloonMessage>>>,
        server_weak: Weak<FlipPadServer>,
        runtime: Handle,
        shutdown_flag: Arc<AtomicBool>,
        hwnd_slot: Arc<AtomicUsize>,
    }

    impl TrayState {
        fn remove_tray_icon(&self) {
            if self.icon_added.swap(false, Ordering::SeqCst) {
                let nid = *self.nid.borrow();
                // SAFETY: `nid` is fully initialized with valid `cbSize` and `hWnd`;
                // `NIM_DELETE` only reads identifying fields (`cbSize`, `hWnd`, `uID`).
                unsafe {
                    let _ = Shell_NotifyIconW(NIM_DELETE, &nid);
                }
            }
        }

        fn add_tray_icon(&self) -> bool {
            let nid = *self.nid.borrow();
            // SAFETY: `nid` is fully initialized with valid `cbSize`, live `hWnd`, owned `hIcon`
            // (which outlives `TrayState`), and NUL-terminated `szTip`.
            let ok = unsafe { Shell_NotifyIconW(NIM_ADD, &nid) != FALSE };
            self.icon_added.store(ok, Ordering::SeqCst);
            ok
        }

        fn show_balloon(&self, title: &str, body: &str, warning: bool) {
            let mut nid = *self.nid.borrow();
            nid.uFlags = NIF_INFO;
            copy_utf16_trunc(&mut nid.szInfoTitle, title);
            copy_utf16_trunc(&mut nid.szInfo, body);
            nid.dwInfoFlags = if warning { NIIF_WARNING } else { NIIF_INFO };
            nid.Anonymous.uTimeout = 2_500;
            // SAFETY: `nid` is initialized on the stack with NUL-terminated `szInfoTitle` and
            // `szInfo` buffers and valid `hWnd`/`uID`.
            unsafe {
                let _ = Shell_NotifyIconW(NIM_MODIFY, &nid);
            }
        }

        fn flush_pending_balloon(&self) {
            let maybe_msg = self
                .pending_balloon
                .lock()
                .unwrap_or_else(|e| e.into_inner())
                .take();
            if let Some(msg) = maybe_msg {
                self.show_balloon(&msg.title, &msg.body, msg.warning);
            }
        }

        fn poll_pending_pairs(&self) {
            if self.shutdown_flag.load(Ordering::SeqCst) {
                // SAFETY: Calling `PostQuitMessage` from the GUI thread ends the message loop.
                unsafe { PostQuitMessage(0) };
                return;
            }
            if self.dialog_open.load(Ordering::SeqCst) {
                return;
            }

            let Some(server) = self.server_weak.upgrade() else {
                return;
            };
            let pending = server.pending_pairs();
            drop(server);
            if pending.is_empty() {
                return;
            }

            let info = {
                let mut tracker = self.prompt_tracker.borrow_mut();
                tracker.last_prompt_by_device.retain(|dev_id, at| {
                    at.elapsed() < PAIR_PROMPT_COOLDOWN
                        && pending.iter().any(|p| p.device_id == *dev_id)
                });
                let next = pending.into_iter().find(|p| {
                    tracker
                        .last_prompt_by_device
                        .get(&p.device_id)
                        .is_none_or(|at| at.elapsed() >= PAIR_PROMPT_COOLDOWN)
                });
                let Some(chosen) = next else {
                    return;
                };
                tracker
                    .last_prompt_by_device
                    .insert(chosen.device_id.clone(), Instant::now());
                chosen
            };

            if self
                .dialog_open
                .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
                .is_err()
            {
                return;
            }

            let dialog_open = Arc::clone(&self.dialog_open);
            let server_weak = Weak::clone(&self.server_weak);
            let runtime = self.runtime.clone();
            let shutdown_flag = Arc::clone(&self.shutdown_flag);
            let pending_balloon = Arc::clone(&self.pending_balloon);
            let hwnd_slot = Arc::clone(&self.hwnd_slot);

            let spawned = std::thread::Builder::new()
                .name(String::from("flippad-pair-dialog"))
                .spawn(move || {
                    let _reset = DialogOpenResetGuard(dialog_open);
                    let decision = show_pairing_dialog(&info);
                    if shutdown_flag.load(Ordering::SeqCst) {
                        return;
                    }
                    let Some(srv) = server_weak.upgrade() else {
                        return;
                    };
                    let safe_name = sanitize_dialog_field(&info.name, 48);
                    let notify_balloon = |balloon: BalloonMessage| {
                        *pending_balloon.lock().unwrap_or_else(|e| e.into_inner()) = Some(balloon);
                        let raw_hwnd = hwnd_slot.load(Ordering::SeqCst);
                        if raw_hwnd != 0 {
                            // SAFETY: `raw_hwnd` is either 0 (cleared on `WM_DESTROY`) or a
                            // tray window HWND; `PostMessageW` is thread-safe and safely
                            // returns FALSE if the window was just destroyed.
                            unsafe {
                                let _ = PostMessageW(raw_hwnd as HWND, WM_APP_BALLOON, 0, 0);
                            }
                        }
                    };
                    match decision {
                        PairingDecision::Allow => {
                            let ok = runtime
                                .block_on(tokio::time::timeout(
                                    Duration::from_secs(5),
                                    srv.approve_pair_verified(
                                        &info.device_id,
                                        Some(&info.verify_code),
                                    ),
                                ))
                                .unwrap_or(false);
                            let balloon = if ok {
                                let suffix = if info.encrypted { " (P-256 E2E)" } else { "" };
                                BalloonMessage {
                                    title: String::from("FlipPad Connected"),
                                    body: format!("\"{safe_name}\" is now trusted{suffix}."),
                                    warning: false,
                                }
                            } else if srv.is_device_trusted(&info.device_id) {
                                BalloonMessage {
                                    title: String::from("FlipPad Already Paired"),
                                    body: format!(
                                        "\"{safe_name}\" was already approved."
                                    ),
                                    warning: false,
                                }
                            } else {
                                BalloonMessage {
                                    title: String::from("FlipPad Pairing Failed"),
                                    body: format!(
                                        "Could not confirm pairing for \"{safe_name}\". Try connecting again."
                                    ),
                                    warning: true,
                                }
                            };
                            notify_balloon(balloon);
                        }
                        PairingDecision::Deny => {
                            let ok = runtime
                                .block_on(tokio::time::timeout(
                                    Duration::from_secs(5),
                                    srv.reject_pair(&info.device_id, false),
                                ))
                                .unwrap_or(false);
                            if !ok {
                                notify_balloon(BalloonMessage {
                                    title: String::from("FlipPad Pairing Notice"),
                                    body: format!(
                                        "Could not deny pairing for \"{safe_name}\" (request may have expired)."
                                    ),
                                    warning: true,
                                });
                            }
                        }
                        PairingDecision::Defer => {}
                    }
                });

            if spawned.is_err() {
                self.dialog_open.store(false, Ordering::SeqCst);
            }
        }
    }

    impl Drop for TrayState {
        fn drop(&mut self) {
            self.remove_tray_icon();
        }
    }

    fn to_wide_nul(text: &str) -> Vec<u16> {
        text.encode_utf16()
            .filter(|&c| c != 0)
            .chain(std::iter::once(0))
            .collect()
    }

    fn os_to_wide_nul(text: &OsStr) -> Vec<u16> {
        text.encode_wide()
            .filter(|&c| c != 0)
            .chain(std::iter::once(0))
            .collect()
    }

    fn copy_utf16_trunc(dst: &mut [u16], text: &str) {
        dst.fill(0);
        if dst.is_empty() {
            return;
        }
        let max_units = dst.len() - 1;
        let mut idx = 0;
        for ch in text.chars() {
            if ch == '\0' {
                continue;
            }
            let mut buf = [0u16; 2];
            let encoded = ch.encode_utf16(&mut buf);
            if idx + encoded.len() > max_units {
                break;
            }
            dst[idx..idx + encoded.len()].copy_from_slice(encoded);
            idx += encoded.len();
        }
    }

    /// Acquires the process-wide single-instance mutex. Returns `None` if another
    /// instance already holds it.
    pub fn acquire_single_instance_lock() -> Option<SingleInstanceGuard> {
        // SAFETY: `MUTEX_NAME` is a valid static NUL-terminated UTF-16 string; passing null
        // security attributes and `FALSE` initial owner avoids thread-owned lock abandonment.
        let handle = unsafe { CreateMutexW(ptr::null(), FALSE, MUTEX_NAME) };
        // SAFETY: `GetLastError` reads the calling thread's last-error value immediately after
        // `CreateMutexW`.
        let err = unsafe { GetLastError() };
        if handle.is_null() {
            // Fail closed on any mutex creation error (including ALREADY_EXISTS / ACCESS_DENIED).
            let _ = err;
            return None;
        }
        if err == ERROR_ALREADY_EXISTS {
            // SAFETY: `handle` is a valid mutex handle returned by `CreateMutexW` that must be
            // closed before returning `None`.
            unsafe {
                let _ = CloseHandle(handle);
            }
            return None;
        }
        Some(SingleInstanceGuard { handle })
    }

    /// Attaches to the parent console or allocates a new console for GUI-subsystem builds.
    pub fn attach_or_alloc_console() {
        // SAFETY: Calling `AttachConsole(ATTACH_PARENT_PROCESS)` and falling back to
        // `AllocConsole()` is safe during early startup before console handles are used.
        unsafe {
            if AttachConsole(ATTACH_PARENT_PROCESS) == FALSE {
                let _ = AllocConsole();
            }
        }
    }

    fn open_url_shell(url: &str) {
        let wide_url = to_wide_nul(url);
        // SAFETY: `w!("open")` and `wide_url` are NUL-terminated UTF-16 strings that stay alive
        // for the synchronous `ShellExecuteW` call; null hwnd/params/dir are allowed.
        unsafe {
            let _ = ShellExecuteW(
                ptr::null_mut(),
                w!("open"),
                wide_url.as_ptr(),
                ptr::null(),
                ptr::null(),
                SW_SHOWNORMAL,
            );
        }
    }

    /// Launches the FlipPad Control Window (`/desktop`) in Edge `--app` mode when
    /// available, falling back to the system default browser.
    pub fn open_control_window(web_port: u16) {
        let url = format!("http://127.0.0.1:{web_port}/desktop");
        let edge_candidates = [
            std::env::var_os("ProgramFiles(x86)").map(|root| {
                PathBuf::from(root)
                    .join("Microsoft")
                    .join("Edge")
                    .join("Application")
                    .join("msedge.exe")
            }),
            std::env::var_os("ProgramFiles").map(|root| {
                PathBuf::from(root)
                    .join("Microsoft")
                    .join("Edge")
                    .join("Application")
                    .join("msedge.exe")
            }),
        ];

        for candidate in edge_candidates.into_iter().flatten() {
            if !candidate.is_file() {
                continue;
            }
            let mut cmd = std::process::Command::new(&candidate);
            cmd.arg(format!("--app={url}"))
                .arg("--window-size=1020,640");
            if let Some(local_app_data) = std::env::var_os("LOCALAPPDATA") {
                let profile_dir = PathBuf::from(local_app_data)
                    .join("FlipPad")
                    .join("edge-app-profile");
                cmd.arg(format!("--user-data-dir={}", profile_dir.display()));
            }
            if cmd.spawn().is_ok() {
                return;
            }
        }

        open_url_shell(&url);
    }

    /// Opens the Web Touchpad / Gamepad UI in the default browser.
    pub fn open_web_touchpad(web_port: u16) {
        let url = format!("http://127.0.0.1:{web_port}/");
        open_url_shell(&url);
    }

    /// Opens Windows Wi-Fi Settings so users can switch a Public network to Private.
    pub fn open_wifi_settings() {
        open_url_shell("ms-settings:network-wifi");
    }

    /// Elevates via UAC to add idempotent Windows Defender Firewall inbound rules
    /// for FlipPad UDP (37284), Web/WS TCP (37285), and HTTPS/WSS TCP (37286)
    /// on Private/Domain profiles.
    pub fn run_firewall_setup() {
        let Some(sys_dir) = std::env::var_os("SystemRoot")
            .map(|root| PathBuf::from(root).join("System32"))
            .filter(|dir| dir.is_dir())
        else {
            return;
        };
        let cmd_path = sys_dir.join("cmd.exe");
        let netsh_path = sys_dir.join("netsh.exe");
        if !cmd_path.is_file() || !netsh_path.is_file() {
            return;
        }
        let netsh = format!("\"{}\"", netsh_path.display());

        let prog_clause = std::env::current_exe()
            .ok()
            .filter(|p| p.is_file())
            .map(|p| format!(" program=\"{}\"", p.display()))
            .unwrap_or_default();

        let params = format!(
            "/d /s /c \"{netsh} advfirewall firewall delete rule name=\"FlipPad Companion UDP (37284)\" >nul 2>&1 \
& {netsh} advfirewall firewall add rule name=\"FlipPad Companion UDP (37284)\" dir=in action=allow protocol=UDP localport=37284{prog_clause} profile=private,domain >nul 2>&1 \
& {netsh} advfirewall firewall delete rule name=\"FlipPad Companion Web/WS (37285)\" >nul 2>&1 \
& {netsh} advfirewall firewall add rule name=\"FlipPad Companion Web/WS (37285)\" dir=in action=allow protocol=TCP localport=37285{prog_clause} profile=private,domain >nul 2>&1 \
& {netsh} advfirewall firewall delete rule name=\"FlipPad Companion HTTPS/WSS (37286)\" >nul 2>&1 \
& {netsh} advfirewall firewall add rule name=\"FlipPad Companion HTTPS/WSS (37286)\" dir=in action=allow protocol=TCP localport=37286{prog_clause} profile=private,domain >nul 2>&1\""
        );

        let wide_cmd = os_to_wide_nul(cmd_path.as_os_str());
        let wide_params = to_wide_nul(&params);
        // SAFETY: `w!("runas")`, `wide_cmd`, and `wide_params` are valid NUL-terminated UTF-16
        // strings that remain live for the duration of `ShellExecuteW`.
        unsafe {
            let _ = ShellExecuteW(
                ptr::null_mut(),
                w!("runas"),
                wide_cmd.as_ptr(),
                wide_params.as_ptr(),
                ptr::null(),
                SW_HIDE,
            );
        }
    }

    /// Strips newlines and control characters from untrusted pairing fields so a remote
    /// device name cannot inject fake lines or spoof the verification code in `MessageBoxW`.
    fn sanitize_dialog_field(raw: &str, max_chars: usize) -> String {
        let cleaned: String = raw
            .chars()
            .map(|c| if c.is_control() { ' ' } else { c })
            .collect();
        let collapsed = cleaned.split_whitespace().collect::<Vec<_>>().join(" ");
        let trimmed: String = collapsed.chars().take(max_chars).collect();
        if trimmed.is_empty() {
            String::from("Unknown")
        } else {
            trimmed
        }
    }

    /// Shows a native Windows Yes/No/Cancel pairing approval dialog.
    /// Cancel/Esc/X/error always maps to [`PairingDecision::Defer`] (never blocks).
    pub fn show_pairing_dialog(info: &PendingPairInfo) -> PairingDecision {
        let safe_name = sanitize_dialog_field(&info.name, 48);
        let safe_ip = sanitize_dialog_field(&info.ip, 48);
        let safe_code = sanitize_dialog_field(&info.verify_code, 16);
        let body = format!(
            "\"{safe_name}\" ({safe_ip}) wants to control this PC.\n\nVerify code: {safe_code}\n\nYes = Allow & Trust\nNo = Deny once\nCancel = Decide later (use Control Window to Block)"
        );
        let wide_body = to_wide_nul(&body);
        let title = w!("FlipPad Pairing Request");
        let style =
            MB_YESNOCANCEL | MB_ICONQUESTION | MB_DEFBUTTON3 | MB_SETFOREGROUND | MB_TOPMOST;
        // SAFETY: `wide_body` and `title` are valid NUL-terminated UTF-16 strings that outlive
        // the modal `MessageBoxW` call; null owner HWND displays a top-level prompt.
        let result = unsafe { MessageBoxW(ptr::null_mut(), wide_body.as_ptr(), title, style) };
        match result {
            IDYES => PairingDecision::Allow,
            IDNO => PairingDecision::Deny,
            _ => PairingDecision::Defer,
        }
    }

    /// Shows a native Windows error dialog for fatal startup errors in GUI mode.
    pub fn show_error_dialog(title: &str, message: &str) {
        let wide_title = to_wide_nul(title);
        let wide_msg = to_wide_nul(message);
        // SAFETY: `wide_msg` and `wide_title` are valid NUL-terminated UTF-16 strings that
        // outlive the synchronous `MessageBoxW` call.
        unsafe {
            let _ = MessageBoxW(
                ptr::null_mut(),
                wide_msg.as_ptr(),
                wide_title.as_ptr(),
                MB_ICONERROR | MB_SETFOREGROUND,
            );
        }
    }

    fn round_rect_sdf(px: f32, py: f32, x: f32, y: f32, w: f32, h: f32, r: f32) -> f32 {
        let cx = x + w * 0.5;
        let cy = y + h * 0.5;
        let qx = (px - cx).abs() - (w * 0.5 - r);
        let qy = (py - cy).abs() - (h * 0.5 - r);
        let ox = qx.max(0.0);
        let oy = qy.max(0.0);
        (ox * ox + oy * oy).sqrt() + qx.max(qy).min(0.0) - r
    }

    fn in_rect(px: f32, py: f32, x: f32, y: f32, w: f32, h: f32) -> bool {
        px >= x && px <= x + w && py >= y && py <= y + h
    }

    // Exact FlipPad Android launcher vector geometry (viewBox 0 0 108 108), returned as RGBA.
    fn sample_flippad_logo(u: f32, v: f32, clip_pad: f32) -> [f32; 4] {
        let clip_span = 108.0 - clip_pad * 2.0;
        let clip_r = 22.0 * (clip_span / 108.0);
        if round_rect_sdf(u, v, clip_pad, clip_pad, clip_span, clip_span, clip_r) > 0.0 {
            return [0.0, 0.0, 0.0, 0.0];
        }
        let (mut r, mut g, mut b) = (0x0Bu8, 0x0Bu8, 0x0Du8);
        if (v - 27.0).abs() <= 0.5
            || (v - 54.0).abs() <= 0.5
            || (v - 81.0).abs() <= 0.5
            || (u - 27.0).abs() <= 0.5
            || (u - 54.0).abs() <= 0.5
            || (u - 81.0).abs() <= 0.5
        {
            (r, g, b) = (0x1B, 0x1B, 0x22);
        }
        let bracket = ((u - 18.0).abs() <= 1.0 && (17.0..=28.0).contains(&v))
            || ((v - 18.0).abs() <= 1.0 && (17.0..=28.0).contains(&u))
            || ((v - 18.0).abs() <= 1.0 && (80.0..=91.0).contains(&u))
            || ((u - 90.0).abs() <= 1.0 && (17.0..=28.0).contains(&v))
            || ((u - 90.0).abs() <= 1.0 && (80.0..=91.0).contains(&v))
            || ((v - 90.0).abs() <= 1.0 && (80.0..=91.0).contains(&u))
            || ((v - 90.0).abs() <= 1.0 && (17.0..=28.0).contains(&u))
            || ((u - 18.0).abs() <= 1.0 && (80.0..=91.0).contains(&v));
        if bracket {
            (r, g, b) = (0x7A, 0x44, 0x00);
        }
        let bezel_sdf = round_rect_sdf(u, v, 18.0, 33.0, 72.0, 42.0, 6.0);
        if bezel_sdf <= 0.0 {
            (r, g, b) = (0x14, 0x14, 0x18);
        }
        if in_rect(u, v, 26.0, 41.0, 30.0, 26.0) {
            (r, g, b) = (0xFF, 0x8C, 0x00);
        }
        if ((52.75..=55.25).contains(&v) && (35.0..=47.0).contains(&u))
            || ((39.75..=42.25).contains(&u) && (48.0..=60.0).contains(&v))
        {
            (r, g, b) = (0x0B, 0x0B, 0x0D);
        }
        if in_rect(u, v, 29.0, 44.0, 4.0, 4.0) {
            (r, g, b) = (0x0B, 0x0B, 0x0D);
        }
        if in_rect(u, v, 67.0, 44.0, 7.0, 7.0)
            || in_rect(u, v, 67.0, 57.0, 7.0, 7.0)
            || in_rect(u, v, 60.0, 50.5, 7.0, 7.0)
            || in_rect(u, v, 74.0, 50.5, 7.0, 7.0)
        {
            (r, g, b) = (0xFF, 0xB3, 0x47);
        }
        if in_rect(u, v, 78.0, 39.0, 5.0, 3.0) {
            (r, g, b) = (0x38, 0xE5, 0x7D);
        }
        if bezel_sdf.abs() <= 1.75 {
            (r, g, b) = (0xFF, 0x8C, 0x00);
        }
        [r as f32, g as f32, b as f32, 255.0]
    }

    fn create_flippad_icon(size: u32) -> Option<IconGuard> {
        let ss: u32 = if size <= 32 { 4 } else { 2 };
        let clip_pad: f32 = if size <= 32 { 8.0 } else { 0.0 };
        let span = 108.0 - clip_pad * 2.0;
        let samples = (ss * ss) as f32;
        let mut color_bits = vec![0u8; (size * size * 4) as usize];
        for y in 0..size {
            for x in 0..size {
                let (mut sr, mut sg, mut sb, mut sa) = (0.0f32, 0.0f32, 0.0f32, 0.0f32);
                for sy in 0..ss {
                    for sx in 0..ss {
                        let u = clip_pad
                            + ((x as f32 + (sx as f32 + 0.5) / ss as f32) / size as f32) * span;
                        let v = clip_pad
                            + ((y as f32 + (sy as f32 + 0.5) / ss as f32) / size as f32) * span;
                        let [r, g, b, a] = sample_flippad_logo(u, v, clip_pad);
                        if a > 0.0 {
                            sr += r * a;
                            sg += g * a;
                            sb += b * a;
                            sa += a;
                        }
                    }
                }
                let offset = ((y * size + x) * 4) as usize;
                if sa > 0.0 {
                    // Win32 32bpp icon bitmap expects BGRA byte order.
                    color_bits[offset] = (sb / sa).round().clamp(0.0, 255.0) as u8;
                    color_bits[offset + 1] = (sg / sa).round().clamp(0.0, 255.0) as u8;
                    color_bits[offset + 2] = (sr / sa).round().clamp(0.0, 255.0) as u8;
                    color_bits[offset + 3] = (sa / samples).round().clamp(0.0, 255.0) as u8;
                }
            }
        }

        // 1bpp AND-mask rows must be WORD-aligned; all zeroes keeps every pixel opaque.
        let mask_stride = size.div_ceil(16) * 2;
        let mask_bits = vec![0u8; (mask_stride * size) as usize];

        // SAFETY: `color_bits` contains `size * size * 4` bytes for a 32bpp bitmap and
        // `mask_bits` contains `mask_stride * size` WORD-aligned bytes for a 1bpp bitmap.
        // Both handles are wrapped immediately in `BitmapGuard` so they are always deleted.
        let color_bmp = BitmapGuard(unsafe {
            CreateBitmap(size as i32, size as i32, 1, 32, color_bits.as_ptr().cast())
        });
        if color_bmp.0.is_null() {
            return None;
        }
        // SAFETY: Same lifetime and sizing guarantees as `color_bmp` above.
        let mask_bmp = BitmapGuard(unsafe {
            CreateBitmap(size as i32, size as i32, 1, 1, mask_bits.as_ptr().cast())
        });
        if mask_bmp.0.is_null() {
            return None;
        }

        let icon_info = ICONINFO {
            fIcon: TRUE,
            xHotspot: 0,
            yHotspot: 0,
            hbmMask: mask_bmp.0,
            hbmColor: color_bmp.0,
        };
        // SAFETY: `icon_info` references two valid bitmaps that remain alive until after
        // `CreateIconIndirect` copies them; returned HICON is owned by `IconGuard`.
        let hicon = unsafe { CreateIconIndirect(&icon_info) };
        if hicon.is_null() {
            None
        } else {
            Some(IconGuard(hicon))
        }
    }

    fn show_context_menu(hwnd: HWND, state: &TrayState) {
        if state
            .menu_open
            .compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst)
            .is_err()
        {
            return;
        }
        struct MenuOpenReset<'a>(&'a AtomicBool);
        impl Drop for MenuOpenReset<'_> {
            fn drop(&mut self) {
                self.0.store(false, Ordering::SeqCst);
            }
        }
        let _menu_guard_flag = MenuOpenReset(&state.menu_open);

        // SAFETY: `CreatePopupMenu` returns an owned HMENU immediately wrapped in `MenuGuard`.
        let menu = MenuGuard(unsafe { CreatePopupMenu() });
        if menu.0.is_null() {
            return;
        }

        let (update_label, update_ready_or_avail) = state
            .server_weak
            .upgrade()
            .map(|srv| {
                let snap = srv.updater().status_snapshot();
                let is_actionable = matches!(
                    snap.state,
                    crate::updater::UpdateState::Available | crate::updater::UpdateState::Ready
                );
                if is_actionable && let Some(ver) = snap.latest_version {
                    (format!("Update to v{ver}"), true)
                } else {
                    (String::from("Check for Updates"), false)
                }
            })
            .unwrap_or_else(|| (String::from("Check for Updates"), false));
        let wide_update_label = to_wide_nul(&update_label);

        // SAFETY: `menu.0` is a valid popup menu, all static item label pointers are
        // NUL-terminated UTF-16 literals, and `wide_update_label` stays alive across `AppendMenuW`.
        unsafe {
            let _ = AppendMenuW(
                menu.0,
                MF_STRING,
                IDM_OPEN_CONTROL,
                w!("Open FlipPad Control Window"),
            );
            let _ = SetMenuDefaultItem(menu.0, IDM_OPEN_CONTROL as u32, 0);
            let _ = AppendMenuW(
                menu.0,
                MF_STRING,
                IDM_OPEN_WEB,
                w!("Open Web Touchpad / Gamepad"),
            );
            let _ = AppendMenuW(
                menu.0,
                MF_STRING,
                IDM_RELEASE_INPUTS,
                w!("Release Stuck Keys / Inputs"),
            );
            let _ = AppendMenuW(menu.0, MF_SEPARATOR, 0, ptr::null());
            let _ = AppendMenuW(
                menu.0,
                MF_STRING,
                IDM_CHECK_UPDATES,
                wide_update_label.as_ptr(),
            );
            let _ = AppendMenuW(
                menu.0,
                MF_STRING,
                IDM_FIREWALL,
                w!("Allow Windows Firewall (Admin)"),
            );
            let _ = AppendMenuW(menu.0, MF_STRING, IDM_QUIT, w!("Quit FlipPad"));
        }

        let mut pt = POINT::default();
        // SAFETY: `pt` is a valid writable `POINT` on the stack.
        if unsafe { GetCursorPos(&mut pt) } == FALSE {
            return;
        }

        // SAFETY: Microsoft docs require `SetForegroundWindow` before `TrackPopupMenu` and
        // `PostMessageW(hwnd, WM_NULL, 0, 0)` afterward so clicking outside dismisses the menu.
        // `TPM_RETURNCMD | TPM_NONOTIFY` returns the chosen command ID synchronously.
        let cmd = unsafe {
            let _ = SetForegroundWindow(hwnd);
            let selected = TrackPopupMenu(
                menu.0,
                TPM_RIGHTBUTTON | TPM_BOTTOMALIGN | TPM_LEFTALIGN | TPM_NONOTIFY | TPM_RETURNCMD,
                pt.x,
                pt.y,
                0,
                hwnd,
                ptr::null(),
            );
            let _ = PostMessageW(hwnd, WM_NULL, 0, 0);
            selected as usize
        };

        match cmd {
            IDM_OPEN_CONTROL => open_control_window(state.web_port),
            IDM_OPEN_WEB => open_web_touchpad(state.web_port),
            IDM_RELEASE_INPUTS => {
                if let Some(srv) = state.server_weak.upgrade() {
                    srv.input().release_all();
                    state.show_balloon(
                        "FlipPad Inputs Reset",
                        "Released all held keys, mouse buttons, and gamepad controls.",
                        false,
                    );
                }
            }
            IDM_CHECK_UPDATES => {
                if let Some(srv) = state.server_weak.upgrade() {
                    if update_ready_or_avail {
                        let _ = srv.updater().trigger_install();
                    } else {
                        let _ = srv.updater().trigger_check();
                    }
                    open_control_window(state.web_port);
                }
            }
            IDM_FIREWALL => run_firewall_setup(),
            IDM_QUIT => {
                state.shutdown_flag.store(true, Ordering::SeqCst);
                // SAFETY: Calling `PostQuitMessage` on the GUI thread exits `GetMessageW`.
                unsafe { PostQuitMessage(0) };
            }
            _ => {}
        }
    }

    unsafe extern "system" fn tray_wnd_proc(
        hwnd: HWND,
        msg: u32,
        wparam: WPARAM,
        lparam: LPARAM,
    ) -> LRESULT {
        if msg == WM_NCCREATE {
            if lparam != 0 {
                // SAFETY: On `WM_NCCREATE`, Win32 passes a valid `*const CREATESTRUCTW` in
                // `lparam`; `lpCreateParams` points to the pinned `Box<TrayState>` that outlives
                // the window.
                unsafe {
                    let create_struct = lparam as *const CREATESTRUCTW;
                    if !create_struct.is_null() {
                        let state_ptr = (*create_struct).lpCreateParams as isize;
                        let _ = SetWindowLongPtrW(hwnd, GWLP_USERDATA, state_ptr);
                    }
                }
            }
            // SAFETY: Forwarding `WM_NCCREATE` to `DefWindowProcW` completes window creation.
            return unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) };
        }

        // SAFETY: `GWLP_USERDATA` holds either 0 or the raw pointer to `TrayState`, which is
        // valid from `WM_NCCREATE` until cleared in `WM_DESTROY`.
        let state_ptr = unsafe { GetWindowLongPtrW(hwnd, GWLP_USERDATA) as *const TrayState };
        if state_ptr.is_null() {
            // SAFETY: No state attached yet or already detached; defer to default handler.
            return unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) };
        }
        // SAFETY: `TrayState` uses interior mutability (`Atomic*`, `RefCell`, `Mutex`) so shared
        // references remain sound even when Win32 re-enters `tray_wnd_proc` synchronously.
        let state = unsafe { &*state_ptr };

        if state.taskbar_created_msg != 0 && msg == state.taskbar_created_msg {
            let _ = state.add_tray_icon();
            return 0;
        }

        match msg {
            WM_TRAY_ICON => {
                let mouse_msg = (lparam as u32) & 0xFFFF;
                match mouse_msg {
                    WM_LBUTTONDBLCLK => open_control_window(state.web_port),
                    WM_RBUTTONUP | WM_CONTEXTMENU => show_context_menu(hwnd, state),
                    _ => {}
                }
                0
            }
            WM_TIMER => {
                if wparam == ID_PAIR_POLL_TIMER {
                    state.poll_pending_pairs();
                }
                0
            }
            WM_APP_BALLOON => {
                state.flush_pending_balloon();
                0
            }
            WM_APP_SHUTDOWN | WM_CLOSE => {
                state.shutdown_flag.store(true, Ordering::SeqCst);
                // SAFETY: Exits the current thread's `GetMessageW` loop cleanly.
                unsafe { PostQuitMessage(0) };
                0
            }
            WM_DESTROY => {
                state.hwnd_slot.store(0, Ordering::SeqCst);
                // SAFETY: `hwnd` is being destroyed on the GUI thread; stop timer and clear
                // `GWLP_USERDATA` before posting quit so no later message dereferences `state`.
                unsafe {
                    let _ = KillTimer(hwnd, ID_PAIR_POLL_TIMER);
                    let _ = SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
                    PostQuitMessage(0);
                }
                0
            }
            // SAFETY: Unhandled messages are forwarded directly to `DefWindowProcW`.
            _ => unsafe { DefWindowProcW(hwnd, msg, wparam, lparam) },
        }
    }

    pub fn run_tray_loop(server: Arc<FlipPadServer>, config: TrayConfig) -> Result<(), String> {
        let (_tx, rx) = watch::channel(false);
        if let Ok(handle) = Handle::try_current() {
            return run_tray_loop_with_shutdown(server, config, handle, rx);
        }
        let runtime = tokio::runtime::Builder::new_current_thread()
            .enable_all()
            .build()
            .map_err(|e| format!("failed to build fallback runtime: {e}"))?;
        run_tray_loop_with_shutdown(server, config, runtime.handle().clone(), rx)
    }

    pub fn run_tray_loop_with_shutdown(
        server: Arc<FlipPadServer>,
        config: TrayConfig,
        runtime: Handle,
        mut shutdown_rx: watch::Receiver<bool>,
    ) -> Result<(), String> {
        // SAFETY: Passing null returns the executable's own `HMODULE` (which equals `HINSTANCE`
        // for Win32 class/window registration and must not be freed).
        let hinstance: HINSTANCE = unsafe { GetModuleHandleW(ptr::null()) };
        if hinstance.is_null() {
            return Err(String::from("GetModuleHandleW returned null"));
        }

        let icon_large = create_flippad_icon(32);
        let icon_small = create_flippad_icon(16);
        let tray_icon_handle: HICON = icon_small
            .as_ref()
            .or(icon_large.as_ref())
            .map(|g| g.0)
            .unwrap_or(ptr::null_mut());

        // SAFETY: `IDC_ARROW` is a built-in system cursor ID loaded with null `hInstance`.
        let cursor = unsafe { LoadCursorW(ptr::null_mut(), IDC_ARROW) };

        let wc = WNDCLASSEXW {
            cbSize: std::mem::size_of::<WNDCLASSEXW>() as u32,
            style: 0,
            lpfnWndProc: Some(tray_wnd_proc),
            cbClsExtra: 0,
            cbWndExtra: 0,
            hInstance: hinstance,
            hIcon: icon_large.as_ref().map(|g| g.0).unwrap_or(ptr::null_mut()),
            hCursor: cursor,
            hbrBackground: ptr::null_mut(),
            lpszMenuName: ptr::null(),
            lpszClassName: TRAY_CLASS_NAME,
            hIconSm: tray_icon_handle,
        };
        // SAFETY: `wc` is fully initialized with valid `cbSize`, static `TRAY_CLASS_NAME`, and
        // icons/cursor that remain valid until after `WindowClassGuard` drops.
        if unsafe { RegisterClassExW(&wc) } == 0 {
            return Err(String::from(
                "RegisterClassExW failed for FlipPadTrayWindow",
            ));
        }
        let _class_guard = WindowClassGuard {
            class_name: TRAY_CLASS_NAME,
            hinstance,
            registered: true,
        };

        // SAFETY: `w!("TaskbarCreated")` is a static NUL-terminated UTF-16 string.
        let taskbar_created_msg = unsafe { RegisterWindowMessageW(w!("TaskbarCreated")) };

        let shutdown_flag = Arc::new(AtomicBool::new(false));
        let hwnd_slot = Arc::new(AtomicUsize::new(0));

        let mut initial_nid = NOTIFYICONDATAW {
            cbSize: std::mem::size_of::<NOTIFYICONDATAW>() as u32,
            uID: TRAY_ICON_ID,
            uFlags: NIF_ICON | NIF_MESSAGE | NIF_TIP,
            uCallbackMessage: WM_TRAY_ICON,
            hIcon: tray_icon_handle,
            ..NOTIFYICONDATAW::default()
        };
        copy_utf16_trunc(&mut initial_nid.szTip, TRAY_TOOLTIP);

        let state = Box::new(TrayState {
            web_port: config.web_port,
            taskbar_created_msg,
            nid: RefCell::new(initial_nid),
            icon_added: AtomicBool::new(false),
            menu_open: AtomicBool::new(false),
            dialog_open: Arc::new(AtomicBool::new(false)),
            prompt_tracker: RefCell::new(PromptTracker {
                last_prompt_by_device: HashMap::new(),
            }),
            pending_balloon: Arc::new(Mutex::new(None)),
            server_weak: Arc::downgrade(&server),
            runtime: runtime.clone(),
            shutdown_flag: Arc::clone(&shutdown_flag),
            hwnd_slot: Arc::clone(&hwnd_slot),
        });
        let state_raw = (&*state) as *const TrayState;

        // Top-level hidden tool window (NOT `HWND_MESSAGE`) so Windows broadcasts
        // `TaskbarCreated` to us when `explorer.exe` restarts.
        // SAFETY: Class name and title are static NUL-terminated UTF-16 strings, and
        // `state_raw` stays live until after `window.destroy()` completes below.
        let mut window = WindowGuard(unsafe {
            CreateWindowExW(
                WS_EX_TOOLWINDOW,
                TRAY_CLASS_NAME,
                TRAY_WINDOW_TITLE,
                WS_OVERLAPPED,
                0,
                0,
                0,
                0,
                ptr::null_mut(),
                ptr::null_mut(),
                hinstance,
                state_raw.cast(),
            )
        });
        if window.handle().is_null() {
            return Err(String::from("CreateWindowExW failed for FlipPadTrayWindow"));
        }

        let hwnd = window.handle();
        hwnd_slot.store(hwnd as usize, Ordering::SeqCst);
        state.nid.borrow_mut().hWnd = hwnd;

        if !state.add_tray_icon() {
            window.destroy();
            return Err(String::from("Shell_NotifyIconW(NIM_ADD) failed"));
        }

        // SAFETY: `hwnd` is a valid window owned by this thread; polling every 1200 ms matches
        // the desktop host contract without blocking tray menus.
        let timer_id = unsafe { SetTimer(hwnd, ID_PAIR_POLL_TIMER, PAIR_POLL_INTERVAL_MS, None) };
        if timer_id == 0 {
            state.remove_tray_icon();
            window.destroy();
            return Err(String::from("SetTimer failed for FlipPadTrayWindow"));
        }

        // Spawn instant shutdown watcher for `/api/shutdown` and Ctrl+C so the message loop
        // exits immediately without polling delay.
        let watcher_server = Arc::downgrade(&server);
        let watcher_flag = Arc::clone(&shutdown_flag);
        let watcher_hwnd = Arc::clone(&hwnd_slot);
        let watcher_task = runtime.spawn(async move {
            let server_shutdown = async {
                if let Some(srv) = watcher_server.upgrade() {
                    srv.shutdown_requested().await;
                } else {
                    std::future::pending::<()>().await;
                }
            };
            let ext_shutdown = async {
                while !*shutdown_rx.borrow() {
                    if shutdown_rx.changed().await.is_err() {
                        std::future::pending::<()>().await;
                    }
                }
            };
            tokio::select! {
                () = server_shutdown => {},
                () = ext_shutdown => {},
            }
            watcher_flag.store(true, Ordering::SeqCst);
            let target = watcher_hwnd.load(Ordering::SeqCst);
            if target != 0 {
                // SAFETY: `PostMessageW` is thread-safe; `target` is either a valid tray HWND
                // or one just destroyed (in which case Windows safely returns FALSE).
                unsafe {
                    let _ = PostMessageW(target as HWND, WM_APP_SHUTDOWN, 0, 0);
                }
            }
        });

        let pending_balloon = Arc::clone(&state.pending_balloon);
        let notify_hwnd_slot = Arc::clone(&hwnd_slot);
        server
            .updater()
            .set_notify_callback(Arc::new(move |title, body| {
                *pending_balloon.lock().unwrap_or_else(|e| e.into_inner()) = Some(BalloonMessage {
                    title,
                    body,
                    warning: false,
                });
                let raw_hwnd = notify_hwnd_slot.load(Ordering::SeqCst);
                if raw_hwnd != 0 {
                    // SAFETY: `raw_hwnd` is either 0 (cleared on `WM_DESTROY`) or a tray window
                    // HWND; `PostMessageW` is thread-safe and safely returns FALSE if destroyed.
                    unsafe {
                        let _ = PostMessageW(raw_hwnd as HWND, WM_APP_BALLOON, 0, 0);
                    }
                }
            }));

        // Release strong `Arc<FlipPadServer>` inside `run_tray_loop_with_shutdown` so only
        // `main()` holds a strong count during teardown (unless a worker temporarily upgrades).
        drop(server);

        if !shutdown_flag.load(Ordering::SeqCst) {
            if config.minimized {
                state.show_balloon(
                    "FlipPad Companion Ready",
                    "Open FlipPad on your phone (same Wi-Fi) and tap this PC to connect.",
                    false,
                );
            } else {
                open_control_window(config.web_port);
            }
        }

        let mut msg = MSG::default();
        loop {
            // SAFETY: `msg` is a valid writable `MSG` on the stack; filtering with null HWND
            // pumps all messages for the current thread (including `PostQuitMessage`).
            let ret = unsafe { GetMessageW(&mut msg, ptr::null_mut(), 0, 0) };
            if ret <= 0 {
                break;
            }
            // SAFETY: `msg` was just filled by `GetMessageW`.
            unsafe {
                let _ = TranslateMessage(&msg);
                let _ = DispatchMessageW(&msg);
            }
        }

        shutdown_flag.store(true, Ordering::SeqCst);
        watcher_task.abort();
        if Handle::try_current().is_err() {
            let _ = runtime.block_on(watcher_task);
        }
        hwnd_slot.store(0, Ordering::SeqCst);
        // SAFETY: Stop the timer before removing the icon and destroying the window.
        unsafe {
            let _ = KillTimer(hwnd, ID_PAIR_POLL_TIMER);
        }
        state.remove_tray_icon();
        window.destroy();
        drop(state);
        drop(_class_guard);
        drop(icon_small);
        drop(icon_large);
        Ok(())
    }
}

#[cfg(not(windows))]
mod platform {
    use std::sync::Arc;

    use tokio::runtime::Handle;
    use tokio::sync::watch;

    use super::{PairingDecision, TrayConfig};
    use crate::server::{FlipPadServer, PendingPairInfo};

    /// RAII guard placeholder on non-Windows platforms.
    #[derive(Debug)]
    pub struct SingleInstanceGuard;

    impl Drop for SingleInstanceGuard {
        fn drop(&mut self) {}
    }

    pub fn acquire_single_instance_lock() -> Option<SingleInstanceGuard> {
        Some(SingleInstanceGuard)
    }

    pub fn open_control_window(_web_port: u16) {}

    pub fn open_web_touchpad(_web_port: u16) {}

    pub fn open_wifi_settings() {}

    pub fn run_firewall_setup() {}

    pub fn show_pairing_dialog(_info: &PendingPairInfo) -> PairingDecision {
        PairingDecision::Defer
    }

    pub fn show_error_dialog(title: &str, message: &str) {
        eprintln!("{title}: {message}");
    }

    pub fn attach_or_alloc_console() {}

    pub fn run_tray_loop(_server: Arc<FlipPadServer>, _config: TrayConfig) -> Result<(), String> {
        Ok(())
    }

    pub fn run_tray_loop_with_shutdown(
        _server: Arc<FlipPadServer>,
        _config: TrayConfig,
        _runtime: Handle,
        _shutdown_rx: watch::Receiver<bool>,
    ) -> Result<(), String> {
        Ok(())
    }
}

pub use platform::SingleInstanceGuard;

pub fn acquire_single_instance_lock() -> Option<SingleInstanceGuard> {
    platform::acquire_single_instance_lock()
}

pub fn open_control_window(web_port: u16) {
    platform::open_control_window(web_port);
}

pub fn open_web_touchpad(web_port: u16) {
    platform::open_web_touchpad(web_port);
}

pub fn open_wifi_settings() {
    platform::open_wifi_settings();
}

pub fn run_firewall_setup() {
    platform::run_firewall_setup();
}

pub fn show_pairing_dialog(info: &PendingPairInfo) -> PairingDecision {
    platform::show_pairing_dialog(info)
}

/// Shows a fatal error dialog on Windows GUI builds (prints to stderr elsewhere).
pub fn show_error_dialog(title: &str, message: &str) {
    platform::show_error_dialog(title, message);
}

pub fn attach_or_alloc_console() {
    platform::attach_or_alloc_console();
}

pub fn run_tray_loop(server: Arc<FlipPadServer>, config: TrayConfig) -> Result<(), String> {
    platform::run_tray_loop(server, config)
}

/// Runs the tray loop using an existing Tokio runtime handle and external shutdown watch channel
/// (e.g. Ctrl+C) so `/api/shutdown` and signals terminate the Win32 message loop cleanly.
pub fn run_tray_loop_with_shutdown(
    server: Arc<FlipPadServer>,
    config: TrayConfig,
    runtime: tokio::runtime::Handle,
    shutdown_rx: tokio::sync::watch::Receiver<bool>,
) -> Result<(), String> {
    platform::run_tray_loop_with_shutdown(server, config, runtime, shutdown_rx)
}
