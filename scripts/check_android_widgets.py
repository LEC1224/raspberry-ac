"""Test ESP32 widgets on a dedicated, unpaired emulator with the signed app installed.

Disconnect the emulator first, except when running --transport.
"""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile


ROOT = Path(__file__).resolve().parents[1]
APP = "se.raspberryac.controller.esp32"
TEST = APP + ".widgettest"
RUNNER = "se.raspberryac.controller.WidgetTest"


def run(*arguments):
    return subprocess.check_output([str(x) for x in arguments], text=True, errors="replace")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True)
    parser.add_argument("--transport", action="store_true", help="Use a connected emulator and simulated HTTP")
    parser.add_argument("--output", type=Path, default=ROOT / ".local/widget-qa")
    args = parser.parse_args()
    if not args.serial.startswith("emulator-"):
        parser.error("Use a dedicated emulator only")
    suffix = ".exe" if os.name == "nt" else ""
    sdk = Path(os.environ["ANDROID_HOME"])
    tools = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    jdk = Path(os.environ["JAVA_HOME"]) / "bin"
    aapt = tools / ("aapt2" + suffix)
    java = jdk / ("java" + suffix)
    adb = (sdk / "platform-tools" / ("adb" + suffix), "-s", args.serial)
    if run(*adb, "shell", "getprop", "ro.kernel.qemu").strip() != "1":
        parser.error("Android virtual device required")
    signing = ROOT / ".local/android-signing"
    source = ROOT / "android/app/src/main"
    args.output.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory() as work:
        work = Path(work)
        manifest = work / "AndroidManifest.xml"
        manifest.write_text(f'<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="{TEST}">'
                            f'<application/><instrumentation android:name="{RUNNER}" android:targetPackage="{APP}"/>'
                            '</manifest>', encoding="utf-8")
        classes = work / "classes"
        classes.mkdir()
        res = work / "res.zip"
        run(aapt, "compile", "--dir", source / "res", "-o", res)
        run(aapt, "link", "-o", work / "resources.apk", "--java", work, "--manifest",
            source / "AndroidManifest.xml", "-I", android, res)
        run(jdk / ("javac" + suffix), "-encoding", "UTF-8", "--release", "8", "-classpath", android,
            "-d", classes, *sorted((source / "java").rglob("*.java")), *work.rglob("R.java"),
            ROOT / "android/tests/se/raspberryac/controller/WidgetTest.java")
        run(java, "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "26",
            "--lib", android, "--classpath", classes, "--output", work, *classes.rglob("WidgetTest*.class"))
        apk = work / "checks.apk"
        run(aapt, "link", "-I", android, "--min-sdk-version", "26", "--target-sdk-version", "36",
            "--manifest", manifest, "-o", apk)
        with zipfile.ZipFile(apk, "a", zipfile.ZIP_DEFLATED) as z:
            z.write(work / "classes.dex", "classes.dex")
        password = "file:" + str(signing / "password.txt")
        run(java, "-jar", tools / "lib/apksigner.jar", "sign", "--ks", signing / "raspberry-ac.p12",
            "--ks-pass", password, apk)
        run(*adb, "install", "-r", apk)
        try:
            run(*adb, "shell", "appwidget", "grantbind", "--package", APP, "--user", "0")
            log = run(*adb, "shell", "am", "instrument", "-w", "-e", "transport",
                      str(args.transport).lower(), TEST + "/" + RUNNER)
            print(log)
            if "widget checks passed" not in log:
                raise SystemExit(1)
            for name in (() if args.transport else ("widgets.png", "small.png")):
                run(*adb, "pull", f"/sdcard/Android/data/{APP}/files/{name}", args.output / name)
        finally:
            run(*adb, "shell", "appwidget", "revokebind", "--package", APP, "--user", "0")
            run(*adb, "uninstall", TEST)


if __name__ == "__main__":
    main()
