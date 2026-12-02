"""Read-only live remote checks on a paired emulator. Imports Pi remote settings.

Uses real HTTPS through the configured tunnel, with emulator Wi-Fi disabled.
Never presses IR controls or saves energy/statistics configuration. Restores the
emulator's Wi-Fi/data settings; the imported remote credentials remain private
in the app for future checks. This does not prove a physical phone's 5G route.
"""
import argparse
import json
from pathlib import Path
import re
import subprocess
import time
import xml.etree.ElementTree as ET


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--report", type=Path)
    parser.add_argument("--screenshot", type=Path)
    parser.add_argument("--offline", action="store_true",
                        help="Also toggle mobile data; some emulator modems cannot reconnect after this")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("Use an already paired emulator, not a physical phone")

    def adb(*parts):
        result = subprocess.run(["adb", "-s", args.serial] + list(parts), capture_output=True, check=True)
        return result.stdout

    def snapshot():
        adb("shell", "uiautomator", "dump", "/sdcard/remote-check.xml")
        return list(ET.fromstring(adb("exec-out", "cat", "/sdcard/remote-check.xml")).iter("node"))

    def has(nodes, text):
        return any(text in n.get("text", "") for n in nodes)

    def wait_for(predicate, seconds=45):
        until = time.monotonic() + seconds
        while time.monotonic() < until:
            nodes = snapshot()
            if predicate(nodes):
                return nodes
            time.sleep(0.3)
        raise AssertionError("Timed out waiting for remote connection state")

    def click(text):
        nodes = snapshot()
        node = next(n for n in nodes if text.casefold() in
                    (n.get("text", "").casefold(), n.get("content-desc", "").casefold())
                    and n.get("enabled") == "true")
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))

    def start():
        adb("shell", "am", "force-stop", "se.raspberryac.controller")
        adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")

    previous = {name: adb("shell", "settings", "get", "global", name).decode().strip()
                for name in ("wifi_on", "mobile_data")}
    result = {}
    try:
        adb("shell", "svc", "wifi", "enable")
        adb("shell", "svc", "data", "enable")
        start()
        wait_for(lambda n: has(n, "Connected to your Pi"))
        result["initial_lan_connected"] = True
        click("Settings")
        click("Remote access")
        click("Load from Pi")
        click("Done")
        wait_for(lambda n: has(n, "Connected to your Pi"))
        click("Settings"); click("System")
        click("Connection details")
        wait_for(lambda n: has(n, "Remote address: https://"))
        result["paired_lan_bootstrap_loaded"] = True
        adb("shell", "input", "keyevent", "4")

        adb("shell", "svc", "wifi", "disable")
        wait_for(lambda n: has(n, "Connected remotely to your Pi"))
        result["live_https_connected_without_wifi"] = True
        click("Connection details")
        wait_for(lambda n: has(n, "Remote · Android system routing"))
        result["remote_system_route_confirmed"] = True
        adb("shell", "input", "keyevent", "4")
        click("Back"); click("Done")
        click("Stats")
        wait_for(lambda n: has(n, "Live Pi"))
        result["live_stats_loaded_remotely"] = True
        click("Back"); click("Energy")
        if args.screenshot:
            args.screenshot.parent.mkdir(parents=True, exist_ok=True)
            args.screenshot.write_bytes(adb("exec-out", "screencap", "-p"))

        if args.offline:
            adb("shell", "svc", "data", "disable")
            wait_for(lambda n: has(n, "Waiting for an Internet connection"))
            result["offline_status_correct"] = True
            click("Back"); click("Remote")
            wait_for(lambda n: any(x.get("text") == "Turn on" and x.get("enabled") == "false" for x in n))
            result["offline_controls_disabled"] = True
            adb("shell", "svc", "data", "enable")
            wait_for(lambda n: has(n, "Connected remotely to your Pi"))
            result["mobile_reconnected_without_reopening"] = True
        start()
        wait_for(lambda n: has(n, "Connected remotely to your Pi"))
        result["remote_reopen_kept_pairing"] = True
        adb("shell", "svc", "wifi", "enable")
        wait_for(lambda n: has(n, "Connected to your Pi"))
        result["home_wifi_reconnected_locally"] = True
    finally:
        for name, service in (("wifi_on", "wifi"), ("mobile_data", "data")):
            adb("shell", "svc", service, "disable" if previous[name] == "0" else "enable")
        if args.report:
            args.report.parent.mkdir(parents=True, exist_ok=True)
            args.report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result))


if __name__ == "__main__":
    main()
