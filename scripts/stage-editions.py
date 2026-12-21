"""Verify the two signed Dudufix builds before staging local or public APKs."""
import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
from zipfile import ZipFile

ROOT = Path(__file__).resolve().parents[1]
DIST = ROOT / "dist"
OUTPUT = ROOT / "app/build/outputs/apk"
MODEL = "assets/voice/jaemi.kws"
BASE = "com.dudufix.cockpit"


def find_aapt():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk:
        props = (ROOT / "local.properties").read_text().splitlines()
        sdk = next(line.split("=", 1)[1] for line in props if line.startswith("sdk.dir="))
    return max((Path(sdk) / "build-tools").glob("*/aapt2"),
               key=lambda p: tuple(map(int, re.findall(r"\d+", p.parent.name))))


def verify(apk, code, version, *, voice):
    package = BASE + ".voice" if voice else BASE
    badging = subprocess.check_output([find_aapt(), "dump", "badging", apk], text=True)
    expected = f"package: name='{package}' versionCode='{code}' versionName='{version}'"
    if not badging.startswith(expected + " "):
        raise ValueError(f"Unexpected APK metadata at {apk}, expected {expected}")
    if "uses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'" not in badging:
        raise ValueError(f"Missing OTA installation permission in {apk}")
    with ZipFile(apk) as archive:
        if (MODEL in archive.namelist()) != voice:
            raise ValueError(f"Unexpected wake model in {apk}")
        if voice and archive.read(MODEL) != (ROOT / "app/src/kwsTrial" / MODEL).read_bytes():
            raise ValueError("The voice APK does not contain the current model")
    subprocess.run(["bash", ROOT / "scripts/verify-ota-signer.sh", apk], check=True)
    print(f"Verified {package} {version} (code {code})", flush=True)


def digest_of(apk):
    digest = sha256()
    with apk.open("rb") as data:
        for block in iter(lambda: data.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def stage(apk, edition, version):
    folder = DIST / edition
    folder.mkdir(parents=True, exist_ok=True)
    dest = folder / f"Dudufix-{version}.apk"
    shutil.copyfile(apk, dest)
    dest.with_suffix(".apk.sha256").write_text(f"{digest_of(dest)}  {dest.name}\n")
    print(dest.relative_to(ROOT), flush=True)


def release_asset(apk, code, version, tag, *, voice):
    suffix = "-voice" if voice else ""
    filename = f"dudufix-fyt7862s{suffix}.apk"
    repo = os.environ["GITHUB_REPO"]
    dest = DIST / filename
    shutil.copyfile(apk, dest)
    manifest = {
        "versionCode": int(code),
        "versionName": version,
        "apkFile": filename,
        "apkUrl": f"https://github.com/{repo}/releases/download/{tag}/{filename}",
        "apkSizeBytes": dest.stat().st_size,
        "sha256": digest_of(dest),
        "notes": os.environ["RELEASE_NOTES"],
    }
    (DIST / f"version{suffix}.json").write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--release-assets", action="store_true",
                        help="Prepare GitHub asset names instead of local versioned folders")
    args = parser.parse_args()
    config = (ROOT / "app/build.gradle.kts").read_text()
    code = re.search(r'\bversionCode\s*=\s*(\d+)', config)[1]
    version = re.search(r'\bversionName\s*=\s*"(\d+\.\d+\.\d+-fyt7862s)"', config)[1]
    suffix = re.search(r'\bversionNameSuffix\s*=\s*"(-voice\.\d+)"', config)[1]
    stable = OUTPUT / "release/app-release.apk"
    voice = OUTPUT / "kwsTrial/app-kwsTrial.apk"
    # --skip-build must not mix a stale APK with a new tag or model.
    verify(stable, code, version, voice=False)
    verify(voice, code, version + suffix, voice=True)
    if args.release_assets:
        DIST.mkdir(exist_ok=True)
        release_asset(stable, code, version, f"v{version}", voice=False)
        release_asset(voice, code, version + suffix, f"v{version}", voice=True)
        shutil.copyfile(stable, DIST / f"dudufix-fyt7862s-{version}.apk")
    else:
        stage(stable, "stable", version)
        stage(voice, "voice", version + suffix)


if __name__ == "__main__":
    main()
