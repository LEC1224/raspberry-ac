import argparse
from contextlib import redirect_stdout
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import ac_ir
import controller
import toshiba


class ToshibaTests(unittest.TestCase):
    def test_actual_off_capture_decodes_two_identical_packets(self):
        raw = (Path(__file__).parent / "fixtures/toshiba-off.mode2").read_text()
        packets = toshiba.decode_events(ac_ir.parse_capture(raw))
        self.assertEqual(len(packets), 2)
        self.assertEqual(packets[0]["hex"], "F2 0D 03 FC 01 80 07 00 86")
        self.assertEqual(packets[0], packets[1])
        self.assertFalse(packets[0]["power"])
        self.assertEqual(packets[0]["temp"], 25)

    def test_encoder_matches_actual_off_packet(self):
        state = controller.initial_state()
        state["temp"] = 25
        self.assertEqual(toshiba.encode_state(state), toshiba.BASE)

    def test_encoder_matches_upstream_high_power_reference(self):
        state = dict(controller.initial_state(), power=True, mode="auto", temp=22,
                     boost="hi-power")
        self.assertEqual(toshiba.encode_state(state),
                         bytes.fromhex("F2 0D 04 FB 09 50 00 00 01 58"))

    def test_decoder_recognises_upstream_eco_reference(self):
        packet = toshiba.describe_packet(bytes.fromhex("F2 0D 04 FB 09 C0 62 00 03 A8"))
        self.assertEqual((packet["mode"], packet["temp"], packet["fan"], packet["boost"]),
                         ("dry", 29, "2", "eco"))

    def test_swing_matches_known_reference_packets(self):
        for action, expected in [("on", "F2 0D 01 FE 21 01 20"),
                                 ("off", "F2 0D 01 FE 21 02 23"),
                                 ("step", "F2 0D 01 FE 21 00 21"),
                                 ("toggle", "F2 0D 01 FE 21 04 25")]:
            self.assertEqual(toshiba.encode_swing(action), bytes.fromhex(expected))

    def test_fix_uses_the_single_frame_recorded_from_this_handset(self):
        raw = (Path(__file__).parent / "fixtures/toshiba-fix.mode2").read_text()
        captured = toshiba.decode_events(ac_ir.parse_capture(raw))
        self.assertEqual(len(captured), 1)
        self.assertEqual(captured[0]["hex"], "F2 0D 01 FE 21 00 21")
        generated = toshiba.decode_events(toshiba.waveform([toshiba.encode_swing("step")]))
        self.assertEqual(generated, captured)

    def test_corrupt_checksum_and_truncated_frame_are_rejected(self):
        damaged = bytearray(toshiba.BASE)
        damaged[5] ^= 1
        with self.assertRaisesRegex(ValueError, "checksum"):
            toshiba.describe_packet(bytes(damaged))
        raw = toshiba.waveform([toshiba.BASE], repeats=1)
        with self.assertRaises(ValueError):
            toshiba.decode_events(raw[:-4])

    def test_all_normal_temperature_mode_and_fan_combinations_fit(self):
        for mode in toshiba.MODES:
            for temp in range(17, 31):
                for fan in toshiba.FANS:
                    state = dict(controller.initial_state(), power=True, mode=mode,
                                 temp=temp, fan=fan)
                    packet = toshiba.encode_state(state)
                    raw = toshiba.mode2(toshiba.waveform([packet]))
                    frames = toshiba.decode_events(ac_ir.parse_capture(raw))
                    self.assertEqual((frames[0]["mode"], frames[0]["temp"], frames[0]["fan"]),
                                     (mode, temp, fan))


class SavedStateTests(unittest.TestCase):
    def test_off_preserves_previous_mode(self):
        state = dict(controller.initial_state(), mode="cool", temp=21, power=True)
        off = toshiba.describe_packet(toshiba.BASE)
        observed = controller.observe(state, [off, off], 100)
        self.assertEqual(observed["mode"], "cool")
        self.assertEqual(observed["temp"], 25)
        self.assertFalse(observed["power"])
        observed["power"] = True
        self.assertEqual(toshiba.describe_packet(toshiba.encode_state(observed))["mode"], "cool")

    def test_repeated_swing_toggle_applies_once_and_keeps_temperature(self):
        state = dict(controller.initial_state(), swing="off", temp=23)
        packet = toshiba.describe_packet(toshiba.encode_swing("toggle"))
        observed = controller.observe(state, [packet, packet], 100)
        self.assertEqual(observed["swing"], "on")
        self.assertEqual(observed["temp"], 23)

    def test_delayed_old_capture_cannot_overwrite_a_newer_send(self):
        state = dict(controller.initial_state(), power=True, updated_at=200)
        self.assertEqual(controller.observe(state, [toshiba.describe_packet(toshiba.BASE)], 100), state)

    def test_state_survives_a_new_store_instance(self):
        with tempfile.TemporaryDirectory() as directory:
            store = controller.StateStore(directory)
            state = dict(controller.initial_state(), mode="cool", temp=24)
            with store.locked():
                store.save(state)
            with controller.StateStore(directory).locked() as recovered:
                self.assertEqual(recovered, state)

    def test_dry_run_and_failed_send_do_not_change_saved_state(self):
        with tempfile.TemporaryDirectory() as directory:
            store = controller.StateStore(directory)
            previous = controller.initial_state()
            store.save(previous)
            args = argparse.Namespace(command="on", dry_run=True, device=None)
            with patch.object(controller, "StateStore", return_value=store), redirect_stdout(io.StringIO()):
                controller.execute(args)
            with store.locked() as recovered:
                self.assertEqual(recovered, previous)
            args.dry_run = False
            with patch.object(controller, "StateStore", return_value=store), \
                    patch.object(ac_ir, "select_device", return_value="/dev/lirc0"), \
                    patch.object(ac_ir, "run_ir", side_effect=OSError("failed transmit")), \
                    redirect_stdout(io.StringIO()):
                with self.assertRaises(OSError):
                    controller.execute(args)
            with store.locked() as recovered:
                self.assertEqual(recovered, previous)


class BatchTests(unittest.TestCase):
    def test_each_idle_timeout_finishes_exactly_one_button_press(self):
        assembler = toshiba.CommandAssembler()
        self.assertIsNone(assembler.feed("space 999999\n", 10))
        self.assertIsNone(assembler.feed("pulse 4400\n", 11))
        self.assertIsNone(assembler.feed("space 4300\n", 12))
        self.assertEqual(assembler.feed("timeout 500000\n", 13),
                         ("pulse 4400\nspace 4300\ntimeout 500000\n", 11))
        self.assertIsNone(assembler.feed("timeout 500000\n", 14))
        self.assertIsNone(assembler.feed("pulse 4400\n", 20))
        self.assertEqual(assembler.feed("timeout 500000\n", 21)[1], 20)


if __name__ == "__main__":
    unittest.main()
