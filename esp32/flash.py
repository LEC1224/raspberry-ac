"""USB installer for the classic 4 MiB ESP32 and this project's custom layout."""
import argparse
import hashlib
from pathlib import Path
import re
import subprocess
import sys
import tempfile

import usb

HERE = Path(__file__).resolve().parent
BUILD = HERE / ".pio/build/esp32dev"
APK = HERE.parent / "android/app/build/outputs/apk/esp32-ac.apk"
SIZE = 4 * 1024 * 1024


def run(port, *args, hold=False):
    cmd = [sys.executable, "-m", "esptool", "--chip", "esp32", "--port", port,
           "--baud", "460800", "--after", "no-reset" if hold else "hard-reset", *args]
    result = subprocess.run(cmd, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode:
        # Logs can identify a board. Keep them with the backup.
        log = usb.PRIVATE / "flash-error.log"
        log.write_bytes(result.stdout)
        raise SystemExit(f"{args[0]} failed. See {log}")
    return result.stdout.decode(errors="replace")


def parts(work, firmware, apk):
    files = []
    if firmware:
        for offset, name, maximum in [(0x1000, "bootloader", 0x7000), (0x8000, "partitions", 0x1000),
                                      (0x20000, "firmware", 0x180000)]:
            path = BUILD / (name + ".bin")
            if not 0 < path.stat().st_size <= maximum:
                raise ValueError(f"Invalid size of {path}")
            files.append((offset, path))
    if apk:
        data = APK.read_bytes()
        if not data.startswith(b"PK\x03\x04") or len(data) > 0x40000 - 4:
            raise ValueError("Invalid or oversized ESP32 APK")
        path = work / "apk.bin"
        path.write_bytes(len(data).to_bytes(4, "little") + data)
        files.append((0x3c0000, path))
    return files


def locations(files):
    return [v for offset, file in files for v in (hex(offset), str(file))]


def install(port, mac, files, work):
    # Read twice (read + device digest) before replacing anything. Keep one
    # immutable original per board. A rerun requires an identical source image.
    directory = usb.PRIVATE / ("original-" + mac.replace(":", ""))
    directory.mkdir(exist_ok=True)
    backup = directory / "flash.bin"
    if not backup.exists():
        temp = directory / "incomplete.bin"
        run(port, "read-flash", "0", hex(SIZE), str(temp), hold=True)
        if temp.stat().st_size != SIZE:
            raise SystemExit("Incomplete backup")
        run(port, "verify-flash", "0", str(temp), hold=True)
        temp.rename(backup)
        (directory / "sha256.txt").write_text(hashlib.sha256(backup.read_bytes()).hexdigest())
    if (backup.stat().st_size != SIZE or
            hashlib.sha256(backup.read_bytes()).hexdigest() != (directory / "sha256.txt").read_text()):
        raise SystemExit("Original image has changed")
    run(port, "verify-flash", "0", str(backup), hold=True)
    print("Original flash backed up and verified in", directory)
    # Blank OTA metadata deliberately selects the first valid slot (app0).
    # All other application, history and NVS data must start erased.
    image = bytearray(b"\xff" * SIZE)
    for offset, path in files:
        data = path.read_bytes()
        image[offset:offset+len(data)] = data
    path = work / "initial.bin"
    path.write_bytes(image)
    run(port, "write-flash", "--compress", "0", str(path), hold=True)
    run(port, "verify-flash", "0", str(path))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("op", choices=["install", "update", "apk", "verify"])
    parser.add_argument("--port", required=True)
    parser.add_argument("--include-apk", action="store_true")
    parser.add_argument("--replace-original", action="store_true",
                        help="Initial install only. Replaces all 4 MiB after a verified backup.")
    args = parser.parse_args()
    port = args.port
    usb.PRIVATE.mkdir(parents=True, exist_ok=True)
    marker = usb.PRIVATE / "identity.txt"
    if args.op == "install":
        if not args.replace_original or marker.exists():
            parser.error("Use --replace-original only for first install in an unbound workspace")
    else:
        status = usb.exchange(port, {"op": "status"})
        if not marker.exists() or marker.read_text().strip() != status["id"]:
            parser.error("Controller does not match the paired USB workspace")
        if status["armed"] or status["owned"] or not status["storage"]:
            parser.error("Check storage and disarm the controller before updating")
    with tempfile.TemporaryDirectory(dir=usb.PRIVATE) as tmp:
        work = Path(tmp)
        files = parts(work, args.op != "apk", args.op == "apk" or args.include_apk)
        info = run(port, "flash-id", hold=True)
        mac = re.search(r"(?i)MAC:\s+([0-9a-f:]{17})", info)
        if not mac or "Detected flash size: 4MB" not in info or "ESP32-D0WD" not in info:
            parser.error("Expected a classic 4 MiB ESP32-D0WD")
        if args.op == "install":
            install(port, mac.group(1), files, work)
        elif args.op == "verify":
            run(port, "verify-flash", *locations(files))
        else:
            run(port, "verify-flash", "0x8000", str(BUILD / "partitions.bin"), hold=True)
            selected = locations([(offset, p) for offset, p in files if offset >= 0x20000])
            run(port, "write-flash", "--compress", *selected, hold=True)
            run(port, "verify-flash", *selected)
    print("Flash verification passed")


if __name__ == "__main__":
    main()
