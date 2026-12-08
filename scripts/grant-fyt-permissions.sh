#!/usr/bin/env bash
set -euo pipefail

# One-time ADB setup for FYT 7862S (DUDU OS 260210 / Stock FYT)
# Usage: ./scripts/grant-fyt-permissions.sh [device_ip:5555]

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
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

if [ -f "$APK" ]; then
  echo "[1/5] Installing $APK ..."
  "${ADB[@]}" install -r "$APK"
else
  echo "[1/5] APK not found at $APK, skipping install"
fi

echo "[2/5] Granting WRITE_SECURE_SETTINGS (survives FYT sleep/reboot)..."
"${ADB[@]}" shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS

echo "[3/5] Allowing overlay, battery/doze whitelist, and Freeform PIP..."
"${ADB[@]}" shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
"${ADB[@]}" shell dumpsys deviceidle whitelist +"$PKG"
"${ADB[@]}" shell settings put global enable_freeform_support 1
"${ADB[@]}" shell settings put global force_resizable_activities 1

echo "[4/5] Enabling Dudufix Accessibility Service (preserving existing services)..."
EXISTING=$("${ADB[@]}" shell settings get secure enabled_accessibility_services | tr -d '\r')
MERGED=$(python3 -c '
import sys
existing, full, short = sys.argv[1], sys.argv[2], sys.argv[3]
parts = [p.strip() for p in existing.split(":") if p.strip() and p.strip() != "null"]
if not any(p.lower() in (full.lower(), short.lower()) for p in parts):
    parts.append(full)
print(":".join(parts))
' "$EXISTING" "$SVC" "$SVC_SHORT")
"${ADB[@]}" shell settings put secure enabled_accessibility_services "'$MERGED'"
"${ADB[@]}" shell settings put secure accessibility_enabled 1

echo "[5/5] Verifying granted state..."
"${ADB[@]}" shell dumpsys package "$PKG" | grep -E "WRITE_SECURE_SETTINGS|SYSTEM_ALERT_WINDOW" || true
echo "Done. Dudufix will now self-heal Accessibility on every boot and ACC wake."
echo "Note: If Freeform PIP (enable_freeform_support=1 / force_resizable_activities=1) was newly enabled, reboot the head unit once for Android 10 ActivityTaskManagerService to apply it."
