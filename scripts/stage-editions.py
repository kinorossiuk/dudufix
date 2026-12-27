"""Verify Stable, Voice and the Stable update for old PIP diagnostic clients."""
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
MODEL = "assets/voice/fixya.kws"
BASE = "com.dudufix.cockpit"
PIP_SUFFIX = "-pip-diagnostics"
PIP_NOTES = (
    "PIP 진단판을 Stable로 업데이트합니다. 앱과 설정을 유지합니다. "
    "설치 후 버전명에 -pip-diagnostics가 남아도 다음 업데이트는 Stable에서 받습니다. "
    "음성 시험은 앱 업데이트에서 ‘Voice로 전환’을 누르세요."
)
# Existing .voice clients reject the main package. Keep their last compatible
# update pinned to its immutable release URL, including for older Stable clients
# with the "install separate Voice app" button.
LEGACY_VOICE = {
    "versionCode": 38,
    "versionName": "1.1.3-fyt7862s-voice.4",
    "apkFile": "dudufix-fyt7862s-voice.apk",
    "apkUrl": "https://github.com/kinorossiuk/dudufix/releases/download/v1.1.3-fyt7862s/dudufix-fyt7862s-voice.apk",
    "apkSizeBytes": 108841098,
    "sha256": "132b02d95c6b44fdc31902651084ac97643dfdc65bf4af3a6943a4b431dc51a3",
    "notes": "별도 앱의 마지막 버전입니다. 새 Voice는 Dudufix Cockpit을 1.1.4 이상으로 업데이트한 뒤 앱 업데이트에서 ‘Voice로 전환’을 선택하세요. 구형 앱을 삭제하면 구형 이력이 사라집니다.",
}


def find_aapt():
    sdk = os.getenv("ANDROID_HOME") or os.getenv("ANDROID_SDK_ROOT")
    if not sdk:
        props = (ROOT / "local.properties").read_text().splitlines()
        sdk = next(line.split("=", 1)[1] for line in props if line.startswith("sdk.dir="))
    return max((Path(sdk) / "build-tools").glob("*/aapt2"),
               key=lambda p: tuple(map(int, re.findall(r"\d+", p.parent.name))))


def verify(apk, code, version, *, voice):
    badging = subprocess.check_output([find_aapt(), "dump", "badging", apk], text=True)
    expected = f"package: name='{BASE}' versionCode='{code}' versionName='{version}'"
    if not badging.startswith(expected + " "):
        raise ValueError(f"Unexpected APK metadata at {apk}, expected {expected}")
    if "uses-permission: name='android.permission.REQUEST_INSTALL_PACKAGES'" not in badging:
        raise ValueError(f"Missing OTA installation permission in {apk}")
    manifest = subprocess.check_output(
        [find_aapt(), "dump", "xmltree", apk, "--file", "AndroidManifest.xml"], text=True
    )
    application = manifest.partition("E: application ")[2]
    for component in ("android.intent.category.HOME", BASE + ".SettingsActivity",
                      BASE + ".service.DudufixSplitAccessibilityService"):
        if f'"{component}"' not in application:
            raise ValueError(f"Missing {component} in {apk}")
    if (f'"{BASE}.diagnostics"' in application) != voice:
        raise ValueError(f"Unexpected voice history authority in {apk}")
    with ZipFile(apk) as archive:
        models = [name for name in archive.namelist() if name.endswith(".kws")]
        if models != ([MODEL] if voice else []):
            raise ValueError(f"Unexpected wake model in {apk}")
        if voice and archive.read(MODEL) != (ROOT / "app/src/kwsTrial" / MODEL).read_bytes():
            raise ValueError("The voice APK does not contain the current model")
    subprocess.run(["bash", ROOT / "scripts/verify-ota-signer.sh", apk], check=True)
    print(f"Verified {BASE} {version} (code {code})", flush=True)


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


def release_asset(apk, code, version, tag, *, suffix, feed, notes):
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
        "notes": notes,
    }
    (DIST / feed).write_text(
        json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
    )


def stage_pip_migration(code, version):
    # Diagnostic clients check all three names, including the version embedded
    # in the signed APK. Only the release tag omits the diagnostic suffix.
    apk = OUTPUT / "pipMigration/app-pipMigration.apk"
    verify(apk, code, version + PIP_SUFFIX, voice=False)
    DIST.mkdir(exist_ok=True)
    release_asset(apk, code, version + PIP_SUFFIX, f"v{version}",
                  suffix=PIP_SUFFIX, feed="version-pip-diagnostics.json", notes=PIP_NOTES)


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
        stage_pip_migration(code, version)
        notes = os.environ["RELEASE_NOTES"]
        release_asset(stable, code, version, f"v{version}",
                      suffix="", feed="version.json", notes=notes)
        release_asset(voice, code, version + suffix, f"v{version}",
                      suffix="-voice", feed="version-voice-swap.json", notes=notes)
        shutil.copyfile(stable, DIST / f"dudufix-fyt7862s-{version}.apk")
        (DIST / "version-voice.json").write_text(
            json.dumps(LEGACY_VOICE, ensure_ascii=False, indent=2) + "\n", encoding="utf-8"
        )
    else:
        stage(stable, "stable", version)
        stage(voice, "voice", version + suffix)


if __name__ == "__main__":
    main()
