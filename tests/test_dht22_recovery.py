import errno
from pathlib import Path
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import Mock, patch

root = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import ac_api
import dht22_recovery


class Dht22RecoveryTests(unittest.TestCase):
    def setUp(self):
        self.now = 0
        self.read = Mock()
        self.stop = Mock()
        self.stop.wait.side_effect = self.wait
        self.reader = dht22_recovery.RecoveringDht22Reader(self.read, self.stop, lambda: self.now)

    def wait(self, seconds):
        self.now += seconds
        return False

    def test_bad_frame_gets_one_spaced_retry_and_returns_the_new_sample(self):
        self.read.side_effect = [OSError(errno.EIO, "frame error"), (21.5, 40)]
        self.assertEqual(self.reader(), (21.5, 40))
        self.assertEqual(self.now, 3)
        self.assertEqual(self.read.call_count, 2)

    def test_invalid_values_cannot_retry_indefinitely(self):
        self.read.side_effect = ValueError("outside range")
        with self.assertRaises(ValueError):
            self.reader()
        self.assertEqual(self.read.call_count, 2)
        self.stop.wait.assert_called_once_with(3)

    def test_silent_sensor_and_absent_or_inaccessible_device_get_no_fast_retry(self):
        for error in (OSError(errno.ETIMEDOUT, "no reply"), FileNotFoundError(),
                      PermissionError(), OSError("no DHT22 on GPIO4")):
            with self.subTest(error=error):
                self.read.reset_mock()
                self.read.side_effect = error
                with self.assertRaises(OSError):
                    self.reader()
                self.read.assert_called_once_with()
                self.stop.wait.assert_not_called()

    def test_shutdown_interrupts_retry_wait(self):
        self.stop.wait.side_effect = None
        self.stop.wait.return_value = True
        self.read.side_effect = OSError(errno.EIO, "bad frame")
        with self.assertRaises(OSError):
            self.reader()
        self.read.assert_called_once_with()

    def test_outage_rests_line_then_probes_until_a_real_reading_returns(self):
        self.read.side_effect = OSError(errno.ETIMEDOUT, "no response")
        with self.assertLogs("dht22_recovery", level="WARNING") as events:
            for when in (0, 5, 10, 15, 20, 25, 30, 60, 120):
                self.now = when
                with self.assertRaises(TimeoutError):
                    self.reader()
                calls = self.read.call_count
                self.now += 4
                if when >= 30:
                    self.now = when + (29 if when == 30 else 59)
                    with self.assertRaises(BlockingIOError):
                        self.reader()
                    self.assertEqual(self.read.call_count, calls)
            self.now = 180
            self.read.side_effect = [OSError(errno.EIO, "bad probe")]
            with self.assertRaises(OSError):
                self.reader()
            self.stop.wait.assert_not_called()
            self.now = 240
            self.read.side_effect = [(20, 43), OSError(errno.EIO, "bad frame"), (20.1, 44)]
            self.assertEqual(self.reader(), (20, 43))
            self.now += 5
            self.assertEqual(self.reader(), (20.1, 44))
        self.assertEqual(len(events.output), 2)
        self.assertIn("resumed after 240 s", events.output[1])
        self.stop.wait.assert_called_once_with(3)

    def test_success_between_failures_resets_the_outage_clock(self):
        timeout = OSError(errno.ETIMEDOUT, "no response")
        self.read.side_effect = [timeout, (20, 44), timeout, timeout, (21, 44)]
        with self.assertRaises(TimeoutError):
            self.reader()
        self.now = 28
        self.assertEqual(self.reader(), (20, 44))
        for self.now in (33, 38):
            with self.assertRaises(TimeoutError):
                self.reader()
        self.now = 43
        self.assertEqual(self.reader(), (21, 44))

    def test_api_uses_recovery_for_its_room_sensor_without_reading_at_startup(self):
        sensor = SimpleNamespace(reader=self.read, stop_event=self.stop)
        with tempfile.TemporaryDirectory() as state, patch(
                "ac_api.energy_manager.EnergyManager", return_value=SimpleNamespace(sensor=sensor)):
            app = ac_api.Application(state)
            self.read.assert_not_called()
            self.read.side_effect = [OSError(errno.EIO, "frame error"), (20, 43)]
            self.assertEqual(app.energy.sensor.reader(), (20, 43))
            self.stop.wait.assert_called_once_with(3)
