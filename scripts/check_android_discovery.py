"""Run the native Android local-DNS regression checks using the app's Java code."""
import argparse
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--java", type=Path,
                        default=Path(os.environ["JAVA_HOME"]) if os.environ.get("JAVA_HOME") else None)
    parser.add_argument("--dns", help="Optional local DNS server for a live, read-only lookup")
    args = parser.parse_args()
    if args.java is None:
        parser.error("Set JAVA_HOME or pass --java")
    suffix = ".exe" if os.name == "nt" else ""
    app = ROOT / "android/app/src/main/java/se/raspberryac/controller/LanDns.java"
    checks = ROOT / "android/tests/se/raspberryac/controller/LanDnsTest.java"
    route = ROOT / "android/app/src/main/java/se/raspberryac/controller/RouteProbe.java"
    route_checks = ROOT / "android/tests/se/raspberryac/controller/RouteProbeTest.java"
    temporary_root = ROOT / ".local/android-checks"
    temporary_root.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="discovery-", dir=str(temporary_root)) as directory:
        subprocess.run([str(args.java / ("bin/javac" + suffix)), "--release", "8",
                        "-encoding", "UTF-8", "-d", directory, str(app), str(checks),
                        str(route), str(route_checks)], check=True)
        command = [str(args.java / ("bin/java" + suffix)), "-cp", directory,
                   "se.raspberryac.controller.LanDnsTest"]
        if args.dns:
            command += [args.dns]
        subprocess.run(command, check=True)
        subprocess.run([str(args.java / ("bin/java" + suffix)), "-cp", directory,
                        "se.raspberryac.controller.RouteProbeTest"], check=True)


if __name__ == "__main__":
    main()
