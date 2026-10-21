"""Release regression: never distribute private installation material."""
import importlib.util
import json
from pathlib import Path
import tarfile
import tempfile
import unittest
import zipfile


ROOT = Path(__file__).resolve().parents[1]
spec = importlib.util.spec_from_file_location("package_release", ROOT / "scripts/package_release.py")
release = importlib.util.module_from_spec(spec)
spec.loader.exec_module(release)


class ReleasePackageTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        for name in release.DOCUMENTS:
            (self.root / name).parent.mkdir(parents=True, exist_ok=True)
            (self.root / name).write_bytes(b"Public document\r\n")
        (self.root / "VERSION").write_text("1.0.0\n")
        for directory, names in (("pi", release.MODULES + release.UNITS),
                                 ("scripts", release.SCRIPTS)):
            (self.root / directory).mkdir()
            for name in names:
                (self.root / directory / name).write_bytes(b"# public source\r\n")
        (self.root / "tests/fixtures").mkdir(parents=True)
        (self.root / "tests/test_sample.py").write_text("# public test\n")
        (self.root / "tests/fixtures/sample.mode2").write_text("pulse 4500\n")
        for name in (".local/signing/key.p12", "captures/private.mode2", "pi/state.json",
                     "pi/setup.sh", "AGENTS.md", "scripts/prepare_image.py",
                     ".codex-attachments/private.png", "tests/__pycache__/test_sample.pyc"):
            path = self.root / name
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(b"PRIVATE-SENTINEL")
        self.apk = self.root / "app.apk"
        with zipfile.ZipFile(self.apk, "w") as archive:
            archive.writestr("AndroidManifest.xml", b"binary xml")
            archive.writestr("classes.dex", b"compiled app")

    def test_archive_allowlist_preserves_executable_lf_and_checksums(self):
        destination = self.root / "dist"
        assets = release.build_release(self.root, destination, self.apk, include_case=False,
                                       source_commit="abc123")
        self.assertEqual(len(assets), 4)
        archive_path = destination / "raspberry-ac-pi-1.0.0.tar.gz"
        with tarfile.open(archive_path) as archive:
            names = archive.getnames()
            self.assertIn("raspberry-ac-1.0.0/pi/ac_api.py", names)
            self.assertIn("raspberry-ac-1.0.0/pi/raspberry-ac.apk", names)
            self.assertIn("raspberry-ac-1.0.0/tests/fixtures/sample.mode2", names)
            for item in archive:
                self.assertTrue(item.isfile())
                self.assertNotIn(b"PRIVATE-SENTINEL", archive.extractfile(item).read())
                self.assertFalse(".." in Path(item.name).parts)
            script = archive.getmember("raspberry-ac-1.0.0/scripts/install_pi.sh")
            self.assertEqual(script.mode, 0o755)
            self.assertNotIn(b"\r\n", archive.extractfile(script).read())
        for line in (destination / "SHA256SUMS").read_text().splitlines():
            digest, name = line.split("  ")
            self.assertEqual(digest, release.sha256(destination / name))
        manifest = json.loads((destination / "release.json").read_text())
        self.assertEqual(manifest["source_commit"], "abc123")
        self.assertFalse(manifest["automation_enabled_on_first_install"])
        first_hash = release.sha256(archive_path)
        release.build_release(self.root, destination, self.apk, include_case=False)
        self.assertEqual(first_hash, release.sha256(archive_path))

    def test_missing_runtime_source_aborts_before_writing_assets(self):
        (self.root / "pi/controller.py").unlink()
        with self.assertRaisesRegex(ValueError, "controller.py"):
            release.build_release(self.root, self.root / "dist", self.apk, include_case=False)
        self.assertFalse((self.root / "dist").exists())

    def test_reject_non_apk_and_bad_version(self):
        self.apk.write_bytes(b"not an apk")
        with self.assertRaisesRegex(ValueError, "signed Android APK"):
            release.build_release(self.root, self.root / "dist", self.apk, include_case=False)
        (self.root / "VERSION").write_text("../private")
        with self.assertRaisesRegex(ValueError, "VERSION"):
            release.build_release(self.root, self.root / "dist", self.apk, include_case=False)

    def test_linked_source_cannot_escape_allowlist(self):
        source = self.root / "pi/ac_ir.py"
        source.unlink()
        try:
            source.symlink_to(self.root / "AGENTS.md")
        except OSError:
            self.skipTest("Creating symlinks requires developer mode on Windows")
        with self.assertRaisesRegex(ValueError, "linked"):
            release.build_release(self.root, self.root / "dist", self.apk, include_case=False)


if __name__ == "__main__":
    unittest.main()
