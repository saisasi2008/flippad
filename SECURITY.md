# Security Policy

## Supported Versions
Security fixes are applied to the latest `main` branch and tagged `v*` releases.

## Threat Model & Protections
- **Bluetooth HID (`BLUETOOTH_HID`)**: Uses Android's native `BluetoothHidDevice` L2CAP profile encrypted by the OS Bluetooth link key.
- **Wi-Fi / Tailscale (`WIFI_UDP` / WebSocket)**: Uses ECDH (P-256) + HKDF-SHA256 + AES-256-GCM authenticated encryption with monotonic sequence replay protection (`windows-companion-rs/src/crypto.rs` / `FlipPadCrypto.kt`), Trust-On-First-Use (TOFU) host fingerprints, and a persistent device registry (`paired_devices.json`) supporting instant revocation.
- **USB Cable (`USB_ADB`)**: Bound strictly to `127.0.0.1` loopback over `adb reverse` with a 64 KiB frame size guard.
- **Windows UIPI**: The companion runs unprivileged by default; elevated Admin windows are detected and flagged rather than silently bypassed.

## Reporting a Vulnerability
Please open a private GitHub Security Advisory (do **not** file a public issue for unpatched security flaws). Include reproduction steps, affected OS/Android versions, and impact.
