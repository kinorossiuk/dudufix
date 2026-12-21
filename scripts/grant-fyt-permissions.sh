#!/usr/bin/env bash
set -euo pipefail

# One-time ADB setup for FYT 7862S (DUDU OS 260210 / Stock FYT)
# Usage: ./scripts/grant-fyt-permissions.sh [device_ip:5555]
# Read-only: ./scripts/grant-fyt-permissions.sh --check-accessibility [device_ip:5555]

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
CHECK_ACCESSIBILITY=false
if [[ "${1:-}" == --check-accessibility ]]; then
  CHECK_ACCESSIBILITY=true
  shift
fi
TARGET="${1:-}"
ADB=(adb)
if [ -n "$TARGET" ]; then
  if [[ "$TARGET" == *:* ]]; then
    adb connect "$TARGET" || true
  fi
  if ! adb -s "$TARGET" get-state >/dev/null 2>&1; then
    echo "Failed to connect to ADB device $TARGET" >&2
    exit 1
  fi
  ADB=(adb -s "$TARGET")
fi

PKG="com.dudufix.cockpit"
SVC="com.dudufix.cockpit/com.dudufix.cockpit.service.DudufixSplitAccessibilityService"
SVC_SHORT="com.dudufix.cockpit/.service.DudufixSplitAccessibilityService"
APK="$ROOT_DIR/dist/dudufix-fyt7862s.apk"

ANDROID_USER=$("${ADB[@]}" shell am get-current-user | tr -d '\r')
if [[ ! "$ANDROID_USER" =~ ^[0-9]+$ ]]; then
  echo "Could not determine the active Android user." >&2
  exit 1
fi

if $CHECK_ACCESSIBILITY; then
  echo "Android user: $ANDROID_USER"
  "${ADB[@]}" shell dumpsys package "$PKG" | awk '
    /WRITE_SECURE_SETTINGS: granted=/ { print; found = 1 }
    END { if (!found) print "WRITE_SECURE_SETTINGS: no grant entry found" }
  '
  ENABLED=$("${ADB[@]}" shell settings --user "$ANDROID_USER" get secure accessibility_enabled | tr -d '\r')
  SERVICES=$("${ADB[@]}" shell settings --user "$ANDROID_USER" get secure enabled_accessibility_services | tr -d '\r')
  echo "accessibility_enabled: $ENABLED"
  case ":$SERVICES:" in
    *":$SVC:"*|*":$SVC_SHORT:"*) echo "Dudufix accessibility service listed: yes" ;;
    *) echo "Dudufix accessibility service listed: no" ;;
  esac
  exit 0
fi

list_packages() {
  local result line
  if ! result=$("${ADB[@]}" shell pm list packages "$@" --user "$ANDROID_USER" "$PKG" | tr -d '\r'); then
    echo "Could not query packages for Android user $ANDROID_USER." >&2
    return 1
  fi
  while IFS= read -r line; do
    if [ -n "$line" ] && [[ ! "$line" =~ ^package:[a-zA-Z0-9._]+$ ]]; then
      echo "Unexpected package query result: $line" >&2
      return 1
    fi
  done <<< "$result"
  printf '%s\n' "$result"
}

INSTALLED=$(list_packages)
if grep -Fxq "package:$PKG" <<< "$INSTALLED"; then
  echo "[1/5] Dudufix is already installed for Android user $ANDROID_USER; keeping it unchanged."
elif [ -f "$APK" ]; then
  KNOWN_PACKAGES=$(list_packages -u)
  if grep -Fxq "package:$PKG" <<< "$KNOWN_PACKAGES"; then
    echo "[1/5] Enabling the existing Dudufix package for Android user $ANDROID_USER..."
    if ! INSTALL_RESULT=$("${ADB[@]}" shell pm install-existing --user "$ANDROID_USER" "$PKG" | tr -d '\r') ||
      [ "$INSTALL_RESULT" != "Package $PKG installed for user: $ANDROID_USER" ]; then
      echo "Could not enable the existing package; refusing to replace it." >&2
      echo "$INSTALL_RESULT" >&2
      exit 1
    fi
  else
    echo "[1/5] Installing $APK for Android user $ANDROID_USER ..."
    "${ADB[@]}" install --user "$ANDROID_USER" "$APK"
  fi
else
  echo "[1/5] APK not found at $APK, skipping install"
fi

echo "[2/5] Granting WRITE_SECURE_SETTINGS for Dudufix accessibility recovery..."
"${ADB[@]}" shell pm grant --user "$ANDROID_USER" "$PKG" android.permission.WRITE_SECURE_SETTINGS

echo "[3/5] Allowing overlay, battery/doze whitelist, and Freeform PIP..."
"${ADB[@]}" shell appops set --user "$ANDROID_USER" "$PKG" SYSTEM_ALERT_WINDOW allow
"${ADB[@]}" shell dumpsys deviceidle whitelist +"$PKG"
"${ADB[@]}" shell settings put global enable_freeform_support 1
"${ADB[@]}" shell settings put global force_resizable_activities 1

echo "[4/5] Enabling Dudufix Accessibility Service (preserving existing services)..."
EXISTING=$("${ADB[@]}" shell settings --user "$ANDROID_USER" get secure enabled_accessibility_services | tr -d '\r')
MERGED=$(python3 -c '
import sys
existing, full, short = sys.argv[1], sys.argv[2], sys.argv[3]
parts = [p.strip() for p in existing.split(":") if p.strip() and p.strip() != "null"]
if not any(p.lower() in (full.lower(), short.lower()) for p in parts):
    parts.append(full)
print(":".join(parts))
' "$EXISTING" "$SVC" "$SVC_SHORT")
"${ADB[@]}" shell settings --user "$ANDROID_USER" put secure enabled_accessibility_services "'$MERGED'"
"${ADB[@]}" shell settings --user "$ANDROID_USER" put secure accessibility_enabled 1

if [ -n "${DUDUFIX_GITHUB_TOKEN:-}" ]; then
  echo "[4.5/5] Registering GitHub log upload token via ADB broadcast..."
  "${ADB[@]}" shell am broadcast --user "$ANDROID_USER" -n "$PKG/.receiver.AdbConfigReceiver" -a "$PKG.ACTION_SET_GITHUB_TOKEN" --es token "$DUDUFIX_GITHUB_TOKEN"
fi

echo "[5/5] Verifying granted state..."
"${ADB[@]}" shell dumpsys package "$PKG" | grep -E "WRITE_SECURE_SETTINGS|SYSTEM_ALERT_WINDOW" || true
echo "Done. Dudufix can restore Accessibility while WRITE_SECURE_SETTINGS remains granted."
echo "Note: If Freeform PIP (enable_freeform_support=1 / force_resizable_activities=1) was newly enabled, reboot the head unit once for Android 10 ActivityTaskManagerService to apply it."
