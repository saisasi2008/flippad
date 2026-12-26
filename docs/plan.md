# FlipPad Build & Verification Plan

Project Root: `<repo-root>\`

## Phase 1 — Foundation & Toolchain (`sdk-setup`)
- [x] Verify existing JDK (`JDK 27` on system PATH) and install side-by-side portable **Eclipse Temurin JDK 17** (`%LOCALAPPDATA%\Android\jdk-17`) without disturbing global `JAVA_HOME` used by other tools.
- [x] Install official Android SDK command-line tools (`%LOCALAPPDATA%\Android\Sdk`) + `android` CLI (`1.1.17205650`), accept licenses, and install `platform-tools`, `platforms;android-35`, and `build-tools;35.0.0`.
- [x] Install Gradle `8.10.2` and generate project Gradle wrapper (`gradlew`, `gradlew.bat`, `gradle/wrapper/**`).
- [x] Author `android/` build config (`settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `local.properties`, `app/build.gradle.kts`, `app/proguard-rules.pro`, `AndroidManifest.xml`).
- [x] Author `protocol/schema.md`, `docs/spec.md`, `docs/plan.md`, `README.md`.
- [x] Log every downloaded/installed artifact in `<local-inventory-log>`.

## Phase 2 — Parallel Module Implementation
- **`bt-core`:** `dev.flippad.domain` (pure Kotlin models, `PointerMath`, `HidCharMap`, `ActionSequenceParser`, `ChordScheduler`, `FlipPadTransport`) + `dev.flippad.bluetooth` (`FlipPadHidDescriptor`, `HidLifecycle`, `BluetoothHidService`, `BluetoothHidManager`) + JVM unit tests.
- **`transport-net`:** `dev.flippad.transport` (`WireCodec`, `WifiUdpTransport`, `UsbAdbTransport`, `ConnectionHub`) + `dev.flippad.sensors` (`MotionFilter`, `MotionEngine`, `BatteryMonitor`) + `dev.flippad.audio` (`KeySoundSynth`) + `dev.flippad.data` (`FlipPadSettings`, `FlipPadPrefs`) + JVM unit tests.
- **`ui-flipper`:** `FlipPadApp`, `MainActivity`, Flipper Zero orange-on-black theme/chrome, `FlipPadViewModel`, 5 complete screens (`PAD`, `GAME`, `KEY`, `DECK`, `LINK`), launcher vector/adaptive icons, string & theme resources.
- **`win-companion`:** Replaced by pure-Rust single-binary companion in `windows-companion-rs/` (`src/{crypto,registry,protocol,qr,input,server,tray,main}.rs`, embedded `web/` PWA, `cargo test` suite).

## Phase 3 — Integration & Verification (`verifier`)
- [x] Cross-side contract audit: `protocol/schema.md` vs Android `WireCodec`/transports vs `windows-companion-rs/src/{server,protocol,crypto}.rs`.
- [ ] License & API 30 (Android 11) permission-guard audit.
- [ ] Verify `<local-inventory-log>` inventory entries.
- [x] Run `cargo test` in `<repo-root>\windows-companion-rs\` and live `--dry-run` smoke check (UDP + TCP ADB + HTTP/WS).
- [ ] Run `.\gradlew.bat testDebugUnitTest assembleDebug` in `<repo-root>\android\`.
- [ ] Deploy APK to connected Android test device (Android 11 / API 30) via `adb`.
- [ ] Verify zero crashes (`logcat -d -b crash`), test `adb reverse tcp:37284 tcp:37284` handshake against `--dry-run` companion.
- [ ] Capture and inspect screenshots of `PAD`, `GAME`, `KEY`, `DECK`, and `LINK` on `720 x 1544` for clipping, overlap, contrast, and Flipper aesthetic quality.
- [ ] Cleanly stop all temporary test processes.
