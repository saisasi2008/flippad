# FlipPad Technical Specification

## 1. Purpose & Target Hardware

**FlipPad** is a clean, original Android input controller built in Kotlin + Jetpack Compose with an anodized-aluminum / ceramic / recessed-OLED hardware UI (`docs/design-system-meris.md`), paired with a pure-Rust native Windows companion (`FlipPad.exe`) and embedded offline browser PWA controller.

### Primary Target Floor
- **Device class:** Compact Android 9–15 phones (`>= 360dp` width)
- **OS:** Android 9+ (`minSdk = 28`, `compileSdk = 35`, `targetSdk = 35`)
- **ABI / Display:** `arm64-v8a`, `720 x 1544` IPS LCD (portrait & landscape supported)
- **USB:** Micro-USB 2.0 (wired control via `adb reverse tcp:37284 tcp:37284`)
- **Bluetooth:** `HidDeviceService` active (native `android.bluetooth.BluetoothHidDevice` API)

---

## 2. Design Principles (Synthesized Engineering Patterns)

FlipPad is written cleanly from scratch (no verbatim AGPL/GPL code copied) while adopting proven engineering practices across modern mobile-to-PC HID controllers:

1. **Chunked Fractional Pointer Math (mouse feel):** High-DPI touch deltas accumulate sub-pixel remainders (`FractionalAccumulator`) and chunk integer steps to `[-127, 127]` for HID `int8` reports so slow precision moves feel silky and fast flicks never overflow.
2. **Coalesced Real-Time Input Queues (BT HID reliability):** Mouse and gamepad reports coalesce latest pending states off the UI thread, preventing Bluetooth L2CAP queue saturation while preserving discrete button edges.
3. **Configurable Chord Spacing (shortcut reliability):** `ChordScheduler` inserts a tunable `0..100 ms` (default `12 ms`) press interval between modifier-down, key-down, and release frames so Windows reliably captures `Ctrl+C`, `Win+D`, and `Alt+Tab`.
4. **Descriptor Profile Switching (host compatibility):** Hosts that stumble on composite gamepad descriptors can toggle from `COMBO_ALL` (IDs `1..4`, **235 bytes**) to `MOUSE_KB_MEDIA` (IDs `1,2,3,5`, **180 bytes**) with clean re-registration.
5. **Multi-Transport Redundancy:** Single `FlipPadTransport` abstraction seamlessly routes between **Bluetooth HID** (zero host software), **Wi-Fi / Tailscale UDP** (`:37284`), **Direct USB AOA** (Google VID `18D1`, PID `2D00`/`2D01`), and **USB-ADB TCP** (`127.0.0.1:37284`).
6. **Zero-Asset Procedural Mechanical Audio:** `KeySoundSynth` generates crisp Clicky Blue, Tactile Brown, Linear Red, and Thock Cream PCM bursts via `AudioTrack` on a background thread—zero bundled WAV assets.
7. **Direct Win32 Input Engine (Windows companion):** `windows-companion-rs/` calls Win32 `SendInput` directly in native Rust with hardware scancodes, UTF-16 Unicode typing, isolated keyboard/gamepad held-VK tracking, and a 350 ms dead-man watchdog—zero Node.js or PowerShell runtime.
8. **Built-In Browser PWA:** Embedded HTTP + RFC 6455 WebSocket server on port `37285` gives zero-install control over LAN or Tailscale with offline PWA assets (`manifest.json`, `icon.svg`, `sw.js`).

---

## 3. Architecture Overview

```text
+-------------------------------------------------------------------+
|                   Android App (dev.flippad)                       |
|  UI (Jetpack Compose, Flipper orange-on-black, 5 tabs)            |
|   PAD | GAME | KEY | DECK | LINK                                  |
|                    |                                              |
|           FlipPadViewModel                                        |
|                    |                                              |
|              ConnectionHub (FlipPadTransport)                     |
|      +-------------+--------------+--------------+                |
|      |                            |              |                |
| BluetoothHidManager       WifiUdpTransport  UsbAdbTransport       |
|  (BluetoothHidService)      (UDP :37284)    (TCP 127.0.0.1:37284) |
|      |                            |              |                |
+------+----------------------------+--------------+----------------+
       | HID Reports 1..5           | JSON UDP     | 4B BE + JSON
       v                            v              v
  Any Bluetooth Host          Windows Companion (windows-companion-rs/)
  (Win / Linux / macOS)       - src/server.rs (UDP/TCP 37284 + HTTP/WS 37285)
                              - src/input.rs (direct Win32 SendInput)
                              - web/ (embedded Flipper-style PWA controller)
```

---

## 4. Package Structure (`<repo-root>\`)

```text
flippad/
├── README.md
├── docs/
│   ├── spec.md
│   └── plan.md
├── protocol/
│   └── schema.md
├── android/
│   ├── build.gradle.kts
│   ├── settings.gradle.kts
│   ├── gradle.properties
│   ├── local.properties
│   ├── gradlew / gradlew.bat / gradle/wrapper/**
│   └── app/
│       ├── build.gradle.kts
│       ├── proguard-rules.pro
│       └── src/
│           ├── main/
│           │   ├── AndroidManifest.xml
│           │   ├── res/**
│           │   └── java/dev/flippad/
│           │       ├── FlipPadApp.kt
│           │       ├── MainActivity.kt
│           │       ├── domain/      # pure Kotlin models, math, charmap, macro DSL, chord scheduler
│           │       ├── bluetooth/   # HID descriptor, lifecycle policy, foreground service, manager
│           │       ├── transport/   # WireCodec, WifiUdpTransport, UsbAdbTransport, ConnectionHub
│           │       ├── sensors/     # MotionFilter, MotionEngine, BatteryMonitor
│           │       ├── audio/       # KeySoundSynth
│           │       ├── data/        # FlipPadSettings, FlipPadPrefs (export/import JSON)
│           │       └── ui/          # Theme, Chrome, ViewModel, 5 Mode Screens
│           └── test/java/dev/flippad/
│               ├── domain/
│               ├── bluetooth/
│               ├── transport/
│               └── sensors/
└── windows-companion-rs/
    ├── Cargo.toml
    ├── Cargo.lock
    ├── clippy.toml
    ├── src/
    │   ├── crypto.rs
    │   ├── input.rs
    │   ├── lib.rs
    │   ├── main.rs
    │   ├── protocol.rs
    │   ├── qr.rs
    │   ├── registry.rs
    │   ├── server.rs
    │   └── tray.rs
    ├── web/
    │   ├── app.js
    │   ├── desktop.html
    │   ├── icon.svg
    │   ├── index.html
    │   ├── manifest.json
    │   ├── style.css
    │   └── sw.js
    └── tests/
```

---

## 5. Android Permissions & API 30 / 31+ Safety

| Permission | Scope | Runtime Prompt |
| --- | --- | --- |
| `BLUETOOTH`, `BLUETOOTH_ADMIN` | `maxSdkVersion="30"` | Install-time on Android 9–11 |
| `BLUETOOTH_CONNECT`, `BLUETOOTH_SCAN` | API 31+ (`uses-permission`) | Guarded by `Build.VERSION.SDK_INT >= 31` |
| `POST_NOTIFICATIONS` | API 33+ | Guarded by `Build.VERSION.SDK_INT >= 33` |
| `INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE` | All | Normal |
| `VIBRATE`, `WAKE_LOCK`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_CONNECTED_DEVICE` | All | Normal (foreground service type `connectedDevice`) |

---

## 6. UI & Ergonomic Design (`720 x 1544` IPS LCD)

- **Palette:** Anodized Instrument (`meris lvx` hardware language — Studio `#E8EAE8`, Chassis `#CACCC7→#BFC1BC`, Ceramic `#F4F4F1`, Recessed OLED `#101114`, Incandescent Amber LED `#FF5A1A` / ceramic text `#B83800`, Ink `#161719`; see `docs/design-system-meris.md`).
- **Top Hardware Bar:** `FLIP-PAD` badge, live status dot + transport pill (`BT` / `WIFI` / `USB`) + RTT ms, OLED dim toggle, phone battery `%`.
- **Bottom Navigation (5 tabs):** `PAD` | `GAME` | `KEY` | `DECK` | `LINK`.
- **Display Comfort:** `keepScreenOn` window flag option and ultra-dim overlay (double-tap to wake) for long desktop sessions.
- **Gamepad Multi-Touch:** Strict pointer-ID isolation lets thumbsticks, D-pad, triggers, and ABXY buttons fire simultaneously, with Xbox / PlayStation / Switch glyphs and Standard / Racing / FPS / Minimal layouts.

---

## 7. Security & Safety Notes

- Companion defaults to **`--pair-mode approval`** (1-tap desktop **Allow / Deny / Block** with `XXXX-XXXX` verify code); explicit `--pin <code>` / `--pin auto` / `--no-pin` modes are supported.
- All network and USB transports (`WIFI_UDP`, `USB_AOA`, `USB_ADB`) execute a **2-step P-256 ECDH-first handshake** before transmitting any `pin`, `authToken`, or pairing credentials (no blind loopback auto-trust).
- Companion also serves HTTPS/WSS on `:37286`, loopback-only Cemuhook DSU on `127.0.0.1:26760/udp`, and protects desktop admin `/api/*` endpoints with a per-launch random 32-byte admin token.
- Companion source modules include `src/{crypto,dsu,input,lib,main,protocol,qr,registry,server,tls,tray,updater,usb_aoa}.rs`; Android includes `updater/{UpdateManager,UpdateCleanupReceiver}.kt`, `service/FlipPadTileService.kt`, `data/HostProfileStore.kt`, `transport/{FlipPadCrypto,UsbAoaTransport}.kt`, and `ui/screens/SettingsScreen.kt`.
- TCP frames enforce a strict `64 KiB` ceiling; invalid or zero-length frames terminate the socket.
- Companion `--dry-run` mode logs translated actions without injecting real mouse/key events, enabling safe automated tests.
- Graceful `SIGINT` teardown releases all held keys and mouse buttons.
