"""Check the initial image, backups and app-only update guards without a serial port."""
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import flash


class FlashLayout(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.backing = b"old!" * (flash.SIZE // 4)
        self.writes = []
        self.status = {"id": "test", "armed": False, "owned": False, "storage": True}
        for target in [patch.object(flash, "BUILD", self.root),
                       patch.object(flash, "APK", self.root / "app.apk"),
                       patch.object(flash.usb, "PRIVATE", self.root),
                       patch.object(flash.usb, "exchange", return_value=self.status),
                       patch.object(flash, "run", self.run_tool)]:
            target.start()
            self.addCleanup(target.stop)
        for name in ("bootloader", "partitions", "firmware"):
            (self.root / (name + ".bin")).write_bytes(name.encode())
        flash.APK.write_bytes(b"PK\x03\x04demo")

    def run_tool(self, port, op, *args, **kwargs):
        self.assertEqual(port, "test")
        if op == "flash-id":
            return "ESP32-D0WD-V3\nMAC: 00:00:00:00:00:00\nDetected flash size: 4MB"
        if op == "read-flash":
            Path(args[-1]).write_bytes(self.backing)
            return
        if op == "write-flash":
            self.assertEqual(args[0], "--compress")
            args = args[1:]
        else:
            self.assertEqual(op, "verify-flash")
        for addr, path in zip(args[::2], args[1::2]):
            pos = int(addr, 0)
            data = Path(path).read_bytes()
            if op == "write-flash":
                self.writes.append(pos)
                self.backing = self.backing[:pos] + data + self.backing[pos+len(data):]
            elif self.backing[pos:pos+len(data)] != data:
                raise SystemExit("different image")

    def invoke(self, *args):
        with patch.object(sys, "argv", ["flash.py", "--port", "test", *args]):
            flash.main()

    def test_backup_layout_and_replacement_guard(self):
        original = self.backing
        self.invoke("install", "--replace-original", "--include-apk")
        self.assertEqual(next(self.root.glob("original-*/flash.bin")).read_bytes(), original)
        self.assertEqual(self.backing[0x1000:0x100a], b"bootloader")
        self.assertEqual(self.backing[0x8000:0x800a], b"partitions")
        self.assertEqual(set(self.backing[0x9000:0x20000]), {255})
        self.assertEqual(self.backing[0x20000:0x20008], b"firmware")
        self.assertEqual(self.backing[0x3c0000:0x3c000c], b"\x08\0\0\0PK\x03\x04demo")
        self.assertEqual(len(self.backing), flash.SIZE)
        with self.assertRaises(SystemExit):
            self.invoke("install", "--replace-original")
        self.assertEqual(self.writes, [0])

    def test_preserve_nvs_and_history(self):
        self.invoke("install", "--replace-original")
        (self.root / "identity.txt").write_text("test")
        self.invoke("update")
        self.invoke("apk")
        self.invoke("verify", "--include-apk")
        self.assertEqual(self.writes, [0, 0x20000, 0x3c0000])
        (self.root / "partitions.bin").write_bytes(b"new")
        with self.assertRaises(SystemExit):
            self.invoke("update")
        self.assertEqual(len(self.writes), 3)


if __name__ == "__main__":
    unittest.main()
