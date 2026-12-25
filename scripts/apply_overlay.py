#!/usr/bin/env python3
"""Overlay injector for the custom Lock Reels at 2x speed patch on top of crimera/piko."""

from __future__ import annotations

import argparse
import pathlib
import re
import shutil
import sys


OVERLAY_FILES = (
    "extensions/instagram/src/main/java/app/morphe/extension/instagram/patches/ReelsSpeed.java",
    "extensions/instagram/src/test/java/app/morphe/extension/instagram/patches/ReelsSpeedTest.java",
    "patches/src/main/kotlin/app/crimera/patches/instagram/misc/reels/LockReels2xSpeedPatch.kt",
    "patches/src/test/kotlin/app/crimera/patches/instagram/misc/reels/LockReels2xSpeedPatchTest.kt",
)


def read_text(path: pathlib.Path) -> tuple[str, str]:
    raw = path.read_bytes().decode("utf-8")
    eol = "\r\n" if "\r\n" in raw else "\n"
    return raw.replace("\r\n", "\n"), eol


def write_text(path: pathlib.Path, content: str, eol: str) -> None:
    if eol == "\r\n":
        content = content.replace("\n", "\r\n")
    path.write_bytes(content.encode("utf-8"))


def insert_after_exact(
    path: pathlib.Path,
    marker: str,
    snippet: str,
    sentinel: str,
) -> None:
    if not path.is_file():
        raise RuntimeError(f"Expected file not found: {path}")
    text, eol = read_text(path)
    if sentinel in text:
        print(f"    [skip] {path.name}: already patched ({sentinel})")
        return
    if text.count(marker) != 1:
        raise RuntimeError(
            f"Anchor mismatch in {path}: expected exactly 1 occurrence of {marker!r}, "
            f"found {text.count(marker)}"
        )
    text = text.replace(marker, marker + "\n" + snippet, 1)
    write_text(path, text, eol)
    print(f"    [edit] {path.name}: injected {sentinel}")


def patch_settings_java(piko_dir: pathlib.Path) -> None:
    path = (
        piko_dir
        / "extensions/instagram/src/main/java/app/morphe/extension/instagram/settings/Settings.java"
    )
    insert_after_exact(
        path,
        '    public static final BooleanSetting RESUME_REELS_AFTER_SCROLLING = new BooleanSetting("resume_reels_after_scrolling", false, NOT_REQUIRED);',
        '    public static final BooleanSetting LOCK_REELS_2X_SPEED = new BooleanSetting("lock_reels_2x_speed", true, NOT_REQUIRED);',
        "LOCK_REELS_2X_SPEED",
    )


def patch_settings_status_java(piko_dir: pathlib.Path) -> None:
    path = (
        piko_dir
        / "extensions/instagram/src/main/java/app/morphe/extension/instagram/settings/SettingsStatus.java"
    )
    insert_after_exact(
        path,
        "    public static void resumeReelsAfterScrolling() { resumeReelsAfterScrolling = true; }",
        "    public static boolean lockReels2xSpeed = false;\n"
        "    public static void lockReels2xSpeed() { lockReels2xSpeed = true; }",
        "public static boolean lockReels2xSpeed = false;",
    )

    text, eol = read_text(path)
    if "public static boolean reelsSection()" in text:
        if "lockReels2xSpeed" not in text.split("public static boolean reelsSection()", 1)[1].split("}", 1)[0]:
            pattern = re.compile(
                r"(public static boolean reelsSection\(\)\s*\{\s*return\s+)([^;]+)(;)"
            )
            new_text, count = pattern.subn(
                lambda m: f"{m.group(1)}{m.group(2)} || lockReels2xSpeed{m.group(3)}",
                text,
                count=1,
            )
            if count != 1:
                raise RuntimeError(f"Failed to patch reelsSection() in {path}")
            write_text(path, new_text, eol)
            print(f"    [edit] {path.name}: updated reelsSection()")
        else:
            print(f"    [skip] {path.name}: reelsSection() already includes lockReels2xSpeed")
    else:
        # Fallback for older tags (< v3.13.0) before SettingsStatus.reelsSection() existed.
        cat_path = (
            piko_dir
            / "extensions/instagram/src/main/java/app/morphe/extension/instagram/settings/preference/SettingsCategory.java"
        )
        cat_text, cat_eol = read_text(cat_path)
        if "SettingsStatus.lockReels2xSpeed" not in cat_text:
            target = "SettingsStatus.resumeReelsAfterScrolling || SettingsStatus.hideReelsCommentBar"
            if cat_text.count(target) != 1:
                raise RuntimeError(f"Anchor mismatch in fallback {cat_path}")
            cat_text = cat_text.replace(
                target,
                target + " || SettingsStatus.lockReels2xSpeed",
                1,
            )
            write_text(cat_path, cat_text, cat_eol)
            print(f"    [edit] {cat_path.name}: updated REELS visibility (legacy fallback)")

    insert_after_exact(
        path,
        '        PATCH_STATUS_BY_TITLE.put(str("piko_resume_reels_after_scrolling"), SettingsStatus.resumeReelsAfterScrolling);',
        '        PATCH_STATUS_BY_TITLE.put(str("piko_lock_reels_2x_speed"), SettingsStatus.lockReels2xSpeed);',
        'piko_lock_reels_2x_speed',
    )


def patch_preference_helper_java(piko_dir: pathlib.Path) -> None:
    path = (
        piko_dir
        / "extensions/instagram/src/main/java/app/morphe/extension/instagram/settings/preference/PreferenceHelper.java"
    )
    insert_after_exact(
        path,
        "import app.morphe.extension.instagram.patches.ReelsPlayback;",
        "import app.morphe.extension.instagram.patches.ReelsSpeed;",
        "import app.morphe.extension.instagram.patches.ReelsSpeed;",
    )
    insert_after_exact(
        path,
        "                    if (Settings.RESUME_REELS_AFTER_SCROLLING.key.equals(key)) {\n"
        "                        ReelsPlayback.onSettingChanged();\n"
        "                    }",
        "                    else if (Settings.LOCK_REELS_2X_SPEED.key.equals(key)) {\n"
        "                        ReelsSpeed.onSettingChanged();\n"
        "                    }",
        "ReelsSpeed.onSettingChanged();",
    )


def patch_screen_builder_java(piko_dir: pathlib.Path) -> None:
    path = (
        piko_dir
        / "extensions/instagram/src/main/java/app/morphe/extension/instagram/settings/preference/ScreenBuilder.java"
    )
    insert_after_exact(
        path,
        "    private void buildReelsSection() {",
        "        if (SettingsStatus.lockReels2xSpeed) {\n"
        "            screen.addPreference(helper.switchPreference(\n"
        '                    str("piko_lock_reels_2x_speed"),\n'
        '                    str("piko_lock_reels_2x_speed_desc"),\n'
        "                    Settings.LOCK_REELS_2X_SPEED\n"
        "            ));\n"
        "        }",
        "SettingsStatus.lockReels2xSpeed",
    )


def patch_pref_java(piko_dir: pathlib.Path) -> None:
    path = (
        piko_dir
        / "extensions/instagram/src/main/java/app/morphe/extension/instagram/utils/Pref.java"
    )
    insert_after_exact(
        path,
        "    public static boolean resumeReelsAfterScrolling() {\n"
        "        return SharedPref.getBooleanPref(Settings.RESUME_REELS_AFTER_SCROLLING);\n"
        "    }",
        "\n"
        "    public static boolean lockReels2xSpeed() {\n"
        "        return SettingsStatus.lockReels2xSpeed && SharedPref.getBooleanPref(Settings.LOCK_REELS_2X_SPEED);\n"
        "    }",
        "public static boolean lockReels2xSpeed()",
    )


def patch_strings_xml(piko_dir: pathlib.Path) -> None:
    en_path = piko_dir / "patches/src/main/resources/addresources/values/instagram/strings.xml"
    insert_after_exact(
        en_path,
        '    <string name="piko_resume_reels_after_scrolling_desc">Remembers your playback position when you scroll to another Reel</string>',
        '    <string name="piko_lock_reels_2x_speed">Lock Reels at 2x speed</string>\n'
        '    <string name="piko_lock_reels_2x_speed_desc">Always plays Reels at 2x speed. Long-press the edge of a Reel to switch the current Reel to 1x (and back to 2x); scrolling to the next Reel returns to 2x</string>\n'
        '    <string name="piko_reels_speed_1x">1x</string>\n'
        '    <string name="piko_reels_speed_2x">2x</string>',
        "piko_lock_reels_2x_speed",
    )

    ko_path = piko_dir / "patches/src/main/resources/addresources/values-ko-rKR/instagram/strings.xml"
    insert_after_exact(
        ko_path,
        '    <string name="piko_resume_reels_after_scrolling_desc">다른 릴스로 스크롤할 때 재생 위치를 저장합니다</string>',
        '    <string name="piko_lock_reels_2x_speed">릴스 2배속 고정</string>\n'
        '    <string name="piko_lock_reels_2x_speed_desc">릴스를 항상 2배속으로 재생합니다. 화면 가장자리를 길게 누르면 현재 릴스만 1배속/2배속 전환되며, 다음 릴스로 넘어가면 다시 2배속으로 재생됩니다</string>\n'
        '    <string name="piko_reels_speed_1x">1배속</string>\n'
        '    <string name="piko_reels_speed_2x">2배속</string>',
        "piko_lock_reels_2x_speed",
    )


def patch_build_gradle_metadata(
    piko_dir: pathlib.Path,
    bundle_name: str,
    repo_slug: str,
) -> None:
    path = piko_dir / "patches/build.gradle.kts"
    text, eol = read_text(path)
    about_pattern = re.compile(r"(about\s*\{)(.*?)(\n    \})", re.S)
    match = about_pattern.search(text)
    if not match:
        raise RuntimeError(f"Could not find patches.about block in {path}")

    repo_url = f"https://github.com/{repo_slug}"
    new_body = (
        "\n"
        f'        name = "{bundle_name}"\n'
        '        description = "All-in-one Instagram Reels 2x patch bundle based on crimera/piko (compatible with Morphe Manager)"\n'
        f'        source = "{repo_url}.git"\n'
        '        author = "ttukttakttukttak (based on crimera/piko)"\n'
        '        contact = "na"\n'
        f'        website = "{repo_url}"\n'
        '        license = "GNU General Public License v3.0"'
    )
    updated = text[: match.start(2)] + new_body + text[match.end(2) :]
    write_text(path, updated, eol)
    print(f"    [edit] {path.name}: updated patches.about metadata ({bundle_name})")


def copy_overlay_files(repo_root: pathlib.Path, piko_dir: pathlib.Path) -> None:
    overlay_root = repo_root / "overlay"
    for rel in OVERLAY_FILES:
        src = overlay_root / rel
        if not src.is_file():
            raise RuntimeError(f"Missing overlay file: {src}")
        dst = piko_dir / rel
        dst.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(src, dst)
        print(f"    [copy] {rel}")


def main() -> int:
    parser = argparse.ArgumentParser(description="Apply Reels 2x overlay onto crimera/piko")
    parser.add_argument("--repo-root", required=True, type=pathlib.Path)
    parser.add_argument("--piko-dir", required=True, type=pathlib.Path)
    parser.add_argument("--bundle-name", default="Instagram Reels 2x Patches")
    parser.add_argument("--repo-slug", default="ttukttakttukttak/instagram-reels2x-patches")
    args = parser.parse_args()

    repo_root = args.repo_root.resolve()
    piko_dir = args.piko_dir.resolve()
    if not piko_dir.is_dir():
        raise RuntimeError(f"Upstream piko directory does not exist: {piko_dir}")

    print(f"==> Applying overlay from {repo_root / 'overlay'} onto {piko_dir}")
    copy_overlay_files(repo_root, piko_dir)
    patch_settings_java(piko_dir)
    patch_settings_status_java(piko_dir)
    patch_preference_helper_java(piko_dir)
    patch_screen_builder_java(piko_dir)
    patch_pref_java(piko_dir)
    patch_strings_xml(piko_dir)
    patch_build_gradle_metadata(piko_dir, args.bundle_name, args.repo_slug)
    print("==> Overlay applied successfully.")
    return 0


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        raise SystemExit(1)
