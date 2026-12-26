#!/usr/bin/env bash
set -euo pipefail

SDK_ROOT="${ANDROID_HOME:-/usr/local/android-sdk}"
CMDLINE_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"

echo "[FlipPad Cloud] Setting up Android SDK 35 at ${SDK_ROOT}..."
sudo mkdir -p "${SDK_ROOT}/cmdline-tools"
sudo chown -R "$(whoami)":"$(whoami)" "${SDK_ROOT}"

if [ ! -x "${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" ]; then
  TMP_ZIP="$(mktemp /tmp/cmdline-tools-XXXXXX.zip)"
  TMP_DIR="$(mktemp -d /tmp/cmdline-tools-XXXXXX)"
  curl -fsSL "${CMDLINE_URL}" -o "${TMP_ZIP}"
  unzip -q "${TMP_ZIP}" -d "${TMP_DIR}"
  mv "${TMP_DIR}/cmdline-tools" "${SDK_ROOT}/cmdline-tools/latest"
  rm -rf "${TMP_ZIP}" "${TMP_DIR}"
fi

yes | "${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null || true
"${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" \
  "platform-tools" \
  "platforms;android-35" \
  "build-tools;35.0.0"

echo "sdk.dir=${SDK_ROOT}" > android/local.properties
chmod +x android/gradlew

echo "[FlipPad Cloud] Installing Android CLI (best-effort)..."
curl -fsSL https://dl.google.com/android/cli/latest/linux_x86_64/install.sh | bash || \
  echo "[FlipPad Cloud] Android CLI install skipped (optional)."

echo "[FlipPad Cloud] Companion tests run on windows-latest CI (windows-companion-rs)."

echo "[FlipPad Cloud] Warming Gradle & verifying unit tests..."
(cd android && ./gradlew :app:testDebugUnitTest --no-daemon --console=plain)

echo "[FlipPad Cloud] Ready! Build APK with: cd android && ./gradlew :app:assembleDebug"
