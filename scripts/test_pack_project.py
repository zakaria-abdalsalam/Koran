#!/usr/bin/env python3
"""TDD test verifying quran-android-project.zip contains full source/assets with zero APK, libs, build artifacts, or keys."""
import pathlib
import sys
import zipfile

ARCHIVE = pathlib.Path("/home/marwan/المستندات/workspace-plugin/quran-android-project.zip")

REQUIRED_FILES = [
    "quran-android/README.md",
    "quran-android/.gitignore",
    "quran-android/web/package.json",
    "quran-android/web/package-lock.json",
    "quran-android/web/tsconfig.json",
    "quran-android/web/build.mjs",
    "quran-android/web/src/App.tsx",
    "quran-android/web/src/recitation.tsx",
    "quran-android/web/src/design-mobile.css",
    "quran-android/web/src/swipe-gesture.ts",
    "quran-android/web/src/recitation-seek.ts",
    "quran-android/web/tests/timing.test.mjs",
    "quran-android/web/tests/authentic-ui.test.mjs",
    "quran-android/web/tests/swipe-gesture.test.mjs",
    "quran-android/web/tests/recitation-seek.test.mjs",
    "quran-android/scripts/build_clean_audio.py",
    "quran-android/scripts/test_clean_audio.py",
    "quran-android/android/build.gradle",
    "quran-android/android/settings.gradle",
    "quran-android/android/gradle.properties",
    "quran-android/android/app/build.gradle",
    "quran-android/android/app/src/main/AndroidManifest.xml",
    "quran-android/android/app/src/main/java/com/modelsoft/quran/MainActivity.java",
    "quran-android/android/app/src/main/java/com/modelsoft/quran/QuranLocalServer.java",
    "quran-android/android/app/src/test/java/com/modelsoft/quran/QuranLocalServerTest.java",
    "quran-android/android/app/src/main/assets/data/reader.json",
    "quran-android/android/app/src/main/assets/assets/AmiriQuran-Regular.ttf",
]

FORBIDDEN_SUBSTRINGS = [
    "/dist/",
    "/node_modules/",
    "/web/dist/",
    "/web/assets/",
    "/.gradle/",
    "/android/build/",
    "/android/app/build/",
    "/local.properties",
    "/keystore/",
    "/audio-opus/",
    "/audio-opus-10k/",
    "/audio-opus-clean/",
    "/pages-compact/",
    "/__pycache__/",
    "signing.properties",
]

FORBIDDEN_SUFFIXES = (".apk", ".jks", ".keystore", ".pyc", ".mp3")


def test_archive() -> None:
    assert ARCHIVE.is_file(), f"Archive missing: {ARCHIVE}"
    with zipfile.ZipFile(ARCHIVE) as z:
        bad_member = z.testzip()
        assert bad_member is None, f"Corrupt zip member: {bad_member}"
        names = set(z.namelist())

        for req in REQUIRED_FILES:
            assert req in names, f"Missing required file: {req}"

        for name in names:
            low = name.lower()
            assert not low.endswith(FORBIDDEN_SUFFIXES), f"Forbidden extension inside archive: {name}"
            for bad in FORBIDDEN_SUBSTRINGS:
                assert bad not in name, f"Forbidden path '{bad}' inside archive: {name}"

        ogg = [n for n in names if n.startswith("quran-android/android/app/src/main/assets/assets/audio/islam-sobhi/") and n.endswith(".ogg")]
        pages = [n for n in names if n.startswith("quran-android/android/app/src/main/assets/assets/pages/") and n.endswith(".webp")]
        ttf_fonts = [n for n in names if n.startswith("quran-android/android/app/src/main/assets/assets/fonts/") and n.endswith(".ttf")]
        otf_fonts = [n for n in names if n.startswith("quran-android/android/app/src/main/assets/assets/fonts/thmanyahsans-") and n.endswith(".otf")]

        assert len(ogg) == 114, f"Expected 114 .ogg files, got {len(ogg)}"
        assert len(pages) == 604, f"Expected 604 .webp pages, got {len(pages)}"
        assert len(ttf_fonts) == 4, f"Expected 4 .ttf UI fonts, got {len(ttf_fonts)}"
        assert len(otf_fonts) == 3, f"Expected 3 thmanyahsans-*.otf UI fonts, got {len(otf_fonts)}"

    print(f"PASS: archive verified ({len(names)} files, {ARCHIVE.stat().st_size:,} bytes)")


def main() -> int:
    try:
        test_archive()
        return 0
    except AssertionError as exc:
        print(f"FAIL: {exc}")
        return 1


if __name__ == "__main__":
    sys.exit(main())
