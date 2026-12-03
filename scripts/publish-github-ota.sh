#!/usr/bin/env bash
set -euo pipefail

# Build release APK, generate dist/version.json + dist/dudufix-fyt7862s.apk,
# and optionally publish to GitHub Releases (kinorossiuk/dudufix) when GITHUB_TOKEN is set.
# Usage:
#   ./scripts/publish-github-ota.sh [--skip-build] ["Release notes"]

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT_DIR"

REPO="${GITHUB_REPO:-kinorossiuk/dudufix}"
SKIP_BUILD=false
NOTES=""

for arg in "$@"; do
  if [ "$arg" = "--skip-build" ]; then
    SKIP_BUILD=true
  elif [ -z "$NOTES" ]; then
    NOTES="$arg"
  fi
done

VERSION_CODE=$(grep -E "versionCode\s*=" app/build.gradle.kts | head -n1 | sed -E 's/.*=\s*([0-9]+).*/\1/')
VERSION_NAME=$(grep -E "versionName\s*=" app/build.gradle.kts | head -n1 | sed -E 's/.*=\s*"([^"]+)".*/\1/')

if [ -z "$VERSION_CODE" ] || [ -z "$VERSION_NAME" ]; then
  echo "Failed to parse versionCode or versionName from app/build.gradle.kts" >&2
  exit 1
fi

if [ -z "$NOTES" ]; then
  NOTES="FYT 7862S Freeform PIP 및 OBD 수온 연동 릴리스 (${VERSION_NAME})"
fi

if [ "$SKIP_BUILD" = false ]; then
  echo "[1/4] Building release APK (${VERSION_NAME}, code ${VERSION_CODE})..."
  ./gradlew assembleRelease
else
  echo "[1/4] Skipping Gradle build (--skip-build)"
fi

RELEASE_APK="app/build/outputs/apk/release/app-release.apk"
if [ ! -f "$RELEASE_APK" ]; then
  echo "Release APK not found at $RELEASE_APK" >&2
  exit 1
fi

# The manifest version comes from Gradle, but with --skip-build the APK may be
# a stale artifact from an older build. Publishing that pair would tell devices
# on the old build that an update exists and then hand them the same APK
# forever, so the archive's own version must match the manifest source.
resolve_aapt2() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -z "$sdk" ] && [ -f local.properties ]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' local.properties | head -n1)
  fi
  [ -n "$sdk" ] || return 1
  ls -d "$sdk"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -n1
}

AAPT2_BIN=$(resolve_aapt2 || true)
if [ -z "$AAPT2_BIN" ] || [ ! -x "$AAPT2_BIN" ]; then
  echo "aapt2 not found. Set ANDROID_HOME or sdk.dir in local.properties so the APK version can be verified." >&2
  exit 1
fi
PACKAGE_LINE=$("$AAPT2_BIN" dump badging "$RELEASE_APK" 2>/dev/null | grep '^package:' | head -n1)
APK_VERSION_CODE=$(printf '%s\n' "$PACKAGE_LINE" | sed -n "s/.*versionCode='\([0-9][0-9]*\)'.*/\1/p")
APK_VERSION_NAME=$(printf '%s\n' "$PACKAGE_LINE" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
if [ "$APK_VERSION_CODE" != "$VERSION_CODE" ] || [ "$APK_VERSION_NAME" != "$VERSION_NAME" ]; then
  echo "Release APK is ${APK_VERSION_NAME:-unknown} (code ${APK_VERSION_CODE:-unknown}) but app/build.gradle.kts declares ${VERSION_NAME} (code ${VERSION_CODE})." >&2
  echo "The APK is stale (for example after --skip-build). Run ./gradlew assembleRelease first." >&2
  exit 1
fi
echo "[1/4] APK version verified: ${APK_VERSION_NAME} (code ${APK_VERSION_CODE})"

if [ -n "${DUDUFIX_OTA_KEYSTORE:-}" ] || [ -n "${GITHUB_TOKEN:-}" ]; then
  bash scripts/verify-ota-signer.sh "$RELEASE_APK"
else
  echo "Warning: Built without DUDUFIX_OTA_KEYSTORE (debug-signed). Do NOT upload this APK to official GitHub OTA." >&2
fi

mkdir -p dist
TARGET_APK="dist/dudufix-fyt7862s.apk"
VERSIONED_APK="dist/dudufix-fyt7862s-${VERSION_NAME}.apk"
cp "$RELEASE_APK" "$TARGET_APK"
cp "$RELEASE_APK" "$VERSIONED_APK"

APK_SIZE=$(stat -c%s "$TARGET_APK")
APK_SHA256=$(sha256sum "$TARGET_APK" | awk '{print $1}')
TAG="v${VERSION_NAME}"

echo "[2/4] Writing dist/version.json (size=${APK_SIZE}, sha256=${APK_SHA256})..."
REPO="$REPO" \
TAG="$TAG" \
VERSION_CODE="$VERSION_CODE" \
VERSION_NAME="$VERSION_NAME" \
APK_SIZE="$APK_SIZE" \
APK_SHA256="$APK_SHA256" \
NOTES="$NOTES" \
python3 - <<'PY'
import json
import os

repo = os.environ["REPO"]
tag = os.environ["TAG"]
data = {
    "versionCode": int(os.environ["VERSION_CODE"]),
    "versionName": os.environ["VERSION_NAME"],
    "apkFile": "dudufix-fyt7862s.apk",
    "apkUrl": f"https://github.com/{repo}/releases/download/{tag}/dudufix-fyt7862s.apk",
    "apkSizeBytes": int(os.environ["APK_SIZE"]),
    "sha256": os.environ["APK_SHA256"],
    "notes": os.environ["NOTES"],
}
with open("dist/version.json", "w", encoding="utf-8") as f:
    json.dump(data, f, ensure_ascii=False, indent=2)
    f.write("\n")
PY

if [ -n "${GITHUB_TOKEN:-}" ]; then
  echo "[3/4] Creating or fetching GitHub release ${TAG} on ${REPO}..."
  API_BASE="https://api.github.com/repos/${REPO}"
  AUTH_HEADER="Authorization: Bearer ${GITHUB_TOKEN}"
  RELEASE_JSON=$(curl -sS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/tags/${TAG}" || true)
  RELEASE_ID=$(python3 -c 'import sys, json; d=json.loads(sys.stdin.read() or "{}"); print(d.get("id", ""))' <<< "$RELEASE_JSON")
  RELEASE_DRAFT=$(python3 -c 'import sys, json; d=json.loads(sys.stdin.read() or "{}"); print(str(d.get("draft", "")).lower())' <<< "$RELEASE_JSON")

  # GET /releases/tags/<tag> returns only published releases. A draft left by
  # an interrupted upload is invisible to it, so retrying would send another
  # create request and GitHub would reject it because the tag is already
  # attached to that draft. Find the release through the list endpoint instead.
  if [ -z "$RELEASE_ID" ]; then
    PAGE=1
    while [ "$PAGE" -le 10 ] && [ -z "$RELEASE_ID" ]; do
      RELEASES_JSON=$(curl -sS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases?per_page=100&page=${PAGE}" || true)
      MATCH=$(MATCH_TAG="$TAG" python3 -c '
import json, os, sys
tag = os.environ["MATCH_TAG"]
data = json.loads(sys.stdin.read() or "[]")
match = next((r for r in data if isinstance(r, dict) and r.get("tag_name") == tag), None)
print(str(match.get("id", "")) + ":" + str(bool(match.get("draft"))).lower() if match else "")
' <<< "$RELEASES_JSON")
      if [ -n "$MATCH" ]; then
        RELEASE_ID="${MATCH%%:*}"
        RELEASE_DRAFT="${MATCH##*:}"
        echo "Found existing release ${TAG} (draft=${RELEASE_DRAFT}); reusing it."
      else
        PAGE_COUNT=$(python3 -c 'import json, sys; d = json.loads(sys.stdin.read() or "[]"); print(len(d) if isinstance(d, list) else 0)' <<< "$RELEASES_JSON")
        if [ "${PAGE_COUNT:-0}" -lt 100 ]; then break; fi
        PAGE=$((PAGE + 1))
      fi
    done
  fi

  # A published release must never be overwritten with a different build:
  # devices already on that versionCode would never see it as an update.
  if [ -n "$RELEASE_ID" ] && [ "$RELEASE_DRAFT" = "false" ]; then
    EXISTING_ASSETS=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
    EXISTING_VERSION_URL=$(python3 -c 'import sys, json; items=json.load(sys.stdin); print(next((a.get("browser_download_url", "") for a in items if a.get("name") == "version.json"), ""))' <<< "$EXISTING_ASSETS")
    EXISTING_SHA=""
    if [ -n "$EXISTING_VERSION_URL" ]; then
      EXISTING_SHA=$(curl -fsSL "$EXISTING_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("sha256", ""))' 2>/dev/null || true)
    fi
    if [ "$EXISTING_SHA" != "$APK_SHA256" ]; then
      echo "Release ${TAG} already contains a different APK (existing sha256: ${EXISTING_SHA:-unreadable}). Bump versionCode/versionName instead of overwriting the published release." >&2
      exit 1
    fi
    echo "Release ${TAG} already contains this exact APK; keeping the published assets."
    exit 0
  fi

  # Draft-first publishing: the release stays invisible until both assets are
  # uploaded. A failed upload leaves a retryable draft instead of an empty
  # public release that releases/latest could already point at.
  if [ -z "$RELEASE_ID" ]; then
    CREATE_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[2], "body": sys.argv[3], "draft": True, "prerelease": False}))' "$TAG" "Dudufix Cockpit ${VERSION_NAME}" "$NOTES")
    RELEASE_JSON=$(curl -fsSL -X POST -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases" -d "$CREATE_PAYLOAD")
    RELEASE_ID=$(python3 -c 'import sys, json; print(json.load(sys.stdin)["id"])' <<< "$RELEASE_JSON")
  fi

  echo "[4/4] Uploading dudufix-fyt7862s.apk and version.json to release ${RELEASE_ID}..."
  EXISTING_ASSETS=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
  for asset_name in "dudufix-fyt7862s.apk" "version.json"; do
    ASSET_ID=$(python3 -c 'import sys, json; name=sys.argv[1]; items=json.load(sys.stdin); print(next((str(a["id"]) for a in items if a.get("name")==name), ""))' "$asset_name" <<< "$EXISTING_ASSETS")
    if [ -n "$ASSET_ID" ]; then
      curl -fsSL -X DELETE -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/assets/${ASSET_ID}"
    fi
  done

  UPLOAD_BASE="https://uploads.github.com/repos/${REPO}/releases/${RELEASE_ID}/assets"
  curl -fsSL -X POST -H "$AUTH_HEADER" -H "Content-Type: application/vnd.android.package-archive" --data-binary @"$TARGET_APK" "${UPLOAD_BASE}?name=dudufix-fyt7862s.apk" >/dev/null
  curl -fsSL -X POST -H "$AUTH_HEADER" -H "Content-Type: application/json" --data-binary @"dist/version.json" "${UPLOAD_BASE}?name=version.json" >/dev/null

  # Decide the latest pointer before publishing. If the current latest release
  # cannot be inspected, publishing must stop: an API hiccup is not a reason to
  # promote an older build to latest.
  LATEST_JSON=$(curl -sS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/latest" || true)
  LATEST_TAG=$(python3 -c 'import sys, json; print(json.loads(sys.stdin.read() or "{}").get("tag_name", ""))' <<< "$LATEST_JSON")
  MAKE_LATEST="true"
  if [ -z "$LATEST_TAG" ]; then
    RELEASES_JSON=$(curl -sS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases?per_page=100" || true)
    PUBLISHED_COUNT=$(python3 -c 'import sys, json; data = json.loads(sys.stdin.read() or "[]"); print(len([r for r in data if isinstance(r, dict) and not r.get("draft") and not r.get("prerelease")]) if isinstance(data, list) else -1)' <<< "$RELEASES_JSON")
    if [ "$PUBLISHED_COUNT" != "0" ]; then
      echo "Could not determine the current latest release. Refusing to publish ${TAG} with an unknown latest pointer." >&2
      exit 1
    fi
  elif [ "$LATEST_TAG" != "$TAG" ]; then
    LATEST_VERSION_URL=$(python3 -c 'import sys, json; items = json.load(sys.stdin).get("assets", []); print(next((a.get("browser_download_url", "") for a in items if a.get("name") == "version.json"), ""))' <<< "$LATEST_JSON")
    LATEST_CODE=""
    if [ -n "$LATEST_VERSION_URL" ]; then
      LATEST_CODE=$(curl -fsSL "$LATEST_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("versionCode", ""))' 2>/dev/null || true)
    fi
    if ! [[ "${LATEST_CODE:-}" =~ ^[0-9]+$ ]]; then
      echo "Could not read versionCode from the current latest release ${LATEST_TAG}. Refusing to publish ${TAG}." >&2
      exit 1
    fi
    if [ "$VERSION_CODE" -le "$LATEST_CODE" ]; then
      MAKE_LATEST="false"
    fi
  fi

  PUBLISH_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"draft": False, "name": sys.argv[1], "body": sys.argv[2], "make_latest": sys.argv[3]}))' "Dudufix Cockpit ${VERSION_NAME}" "$NOTES" "$MAKE_LATEST")
  curl -fsSL -X PATCH -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}" -d "$PUBLISH_PAYLOAD" >/dev/null
  echo "Published! OTA URL: https://github.com/${REPO}/releases/latest/download/version.json"
else
  echo "[3/4] GITHUB_TOKEN not set; skipping remote upload."
  echo "[4/4] Ready files for manual upload to https://github.com/${REPO}/releases/new (tag: ${TAG}):"
  echo "  - $TARGET_APK"
  echo "  - dist/version.json"
  echo "  Expected OTA URL once uploaded: https://github.com/${REPO}/releases/latest/download/version.json"
fi
