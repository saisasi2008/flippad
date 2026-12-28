<div align="center">

<img src="docs/assets/flippad-logo.png" width="96" height="96" alt="FlipPad logo" />

# FlipPad

**Turn your phone into a low-latency wireless Touchpad, Gamepad, Mechanical Keyboard & Action Deck for Windows PC.**

Pure-Rust Windows Companion (~2.53 MB) • Native Kotlin/Compose Android App • Zero-Install Browser PWA • P-256 E2E Encrypted

<br />

<a href="https://github.com/saisasi2008/flippad/releases/latest/download/FlipPad-Rust-Setup-x64.exe"><strong>⬇️ Windows Setup (FlipPad-Rust-Setup-x64.exe)</strong></a>
&nbsp;&nbsp;•&nbsp;&nbsp;
<a href="https://github.com/saisasi2008/flippad/releases/latest/download/app-release.apk"><strong>📱 Android APK (app-release.apk)</strong></a>
&nbsp;&nbsp;•&nbsp;&nbsp;
<a href="https://github.com/saisasi2008/flippad/releases/latest"><strong>All Releases &amp; SHA-256 Checksums</strong></a>

</div>

---

## Quick Download & Setup (Under 60 Seconds)

### Step 1 — Install on Windows PC
1. Download **`FlipPad-Rust-Setup-x64.exe`** from the latest GitHub Release and run it.
   - Automatically configures the **Windows Firewall** rule, **Start Menu** shortcut, and optional silent **System Tray** startup.
2. Launch **FlipPad Companion** — the desktop Control Window opens with your **QR Code**.

### Step 2 — Connect Your Phone (Pick Any of 4 Ways)

#### A. Android App over Wi-Fi (Fastest & Recommended)
1. Download the **FlipPad `.apk`** from GitHub Releases *(or click the **Get APK** tab above the QR code on your PC and scan it with your phone camera)*.
2. Tap the downloaded `.apk` on your phone → allow install from Chrome/Files if prompted → **Install**.
3. Make sure your phone and PC are on the **same Wi-Fi** (or phone hotspot) and open **FlipPad**.
4. In the **LINK** tab, your PC appears automatically — tap it (or scan the **Pair** QR code).
5. Confirm the short verify code (`XXXX-XXXX`) and click **Allow** on your PC.
6. Done! Your phone is now trusted and **P-256 AES-256-GCM end-to-end encrypted**, and will reconnect in 1 tap next time.

#### B. Zero-Install Browser Mode (Android or iPhone — No App Needed)
1. In the PC Control Window, click the **Browser** tab above the QR code.
2. Scan it with your phone camera — the full FlipPad Web Controller opens right in Chrome/Safari.
3. Click **Allow** on your PC when prompted.
4. Tap **INSTALL** in the top bar (or *Add to Home Screen*) to save it as a fullscreen app.
   *(If your phone says "site can't be reached" on home Wi-Fi, switch your PC's Wi-Fi network profile from **Public** to **Private** in Windows Settings — FlipPad keeps its default firewall rule on Private networks for safety.)*

#### C. Plug-and-Play USB Cable (Direct USB AOA or ADB)
1. **Direct USB (AOA, Zero USB Debugging):** Connect your Android phone via USB and accept the Android Open Accessory prompt when FlipPad Companion detects it.
2. **USB ADB:** Enable **USB Debugging** on your Android phone and plug it into your PC — FlipPad Companion bridges `tcp:37284` automatically. Both USB transports authenticate with the same **2-step P-256 ECDH + pairing/token** flow (no blind loopback auto-trust).

#### E. Browser HTTPS/WSS (`:37286`) & Cemuhook DSU (`:26760`)
- Browser UI serves plaintext HTTP/WS on `:37285` and encrypted HTTPS/WSS on `:37286` (using a local private Root CA stored at `%APPDATA%\FlipPad\tls-ca.json`).
- Cemuhook DSU v1001 runs loopback-only on `127.0.0.1:26760/udp` for local emulators.

#### D. Driverless Bluetooth HID (No PC Software Needed)
1. Works on Windows, Linux, and macOS without installing anything on the computer.
2. In the FlipPad Android app, switch to **BT** → tap **Register** → **Discoverable**.
3. Pair your phone from **Windows Bluetooth Settings** and start controlling immediately.

---

## Key Features

- **5 Hardware-Inspired Controller Modes**
  - **PAD:** Precision multi-touch trackpad with sub-pixel remainder carry, 1-finger tap left click, 2-finger right click & inertial scroll, pinch zoom, 3-finger Windows desktop/Task View swipes, double-tap drag-lock, right-edge scroll strip, L/M/R/Back/Fwd buttons, and **One-Euro Gyro Air-Mouse**.
  - **GAME:** Portrait & landscape dual-stick controller with **Steam Pad** freeform layout editor, Xbox / PlayStation / Switch glyphs, Standard / Steam / Racing / FPS / Minimal presets, 8-way D-pad with hysteresis, rear grip paddles (`L4`/`L5`/`R4`/`R5`), **60 Hz active keepalive**, and **gimbal-lock-free Quaternion Swing-Twist tilt steering + Player-Space gyro aim**.
  - **KEY:** Compact 65% mechanical board (sticky modifiers, F1–F12, symbols), live IME text streaming with customizable quick-shortcut chips, full Numpad, and zero-asset procedural switch sounds (`Clicky Blue`, `Tactile Brown`, `Linear Red`, `Thock Cream`).
  - **DECK:** Instant PC controls (Volume, Mute, Media, Brightness, Lock, Desktop, Task Manager, Alt+Tab, Snip, Sleep), **2-way PC Clipboard Sync**, automatic **Per-App Macro Profiles**, and Macro Studio with bracket DSL (`{Win+D}`, `{Ctrl+Shift+Esc}`, `{500ms}`) + JSON backup/restore.
  - **LINK:** 1-tap switching across **Wi-Fi / Tailscale UDP**, **Direct USB AOA**, **USB ADB**, and **Bluetooth HID**, automatic LAN UDP broadcast discovery (plus Android mDNS listener), Wake-on-LAN, OLED ultra-dim overlay, and live diagnostics log.
- **Security & Reliability Built In**
  - **2-Step P-256 ECDH-First + ECDSA-Signed Handshake + AES-256-GCM** encryption with **128-bit sliding anti-replay window**, TOFU/QR fingerprint pinning, and loopback-only admin-token protection for `/api/*`.
  - **Signed Releases (`SHA256SUMS.txt` + detached ECDSA P-256 `SHA256SUMS.txt.sig`)** verified against the pinned release signing public key (`E7:9C:5D:E7:D3:DF:0C:0B`).
  - **1-Tap Allow / Deny / Block** desktop pairing dialogs + instant device revocation & live session termination.
  - **Zero-Stuck Input Engine**: Source-isolated held-key tracking (keyboard vs. gamepad), 350ms dead-man watchdog, clean disconnect release-all flushes, and a 1-click **Reset Inputs** button in both the Control Window and Windows System Tray.

---

## Repository Structure

- `windows-companion-rs/` — Pure-Rust Windows Companion (`FlipPad.exe`, native Win32 `SendInput`, system tray, auto-ADB USB bridge, embedded Web/PWA UI)
- `android/` — Kotlin + Jetpack Compose Android app (`dev.flippad`, `minSdk 28`, `targetSdk 35`)
- `installer/` — Inno Setup 6 scripts (`build-windows-rust.ps1`, `flippad-setup.iss`) and `winget` manifest (`installer/winget/FlipPad.Companion.yaml`)
- `protocol/schema.md` — Wire protocol & Bluetooth HID report descriptor specification
- `docs/` — Architecture specification (`spec.md`) and build plan (`plan.md`)

---

## Build From Source (Developers)

### Rust Windows Companion & Setup Installer
```powershell
# Run Rust tests & strict clippy checks
cargo test --manifest-path windows-companion-rs/Cargo.toml
cargo clippy --manifest-path windows-companion-rs/Cargo.toml --all-targets -- -D warnings

# Build single-file FlipPad.exe (~2.53 MB) + dist\FlipPad-Rust-Setup-x64.exe (Inno Setup 6)
powershell -NoProfile -ExecutionPolicy Bypass -File installer\build-windows-rust.ps1 -Version 1.0.14 -OutputBaseFilename FlipPad-Rust-Setup-x64 -Locked
```

### Android App
```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
# Or install directly onto a USB-connected phone:
.\gradlew.bat installDebug
```
> Note: `android/gradle.properties` is portable (no hardcoded local JDK path). If your system `JAVA_HOME` is newer than JDK 17, pass `-Dorg.gradle.java.home="<path-to-jdk-17>"` to Gradle. For signed release APKs in GitHub Actions, set `FLIPPAD_KEYSTORE_BASE64`, `FLIPPAD_KEYSTORE_PASSWORD`, `FLIPPAD_KEY_ALIAS`, `FLIPPAD_KEY_PASSWORD`, and optionally `FLIPPAD_ANDROID_CERT_SHA256`.
