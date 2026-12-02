#!/usr/bin/env python3
"""Install or update Raspberry AC on Raspberry Pi OS, without sending test IR.

Run with sudo, using the account that will own the controller. Home-directory
state, paired phones and enabled scheduling are preserved. Existing automation
can resume when the service starts; updates refuse a scheduler-owned OFF.
"""
import argparse
from dataclasses import dataclass
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile


MODULES = ("ac_ir.py", "toshiba.py", "controller.py", "ac_api.py", "dht22_recovery.py",
           "energy_clock.py", "energy_prices.py", "energy_planner.py", "energy_manager.py")
SERVICES = ("raspberry-ac-api.service", "raspberry-ac-receiver.service")
PACKAGES = ("python3", "v4l-utils", "avahi-daemon", "systemd-timesyncd", "tzdata")
BOOT_CONFIG = Path("/boot/firmware/config.txt")


@dataclass
class Account:
    name: str
    home: str
    uid: int
    gid: int


def find_account(name):
    import pwd  # The installer is Linux-only; pure planning tests also run on Windows.
    entry = pwd.getpwnam(name)
    account = Account(entry.pw_name, entry.pw_dir, entry.pw_uid, entry.pw_gid)
    if account.uid < 1000 or not re.fullmatch(r"[a-z_][a-z0-9_-]*\$?", account.name):
        raise ValueError("Choose an ordinary, non-root Raspberry Pi login account")
    if (not re.fullmatch(r"/[A-Za-z0-9_./-]+", account.home)
            or Path(account.home) in (Path("/"), Path("/root"))):
        raise ValueError("The login account needs a normal absolute home directory")
    return account


def boot_config_with_overlays(text):
    """Preserve existing settings; refuse ambiguous/conflicting IR overlays."""
    wanted = {"gpio-ir": 23, "gpio-ir-tx": 18}
    found = set()
    section = "all"
    for number, line in enumerate(text.splitlines(), 1):
        line = line.split("#", 1)[0].strip()
        if line.startswith("[") and line.endswith("]"):
            section = line[1:-1].strip()
        match = re.fullmatch(r"dtoverlay\s*=\s*(gpio-ir(?:-tx)?)(?:,(.*))?", line)
        if not match:
            continue
        name, options = match.groups()
        # The public wiring uses the kernel overlays' normal polarity. Guessing
        # at extra pin/polarity options could silently select the wrong hardware.
        pin = re.fullmatch(r"\s*gpio_pin\s*=\s*(\d+)\s*", options or "")
        if name in found or section != "all" or not pin or int(pin[1]) != wanted[name]:
            raise ValueError("Conflicting, duplicate or conditional IR overlay at config.txt line %d; "
                             "use GPIO23 receive/GPIO18 transmit once under [all]" % number)
        found.add(name)
    missing = [name for name in wanted if name not in found]
    if not missing:
        return text
    return text.rstrip() + "\n\n[all]\n# Raspberry AC (BCM GPIO numbering)\n" + "".join(
        "dtoverlay=%s,gpio_pin=%d\n" % (name, wanted[name]) for name in missing)


def require_unowned(state_dir):
    """Never interrupt the service responsible for restoring a scheduled OFF."""
    path = Path(state_dir) / "energy.json"
    if not path.exists():
        return
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        if not isinstance(data, dict) or "active" not in data:
            raise ValueError("Missing ownership record")
    except (ValueError, OSError) as exc:
        raise ValueError("Cannot verify energy state; leave the running installation unchanged") from exc
    if data["active"] is not None:
        raise ValueError("A scheduled OFF still owns a restoration. Pause automation in the app, "
                         "wait for restoration, then retry the update. No state was changed.")


def service_units(account):
    project = account.home + "/raspberry-ac"
    common = ("Type=simple\nUser=%s\nSupplementaryGroups=gpio\nEnvironment=HOME=%s\n"
              "Environment=RASPBERRY_AC_STATE_DIR=%s/.local/state/raspberry-ac\n"
              "Restart=on-failure\nRestartSec=3\nNoNewPrivileges=true\nPrivateTmp=true\n"
              % (account.name, account.home, account.home))
    receiver = ("[Unit]\nDescription=Remember Toshiba settings from the original remote\n"
                "After=systemd-udev-trigger.service\n\n[Service]\n" + common +
                "ExecStart=/usr/bin/python3 %s/ac_ir.py watch\n\n[Install]\n"
                "WantedBy=multi-user.target\n" % project)
    api = ("[Unit]\nDescription=Raspberry AC local API and electricity-price scheduler\n"
           "Wants=network-online.target avahi-daemon.service systemd-timesyncd.service\n"
           "After=network-online.target systemd-timesyncd.service\n\n[Service]\n" + common +
           "ExecStart=/usr/bin/python3 %s/ac_api.py serve\n"
           "ProtectSystem=strict\nProtectHome=read-only\nReadWritePaths=%s/.local/state/raspberry-ac\n"
           "RestrictAddressFamilies=AF_UNIX AF_INET AF_NETLINK\n\n[Install]\n"
           "WantedBy=multi-user.target\n" % (project, account.home))
    return {SERVICES[0]: api, SERVICES[1]: receiver}


class Installer:
    """The root and runner are injectable for isolated, non-root lifecycle tests."""
    def __init__(self, source, account, apk=None, root=Path("/"), runner=subprocess.run):
        self.source = Path(source)
        self.account = account
        self.root = Path(root)
        self.runner = runner
        self.project = Path(account.home) / "raspberry-ac"
        self.state_dir = Path(account.home) / ".local/state/raspberry-ac"
        self.apk = Path(apk) if apk else next((path for path in (
            self.source / "pi/raspberry-ac.apk", self.source / "raspberry-ac.apk",
            self.source / "android/app/build/outputs/apk/raspberry-ac.apk") if path.is_file()), None)
        self.backups = []
        self.backup_dir = Path("/var/backups/raspberry-ac") / (
            "install-" + datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ") + "-%d" % os.getpid())

    def path(self, absolute):
        return self.root / Path(absolute).as_posix().lstrip("/")

    def run(self, *args, **kwargs):
        return self.runner(list(args), check=True, **kwargs)

    def active(self, service):
        return self.runner(["systemctl", "is-active", "--quiet", service], check=False).returncode == 0

    def payloads(self):
        result = {}
        for name in MODULES:
            content = (self.source / "pi" / name).read_text(encoding="utf-8")
            compile(content, name, "exec")
            result[self.project / name] = (content.encode("utf-8"), 0o755 if name == "ac_ir.py" else 0o644)
        for name, content in service_units(self.account).items():
            result[Path("/etc/systemd/system") / name] = (content.encode("utf-8"), 0o644)
        result[Path("/etc/avahi/services/raspberry-ac.service")] = (
            (self.source / "pi/raspberry-ac-avahi.service").read_bytes(), 0o644)
        result[Path("/etc/udev/rules.d/70-raspberry-ac-ir.rules")] = (
            b'KERNEL=="lirc[0-9]*", GROUP="gpio", MODE="0660"\n', 0o644)
        if self.apk:
            result[self.project / "raspberry-ac.apk"] = (self.apk.read_bytes(), 0o644)
        return result

    def preflight(self):
        # Prevent choosing a second account and silently abandoning its old pairing/ownership.
        installed = self.path("/etc/systemd/system/raspberry-ac-api.service")
        if installed.exists():
            unit = installed.read_text()
            user = re.search(r"^User=(.+)$", unit, re.MULTILINE)
            if not user:
                raise ValueError("Existing API has no explicit login account; review its state location before updating")
            if user[1].strip() != self.account.name:
                raise ValueError("Existing API uses another account; rerun with --user " + user[1].strip())
            if ("--state-dir" in unit or "EnvironmentFile=" in unit or
                    any(("RASPBERRY_AC_STATE_DIR=" in line and line.strip() !=
                         "Environment=RASPBERRY_AC_STATE_DIR=" + self.state_dir.as_posix()) or
                        (line.startswith("Environment=") and "HOME=" in line and
                         line.strip() != "Environment=HOME=" + self.account.home)
                        for line in unit.splitlines())):
                raise ValueError("Existing API uses custom state configuration; preserve it and review the update manually")
        for service in SERVICES:
            if list(self.path("/etc/systemd/system/" + service + ".d").glob("*.conf")):
                raise ValueError("Custom service drop-ins found; review them before using the standard installer")
        for path in (self.project, self.state_dir):
            if self.path(path).is_symlink():
                raise ValueError("Installation/state directory must not be a symlink: " + str(path))
        require_unowned(self.path(self.state_dir))
        old_config = self.path(BOOT_CONFIG).read_text(encoding="utf-8")
        new_config = boot_config_with_overlays(old_config)
        result = self.payloads()
        link = self.path("/usr/local/bin/ac-ir")
        if link.exists() and not link.is_symlink():
            raise ValueError("/usr/local/bin/ac-ir already exists and is not a symlink")
        return result, old_config, new_config

    def snapshot(self, absolute):
        path = self.path(absolute)
        if path.is_symlink():
            self.backups.append((absolute, "link", os.readlink(path), None))
        elif path.exists():
            backup = self.path(self.backup_dir / Path(absolute).as_posix().lstrip("/"))
            backup.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
            shutil.copy2(path, backup)
            self.backups.append((absolute, "file", backup, path.stat()))
        else:
            self.backups.append((absolute, "absent", None, None))

    def write(self, absolute, content, mode=0o644):
        path = self.path(absolute)
        path.parent.mkdir(parents=True, exist_ok=True)
        with tempfile.NamedTemporaryFile(dir=str(path.parent), delete=False) as out:
            temporary = Path(out.name)
            out.write(content)
            out.flush()
            os.fsync(out.fileno())
        try:
            temporary.chmod(mode)
            if absolute.parent == self.project:
                os.chown(temporary, self.account.uid, self.account.gid)
            os.replace(temporary, path)
        finally:
            if temporary.exists():
                temporary.unlink()

    def rollback(self):
        for absolute, kind, previous, info in reversed(self.backups):
            path = self.path(absolute)
            if path.exists() or path.is_symlink():
                path.unlink()
            if kind == "link":
                path.symlink_to(previous)
            elif kind == "file":
                shutil.copy2(previous, path)
                os.chown(path, info.st_uid, info.st_gid)

    def devices_ready(self):
        features = []
        for path in sorted(self.path("/dev").glob("lirc[0-9]*")):
            result = self.runner(["runuser", "-u", self.account.name, "--", "env", "LC_ALL=C",
                                  "ir-ctl", "--device=" + str(path), "--features"],
                                 check=False, capture_output=True, text=True)
            if result.returncode == 0:
                features.append(result.stdout)
        return all(sum("Device can %s raw IR" % direction in value for value in features) == 1
                   for direction in ("receive", "send"))

    def install(self, dry_run=False):
        payloads, old_config, new_config = self.preflight()
        reboot = old_config != new_config
        if dry_run:
            print("Install account: %s\nProject: %s\nState kept: %s" %
                  (self.account.name, self.project, self.state_dir))
            print("Packages: " + " ".join(PACKAGES))
            print("Boot overlays: " + ("add GPIO23/GPIO18; manual reboot needed" if reboot else "already configured"))
            print("APK: " + (str(self.apk) if self.apk else "not included; existing download preserved"))
            print("Enable receiver/API/Avahi/NTP. Existing enabled schedules may resume on startup.")
            print("Dry run complete; no files, packages, services or IR changed.")
            return

        # Install dependencies while the old scheduler can still restore any new OFF.
        self.run("apt-get", "-o", "Acquire::Retries=3", "update")
        self.run("apt-get", "-o", "Acquire::Retries=3", "install", "-y", *PACKAGES,
                 env=dict(os.environ, DEBIAN_FRONTEND="noninteractive"))
        self.run("groupadd", "--force", "gpio")
        self.run("usermod", "-a", "-G", "gpio", self.account.name)
        running = {service: self.active(service) for service in SERVICES}
        enabled = {service: self.runner(["systemctl", "is-enabled", "--quiet", service],
                                       check=False).returncode == 0 for service in SERVICES}
        loaded = [service for service in SERVICES if self.run(
            "systemctl", "show", "--property=LoadState", "--value", service,
            capture_output=True, text=True).stdout.strip() != "not-found"]
        try:
            if loaded:
                # Also cancel an inactive/activating service's pending automatic
                # restart. is-active alone would leave a race during file writes.
                self.run("systemctl", "stop", *loaded)
            # An OFF may have begun during apt. Restore the old service and abort.
            require_unowned(self.path(self.state_dir))
        except Exception:
            restore_api = False
            try:
                require_unowned(self.path(self.state_dir))
            except ValueError:
                restore_api = SERVICES[0] in loaded
            for service, was_running in running.items():
                if was_running or (service == SERVICES[0] and restore_api):
                    self.run("systemctl", "start", service)
            raise

        try:
            # Do not leave root-owned .local/state parents on a fresh user account.
            for path in (Path(self.account.home) / ".local", Path(self.account.home) / ".local/state"):
                real = self.path(path)
                if not real.exists():
                    real.mkdir(parents=True)
                    os.chown(real, self.account.uid, self.account.gid)
            for path in (self.project, self.state_dir):
                real = self.path(path)
                real.mkdir(parents=True, exist_ok=True)
                os.chown(real, self.account.uid, self.account.gid)
            self.path(self.state_dir).chmod(0o700)
            changes = dict(payloads)
            if reboot:
                changes[BOOT_CONFIG] = (new_config.encode("utf-8"), 0o644)
            for absolute, (content, mode) in changes.items():
                self.snapshot(absolute)
                self.write(absolute, content, mode)
            link = Path("/usr/local/bin/ac-ir")
            self.snapshot(link)
            real = self.path(link)
            real.parent.mkdir(parents=True, exist_ok=True)
            if real.is_symlink():
                real.unlink()
            real.symlink_to(self.project / "ac_ir.py")
            self.run("udevadm", "control", "--reload-rules")
            self.run("udevadm", "trigger", "--subsystem-match=lirc")
            self.run("systemctl", "daemon-reload")
            self.run("systemctl", "enable", "--now", "avahi-daemon.service", "systemd-timesyncd.service")
            self.run("systemctl", "enable", *SERVICES)
            self.run("systemctl", "reload", "avahi-daemon.service")
            ready = self.devices_ready()
            if not reboot and ready:
                # Starting a previously enabled scheduler can send IR. Complete
                # all remaining setup and verify the passive receiver first.
                self.run("systemctl", "start", SERVICES[1])
                self.run("systemctl", "is-active", SERVICES[1])
                self.run("systemctl", "start", SERVICES[0])
                self.run("systemctl", "is-active", SERVICES[0])
        except Exception as installation_error:
            try:
                require_unowned(self.path(self.state_dir))
            except ValueError:
                # Even a failing startup check could follow a successful OFF.
                # Keep the current files and its restoration worker responsible.
                self.runner(["systemctl", "daemon-reload"], check=False)
                result = self.runner(["systemctl", "start", SERVICES[0]], check=False)
                print("Installation incomplete; ownership appeared during startup, so files were retained for restoration.")
                if result.returncode:
                    print("API restart failed. Restore it promptly: sudo systemctl start raspberry-ac-api.service")
                else:
                    print("API retained for restoration. Pause automation, wait for ON, then retry the installer.")
                raise installation_error
            # A partially installed new unit may not have reached daemon-reload.
            self.runner(["systemctl", "stop", *SERVICES], check=False)
            for service, was_enabled in enabled.items():
                if not was_enabled:
                    self.runner(["systemctl", "disable", service], check=False)
            self.rollback()
            self.run("systemctl", "daemon-reload")
            for service, was_running in running.items():
                if was_running:
                    self.run("systemctl", "start", service)
            raise

        print("Installed Raspberry AC for %s. State and paired phones preserved." % self.account.name)
        print("File backups: " + str(self.backup_dir))
        if reboot:
            print("IR overlays changed. Services are enabled but stopped; reboot when ready: sudo reboot")
        elif not ready:
            print("IR devices are not ready. Services are enabled but stopped. Reboot if overlays were just added,")
            print("then run ac-ir status. Check GPIO23/GPIO18 overlays and device permissions if still missing.")
        else:
            print("API and passive receiver started. Previously enabled price schedules resume.")
        print("Fresh installations keep price automation disabled. Validate your heat pump before enabling it.")
        print("Log out/in for manual ac-ir device access after your account's gpio group changes.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--user", default=os.environ.get("SUDO_USER"),
                        help="Existing Pi login account (default: the account invoking sudo)")
    parser.add_argument("--apk", type=Path, help="Optional signed Android APK to serve at /app.apk")
    parser.add_argument("--dry-run", action="store_true", help="Read-only install plan; do not change the Pi")
    args = parser.parse_args()
    if sys.platform != "linux":
        parser.error("Run this installer on the Raspberry Pi, not on your PC")
    if not args.user:
        parser.error("Supply --user LOGIN when running directly as root")
    if not args.dry_run and os.geteuid() != 0:
        parser.error("Run with sudo: sudo bash scripts/install_pi.sh --user \"$USER\"")
    if not Path("/run/systemd/system").is_dir() or not BOOT_CONFIG.is_file():
        parser.error("Expected Raspberry Pi OS with systemd and /boot/firmware/config.txt")
    try:
        Installer(Path(__file__).resolve().parents[1], find_account(args.user), args.apk).install(args.dry_run)
    except (ValueError, KeyError, OSError, SyntaxError, subprocess.CalledProcessError) as exc:
        parser.exit(1, "Installation stopped: %s\n" % exc)


if __name__ == "__main__":
    main()
