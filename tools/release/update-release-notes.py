#!/usr/bin/env python3
"""Update and verify bundled offline release notes (latest up to 3 versions).

Usage:
  # Sync/update bundled release notes for the current app/build.gradle version
  # keeping the latest 3 versions (or 2 / 1 when fewer exist):
  python3 tools/release/update-release-notes.py

  # Verify bundled release notes match app/build.gradle and contain 1..3 entries:
  python3 tools/release/update-release-notes.py --check
"""

from __future__ import annotations

import argparse
from datetime import date
import json
from pathlib import Path
import re
import subprocess
import sys
from typing import Any

MAX_VERSIONS = 3
VALID_TYPES = {"feature", "performance", "improvement", "fix"}

REPO_ROOT = Path(__file__).resolve().parents[2]
DEFAULT_BUILD_GRADLE = REPO_ROOT / "app" / "build.gradle"
DEFAULT_EN_PATH = REPO_ROOT / "app" / "src" / "main" / "res" / "raw" / "release_notes.json"
DEFAULT_JA_PATH = REPO_ROOT / "app" / "src" / "main" / "res" / "raw-ja" / "release_notes.json"

NOISE_PATTERNS = (
    re.compile(r"^merge pull request\b", re.IGNORECASE),
    re.compile(r"^merge branch\b", re.IGNORECASE),
    re.compile(r"^merge remote-tracking branch\b", re.IGNORECASE),
    re.compile(r"^bump (internal )?release\b", re.IGNORECASE),
    re.compile(r"^release v?\d", re.IGNORECASE),
    re.compile(r"^chore(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"^ci(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"^test(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"^docs(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"^style(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"^refactor(\([^)]*\))?:", re.IGNORECASE),
    re.compile(r"adversarial review|敵対的レビュー", re.IGNORECASE),
)

CONVENTIONAL_PREFIX = re.compile(
    r"^(feat|perf|fix|refactor|improve|improvement)(?:\([^)]*\))?:\s*(.+)$",
    re.IGNORECASE,
)
PR_SUFFIX = re.compile(r"\s*\(#\d+\)\s*$")
JP_CHAR_RE = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]")


def read_gradle_version(build_gradle: Path) -> tuple[str, int]:
    text = build_gradle.read_text(encoding="utf-8")
    code_match = re.search(r"\bversionCode\s+(\d+)", text)
    name_match = re.search(r'\bversionName\s+"([^"]+)"', text)
    if not code_match or not name_match:
        raise ValueError(f"Could not find versionCode/versionName in {build_gradle}")
    return name_match.group(1).strip(), int(code_match.group(1))


def load_entries(path: Path) -> list[dict[str, Any]]:
    if not path.exists():
        return []
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, list):
        raise ValueError(f"{path}: expected JSON array")
    return data


def normalize_entries(entries: list[dict[str, Any]], limit: int = MAX_VERSIONS) -> list[dict[str, Any]]:
    by_code: dict[int, dict[str, Any]] = {}
    for entry in entries:
        code = int(entry.get("versionCode", 0))
        name = str(entry.get("versionName", "")).strip()
        if code <= 0 or not name:
            continue
        if code not in by_code:
            by_code[code] = entry
    ordered = sorted(by_code.values(), key=lambda e: int(e["versionCode"]), reverse=True)
    return ordered[:limit]


def classify_commit_subject(subject: str) -> tuple[str, str, str] | None:
    cleaned = PR_SUFFIX.sub("", subject.strip()).strip()
    if not cleaned:
        return None
    for pattern in NOISE_PATTERNS:
        if pattern.search(cleaned):
            return None

    note_type = "improvement"
    body = cleaned
    match = CONVENTIONAL_PREFIX.match(cleaned)
    if match:
        prefix = match.group(1).lower()
        body = match.group(2).strip()
        if prefix == "feat":
            note_type = "feature"
        elif prefix == "perf":
            note_type = "performance"
        elif prefix == "fix":
            note_type = "fix"
        else:
            note_type = "improvement"
    elif re.search(r"(修正|バグ|不具合|fix\b)", cleaned, re.IGNORECASE):
        note_type = "fix"
    elif re.search(r"(高速化|遅延|パフォーマンス|faster|latency|speed|perf\b)", cleaned, re.IGNORECASE):
        note_type = "performance"
    elif re.search(r"(追加|新機能|add\b|support\b)", cleaned, re.IGNORECASE):
        note_type = "feature"

    # Support bilingual PR titles such as "日本語の説明 / English description"
    if " / " in body:
        parts = [p.strip() for p in body.split(" / ", 1)]
        if JP_CHAR_RE.search(parts[0]) and not JP_CHAR_RE.search(parts[1]):
            return note_type, parts[0], parts[1]
        if JP_CHAR_RE.search(parts[1]) and not JP_CHAR_RE.search(parts[0]):
            return note_type, parts[1], parts[0]

    return note_type, body, body


def collect_git_subjects(repo_root: Path, since_ref: str | None) -> list[str]:
    rev_range = f"{since_ref}..HEAD" if since_ref else "HEAD"
    cmd = ["git", "-C", str(repo_root), "log", "--no-merges", "--format=%s", "-n", "40", rev_range]
    result = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        return []
    return [line.strip() for line in result.stdout.splitlines() if line.strip()]


def find_previous_version_tag(repo_root: Path, current_version_name: str) -> str | None:
    cmd = ["git", "-C", str(repo_root), "tag", "-l", "v*", "--sort=-v:refname"]
    result = subprocess.run(cmd, capture_output=True, text=True, check=False)
    if result.returncode != 0:
        return None
    current_tag = f"v{current_version_name}"
    for tag in (line.strip() for line in result.stdout.splitlines() if line.strip()):
        if tag != current_tag:
            return tag
    return None


def build_entries_from_subjects(
    version_name: str,
    version_code: int,
    subjects: list[str],
    release_date: str | None = None,
    max_items: int = 5,
) -> tuple[dict[str, Any], dict[str, Any]]:
    today = release_date or date.today().strftime("%Y-%m")
    ja_date = re.sub(r"^(\d{4})-(\d{2})$", lambda m: f"{m.group(1)}年{int(m.group(2))}月", today)

    ja_items: list[dict[str, Any]] = []
    en_items: list[dict[str, Any]] = []
    seen: set[str] = set()
    for subject in subjects:
        parsed = classify_commit_subject(subject)
        if not parsed:
            continue
        note_type, ja_text, en_text = parsed
        key = ja_text.lower()
        if key in seen:
            continue
        seen.add(key)
        ja_items.append({"type": note_type, "text": ja_text})
        en_items.append({"type": note_type, "text": en_text})
        if len(ja_items) >= max_items:
            break

    if not ja_items:
        ja_items = [{"type": "improvement", "text": "動作の安定性と使いやすさを改善しました。"}]
        en_items = [{"type": "improvement", "text": "General stability and usability improvements."}]

    ja_summary = ja_items[0]["text"]
    en_summary = en_items[0]["text"]

    ja_entry = {
        "versionName": version_name,
        "versionCode": version_code,
        "date": ja_date,
        "headline": f"v{version_name} の新機能・変更点",
        "summary": ja_summary,
        "items": ja_items,
    }
    en_entry = {
        "versionName": version_name,
        "versionCode": version_code,
        "date": today,
        "headline": f"What's new in v{version_name}",
        "summary": en_summary,
        "items": en_items,
    }
    return ja_entry, en_entry


def validate_release_notes(
    en_entries: list[dict[str, Any]],
    ja_entries: list[dict[str, Any]],
    expected_version_name: str,
    expected_version_code: int,
    limit: int = MAX_VERSIONS,
) -> list[str]:
    errors: list[str] = []
    for label, entries in (("en", en_entries), ("ja", ja_entries)):
        if not entries:
            errors.append(f"{label}: release_notes.json must contain at least 1 version entry")
            continue
        if len(entries) > limit:
            errors.append(
                f"{label}: release_notes.json contains {len(entries)} versions (max allowed: {limit})"
            )
        codes: list[int] = []
        for idx, entry in enumerate(entries):
            name = str(entry.get("versionName", "")).strip()
            code = entry.get("versionCode")
            items = entry.get("items")
            if not name:
                errors.append(f"{label}[{idx}]: missing versionName")
            if not isinstance(code, int) or code <= 0:
                errors.append(f"{label}[{idx}]: invalid versionCode ({code!r})")
            else:
                codes.append(code)
            if not isinstance(items, list) or not items:
                errors.append(f"{label}[{idx}] (v{name}): must contain at least 1 item")
            else:
                for item_idx, item in enumerate(items):
                    item_type = str(item.get("type", "")).strip().lower()
                    item_text = str(item.get("text", "")).strip()
                    if item_type not in VALID_TYPES:
                        errors.append(
                            f"{label}[{idx}].items[{item_idx}]: invalid type {item_type!r}"
                        )
                    if not item_text:
                        errors.append(f"{label}[{idx}].items[{item_idx}]: empty text")
        if codes != sorted(codes, reverse=True) or len(codes) != len(set(codes)):
            errors.append(f"{label}: versionCode values must be strictly descending without duplicates")

        latest = entries[0]
        if latest.get("versionName") != expected_version_name or latest.get("versionCode") != expected_version_code:
            errors.append(
                f"{label}: latest entry is v{latest.get('versionName')} ({latest.get('versionCode')}), "
                f"expected v{expected_version_name} ({expected_version_code}) from app/build.gradle"
            )

    en_versions = [(e.get("versionName"), e.get("versionCode")) for e in en_entries]
    ja_versions = [(e.get("versionName"), e.get("versionCode")) for e in ja_entries]
    if en_versions != ja_versions:
        errors.append(f"en/ja version list mismatch: en={en_versions} vs ja={ja_versions}")

    return errors


def update_release_notes(
    build_gradle: Path,
    en_path: Path,
    ja_path: Path,
    repo_root: Path,
    *,
    force_current: bool = False,
    limit: int = MAX_VERSIONS,
    release_date: str | None = None,
) -> tuple[list[dict[str, Any]], list[dict[str, Any]]]:
    version_name, version_code = read_gradle_version(build_gradle)
    en_entries = load_entries(en_path)
    ja_entries = load_entries(ja_path)

    has_current_en = any(int(e.get("versionCode", 0)) == version_code for e in en_entries)
    has_current_ja = any(int(e.get("versionCode", 0)) == version_code for e in ja_entries)

    if force_current or not has_current_en or not has_current_ja:
        since_ref = find_previous_version_tag(repo_root, version_name)
        subjects = collect_git_subjects(repo_root, since_ref)
        ja_new, en_new = build_entries_from_subjects(
            version_name=version_name,
            version_code=version_code,
            subjects=subjects,
            release_date=release_date,
        )
        if force_current or not has_current_en:
            en_entries = [e for e in en_entries if int(e.get("versionCode", 0)) != version_code]
            en_entries.insert(0, en_new)
        if force_current or not has_current_ja:
            ja_entries = [e for e in ja_entries if int(e.get("versionCode", 0)) != version_code]
            ja_entries.insert(0, ja_new)

    en_normalized = normalize_entries(en_entries, limit=limit)
    ja_normalized = normalize_entries(ja_entries, limit=limit)

    en_path.parent.mkdir(parents=True, exist_ok=True)
    ja_path.parent.mkdir(parents=True, exist_ok=True)
    en_path.write_text(json.dumps(en_normalized, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    ja_path.write_text(json.dumps(ja_normalized, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return en_normalized, ja_normalized


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--check", action="store_true", help="Verify bundled release notes without modifying files")
    parser.add_argument(
        "--force-current",
        action="store_true",
        help="Regenerate the current version entry from git history even if it already exists",
    )
    parser.add_argument("--limit", type=int, default=MAX_VERSIONS, help="Maximum versions to keep (default: 3)")
    parser.add_argument("--date", help="Override YYYY-MM release date when creating a new entry")
    parser.add_argument("--build-gradle", type=Path, default=DEFAULT_BUILD_GRADLE)
    parser.add_argument("--en-path", type=Path, default=DEFAULT_EN_PATH)
    parser.add_argument("--ja-path", type=Path, default=DEFAULT_JA_PATH)
    parser.add_argument("--repo-root", type=Path, default=REPO_ROOT)
    args = parser.parse_args(argv)

    version_name, version_code = read_gradle_version(args.build_gradle)

    if args.check:
        en_entries = load_entries(args.en_path)
        ja_entries = load_entries(args.ja_path)
        errors = validate_release_notes(
            en_entries=en_entries,
            ja_entries=ja_entries,
            expected_version_name=version_name,
            expected_version_code=version_code,
            limit=args.limit,
        )
        if errors:
            for err in errors:
                print(f"ERROR: {err}", file=sys.stderr)
            print(
                "Run `python3 tools/release/update-release-notes.py` (or `./gradlew :app:updateReleaseNotes`) "
                "to refresh the bundled release notes for the current version.",
                file=sys.stderr,
            )
            return 1
        print(
            f"Release notes OK: latest v{version_name} ({version_code}), "
            f"{len(ja_entries)} version(s) bundled (max {args.limit})."
        )
        return 0

    en_entries, ja_entries = update_release_notes(
        build_gradle=args.build_gradle,
        en_path=args.en_path,
        ja_path=args.ja_path,
        repo_root=args.repo_root,
        force_current=args.force_current,
        limit=args.limit,
        release_date=args.date,
    )
    print(
        f"Updated bundled release notes for v{version_name} ({version_code}): "
        f"en={len(en_entries)} / ja={len(ja_entries)} version(s) (max {args.limit})."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
