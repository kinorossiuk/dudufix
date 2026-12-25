#!/usr/bin/env bash
set -euo pipefail

# Build Stable, Voice, the PIP migration APK and their OTA manifests,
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
  echo "[1/4] Building Stable, Voice and PIP migration APKs (${VERSION_NAME}, code ${VERSION_CODE})..."
  ./gradlew assembleRelease assembleKwsTrial assemblePipMigration
else
  echo "[1/4] Skipping Gradle build (--skip-build)"
fi

echo "[2/4] Verifying APKs and writing their OTA manifests..."
GITHUB_REPO="$REPO" RELEASE_NOTES="$NOTES" python3 scripts/stage-editions.py --release-assets
APKS=("dudufix-fyt7862s.apk" "dudufix-fyt7862s-voice.apk" "dudufix-fyt7862s-pip-diagnostics.apk")
TAG="v${VERSION_NAME}"
MANIFESTS=("version.json" "version-voice-swap.json" "version-voice.json" "version-pip-diagnostics.json")
ASSETS=("${APKS[@]}" "${MANIFESTS[@]}")

# 1.1.0 reads the diagnostic feed on /latest/ and requires a tag-specific APK URL.
# Check the upload list even when an older copy is still in dist/.
python3 - "$REPO" "$VERSION_NAME" "$VERSION_CODE" "${ASSETS[@]}" <<'PY'
from hashlib import sha256
import json
from pathlib import Path
import sys

repo, version, code, *assets = sys.argv[1:]
feed = "version-pip-diagnostics.json"
apk = "dudufix-fyt7862s-pip-diagnostics.apk"
if feed not in assets or apk not in assets:
    raise ValueError("Missing PIP diagnostic update in the release upload list")
info = json.loads(Path("dist", feed).read_bytes())
path = Path("dist", apk)
if (info["versionName"] != version + "-pip-diagnostics" or info["versionCode"] != int(code)
        or info["apkUrl"] != f"https://github.com/{repo}/releases/download/v{version}/{apk}"
        or info["apkFile"] != apk or info["apkSizeBytes"] != path.stat().st_size):
    raise ValueError("Incompatible PIP diagnostic manifest")
with path.open("rb") as source:
    digest = sha256()
    for block in iter(lambda: source.read(1024 * 1024), b""):
        digest.update(block)
if info["sha256"] != digest.hexdigest():
    raise ValueError("PIP diagnostic APK digest mismatch")
PY

if [ -n "${GITHUB_TOKEN:-}" ]; then
  if [[ ! "$REPO" =~ ^[a-zA-Z0-9_.-]+/[a-zA-Z0-9_.-]+$ ]] ||
    [[ ! "$TAG" =~ ^[a-zA-Z0-9._+-]+$ ]]; then
    echo "Invalid GitHub repository or release tag." >&2
    exit 1
  fi
  API_BASE="https://api.github.com/repos/${REPO}"
  AUTH_HEADER="Authorization: Bearer ${GITHUB_TOKEN}"

  # Resolve the remote tag, including annotated tags, against the checkout
  # that produced the APKs before creating or modifying any release.
  BUILD_HEAD=$(git rev-parse --verify 'HEAD^{commit}')
  if ! TAG_JSON=$(curl -q -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/git/ref/tags/${TAG}"); then
    echo "Could not read remote tag ${TAG} on ${REPO}." >&2
    exit 1
  fi
  if ! TAG_OBJECT=$(python3 -c '
import json, re, sys
data = json.load(sys.stdin)
obj = data["object"]
if data["ref"] != "refs/tags/" + sys.argv[1] or obj["type"] not in ("tag", "commit") or not re.fullmatch(r"[0-9a-f]{40,64}", obj["sha"]):
    raise ValueError("Invalid tag reference")
print(obj["type"], obj["sha"])
' "$TAG" <<< "$TAG_JSON"); then
    echo "Invalid remote tag reference for ${TAG}." >&2
    exit 1
  fi
  read -r TAG_TYPE TAG_SHA <<< "$TAG_OBJECT"
  TAG_DEPTH=0
  while [ "$TAG_TYPE" = "tag" ]; do
    TAG_DEPTH=$((TAG_DEPTH + 1))
    if [ "$TAG_DEPTH" -gt 16 ] ||
      ! TAG_JSON=$(curl -q -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/git/tags/${TAG_SHA}"); then
      echo "Could not resolve annotated tag ${TAG}." >&2
      exit 1
    fi
    if ! TAG_OBJECT=$(python3 -c '
import json, re, sys
obj = json.load(sys.stdin)["object"]
if obj["type"] not in ("tag", "commit") or not re.fullmatch(r"[0-9a-f]{40,64}", obj["sha"]):
    raise ValueError("Invalid tag object")
print(obj["type"], obj["sha"])
' <<< "$TAG_JSON"); then
      echo "Invalid annotated tag object for ${TAG}." >&2
      exit 1
    fi
    read -r TAG_TYPE TAG_SHA <<< "$TAG_OBJECT"
  done
  if [ "$TAG_SHA" != "$BUILD_HEAD" ]; then
    echo "Remote tag ${TAG} points to ${TAG_SHA}, not build HEAD ${BUILD_HEAD}." >&2
    exit 1
  fi

  echo "[3/4] Creating or fetching GitHub release ${TAG} on ${REPO}..."
  # The list API includes drafts for users with push access. With no tag,
  # look for any published stable release to double-check a missing latest.
  find_release() {
    local tag="${1:-}" page=1 releases match draft_match=""
    while true; do
      releases=$(curl -q -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases?per_page=100&page=${page}") || return 1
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
  if [ -n "$MATCH" ] && { [[ ! "$RELEASE_ID" =~ ^[0-9]+$ ]] || [[ "$RELEASE_DRAFT" != true && "$RELEASE_DRAFT" != false ]]; }; then
    echo "Invalid release information for ${TAG}." >&2
    exit 1
  fi

  public_asset_url() {
    python3 -c '
import json, sys
from urllib.parse import urlsplit
data = json.load(sys.stdin)
items = data["assets"] if isinstance(data, dict) else data
matches = [a for a in items if a.get("name") == sys.argv[2]]
url = matches[0].get("browser_download_url", "") if len(matches) == 1 else ""
parts = urlsplit(url)
if parts.scheme == "https" and parts.netloc == "github.com" and parts.path.startswith("/" + sys.argv[1] + "/releases/download/") and parts.path.endswith("/" + sys.argv[2]):
    print(url)
' "$REPO" "$1"
  }

  # A published release must never be overwritten with a different build:
  # devices already on that versionCode would never see it as an update.
  if [ -n "$RELEASE_ID" ] && [ "$RELEASE_DRAFT" = "false" ]; then
    EXISTING_ASSETS=$(curl -q -fsS --connect-timeout 30 --max-time 60 -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
    for filename in "${APKS[@]}"; do
      apk="dist/$filename"
      if ! REMOTE_DIGEST=$(python3 -c '
import json, re, sys
items = json.load(sys.stdin)
matches = [a for a in items if a.get("name") == sys.argv[1]]
if len(matches) != 1:
    raise ValueError("APK asset not found or not unique")
digest = matches[0].get("digest")
if digest is not None and (not isinstance(digest, str) or
                           (digest != "" and not re.fullmatch(r"sha256:[0-9a-f]{64}", digest))):
    raise ValueError("Invalid APK digest")
print(digest or "")
' "${apk##*/}" <<< "$EXISTING_ASSETS"); then
        echo "Could not identify published APK ${apk##*/}." >&2
        exit 1
      fi
      LOCAL_DIGEST="sha256:$(python3 -c '
import hashlib, sys
h = hashlib.sha256()
with open(sys.argv[1], "rb") as source:
    for block in iter(lambda: source.read(1024 * 1024), b""):
        h.update(block)
print(h.hexdigest())
' "$apk")"
      if [ -z "$REMOTE_DIGEST" ]; then
        if ! EXISTING_ASSET_INFO=$(python3 -c '
import json, sys
items = json.load(sys.stdin)
asset = next(a for a in items if a.get("name") == sys.argv[1])
asset_id = asset.get("id")
size = asset.get("size")
if type(asset_id) is not int or asset_id <= 0 or sum(a.get("id") == asset_id for a in items) != 1:
    raise ValueError("Invalid or non-unique APK asset ID")
if type(size) is not int or size <= 0:
    raise ValueError("Invalid APK asset size")
print(asset_id, size)
' "${apk##*/}" <<< "$EXISTING_ASSETS"); then
          echo "Could not identify published APK asset ID and size (${apk##*/})." >&2
          exit 1
        fi
        read -r EXISTING_ASSET_ID EXISTING_ASSET_SIZE <<< "$EXISTING_ASSET_INFO"
        if ! REMOTE_DIGEST=$(python3 - "$REPO" "$EXISTING_ASSET_ID" "$EXISTING_ASSET_SIZE" <<'PY'
import hashlib
import os
import signal
import sys
from urllib.parse import urlsplit
from urllib.request import HTTPRedirectHandler, Request, build_opener

class AssetRedirect(HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        parts = urlsplit(newurl)
        if (parts.scheme != "https" or parts.netloc not in {
            "release-assets.githubusercontent.com",
            "objects.githubusercontent.com",
            "github-releases.githubusercontent.com",
        }):
            raise ValueError("Untrusted APK asset redirect")
        # Do not forward the API authorization or Accept headers to the CDN.
        return Request(newurl)

def timeout(signum, frame):
    raise TimeoutError("APK download timed out")

signal.signal(signal.SIGALRM, timeout)
signal.alarm(300)
url = f"https://api.github.com/repos/{sys.argv[1]}/releases/assets/{sys.argv[2]}"
request = Request(url, headers={
    "Authorization": "Bearer " + os.environ["GITHUB_TOKEN"],
    "Accept": "application/octet-stream",
})
with build_opener(AssetRedirect()).open(request, timeout=30) as response:
    if response.status != 200 or response.headers.get_content_type() == "application/json":
        raise ValueError("GitHub did not return APK bytes")
    digest = hashlib.sha256()
    size = 0
    for block in iter(lambda: response.read(1024 * 1024), b""):
        digest.update(block)
        size += len(block)
        if size > int(sys.argv[3]):
            raise ValueError("Unexpected APK download size")
    if size != int(sys.argv[3]):
        raise ValueError("Incomplete or unexpected APK download")
    content_length = response.headers.get("Content-Length")
    if content_length is not None and int(content_length) != size:
        raise ValueError("Incomplete APK response")
print("sha256:" + digest.hexdigest())
PY
        ); then
          echo "Could not verify published APK bytes (${apk##*/})." >&2
          exit 1
        fi
      fi
      if [ "$REMOTE_DIGEST" != "$LOCAL_DIGEST" ]; then
        echo "Release ${TAG} has a different or unverifiable APK digest (${apk##*/}). Bump versionCode/versionName instead of overwriting." >&2
        exit 1
      fi
    done
    for manifest in "${MANIFESTS[@]}"; do
      EXISTING_ASSET_ID=$(python3 -c 'import sys, json; items=json.load(sys.stdin); matches=[a for a in items if a.get("name") == sys.argv[1]]; print(matches[0].get("id", "") if len(matches) == 1 else "")' "$manifest" <<< "$EXISTING_ASSETS")
      EXISTING_SHA=""
      if [[ "$EXISTING_ASSET_ID" =~ ^[0-9]+$ ]]; then
        EXISTING_SHA=$(curl -q -fsSL --proto-redir '=https' -H "$AUTH_HEADER" -H "Accept: application/octet-stream" "${API_BASE}/releases/assets/${EXISTING_ASSET_ID}" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("sha256", ""))' 2>/dev/null || true)
      fi
      if [ -z "$EXISTING_SHA" ]; then
        EXISTING_VERSION_URL=$(public_asset_url "$manifest" <<< "$EXISTING_ASSETS")
        if [ -n "$EXISTING_VERSION_URL" ]; then
          EXISTING_SHA=$(curl -q -fsSL --proto '=https' --proto-redir '=https' "$EXISTING_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("sha256", ""))' 2>/dev/null || true)
        fi
      fi
      LOCAL_SHA=$(python3 -c 'import sys, json; print(json.load(open(sys.argv[1]))["sha256"])' "dist/$manifest")
      if [ "$EXISTING_SHA" != "$LOCAL_SHA" ]; then
        echo "Release ${TAG} already exists with different or missing assets ($manifest). Bump versionCode/versionName instead of overwriting." >&2
        exit 1
      fi
    done
    echo "Release ${TAG} already contains the verified APKs and manifests."
    exit 0
  fi

  # Draft-first publishing: the release stays invisible until all assets are
  # uploaded. A failed upload leaves a retryable draft instead of an empty
  # public release that releases/latest could already point at.
  if [ -z "$RELEASE_ID" ]; then
    CREATE_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"tag_name": sys.argv[1], "name": sys.argv[2], "body": sys.argv[3], "draft": True, "prerelease": False}))' "$TAG" "Dudufix Cockpit ${VERSION_NAME}" "$NOTES")
    RELEASE_JSON=$(curl -q -fsSL --proto-redir '=https' -X POST -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases" -d "$CREATE_PAYLOAD")
    RELEASE_ID=$(python3 -c 'import sys, json; print(json.load(sys.stdin)["id"])' <<< "$RELEASE_JSON")
  fi
  if ! [[ "$RELEASE_ID" =~ ^[0-9]+$ ]]; then
    echo "Invalid release ID for ${TAG}." >&2
    exit 1
  fi

  echo "[4/4] Uploading the APKs and OTA manifests to release ${RELEASE_ID}..."
  EXISTING_ASSETS=$(curl -q -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
  UPLOAD_BASE="https://uploads.github.com/repos/${REPO}/releases/${RELEASE_ID}/assets"
  for asset_name in "${ASSETS[@]}"; do
    ASSET_ID=$(python3 -c 'import sys, json; name=sys.argv[1]; items=json.load(sys.stdin); print(next((str(a["id"]) for a in items if a.get("name")==name), ""))' "$asset_name" <<< "$EXISTING_ASSETS")
    if [ -n "$ASSET_ID" ]; then
      if ! [[ "$ASSET_ID" =~ ^[0-9]+$ ]]; then
        echo "Invalid asset ID for ${asset_name}." >&2
        exit 1
      fi
      curl -q -fsSL --proto-redir '=https' -X DELETE -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/assets/${ASSET_ID}"
    fi
    case "$asset_name" in
      *.apk) content_type="application/vnd.android.package-archive" ;;
      *.json) content_type="application/json" ;;
    esac
    curl -q -fsSL --proto-redir '=https' -X POST -H "$AUTH_HEADER" -H "Content-Type: $content_type" --data-binary @"dist/$asset_name" "${UPLOAD_BASE}?name=$asset_name" >/dev/null
  done

  # Confirm the draft contains the complete, verified pair for each channel.
  DRAFT_ASSETS=$(curl -q -fsS -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}/assets")
  python3 -c '
import hashlib, json, sys
from pathlib import Path
assets = json.load(sys.stdin)
if sorted(a["name"] for a in assets) != sorted(sys.argv[1:]):
    raise ValueError("Unexpected or missing release artifacts in the draft")
for asset in assets:
    path = Path("dist") / asset["name"]
    if asset["state"] != "uploaded" or asset["size"] != path.stat().st_size:
        raise ValueError(f"Incomplete upload of {path}")
    if asset.get("digest"):
        h = hashlib.sha256()
        with path.open("rb") as source:
            for block in iter(lambda: source.read(1024 * 1024), b""):
                h.update(block)
        if asset["digest"] != "sha256:" + h.hexdigest():
            raise ValueError(f"Upload digest mismatch for {path}")
' "${ASSETS[@]}" <<< "$DRAFT_ASSETS"

  # Decide the latest pointer before publishing. If the current latest release
  # cannot be inspected, publishing must stop: an API hiccup is not a reason to
  # promote an older build to latest.
  LATEST_RESPONSE=$(curl -q -sS -w '\n%{http_code}' -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/latest")
  LATEST_HTTP_STATUS=${LATEST_RESPONSE##*$'\n'}
  MAKE_LATEST="true"
  if [ "$LATEST_HTTP_STATUS" = "404" ]; then
    if ! EXISTING_PUBLISHED=$(find_release) || [ -n "$EXISTING_PUBLISHED" ]; then
      echo "Could not determine the current latest release. Refusing to publish ${TAG} with an unknown latest pointer." >&2
      exit 1
    fi
  elif [ "$LATEST_HTTP_STATUS" = "200" ]; then
    LATEST_JSON=${LATEST_RESPONSE%$'\n'*}
    LATEST_ASSET_ID=$(python3 -c 'import sys, json; items=json.load(sys.stdin)["assets"]; matches=[a for a in items if a.get("name") == "version.json"]; print(matches[0].get("id", "") if len(matches) == 1 else "")' <<< "$LATEST_JSON")
    LATEST_CODE=""
    if [[ "$LATEST_ASSET_ID" =~ ^[0-9]+$ ]]; then
      LATEST_CODE=$(curl -q -fsSL --proto-redir '=https' -H "$AUTH_HEADER" -H "Accept: application/octet-stream" "${API_BASE}/releases/assets/${LATEST_ASSET_ID}" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("versionCode", ""))' 2>/dev/null || true)
    fi
    if [ -z "$LATEST_CODE" ]; then
      LATEST_VERSION_URL=$(public_asset_url "version.json" <<< "$LATEST_JSON")
      if [ -n "$LATEST_VERSION_URL" ]; then
        LATEST_CODE=$(curl -q -fsSL --proto '=https' --proto-redir '=https' "$LATEST_VERSION_URL" | python3 -c 'import sys, json; print(json.load(sys.stdin).get("versionCode", ""))' 2>/dev/null || true)
      fi
    fi
    if ! [[ "${LATEST_CODE:-}" =~ ^[1-9][0-9]*$ ]]; then
      echo "Could not read versionCode from the current latest release. Refusing to publish ${TAG}." >&2
      exit 1
    fi
    # The final side-by-side release has Stable 37 and Voice 38. New releases
    # ship an equal-code pair and must advance past both previous editions.
    LATEST_VOICE_URL=$(public_asset_url "version-voice-swap.json" <<< "$LATEST_JSON")
    if [ -z "$LATEST_VOICE_URL" ]; then
      LATEST_VOICE_URL=$(public_asset_url "version-voice.json" <<< "$LATEST_JSON")
    fi
    LATEST_VOICE_CODE=0
    if [ -n "$LATEST_VOICE_URL" ]; then
      LATEST_VOICE_CODE=$(curl -q -fsSL --retry 3 --proto '=https' --proto-redir '=https' "$LATEST_VOICE_URL" |
        python3 -c 'import sys, json; print(json.load(sys.stdin)["versionCode"])')
      [[ "$LATEST_VOICE_CODE" =~ ^[1-9][0-9]*$ ]] || exit 1
    fi
    if [ "$VERSION_CODE" -le "$LATEST_VOICE_CODE" ] || [ "$VERSION_CODE" -le "$LATEST_CODE" ]; then
      MAKE_LATEST="false"
    fi
  else
    echo "Could not determine the current latest release (HTTP ${LATEST_HTTP_STATUS}). Refusing to publish ${TAG}." >&2
    exit 1
  fi

  PUBLISH_PAYLOAD=$(python3 -c 'import json, sys; print(json.dumps({"draft": False, "name": sys.argv[1], "body": sys.argv[2], "make_latest": sys.argv[3]}))' "Dudufix Cockpit ${VERSION_NAME}" "$NOTES" "$MAKE_LATEST")
  curl -q -fsSL --proto-redir '=https' -X PATCH -H "$AUTH_HEADER" -H "Accept: application/vnd.github+json" "${API_BASE}/releases/${RELEASE_ID}" -d "$PUBLISH_PAYLOAD" >/dev/null
  echo "Published Stable and Voice OTA: https://github.com/${REPO}/releases/tag/${TAG}"
else
  echo "[3/4] GITHUB_TOKEN not set; skipping remote upload."
  echo "[4/4] Ready files for manual upload to https://github.com/${REPO}/releases/new (tag: ${TAG}):"
  printf '  - dist/%s\n' "${ASSETS[@]}"
  for manifest in "${MANIFESTS[@]}"; do
    printf '  https://github.com/%s/releases/latest/download/%s\n' "$REPO" "$manifest"
  done
fi
