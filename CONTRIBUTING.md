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
- **HID descriptor size guard:** Keep `COMBO_ALL` ≤ 240 bytes so Android 11 / MediaTek SDP records never overflow `uint8_t`.
- **Tests required:** Every protocol, crypto, HID descriptor, or companion handler change must include unit tests (`cargo test` and/or JUnit).
- **Pull Requests:** Keep PRs focused, reference any related issue, and confirm CI passes.
