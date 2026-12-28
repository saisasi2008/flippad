# Security Policy

## Supported Versions
Security fixes are applied to the latest `main` branch and tagged `v*` releases.

## Threat Model & Protections
- **Bluetooth HID (`BLUETOOTH_HID`)**: Uses Android's native `BluetoothHidDevice` L2CAP profile encrypted by the OS Bluetooth link key (`COMBO_ALL`: 235 bytes, IDs `1..4`).
- **Wi-Fi / Tailscale / USB (`WIFI_UDP`, `USB_AOA`, `USB_ADB`)**: Uses a **2-step P-256 ECDH-first handshake** (zero credentials in plaintext Phase 1) + ECDSA-signed transcript + HKDF-SHA256 + AES-256-GCM with a **128-bit sliding anti-replay window** (`windows-companion-rs/src/crypto.rs` / `FlipPadCrypto.kt`), TOFU/QR fingerprint pinning, and a persistent device registry (`paired_devices.json`) with public-key-pinned tokens and instant revocation. Loopback `USB_ADB` does **not** bypass authentication.
- **Browser Web Controller (WebSocket)**: Transport-encrypted via local HTTPS/WSS (`:37286`) using a local private Root CA (`%APPDATA%\FlipPad\tls-ca.json`, never installed into the Windows OS cert store; restricted by RFC 5280 `NameConstraints`). Plaintext HTTP (`:37285`) is intended for trusted private LANs only.
- **Desktop Admin API (`/desktop`, `/api/*`)**: Bound strictly to loopback with a per-launch random 32-byte hex admin token (`X-FlipPad-Admin-Token` header or `HttpOnly; SameSite=Strict` cookie) and zero-`unsafe-inline` CSP.
- **Cemuhook DSU (`127.0.0.1:26760/udp`)**: Strictly loopback-only with CRC32 validation and input reset on disconnect/release.
- **Signed Auto-Updates**: Both the Windows Rust companion and Android app verify `SHA256SUMS.txt` metadata (`# flippad-product`, `# flippad-version`, `# flippad-created`, `# flippad-expires`) and detached ECDSA P-256 signature `SHA256SUMS.txt.sig` against the pinned public key (`E7:9C:5D:E7:D3:DF:0C:0B`). Windows release binaries (`FlipPad.exe` / `FlipPad-Rust-Setup-x64.exe`) are not yet Authenticode-signed; verify downloads against `SHA256SUMS.txt.sig`.
- **Windows UIPI**: The companion runs unprivileged by default; elevated Admin windows are detected and flagged rather than silently bypassed.

## Reporting a Vulnerability
Please open a private GitHub Security Advisory at `https://github.com/saisasi2008/flippad/security/advisories/new` (do **not** file a public issue for unpatched security flaws). Include reproduction steps, affected OS/Android versions, and impact.
