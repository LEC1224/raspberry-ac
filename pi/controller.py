"""Saved Toshiba settings, continuous learning and kernel IR transmission."""
from contextlib import contextmanager
import json
import os
from pathlib import Path
import select
import signal
import subprocess
import tempfile
import time
try:
    import fcntl
except ImportError:
    fcntl = None  # Pure state/protocol tests can also run on Windows.

import ac_ir
import toshiba


def initial_state():
    return {"power": False, "mode": "heat", "temp": 23, "fan": "auto",
            "boost": "normal", "filter": False, "swing": None, "model": 0,
            "template": toshiba.BASE.hex(), "source": "fallback",
            "updated_at": 0, "last_seen_at": None}


class StateStore:
    def __init__(self, directory=None):
        self.directory = Path(directory or os.environ.get(
            "RASPBERRY_AC_STATE_DIR", str(Path.home() / ".local/state/raspberry-ac")))
        self.directory.mkdir(parents=True, exist_ok=True)
        self.path = self.directory / "state.json"

    @contextmanager
    def locked(self):
        with (self.directory / "state.lock").open("a+") as lock:
            if fcntl:
                fcntl.flock(lock, fcntl.LOCK_EX)
            try:
                state = json.loads(self.path.read_text()) if self.path.exists() else initial_state()
                yield state
            finally:
                if fcntl:
                    fcntl.flock(lock, fcntl.LOCK_UN)

    def save(self, state):
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8",
                                         dir=str(self.directory), delete=False) as out:
            temporary = Path(out.name)
            json.dump(state, out, indent=2)
            out.write("\n")
            out.flush()
            os.fsync(out.fileno())
        try:
            os.chmod(temporary, 0o600)
            os.replace(str(temporary), str(self.path))
        finally:
            if temporary.exists():
                temporary.unlink()


def observe(previous, packets, received_at):
    """OFF remembers the prior mode; swing-only packets do not reset temperature."""
    state = dict(previous)
    if received_at <= state.get("updated_at", 0):
        return state  # Ignore delayed old packets and the sender's own echo.
    last = None
    power_packet = False
    for packet in packets:
        if packet["hex"] == last:
            continue
        last = packet["hex"]
        state["model"] = packet["model"]
        if packet["type"] == "state":
            power_packet = True
            for key in ("power", "temp", "fan", "boost", "filter", "template"):
                state[key] = packet[key]
            if packet["mode"] is not None:
                state["mode"] = packet["mode"]
        else:
            action = packet["swing"]
            if action in ("on", "off"):
                state["swing"] = action
            elif action == "toggle" and state.get("swing") in ("on", "off"):
                state["swing"] = "off" if state["swing"] == "on" else "on"
            else:
                state["swing"] = None
    state.update(source="remote", updated_at=received_at, last_seen_at=received_at)
    state["last_control"] = "settings" if power_packet else "airflow"
    if power_packet:
        state.pop("automation_id", None)
    return state


def label(packets):
    parts = []
    last = None
    for p in packets:
        if p["hex"] == last:
            continue
        last = p["hex"]
        if p["type"] == "swing":
            parts.append("SWING " + p["swing"].upper())
        else:
            parts.append("%s %dC FAN %s %s" %
                         ((p["mode"] or "off").upper(), p["temp"],
                          p["fan"].upper(), p["boost"].upper()))
    return "; ".join(parts)


def listen(args, continuous=False):
    store = StateStore()
    directory = args.directory if not continuous else Path.home() / "raspberry-ac/captures/remote"
    directory.mkdir(parents=True, exist_ok=continuous)
    if not continuous:
        (directory / "listener.pid").write_text(str(os.getpid()) + "\n")
    with store.locked() as state:
        if not store.path.exists():
            store.save(state)
    device = ac_ir.select_device("receive", getattr(args, "device", None))
    receiver = subprocess.Popen(["ir-ctl", "--device=" + device, "--receive", "--mode2",
                                 "--timeout=500000"], stdout=subprocess.PIPE,
                                stderr=subprocess.PIPE, bufsize=0,
                                env=dict(os.environ, LC_ALL="C"))
    stopped = [False]
    def stop(signum, frame):
        stopped[0] = True
    old_signals = {sig: signal.signal(sig, stop) for sig in (signal.SIGINT, signal.SIGTERM)}
    assembler = toshiba.CommandAssembler()
    buffer = b""
    accepted = []
    count = 0
    deadline = float("inf") if continuous else time.monotonic() + args.seconds
    print("Listening for Toshiba commands; pause at least one second between presses.", flush=True)
    try:
        while not stopped[0] and time.monotonic() < deadline:
            ready, _, _ = select.select([receiver.stdout], [], [], 0.25)
            if not ready:
                if receiver.poll() is not None:
                    raise ValueError("IR receiver exited unexpectedly")
                continue
            chunk = os.read(receiver.stdout.fileno(), 65536)
            if not chunk:
                raise ValueError("IR receiver stopped producing data")
            buffer += chunk
            while b"\n" in buffer:
                line, buffer = buffer.split(b"\n", 1)
                completed = assembler.feed(line.decode("ascii") + "\n", time.time())
                if completed is None:
                    continue
                raw, started_at = completed
                stamp = time.strftime("%Y%m%d-%H%M%S", time.localtime(started_at))
                name = stamp + "-%06d" % int(started_at % 1 * 1000000)
                path = directory / (name + ".mode2")
                try:
                    packets = toshiba.decode_events(ac_ir.parse_capture(raw))
                except ValueError as exc:
                    if not continuous:
                        path.write_text(raw, encoding="ascii")
                        print("Skipped incomplete/other command: " + str(exc), flush=True)
                    continue
                path.write_text(raw, encoding="ascii")
                report = {"received_at": started_at, "file": path.name,
                          "label": label(packets), "packets": packets}
                path.with_suffix(".json").write_text(json.dumps(report, indent=2) + "\n")
                with store.locked() as state:
                    store.save(observe(state, packets, started_at))
                count += 1
                if not continuous:
                    accepted.append(report)
                print("[%d] %s" % (count, report["label"]), flush=True)
    finally:
        receiver.send_signal(signal.SIGINT)
        try:
            receiver.communicate(timeout=5)
        except subprocess.TimeoutExpired:
            receiver.kill()
            receiver.communicate()
        for sig, handler in old_signals.items():
            signal.signal(sig, handler)
        if not continuous:
            (directory / "summary.json").write_text(json.dumps(accepted, indent=2) + "\n")
            print("Saved %d commands in %s" % (len(accepted), directory), flush=True)


def transmit_state(state, packets, device=None):
    """Send validated full packets; the caller owns the state lock and save."""
    text = toshiba.mode2(toshiba.waveform(packets))
    ac_ir.parse_capture(text)
    with tempfile.TemporaryDirectory(prefix="toshiba-") as directory:
        path = Path(directory) / "command.ir"
        path.write_text(text, encoding="ascii")
        selected = ac_ir.select_device("send", device)
        ac_ir.run_ir(["--device=" + selected, "--carrier=38000", "--send=" + str(path)])


def automatic_power(store, power, expected_updated_at, automation_id):
    """Compare-and-send under the controller lock, preserving all settings.

    A handset/CLI update between the scheduler's read and send cancels the send.
    The durable ID lets a restarted scheduler recognize its own OFF command.
    """
    with store.locked() as previous:
        if previous.get("updated_at", 0) != expected_updated_at:
            return None
        state = dict(previous, power=power)
        transmit_state(state, [toshiba.encode_state(state)])
        state.update(source="scheduler", updated_at=time.time(), automation_id=automation_id)
        store.save(state)
        return state


def execute(args):
    store = StateStore()
    if args.command == "state":
        with store.locked() as state:
            print(json.dumps(state, indent=2))
        return
    if args.command in ("learn-batch", "watch"):
        return listen(args, continuous=args.command == "watch")
    if args.command == "inspect":
        packets = toshiba.decode_events(ac_ir.parse_capture(args.file.read_text()))
        print(json.dumps({"label": label(packets), "packets": packets}, indent=2))
        return
    if args.command == "commands":
        print("on / off: resume saved settings / power off\n"
              "mode auto|heat|cool|dry|fan\n"
              "temperature 17..30\nfan auto|1|2|3|4|5|quiet\n"
              "swing on|off|toggle / fix\neco on|off / hi-power on|off\n"
              "set --mode heat --temp 23 --fan auto\n"
              "state / inspect FILE / learn-batch DIRECTORY")
        return
    with store.locked() as previous:
        state = dict(previous)
        command = args.command
        action = None
        if command in ("on", "off"):
            state["power"] = command == "on"
        elif command == "mode":
            state.update(mode=args.value, power=True, boost="normal")
            if args.value == "dry":
                state["fan"] = "auto"
        elif command in ("temperature", "fan"):
            state["temp" if command == "temperature" else "fan"] = args.value
        elif command in ("swing", "fix"):
            action = "step" if command == "fix" else args.value
        elif command in ("eco", "hi-power"):
            if args.value == "on":
                state["boost"] = command
            elif state["boost"] == command:
                state["boost"] = "normal"
        elif command == "set":
            if args.mode is not None:
                state.update(mode=args.mode, power=True, boost="normal")
                if args.mode == "dry":
                    state["fan"] = "auto"
            for key in ("temp", "fan"):
                value = getattr(args, key)
                if value is not None:
                    state[key] = value
            if args.eco == "on" and args.hi_power == "on":
                raise ValueError("Choose either ECO or Hi Power")
            for feature, value in (("eco", args.eco), ("hi-power", args.hi_power)):
                if value == "on":
                    state["boost"] = feature
                elif value == "off" and state["boost"] == feature:
                    state["boost"] = "normal"
            action = args.swing
        if state["mode"] in ("dry", "fan"):
            if state["boost"] != "normal":
                raise ValueError("ECO and Hi Power require heat, cool or auto mode")
            if state["mode"] == "dry" and state["fan"] != "auto":
                raise ValueError("Use automatic fan speed in dry mode")
        if action:
            packet = toshiba.encode_swing(action, state["model"])
            state["swing"] = action if action in ("on", "off") else None
            if action == "toggle" and previous.get("swing") in ("on", "off"):
                state["swing"] = "off" if previous["swing"] == "on" else "on"
            packets = [packet] if command in ("swing", "fix") else [toshiba.encode_state(state), packet]
        else:
            packets = [toshiba.encode_state(state)]
        events = toshiba.waveform(packets)
        text = toshiba.mode2(events)
        ac_ir.parse_capture(text)  # Check transmitter buffer and duration limits.
        print(label([toshiba.describe_packet(p) for p in packets]), flush=True)
        if args.dry_run:
            print(json.dumps({"state": state, "packets": [p.hex(" ").upper() for p in packets],
                              "edges": len(events), "carrier_hz": 38000}, indent=2))
            return
        transmit_state(state, packets, getattr(args, "device", None))
        if command in ("on", "off", "mode") or (command == "set" and args.mode is not None):
            state.pop("automation_id", None)
        state.update(source="pi", updated_at=time.time(), last_control=command)
        store.save(state)
        print("Sent; settings saved. IR status is remembered, without heat pump feedback.")
