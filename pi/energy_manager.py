"""Persistent price scheduling. Only the API's explicit worker may transmit IR."""
from contextlib import contextmanager
from datetime import timedelta
import json
import math
import os
from pathlib import Path
import tempfile
import threading
import time
import uuid

import controller
import energy_clock
import energy_prices
import energy_planner


DEFAULT_CONFIG = {
    "enabled": False, "zone": "SE3", "normal_hours": 4,
    "normal_consecutive_hours": 4, "split_peak_enabled": True,
    "split_peak_hours": 8, "min_recovery_hours": 2,
    "expensive_day_enabled": True, "expensive_day_multiplier": 1.5,
    "expensive_hours": 12, "expensive_consecutive_hours": 6,
    "minimum_price": 0.0,
}


def validate_config(config):
    if not isinstance(config, dict) or set(config) - set(DEFAULT_CONFIG):
        raise ValueError("Unknown energy setting")
    value = dict(DEFAULT_CONFIG, **config)
    for key in ("enabled", "split_peak_enabled", "expensive_day_enabled"):
        if type(value[key]) is not bool:
            raise ValueError(key + " must be boolean")
    if value["zone"] not in ("SE1", "SE2", "SE3", "SE4"):
        raise ValueError("Choose SE1, SE2, SE3 or SE4")
    bounds = {"normal_hours": (0, 24), "normal_consecutive_hours": (0.25, 12),
              "split_peak_hours": (0, 24), "min_recovery_hours": (0.25, 6),
              "expensive_hours": (0, 24), "expensive_consecutive_hours": (0.25, 12)}
    for key, (low, high) in bounds.items():
        hours = value[key]
        if (type(hours) not in (int, float) or not low <= hours <= high
                or not math.isfinite(hours) or hours * 4 != int(hours * 4)):
            raise ValueError("%s must be from %s to %s hours in quarter-hour steps" % (key, low, high))
    for key, low, high in (("expensive_day_multiplier", 1.01, 10),
                           ("minimum_price", -10, 20)):
        number = value[key]
        if type(number) not in (int, float) or not low <= number <= high or not math.isfinite(number):
            raise ValueError("%s must be between %s and %s" % (key, low, high))
    if value["normal_hours"] and value["normal_consecutive_hours"] > value["normal_hours"]:
        raise ValueError("Consecutive hours cannot exceed the daily total")
    if value["expensive_hours"] and value["expensive_consecutive_hours"] > value["expensive_hours"]:
        raise ValueError("Expensive-day consecutive hours cannot exceed its total")
    if value["split_peak_hours"] < value["normal_hours"] or value["expensive_hours"] < value["normal_hours"]:
        raise ValueError("Expanded totals must be at least the normal total")
    if value["expensive_consecutive_hours"] < value["normal_consecutive_hours"]:
        raise ValueError("Expensive-day consecutive limit must be at least the normal limit")
    return value


class EnergyManager:
    def __init__(self, store, fetcher=None, sender=None, clock=None, clock_ready=None):
        self.store = store
        self.path = store.directory / "energy.json"
        self.lock = threading.RLock()
        self.fetcher = fetcher or energy_prices.fetch_day
        self.sender = sender or controller.automatic_power
        self.clock = clock or time.time
        self.clock_ready = clock_ready or energy_clock.system_clock_ready
        self._waiting_for_clock = False
        self._untrusted_retry_at = 0
        try:
            self.boot_id = Path("/proc/sys/kernel/random/boot_id").read_text().strip()
        except OSError:
            self.boot_id = None
        self.stop_event = threading.Event()
        self.worker = None
        with self.locked() as data:
            if not self.path.exists():
                with self.store.locked() as state:
                    data["last_observed_update"] = state.get("updated_at", 0)
                self.save(data)
            elif data.get("price_interval_seconds") != 900:
                # Old cache rows are averages, so expanding them would invent
                # quarter prices. Refetch instead, retaining durable ownership,
                # elapsed accounting, configuration and all manual overrides.
                data.update(prices={}, plans=[], next_refresh=0, last_refresh=None,
                            price_interval_seconds=900, price_cache_migrating=True)
                data["price_generation"] = data.get("price_generation", 0) + 1
                data["last_error"] = "Refreshing native quarter-hour prices after the price-resolution upgrade"
                self._event(data, "price_resolution_changed",
                            "Hourly-average price cache invalidated; native quarter-hour prices requested")
                self.save(data)

    @contextmanager
    def locked(self):
        with self.lock, (self.store.directory / "energy.lock").open("a+") as lock:
            if controller.fcntl:
                controller.fcntl.flock(lock, controller.fcntl.LOCK_EX)
            try:
                data = json.loads(self.path.read_text()) if self.path.exists() else {
                    "config": dict(DEFAULT_CONFIG), "prices": {}, "plans": [],
                    "active": None, "used_seconds": {}, "skipped": [],
                    "paused_until": None, "last_refresh": None, "next_refresh": 0,
                    "last_error": None, "recovery_until": 0,
                    "last_observed_update": 0, "last_tick": None,
                    "price_generation": 0,
                    "price_interval_seconds": 900, "price_cache_migrating": False,
                }
                data.setdefault("pause_reason", None)
                data.setdefault("control_error", None)
                data.setdefault("events", [])
                data.setdefault("recovery_needs_sync", False)
                data.setdefault("pause_needs_sync", 0)
                data.setdefault("price_cache_migrating", False)
                yield data
            finally:
                if controller.fcntl:
                    controller.fcntl.flock(lock, controller.fcntl.LOCK_UN)

    def save(self, data):
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8",
                                         dir=str(self.store.directory), delete=False) as out:
            temporary = Path(out.name)
            json.dump(data, out, allow_nan=False)
            out.write("\n")
            out.flush()
            os.fsync(out.fileno())
        try:
            os.chmod(temporary, 0o600)
            os.replace(str(temporary), str(self.path))
        finally:
            if temporary.exists():
                temporary.unlink()

    def _event(self, data, kind, message, **details):
        """Append order survives clock corrections; never include private state."""
        data["events"].append(dict(at=self.clock(), monotonic=time.monotonic(), boot_id=self.boot_id,
                                   kind=kind, message=message, **details))
        data["events"] = data["events"][-96:]

    def _pause(self, data, now, reason):
        data["paused_until"] = now + 86400
        data["pause_reason"] = reason
        data["pause_needs_sync"] = 86400 if self._waiting_for_clock else 0
        self._event(data, "paused", reason)

    def _plans(self, data):
        today = energy_prices.local_date(self.clock())
        plans = []
        for day in (today, today + timedelta(days=1)):
            rows = data["prices"].get(day.isoformat())
            if not rows:
                continue
            history = [data["prices"].get((day - timedelta(days=n)).isoformat()) for n in range(1, 8)]
            weekly = None
            if all(history):
                combined = [row for previous in history for row in previous]
                weekly = sum(row["price"] * (row["end"] - row["start"]) for row in combined) / sum(
                    row["end"] - row["start"] for row in combined)
            plan = energy_planner.plan_day(rows, data["config"], weekly)
            plan["date"] = day.isoformat()
            plans.append(plan)
        data["plans"] = plans

    def refresh(self, force=False):
        """Fetch outside locks; a missing tomorrow never invalidates today's cache."""
        if not self.clock_ready():
            return
        now = self.clock()
        today = energy_prices.local_date(now)
        with self.locked() as data:
            if not force and now < data["next_refresh"]:
                return
            zone = data["config"]["zone"]
            generation = data.get("price_generation", 0)
            dates = [today - timedelta(days=n) for n in range(7, -2, -1)]
            needed = [day for day in dates if force or day >= today or day.isoformat() not in data["prices"]]
            data["next_refresh"] = now + 1800
            self.save(data)
        loaded, errors = {}, {}
        for day in needed:
            try:
                rows = self.fetcher(day, zone)
                if day >= today and (not rows or any(
                        row["end"] - row["start"] != 900 or
                        row.get("source_interval_seconds", row["end"] - row["start"]) != 900
                        for row in rows)):
                    raise energy_prices.PriceDataError("Current schedules require native quarter-hour prices")
                loaded[day.isoformat()] = rows
            except Exception:
                errors[day.isoformat()] = "Price feed unavailable or incomplete for " + day.isoformat()
        with self.locked() as data:
            if data["config"]["zone"] != zone or data.get("price_generation", 0) != generation:
                return
            allowed = {day.isoformat() for day in dates}
            data["prices"] = {key: rows for key, rows in data["prices"].items() if key in allowed}
            data["prices"].update(loaded)
            if today.isoformat() in loaded:
                data["price_cache_migrating"] = False
            data["last_refresh"] = now
            data["last_error"] = errors.get(today.isoformat())
            if data["last_error"] is None and any(key < today.isoformat() for key in errors):
                data["last_error"] = "Seven-day history incomplete; expensive-day expansion unavailable"
            data["used_seconds"] = {key: seconds for key, seconds in data["used_seconds"].items() if key in allowed}
            data["skipped"] = [end for end in data["skipped"] if end > now]
            self._plans(data)
            self.save(data)

    def configure(self, patch):
        if not isinstance(patch, dict):
            raise ValueError("Supply energy settings")
        with self.locked() as data:
            config = validate_config(dict(data["config"], **patch))
            if config["zone"] != data["config"]["zone"]:
                data.update(prices={}, plans=[], next_refresh=0)
                data["price_generation"] = data.get("price_generation", 0) + 1
            data["config"] = config
            self._plans(data)
            self._event(data, "configured", "Price-control settings saved")
            self.save(data)
        return self.snapshot()

    def pause(self, hours=24, reason="Paused by user"):
        if type(hours) not in (int, float) or not 0 <= hours <= 48 or not math.isfinite(hours):
            raise ValueError("Pause must be from 0 to 48 hours")
        ready = self.clock_ready()
        with self.locked() as data:
            data["paused_until"] = self.clock() + hours * 3600 if hours else None
            data["pause_reason"] = reason if hours else None
            data["pause_needs_sync"] = hours * 3600 if hours and not ready else 0
            self._event(data, "paused" if hours else "resumed", reason if hours else "Automation resumed by user")
            if not hours:
                # Explicit Resume acknowledges controls that may have arrived
                # since the last worker tick, so they do not re-pause it.
                with self.store.locked() as state:
                    data["last_observed_update"] = state.get("updated_at", 0)
            self.save(data)
        return self.snapshot()

    def snapshot(self):
        clock_ready = self.clock_ready()
        now = self.clock()
        today = energy_prices.local_date(now).isoformat()
        with self.locked() as data:
            config, active = data["config"], data["active"]
            if active:
                message = ("OFF result uncertain; restore by " if active.get("uncertain") else
                           "Automatic OFF command; resume by ") + energy_prices.local_iso(active["deadline"])
            elif not config["enabled"]:
                message = "Disabled; schedule preview only"
            elif (data["paused_until"] or 0) > now:
                message = "Paused until " + energy_prices.local_iso(data["paused_until"])
                if data["pause_reason"]:
                    message += ": " + data["pause_reason"]
            elif not clock_ready:
                message = "Waiting for Pi clock synchronization; automatic shutoffs blocked"
            elif not any(plan["date"] == today for plan in data["plans"]):
                message = "Waiting for validated prices; no automatic shutoffs"
            else:
                message = "Automatic price schedule enabled"
                plan = next((item for item in data["plans"] if item["date"] == today), {})
                window = next((item for item in plan.get("windows", [])
                               if item["start"] <= now < item["end"]), None)
                if window:
                    if now < data["recovery_until"]:
                        message = "Recovery until " + energy_prices.local_iso(data["recovery_until"]) + "; no new automatic OFF"
                    elif window["end"] in data["skipped"]:
                        message = "This OFF window was skipped; no OFF retry"
                    elif now - window["start"] > 90:
                        message = "Missed OFF window start; no late shutoff"
            if data["control_error"]:
                message += ". " + data["control_error"]
            return {"config": dict(config), "plans": data["plans"], "status": {
                "message": message, "automation_off": bool(active),
                "paused_until": data["paused_until"], "last_error": data["last_error"],
                "last_refresh": data["last_refresh"], "used_off_hours_today": data["used_seconds"].get(today, 0) / 3600,
                "recovery_until": data["recovery_until"], "last_tick": data["last_tick"],
                "clock_ready": clock_ready, "pause_reason": data["pause_reason"],
                "control_error": data["control_error"], "events": list(data["events"]),
                "price_interval_seconds": 900, "price_cache_migrating": data["price_cache_migrating"],
            }, "source": {"name": "Elprisetjustnu / ENTSO-E", "url": energy_prices.SOURCE_URL,
                "currency": "SEK/kWh", "timezone": "Europe/Stockholm",
                "interval_seconds": 900,
                "note": "Spot prices exclude VAT, energy tax and supplier fees. Last known IR settings; no appliance feedback."}}

    def _account(self, data, active, until):
        cursor = active["accounted_at"]
        while cursor < until:
            day = energy_prices.local_date(cursor)
            boundary = energy_prices.day_bounds(day)[1]
            end = min(boundary, until)
            key = day.isoformat()
            data["used_seconds"][key] = data["used_seconds"].get(key, 0) + end - cursor
            cursor = end
        active["accounted_at"] = max(active["accounted_at"], until)

    def tick(self):
        """Called with the API command lock. Network I/O is never done here."""
        # The first-sync marker may appear alongside a large wall-time step.
        # Sample wall time after readiness, so the first trusted tick is fresh.
        clock_ready = self.clock_ready()
        now = self.clock()
        today = energy_prices.local_date(now).isoformat()
        with self.locked() as data:
            config = data["config"]
            if not clock_ready:
                if not self._waiting_for_clock:
                    self._event(data, "clock_wait", "Waiting for Pi clock synchronization; automatic shutoffs blocked")
                self._waiting_for_clock = True
            elif self._waiting_for_clock:
                self._waiting_for_clock = False
                self._event(data, "clock_ready", "Pi clock synchronized; schedule dates rechecked")
                self._plans(data)
                data["next_refresh"] = 0
            if clock_ready and data["last_tick"] is not None and now < data["last_tick"] - 2:
                self._pause(data, now, "Clock moved backwards; automation paused for 24 hours")
            if clock_ready:
                # Relative safety intervals created with a stale boot clock
                # start conservatively from the first trusted wall time.
                if data["recovery_needs_sync"]:
                    data["recovery_until"] = max(data["recovery_until"], now + config["min_recovery_hours"] * 3600)
                    data["recovery_needs_sync"] = False
                if data["pause_needs_sync"]:
                    data["paused_until"] = max(data["paused_until"] or 0, now + data["pause_needs_sync"])
                    data["pause_needs_sync"] = 0
            with self.store.locked() as state:
                state = dict(state)
            active = data["active"]
            if clock_ready and active and active.pop("retry_needs_sync", False):
                active.pop("retry_at", None)
            # Resolve a crash between sending OFF and saving the send result.
            if active and state.get("automation_id") != active["id"]:
                if (active["pending"] and state.get("updated_at", 0) != active["expected"] and state.get("power") and
                        state.get("last_control") in ("airflow", "swing", "fix")):
                    # A short control does not prove an uncertain OFF was undone.
                    # Keep bounded restoration, applying the new airflow settings.
                    active["expected"] = state.get("updated_at", 0)
                    self._pause(data, now, "Manual airflow control paused automation")
                if active["pending"] and state.get("updated_at", 0) == active["expected"]:
                    # IR may have left the transmitter before saving failed.
                    # Keep the original deadline and restore the known prior ON;
                    # never replay the uncertain OFF after a restart.
                    if active["window_end"] not in data["skipped"]:
                        data["skipped"].append(active["window_end"])
                    active["uncertain"] = True
                else:
                    if state.get("updated_at", 0) != data["last_observed_update"]:
                        self._pause(data, now, "Manual power or mode control cancelled automatic restoration")
                    self._event(data, "ownership_released", "Automatic restoration ownership released")
                    data["control_error"] = None
                    data["active"] = active = None
            elif active and state.get("power"):
                # ON completed before a crash while clearing the durable intent.
                self._account(data, active, min(now, state["updated_at"]))
                data["recovery_until"] = max(data["recovery_until"],
                    state["updated_at"] + config["min_recovery_hours"] * 3600)
                data["active"] = active = None
            if state.get("source") != "scheduler" and state.get("updated_at", 0) > data["last_observed_update"]:
                self._pause(data, now, "Manual control paused automation for 24 hours")
            data["last_observed_update"] = state.get("updated_at", 0)
            plan = next((item for item in data["plans"] if item["date"] == today), None)
            window = next((item for item in (plan or {}).get("windows", []) if item["start"] <= now < item["end"]), None)
            enabled = config["enabled"] and (data["paused_until"] or 0) <= now and clock_ready
            if active:
                # Off duration is accounted by local day, including across restart.
                self._account(data, active, now)
                if not active.get("uncertain"):
                    active["pending"] = False
                cap = config["expensive_consecutive_hours"] if active["policy"] == "expensive" else config["normal_consecutive_hours"]
                active["deadline"] = min(active["deadline"], active["started_at"] + cap * 3600)
                migration_hold = data["price_cache_migrating"] and plan is None
                limit_key = ("expensive_hours" if active["policy"] == "expensive" else
                             "split_peak_hours" if active["policy"] == "split_peak" else "normal_hours")
                daily_cap = (config[limit_key] if migration_hold else (plan or {}).get("off_hours", 0)) * 3600
                # Cache migration alone must not abandon a bounded OFF already
                # owned by the scheduler. A fresh plan may shorten it; neither
                # migration nor a new plan may extend the original deadline.
                stop = (active.get("restore_required", False) or not enabled or (not window and not migration_hold) or active["zone"] != config["zone"] or
                        active["date"] != today or now >= active["deadline"] or
                        data["used_seconds"].get(today, 0) >= daily_cap)
                retry_ready = (now >= active.get("retry_at", 0) if clock_ready else
                               time.monotonic() >= self._untrusted_retry_at)
                if stop and retry_ready:
                    active["restore_required"] = True
                    if not clock_ready:
                        # Survive ON succeeding just before the process exits.
                        data["recovery_needs_sync"] = True
                    self.save(data)  # Persist accounting before attempting restoration.
                    try:
                        result = self.sender(self.store, True, state.get("updated_at", 0), active["id"])
                        if result is None:
                            self._pause(data, now, "Settings changed before automatic restoration; manual control wins")
                        else:
                            data["last_observed_update"] = result["updated_at"]
                            data["control_error"] = None
                            self._event(data, "on_sent", "Automatic ON transmission completed; appliance response unconfirmed",
                                        reason="window_finished" if enabled else
                                        "clock_not_ready" if not clock_ready else data["pause_reason"] or "automation_disabled")
                        data["recovery_until"] = now + config["min_recovery_hours"] * 3600
                        data["recovery_needs_sync"] = not clock_ready
                        data["active"] = None
                    except Exception:
                        # ON is idempotent and may retry to avoid leaving an owned OFF.
                        active["retry_at"] = now + 60
                        active["retry_needs_sync"] = not clock_ready
                        if not clock_ready:
                            self._untrusted_retry_at = time.monotonic() + 60
                        data["control_error"] = "Automatic ON failed; retrying restoration in one minute"
                        self._event(data, "on_failed", data["control_error"])
                if clock_ready:
                    data["last_tick"] = now
                self.save(data)
                return
            # Never catch up old OFF events after a restart, pause or network outage.
            if (enabled and window and state.get("power") and window["end"] not in data["skipped"]
                    and now - window["start"] <= 90 and now >= data["recovery_until"]):
                used = data["used_seconds"].get(today, 0)
                remaining = plan["off_hours"] * 3600 - used
                cap = config["expensive_consecutive_hours"] if plan["policy"] == "expensive" else config["normal_consecutive_hours"]
                deadline = min(window["end"], now + cap * 3600, now + remaining)
                if deadline > now:
                    active = {"id": str(uuid.uuid4()), "pending": True,
                              "expected": state.get("updated_at", 0), "started_at": now,
                              "accounted_at": now, "deadline": deadline, "window_end": window["end"],
                              "date": today, "zone": config["zone"], "policy": plan["policy"]}
                    data["active"] = active
                    self._event(data, "off_intent", "Scheduled OFF transmission starting", window_start=window["start"], window_end=window["end"])
                    self.save(data)  # Intent survives a process crash around the IR send.
                    try:
                        result = self.sender(self.store, False, active["expected"], active["id"])
                        if result is None:
                            data["active"] = None
                            self._pause(data, now, "Settings changed before automatic OFF; manual control wins")
                        else:
                            active["pending"] = False
                            data["last_observed_update"] = result["updated_at"]
                            data["control_error"] = None
                            self._event(data, "off_sent", "Automatic OFF transmission completed; appliance response unconfirmed",
                                        window_start=window["start"], window_end=window["end"], restore_by=deadline)
                    except Exception:
                        # Even a failed tool call may have sent IR before failing.
                        # Preserve the bounded restoration intent, without retrying OFF.
                        active["uncertain"] = True
                        data["skipped"].append(window["end"])
                        data["control_error"] = "Automatic OFF result uncertain; no OFF retry, prior ON will be restored by the deadline"
                        self._event(data, "off_uncertain", data["control_error"], window_end=window["end"])
            elif enabled and window:
                reason = ("Last-known power is OFF" if not state.get("power") else
                          "An earlier OFF attempt was uncertain" if window["end"] in data["skipped"] else
                          "The OFF window start was missed by more than 90 seconds" if now - window["start"] > 90 else
                          "The minimum recovery period is still active")
                # Keep one durable decision per reason/window, rather than every five seconds.
                if not any(item.get("kind") == "off_skipped" and item.get("window_end") == window["end"]
                           and item.get("message") == reason for item in data["events"]):
                    self._event(data, "off_skipped", reason, window_start=window["start"], window_end=window["end"])
            if clock_ready:
                data["last_tick"] = now
            self.save(data)

    def check_delay(self):
        """Wake at a known boundary instead of overshooting it by five seconds."""
        with self.locked() as data:
            now = self.clock()
            boundaries = [row[key] for plan in data["plans"] for row in plan["windows"]
                          for key in ("start", "end") if row[key] > (data["last_tick"] or now)]
            if data["active"]:
                boundaries.append(data["active"]["deadline"])
            return max(0.05, min([5.0] + [boundary - now for boundary in boundaries]))

    def start(self, command_lock):
        if self.worker:
            return
        def run():
            # Transmission checks run independently of slow/missing price downloads.
            next_fetch = 0
            fetch_thread = None
            while not self.stop_event.is_set():
                delay = 5
                try:
                    with command_lock:
                        self.tick()
                    if (self.clock_ready() and time.monotonic() >= next_fetch and
                            (fetch_thread is None or not fetch_thread.is_alive())):
                        fetch_thread = threading.Thread(target=self.refresh, daemon=True, name="electricity-prices")
                        fetch_thread.start()
                        next_fetch = time.monotonic() + 15
                    delay = self.check_delay()
                except Exception:
                    # Never log private state; an owned OFF remains durable for recovery.
                    print("Price scheduler error; checking again shortly", flush=True)
                self.stop_event.wait(delay)
        self.worker = threading.Thread(target=run, daemon=True, name="price-scheduler")
        self.worker.start()

    def stop(self):
        self.stop_event.set()
        if self.worker:
            self.worker.join(timeout=15)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("command", choices=("status", "refresh"))
    args = parser.parse_args()
    manager = EnergyManager(controller.StateStore())
    if args.command == "refresh":
        manager.refresh(force=True)
    print(json.dumps(manager.snapshot(), indent=2))
