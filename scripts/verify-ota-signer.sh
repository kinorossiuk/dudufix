#!/usr/bin/env bash
set -euo pipefail

APK="${1:?Usage: verify-ota-signer.sh APK}"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" && -f "$ROOT_DIR/local.properties" ]]; then
  SDK_DIR=$(sed -n 's/^sdk.dir=//p' "$ROOT_DIR/local.properties")
fi
APKSIGNER="$SDK_DIR/build-tools/35.0.0/apksigner"
if [[ ! -x "$APKSIGNER" ]]; then
  echo "Android Build Tools 35.0.0 apksigner was not found. Set ANDROID_HOME to the SDK path." >&2
  exit 1
fi

# Public certificate of the fixed GitHub Actions signing key, used from v1.0.7 onward.
EXPECTED_SIGNER=ccb79aa7162b8291420341c27399d1b0691b4aeb24722207e982ae8ea4196530
REPORT=$("$APKSIGNER" verify --min-sdk-version 28 --print-certs "$APK")
SIGNER=$(awk '/^Signer #[0-9]+ certificate SHA-256 digest: / {print $NF}' <<< "$REPORT")
if [[ "$SIGNER" != "$EXPECTED_SIGNER" ]]; then
  echo "APK certificate does not match the Dudufix OTA signing certificate." >&2
  exit 1
fi
echo "Verified Dudufix OTA signing certificate $SIGNER"
