# Security Policy

## Supported Versions
Security fixes are applied to the latest `main` branch and tagged `v*` releases.

## Threat Model & Protections
- **Bluetooth HID (`BLUETOOTH_HID`)**: Uses Android's native `BluetoothHidDevice` L2CAP profile encrypted by the OS Bluetooth link key.
- **Wi-Fi / Tailscale (`WIFI_UDP`)**: Uses ECDH (P-256) + HKDF-SHA256 + AES-256-GCM authenticated encryption with monotonic sequence replay protection (`windows-companion-rs/src/crypto.rs` / `FlipPadCrypto.kt`), Trust-On-First-Use (TOFU) host fingerprints, and a persistent device registry (`paired_devices.json`) with public-key-pinned tokens and instant revocation.
- **Browser Web Controller (WebSocket)**: Transport-encrypted via local HTTPS/WSS (`:37286`) using the companion's generated TLS CA when HTTPS mode is enabled; plaintext HTTP (`:37285`) is intended for trusted private LANs only.
- **USB Cable (`USB_AOA` & `USB_ADB`)**: Direct USB Open Accessory (`nusb`/WinUSB) or `127.0.0.1` loopback `adb reverse` with a 64 KiB frame size guard and registry blocklist/revocation checks.
- **Windows UIPI**: The companion runs unprivileged by default; elevated Admin windows are detected and flagged rather than silently bypassed.

## Reporting a Vulnerability
Please open a private GitHub Security Advisory (do **not** file a public issue for unpatched security flaws). Include reproduction steps, affected OS/Android versions, and impact.
