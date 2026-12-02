"""Real Android stats layout regressions on an emulator; no IR or configuration saves."""
import argparse
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", default="emulator-5580")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--java", type=Path, default=os.environ.get("JAVA_HOME"))
    parser.add_argument("--test-class", choices=("StatsRefreshTest", "WindowEstimateTest", "RemoteConnectionTest", "RoomClimateTest", "AutomationPauseTest", "SettingsEditorTest"), default="StatsRefreshTest")
    parser.add_argument("--large-font", action="store_true")
    parser.add_argument("--narrow", action="store_true")
    parser.add_argument("--screenshot", type=Path)
    args = parser.parse_args()
    if not args.serial.startswith("emulator-") or not args.sdk or not args.java:
        parser.error("Use an emulator and supply ANDROID_HOME/JAVA_HOME or --sdk/--java")
    android = args.sdk / "platforms/android-36/android.jar"
    build_tools = args.sdk / "build-tools/36.0.0"
    adb = [str(args.sdk / "platform-tools/adb.exe"), "-s", args.serial]
    java = str(args.java / "bin/java.exe")
    package = "se.raspberryac.controller.statschecks"
    work_root = ROOT / ".local/android-checks"
    work_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="stats-refresh-", dir=str(work_root)) as temp:
        work = Path(temp)
        classes = work / "classes"
        classes.mkdir()
        sources = sorted((ROOT / "android/app/src/main/java").rglob("*.java"))
        sources.append(ROOT / ("android/tests/se/raspberryac/controller/" + args.test_class + ".java"))
        subprocess.run([str(args.java / "bin/javac.exe"), "--release", "8", "-encoding", "UTF-8",
                        "-cp", str(android), "-d", str(classes)] + [str(p) for p in sources], check=True)
        checks = work / "checks.jar"
        with zipfile.ZipFile(checks, "w") as archive:
            for path in classes.rglob(args.test_class + "*.class"):
                archive.write(path, path.relative_to(classes).as_posix())
        subprocess.run([java, "-cp", str(build_tools / "lib/d8.jar"), "com.android.tools.r8.D8",
                        "--lib", str(android), "--min-api", "26", "--output", str(work), str(checks)], check=True)
        manifest = work / "AndroidManifest.xml"
        manifest.write_text('<manifest xmlns:android="http://schemas.android.com/apk/res/android" '
                            'package="' + package + '">'
                            '<uses-permission android:name="android.permission.INTERNET" />'
                            '<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />'
                            '<application android:label="Stats checks" />'
                            '<instrumentation android:name="se.raspberryac.controller.' + args.test_class + '" '
                            'android:targetPackage="se.raspberryac.controller" /></manifest>', encoding="utf-8")
        unsigned, signed = work / "unsigned.apk", work / "checks.apk"
        subprocess.run([str(build_tools / "aapt2.exe"), "link", "-I", str(android), "--manifest",
                        str(manifest), "--min-sdk-version", "26", "-o", str(unsigned)], check=True)
        with zipfile.ZipFile(unsigned, "a") as archive:
            archive.write(work / "classes.dex", "classes.dex")
        signing = ROOT / ".local/android-signing"
        subprocess.run([java, "-jar", str(build_tools / "lib/apksigner.jar"), "sign", "--ks",
                        str(signing / "raspberry-ac.p12"), "--ks-key-alias", "raspberry-ac", "--ks-pass",
                        "file:" + str(signing / "password.txt"), "--v4-signing-enabled", "false",
                        "--out", str(signed), str(unsigned)], check=True)
        subprocess.run(adb + ["install", "-r", str(ROOT / "android/app/build/outputs/apk/raspberry-ac.apk")], check=True)
        subprocess.run(adb + ["install", "-r", str(signed)], check=True)
        def shell(*parts):
            return subprocess.run(adb + ["shell"] + list(parts), capture_output=True, text=True, check=True).stdout
        previous_font = shell("settings", "get", "system", "font_scale").strip()
        previous_density = shell("wm", "density")
        try:
            if args.large_font:
                shell("settings", "put", "system", "font_scale", "1.3")
            if args.narrow:
                width = int(re.findall(r"(\d+)x\d+", shell("wm", "size"))[-1])
                shell("wm", "density", str(round(width*160/320)))
            run = subprocess.run(adb + ["shell", "am", "instrument", "-w", package +
                                       "/se.raspberryac.controller." + args.test_class], capture_output=True, text=True, check=True)
            print(run.stdout)
            if "regression checks passed" not in run.stdout or "FAILED" in run.stdout:
                raise SystemExit("Dashboard regression failed")
            if args.screenshot:
                args.screenshot.parent.mkdir(parents=True, exist_ok=True)
                if args.test_class == "RemoteConnectionTest":
                    args.screenshot.write_bytes(subprocess.run(adb + ["exec-out", "cat",
                        "/sdcard/Android/data/se.raspberryac.controller/files/remote-dialog-qa.png"], capture_output=True, check=True).stdout)
                elif args.test_class == "AutomationPauseTest":
                    folder = "/sdcard/Android/data/se.raspberryac.controller/files/"
                    for name, path in [("automation-pause-qa.png", args.screenshot),
                                       ("automation-override-qa.png", args.screenshot.with_name(args.screenshot.stem + "-override.png"))]:
                        path.write_bytes(subprocess.run(adb + ["exec-out", "cat", folder + name], capture_output=True, check=True).stdout)
                elif args.test_class == "RoomClimateTest":
                    folder = "/sdcard/Android/data/se.raspberryac.controller/files/"
                    for name, path in [("room-climate-qa.png", args.screenshot),
                                       ("room-comfort-dialog-qa.png", args.screenshot.with_name(args.screenshot.stem + "-dialog.png"))]:
                        path.write_bytes(subprocess.run(adb + ["exec-out", "cat", folder + name], capture_output=True, check=True).stdout)
                elif args.test_class == "WindowEstimateTest":
                    folder = "/sdcard/Android/data/se.raspberryac.controller/files/"
                    for name, path in [("window-estimate-qa.png", args.screenshot),
                                       ("window-estimate-detail.png", args.screenshot.with_name(args.screenshot.stem + "-detail.png"))]:
                        path.write_bytes(subprocess.run(adb + ["exec-out", "cat", folder + name], capture_output=True, check=True).stdout)
                else:
                    args.screenshot.write_bytes(subprocess.run(adb + ["exec-out", "screencap", "-p"], capture_output=True, check=True).stdout)
        finally:
            if args.large_font:
                shell("settings", "delete", "system", "font_scale") if previous_font == "null" else shell("settings", "put", "system", "font_scale", previous_font)
            if args.narrow:
                override = re.search(r"Override density: (\d+)", previous_density)
                shell("wm", "density", override.group(1) if override else "reset")
            subprocess.run(adb + ["uninstall", package], check=True, capture_output=True)


if __name__ == "__main__":
    main()
