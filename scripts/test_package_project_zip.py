#!/usr/bin/env python3
"""TDD test verifying quran-android-source.zip placed outside the project with source code only."""
import pathlib
import sys
import zipfile

ANDROID_ROOT = pathlib.Path(__file__).resolve().parents[1]
ZIP_PATH = ANDROID_ROOT.parent / "quran-android-source.zip"
SHA_PATH = ANDROID_ROOT.parent / "quran-android-source.zip.sha256"
OLD_ZIP_PATH = ANDROID_ROOT / "dist/quran-android-complete.zip"
OLD_SHA_PATH = ANDROID_ROOT / "dist/quran-android-complete.zip.sha256"

FORBIDDEN_SUBSTRINGS = (
    "/android/app/src/main/assets/",
    "/node_modules/",
    "/.gradle/",
    "/android/build/",
    "/android/app/build/",
    "/keystore/",
    "/dist/",
    "/audio-opus/",
    "/web/dist/",
    "/__pycache__/",
    "local.properties",
    "signing.properties",
)
FORBIDDEN_SUFFIXES = (".jks", ".keystore", ".pyc", ".apk", ".ogg")

REQUIRED_FILES = (
    "quran-android/.gitignore",
    "quran-android/web/package.json",
    "quran-android/web/src/App.tsx",
    "quran-android/web/src/recitation.tsx",
    "quran-android/web/src/design-mobile.css",
    "quran-android/web/data/audio-timings.json",
    "quran-android/web/data/verse-regions.json",
    "quran-android/android/build.gradle",
    "quran-android/android/app/build.gradle",
    "quran-android/android/app/src/main/AndroidManifest.xml",
    "quran-android/android/app/src/main/java/com/modelsoft/quran/MainActivity.java",
    "quran-android/android/app/src/main/java/com/modelsoft/quran/QuranLocalServer.java",
    "quran-android/scripts/sync_assets.py",
    "quran-android/scripts/optimize_assets.py",
)

MAX_ZIP_BYTES = 3 * 1024 * 1024  # 3 MiB


def main() -> int:
    assert ZIP_PATH.is_file(), f"Missing external source ZIP: {ZIP_PATH}"
    assert SHA_PATH.is_file(), f"Missing external SHA-256 file: {SHA_PATH}"
    assert not OLD_ZIP_PATH.exists(), f"Old complete ZIP should be removed from inside project: {OLD_ZIP_PATH}"
    assert not OLD_SHA_PATH.exists(), f"Old SHA-256 file should be removed from inside project: {OLD_SHA_PATH}"

    size = ZIP_PATH.stat().st_size
    assert size < MAX_ZIP_BYTES, f"Source ZIP is too large: {size:,} bytes (limit {MAX_ZIP_BYTES:,})"

    with zipfile.ZipFile(ZIP_PATH, "r") as zf:
        bad = zf.testzip()
        assert bad is None, f"Corrupt CRC inside ZIP at entry: {bad}"

        names = zf.namelist()
        name_set = set(names)

        for req in REQUIRED_FILES:
            assert req in name_set, f"Missing required source file in ZIP: {req}"

        for name in names:
            assert name.startswith("quran-android/"), f"Entry outside quran-android/ root: {name}"
            for bad_sub in FORBIDDEN_SUBSTRINGS:
                assert bad_sub not in name, f"Forbidden path '{bad_sub}' found in ZIP: {name}"
            for bad_suf in FORBIDDEN_SUFFIXES:
                assert not name.endswith(bad_suf), f"Forbidden file suffix '{bad_suf}' found in ZIP: {name}"

    print(f"PASS: {ZIP_PATH} ({size:,} bytes / {size / 1024 / 1024:.2f} MiB, {len(names)} files, CRC OK, 0 forbidden entries)")
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except AssertionError as exc:
        print(f"FAIL: {exc}")
        sys.exit(1)
