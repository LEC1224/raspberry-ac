#!/usr/bin/env python3
"""Capture and replay raw IR using the Pi's kernel GPIO IR drivers."""
import argparse
import glob
import os
from pathlib import Path
import signal
import subprocess
import sys
import tempfile


def run_ir(args, **kwargs):
    env = dict(os.environ, LC_ALL="C")
    return subprocess.run(["ir-ctl"] + args, env=env, check=True,
                          text=True, **kwargs)


def devices():
    found = []
    for device in sorted(glob.glob("/dev/lirc[0-9]*")):
        try:
            result = run_ir(["--device=" + device, "--features"],
                            capture_output=True)
            found.append((device, result.stdout))
        except subprocess.CalledProcessError as exc:
            print((exc.stderr or "Cannot open " + device).strip(), file=sys.stderr)
    return found


def select_device(direction, explicit=None):
    capability = "Device can %s raw IR" % direction
    found = [(device, features) for device, features in devices()
             if capability in features and (not explicit or device == explicit)]
    if len(found) != 1:
        raise ValueError("Expected one IR %s device; found %d. Check ac-ir status, "
                         "GPIO overlays and permissions, or supply --device." %
                         (direction, len(found)))
    return found[0][0]


def parse_capture(text):
    """Keep all subframes; reject overflow or another button press after idle."""
    events = []
    ended = False
    for number, line in enumerate(text.splitlines(), 1):
        words = line.split("#", 1)[0].split()
        if not words:
            continue
        kind = words[0]
        if kind == "overflow":
            raise ValueError("Receiver overflow: record again.")
        if len(words) != 2 or kind not in ("pulse", "space", "timeout", "carrier"):
            raise ValueError("Invalid mode2 line %d" % number)
        value = int(words[1])
        if not 0 < value < 0xFFFFFF:
            raise ValueError("Invalid duration/frequency on line %d" % number)
        if kind == "carrier":
            continue
        if kind == "timeout":
            if events:
                ended = True
            continue
        if ended:
            if kind == "space":
                continue
            raise ValueError("Multiple commands or an idle gap were captured. "
                             "Press the remote button only once and record again.")
        if not events and kind == "space":
            continue
        if kind == "pulse" and value > 50000:
            raise ValueError("Unexpectedly long IR pulse; inspect this recording.")
        if events and events[-1][0] == kind:
            events[-1] = (kind, events[-1][1] + value)
        else:
            events.append((kind, value))
    while events and events[-1][0] == "space":
        events.pop()
    if len(events) < 5:
        raise ValueError("No complete IR command recorded.")
    if len(events) > 1023:
        raise ValueError("Command exceeds ir-ctl's single-transmission buffer.")
    if sum(duration for _, duration in events) > 2000000:
        raise ValueError("Recording exceeds two seconds; inspect it before sending.")
    return events


def record(args):
    device = select_device("receive", args.device)
    if args.file.exists():
        raise ValueError("Recording already exists; choose a new filename.")
    args.file.parent.mkdir(parents=True, exist_ok=True)
    command = ["ir-ctl", "--device=" + device, "--receive", "--mode2",
               "--timeout=500000"]
    print("Aim the remote at the receiver and press the desired button ONCE.", flush=True)
    process = subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.PIPE,
                               text=True, env=dict(os.environ, LC_ALL="C"))
    timed_out = False
    try:
        output, errors = process.communicate(timeout=args.seconds)
    except (subprocess.TimeoutExpired, KeyboardInterrupt):
        timed_out = True
        process.send_signal(signal.SIGINT)
        try:
            output, errors = process.communicate(timeout=5)
        except subprocess.TimeoutExpired:
            process.kill()
            output, errors = process.communicate()
    args.file.write_text(output, encoding="utf-8")
    if not timed_out and process.returncode != 0:
        raise ValueError(errors.strip() or "IR capture failed")
    if errors.strip():
        print(errors.strip(), file=sys.stderr)
    events = parse_capture(output)
    print("Saved %s: %d edges, %.1f ms; 38 kHz is assumed when sending." %
          (args.file, len(events), sum(value for _, value in events) / 1000))


def send(args):
    events = parse_capture(args.file.read_text(encoding="utf-8"))
    device = select_device("send", args.device)
    with tempfile.TemporaryDirectory(prefix="ac-ir-") as directory:
        normalized = Path(directory) / "command.ir"
        normalized.write_text("".join("%s %d\n" % event for event in events),
                              encoding="ascii")
        run_ir(["--device=" + device, "--carrier=" + str(args.carrier),
                "--send=" + str(normalized)])
    print("Sent %s at %d Hz via %s" % (args.file, args.carrier, device))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    commands.add_parser("status", help="List receive/transmit devices and capabilities")
    capture = commands.add_parser("record", help="Record one entire remote command")
    capture.add_argument("file", type=Path)
    capture.add_argument("--seconds", type=float, default=8)
    capture.add_argument("--device")
    replay = commands.add_parser("send", help="Replay a recorded command once")
    replay.add_argument("file", type=Path)
    replay.add_argument("--carrier", type=int, default=38000)
    replay.add_argument("--device")
    commands.add_parser("state", help="Show last settings seen or sent")
    commands.add_parser("commands", help="List Toshiba controls")
    inspect = commands.add_parser("inspect", help="Decode and validate a Toshiba recording")
    inspect.add_argument("file", type=Path)
    batch = commands.add_parser("learn-batch", help="Record and label successive remote commands")
    batch.add_argument("directory", type=Path)
    batch.add_argument("--seconds", type=int, default=300)
    batch.add_argument("--device")
    commands.add_parser("watch", help="Continuously remember original remote settings")
    for name in ("on", "off", "fix", "mode", "temperature", "fan", "swing", "eco", "hi-power", "set"):
        sub = commands.add_parser(name, help="Toshiba " + name + " control")
        sub.add_argument("--dry-run", action="store_true", help="Show packet without transmitting")
        sub.add_argument("--device")
        if name == "mode":
            sub.add_argument("value", choices=("auto", "heat", "cool", "dry", "fan"))
        elif name == "temperature":
            sub.add_argument("value", type=int, choices=range(17, 31))
        elif name == "fan":
            sub.add_argument("value", choices=("auto", "1", "2", "3", "4", "5", "quiet"))
        elif name == "swing":
            sub.add_argument("value", choices=("on", "off", "toggle"))
        elif name in ("eco", "hi-power"):
            sub.add_argument("value", choices=("on", "off"))
        elif name == "set":
            sub.add_argument("--mode", choices=("auto", "heat", "cool", "dry", "fan"))
            sub.add_argument("--temp", type=int, choices=range(17, 31))
            sub.add_argument("--fan", choices=("auto", "1", "2", "3", "4", "5", "quiet"))
            sub.add_argument("--eco", choices=("on", "off"))
            sub.add_argument("--hi-power", choices=("on", "off"))
            sub.add_argument("--swing", choices=("on", "off", "step", "toggle"))
    args = parser.parse_args()
    try:
        if args.command == "status":
            found = devices()
            if not found:
                raise ValueError("No accessible /dev/lirc devices found.")
            for device, features in found:
                print(features.rstrip())
        elif args.command == "record":
            if not 1 <= args.seconds <= 60:
                raise ValueError("Recording time must be between 1 and 60 seconds.")
            record(args)
        elif args.command == "send":
            if not 20000 <= args.carrier <= 60000:
                raise ValueError("Carrier must be between 20000 and 60000 Hz.")
            send(args)
        else:
            if args.command == "learn-batch" and not 10 <= args.seconds <= 900:
                raise ValueError("Batch recording must last between 10 and 900 seconds")
            import controller
            controller.execute(args)
    except (ValueError, OSError, subprocess.CalledProcessError) as exc:
        parser.exit(1, "Error: %s\n" % exc)


if __name__ == "__main__":
    main()
