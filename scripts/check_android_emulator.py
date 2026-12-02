"""Check a paired Android emulator reconnects, without pressing IR controls."""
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
    parser.add_argument("--private-dns", action="store_true",
                        help="Also verify discovery with an invalid strict Private DNS hostname")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This Wi-Fi interruption check is for an emulator")

    def adb(*arguments):
        result = subprocess.run(["adb", "-s", args.serial] + list(arguments), capture_output=True)
        if result.returncode:
            raise RuntimeError("Emulator command failed")
        return result.stdout

    def snapshot():
        adb("shell", "uiautomator", "dump", "/sdcard/raspberry-ac-check.xml")
        raw = adb("exec-out", "cat", "/sdcard/raspberry-ac-check.xml")
        return list(ET.fromstring(raw).iter("node"))

    def connected(nodes):
        return any("Connected" in node.get("text", "") for node in nodes)

    def select_tab(title, nodes=None):
        """Support the tabbed dashboard while retaining older APK checks."""
        nodes = snapshot() if nodes is None else nodes
        tab = next((node for node in nodes if title in (node.get("text"),node.get("content-desc"))
                    and node.get("enabled") == "true"), None)
        if tab is None:
            return nodes
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", tab.get("bounds")))
        adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        return snapshot()

    def wait_for(predicate, seconds=20):
        deadline = time.monotonic() + seconds
        while time.monotonic() < deadline:
            nodes = snapshot()
            if predicate(nodes):
                return nodes
            time.sleep(0.25)
        return None

    adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
    if wait_for(connected) is None:
        raise SystemExit("Pair the emulator and connect it before this check")
    result = {}
    if args.private_dns:
        previous = {name: adb("shell", "settings", "get", "global", name).decode().strip()
                    for name in ("private_dns_mode", "private_dns_specifier")}
        try:
            adb("shell", "settings", "put", "global", "private_dns_specifier", "invalid.invalid")
            adb("shell", "settings", "put", "global", "private_dns_mode", "hostname")
            time.sleep(2)
            adb("shell", "am", "force-stop", "se.raspberryac.controller")
            adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
            nodes = wait_for(connected)
            result["strict_private_dns_reconnected"] = nodes is not None
            if nodes:
                if not any(n.get("text") == "System" for n in nodes): nodes = select_tab("Settings",nodes)
                nodes = select_tab("System", nodes)
                details = next((node for node in nodes if node.get("text") == "Connection details"), None)
                if details is not None:
                    x1, y1, x2, y2 = map(int, re.findall(r"\d+", details.get("bounds")))
                    adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
                    messages = [node.get("text", "") for node in snapshot()]
                    result["strict_private_dns_router_lookup_confirmed"] = any(
                        "Router lookup: Local address found" in message for message in messages)
                    adb("shell", "input", "keyevent", "4")
                else:
                    result["strict_private_dns_router_lookup_confirmed"] = False
            else:
                result["strict_private_dns_router_lookup_confirmed"] = False
        finally:
            for name, value in previous.items():
                if value == "null": adb("shell", "settings", "delete", "global", name)
                else: adb("shell", "settings", "put", "global", name, value)
            adb("shell", "am", "force-stop", "se.raspberryac.controller")
            adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
            if wait_for(connected) is None:
                raise SystemExit("Emulator did not reconnect after restoring its DNS settings")

    previous_mobile_data = adb("shell", "settings", "get", "global", "mobile_data").decode().strip()
    try:
        # A paired remote endpoint can stay online over mobile data after Wi-Fi
        # disconnects. An offline test must remove both transports.
        adb("shell", "svc", "data", "disable")
        adb("shell", "svc", "wifi", "disable")
        offline = wait_for(lambda nodes: any(
            node.get("text") in ("Connect to your home Wi-Fi", "Waiting for an Internet connection")
            for node in nodes), seconds=15)
        result["offline_status_correct"] = offline is not None
        if offline and any(node.get("text") == "Last room reading" for node in offline):
            result["offline_room_reading_labelled"] = any(
                node.get("text") == "Offline · readings are not live" for node in offline)
        # Tabbed releases keep IR controls in Remote; older releases have one scroll view.
        controls = select_tab("Remote", offline) if offline else []
        for _ in range(5):
            if any(node.get("text") == "Turn on" for node in controls): break
            adb("shell", "input", "swipe", "540", "2100", "540", "550", "300")
            controls = snapshot()
        result["offline_controls_disabled"] = bool(offline and any(
            node.get("text") == "Turn on" and node.get("enabled") == "false" for node in controls))
        # Reopen at the top while still offline before checking reconnection.
        adb("shell", "am", "force-stop", "se.raspberryac.controller")
        adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
    finally:
        adb("shell", "svc", "wifi", "enable")
        if previous_mobile_data != "0":
            adb("shell", "svc", "data", "enable")
    result["wifi_reconnected_without_reopening"] = wait_for(connected) is not None
    adb("shell", "am", "force-stop", "se.raspberryac.controller")
    adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
    result["reopen_connected_without_pairing"] = wait_for(connected) is not None
    if args.report:
        args.report.parent.mkdir(parents=True, exist_ok=True)
        args.report.write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result))
    if not all(result.values()):
        raise SystemExit("An Android reconnection check failed")


if __name__ == "__main__":
    main()
