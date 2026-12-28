# Contributing to FlipPad

Thank you for helping make FlipPad a fast, zero-bloat, open-source wireless controller!

## Development Setup
1. **Windows Companion** (Rust):
   ```powershell
   cargo fmt --manifest-path windows-companion-rs/Cargo.toml --check
   cargo clippy --manifest-path windows-companion-rs/Cargo.toml --all-targets -- -D warnings
   cargo test --manifest-path windows-companion-rs/Cargo.toml
   ```
2. **Android App** (JDK 17 + Android SDK 35):
   ```powershell
   cd android
   .\gradlew.bat testDebugUnitTest assembleDebug
   ```

## Engineering Guidelines
- **Pure-Rust companion:** Keep `windows-companion-rs/` free of C/external runtime dependencies and add `// SAFETY:` comments on every `unsafe` block.
- **HID descriptor size guard:** Keep `COMBO_ALL` ≤ 240 bytes (currently 235 bytes, IDs `1..4`) so Android 11 / MediaTek SDP records never overflow `uint8_t`.
- **Tests & lint required:** Every protocol, crypto, HID descriptor, or companion handler change must include unit tests (`cargo test` and/or JUnit) plus `:app:lintDebug`, `cargo clippy --all-targets -- -D warnings`, and `node --check windows-companion-rs/web/app.js` (plus `sw.js`/`desktop.js`).
- **Version-bump checklist:** Keep `windows-companion-rs/Cargo.toml`, `src/protocol.rs::SERVER_VERSION`, `android/app/build.gradle.kts` (`versionName`/`versionCode`), `installer/flippad-setup.iss`, `installer/build-windows-rust.ps1`, `installer/winget/FlipPad.Companion.yaml`, and `web/{index.html,desktop.html}` aligned (enforced by `ci-release.yml`).
- **Pull Requests:** Keep PRs focused, reference any related issue, and confirm CI passes.
