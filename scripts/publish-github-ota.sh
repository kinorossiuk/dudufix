#!/usr/bin/env bash
set -euo pipefail

# Build the normal and PIP diagnostic APKs and OTA manifests,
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

VERSION_CODE=$(grep -E "versionCode[[:space:]]*=" app/build.gradle.kts | head -n1 | sed -E 's/.*=[[:space:]]*([0-9]+).*/\1/')
VERSION_NAME=$(grep -E "versionName[[:space:]]*=" app/build.gradle.kts | head -n1 | sed -E 's/.*=[[:space:]]*"([^"]+)".*/\1/')

if [ -z "$VERSION_CODE" ] || [ -z "$VERSION_NAME" ]; then
  echo "Failed to parse versionCode or versionName from app/build.gradle.kts" >&2
  exit 1
fi

if [ -z "$NOTES" ]; then
  NOTES="FYT 7862S Freeform PIP 및 OBD 수온 연동 릴리스 (${VERSION_NAME})"
fi

if [ "$SKIP_BUILD" = false ]; then
  echo "[1/4] Building OTA APKs (${VERSION_NAME}, code ${VERSION_CODE})..."
  ./gradlew assembleRelease assemblePipDiagnostic
else
  echo "[1/4] Skipping Gradle build (--skip-build)"
fi

RELEASE_APK="app/build/outputs/apk/release/app-release.apk"
DIAGNOSTIC_APK="app/build/outputs/apk/pipDiagnostic/app-pipDiagnostic.apk"

# The manifest version comes from Gradle, but with --skip-build the APK may be
# a stale artifact from an older build. Publishing that pair would tell devices
# on the old build that an update exists and then hand them the same APK
# forever, so the archive's own version must match the manifest source.
resolve_aapt2() {
  local sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
  if [ -z "$sdk" ] && [ -f local.properties ]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' local.properties | head -n1 | tr -d '\r')
  fi
  [ -n "$sdk" ] || return 1
  ls -d "$sdk"/build-tools/*/aapt2 2>/dev/null | sort -V | tail -n1
}

AAPT2_BIN=$(resolve_aapt2 || true)
if [ -z "$AAPT2_BIN" ] || [ ! -x "$AAPT2_BIN" ]; then
  echo "aapt2 not found. Set ANDROID_HOME or sdk.dir in local.properties so the APK version can be verified." >&2
  exit 1
fi
verify_apk_version() {
  local apk="$1" expected_version="$2" package_line apk_version_code apk_version_name
  if [ ! -f "$apk" ]; then
    echo "APK not found at $apk" >&2
    return 1
  fi
  package_line=$("$AAPT2_BIN" dump badging "$apk" 2>/dev/null | grep '^package:')
  apk_version_code=$(printf '%s\n' "$package_line" | sed -n "s/.*versionCode='\([0-9][0-9]*\)'.*/\1/p")
  apk_version_name=$(printf '%s\n' "$package_line" | sed -n "s/.*versionName='\([^']*\)'.*/\1/p")
  if [[ "$package_line" != "package: name='com.dudufix.cockpit' "* ||
      "$apk_version_code" != "$VERSION_CODE" || "$apk_version_name" != "$expected_version" ]]; then
    echo "Unexpected APK metadata at $apk: expected com.dudufix.cockpit $expected_version (code $VERSION_CODE), got $package_line." >&2
    return 1
  fi
  echo "[1/4] APK version verified: $apk_version_name (code $apk_version_code)"
}
verify_apk_version "$RELEASE_APK" "$VERSION_NAME"
verify_apk_version "$DIAGNOSTIC_APK" "${VERSION_NAME}-pip-diagnostics"

if [ -n "${DUDUFIX_OTA_KEYSTORE:-}" ] || [ -n "${GITHUB_TOKEN:-}" ]; then
  bash scripts/verify-ota-signer.sh "$RELEASE_APK"
  bash scripts/verify-ota-signer.sh "$DIAGNOSTIC_APK"
else
  echo "Verify the OTA signer of both APKs before uploading them to GitHub Releases." >&2
fi

mkdir -p dist
TARGET_APK="dist/dudufix-fyt7862s.apk"
TARGET_DIAGNOSTIC_APK="dist/dudufix-fyt7862s-pip-diagnostics.apk"
VERSIONED_APK="dist/dudufix-fyt7862s-${VERSION_NAME}.apk"
cp "$RELEASE_APK" "$TARGET_APK"
cp "$RELEASE_APK" "$VERSIONED_APK"
cp "$DIAGNOSTIC_APK" "$TARGET_DIAGNOSTIC_APK"

TAG="v${VERSION_NAME}"
MANIFESTS=("version.json" "version-pip-diagnostics.json")
ASSETS=("${TARGET_APK##*/}" "${TARGET_DIAGNOSTIC_APK##*/}" "${MANIFESTS[@]}")

echo "[2/4] Writing both OTA manifests..."
REPO="$REPO" \
TAG="$TAG" \
VERSION_CODE="$VERSION_CODE" \
VERSION_NAME="$VERSION_NAME" \
NOTES="$NOTES" \
python3 - "$TARGET_APK" "$TARGET_DIAGNOSTIC_APK" "${MANIFESTS[@]}" <<'PY'
import hashlib
import json
import os
import sys
from pathlib import Path

repo = os.environ["REPO"]
tag = os.environ["TAG"]
version_name = os.environ["VERSION_NAME"]
normal_apk, diagnostic_apk, normal_manifest, diagnostic_manifest = sys.argv[1:]
for filename, manifest, name, notes in (
    (normal_apk, normal_manifest, version_name, os.environ["NOTES"]),
    (diagnostic_apk, diagnostic_manifest, version_name + "-pip-diagnostics", "자유창 PIP 진단 로그를 기기에 기록하고 내보낼 수 있습니다."),
):
    apk = Path(filename)
    digest = hashlib.sha256()
    with apk.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    data = {
        "versionCode": int(os.environ["VERSION_CODE"]),
        "versionName": name,
        "apkFile": apk.name,
        "apkUrl": f"https://github.com/{repo}/releases/download/{tag}/{apk.name}",
        "apkSizeBytes": apk.stat().st_size,
        "sha256": digest.hexdigest(),
        "notes": notes,
    }
    Path("dist", manifest).write_text(json.dumps(data, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
PY

if [ -n "${GITHUB_TOKEN:-}" ]; then
  echo "[3/4] Creating or fetching GitHub release ${TAG} on ${REPO}..."
  API_BASE="https://api.github.com/repos/${REPO}"
  AUTH_HEADER="Authorization: Bearer ${GITHUB_TOKEN}"
  # The list API includes drafts for users with push access. With no tag,
  # look for any published stable release to double-check a missing latest.
  find_release() {
    local tag="${1:-}" page=1 releases match draft_match=""
    while true; do
      releases=$(curl -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases?per_page=100&page=${page}") || return 1
      match=$(python3 -c '
import json, sys

tag = sys.argv[1]
releases = json.load(sys.stdin)
if not isinstance(releases, list):
    raise ValueError("Expected a GitHub release list")
draft_candidate = ""
for release in releases:
    if tag:
        if release["tag_name"] != tag:
            continue
        if not release["draft"]:
            print(release["id"], "false", sep=":")
            sys.exit(0)
        if not draft_candidate:
            draft_candidate = str(release["id"]) + ":true"
    else:
        if release["draft"] or release["prerelease"]:
            continue
        print(release["id"], "false", sep=":")
        sys.exit(0)
if len(releases) == 100:
    print("next", draft_candidate, sep="|")
else:
    print("done", draft_candidate, sep="|")
' "$tag" <<< "$releases") || return 1
      if [[ "$match" != next\|* && "$match" != done\|* ]]; then
        printf '%s\n' "$match"
        return
      fi
      local candidate="${match#*|}"
      if [ -z "$draft_match" ] && [ -n "$candidate" ]; then
        draft_match="$candidate"
      fi
      if [[ "$match" == done\|* ]]; then
        printf '%s\n' "$draft_match"
        return
      fi
      page=$((page + 1))
    done
  }

  if ! MATCH=$(find_release "$TAG"); then
    echo "Could not check for an existing release ${TAG}." >&2
    exit 1
  fi
  RELEASE_ID="${MATCH%%:*}"
  RELEASE_DRAFT="${MATCH##*:}"

  # A published release must never be overwritten with a different build:
  # devices already on that versionCode would never see it as an update.
  if [ -n "$RELEASE_ID" ] && [ "$RELEASE_DRAFT" = "false" ]; then
    EXISTING_ASSETS=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
    for required_apk in "${TARGET_APK##*/}" "${TARGET_DIAGNOSTIC_APK##*/}"; do
      HAS_APK=$(python3 -c 'import sys, json; items=json.load(sys.stdin); print("1" if any(a.get("name") == sys.argv[1] for a in items) else "")' "$required_apk" <<< "$EXISTING_ASSETS")
      if [ -z "$HAS_APK" ]; then
        echo "Release ${TAG} already exists with missing APK asset ($required_apk). Bump versionCode/versionName instead of overwriting." >&2
        exit 1
      fi
    done
    for manifest in "${MANIFESTS[@]}"; do
      EXISTING_ASSET_API_URL=$(python3 -c 'import sys, json; items=json.load(sys.stdin); print(next((a.get("url", "") for a in items if a.get("name") == sys.argv[1]), ""))' "$manifest" <<< "$EXISTING_ASSETS")
      EXISTING_VERSION_URL=$(python3 -c 'import sys, json; items=json.load(sys.stdin); print(next((a.get("browser_download_url", "") for a in items if a.get("name") == sys.argv[1]), ""))' "$manifest" <<< "$EXISTING_ASSETS")
      EXISTING_SHA=""
      if [ -n "$EXISTING_ASSET_API_URL" ]; then
        EXISTING_SHA=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/octet-stream" "$EXISTING_ASSET_API_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("sha256", ""))' 2>/dev/null || true)
      fi
      if [ -z "$EXISTING_SHA" ] && [ -n "$EXISTING_VERSION_URL" ]; then
        EXISTING_SHA=$(curl -fsSL "$EXISTING_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("sha256", ""))' 2>/dev/null || true)
      fi
      LOCAL_SHA=$(python3 -c 'import sys, json; print(json.load(open(sys.argv[1]))["sha256"])' "dist/$manifest")
      if [ "$EXISTING_SHA" != "$LOCAL_SHA" ]; then
        echo "Release ${TAG} already exists with different or missing assets ($manifest). Bump versionCode/versionName instead of overwriting." >&2
        exit 1
      fi
    done
    echo "Release ${TAG} already contains both APKs; keeping the published assets."
    exit 0
  fi

  # Draft-first publishing: the release stays invisible until all assets are
  # uploaded. A failed upload leaves a retryable draft instead of an empty
  # public release that releases/latest could already point at.
  if [ -z "$RELEASE_ID" ]; then
    if ! curl -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/git/ref/tags/${TAG}" >/dev/null 2>&1; then
      echo "Remote tag ${TAG} does not exist on ${REPO}. Create and push tag ${TAG} before publishing." >&2
      exit 1
    fi
    CREATE_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[2], "body": sys.argv[3], "draft": True, "prerelease": False}))' "$TAG" "Dudufix Cockpit ${VERSION_NAME}" "$NOTES")
    RELEASE_JSON=$(curl -fsSL -X POST -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases" -d "$CREATE_PAYLOAD")
    RELEASE_ID=$(python3 -c 'import sys, json; print(json.load(sys.stdin)["id"])' <<< "$RELEASE_JSON")
  fi

  echo "[4/4] Uploading both APKs and manifests to release ${RELEASE_ID}..."
  EXISTING_ASSETS=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
  UPLOAD_BASE="https://uploads.github.com/repos/${REPO}/releases/${RELEASE_ID}/assets"
  for asset_name in "${ASSETS[@]}"; do
    ASSET_ID=$(python3 -c 'import sys, json; name=sys.argv[1]; items=json.load(sys.stdin); print(next((str(a["id"]) for a in items if a.get("name")==name), ""))' "$asset_name" <<< "$EXISTING_ASSETS")
    if [ -n "$ASSET_ID" ]; then
      curl -fsSL -X DELETE -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/assets/${ASSET_ID}"
    fi
    case "$asset_name" in
      *.apk) content_type="application/vnd.android.package-archive" ;;
      *.json) content_type="application/json" ;;
    esac
    curl -fsSL -X POST -H "$AUTH_HEADER" -H "Content-Type: $content_type" --data-binary @"dist/$asset_name" "${UPLOAD_BASE}?name=$asset_name" >/dev/null
  done

  # Decide the latest pointer before publishing. If the current latest release
  # cannot be inspected, publishing must stop: an API hiccup is not a reason to
  # promote an older build to latest.
  LATEST_RESPONSE=$(curl -sS -w '\n%{http_code}' -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/latest")
  LATEST_HTTP_STATUS=${LATEST_RESPONSE##*$'\n'}
  MAKE_LATEST="true"
  if [ "$LATEST_HTTP_STATUS" = "404" ]; then
    if ! EXISTING_PUBLISHED=$(find_release) || [ -n "$EXISTING_PUBLISHED" ]; then
      echo "Could not determine the current latest release. Refusing to publish ${TAG} with an unknown latest pointer." >&2
      exit 1
    fi
  elif [ "$LATEST_HTTP_STATUS" = "200" ]; then
    LATEST_JSON=${LATEST_RESPONSE%$'\n'*}
    LATEST_ASSET_API_URL=$(python3 -c 'import sys, json; items = json.load(sys.stdin)["assets"]; print(next((a.get("url", "") for a in items if a["name"] == "version.json"), ""))' <<< "$LATEST_JSON")
    LATEST_VERSION_URL=$(python3 -c 'import sys, json; items = json.load(sys.stdin)["assets"]; print(next((a["browser_download_url"] for a in items if a["name"] == "version.json"), ""))' <<< "$LATEST_JSON")
    LATEST_CODE=""
    if [ -n "$LATEST_ASSET_API_URL" ]; then
      LATEST_CODE=$(curl -fsSL -H "$AUTH_HEADER" -H "Accept: application/octet-stream" "$LATEST_ASSET_API_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("versionCode", ""))' 2>/dev/null || true)
    fi
    if [ -z "$LATEST_CODE" ] && [ -n "$LATEST_VERSION_URL" ]; then
      LATEST_CODE=$(curl -fsSL "$LATEST_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("versionCode", ""))' 2>/dev/null || true)
    fi
    if ! [[ "${LATEST_CODE:-}" =~ ^[1-9][0-9]*$ ]]; then
      echo "Could not read versionCode from the current latest release. Refusing to publish ${TAG}." >&2
      exit 1
    fi
    if [ "$VERSION_CODE" -le "$LATEST_CODE" ]; then
      MAKE_LATEST="false"
    fi
  else
    echo "Could not determine the current latest release (HTTP ${LATEST_HTTP_STATUS}). Refusing to publish ${TAG}." >&2
    exit 1
  fi

  PUBLISH_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"draft": False, "name": sys.argv[1], "body": sys.argv[2], "make_latest": sys.argv[3]}))' "Dudufix Cockpit ${VERSION_NAME}" "$NOTES" "$MAKE_LATEST")
  curl -fsSL -X PATCH -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}" -d "$PUBLISH_PAYLOAD" >/dev/null
  echo "Published! OTA URL: https://github.com/${REPO}/releases/latest/download/version.json"
else
  echo "[3/4] GITHUB_TOKEN not set; skipping remote upload."
  echo "[4/4] Ready files for manual upload to https://github.com/${REPO}/releases/new (tag: ${TAG}):"
  printf '  - dist/%s\n' "${ASSETS[@]}"
  echo "  Expected OTA URL once uploaded: https://github.com/${REPO}/releases/latest/download/version.json"
fi
