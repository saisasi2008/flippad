# FlipPad Wire & HID Protocol Schema

Protocol Version: `1` (frozen contract shared by Android app, Windows companion, and Browser/Tailscale controller)

All network transports carry **UTF-8 JSON objects** keyed by `"t"` (message type).  
Optional fields may be omitted when zero/default unless noted otherwise.

---

## 1. Transports & Ports

| Transport | Endpoint | Framing | Primary Use |
| --- | --- | --- | --- |
| **Bluetooth HID** (`BLUETOOTH_HID`) | Paired Host (`BluetoothHidDevice`) | Native USB HID 1.11 reports (IDs `1..5`) | Zero-software PC/Linux/macOS control |
| **Wi-Fi / Tailscale UDP** (`WIFI_UDP`) | `<host>:37284/udp` (LAN broadcast `255.255.255.255:37284` + subnet + direct Tailscale `100.64.0.0/10`) | 1 UTF-8 JSON message per datagram | Ultra-low-latency local or Tailscale control |
| **USB Cable ADB TCP** (`USB_ADB`) | `127.0.0.1:37284/tcp` via `adb reverse tcp:37284 tcp:37284` | `uint32be length` (4 bytes big-endian, max `65536` bytes) + UTF-8 JSON payload | Deterministic wired zero-interference link |
| **Browser / WebUI HTTP + WebSocket** | `http://<host>:37285/` + `ws://<host>:37285/ws` (RFC 6455) | Standard WebSocket UTF-8 text frames carrying the same JSON schema | Zero-install fallback & Tailscale browser control |

### TCP Length-Prefixed Framing (`USB_ADB`)

```text
+-------------------------------+----------------------------------------+
| Length (4 bytes, uint32 BE)   | Payload (Length bytes, UTF-8 JSON)     |
+-------------------------------+----------------------------------------+
```

- Maximum accepted frame size: **65,536 bytes** (`64 KiB`). Frames reporting `length == 0` or `length > 65536` are rejected and the connection is closed.
- Partial reads must be buffered across TCP segments until all `4 + length` bytes arrive. Multiple back-to-back frames in one chunk must be decoded sequentially.

---

## 2. Pairing & Discovery Messages

### `discover` (Client -> Broadcast / Host UDP)
```json
{ "t": "discover", "proto": 1 }
```

### `announce` (Host -> Client UDP)
```json
{
  "t": "announce",
  "hostId": "a1b2c3d4e5f6",
  "hostName": "DESKTOP-PC",
  "ip": "192.168.1.10",
  "port": 37284,
  "webPort": 37285,
  "os": "windows",
  "tailscaleIp": "100.64.0.42",
  "pinRequired": true,
  "fp": "AA:BB:CC:DD:EE:FF:00:11",
  "encSupported": true
}
```
- `hostId`: stable host identifier derived from host identity.
- `fp`: 64-bit colon-hex SHA-256 fingerprint of the host's persistent P-256 SPKI public key (TOFU identity).
- `encSupported`: `true` when P-256 ECDH + AES-256-GCM transport encryption is supported.
- `tailscaleIp`: string or `null` when Tailscale is not active.
- `pinRequired`: `true` if the server requires pairing approval or a PIN on non-loopback transports.

### `hello` (Client -> Host)
```json
{
  "t": "hello",
  "name": "Android Phone",
  "proto": 1,
  "pin": "4821",
  "deviceId": "fp-dev-uuid",
  "authToken": "<previously-issued-token>",
  "pubKey": "<base64-P256-SPKI-DER>",
  "fp": "11:22:33:44:55:66:77:88"
}
```
- `pin`: optional string (used on WebUI or explicit `--pin` mode; ignored for UDP bypass when host runs in default `approval` mode).
- `deviceId` + `authToken`: TOFU reconnect credential issued on first approved pairing.
- `pubKey`: ephemeral client P-256 SPKI DER public key (base64) for ECDH session establishment.

### `pair_pending` (Host -> Client UDP, 1-tap approval mode)
```json
{
  "t": "pair_pending",
  "hostId": "a1b2c3d4e5f6",
  "hostName": "DESKTOP-PC",
  "fp": "AA:BB:CC:DD:EE:FF:00:11",
  "verifyCode": "482-913",
  "timeoutSec": 30
}
```
- Sent when an untrusted UDP client connects in `approval` mode and the desktop host prompts the user to click **Allow** or **Block**.

### `pair_rejected` (Host -> Client UDP)
```json
{ "t": "pair_rejected", "reason": "denied" }
```
- `reason`: `"denied"` or `"blocked"`.

### `welcome` (Host -> Client)
```json
{
  "t": "welcome",
  "hostId": "a1b2c3d4e5f6",
  "hostName": "DESKTOP-PC",
  "os": "windows",
  "version": "1.0.0",
  "tailscaleIp": null,
  "vigem": false,
  "pinOk": true,
  "fp": "AA:BB:CC:DD:EE:FF:00:11",
  "pubKey": "<base64-server-ephemeral-P256-SPKI-DER>",
  "idPubKey": "<base64-host-identity-P256-SPKI-DER>",
  "ecdhSig": "<base64-ECDSA-SHA256-DER-signature>",
  "authToken": "<new-token-on-first-pair>"
}
```
- `vigem`: `true` if ViGEmBus virtual XInput controller driver is available; `false` means keyboard-fallback gamepad mode is active.
- `pinOk`: `false` (default fail-closed if omitted) when authentication failed.
- `idPubKey` + `ecdhSig`: host persistent P-256 public key and `SHA256withECDSA` signature over UTF-8 transcript `flippad-ecdh-v1|<hostId>|<fp>|<clientPubKey>|<serverPubKey>`. Clients verify `formatFingerprint(idPubKey) == fp` and the signature before deriving the session key.

### `enc` (Encrypted UDP Envelope — Bidirectional after `welcome`)
```json
{
  "t": "enc",
  "seq": 1,
  "iv": "<base64-12-byte-nonce>",
  "ct": "<base64-ciphertext>",
  "tag": "<base64-16-byte-gcm-tag>"
}
```
- Session key: 32-byte AES-256-GCM key derived via P-256 ECDH + HKDF-SHA256 (`salt="flippad-v2-salt"`, `info="flippad-v2-aes256gcm"`).
- `seq`: strictly positive 32-bit monotonic counter passed as 4-byte big-endian GCM AAD and validated against a 64-bit sliding anti-replay window.
- Once an encrypted session is established, plaintext input frames are rejected with `error` (`ENC_REQUIRED`).

### `error` (Host -> Client)
```json
{ "t": "error", "code": "AUTH_REQUIRED", "msg": "Not authenticated" }
```
- Common codes: `AUTH_REQUIRED`, `RATE_LIMITED`, `ENC_REQUIRED`, `ENC_INVALID`, `REPLAY`.

### `ping` (Client -> Host, every 2000 ms)
```json
{ "t": "ping", "ts": 1735056000000 }
```

### `pong` (Host -> Client)
```json
{ "t": "pong", "ts": 1735056000000 }
```
- Client echoes `ts` to compute round-trip latency (`rttMs = nowMs - ts`). `pong` never promotes an unauthenticated session to `CONNECTED`.

---

## 3. Input & Telemetry Messages

### `mouse` (Relative pointer, scroll, buttons)
```json
{ "t": "mouse", "dx": 12, "dy": -4, "wheel": 0, "pan": 0, "btn": 1 }
```
- `dx`, `dy`, `wheel`, `pan`: signed integers (`wheel > 0` scrolls up, `wheel < 0` scrolls down; `pan > 0` scrolls right, `pan < 0` scrolls left).
- `btn`: button bitmask (`diff` against previous mask on the host to emit exact button down/up events):
  - `1` (`0x01`): Left
  - `2` (`0x02`): Right
  - `4` (`0x04`): Middle
  - `8` (`0x08`): Back (XButton1)
  - `16` (`0x10`): Forward (XButton2)

### `key` (USB HID keyboard state snapshot)
```json
{ "t": "key", "mod": 1, "keys": [6] }
```
- `mod`: HID modifier bitmask:
  - `1` (`0x01`): Left Ctrl
  - `2` (`0x02`): Left Shift
  - `4` (`0x04`): Left Alt
  - `8` (`0x08`): Left GUI / Win / Cmd
  - `16` (`0x10`): Right Ctrl
  - `32` (`0x20`): Right Shift
  - `64` (`0x40`): Right Alt
  - `128` (`0x80`): Right GUI / Win / Cmd
- `keys`: array of up to 6 active USB HID Keyboard/Keypad Page (`0x07`) Usage IDs (`0x04..0xE7`). Send `mod: 0, keys: []` to release all keys.
- Companion diffs `(mod, keys)` against the previous snapshot so chords (`Ctrl+C`, `Win+D`, `Alt+Tab`) and key holds work cleanly.

### `text` (Unicode string entry)
```json
{ "t": "text", "s": "Hello, FlipPad!" }
```
- Host injects Unicode characters (`KEYEVENTF_UNICODE` on Windows).
- Over Bluetooth HID (no Unicode wire command), Android translates ASCII/supported characters using `HidCharMap`.

### `consumer` (Media / system usage code)
```json
{ "t": "consumer", "id": 233 }
```
- `id`: 16-bit unsigned USB HID Consumer Page (`0x0C`) usage ID (`0` releases):
  - `0x00E2` (`226`): Mute
  - `0x00EA` (`234`): Volume Down
  - `0x00E9` (`233`): Volume Up
  - `0x00B6` (`182`): Previous Track
  - `0x00CD` (`205`): Play / Pause
  - `0x00B5` (`181`): Next Track
  - `0x0070` (`112`): Brightness Down
  - `0x006F` (`111`): Brightness Up
  - `0x0032` (`50`): Sleep
  - `0x0192` (`402`): Calculator
  - `0x0223` (`547`): Browser Home
  - `0x0221` (`545`): Search

### `gamepad` (Analog controller state)
```json
{
  "t": "gamepad",
  "lx": 0.0,
  "ly": 0.0,
  "rx": 0.0,
  "ry": 0.0,
  "lt": 0.0,
  "rt": 0.0,
  "dx": 0,
  "dy": 0,
  "btn": 0,
  "seq": 42
}
```
- `lx`, `ly`, `rx`, `ry`: floats clamped to `[-1.0, 1.0]` (`ly = -1.0` up, `+1.0` down or screen convention consistent across sender & receiver).
- `lt`, `rt`: floats clamped to `[0.0, 1.0]`.
- `dx`, `dy`: D-Pad integers in `{-1, 0, 1}` (`dx=-1` left, `+1` right; `dy=-1` up, `+1` down).
- `seq`: optional monotonic packet sequence number so the host drops stale out-of-order UDP gamepad packets.
- `btn`: 16-bit button bitmask:
  - `1`: A / Cross
  - `2`: B / Circle
  - `4`: X / Square
  - `8`: Y / Triangle
  - `16`: LB / L1
  - `32`: RB / R1
  - `64`: LT digital / L2
  - `128`: RT digital / R2
  - `256`: Back / Select
  - `512`: Start / Menu
  - `1024`: LS / L3
  - `2048`: RS / R3
  - `4096`: Home / Guide

### `battery` (Phone battery telemetry)
```json
{ "t": "battery", "lvl": 87 }
```
- `lvl`: integer clamped to `0..100`.

### `telemetry` (Request: Client -> Host; Response: Host -> Client)
```json
{
  "t": "telemetry",
  "app": "Code.exe",
  "title": "FlipPad — Visual Studio Code",
  "cpu": 18,
  "ram": 52,
  "bat": 84,
  "ac": true,
  "elevated": false
}
```
- Clients send `{ "t": "telemetry" }` to poll active window & system stats; `elevated` (aliased to `admin` on Android) indicates an elevated/UIPI foreground window.

### `clip_get`, `clip_set`, `clipboard`, `clip_ack` (2-Way Clipboard Sync)
```json
{ "t": "clip_get" }
{ "t": "clipboard", "text": "copied from PC" }
{ "t": "clip_set", "text": "copied from phone" }
{ "t": "clip_ack", "ok": true }
```
- Text payloads are truncated to 8,192 characters on the host.

### `system` (Deck quick commands)
```json
{ "t": "system", "cmd": "lock" }
```
Supported `cmd` values:
`lock`, `desktop`, `taskmgr`, `alttab`, `screenshot`, `sleep`, `vol_up`, `vol_down`, `mute`, `bright_up`, `bright_down`.

On `BLUETOOTH_HID` mode (where there is no companion daemon), Android maps `system` commands directly to OS-aware HID chords / Consumer Control usages so Deck buttons stay functional on all three transports.

---

## 4. Bluetooth USB HID 1.11 Report IDs

Composite HID descriptor profiles:
- **`COMBO_ALL`**: Report IDs `1, 2, 3, 4, 5`
- **`MOUSE_KB_MEDIA`**: Report IDs `1, 2, 3, 5` (compatibility fallback for hosts that misbehave with composite gamepads)

| Report ID | Device | Direction | Payload Layout (excluding Report ID byte) |
| --- | --- | --- | --- |
| `1` | Keyboard | Input (8 bytes) | `[modifiers:u8, reserved:u8(0), key0..key5:u8[6]]` (+ 5-bit LED Output + 3-bit pad, 1 byte) |
| `2` | Mouse | Input (5 bytes) | `[buttons:u8(5 bits + 3 pad), dx:i8, dy:i8, wheel:i8, acPan:i8]` |
| `3` | Consumer Control | Input (2 bytes) | `[usageLow:u8, usageHigh:u8]` (16-bit LE Consumer Page usage) |
| `4` | Gamepad | Input (9 bytes) | `[lx:i8(-127..127), ly:i8(-127..127), rx:i8(-127..127), ry:i8(-127..127), lt:u8(0..255), rt:u8(0..255), hatAndPad:u8(4-bit hat 1..8 N..NW, null=0 + 4-bit pad), btnLow:u8, btnHigh:u8]` |
| `5` | Battery Strength | Input (1 byte) | `[level:u8 (0..100)]` |

Notes:
- Bluetooth HID mouse deltas exceeding `[-127, 127]` are chunked via `PointerMath.chunks()` so no overflow or wrap occurs.
- Keyboard chords use configurable press spacing (`0..100 ms`, default `12 ms`) via `ChordScheduler` to prevent dropped modifier shortcuts on Windows.
- Battery report matches HID Generic Device / Battery Strength (`0x06`/`0x85` or Battery Service usage `0x0020` / `0x0021` or standard `0x05, 0x06, 0x09, 0x20` — exact byte sequence validated in `FlipPadHidDescriptorTest`).
