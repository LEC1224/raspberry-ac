import datetime as dt
import json
import argparse
from contextlib import redirect_stdout
import io
from pathlib import Path
import sys
import tempfile
import threading
import unittest
from unittest.mock import patch

root = Path(__file__).parents[1]
sys.path.insert(0, str(root / "pi" if (root / "pi").is_dir() else root))
import ac_api
import controller
import energy_manager
import energy_prices
import toshiba


def rows_for_day(day, price=1.0):
    start, end = energy_prices.day_bounds(day)
    return [{"start": stamp, "end": stamp + 900, "price": float(price),
             "source_interval_seconds": 900}
            for stamp in range(start, end, 900)]


class SchedulerTests(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.store = controller.StateStore(self.temporary.name)
        start, end = energy_prices.day_bounds("2026-10-13")
        self.now = start + 8 * 3600
        self.sends = []
        self.send_failure = False
        self.clock_ready = True
        state = controller.initial_state()
        state.update(power=True, source="pi", updated_at=start - 100)
        self.store.save(state)
        self.manager = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                   clock_ready=lambda: self.clock_ready)
        hours = [{"start": stamp, "end": stamp + 3600, "price": 10.0 if 8 <= index < 12 else 1.0}
                 for index, stamp in enumerate(range(int(start), int(end), 3600))]
        with self.manager.locked() as data:
            data["config"]["enabled"] = True
            data["prices"]["2026-10-13"] = hours
            self.manager._plans(data)
            self.manager.save(data)

    def tearDown(self):
        self.temporary.cleanup()

    def send(self, store, power, expected, identity):
        self.sends.append(power)
        if self.send_failure:
            raise RuntimeError("transmit failed")
        with store.locked() as previous:
            if previous["updated_at"] != expected:
                return None
            state = dict(previous, power=power, source="scheduler", updated_at=self.now,
                         automation_id=identity)
            store.save(state)
            return state

    def read(self):
        with self.store.locked() as state:
            return dict(state)

    def quarter_peak(self):
        rows = rows_for_day("2026-10-13", 0)
        rows[33]["price"] = 10.0  # 08:15, intentionally inside an elapsed hour.
        self.manager.configure({"normal_hours": 0.25, "normal_consecutive_hours": 0.25,
                                "min_recovery_hours": 0.5, "split_peak_enabled": False,
                                "expensive_day_enabled": False})
        with self.manager.locked() as data:
            data["prices"] = {"2026-10-13": rows}
            self.manager._plans(data)
            self.manager.save(data)
        return rows[33]["start"], rows[33]["end"]

    def test_quarter_peak_uses_exact_boundaries_and_elapsed_recovery(self):
        start, end = self.quarter_peak()
        plan = self.manager.snapshot()["plans"][0]
        self.assertEqual(plan["off_hours"], 0.25)
        self.assertEqual([(window["start"], window["end"]) for window in plan["windows"]], [(start, end)])
        self.now = start - 1
        self.manager.tick()
        self.assertEqual(self.sends, [])
        self.assertEqual(self.manager.check_delay(), 1)
        self.now = start
        self.manager.tick()
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        restored.tick()
        self.assertEqual(self.sends, [False])
        self.now = end - 1
        self.assertEqual(restored.check_delay(), 1)
        self.now = end
        restored.tick()
        restored.tick()
        self.assertEqual(self.sends, [False, True])
        status = restored.snapshot()["status"]
        self.assertEqual(status["used_off_hours_today"], 0.25)
        self.assertEqual(status["recovery_until"], end + 1800)

    def test_missed_quarter_start_does_not_catch_up(self):
        start, _ = self.quarter_peak()
        self.now = start + 91
        self.manager.tick()
        self.now += 5
        self.manager.tick()
        self.assertEqual(self.sends, [])
        self.assertIn("Missed OFF window start", self.manager.snapshot()["status"]["message"])

    def test_partial_daily_budget_caps_quarter_off_in_elapsed_seconds(self):
        self.now += 900
        with self.manager.locked() as data:
            plan = data["plans"][0]
            plan["off_hours"] = 1
            plan["windows"] = [{"start": self.now, "end": self.now + 3600}]
            data["used_seconds"]["2026-10-13"] = 2700
            self.manager.save(data)
        self.manager.tick()
        with self.manager.locked() as data:
            self.assertEqual(data["active"]["deadline"], self.now + 900)
        self.now += 900
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertEqual(self.manager.snapshot()["status"]["used_off_hours_today"], 1)

    def test_quarter_midnight_accounting_and_next_day_recovery(self):
        _, midnight = energy_prices.day_bounds("2026-10-13")
        self.now = midnight - 900
        with self.manager.locked() as data:
            data["plans"] = [
                {"date": "2026-10-13", "policy": "normal", "off_hours": 0.25,
                 "windows": [{"start": self.now, "end": midnight}]},
                {"date": "2026-10-14", "policy": "normal", "off_hours": 0.25,
                 "windows": [{"start": midnight, "end": midnight + 900}]}]
            self.manager.save(data)
        self.manager.tick()
        self.now = midnight
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        with self.manager.locked() as data:
            self.assertEqual(data["used_seconds"]["2026-10-13"], 900)
            self.assertEqual(data["recovery_until"], midnight + 7200)

    def test_legacy_cache_migration_preserves_owned_off_and_is_written_once(self):
        self.manager.tick()
        with self.manager.locked() as data:
            data.pop("price_interval_seconds", None)
            data.pop("price_cache_migrating", None)
            data["next_refresh"] = self.now + 1800
            data["last_refresh"] = self.now - 60
            data["used_seconds"] = {"2026-10-13": 123}
            data["skipped"] = [self.now + 50000]
            data["recovery_until"] = self.now - 5
            original = json.loads(json.dumps(data))
            self.manager.save(data)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        with restored.locked() as migrated:
            self.assertEqual(migrated["price_interval_seconds"], 900)
            self.assertTrue(migrated["price_cache_migrating"])
            self.assertEqual(migrated["prices"], {})
            self.assertEqual(migrated["plans"], [])
            self.assertEqual(migrated["next_refresh"], 0)
            self.assertIsNone(migrated["last_refresh"])
            self.assertEqual(migrated["price_generation"], original["price_generation"] + 1)
            for key in ("config", "active", "used_seconds", "skipped", "recovery_until", "paused_until",
                        "last_observed_update", "last_tick", "pause_reason", "control_error"):
                self.assertEqual(migrated[key], original[key], key)
            self.assertEqual(migrated["events"][:-1], original["events"])
            self.assertEqual(migrated["events"][-1]["kind"], "price_resolution_changed")
        saved = restored.path.read_bytes()
        restored.snapshot()
        restored.snapshot()
        again = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                             clock_ready=lambda: self.clock_ready)
        again.snapshot()
        self.assertEqual(saved, restored.path.read_bytes())
        self.assertEqual(self.sends, [False])  # Constructor and status reads never transmit.
        self.now += 900
        restored.tick()
        self.assertEqual(self.sends, [False])  # Missing replacement prices do not force an early ON.
        with restored.locked() as migrated:
            self.assertEqual(migrated["active"]["deadline"], original["active"]["deadline"])
        self.now = original["active"]["deadline"]
        restored.tick()
        restored.tick()
        self.assertEqual(self.sends, [False, True])

    def test_quarter_replan_shortens_owned_off_without_extending_old_deadline(self):
        self.manager.tick()
        with self.manager.locked() as data:
            data.pop("price_interval_seconds", None)
            self.manager.save(data)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        rows = rows_for_day("2026-10-13", 0)
        rows[33]["price"] = 20
        restored.fetcher = lambda day, zone: rows if day.isoformat() == "2026-10-13" else rows_for_day(day, 0)
        restored.refresh(force=True)
        with restored.locked() as data:
            self.assertFalse(data["price_cache_migrating"])
        restored.tick()  # Existing OFF began at 08:00; the new plan starts at 08:15.
        self.assertEqual(self.sends, [False, True])
        self.now += 900
        restored.tick()
        self.assertEqual(self.sends, [False, True])  # Full recovery blocks a replacement OFF.

    def test_quarter_replan_cannot_extend_original_owned_deadline(self):
        self.manager.tick()
        deadline = self.now + 900
        with self.manager.locked() as data:
            data["active"]["deadline"] = deadline
            data.pop("price_interval_seconds", None)
            self.manager.save(data)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        def fetch(day, zone):
            rows = rows_for_day(day, 0)
            if day.isoformat() == "2026-10-13":
                for row in rows[32:48]:
                    row["price"] = 10
            return rows
        restored.fetcher = fetch
        restored.refresh(force=True)
        restored.tick()
        with restored.locked() as data:
            self.assertEqual(data["active"]["deadline"], deadline)
        self.assertEqual(self.sends, [False])
        self.now = deadline
        restored.tick()
        self.assertEqual(self.sends, [False, True])

    def test_cache_migration_keeps_pause_and_restores_owned_off(self):
        self.manager.tick()
        self.manager.pause(24, reason="Existing user pause")
        with self.manager.locked() as data:
            data.pop("price_interval_seconds", None)
            pause = data["paused_until"]
            self.manager.save(data)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        self.assertEqual(self.sends, [False])
        restored.tick()
        self.assertEqual(self.sends, [False, True])
        status = restored.snapshot()["status"]
        self.assertEqual(status["paused_until"], pause)
        self.assertEqual(status["pause_reason"], "Existing user pause")

    def test_cache_migration_refresh_does_not_replay_missed_quarter(self):
        rows = rows_for_day("2026-10-13", 0)
        rows[33]["price"] = 20
        self.now = rows[33]["start"] + 91
        with self.manager.locked() as data:
            data.pop("price_interval_seconds", None)
            self.manager.save(data)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        restored.fetcher = lambda day, zone: rows if day.isoformat() == "2026-10-13" else rows_for_day(day, 0)
        restored.refresh(force=True)
        restored.tick()
        self.assertEqual(self.sends, [])
        self.assertIn("Missed OFF window start", restored.snapshot()["status"]["message"])

    def test_refresh_rejects_current_hourly_provenance_but_accepts_history(self):
        today = energy_prices.local_date(self.now)
        with self.manager.locked() as data:
            before = data["prices"][today.isoformat()]
        def fetch(day, zone):
            rows = rows_for_day(day)
            for row in rows:
                row["source_interval_seconds"] = 3600
            return rows
        self.manager.fetcher = fetch
        self.manager.refresh(force=True)
        snapshot = self.manager.snapshot()
        self.assertIsNotNone(snapshot["status"]["last_error"])
        with self.manager.locked() as data:
            self.assertEqual(data["prices"][today.isoformat()], before)
            self.assertEqual(data["prices"][(today - dt.timedelta(days=1)).isoformat()][0]["source_interval_seconds"], 3600)
        self.assertEqual(self.sends, [])

    def test_off_then_restore_preserves_settings_and_sends_once_per_boundary(self):
        before = self.read()
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False])
        self.assertFalse(self.read()["power"])
        self.now += 4 * 3600
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertTrue(self.read()["power"])
        for key in ("mode", "temp", "fan", "boost", "template"):
            self.assertEqual(self.read()[key], before[key])

    def test_disabled_preview_never_sends(self):
        self.manager.configure({"enabled": False})
        self.manager.tick()
        self.assertEqual(self.sends, [])
        self.assertEqual(self.manager.snapshot()["plans"][0]["off_hours"], 4)

    def test_manual_off_is_never_turned_back_on(self):
        state = self.read()
        state["power"] = False
        self.store.save(state)
        self.manager.tick()
        self.now += 4 * 3600
        self.manager.tick()
        self.assertEqual(self.sends, [])

    def test_handset_override_during_off_pauses_without_restoring(self):
        self.manager.tick()
        self.now += 60
        state = self.read()
        state.update(power=False, source="remote", updated_at=self.now)
        state.pop("automation_id")
        self.store.save(state)
        self.manager.tick()
        self.now += 5 * 3600
        self.manager.tick()
        self.assertEqual(self.sends, [False])
        self.assertGreater(self.manager.snapshot()["status"]["paused_until"], self.now)

    def test_pause_or_disable_restores_owned_off(self):
        for patch_value in (None, {"enabled": False}):
            with self.subTest(patch_value=patch_value):
                self.manager.configure({"enabled": True})
                self.manager.pause(0)
                with self.manager.locked() as data:
                    data["recovery_until"] = 0
                    self.manager.save(data)
                self.manager.tick()
                if patch_value:
                    self.manager.configure(patch_value)
                else:
                    self.manager.pause(24)
                self.manager.tick()
                self.assertTrue(self.read()["power"])

    def test_late_start_does_not_catch_up_off(self):
        self.now += 91
        self.manager.tick()
        self.assertEqual(self.sends, [])

    def test_worker_wakes_at_short_window_start_and_restoration_deadline(self):
        with self.manager.locked() as data:
            data["plans"][0]["windows"] = [{"start": self.now + 2, "end": self.now + 12}]
            data["last_tick"] = self.now
            self.manager.save(data)
        self.assertEqual(self.manager.check_delay(), 2)
        self.now += 2
        self.manager.tick()
        self.assertEqual(self.sends, [False])
        self.now += 8
        self.assertEqual(self.manager.check_delay(), 2)
        self.now += 2
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])

    def test_boundary_crossed_after_tick_is_checked_promptly(self):
        with self.manager.locked() as data:
            data["plans"][0]["windows"] = [{"start": self.now + 0.01, "end": self.now + 10.01}]
            data["last_tick"] = self.now
            self.manager.save(data)
        self.now += 0.02
        self.assertEqual(self.manager.check_delay(), 0.05)

    def test_restart_recovers_owned_off_without_repeating_it(self):
        self.manager.tick()
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        restored.tick()
        self.assertEqual(self.sends, [False])
        self.now += 4 * 3600
        restored.tick()
        self.assertEqual(self.sends, [False, True])

    def test_restore_retries_but_off_failure_does_not(self):
        self.manager.tick()
        self.now += 4 * 3600
        self.send_failure = True
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.now += 60
        self.send_failure = False
        self.manager.tick()
        self.assertEqual(self.sends, [False, True, True])
        self.assertTrue(self.read()["power"])

    def test_uncertain_off_is_not_replayed_and_restores_prior_on(self):
        self.send_failure = True
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False])
        self.assertTrue(self.read()["power"])
        self.now += 4 * 3600
        self.send_failure = False
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertFalse(self.manager.snapshot()["status"]["automation_off"])

    def test_short_manual_control_does_not_lose_uncertain_off_restoration(self):
        self.send_failure = True
        self.manager.tick()
        self.now += 60
        state = self.read()
        state.update(source="remote", updated_at=self.now, last_control="airflow", swing="on")
        self.store.save(state)
        self.send_failure = False
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertTrue(self.read()["power"])
        self.assertEqual(self.read()["swing"], "on")

    def test_crash_after_on_does_not_repeat_on_or_count_later_off(self):
        self.manager.tick()
        with self.manager.locked() as data:
            active = dict(data["active"])
        self.now += 3600
        self.send(self.store, True, self.read()["updated_at"], active["id"])
        self.now += 2 * 3600
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertEqual(self.manager.snapshot()["status"]["used_off_hours_today"], 1)

    def test_clock_rollback_restores_and_pauses(self):
        self.manager.tick()
        self.now -= 60
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertGreater(self.manager.snapshot()["status"]["paused_until"], self.now)

    def test_boot_without_synced_clock_blocks_off_and_does_not_erase_trusted_tick(self):
        self.clock_ready = False
        with self.manager.locked() as data:
            data["last_tick"] = self.now + 120
            self.manager.save(data)
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [])
        status = self.manager.snapshot()["status"]
        self.assertFalse(status["clock_ready"])
        self.assertIn("clock synchronization", status["message"])
        self.assertIsNone(status["paused_until"])
        self.assertEqual(status["last_tick"], self.now + 120)
        self.assertEqual([event["kind"] for event in status["events"]], ["clock_wait"])

    def test_first_sync_samples_corrected_time_before_deciding_off(self):
        def synchronize():
            self.now -= 120
            return True
        self.manager.clock_ready = synchronize
        self.manager.tick()
        self.assertEqual(self.sends, [])
        self.assertTrue(self.read()["power"])

    def test_unsynced_clock_restores_owned_off_immediately_even_before_deadline(self):
        self.manager.tick()
        self.clock_ready = False
        self.now -= 120
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        status = self.manager.snapshot()["status"]
        self.assertFalse(status["automation_off"])
        self.assertIsNone(status["paused_until"])
        self.assertEqual(status["events"][-1]["kind"], "on_sent")
        self.assertEqual(status["events"][-1]["reason"], "clock_not_ready")

    def test_first_sync_rechecks_dates_and_refreshes_without_late_off(self):
        self.clock_ready = False
        self.manager.tick()
        self.now += 86400
        tomorrow = energy_prices.local_date(self.now).isoformat()
        with self.manager.locked() as data:
            data["prices"][tomorrow] = rows_for_day(tomorrow)
            data["next_refresh"] = self.now + 7200
            self.manager.save(data)
        self.clock_ready = True
        self.manager.tick()
        with self.manager.locked() as data:
            self.assertEqual(data["next_refresh"], 0)
            self.assertEqual(data["plans"][0]["date"], tomorrow)
        self.assertEqual(self.sends, [])
        self.assertEqual(self.manager.snapshot()["status"]["events"][-1]["kind"], "clock_ready")

    def test_restore_with_stale_boot_clock_preserves_recovery_after_sync_and_restart(self):
        original = self.now
        self.manager.tick()
        self.clock_ready = False
        self.now -= 86400
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.now = original + 10
        self.clock_ready = True
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        restored.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertGreaterEqual(restored.snapshot()["status"]["recovery_until"], self.now + 7200)

    def test_pause_requested_with_stale_clock_keeps_full_duration_after_sync(self):
        original = self.now
        self.clock_ready = False
        self.now -= 86400
        self.manager.pause(24)
        self.manager.tick()
        self.clock_ready = True
        self.now = original
        self.manager.tick()
        self.assertGreaterEqual(self.manager.snapshot()["status"]["paused_until"], self.now + 86400)
        self.assertEqual(self.sends, [])

    def test_crash_after_untrusted_on_keeps_recovery_when_restart_is_already_synced(self):
        original = self.now
        self.manager.tick()
        self.clock_ready = False
        self.now -= 86400
        def send_then_crash(*args):
            self.send(*args)
            raise SystemExit("simulated process exit after controller save")
        self.manager.sender = send_then_crash
        with self.assertRaises(SystemExit):
            self.manager.tick()
        self.clock_ready = True
        self.now = original + 10
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        restored.tick()
        restored.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertGreaterEqual(restored.snapshot()["status"]["recovery_until"], self.now + 7200)

    def test_old_wall_retry_deadline_cannot_delay_owned_restore_with_untrusted_clock(self):
        self.manager.tick()
        with self.manager.locked() as data:
            data["active"]["retry_at"] = self.now + 3600
            self.manager.save(data)
        self.clock_ready = False
        self.now -= 86400
        self.send_failure = True
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.clock_ready = True
        self.now += 86400
        self.send_failure = False
        self.manager.tick()
        self.assertEqual(self.sends, [False, True, True])

    def test_price_download_waits_for_clock_without_mutating_cache(self):
        self.clock_ready = False
        before = self.manager.path.read_bytes()
        with patch.object(self.manager, "fetcher") as fetcher:
            self.manager.refresh(force=True)
        fetcher.assert_not_called()
        self.assertEqual(self.manager.path.read_bytes(), before)

    def test_refresh_cannot_clear_clock_pause_reason_or_command_failure(self):
        self.manager.tick()
        self.now -= 60
        self.send_failure = True
        self.manager.tick()
        self.manager.fetcher = lambda day, zone: rows_for_day(day)
        self.manager.refresh(force=True)
        status = self.manager.snapshot()["status"]
        self.assertIn("Clock moved backwards", status["pause_reason"])
        self.assertIn("Automatic ON failed", status["control_error"])
        self.assertIn("Automatic ON failed", status["message"])
        self.assertIsNone(status["last_error"])
        self.assertTrue(any(event["kind"] == "paused" for event in status["events"]))
        self.assertEqual(status["events"][-1]["kind"], "on_failed")

    def test_clock_pause_remains_visible_after_successful_restoration_and_price_refresh(self):
        self.manager.tick()
        self.now -= 60
        self.manager.tick()
        self.manager.fetcher = lambda day, zone: rows_for_day(day)
        self.manager.refresh(force=True)
        status = self.manager.snapshot()["status"]
        self.assertIn("Clock moved backwards", status["message"])
        self.manager.pause(0)
        self.assertIsNone(self.manager.snapshot()["status"]["pause_reason"])
        self.assertTrue(any("Clock moved backwards" in event["message"]
                            for event in self.manager.snapshot()["status"]["events"]))

    def test_late_skip_explained_and_logged_once_without_retrying(self):
        self.now += 91
        self.manager.tick()
        self.now += 5
        self.manager.tick()
        status = self.manager.snapshot()["status"]
        self.assertIn("Missed OFF window start", status["message"])
        self.assertEqual([event["kind"] for event in status["events"]], ["off_skipped"])
        self.assertIn("90 seconds", status["events"][0]["message"])
        self.assertEqual(self.sends, [])

    def test_event_history_survives_restart_and_is_bounded(self):
        for _ in range(105):
            self.manager.pause(0)
        restored = energy_manager.EnergyManager(self.store, clock=lambda: self.now, sender=self.send,
                                                clock_ready=lambda: self.clock_ready)
        events = restored.snapshot()["status"]["events"]
        self.assertEqual(len(events), 96)
        self.assertEqual(events[-1]["kind"], "resumed")

    def test_nonpower_manual_adjustment_restores_with_new_settings(self):
        self.manager.tick()
        self.now += 60
        state = self.read()
        state.update(temp=24, source="pi", updated_at=self.now)
        self.store.save(state)  # Non-power commands retain the durable ownership ID.
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])
        self.assertEqual(self.read()["temp"], 24)

    def test_explicit_resume_acknowledges_manual_update_before_worker_tick(self):
        self.manager.tick()
        self.now += 300
        state = self.read()
        state.update(power=False, source="pi", updated_at=self.now)
        state.pop("automation_id")
        self.store.save(state)
        self.manager.pause(24)
        self.manager.pause(0)
        self.manager.tick()
        self.assertIsNone(self.manager.snapshot()["status"]["paused_until"])
        self.assertEqual(self.sends, [False])
        self.assertFalse(self.read()["power"])

    def test_no_prices_and_negative_prices_leave_manual_state_alone(self):
        with self.manager.locked() as data:
            data.update(prices={}, plans=[])
            self.manager.save(data)
        self.manager.tick()
        self.assertEqual(self.sends, [])

    def test_cross_midnight_recovery_skips_adjacent_next_day_peak(self):
        first_start, midnight = energy_prices.day_bounds("2026-10-13")
        self.now = midnight - 3600
        with self.manager.locked() as data:
            data["plans"] = [
                {"date": "2026-10-13", "policy": "normal", "off_hours": 4,
                 "windows": [{"start": self.now, "end": midnight}]},
                {"date": "2026-10-14", "policy": "normal", "off_hours": 4,
                 "windows": [{"start": midnight, "end": midnight + 4 * 3600}]}]
            self.manager.save(data)
        self.manager.tick()
        self.now = midnight
        self.manager.tick()
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])

    def test_downtime_across_midnight_counts_against_each_day(self):
        _, midnight = energy_prices.day_bounds("2026-10-13")
        self.now = midnight - 3600
        with self.manager.locked() as data:
            data["plans"] = [{"date": "2026-10-13", "policy": "normal", "off_hours": 4,
                              "windows": [{"start": self.now, "end": midnight}]}]
            self.manager.save(data)
        self.manager.tick()
        self.now = midnight + 2 * 3600
        self.manager.tick()
        with self.manager.locked() as data:
            self.assertEqual(data["used_seconds"]["2026-10-13"], 3600)
            self.assertEqual(data["used_seconds"]["2026-10-14"], 7200)
        self.now += 2 * 3600
        self.manager.tick()
        self.assertEqual(self.sends, [False, True])

    def test_incomplete_history_never_activates_expensive_limits(self):
        self.assertIsNone(self.manager.snapshot()["plans"][0]["weekly_average"])
        self.assertEqual(self.manager.snapshot()["plans"][0]["policy"], "normal")

    def test_refresh_weekly_average_is_target_relative_and_dst_weighted(self):
        today = dt.date(2026, 10, 26)
        self.now = energy_prices.day_bounds(today)[0] + 8 * 3600
        prices = {dt.date(2026, 10, 25): 10, today: 20, today + dt.timedelta(days=1): 30}
        calls = []
        def fetch(day, zone):
            calls.append((day, zone))
            return rows_for_day(day, prices.get(day, 1))
        self.manager.fetcher = fetch
        self.manager.refresh(force=True)
        plans = {plan["date"]: plan for plan in self.manager.snapshot()["plans"]}
        # Oct 25 has 25 elapsed hours; both baselines contain that longer day.
        self.assertAlmostEqual(plans["2026-10-26"]["weekly_average"], (144 + 250) / 169)
        self.assertAlmostEqual(plans["2026-10-27"]["weekly_average"], (120 + 250 + 480) / 169)
        self.assertEqual(len(calls), 9)
        self.assertTrue(all(zone == "SE3" for _, zone in calls))
        self.assertEqual(self.sends, [])

    def test_refresh_missing_tomorrow_preserves_valid_today(self):
        cached = self.manager.snapshot()["plans"][0]["hours"]
        today = energy_prices.local_date(self.now)
        def fetch(day, zone):
            if day > today:
                raise RuntimeError("Tomorrow has not been published")
            if day == today:
                return [{key: row[key] for key in ("start", "end", "price")} for row in cached]
            return rows_for_day(day)
        self.manager.fetcher = fetch
        self.manager.refresh(force=True)
        plans = self.manager.snapshot()["plans"]
        self.assertEqual([plan["date"] for plan in plans], [today.isoformat()])
        self.assertEqual([{key: row[key] for key in ("start", "end", "price")}
                          for row in plans[0]["hours"]],
                         [{key: row[key] for key in ("start", "end", "price")} for row in cached])
        self.assertEqual(self.sends, [])

    def test_refresh_outage_keeps_cached_today_and_plan(self):
        before = self.manager.snapshot()["plans"][0]
        def unavailable(day, zone):
            raise RuntimeError("Provider unavailable")
        self.manager.fetcher = unavailable
        self.manager.refresh(force=True)
        after = self.manager.snapshot()
        self.assertEqual(after["plans"], [before])
        self.assertIn("unavailable", after["status"]["last_error"])
        self.assertEqual(self.sends, [])

    def test_zone_change_clears_old_cache_and_plans(self):
        self.assertTrue(self.manager.snapshot()["plans"])
        self.manager.configure({"zone": "SE2"})
        with self.manager.locked() as data:
            self.assertEqual(data["prices"], {})
            self.assertEqual(data["plans"], [])
            self.assertEqual(data["next_refresh"], 0)
        self.manager.tick()
        self.assertEqual(self.sends, [])

    def test_zone_change_discards_in_flight_old_zone_refresh(self):
        started, release = threading.Event(), threading.Event()
        calls, errors = [], []
        def fetch(day, zone):
            calls.append(zone)
            if not started.is_set():
                started.set()
                if not release.wait(5):
                    raise RuntimeError("Test did not release fetch")
            return rows_for_day(day)
        self.manager.fetcher = fetch
        def refresh():
            try:
                self.manager.refresh(force=True)
            except Exception as error:
                errors.append(error)
        worker = threading.Thread(target=refresh)
        worker.start()
        try:
            self.assertTrue(started.wait(2))
            self.manager.configure({"zone": "SE1"})
        finally:
            release.set()
            worker.join(5)
        self.assertFalse(worker.is_alive())
        self.assertEqual(errors, [])
        self.assertTrue(calls)
        self.assertTrue(all(zone == "SE3" for zone in calls))
        with self.manager.locked() as data:
            self.assertEqual(data["config"]["zone"], "SE1")
            self.assertEqual(data["prices"], {})
            self.assertEqual(data["plans"], [])
            self.assertEqual(data["next_refresh"], 0)
        self.assertEqual(self.sends, [])

    def test_paused_with_no_owned_off_never_sends(self):
        self.manager.pause(24)
        self.manager.tick()
        self.now += 4 * 3600
        self.manager.tick()
        self.assertEqual(self.sends, [])
        self.assertTrue(self.read()["power"])

    def test_config_rejects_bad_types_and_preserves_saved_file(self):
        before = self.manager.path.read_bytes()
        for invalid in ({"enabled": "true"}, {"normal_hours": True}, {"zone": "SE5"},
                        {"expensive_day_multiplier": float("nan")}, {"minimum_price": float("inf")},
                        {"normal_hours": 1}, {"unknown": 5}):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                self.manager.configure(invalid)
        self.assertEqual(before, self.manager.path.read_bytes())

    def test_automatic_compare_and_send_cancels_manual_race(self):
        with patch.object(controller, "transmit_state") as transmit:
            self.assertIsNone(controller.automatic_power(self.store, False, -1, "id"))
            transmit.assert_not_called()
            previous = self.read()
            state = controller.automatic_power(self.store, False, previous["updated_at"], "id")
            self.assertEqual(state["automation_id"], "id")
            transmit.assert_called_once()

    def test_failed_transmission_does_not_change_saved_settings(self):
        previous = self.read()
        with patch.object(controller, "transmit_state", side_effect=RuntimeError("fail")):
            with self.assertRaises(RuntimeError):
                controller.automatic_power(self.store, False, previous["updated_at"], "id")
        self.assertEqual(previous, self.read())

    def test_cli_adjustment_keeps_owned_restore_but_explicit_off_cancels_it(self):
        state = self.read()
        state.update(power=False, source="scheduler", automation_id="owned")
        self.store.save(state)
        with patch.object(controller, "StateStore", return_value=self.store), \
                patch.object(controller, "transmit_state"), redirect_stdout(io.StringIO()):
            controller.execute(argparse.Namespace(command="temperature", value=24, dry_run=False, device=None))
            self.assertEqual(self.read()["automation_id"], "owned")
            self.assertFalse(self.read()["power"])
            controller.execute(argparse.Namespace(command="off", dry_run=False, device=None))
            self.assertNotIn("automation_id", self.read())

    def test_handset_short_packet_keeps_owner_but_full_off_cancels_it(self):
        state = dict(controller.initial_state(), automation_id="owned", updated_at=1)
        short = toshiba.describe_packet(toshiba.encode_swing("on"))
        observed = controller.observe(state, [short], 2)
        self.assertEqual(observed["automation_id"], "owned")
        observed = controller.observe(observed, [toshiba.describe_packet(toshiba.BASE)], 3)
        self.assertNotIn("automation_id", observed)


if __name__ == "__main__":
    unittest.main()
