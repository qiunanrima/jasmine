"""Exercise overlays against real temporary Git repositories, without network."""

from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch

import manage


class OverlayTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory(prefix="api-overlay-test-")
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        self.source = self.root / "sources" / "fixture"
        self.source.mkdir(parents=True)
        self.overlays = self.root / "patches"
        self.overlays.mkdir()
        self.location = patch.object(manage, "HERE", self.overlays)
        self.location.start()
        self.addCleanup(self.location.stop)
        manage.git(self.source, "init", "--quiet")
        manage.git(self.source, "config", "core.autocrlf", "false")
        manage.git(self.source, "config", "user.name", "Overlay test")
        manage.git(self.source, "config", "user.email", "overlay@example.invalid")
        (self.source / "src").mkdir()
        (self.source / "src/keep.txt").write_bytes(b"before\n")
        (self.source / "src/remove.txt").write_bytes(b"removed by fix\n")
        (self.source / "unrelated.txt").write_bytes(b"original\n")
        manage.git(self.source, "add", "-A")
        manage.git(self.source, "commit", "--quiet", "-m", "Baseline")
        self.entry = {
            "name": "fixture",
            "base": manage.git(self.source, "rev-parse", "HEAD").decode().strip(),
            "paths": ["src"],
        }
        (self.source / "src/keep.txt").write_bytes(b"after\n")
        (self.source / "src/remove.txt").unlink()
        (self.source / "src/new.bin").write_bytes(b"\x00\x01\xff\x00\x12")
        (self.source / "unrelated.txt").write_bytes(b"user staged work\n")
        manage.git(self.source, "add", "unrelated.txt")
        self.index_before = manage.git(self.source, "write-tree")
        manage.export(self.entry, self.source.parent)
        self.target = self.root / "ci" / "fixture"
        self.target.parent.mkdir()
        subprocess.run(
            ["git", "clone", "--quiet", "--no-local", "--config", "core.autocrlf=false",
             str(self.source), str(self.target)], check=True,
        )

    def test_roundtrip_includes_binary_addition_and_deletion_and_preserves_user_index(self):
        self.assertEqual(self.index_before, manage.git(self.source, "write-tree"))
        manage.apply(self.entry, self.target.parent)
        self.assertEqual(b"after\n", (self.target / "src/keep.txt").read_bytes())
        self.assertFalse((self.target / "src/remove.txt").exists())
        self.assertEqual(b"\x00\x01\xff\x00\x12", (self.target / "src/new.bin").read_bytes())
        self.assertEqual(b"original\n", (self.target / "unrelated.txt").read_bytes())
        self.assertEqual(self.entry["tree"], manage.git(self.target, "write-tree").decode().strip())

    def test_tampered_patch_is_rejected_without_modification(self):
        (self.overlays / self.entry["patch"]).write_bytes(b"tampered")
        with self.assertRaisesRegex(RuntimeError, "SHA-256 mismatch"):
            manage.apply(self.entry, self.target.parent)
        self.assertEqual(b"", manage.git(self.target, "status", "--porcelain"))

    def test_wrong_baseline_is_rejected(self):
        self.entry["base"] = "0" * 40
        with self.assertRaisesRegex(RuntimeError, "expected base"):
            manage.apply(self.entry, self.target.parent)

    def test_untracked_user_work_is_rejected(self):
        (self.target / "notes.txt").write_bytes(b"user work\n")
        with self.assertRaisesRegex(RuntimeError, "requires a clean checkout"):
            manage.apply(self.entry, self.target.parent)
        self.assertEqual(b"before\n", (self.target / "src/keep.txt").read_bytes())

    def test_reapplying_cannot_overwrite_the_first_application(self):
        manage.apply(self.entry, self.target.parent)
        with self.assertRaisesRegex(RuntimeError, "requires a clean checkout"):
            manage.apply(self.entry, self.target.parent)


if __name__ == "__main__":
    unittest.main()
