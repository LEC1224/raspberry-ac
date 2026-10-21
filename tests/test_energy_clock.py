from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import energy_clock


class EnergyClockTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.directory = Path(self.temporary.name)
        self.systemd = self.directory / "systemd"
        self.synchronized = self.directory / "synchronized"

    def ready(self, platform_name="linux"):
        return energy_clock.system_clock_ready(
            platform_name=platform_name, systemd_path=self.systemd,
            synchronized_path=self.synchronized)

    def test_non_linux_does_not_inspect_systemd_paths(self):
        with patch.object(energy_clock, "Path", side_effect=AssertionError("unexpected path lookup")):
            self.assertTrue(self.ready("win32"))
            self.assertTrue(self.ready("darwin"))

    def test_non_systemd_linux_does_not_require_timesyncd_marker(self):
        self.assertTrue(self.ready())

    def test_systemd_linux_waits_until_marker_created_this_boot(self):
        self.systemd.mkdir()
        self.assertFalse(self.ready())
        self.synchronized.touch()
        self.assertTrue(self.ready())
        # /run is recreated each boot; removing that marker restores the guard.
        self.synchronized.unlink()
        self.assertFalse(self.ready())

    def test_directory_does_not_count_as_successful_sync_marker(self):
        self.systemd.mkdir()
        self.synchronized.mkdir()
        self.assertFalse(self.ready())

    def test_filesystem_error_fails_closed(self):
        with patch.object(energy_clock, "Path", side_effect=PermissionError("unreadable marker")):
            self.assertFalse(self.ready())

    def test_platform_defaults_to_runtime_without_using_real_marker_paths(self):
        self.systemd.mkdir()
        with patch.object(energy_clock.sys, "platform", "linux"):
            self.assertFalse(energy_clock.system_clock_ready(
                systemd_path=self.systemd, synchronized_path=self.synchronized))
        with patch.object(energy_clock.sys, "platform", "win32"):
            self.assertTrue(energy_clock.system_clock_ready(
                systemd_path=self.systemd, synchronized_path=self.synchronized))


if __name__ == "__main__":
    unittest.main()
