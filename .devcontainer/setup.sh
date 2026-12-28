#!/usr/bin/env bash
set -euo pipefail

REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SDK_ROOT="${ANDROID_HOME:-/usr/local/android-sdk}"
CMDLINE_URL="https://dl.google.com/android/repository/commandlinetools-linux-11076708_latest.zip"
CMDLINE_SHA256="${ANDROID_CMDLINE_SHA256:-}"

echo "[FlipPad Cloud] Setting up Android SDK 35 at ${SDK_ROOT}..."
sudo mkdir -p "${SDK_ROOT}/cmdline-tools"
sudo chown -R "$(whoami)":"$(whoami)" "${SDK_ROOT}"

if [ ! -x "${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" ]; then
  TMP_ZIP="$(mktemp /tmp/cmdline-tools-XXXXXX.zip)"
  TMP_DIR="$(mktemp -d /tmp/cmdline-tools-XXXXXX)"
  trap 'rm -rf "${TMP_ZIP}" "${TMP_DIR}"' EXIT
  curl -fsSL --proto '=https' --tlsv1.2 "${CMDLINE_URL}" -o "${TMP_ZIP}"
  if [ -n "${CMDLINE_SHA256}" ]; then
    echo "${CMDLINE_SHA256}  ${TMP_ZIP}" | sha256sum -c -
  else
    echo "[FlipPad Cloud] WARNING: Set ANDROID_CMDLINE_SHA256 to enforce checksum verification for commandlinetools." >&2
  fi
  unzip -q "${TMP_ZIP}" -d "${TMP_DIR}"
  mv "${TMP_DIR}/cmdline-tools" "${SDK_ROOT}/cmdline-tools/latest"
  rm -rf "${TMP_ZIP}" "${TMP_DIR}"
  trap - EXIT
fi

{ yes || true; } | "${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" --licenses >/dev/null
"${SDK_ROOT}/cmdline-tools/latest/bin/sdkmanager" \
  "platform-tools" \
  "platforms;android-35" \
  "build-tools;35.0.0"

echo "sdk.dir=${SDK_ROOT}" > "${REPO_ROOT}/android/local.properties"
chmod +x "${REPO_ROOT}/android/gradlew"

echo "[FlipPad Cloud] Companion tests run on windows-latest CI (windows-companion-rs)."

echo "[FlipPad Cloud] Warming Gradle & verifying unit tests..."
(cd "${REPO_ROOT}/android" && ./gradlew :app:testDebugUnitTest --no-daemon --console=plain)

echo "[FlipPad Cloud] Ready! Build APK with: cd android && ./gradlew :app:assembleDebug"
