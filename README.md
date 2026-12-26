<div align="center">

<img src="docs/assets/flippad-logo.png" width="96" height="96" alt="FlipPad logo" />

# FlipPad

**Turn your phone into a low-latency wireless Touchpad, Gamepad, Mechanical Keyboard & Action Deck for Windows PC.**

Pure-Rust Windows Companion (~1.1 MB) • Native Kotlin/Compose Android App • Zero-Install Browser PWA • P-256 E2E Encrypted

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

#### C. Plug-and-Play USB Cable (Zero Wi-Fi Latency)
1. Enable **USB Debugging** on your Android phone and plug it into your PC.
2. FlipPad Companion automatically detects your phone via `adb` and bridges `tcp:37284` in the background.
3. In the FlipPad Android app, switch to **USB** and tap **Connect** (auto-trusted on loopback, no popup needed).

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
  - **LINK:** 1-tap switching across **Wi-Fi / Tailscale UDP**, **USB ADB**, and **Bluetooth HID**, automatic LAN + mDNS discovery, Wake-on-LAN, OLED ultra-dim overlay, and live diagnostics log.
- **Security & Reliability Built In**
  - **P-256 ECDH + ECDSA-Signed Handshake + AES-256-GCM** encryption with 64-bit sliding anti-replay window and TOFU/QR fingerprint pinning.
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

# Build single-file FlipPad.exe (~1.1 MB) + dist\FlipPad-Rust-Setup-x64.exe (Inno Setup 6)
powershell -NoProfile -ExecutionPolicy Bypass -File installer\build-windows-rust.ps1 -Version 1.0.0 -OutputBaseFilename FlipPad-Rust-Setup-x64
```

### Android App
```powershell
cd android
.\gradlew.bat testDebugUnitTest assembleDebug
# Or install directly onto a USB-connected phone:
.\gradlew.bat installDebug
```
> Note: `android/gradle.properties` pins `org.gradle.java.home` to JDK 17 so system `JAVA_HOME` remains untouched. For signed release APKs in GitHub Actions, set `FLIPPAD_KEYSTORE_BASE64`, `FLIPPAD_KEYSTORE_PASSWORD`, `FLIPPAD_KEY_ALIAS`, and `FLIPPAD_KEY_PASSWORD` in repository secrets.
