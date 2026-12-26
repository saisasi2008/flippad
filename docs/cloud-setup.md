# FlipPad Cloud Setup

FlipPad is ready to build, test, and edit in the cloud using **GitHub Codespaces** and **GitHub Actions**.

## 1. Open in GitHub Codespaces (1-Click Cloud Dev)
1. Open **https://github.com/saisasi2008/flippad**.
2. Click **Code → Codespaces → Create codespace on main**.
3. The included `.devcontainer/` automatically installs:
   - **Temurin JDK 17** & **GitHub CLI (`gh`)**
   - **Android SDK 35** (`platform-tools`, `platforms;android-35`, `build-tools;35.0.0`)
   - **`android/local.properties`** + executable `android/gradlew`
   - **Android CLI** (`linux_x86_64`, optional best-effort)
   - Kotlin, Gradle, YAML, GitLens, and GitHub PR extensions
   - Runs `./gradlew :app:testDebugUnitTest` automatically on first boot (Rust companion CI runs on `windows-latest`)

Build a fresh APK inside Codespaces:
```bash
cd android && ./gradlew :app:assembleDebug --no-daemon --console=plain
```

## 2. GitHub Actions CI & Releases
`.github/workflows/ci.yml` runs on every push/PR to `main` (Rust `fmt`/`clippy`/`test`/release build on `windows-latest` + Android unit tests/debug APK on `ubuntu-latest`).
`.github/workflows/ci-release.yml` also publishes signed GitHub Releases automatically when pushing a `v*` tag (when `FLIPPAD_KEYSTORE_BASE64`, `FLIPPAD_KEYSTORE_PASSWORD`, `FLIPPAD_KEY_ALIAS`, and `FLIPPAD_KEY_PASSWORD` secrets are configured in repository settings).

Artifacts uploaded on CI runs: **`flippad-debug-apk`** and **`flippad-windows-rs-exe`** under **Actions → Artifacts**.

## 3. Connect Your Local PC / Phone (Optional)
- **Local PC install:** `git pull`, then build with `-Dorg.gradle.java.home="<jdk-17-path>"` (if system `JAVA_HOME` is newer than JDK 17) and install via `adb install -r` or `android install`.
- **Tailscale remote control:** Keep `FlipPad.exe` (pure-Rust companion) running on your PC and open `http://<tailscale-ip>:37285` from any phone/browser on your tailnet.

## 4. Antigravity Plugins Checklist (PC)
- **Already installed:** `android-cli`, `github`, `superpowers`, `ui-ux-pro-max`, `impeccable`, `playwright`, `chrome-devtools-plugin`, `coderabbit`.
- Sign in to **GitHub** in **Plugins Manager → GitHub** if you want the agent's built-in `github` plugin tools enabled inside Antigravity too.
