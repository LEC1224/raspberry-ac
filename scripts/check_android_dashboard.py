"""Inspect the paired dashboard on an emulator without sending IR or saving settings.

Only navigation, chart selection, read-only data tabs and configuration Cancel
are tapped. Configuration is never saved and command controls are never used. Optional
large-font verification restores the emulator's original font setting afterward.
Screenshots, UI trees and a compact report are kept in the ignored .local folder.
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
    parser.add_argument("--output", type=Path, default=Path(".local/android-dashboard-qa"))
    parser.add_argument("--large-font", action="store_true")
    parser.add_argument("--narrow", action="store_true", help="Use 320 dp for the large-font pass")
    parser.add_argument("--interactions-only", action="store_true")
    parser.add_argument("--chart-only", action="store_true", help="Repeat only the read-only quarter selection and gesture checks")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("This read-only dashboard check is for an emulator")
    args.output.mkdir(parents=True, exist_ok=True)

    def adb(*arguments):
        result = subprocess.run(["adb", "-s", args.serial] + list(arguments), capture_output=True)
        if result.returncode:
            raise RuntimeError("Emulator command failed")
        return result.stdout

    def snapshot(name=None):
        # The emulator's standalone UiAutomation process can lose its file descriptor.
        # Retry a read only; never replay an input event.
        for attempt in range(3):
            try:
                adb("shell", "uiautomator", "dump", "/sdcard/ac-dashboard-qa.xml")
                raw = adb("exec-out", "cat", "/sdcard/ac-dashboard-qa.xml")
                nodes = list(ET.fromstring(raw).iter("node"))
                break
            except (RuntimeError, ET.ParseError):
                if attempt == 2: raise
        if name:
            (args.output / (name + ".xml")).write_bytes(raw)
            (args.output / (name + ".png")).write_bytes(adb("exec-out", "screencap", "-p"))
        return nodes

    def wait_for(predicate, timeout=25):
        deadline = time.monotonic() + timeout
        while time.monotonic() < deadline:
            nodes = snapshot()
            if predicate(nodes):
                return nodes
            time.sleep(.25)
        raise RuntimeError("Expected dashboard state did not appear")

    def tap_label(label, nodes=None):
        nodes = snapshot() if nodes is None else nodes
        matches = [node for node in nodes if label.casefold() in
                   (node.get("text", "").casefold(), node.get("content-desc", "").casefold())
                   and node.get("enabled") == "true"]
        active = [node for node in matches if node.get("clickable") == "true"]
        if active:
            matches = active
        if len(matches) != 1:
            raise RuntimeError("Expected one enabled navigation item: " + label)
        coordinates = re.findall(r"\d+", matches[0].get("bounds", ""))
        if len(coordinates) != 4:
            raise RuntimeError("Navigation bounds were unavailable")
        x1, y1, x2, y2 = map(int, coordinates)
        if x2 <= x1 or y2 <= y1:
            raise RuntimeError("Navigation item had no visible bounds")
        adb("shell", "input", "tap", str((x1 + x2) // 2), str((y1 + y2) // 2))
        return snapshot()

    def has_text(nodes, text):
        return any(text in node.get("text", "") for node in nodes)

    def scroll_top():
        sizes = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size").decode())
        width, height = map(int, sizes[-1])
        for _ in range(3):
            adb("shell", "input", "swipe", str(width // 2), str(int(height * .48)),
                str(width // 2), str(int(height * .88)), "180")

    def scroll_to(predicate, timeout=8):
        sizes = re.findall(r"(\d+)x(\d+)", adb("shell", "wm", "size").decode())
        width, height = map(int, sizes[-1])
        for _ in range(timeout):
            nodes = snapshot()
            if predicate(nodes):
                return nodes
            adb("shell", "input", "swipe", str(width // 2), str(int(height * .82)),
                str(width // 2), str(int(height * .42)), "220")
        raise RuntimeError("Expected dashboard data was not reachable by scrolling")

    def open_app():
        adb("shell", "am", "force-stop", "se.raspberryac.controller")
        adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
        return wait_for(lambda nodes: has_text(nodes, "Connected"))

    result = {}
    if (args.interactions_only or args.chart_only) and (args.output / "report.json").exists():
        result.update(json.loads((args.output / "report.json").read_text(encoding="utf-8")))

    def inspect(suffix):
        home = open_app()
        snapshot("overview"+suffix)
        result["overview_schedule"+suffix] = has_text(home,"Run price schedule")
        result["overview_forecast"+suffix] = any("next 24 hours" in n.get("content-desc","") for n in home)
        for tab, heading, key in (("Energy", "Energy overview", "energy"),
                                  ("Stats", "Savings estimates", "stats"),
                                  ("Remote", "Climate remote", "remote"),
                                  ("System", "System & data", "system")):
            if tab == "System":
                tap_label("Settings")
            nodes = scroll_to(lambda items: any(tab in (n.get("text"), n.get("content-desc")) for n in items))
            tap_label(tab, nodes)
            scroll_top()
            nodes = snapshot(key + suffix)
            if not has_text(nodes,heading):
                raise RuntimeError("Expected tab: " + heading)
            result[key + suffix + "_heading"] = True
            result[key + suffix + "_back"] = any(n.get("content-desc") == "Back" for n in nodes)
            result[key + suffix + "_settings"] = any(n.get("content-desc") == "Settings" for n in nodes)
            if tab == "Remote":
                result["setpoint" + suffix + "_accessible"] = any(
                    "Last known set temperature" in node.get("content-desc", "") for node in nodes)
            if tab == "Stats" and not suffix:
                advanced = any(n.get("text") == "Advanced" and n.get("selected") == "true" for n in nodes)
                tap_label("Simple",nodes)
                simple = snapshot("stats-simple")
                result["simple_estimate"] = has_text(simple, "Rough estimate")
                if advanced: tap_label("Advanced", simple)
            if tab != "System": tap_label("Back")
        tap_label("Connection details")
        details = snapshot("connection-details" + suffix)
        result["connection_details" + suffix] = has_text(details, "Connection route:")
        adb("shell", "input", "keyevent", "4")
        tap_label("Back")
        hub = snapshot("settings" + suffix)
        for row in ("Price automation", "Room comfort", "Savings model", "Remote access", "Hemma / Borta", "System"):
            hub=scroll_to(lambda items: any(row in (n.get("content-desc"), n.get("text")) for n in items))
            result[row.lower().replace(" ", "_") + suffix + "_settings_entry"] = any(
                row in (n.get("content-desc"), n.get("text")) for n in hub)
        scroll_top()
        tap_label("Price automation")
        form = snapshot("schedule-settings" + suffix)
        result["price_form" + suffix] = has_text(form, "Enable automatic price control")
        tap_label("Cancel")
        tap_label("Done")

    def interactions():
        open_app()
        tap_label("Energy")
        scroll_top()
        if not args.chart_only:
            tap_label("All data  ›")
            pages = (("Plans", "Planned OFF total"), ("Prices", "15-minute spot prices"),
                     ("Worker", "WORKER STATUS"), ("Events", "WORKER EVENTS"), ("Raw JSON", '"config"'))
            for page, expected in pages:
                tap_label(page)
                nodes = snapshot("data-" + page.lower().replace(" ", "-"))
                result["data_" + page.lower().replace(" ", "_")] = has_text(nodes, expected)
                if page == "Prices":
                    result["quarter_hour_table"] = all(has_text(nodes, minute) for minute in (":00", ":15", ":30", ":45"))
            tap_label("Close")
        tap_label("Tomorrow")
        time.sleep(3)
        nodes = snapshot("tomorrow")
        result["tomorrow_retained_after_poll"] = any(
            node.get("text") == "Tomorrow" and node.get("selected") == "true" for node in nodes)
        # Tomorrow is legitimately empty before market publication. Inspect today's published data then.
        if not any("öre per kWh" in node.get("content-desc", "") for node in nodes):
            tap_label("Today")

        def chart_node(nodes):
            return next((node for node in nodes if node.get("class") == "android.widget.SeekBar"
                         and "öre per kWh" in node.get("content-desc", "")), None)

        def chart_visible(nodes):
            node = chart_node(nodes)
            if node is None:
                return False
            x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds", "")))
            density = int(re.findall(r"density: (\d+)", adb("shell","wm","density").decode())[-1]) / 160
            return y2 - y1 > 145 * density

        nodes = scroll_to(chart_visible)
        chart = chart_node(nodes)
        previous = chart.get("content-desc", "")
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", chart.get("bounds", "")))
        adb("shell", "input", "tap", str(int(x1 + (x2 - x1) * .8)), str((y1 + y2) // 2))
        chosen = chart_node(snapshot()).get("content-desc", "")
        time.sleep(3)
        retained = chart_node(snapshot("chart-selection")).get("content-desc", "")
        result["chart_selection_retained_after_poll"] = chosen == retained
        result["chart_selection_changes_on_tap"] = chosen != previous
        result["chart_has_accessible_interval_price"] = "öre per kWh" in chosen

        def selected_minutes(description):
            match = re.search(r"\b(\d{2}):(\d{2}) UTC", description)
            return int(match.group(1)) * 60 + int(match.group(2)) if match else None

        def steps_one_quarter(before, after):
            first, second = selected_minutes(before), selected_minutes(after)
            return first is not None and second is not None and (second - first) % 1440 == 15

        times = re.findall(r"\b(\d{2}):(\d{2}) UTC", chosen)
        result["chart_selection_is_quarter_hour"] = len(times) >= 2 and (
            (int(times[1][0]) * 60 + int(times[1][1]) - int(times[0][0]) * 60 - int(times[0][1])) % 1440 == 15)
        result["chart_complete_quarter_day"] = bool(re.search(r"Interval \d+ of (92|96|100)\b", chosen))
        adb("shell", "input", "keyevent", "22")
        keyboard_next = chart_node(snapshot()).get("content-desc", "")
        result["chart_keyboard_steps_one_quarter"] = steps_one_quarter(chosen, keyboard_next)
        adb("shell", "input", "keyevent", "21")
        result["chart_keyboard_back_retains_selection"] = chart_node(snapshot()).get("content-desc", "") == chosen
        chart = chart_node(snapshot())
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", chart.get("bounds", "")))
        adb("shell", "input", "swipe", str((x1 + x2) // 2), str(int(y1 + (y2 - y1) * .7)),
            str((x1 + x2) // 2), str(int(y1 + (y2 - y1) * .2)), "350")
        after_scroll = chart_node(snapshot("chart-vertical-scroll"))
        result["chart_vertical_scroll_preserves_selection"] = after_scroll.get("content-desc", "") == chosen
        result["chart_vertical_gesture_scrolls_page"] = int(re.findall(r"\d+", after_scroll.get("bounds", ""))[1]) < y1 - 20
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", after_scroll.get("bounds", "")))
        adb("shell", "input", "swipe", str(int(x1 + (x2 - x1) * .75)), str((y1 + y2) // 2),
            str(int(x1 + (x2 - x1) * .6)), str((y1 + y2) // 2), "350")
        result["chart_horizontal_drag_changes_selection"] = chart_node(snapshot()).get("content-desc", "") != chosen
        next_label, prev_label = "Inspect next 15-minute interval", "Inspect previous 15-minute interval"
        # Undo the gesture's scroll before comparing chart and arrow together.
        scroll_top()
        nodes = scroll_to(lambda values: chart_node(values) is not None and any(n.get("content-desc") == next_label for n in values))
        # Compare the explicit buttons at rest after placing them in view.
        button_baseline = chart_node(nodes).get("content-desc", "")
        tap_label(next_label, nodes)
        next_description = chart_node(snapshot()).get("content-desc", "")
        result["chart_next_button_steps_one_quarter"] = steps_one_quarter(button_baseline, next_description)
        tap_label(prev_label)
        result["chart_previous_button_retains_selection"] = chart_node(snapshot()).get("content-desc", "") == button_baseline

        if args.chart_only:
            return

        scroll_top()
        nodes = scroll_to(lambda values: any(n.get("class") == "android.widget.Switch" for n in values))
        result["schedule_switch_accessible"] = any(n.get("class") == "android.widget.Switch" and
            n.get("content-desc") == "Run price schedule" and n.get("checkable") == "true" for n in nodes)
        snapshot("automation")
        tap_label("Settings", nodes)
        tap_label("Price automation")
        nodes = wait_for(lambda values: has_text(values, "Price automation"))
        snapshot("configuration")
        result["configuration_opens"] = has_text(nodes, "Enable automatic price control")
        tap_label("Cancel")
        tap_label("Done")
        result["configuration_cancel_returns"] = has_text(snapshot(), "Connected")

    original_font = original_density = None
    try:
        if args.interactions_only or args.chart_only:
            interactions()
        else:
            inspect("")
        if args.large_font:
            original_font = adb("shell", "settings", "get", "system", "font_scale").decode().strip()
            if args.narrow:
                original_density = adb("shell", "wm", "density").decode()
                width = int(re.findall(r"(\d+)x\d+",adb("shell","wm","size").decode())[-1])
                adb("shell","wm","density",str(round(width*160/320)))
            adb("shell", "settings", "put", "system", "font_scale", "1.3")
            adb("shell", "am", "force-stop", "se.raspberryac.controller")
            inspect("-large-font")
    finally:
        if original_density is not None:
            previous = re.search(r"Override density: (\d+)", original_density)
            adb("shell","wm","density",previous.group(1) if previous else "reset")
        if original_font is not None:
            if original_font == "null":
                adb("shell", "settings", "delete", "system", "font_scale")
            else:
                adb("shell", "settings", "put", "system", "font_scale", original_font)
            adb("shell", "am", "force-stop", "se.raspberryac.controller")
            adb("shell", "am", "start", "-n", "se.raspberryac.controller/.MainActivity")
        (args.output / "report.json").write_text(json.dumps(result, indent=2) + "\n", encoding="utf-8")
    print(json.dumps(result))
    if not result or not all(result.values()):
        raise SystemExit("A dashboard inspection failed")


if __name__ == "__main__":
    main()
