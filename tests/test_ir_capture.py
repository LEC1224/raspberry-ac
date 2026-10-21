import importlib.util
from pathlib import Path
import unittest

root = Path(__file__).parents[1]
source = root / "pi/ac_ir.py" if (root / "pi/ac_ir.py").exists() else root / "ac_ir.py"
spec = importlib.util.spec_from_file_location("ac_ir", source)
ac_ir = importlib.util.module_from_spec(spec)
spec.loader.exec_module(ac_ir)


class CaptureTests(unittest.TestCase):
    def test_preserves_long_gap_and_second_ac_subframe(self):
        text = "space 999999\npulse 4400\nspace 4300\npulse 560\nspace 40000\npulse 4400\nspace 4300\npulse 560\ntimeout 500000\n"
        events = ac_ir.parse_capture(text)
        self.assertEqual(events[3], ("space", 40000))
        self.assertEqual(len(events), 7)

    def test_refuses_truncated_buffer(self):
        with self.assertRaisesRegex(ValueError, "overflow"):
            ac_ir.parse_capture("pulse 4400\noverflow\n")

    def test_refuses_another_button_press_after_idle(self):
        with self.assertRaisesRegex(ValueError, "Multiple commands"):
            ac_ir.parse_capture("pulse 4400\nspace 4300\npulse 560\ntimeout 500000\npulse 4400\n")

    def test_refuses_capture_over_irctl_buffer_size(self):
        with self.assertRaisesRegex(ValueError, "buffer"):
            ac_ir.parse_capture("pulse 500\nspace 500\n" * 513)


if __name__ == "__main__":
    unittest.main()
