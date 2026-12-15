"""Manage a standalone controller on a directly attached serial port. No IR commands."""
import argparse
import json
from pathlib import Path
import secrets
import time

import serial

PRIVATE = Path(__file__).resolve().parents[1] / ".local/esp-private"


def exchange(port, request, wait=12):
    payload = (json.dumps(request, separators=(",", ":"), allow_nan=False) + "\n").encode()
    if len(payload) > 4096:
        raise ValueError("USB request too large")
    with serial.Serial(port=None, baudrate=115200, timeout=.3, write_timeout=2) as usb:
        usb.dtr = usb.rts = False
        usb.port = port
        usb.open()
        deadline = time.monotonic() + wait
        attempt = 0
        while time.monotonic() < deadline:
            if time.monotonic() >= attempt:
                usb.write(payload)
                attempt = time.monotonic() + 2
            line = usb.readline()
            if line.startswith(b"AC32 "):
                try:
                    info = json.loads(line[5:])
                except (ValueError, UnicodeError):
                    # An interrupted frame is never an acknowledgement.
                    continue
                if info.get("product") != "esp-ac" or not info.get("id"):
                    raise ValueError("Unexpected device")
                if not info.get("ok"):
                    raise ValueError("Controller declined operation. Check settings, storage and OFF ownership.")
                return info
    raise TimeoutError("No ESP AC response on the selected serial port")


def load(path):
    return json.loads(path.read_text(encoding="utf-8-sig"))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("op", choices=("status", "network", "pair", "arm", "disarm", "refresh", "unpair-all"))
    parser.add_argument("--port", required=True)
    parser.add_argument("--wifi", type=Path, help="Private JSON containing ssid and password")
    parser.add_argument("--relay", type=Path, help="Optional private JSON with host, BOARD, CLIENT and SECRET")
    parser.add_argument("--settings", type=Path, help="Optional initial settings JSON, used only on first setup")
    args = parser.parse_args()
    PRIVATE.mkdir(parents=True, exist_ok=True)
    info = exchange(args.port, {"op":"status"})
    marker = PRIVATE / "identity.txt"
    if marker.exists() and marker.read_text().strip() != info["id"]:
        parser.error("Different controller. Keep separate private directories for separate boards.")
    if not marker.exists() and args.op == "network":
        marker.write_text(info["id"])
    req = {"op":args.op}
    if args.op == "network":
        if info["armed"] or info["owned"]:
            parser.error("Use network setup only while disarmed and with no active OFF.")
        if args.wifi is None:
            parser.error("Supply --wifi")
        wifi = load(args.wifi)
        req.update(ssid=wifi["ssid"], password=wifi["password"])
        if args.relay:
            relay = load(args.relay)
            req.update({k.lower():relay[k] for k in ("host", "BOARD", "CLIENT", "SECRET")})
        if args.settings:
            settings = load(args.settings)
            req.update({k:settings[k] for k in ("config","model","initial","power","template") if k in settings})
    elif args.op == "unpair-all":
        if info["armed"] or info["owned"]:
            parser.error("Disarm the controller before revoking phone access")
        req["id"] = info["id"]
    elif args.op == "pair":
        req["code"] = "".join(secrets.choice("23456789ABCDEFGHJKLMNPQRSTUVWXYZ") for _ in range(8))
    if args.op != "status":
        if not marker.exists():
            parser.error("Set up the network first")
        info = exchange(args.port, req)
        if args.op == "pair":
            path = PRIVATE / "pairing.txt"
            path.write_text(req["code"])
            print("One phone, 15 minutes. Private code saved in", path)
    (PRIVATE / "status.json").write_text(json.dumps(info))
    info.pop("id")
    print(json.dumps(info, indent=2))


if __name__ == "__main__":
    main()
