"""Unit tests for tools/release/update-release-notes.py."""

import contextlib
import io
from importlib.util import module_from_spec, spec_from_file_location
import json
from pathlib import Path
import subprocess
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

    def test_validate_rejects_boolean_version_code_and_null_fields_and_duplicate_names(self) -> None:
        bad_bool = [dict(sample_entry("1.7.182", 939), versionCode=True)]
        errors = MODULE.validate_release_notes(bad_bool, bad_bool, "1.7.182", 1)
        self.assertTrue(any("invalid versionCode" in e for e in errors))

        bad_null = [dict(sample_entry("1.7.182", 939), date=None, summary=None)]
        errors = MODULE.validate_release_notes(bad_null, bad_null, "1.7.182", 939)
        self.assertTrue(any("date" in e for e in errors))
        self.assertTrue(any("summary" in e for e in errors))

        dup_names = [sample_entry("1.7.182", 940), sample_entry("1.7.182", 939)]
        errors = MODULE.validate_release_notes(dup_names, dup_names, "1.7.182", 940)
        self.assertTrue(any("versionName values must not contain duplicates" in e for e in errors))

    def test_check_returns_exit_code_1_on_malformed_json(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gradle = root / "build.gradle"
            gradle.write_text('defaultConfig {\n  versionCode 942\n  versionName "1.7.183"\n}\n', encoding="utf-8")
            en_path = root / "en.json"
            ja_path = root / "ja.json"
            en_path.write_text("{not valid json", encoding="utf-8")
            ja_path.write_text("[]", encoding="utf-8")
            with contextlib.redirect_stderr(io.StringIO()) as errors:
                code = MODULE.main([
                    "--check",
                    "--build-gradle", str(gradle),
                    "--en-path", str(en_path),
                    "--ja-path", str(ja_path),
                ])
            self.assertIn("failed to read release notes JSON", errors.getvalue())
            self.assertEqual(1, code)

    def test_two_pr_release_keeps_the_release_gate_strict(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)

            def git(*args: str) -> str:
                return subprocess.check_output(["git", *args], cwd=root, text=True).strip()

            git("init", "-q")
            git("config", "user.email", "test@example.com")
            git("config", "user.name", "Test")
            gradle = root / "app/build.gradle"
            gradle.parent.mkdir()
            en, ja = root / "en.json", root / "ja.json"
            old = 'defaultConfig {\n  versionCode 966\n  versionName "1.7.191"\n}\n'
            bump = old.replace("966", "969").replace("1.7.191", "1.7.192")
            gradle.write_text(old)
            for path in (en, ja):
                path.write_text(json.dumps([sample_entry("1.7.191", 966)]))
            git("add", ".")
            git("commit", "-qm", "previous release")
            base = git("rev-parse", "HEAD")

            def check(*args: str) -> int:
                with contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                    return MODULE.main([
                        *args, "--repo-root", str(root), "--build-gradle", str(gradle),
                        "--en-path", str(en), "--ja-path", str(ja),
                    ])

            for change in (
                bump.replace("969", "967"),
                bump.replace("192", "193"),
                bump + "otherSetting = true\n",
                bump.replace("192", "191"),
            ):
                with self.subTest(change=change):
                    gradle.write_text(change)
                    git("commit", "-qam", "invalid bump")
                    self.assertEqual(1, check("--check-pr", base))

            gradle.write_text(bump)
            git("commit", "-qam", "version only")
            version_commit = git("rev-parse", "HEAD")
            self.assertEqual(0, check("--check-pr", base))
            self.assertEqual(1, check("--check"))
            self.assertEqual(1, check("--check-pr", ""))

            # Do not allow a second bump while the first still lacks its notices.
            gradle.write_text(bump.replace("969", "972").replace("192", "193"))
            git("commit", "-qam", "another bump")
            self.assertEqual(1, check("--check-pr", version_commit))
            gradle.write_text(bump)

            # Any other file change requires the new notices, in both languages.
            (root / "other").touch()
            git("add", "other")
            git("commit", "-qam", "mixed changes")
            self.assertEqual(1, check("--check-pr", base))
            en.write_text(json.dumps([sample_entry("1.7.192", 969)]))
            git("commit", "-qam", "English only")
            self.assertEqual(1, check("--check-pr", version_commit))
            ja.write_text(en.read_text())
            git("commit", "-qam", "both languages")
            self.assertEqual(0, check("--check-pr", version_commit))
            self.assertEqual(0, check("--check"))

    def test_validate_detects_stale_release_notes_on_version_bump(self) -> None:
        entries = [sample_entry("1.7.182", 939)]
        errors = MODULE.validate_release_notes(entries, entries, "1.7.183", 942)
        self.assertTrue(any("expected v1.7.183 (942)" in e for e in errors))

    def test_classify_commit_subject_filters_noise_and_respects_word_boundaries(self) -> None:
        self.assertIsNone(MODULE.classify_commit_subject("Bump internal release to 1.7.183 (942)"))
        self.assertIsNone(MODULE.classify_commit_subject("Merge pull request #1512 from KazumaProject/dev"))
        self.assertIsNone(MODULE.classify_commit_subject("fix: address adversarial review findings"))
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
        # Words like "prefix"/"suffix" must not be misclassified as "fix".
        self.assertEqual(
            ("feature", "Add prefix matching", "Add prefix matching"),
            MODULE.classify_commit_subject("Add prefix matching"),
        )

    def test_update_trims_to_latest_three_and_handles_same_name_or_code_drift(self) -> None:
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

            # Re-uploading same versionName with incremented versionCode must not duplicate versionName.
            gradle.write_text('defaultConfig {\n  versionCode 943\n  versionName "1.7.183"\n}\n', encoding="utf-8")
            en_out2, ja_out2 = MODULE.update_release_notes(
                build_gradle=gradle,
                en_path=en_path,
                ja_path=ja_path,
                repo_root=root,
                release_date="2026-12",
            )
            self.assertEqual(["1.7.183", "1.7.182", "1.7.181"], [e["versionName"] for e in en_out2])
            self.assertEqual(943, en_out2[0]["versionCode"])
            self.assertEqual([], MODULE.validate_release_notes(en_out2, ja_out2, "1.7.183", 943))

    def test_update_rejects_non_positive_limit_and_newer_existing_version(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gradle = root / "build.gradle"
            gradle.write_text('defaultConfig {\n  versionCode 939\n  versionName "1.7.182"\n}\n', encoding="utf-8")
            en_path = root / "en.json"
            ja_path = root / "ja.json"
            newer = [sample_entry("1.7.183", 942)]
            en_path.write_text(json.dumps(newer), encoding="utf-8")
            ja_path.write_text(json.dumps(newer), encoding="utf-8")

            with self.assertRaises(ValueError):
                MODULE.update_release_notes(gradle, en_path, ja_path, root, limit=0)
            with self.assertRaises(ValueError):
                MODULE.update_release_notes(gradle, en_path, ja_path, root)

    def test_find_previous_version_tag_prefers_closer_internal_bump_over_older_tag(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            def git(*args: str) -> str:
                return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()

            git("init")
            git("config", "user.email", "test@example.com")
            git("config", "user.name", "Test")
            (repo / "a.txt").write_text("1", encoding="utf-8")
            git("add", "a.txt")
            git("commit", "-m", "feat: older change")
            git("tag", "v1.7.175")

            (repo / "a.txt").write_text("2", encoding="utf-8")
            git("add", "a.txt")
            git("commit", "-m", "Bump internal release to 1.7.182 (939)")
            bump_sha = git("rev-parse", "HEAD")

            (repo / "a.txt").write_text("3", encoding="utf-8")
            git("add", "a.txt")
            git("commit", "-m", "feat: latest change for 183")

            boundary = MODULE.find_previous_version_tag(repo, "1.7.183")
            self.assertEqual(bump_sha, boundary)
            subjects = MODULE.collect_git_subjects(repo, boundary)
            self.assertEqual(["feat: latest change for 183"], subjects)

    def test_normalize_entries_sorts_before_deduping_version_name(self) -> None:
        out = MODULE.normalize_entries([
            sample_entry("1.7.183", 941),
            sample_entry("1.7.183", 942),
            sample_entry("1.7.182", 939),
        ])
        self.assertEqual([942, 939], [e["versionCode"] for e in out])

    def test_update_rejects_blank_date_and_invalid_existing_current_entry(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            gradle = root / "build.gradle"
            gradle.write_text('defaultConfig {\n  versionCode 942\n  versionName "1.7.183"\n}\n', encoding="utf-8")
            en_path = root / "en.json"
            ja_path = root / "ja.json"
            en_path.write_text("[]", encoding="utf-8")
            ja_path.write_text("[]", encoding="utf-8")

            with self.assertRaises(ValueError):
                MODULE.update_release_notes(gradle, en_path, ja_path, root, release_date="   ")

            broken_current = [dict(sample_entry("1.7.183", 942), summary="")]
            en_path.write_text(json.dumps(broken_current), encoding="utf-8")
            ja_path.write_text(json.dumps(broken_current), encoding="utf-8")
            with self.assertRaises(ValueError):
                MODULE.update_release_notes(gradle, en_path, ja_path, root)

    def test_find_previous_version_tag_skips_non_semver_v_tags(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            repo = Path(tmp)
            def git(*args: str) -> str:
                return subprocess.check_output(["git", "-C", str(repo), *args], text=True).strip()

            git("init")
            git("config", "user.email", "test@example.com")
            git("config", "user.name", "Test")
            (repo / "a.txt").write_text("1", encoding="utf-8")
            git("add", "a.txt")
            git("commit", "-m", "feat: base")
            git("tag", "v1.7.182")
            git("tag", "vnext")

            (repo / "a.txt").write_text("2", encoding="utf-8")
            git("add", "a.txt")
            git("commit", "-m", "feat: next")

            boundary = MODULE.find_previous_version_tag(repo, "1.7.183")
            self.assertEqual("v1.7.182", boundary)


if __name__ == "__main__":
    unittest.main()
