"""Unit tests for tools/release/update-release-notes.py."""

from importlib.util import module_from_spec, spec_from_file_location
import json
from pathlib import Path
import tempfile
import unittest

SCRIPT_PATH = Path(__file__).resolve().parent / "update-release-notes.py"
SPEC = spec_from_file_location("update_release_notes", SCRIPT_PATH)
MODULE = module_from_spec(SPEC)
assert SPEC.loader is not None
SPEC.loader.exec_module(MODULE)


def sample_entry(version_name: str, version_code: int) -> dict:
    return {
        "versionName": version_name,
        "versionCode": version_code,
        "date": "2026-12",
        "headline": f"v{version_name}",
        "summary": f"Summary {version_name}",
        "items": [{"type": "improvement", "text": f"Change {version_name}"}],
    }


class UpdateReleaseNotesTest(unittest.TestCase):
    def test_validate_allows_one_two_or_three_versions_and_rejects_four(self) -> None:
        one = [sample_entry("1.7.182", 939)]
        self.assertEqual([], MODULE.validate_release_notes(one, one, "1.7.182", 939))

        two = [sample_entry("1.7.182", 939), sample_entry("1.7.181", 936)]
        self.assertEqual([], MODULE.validate_release_notes(two, two, "1.7.182", 939))

        three = [
            sample_entry("1.7.182", 939),
            sample_entry("1.7.181", 936),
            sample_entry("1.7.180", 933),
        ]
        self.assertEqual([], MODULE.validate_release_notes(three, three, "1.7.182", 939))

        four = three + [sample_entry("1.7.179", 930)]
        errors = MODULE.validate_release_notes(four, four, "1.7.182", 939)
        self.assertTrue(any("max allowed: 3" in e for e in errors))

    def test_validate_detects_stale_release_notes_on_version_bump(self) -> None:
        entries = [sample_entry("1.7.182", 939)]
        errors = MODULE.validate_release_notes(entries, entries, "1.7.183", 942)
        self.assertTrue(any("expected v1.7.183 (942)" in e for e in errors))

    def test_classify_commit_subject_filters_noise_and_splits_bilingual(self) -> None:
        self.assertIsNone(MODULE.classify_commit_subject("Bump internal release to 1.7.183 (942)"))
        self.assertIsNone(MODULE.classify_commit_subject("Merge pull request #1512 from KazumaProject/dev"))
        self.assertEqual(
            ("feature", "記号の学習を追加", "Add symbol learning"),
            MODULE.classify_commit_subject("記号の学習を追加 / Add symbol learning (#1518)"),
        )
        self.assertEqual(
            ("performance", "起動を高速化", "起動を高速化"),
            MODULE.classify_commit_subject("perf(ime): 起動を高速化 (#1511)"),
        )
        self.assertEqual(
            ("fix", "クラッシュを修正", "クラッシュを修正"),
            MODULE.classify_commit_subject("fix(ime): クラッシュを修正"),
        )

    def test_update_trims_to_latest_three_and_preserves_existing_history(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gradle = root / "build.gradle"
            gradle.write_text('defaultConfig {\n  versionCode 942\n  versionName "1.7.183"\n}\n', encoding="utf-8")
            en_path = root / "en.json"
            ja_path = root / "ja.json"
            existing = [
                sample_entry("1.7.182", 939),
                sample_entry("1.7.181", 936),
                sample_entry("1.7.180", 933),
            ]
            en_path.write_text(json.dumps(existing), encoding="utf-8")
            ja_path.write_text(json.dumps(existing), encoding="utf-8")

            en_out, ja_out = MODULE.update_release_notes(
                build_gradle=gradle,
                en_path=en_path,
                ja_path=ja_path,
                repo_root=root,
                release_date="2026-12",
            )
            self.assertEqual(["1.7.183", "1.7.182", "1.7.181"], [e["versionName"] for e in en_out])
            self.assertEqual(["1.7.183", "1.7.182", "1.7.181"], [e["versionName"] for e in ja_out])
            self.assertEqual([], MODULE.validate_release_notes(en_out, ja_out, "1.7.183", 942))


if __name__ == "__main__":
    unittest.main()
