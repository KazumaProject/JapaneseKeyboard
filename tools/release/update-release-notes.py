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
    r"^(feat|perf|fix|improve|improvement)(?:\([^)]*\))?:\s*(.+)$",
    re.IGNORECASE,
)
PR_SUFFIX = re.compile(r"\s*\(#\d+\)\s*$")
JP_CHAR_RE = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff]")
BUMP_COMMIT_RE = re.compile(r"^bump (?:internal )?release to ([^\s(]+)", re.IGNORECASE)


def _strict_positive_int(value: Any) -> int | None:
    if isinstance(value, bool) or not isinstance(value, int) or value <= 0:
        return None
    return value


def _strict_str(value: Any) -> str | None:
    if not isinstance(value, str):
        return None
    return value.strip()


def _version_tuple(version_name: str) -> tuple[int, ...] | None:
    core = version_name.lstrip("vV").split("-", 1)[0]
    parts = core.split(".")
    if not parts or any(not p.isdigit() for p in parts):
        return None
    return tuple(int(p) for p in parts)


def parse_gradle_version(text: str, source: Path) -> tuple[str, int]:
    code_match = re.search(r"\bversionCode\s+(\d+)", text)
    name_match = re.search(r'\bversionName\s+"([^"]+)"', text)
    if not code_match or not name_match:
        raise ValueError(f"Could not find versionCode/versionName in {source}")
    return name_match.group(1).strip(), int(code_match.group(1))


def read_gradle_version(build_gradle: Path) -> tuple[str, int]:
    return parse_gradle_version(build_gradle.read_text(encoding="utf-8"), build_gradle)


def version_only_pr_base(repo_root: Path, base: str) -> tuple[str, int] | None:
    """The first internal-release PR changes only the patch and the three-code ABI block."""
    if not re.fullmatch(r"[0-9a-f]{40}", base):
        raise ValueError("Expected a full PR base commit SHA")

    def git(*args: str) -> str:
        return subprocess.check_output(["git", *args], cwd=repo_root, text=True)

    path = "app/build.gradle"
    if git("diff", "--name-only", "-z", base, "HEAD", "--") != path + "\0":
        return None

    before = git("show", f"{base}:{path}")
    name, code = parse_gradle_version(before, Path(path))
    prefix, _, patch = name.rpartition(".")
    if not prefix or not patch.isdigit():
        return None

    # Match the whole file, so even another change in build.gradle requires current notes.
    expected, codes = re.subn(
        rf"(?m)^(\s*versionCode\s+){code}$", rf"\g<1>{code + 3}", before
    )
    expected, names = re.subn(
        rf'(?m)^(\s*versionName\s+)"{re.escape(name)}"$', rf'\g<1>"{prefix}.{int(patch) + 1}"', expected
    )
    if codes != 1 or names != 1 or git("show", f"HEAD:{path}") != expected:
        return None
    return name, code


def load_entries(path: Path) -> list[dict[str, Any]]:
    if not path.exists():
        return []
    data = json.loads(path.read_text(encoding="utf-8"))
    if not isinstance(data, list):
        raise ValueError(f"{path}: expected JSON array")
    return data


def normalize_entries(entries: list[dict[str, Any]], limit: int = MAX_VERSIONS) -> list[dict[str, Any]]:
    if limit < 1:
        raise ValueError(f"limit must be >= 1, got {limit}")
    valid_with_codes: list[tuple[int, str, dict[str, Any]]] = []
    for entry in entries:
        if not isinstance(entry, dict):
            continue
        code = _strict_positive_int(entry.get("versionCode"))
        name = _strict_str(entry.get("versionName"))
        if code is None or not name:
            continue
        valid_with_codes.append((code, name, entry))

    valid_with_codes.sort(key=lambda pair: pair[0], reverse=True)
    result: list[dict[str, Any]] = []
    seen_codes: set[int] = set()
    seen_names: set[str] = set()
    for code, name, entry in valid_with_codes:
        if code in seen_codes or name in seen_names:
            continue
        seen_codes.add(code)
        seen_names.add(name)
        result.append(entry)
        if len(result) >= limit:
            break
    return result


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
    elif re.search(r"(修正|バグ|不具合|\bfix\b)", cleaned, re.IGNORECASE):
        note_type = "fix"
    elif re.search(r"(高速化|遅延|パフォーマンス|\bfaster\b|\blatency\b|\bspeed\b|\bperf\b)", cleaned, re.IGNORECASE):
        note_type = "performance"
    elif re.search(r"(追加|新機能|\badd\b|\bsupport\b)", cleaned, re.IGNORECASE):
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


def _commit_distance_from_head(repo_root: Path, ref: str) -> int | None:
    result = subprocess.run(
        ["git", "-C", str(repo_root), "rev-list", "--count", f"{ref}..HEAD"],
        capture_output=True,
        text=True,
        check=False,
    )
    if result.returncode != 0:
        return None
    try:
        return int(result.stdout.strip())
    except ValueError:
        return None


def find_previous_version_tag(repo_root: Path, current_version_name: str) -> str | None:
    """Find the closest previous release boundary in HEAD's ancestry.

    Considers both merged `v*` tags strictly older than `current_version_name`
    and previous `Bump (internal )?release to <version>` commits, choosing the
    boundary closest to HEAD so internal releases without tags only scan
    commits since the immediately preceding release.
    """
    candidates: list[str] = []
    current_tuple = _version_tuple(current_version_name)
    current_tag = f"v{current_version_name}"

    tag_result = subprocess.run(
        ["git", "-C", str(repo_root), "tag", "--merged", "HEAD", "-l", "v*", "--sort=-v:refname"],
        capture_output=True,
        text=True,
        check=False,
    )
    if tag_result.returncode == 0:
        for tag in (line.strip() for line in tag_result.stdout.splitlines() if line.strip()):
            if tag == current_tag:
                continue
            tag_tuple = _version_tuple(tag)
            if current_tuple is not None and (tag_tuple is None or tag_tuple >= current_tuple):
                continue
            candidates.append(tag)
            break

    bump_result = subprocess.run(
        ["git", "-C", str(repo_root), "log", "--format=%H\t%s", "-n", "80", "HEAD"],
        capture_output=True,
        text=True,
        check=False,
    )
    if bump_result.returncode == 0:
        for line in bump_result.stdout.splitlines():
            parts = line.split("\t", 1)
            if len(parts) != 2:
                continue
            sha, subject = parts[0].strip(), parts[1].strip()
            match = BUMP_COMMIT_RE.match(subject)
            if not match:
                continue
            bumped_version = match.group(1).strip()
            if bumped_version == current_version_name:
                continue
            bumped_tuple = _version_tuple(bumped_version)
            if current_tuple is not None and (bumped_tuple is None or bumped_tuple >= current_tuple):
                continue
            candidates.append(sha)
            break

    best_ref: str | None = None
    best_distance: int | None = None
    for ref in candidates:
        dist = _commit_distance_from_head(repo_root, ref)
        if dist is None:
            continue
        if best_distance is None or dist < best_distance:
            best_distance = dist
            best_ref = ref
    return best_ref


def build_entries_from_subjects(
    version_name: str,
    version_code: int,
    subjects: list[str],
    release_date: str | None = None,
    max_items: int = 5,
) -> tuple[dict[str, Any], dict[str, Any]]:
    if release_date is not None:
        cleaned_date = release_date.strip()
        if not cleaned_date:
            raise ValueError("--date must not be empty or whitespace")
        today = cleaned_date
    else:
        today = date.today().strftime("%Y-%m")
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
    if limit < 1:
        return [f"limit must be >= 1, got {limit}"]

    errors: list[str] = []
    for label, entries in (("en", en_entries), ("ja", ja_entries)):
        if not isinstance(entries, list):
            errors.append(f"{label}: expected JSON array")
            continue
        if not entries:
            errors.append(f"{label}: release_notes.json must contain at least 1 version entry")
            continue
        if len(entries) > limit:
            errors.append(
                f"{label}: release_notes.json contains {len(entries)} versions (max allowed: {limit})"
            )
        codes: list[int] = []
        names: list[str] = []
        for idx, entry in enumerate(entries):
            if not isinstance(entry, dict):
                errors.append(f"{label}[{idx}]: expected JSON object")
                continue
            name = _strict_str(entry.get("versionName"))
            code = _strict_positive_int(entry.get("versionCode"))
            date_str = _strict_str(entry.get("date"))
            headline = _strict_str(entry.get("headline"))
            summary = _strict_str(entry.get("summary"))
            items = entry.get("items")

            if not name:
                errors.append(f"{label}[{idx}]: missing or non-string versionName")
            else:
                names.append(name)
            if code is None:
                errors.append(f"{label}[{idx}]: invalid versionCode ({entry.get('versionCode')!r})")
            else:
                codes.append(code)
            if not date_str:
                errors.append(f"{label}[{idx}]: missing or non-string date")
            if not headline:
                errors.append(f"{label}[{idx}]: missing or non-string headline")
            if not summary:
                errors.append(f"{label}[{idx}]: missing or non-string summary")

            if not isinstance(items, list) or not items:
                errors.append(f"{label}[{idx}] (v{name}): must contain at least 1 item")
            else:
                for item_idx, item in enumerate(items):
                    if not isinstance(item, dict):
                        errors.append(f"{label}[{idx}].items[{item_idx}]: expected JSON object")
                        continue
                    raw_type = _strict_str(item.get("type"))
                    item_type = raw_type.lower() if raw_type is not None else ""
                    item_text = _strict_str(item.get("text"))
                    if item_type not in VALID_TYPES:
                        errors.append(
                            f"{label}[{idx}].items[{item_idx}]: invalid type {item.get('type')!r}"
                        )
                    if not item_text:
                        errors.append(f"{label}[{idx}].items[{item_idx}]: empty or non-string text")
                    if "settingKey" in item and item["settingKey"] is not None:
                        skey = _strict_str(item["settingKey"])
                        if not skey:
                            errors.append(
                                f"{label}[{idx}].items[{item_idx}]: settingKey must be a non-empty string"
                            )
        if codes != sorted(codes, reverse=True) or len(codes) != len(set(codes)):
            errors.append(f"{label}: versionCode values must be strictly descending without duplicates")
        if len(names) != len(set(names)):
            errors.append(f"{label}: versionName values must not contain duplicates")

        latest = entries[0] if isinstance(entries[0], dict) else {}
        if latest.get("versionName") != expected_version_name or _strict_positive_int(latest.get("versionCode")) != expected_version_code:
            errors.append(
                f"{label}: latest entry is v{latest.get('versionName')} ({latest.get('versionCode')}), "
                f"expected v{expected_version_name} ({expected_version_code}) from app/build.gradle"
            )

    if isinstance(en_entries, list) and isinstance(ja_entries, list):
        en_versions = [
            (e.get("versionName"), e.get("versionCode")) if isinstance(e, dict) else None
            for e in en_entries
        ]
        ja_versions = [
            (e.get("versionName"), e.get("versionCode")) if isinstance(e, dict) else None
            for e in ja_entries
        ]
        if en_versions != ja_versions:
            errors.append(f"en/ja version list mismatch: en={en_versions} vs ja={ja_versions}")

    return errors


def _matches_current(entry: Any, version_name: str, version_code: int) -> bool:
    if not isinstance(entry, dict):
        return False
    return (
        _strict_positive_int(entry.get("versionCode")) == version_code
        and entry.get("versionName") == version_name
    )


def _conflicts_with_current(entry: Any, version_name: str, version_code: int) -> bool:
    if not isinstance(entry, dict):
        return False
    return (
        _strict_positive_int(entry.get("versionCode")) == version_code
        or _strict_str(entry.get("versionName")) == version_name
    )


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
    if limit < 1:
        raise ValueError(f"limit must be >= 1, got {limit}")

    version_name, version_code = read_gradle_version(build_gradle)
    en_entries = load_entries(en_path)
    ja_entries = load_entries(ja_path)

    for label, existing in (("en", en_entries), ("ja", ja_entries)):
        newer = [
            e for e in existing
            if isinstance(e, dict)
            and (_strict_positive_int(e.get("versionCode")) or 0) > version_code
        ]
        if newer:
            newer_codes = [e.get("versionCode") for e in newer]
            raise ValueError(
                f"{label}: existing release notes contain newer versionCode(s) {newer_codes} "
                f"than app/build.gradle ({version_code})"
            )

    has_current_en = any(_matches_current(e, version_name, version_code) for e in en_entries)
    has_current_ja = any(_matches_current(e, version_name, version_code) for e in ja_entries)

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
            en_entries = [e for e in en_entries if not _conflicts_with_current(e, version_name, version_code)]
            en_entries.insert(0, en_new)
        if force_current or not has_current_ja:
            ja_entries = [e for e in ja_entries if not _conflicts_with_current(e, version_name, version_code)]
            ja_entries.insert(0, ja_new)

    en_normalized = normalize_entries(en_entries, limit=limit)
    ja_normalized = normalize_entries(ja_entries, limit=limit)

    validation_errors = validate_release_notes(
        en_entries=en_normalized,
        ja_entries=ja_normalized,
        expected_version_name=version_name,
        expected_version_code=version_code,
        limit=limit,
    )
    if validation_errors:
        raise ValueError(
            "Updated release notes failed validation:\n  - " + "\n  - ".join(validation_errors)
        )

    en_path.parent.mkdir(parents=True, exist_ok=True)
    ja_path.parent.mkdir(parents=True, exist_ok=True)
    en_path.write_text(json.dumps(en_normalized, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    ja_path.write_text(json.dumps(ja_normalized, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return en_normalized, ja_normalized


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    verification = parser.add_mutually_exclusive_group()
    verification.add_argument("--check", action="store_true", help="Verify bundled release notes without modifying files")
    verification.add_argument(
        "--check-pr", metavar="BASE_SHA",
        help="Verify a dev PR against its merge result, or against the base for a version-only bump",
    )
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

    if args.limit < 1:
        parser.error("--limit must be >= 1")

    try:
        version_name, version_code = read_gradle_version(args.build_gradle)
    except (OSError, ValueError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    if args.check_pr is not None:
        try:
            previous = version_only_pr_base(args.repo_root, args.check_pr)
        except (OSError, ValueError, subprocess.CalledProcessError) as exc:
            print(f"ERROR: could not verify PR base: {exc}", file=sys.stderr)
            return 1
        if previous is not None:
            print(f"Version-only PR: update notices for v{version_name} ({version_code}) before release.")
            version_name, version_code = previous

    if args.check or args.check_pr is not None:
        try:
            en_entries = load_entries(args.en_path)
            ja_entries = load_entries(args.ja_path)
        except (OSError, ValueError, json.JSONDecodeError) as exc:
            print(f"ERROR: failed to read release notes JSON: {exc}", file=sys.stderr)
            return 1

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

    try:
        en_entries, ja_entries = update_release_notes(
            build_gradle=args.build_gradle,
            en_path=args.en_path,
            ja_path=args.ja_path,
            repo_root=args.repo_root,
            force_current=args.force_current,
            limit=args.limit,
            release_date=args.date,
        )
    except (OSError, ValueError, json.JSONDecodeError) as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1

    print(
        f"Updated bundled release notes for v{version_name} ({version_code}): "
        f"en={len(en_entries)} / ja={len(ja_entries)} version(s) (max {args.limit})."
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
