#!/usr/bin/env bash
set -euo pipefail

# One-time ADB setup for FYT 7862S (DUDU OS 260210 / Stock FYT)
# Usage: ./scripts/grant-fyt-permissions.sh [device_ip:5555]

TARGET="${1:-}"
if [ -n "$TARGET" ]; then
  adb connect "$TARGET"
fi

PKG="com.dudufix.cockpit"
SVC="com.dudufix.cockpit/com.dudufix.cockpit.service.DudufixSplitAccessibilityService"
APK="dist/dudufix-fyt7862s.apk"

if [ -f "$APK" ]; then
  echo "[1/5] Installing $APK ..."
  adb install -r "$APK"
else
  echo "[1/5] APK not found at $APK, skipping install"
fi

echo "[2/5] Granting WRITE_SECURE_SETTINGS (survives FYT sleep/reboot)..."
adb shell pm grant "$PKG" android.permission.WRITE_SECURE_SETTINGS

echo "[3/5] Allowing overlay, battery/doze whitelist, and Freeform PIP..."
adb shell appops set "$PKG" SYSTEM_ALERT_WINDOW allow
adb shell dumpsys deviceidle whitelist +"$PKG"
adb shell settings put global enable_freeform_support 1
adb shell settings put global force_resizable_activities 1

echo "[4/5] Enabling Dudufix Accessibility Service (preserving existing services)..."
EXISTING=$(adb shell settings get secure enabled_accessibility_services | tr -d '\r')
if [ -z "$EXISTING" ] || [ "$EXISTING" = "null" ]; then
  MERGED="$SVC"
elif echo "$EXISTING" | grep -qi "$PKG"; then
  MERGED="$EXISTING"
else
  MERGED="$EXISTING:$SVC"
fi
adb shell settings put secure enabled_accessibility_services "$MERGED"
adb shell settings put secure accessibility_enabled 1

echo "[5/5] Verifying granted state..."
adb shell dumpsys package "$PKG" | grep -E "WRITE_SECURE_SETTINGS|SYSTEM_ALERT_WINDOW" || true
echo "Done. Dudufix will now self-heal Accessibility on every boot and ACC wake."
echo "Note: If Freeform PIP (enable_freeform_support=1 / force_resizable_activities=1) was newly enabled, reboot the head unit once for Android 10 ActivityTaskManagerService to apply it."
