"""Exercise installation and update boundaries without root, apt or systemd."""
from contextlib import ExitStack, redirect_stdout
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "scripts"))
import install_pi


OVERLAYS = "[all]\ndtoverlay=gpio-ir,gpio_pin=23\ndtoverlay=gpio-ir-tx,gpio_pin=18\n"


class FakeSystem:
    def __init__(self):
        self.calls = []
        self.running = set()
        self.enabled = set()
        self.pending_restart = set()
        self.on_stop = None
        self.on_api_start = None
        self.fail_reload = False
        self.fail_api_check = False

    def __call__(self, args, check=True, **kwargs):
        self.calls.append(list(args))
        status, output = 0, ""
        if args[:3] == ["systemctl", "is-active", "--quiet"]:
            status = 0 if args[-1] in self.running else 3
        elif args[:3] == ["systemctl", "is-enabled", "--quiet"]:
            status = 0 if args[-1] in self.enabled else 1
        elif args[:2] == ["systemctl", "show"]:
            output = "loaded\n" if args[-1] in self.running | self.enabled | self.pending_restart else "not-found\n"
        elif args[:2] == ["systemctl", "stop"]:
            self.running.difference_update(args[2:])
            self.pending_restart.difference_update(args[2:])
            if self.on_stop:
                action, self.on_stop = self.on_stop, None
                action()
        elif args[:2] == ["systemctl", "start"]:
            self.running.update(args[2:])
            if "raspberry-ac-api.service" in args and self.on_api_start:
                action, self.on_api_start = self.on_api_start, None
                action()
        elif args == ["systemctl", "is-active", "raspberry-ac-api.service"] and self.fail_api_check:
            self.fail_api_check = False
            status = 1
        elif args[:2] == ["systemctl", "enable"]:
            self.enabled.update(args[2:])
        elif args[:2] == ["systemctl", "disable"]:
            self.enabled.difference_update(args[2:])
        elif args[:2] == ["systemctl", "reload"] and self.fail_reload:
            self.fail_reload = False
            status = 1
        elif "--features" in args:
            output = "Device can %s raw IR\n" % ("receive" if "lirc0" in " ".join(args) else "send")
        if status and check:
            raise subprocess.CalledProcessError(status, args)
        return SimpleNamespace(returncode=status, stdout=output, stderr="")


class BootOverlayTests(unittest.TestCase):
    def test_adds_under_all_without_modifying_existing_sections(self):
        original = "# Existing settings\n[pi4]\ndtoverlay=vc4-kms-v3d\n"
        result = install_pi.boot_config_with_overlays(original)
        self.assertTrue(result.startswith(original))
        self.assertIn(OVERLAYS, result.replace("# Raspberry AC (BCM GPIO numbering)\n", ""))
        self.assertEqual(result, install_pi.boot_config_with_overlays(result))

    def test_existing_correct_overlays_are_byte_for_byte_preserved(self):
        self.assertEqual(OVERLAYS, install_pi.boot_config_with_overlays(OVERLAYS))

    def test_conflicting_conditional_and_duplicate_overlays_are_rejected(self):
        for text in ("dtoverlay=gpio-ir,gpio_pin=18\n", "dtoverlay=gpio-ir\n",
                     "[pi3]\ndtoverlay=gpio-ir,gpio_pin=23\n",
                     OVERLAYS + "dtoverlay=gpio-ir,gpio_pin=23\n",
                     "dtoverlay=gpio-ir,gpio_pin=23,gpio_pin=24\n",
                     "dtoverlay=gpio-ir-tx,gpio_pin=18,invert=on\n"):
            with self.subTest(text=text), self.assertRaises(ValueError):
                install_pi.boot_config_with_overlays(text)


class PiInstallerTests(unittest.TestCase):
    def setUp(self):
        self.stack = ExitStack()
        self.addCleanup(self.stack.close)
        self.temporary = self.stack.enter_context(tempfile.TemporaryDirectory())
        self.base = Path(self.temporary)
        self.source = self.base / "release"
        self.source.joinpath("pi").mkdir(parents=True)
        for name in install_pi.MODULES:
            self.source.joinpath("pi", name).write_text("# Release module: " + name + "\n", encoding="utf-8")
        self.source.joinpath("pi/raspberry-ac-avahi.service").write_bytes(
            ROOT.joinpath("pi/raspberry-ac-avahi.service").read_bytes())
        self.source.joinpath("pi/raspberry-ac.apk").write_bytes(b"release APK")
        self.system = FakeSystem()
        self.installer = install_pi.Installer(self.source, install_pi.Account("alice", "/home/alice", 1001, 1001),
                                               root=self.base / "root", runner=self.system)
        self.config = self.installer.path(install_pi.BOOT_CONFIG)
        self.config.parent.mkdir(parents=True)
        self.config.write_text("# Unrelated boot settings\n[all]\n", encoding="utf-8")
        self.output = self.stack.enter_context(redirect_stdout(io.StringIO()))
        self.stack.enter_context(patch.object(install_pi.os, "chown", create=True))
        # Windows does not allow ordinary users to create symlinks. Linux uses the real operation.
        if os.name == "nt":
            self.stack.enter_context(patch.object(Path, "symlink_to"))

    def put(self, absolute, content):
        path = self.installer.path(absolute)
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_bytes(content)
        return path

    def state(self, active=None):
        return self.put(self.installer.state_dir / "energy.json",
                        json.dumps({"active": active, "config": {"enabled": True}}).encode())

    def ready_devices(self):
        self.config.write_text(OVERLAYS)
        for number in (0, 1):
            self.put("/dev/lirc%d" % number, b"")

    def test_dry_run_has_no_mutations_or_external_commands(self):
        before = self.config.read_bytes()
        self.installer.install(dry_run=True)
        self.assertEqual(self.system.calls, [])
        self.assertEqual(self.config.read_bytes(), before)
        self.assertFalse(self.installer.path(self.installer.project).exists())
        self.assertIn("Dry run complete", self.output.getvalue())

    def test_fresh_install_enables_but_does_not_start_until_manual_reboot(self):
        before = self.config.read_bytes()
        self.installer.install()
        self.assertEqual(self.installer.path(self.installer.project / "ac_ir.py").read_bytes(),
                         self.source.joinpath("pi/ac_ir.py").read_text().encode("utf-8"))
        self.assertEqual(self.installer.path(self.installer.project / "raspberry-ac.apk").read_bytes(), b"release APK")
        api = self.installer.path("/etc/systemd/system/raspberry-ac-api.service").read_text()
        self.assertIn("User=alice\n", api)
        self.assertIn("/home/alice/raspberry-ac/ac_api.py", api)
        self.assertIn("SupplementaryGroups=gpio", api)
        self.assertTrue(set(install_pi.SERVICES).issubset(self.system.enabled))
        self.assertFalse(set(install_pi.SERVICES) & self.system.running)
        self.assertEqual(self.installer.path(self.installer.backup_dir / "boot/firmware/config.txt").read_bytes(), before)
        self.assertIn("sudo reboot", self.output.getvalue())
        self.assertFalse(any("--send" in " ".join(call) for call in self.system.calls))

    def test_ready_update_preserves_state_pairing_and_existing_apk_when_not_in_bundle(self):
        self.ready_devices()
        state = self.state()
        auth = self.put(self.installer.state_dir / "network/auth.json", b'private pairing state')
        apk = self.put(self.installer.project / "raspberry-ac.apk", b"old signed app")
        self.source.joinpath("pi/raspberry-ac.apk").unlink()
        self.installer.apk = None
        before = (state.read_bytes(), auth.read_bytes())
        self.system.running.update(install_pi.SERVICES)
        self.installer.install()
        self.assertEqual((state.read_bytes(), auth.read_bytes()), before)
        self.assertEqual(apk.read_bytes(), b"old signed app")
        self.assertEqual(self.config.read_text(), OVERLAYS)
        self.assertTrue(set(install_pi.SERVICES).issubset(self.system.running))

    def test_owned_off_refuses_before_any_external_operation(self):
        self.state({"id": "pending", "deadline": 123})
        with self.assertRaisesRegex(ValueError, "restoration"):
            self.installer.install()
        self.assertEqual(self.system.calls, [])

    def test_unreadable_or_invalid_ownership_fails_closed(self):
        for content in (b"broken", b"[]", b"{}"):
            self.put(self.installer.state_dir / "energy.json", content)
            with self.subTest(content=content), self.assertRaisesRegex(ValueError, "verify energy state"):
                self.installer.install()
        self.assertEqual(self.system.calls, [])

    def test_owned_off_racing_with_dependency_install_restarts_previous_worker_and_aborts(self):
        self.ready_devices()
        self.state()
        self.system.running.update(install_pi.SERVICES)
        self.system.on_stop = lambda: self.state({"id": "began-during-apt"})
        with self.assertRaisesRegex(ValueError, "restoration"):
            self.installer.install()
        self.assertTrue(set(install_pi.SERVICES).issubset(self.system.running))
        self.assertFalse(self.installer.path(self.installer.project / "ac_ir.py").exists())

    def test_inactive_worker_with_pending_restart_is_stopped_before_file_changes(self):
        self.ready_devices()
        self.state()
        self.system.pending_restart.add(install_pi.SERVICES[0])
        original_write = self.installer.write

        def checked_write(*args, **kwargs):
            self.assertFalse(self.system.pending_restart,
                             "An automatic restart could create ownership during module replacement")
            return original_write(*args, **kwargs)

        with patch.object(self.installer, "write", side_effect=checked_write):
            self.installer.install()
        self.assertIn(["systemctl", "stop", install_pi.SERVICES[0]], self.system.calls)

    def test_racing_owned_off_restores_activating_worker_even_when_not_previously_active(self):
        self.ready_devices()
        self.state()
        self.system.pending_restart.add(install_pi.SERVICES[0])
        self.system.on_stop = lambda: self.state({"id": "raced-activating-api"})
        with self.assertRaisesRegex(ValueError, "restoration"):
            self.installer.install()
        self.assertIn(install_pi.SERVICES[0], self.system.running)

    def test_service_failure_restores_files_and_prior_service_state(self):
        self.ready_devices()
        state = self.state()
        previous = self.put(self.installer.project / "ac_ir.py", b"# Previous working release\n")
        self.system.running.update(install_pi.SERVICES)
        self.system.enabled.update(install_pi.SERVICES)
        self.system.fail_reload = True
        with self.assertRaises(subprocess.CalledProcessError):
            self.installer.install()
        self.assertEqual(previous.read_bytes(), b"# Previous working release\n")
        self.assertFalse(self.installer.path(self.installer.project / "energy_clock.py").exists())
        self.assertTrue(set(install_pi.SERVICES).issubset(self.system.running))
        self.assertIsNone(json.loads(state.read_text())["active"])

    def test_syntax_error_aborts_before_apt_or_stopping_services(self):
        self.source.joinpath("pi/energy_clock.py").write_text("def broken(\n")
        with self.assertRaises(SyntaxError):
            self.installer.install()
        self.assertEqual(self.system.calls, [])

    def test_startup_ownership_keeps_current_worker_even_if_final_health_check_fails(self):
        self.ready_devices()
        self.state()
        self.put(self.installer.project / "ac_api.py", b"# Previous version\n")
        # The old API was inactive, but the user's enabled schedule starts OFF
        # as soon as the new API starts. Its startup health check then fails.
        self.system.on_api_start = lambda: self.state({"id": "new-startup-off"})
        self.system.fail_api_check = True
        with self.assertRaises(subprocess.CalledProcessError):
            self.installer.install()
        self.assertIn(install_pi.SERVICES[0], self.system.running)
        self.assertEqual(self.installer.path(self.installer.project / "ac_api.py").read_bytes(),
                         self.source.joinpath("pi/ac_api.py").read_text().encode("utf-8"))
        self.assertIn("retained for restoration", self.output.getvalue())

    def test_other_account_installation_cannot_be_silently_replaced(self):
        unit = self.put("/etc/systemd/system/raspberry-ac-api.service", b"[Service]\nUser=pi\n")
        with self.assertRaisesRegex(ValueError, "--user pi"):
            self.installer.install()
        unit.write_bytes(b"[Service]\nExecStart=/usr/bin/python3 /srv/ac_api.py serve\n")
        with self.assertRaisesRegex(ValueError, "explicit login account"):
            self.installer.install()
        self.assertEqual(self.system.calls, [])

    def test_custom_state_paths_and_service_overrides_are_not_silently_abandoned(self):
        unit = self.put("/etc/systemd/system/raspberry-ac-api.service",
                        b"[Service]\nUser=alice\nEnvironment=RASPBERRY_AC_STATE_DIR=/srv/custom-state\n")
        with self.assertRaisesRegex(ValueError, "custom state"):
            self.installer.install()
        unit.write_bytes(b"[Service]\nUser=alice\nEnvironment=HOME=/srv/custom-home\n")
        with self.assertRaisesRegex(ValueError, "custom state"):
            self.installer.install()
        unit.write_bytes(b"[Service]\nUser=alice\n")
        self.put("/etc/systemd/system/raspberry-ac-api.service.d/custom.conf", b"[Service]\nEnvironmentFile=/srv/private\n")
        with self.assertRaisesRegex(ValueError, "drop-ins"):
            self.installer.install()
        self.assertEqual(self.system.calls, [])


if __name__ == "__main__":
    unittest.main()
