"""Add the missing PIP upgrade to v1.1.5 without replacing published assets."""
import hashlib
import json
from pathlib import Path
import subprocess
import sys

REPO = "kinorossiuk/dudufix"
TAG = "v1.1.5-fyt7862s"
ADDITIONS = ("dudufix-fyt7862s-pip-diagnostics.apk", "version-pip-diagnostics.json")
ORIGINAL = {
    "dudufix-fyt7862s-voice.apk": "sha256:018099bbb47217565d5f9e1f83123aecf9e955cf588bd79289aa19bd041e3f92",
    "dudufix-fyt7862s.apk": "sha256:5ffa85527eeeca148a0b1b44ff9cdc9e229831ccafdf5314af8f466a2412f8c1",
    "version-voice-swap.json": "sha256:3606034587908463aab58dcc2577619cb9b9e265a72af3a422b6fd557a1b85f1",
    "version-voice.json": "sha256:61b11472426f00969c2552bde22d387ea6139681fb0f83b0b0e41cac1a0bc825",
    "version.json": "sha256:08abd6dcbd8f4f9f80611b95557a2c9cea771786b25dff307a6da1bcffdcdaca"
}


def inventory():
    response = subprocess.check_output(["gh", "api", "repos/" + REPO + "/releases/tags/" + TAG])
    r = json.loads(response)
    if r["id"] != 496859927 or r["tag_name"] != TAG or r["draft"] or r["prerelease"]:
        raise ValueError("Unexpected release")
    assets = {a["name"]: a["digest"] for a in r["assets"] if a["state"] == "uploaded"}
    if len(assets) != len(r["assets"]) or set(assets) - ORIGINAL.keys() - set(ADDITIONS):
        raise ValueError("Unexpected, duplicate or incomplete assets")
    if any(assets.get(name) != digest for name, digest in ORIGINAL.items()):
        raise ValueError("Existing 1.1.5 assets changed")
    return assets


def publish():
    for name in ADDITIONS:
        path = Path("dist", name)
        digest = "sha256:" + hashlib.sha256(path.read_bytes()).hexdigest()
        if name not in inventory():
            subprocess.run(["gh", "release", "upload", TAG, str(path), "--repo", REPO], check=True)
        if inventory().get(name) != digest:
            raise ValueError("Digest mismatch for " + name)
        print("Verified", name, digest, flush=True)


if __name__ == "__main__":
    if sys.argv[1:] == ["check"]:
        print("Existing assets verified:", sorted(inventory()))
    elif sys.argv[1:] == ["publish"]:
        publish()
    else:
        raise SystemExit("Expected check or publish")
