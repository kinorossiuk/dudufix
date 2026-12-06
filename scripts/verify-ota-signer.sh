#!/usr/bin/env bash
set -euo pipefail

APK="${1:?Usage: verify-ota-signer.sh APK}"
ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
SDK_DIR="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$SDK_DIR" && -f "$ROOT_DIR/local.properties" ]]; then
  SDK_DIR=$(sed -n 's/^sdk\.dir=//p' "$ROOT_DIR/local.properties" | head -n1 | tr -d '\r')
fi
APKSIGNER=$(ls -d "$SDK_DIR"/build-tools/*/apksigner 2>/dev/null | sort -V | tail -n1 || true)
if [[ -z "$APKSIGNER" || ! -x "$APKSIGNER" ]]; then
  echo "Android Build Tools apksigner was not found under $SDK_DIR/build-tools. Set ANDROID_HOME to the SDK path." >&2
  exit 1
fi

# Public certificate of the fixed GitHub Actions signing key, used from v1.0.7 onward.
EXPECTED_SIGNER=ccb79aa7162b8291420341c27399d1b0691b4aeb24722207e982ae8ea4196530
REPORT=$("$APKSIGNER" verify --min-sdk-version 28 --print-certs "$APK")
# Newer apksigner versions print the signing scheme before each signer.
SIGNER_DIGESTS=$(awk '/^(Signer #[0-9]+|V[0-9]+(\.[0-9]+)? Signer( #[0-9]+)?):? certificate SHA-256 digest: / {print $NF}' <<< "$REPORT" | sort -u)
if [[ "$SIGNER_DIGESTS" != "$EXPECTED_SIGNER" ]]; then
  echo "APK certificate does not match the Dudufix OTA signing certificate." >&2
  exit 1
fi
echo "Verified Dudufix OTA signing certificate $SIGNER_DIGESTS"
