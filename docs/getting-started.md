# Getting started

This guide installs Raspberry AC 1.0 on a standard Raspberry Pi OS system. Start
with [the compatibility list](compatibility.md): the built-in controller is
verified with Toshiba remote **WH-TG01NE 20316A**, not every AC or heat pump.

## 1. Gather the parts

| Part | What to use |
| --- | --- |
| Raspberry Pi | Verified: **3 Model B+** |
| Power and storage | Reliable Pi power supply, microSD and a card reader |
| Infrared transceiver | **Adafruit 5990**, including its fitted LED driver |
| Wiring | Four suitable jumper wires; fit/solder headers if your board needs them |
| Network | Home Wi-Fi with internet for price downloads; optional Ethernet for setup |
| Phone | Android **8.0 or later** on that home Wi-Fi |
| Original remote | Keep it available for initial settings and physical verification |

You also need a computer for Raspberry Pi Imager and an SSH terminal. No monitor
or keyboard is required for the Pi when remote access is configured in Imager.
The [wall case](https://github.com/LEC1224/raspberry-ac/tree/main/mechanical) is optional; test the electronics and IR
path before enclosing them.

## 2. Prepare Raspberry Pi OS

Use [Raspberry Pi Imager](https://www.raspberrypi.com/software/) to write
**Raspberry Pi OS Lite (64-bit), Trixie** for your Pi. The official
[headless setup guide](https://www.raspberrypi.com/documentation/computers/getting-started.html)
covers writing and personalizing the card. Writing an OS erases the selected
card, so check that Imager has the intended device.

In Imager's customization screens:

- Set the hostname to **`raspberry-ac`**. This matches the app's DNS fallbacks.
- Create **your own username** and password; the installer does not require `pi`.
- Configure your home Wi-Fi and its country, and choose the appropriate timezone.
- Enable SSH, preferably using your public SSH key.

Finish writing/verification, insert the card and boot the Pi. From a terminal on
your computer, replacing `your-user` with the username you selected:

```bash
ssh your-user@raspberry-ac.local
```

If `.local` is unavailable on your computer, try `raspberry-ac.lan` when your
router supplies that name, or find the Pi in the router's connected-device list.
The phone app normally discovers the service without a fixed IP. Check a new SSH
host key against the Pi's identity; do not bypass an unexpected key-change warning.

## 3. Connect the IR board

If the Pi is running, shut it down with `sudo poweroff`, wait about 20 seconds,
then unplug power before connecting wires.

| Adafruit 5990 pad | Pi connection | Physical header pin |
| --- | --- | ---: |
| VIN | **3.3 V** | **1** |
| GND | Ground | **6** |
| IRin | **BCM GPIO23**, receiver into Pi | **16** |
| IRout | **BCM GPIO18**, Pi to LED driver | **12** |

Use the labels on the board and a Pi header pinout. BCM numbers are not physical
header pin numbers. **Keep VIN at 3.3 V**: the receiver output follows the supply
voltage, and Pi GPIO requires 3.3 V logic. The board already contains the IR LED
driver; no separate driver circuit is needed for this wiring.

Point the clear emitter toward the heat pump's front IR receiver. Leave the
receiver visible to the original remote. Neither a flashing board LED nor a
successful software command establishes that the heat pump received a packet.
Reconnect power and SSH in again.

## 4. Install the Pi software

Run these commands **on the Pi**, logged in as the user that will own the
controller. The release archive includes the Pi files, installer and APK.

```bash
mkdir -p ~/raspberry-ac-downloads
cd ~/raspberry-ac-downloads
curl -fLO https://github.com/LEC1224/raspberry-ac/releases/download/v1.0.0/raspberry-ac-pi-1.0.0.tar.gz
curl -fLO https://github.com/LEC1224/raspberry-ac/releases/download/v1.0.0/SHA256SUMS
sha256sum --check --ignore-missing SHA256SUMS
```

Continue only if the archive is reported **OK**. Extract into a new directory:

```bash
mkdir raspberry-ac-1.0.0
tar -xzf raspberry-ac-pi-1.0.0.tar.gz -C raspberry-ac-1.0.0 --strip-components=1
cd raspberry-ac-1.0.0
sudo bash scripts/install_pi.sh --user "$USER"
```

The installer installs OS dependencies, copies runtime files to
`~/raspberry-ac`, creates `ac-ir`, configures GPIO receive/transmit overlays and
enables the local API, receiver and discovery. It uses the selected user's home
for settings, prices and phone pairing. The runtime needs no `pip` packages.
Use `--dry-run` to inspect the installation actions first.

If the installer says the overlays need a reboot, run:

```bash
sudo reboot
```

After reconnecting, check the installation without sending IR:

```bash
ac-ir status
ac-ir state
systemctl is-active raspberry-ac-api.service raspberry-ac-receiver.service
timedatectl show -p NTPSynchronized
vcgencmd get_throttled
```

Expect accessible receive and transmit devices, both project services `active`,
and synchronized time before automatic scheduling can run. A healthy power
check is `throttled=0x0`; other bits can indicate present or past power/thermal
problems that need investigating. The controller discovers `/dev/lirc*` by
capabilities, so device numbers do not need to match anyone else's installation.
If the installer added your account to the `gpio` group without a reboot,
log out and reconnect before running manual `ac-ir` commands.

**Alternative for contributors:** clone this repository, check out a release
tag, then run the same installer from the repository root. Pass `--apk PATH` if
you want to serve a separately downloaded or built APK from the Pi.

## 5. Install and pair the Android app

1. On your phone, download `raspberry-ac.apk` from the
   [v1.0.0 release](https://github.com/LEC1224/raspberry-ac/releases/tag/v1.0.0), or
   use [the Pi's APK download](http://raspberry-ac.local:8765/app.apk) after
   installation. Android may ask you to allow your browser to install the app.
2. Keep the phone on the same ordinary home Wi-Fi as the Pi and open **Raspberry AC**.
3. On the Pi, open a 15-minute, one-phone pairing window:

   ```bash
   python3 ~/raspberry-ac/ac_api.py pair --output ~/.local/state/raspberry-ac/pairing-code.txt
   cat ~/.local/state/raspberry-ac/pairing-code.txt
   ```

4. Enter that private code in the app. After pairing, remove the display file:

   ```bash
   rm ~/.local/state/raspberry-ac/pairing-code.txt
   ```

The app remembers the paired Pi and reconnects without an IP address or another
code. Run the pairing command again for another phone or an expired code. An APK
update signed with the same key preserves an existing pairing. Keep codes and
tokens private. Pairing and opening the dashboard do not send IR.

## 6. Verify OFF and ON together

Leave **automatic price control disabled** while checking the installation.
Using the original remote, select the mode, temperature and fan you want to
restore, with the heat pump ON. Let the Pi receive that command and check
`ac-ir state` (or the app's Remote view). The state should show your chosen
settings with a remote source. If it still shows fallback settings, fix receive
visibility before proceeding; the initial fallback is Heat, 23 °C, Auto fan.

Inspect the generated packets without transmitting:

```bash
ac-ir off --dry-run
ac-ir on --dry-run
```

When you can hear or observe the heat pump, run this **single test batch** on
the Pi. It turns the heat pump OFF, waits ten seconds, then restores ON:

```bash
ac-ir off && sleep 10 && ac-ir on
```

Confirm **both physical responses** and the restored settings in that one visit.
If either response is missing, keep automation disabled, use the original remote
to leave the unit as desired, and fix aim/range before repeating. Do not infer
success from OUT flashing or `Sent` in the terminal. A compressor may have its
own restart delay even after acknowledging ON.

## 7. Choose your policy and enable

In **Energy → Configure**, choose your actual SE1–SE4 electricity area and review
the OFF/recovery limits. Defaults allow four normal OFF hours per day, four
consecutively and two recovery hours, with additional two-peak and expensive-day
rules. All duration fields accept 0.25-hour steps. Read the
[policy guide](energy-scheduling.md) and choose limits suitable for your home.

Review today's/tomorrow's preview. Only **Save** applies configuration. Select
**Enable automatic price control** and save when ready. Manual controls create
a 24-hour pause, including your test commands; use **Resume** when you want to
clear that pause. The phone can then close; the Pi runs the enabled schedule.

Planned OFF bars show the plan. Worker events show software transmission records.
Neither is appliance feedback. Missing tomorrow's prices is normal before
publication; missing or invalid current-day data prevents new automatic shutoffs.

## Update an existing installation

Use **Pause 24 h** first. If the scheduler currently owns an OFF, wait until it
has restored ON and the app shows no active automatic OFF. Download and verify
the new Pi release, extract it into a fresh directory and rerun its installer
with the same `--user`. The installer refuses to update during an owned OFF.
Settings, price configuration and phone tokens stay in the user's state directory;
an update does not enable a disabled schedule. Keep a private backup of that
directory if you need disaster recovery. Installer file backups are under
`/var/backups/raspberry-ac/`; existing enabled schedules resume when their service
starts, so retain the pause throughout the update.

Install the new release APK over the existing one. To update only the APK served
by the Pi, copy it to `~/raspberry-ac/raspberry-ac.apk`; this does not require a
service restart. Resume your schedule deliberately after checking the update.

## Troubleshooting

| Symptom | Check |
| --- | --- |
| App keeps finding the Pi | Same home Wi-Fi, no guest/client isolation, Pi services active; open **Connection details** |
| A VPN is active | Allow LAN access/exclude this app in the VPN if its policy blocks local connections |
| No IR devices | Reboot after overlay installation; inspect `ac-ir status` and the wiring |
| IR sends but unit does nothing | Check supported remote/protocol, emitter aim and unobstructed range; use the original remote |
| Saved settings differ from the unit | Ensure the Pi sees handset commands; displayed state is only last known |
| Automation waits for clock | Check internet/NTP and `systemd-timesyncd`; the current boot must synchronize |
| Prices missing | Check internet and selected area; never substitute another day/area to force a plan |
| Unit did not resume | Use the original remote, then inspect power, emitter and worker events before resuming automation |

Read-only diagnostics:

```bash
journalctl -u raspberry-ac-api.service -u raspberry-ac-receiver.service -n 80 --no-pager
systemctl status systemd-timesyncd --no-pager
python3 ~/raspberry-ac/energy_manager.py status
```

Review/redact output before sharing it. Never post state/network files or pairing
codes. See [the CLI guide](cli.md), [Android discovery details](../android/README.md) and
[Security](../SECURITY.md). The HTTP service is for a trusted private LAN; do not
port-forward port 8765.
