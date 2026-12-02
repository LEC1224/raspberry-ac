"""Read-only stats UI QA on an already paired emulator; never saves settings or sends IR."""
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
    parser.add_argument("--output", type=Path, default=Path(".local/stats-ui-qa"))
    parser.add_argument("--large-font", action="store_true")
    parser.add_argument("--narrow", action="store_true", help="Inspect a 320 dp width and restore emulator density")
    parser.add_argument("--offline", action="store_true")
    parser.add_argument("--layout-only", action="store_true", help="Inspect both mode layouts without repeating every interaction")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("Use an emulator for this read-only check")
    args.output.mkdir(parents=True, exist_ok=True)
    result = {}

    def adb(*parts):
        return subprocess.run(["adb", "-s", args.serial] + list(parts),
                              check=True, capture_output=True).stdout

    def nodes(name=None):
        adb("shell", "uiautomator", "dump", "/sdcard/ac-stats-qa.xml")
        raw = adb("exec-out", "cat", "/sdcard/ac-stats-qa.xml")
        values = list(ET.fromstring(raw).iter("node"))
        if name:
            (args.output / (name + ".xml")).write_bytes(raw)
            (args.output / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))
        return values

    def has(values, text):
        return any(text in item.get("text", "") or text == item.get("content-desc") for item in values)

    def wait(predicate, timeout=45):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            values = nodes()
            if predicate(values):
                return values
        raise RuntimeError("Expected stats state did not appear")

    def tap(label, values=None):
        values = nodes() if values is None else values
        found = [item for item in values if label.casefold() in
                 (item.get("text", "").casefold(), item.get("content-desc", "").casefold())
                 and item.get("enabled") == "true"]
        clickable = [item for item in found if item.get("clickable") == "true"]
        if clickable: found = clickable
        if len(found) != 1:
            raise RuntimeError("Expected one visible enabled item: " + label)
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", found[0].get("bounds", "")))
        if x2 <= x1 or y2 <= y1:
            raise RuntimeError("Item is offscreen: " + label)
        adb("shell", "input", "tap", str((x1+x2)//2), str((y1+y2)//2))

    width, height = map(int, re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size").decode())[-1])

    def scroll(top=False):
        adb("shell", "input", "swipe", str(width//2), str(int(height*(.45 if top else .78))),
            str(width//2), str(int(height*(.85 if top else .58))), "200" if top else "500")

    def find(text, attempts=14, exact=False):
        for _ in range(attempts):
            values = nodes()
            if ((any(text.casefold() in (item.get("text", "").casefold(), item.get("content-desc", "").casefold()) for item in values)) if exact else has(values, text)):
                return values
            scroll()
        raise RuntimeError("Cannot reach " + text)

    def top():
        for _ in range(5):
            scroll(True)

    def tap_description(label):
        values = find_description(label)
        item = next(item for item in values if item.get("content-desc") == label)
        x1,y1,x2,y2 = map(int,re.findall(r"\d+",item.get("bounds","")))
        adb("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
        if label == "History grouping":
            wait(lambda values: has(values, "Group history points"))

    def find_description(label):
        for _ in range(16):
            values = nodes()
            if any(item.get("content-desc") == label for item in values): return values
            scroll()
        raise RuntimeError("Cannot reach description " + label)

    def find_chart():
        density = int(re.findall(r"density: (\d+)", adb("shell", "wm", "density").decode())[-1])
        for _ in range(16):
            values = nodes()
            charts = [item for item in values if "Horizontal timeline" in item.get("content-desc", "")]
            if charts:
                x1, y1, x2, y2 = map(int, re.findall(r"\d+", charts[0].get("bounds", "")))
                desc = charts[0].get("content-desc", "")
                counts = re.search(r"(\d+) periods, (\d+) with incomplete", desc)
                compact = (counts and counts[1] == counts[2]) or ". 0 periods." in desc
                if y2-y1 >= (65 if compact else 180)*density/160: return values
            scroll()
        raise RuntimeError("Cannot reach horizontal chart")

    previous_font = adb("shell", "settings", "get", "system", "font_scale").decode().strip()
    previous_density = adb("shell", "wm", "density").decode()
    previous_mobile_data = adb("shell", "settings", "get", "global", "mobile_data").decode().strip()
    def open_editor(name):
        tap_description("Settings")
        tap(name, wait(lambda values: has(values, name)))

    def close_editor():
        tap("Cancel")
        tap("Done", wait(lambda values: has(values, "Done")))
    try:
        if args.large_font:
            adb("shell", "settings", "put", "system", "font_scale", "1.3")
        if args.narrow:
            adb("shell", "wm", "density", str(round(width * 160 / 320)))
        adb("shell", "am", "force-stop", "se.raspberryac.controller")
        adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
        wait(lambda values: has(values, "Connected to your Pi"))
        tap("Stats"); top()
        values = wait(lambda values: has(values, "Savings estimates") and has(values, "Simple"))
        nodes("stats-overview")
        result["stats_heading"] = True
        result["no_nan"] = not any("NaN" in item.get("text", "") for item in values)
        tap("Simple", find("Simple", exact=True)); top()
        values = wait(lambda values: has(values, "Rough estimate"))
        result["simple_has_numeric_total"] = any(re.fullmatch(r"[+−-]\s*[\d.,\s]+ SEK", i.get("text", "")) for i in values)
        nodes("stats-simple")
        if args.layout_only:
            for mode in ("Simple", "Advanced"):
                top(); tap(mode, find(mode, exact=True)); top()
                tap_description("History grouping"); tap("Per OFF session")
                values = find_chart(); nodes("stats-" + mode.lower() + "-timeline")
                result[mode.lower() + "_horizontal_chart_visible"] = any("Horizontal timeline" in item.get("content-desc", "") for item in values)
            open_editor("Savings model")
            find("Average electrical input")
            result["simple_fields_visible"] = has(find("Energy used again for reheating"), "Energy used again for reheating")
            nodes("stats-settings"); close_editor()
            print(json.dumps(result, indent=2))
            if not all(result.values()): raise RuntimeError("A layout check failed")
            return
        for mode in ("Simple", "Advanced"):
            top(); tap(mode, find(mode, exact=True)); top()
            for label in (("Per OFF session", "Daily", "Weekly") if args.large_font else ("Per OFF session", "Daily", "Weekly", "Monthly", "Yearly")):
                top()
                tap_description("History grouping")
                tap(label)
                values = find_chart()
                result[mode.lower() + "_" + label.lower().replace(" ", "_")] = any(
                    "Horizontal timeline" in item.get("content-desc", "") for item in values)
            top(); tap_description("History grouping"); tap("Per OFF session")
            find_chart(); nodes("stats-" + mode.lower() + "-timeline")
        for label in ("kWh", "SEK"):
            top()
            tap(label, find(label, exact=True))
            result[label.lower() + "_chart_accessible"] = any(
                "Estimated net " + label in item.get("content-desc", "") for item in nodes())
        tap("Savings breakdown", find("Savings breakdown"))
        values = wait(lambda values: has(values, "Advanced savings breakdown"))
        result["advanced_components"] = all(has(find(text), text) for text in
            ("Avoided heating", "Reheating", "Pi electricity", "Standby"))
        nodes("stats-advanced"); tap("Close")
        open_editor("Savings model")
        find("Average electrical input")
        result["simple_model_fields"] = has(find("Energy used again for reheating"), "Energy used again for reheating")
        tap("House & heat pump", find("House & heat pump"))
        find("House heat loss")
        result["model_fields"] = has(find("Cooling time constant"), "Cooling time constant")
        nodes("stats-settings"); close_editor()
        values = find("Source data backed up on this phone", attempts=18)
        result["source_backup_complete"] = has(values, "Last copied source record:")
        nodes("stats-backup")
        top(); tap("Simple", find("Simple", exact=True))
        top(); tap_description("History grouping"); tap("Daily")
        values = find_chart()
        chart = next(item for item in values if "Horizontal timeline" in item.get("content-desc", ""))
        x1,y1,x2,y2 = map(int,re.findall(r"\d+",chart.get("bounds","")))
        adb("shell","input","tap",str((x1+x2)//2),str((y1+y2)//2))
        values = find_chart()
        chosen = next(item.get("content-desc") for item in values if "Horizontal timeline" in item.get("content-desc", "")).split(". Selected: ")[-1]
        result["chart_point_selects_period"] = chosen != "All tracked time"
        adb("shell","input","keyevent","DPAD_RIGHT" if chosen.endswith("21") else "DPAD_LEFT")
        values = find_chart()
        keyboard = next(item.get("content-desc") for item in values if "Horizontal timeline" in item.get("content-desc", "")).split(". Selected: ")[-1]
        result["chart_keyboard_changes_period"] = keyboard != chosen
        adb("shell","input","swipe",str(int(x1+(x2-x1)*.25)),str((y1+y2)//2),
            str(int(x1+(x2-x1)*.75)),str((y1+y2)//2),"300")
        values = find_chart()
        dragged = next(item.get("content-desc") for item in values if "Horizontal timeline" in item.get("content-desc", "")).split(". Selected: ")[-1]
        result["horizontal_drag_preserves_selection"] = dragged == keyboard
        tap("Refresh", find("Refresh", exact=True))
        top()
        result["selection_survives_refresh"] = has(nodes(), keyboard)
        find_chart(); nodes("stats-simple-daily")
        # Check local mode/group persistence without issuing any API writes.
        adb("shell", "am", "force-stop", "se.raspberryac.controller")
        adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
        wait(lambda values: has(values, "Connected to your Pi"))
        tap("Stats"); top()
        values = wait(lambda values: has(values, "Rough estimate"))
        result["reopen_shows_running_total"] = has(values, "All tracked time")
        result["view_preferences_survive_reopen"] = has(find("Daily"), "Daily")
        if args.offline:
            adb("shell", "svc", "data", "disable")
            adb("shell", "svc", "wifi", "disable")
            wait(lambda values: has(values, "Connect to your home Wi-Fi") or has(values, "Waiting for an Internet connection"))
            adb("shell", "am", "force-stop", "se.raspberryac.controller")
            adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
            tap("Stats"); top()
            values = wait(lambda values: has(values, "Rough estimate"))
            result["offline_reopen_retains_estimate"] = has(values, "Savings estimates") and has(values, "Saved")
            nodes("stats-offline")
            adb("shell", "svc", "wifi", "enable")
            wait(lambda values: has(values, "Connected to your Pi"))
            result["reconnect_without_pairing"] = True
        tap_description("Back"); tap("Energy"); top()
        open_editor("Price automation")
        values = find("Outdoor weather")
        nodes("weather-settings")
        result["weather_settings_available"] = has(values, "Outdoor weather")
        close_editor()
    finally:
        adb("shell", "svc", "wifi", "enable")
        if args.offline and previous_mobile_data != "0":
            adb("shell", "svc", "data", "enable")
        if args.large_font:
            if previous_font == "null":
                adb("shell", "settings", "delete", "system", "font_scale")
            else:
                adb("shell", "settings", "put", "system", "font_scale", previous_font)
        if args.narrow:
            override = re.search(r"Override density: (\d+)", previous_density)
            adb("shell", "wm", "density", override.group(1) if override else "reset")
        (args.output / "report.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result, indent=2))
    if not all(result.values()):
        raise SystemExit("A stats UI check failed")


if __name__ == "__main__":
    main()
