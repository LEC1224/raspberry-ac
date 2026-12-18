# ESP32 AC

The classic dual-core ESP32 runs the Toshiba controller, IR listener, DHT22
sampler, price planner and scheduler. USB supplies power and provides setup
access. After provisioning, the board runs without the Pi, a PC or a phone.
The ESP32 AC Android package installs alongside Raspberry AC. Each app keeps
its own identity, pairing, home/away profiles and statistics.

## First install

Use a classic ESP32-D0WD with 4 MiB of flash and a USB serial interface.
Leave the pins disconnected for setup. Run commands from the repository root.
Use the port shown for your board in Device Manager in place of COM6.

Build the firmware in a PlatformIO environment with certifi installed. Keep
the standalone esptool and pyserial in a separate Python environment. For
example, on Windows with Python 3.11, JDK 17, Android SDK 36 and Build Tools
36.0.0, set JAVA_HOME and ANDROID_HOME and run

```powershell
py -3.11 -m venv .local/esp-build
py -3.11 -m venv .local/esp-tools
$python = ".local/esp-tools/Scripts/python.exe"
& .local/esp-build/Scripts/python.exe -m pip install platformio certifi
& $python -m pip install esptool==5.7.0 pyserial
& .local/esp-build/Scripts/pio.exe run -d esp32 -j 2
& $python scripts/build_android.py --esp32
```

**Only for the first install**, the following command backs up and verifies
the entire original chip in the ignored `.local/esp-private/` directory, then
replaces all 4 MiB. Check the physical board and port before using it. Preserve
the private backup, USB identity and signing material. They can contain secrets.

```powershell
& $python esp32/flash.py install --replace-original --include-apk --port COM6
```

Do not use the stock PlatformIO upload command. The first application starts
at 0x20000, OTA metadata is at 0x1e000 and the standard boot_app0 offset
falls inside this board's settings store. See [partitions.csv](partitions.csv).
The second app slot is reserved. Updates here use USB.

## Connect and pair

1. Save a private JSON object with `ssid` and `password` in
   `.local/esp-private/wifi.json`. Use a trusted 2.4 GHz network.
2. Run the following commands. For optional remote access, set up the relay
   below and append `--relay .local/esp-private/relay.json` to **network**.
   For an initial settings import, add the optional `--settings` file below.

```powershell
& $python esp32/usb.py network --port COM6 --wifi .local/esp-private/wifi.json
& $python esp32/usb.py status --port COM6
& $python esp32/usb.py pair --port COM6
```

3. Allow time for Wi-Fi, clock synchronization and initial downloads. The
   phone finds `_esp-ac._tcp` over mDNS or tries the two LAN hostnames.
   Download [ESP32 AC](http://esp-ac.lan:8765/app.apk) from the board on
   home Wi-Fi. [The mDNS link](http://esp-ac.local:8765/app.apk) or the
   signed `android/app/build/outputs/apk/esp32-ac.apk` also work.
4. Choose **Pair with your controller**. Read the one-time code from
   `.local/esp-private/pairing.txt`. A window lasts 15 minutes or 10 attempts
   and closes on success or reboot. A fresh **pair** replaces any open window.
   Up to eight phones may pair. USB **unpair-all** revokes every phone while
   disarmed, including any test clients. It preserves the controller identity.
5. For off-site access, use **Settings → Remote access → Load from controller**
   on the home network. Verify the remote connection on mobile data. Review
   Hemma and Borta in the new app. Location monitoring is opt-in. Disable
   tracking in the old app before transferring control.

The LAN API uses HTTP with a per-phone bearer token. Use it only on a private
network and never forward port 8765. Pairing and importing relay credentials
are LAN-only. The Android app checks the platform and device ID before sending
its saved token. Keep physical access, USB and flash backups private.

## Home screen widgets

ESP32 AC 1.11.0-esp32.1 (version code 25) adds four Android widgets. Open
the signed `esp32-ac.apk` on your phone and choose **Update** to keep your
pairing, profiles and history. You can update the phone while the controller
keeps running. The board's own download stays at the last version flashed
to its APK partition.

Open the app once to check the connection. Press and hold an empty area of
the home screen, choose **Widgets → ESP32 AC** and add a widget.

| Widget | Default size | What it does |
| --- | --- | --- |
| One tap | 1×1 | Choose Hemma, Borta, power on or off, ±1°C, ECO, swing, schedule pause or resume, or refresh. Each copy has its own action. |
| Room monitor | 2×2 | Shows room temperature, humidity, last known mode or power off, and setpoint. |
| Quick remote | 4×2 | Adjust the setpoint, switch on or off, or apply a profile. Shows room temperature, mode, fan and setpoint. |
| Control panel | 4×4 | Adds mode and fan selection, ECO, humidity, spot price, schedule status and pause or resume. |

Choosing a profile or mode turns the AC on. Configuring a button sends
nothing. To change it, hold the button and use the launcher's edit option
if available, or remove that copy and add another.

The three larger widgets request an update every 30 minutes. Android can
delay updates. **Last** shows the snapshot time, including for the quarter-hour
price. Tap the refresh arrow for a new reading or the heading to open ESP32 AC.
IR settings reflect the controller's last known commands. The heat pump
doesn't report its actual state. Each control tap checks the paired controller
and reads fresh settings before sending. Failed commands aren't queued for
reconnection. If a command goes unconfirmed, check the app before trying again.

[Preview all four widgets with simulated readings](../docs/images/esp32-widgets.png)

## Optional initial settings

On the first network setup only, `--settings .local/esp-private/initial.json`
can seed an existing controller's configuration. The file may include

- `config` from the Pi's energy settings and `model` from the savings settings.
  These may include private weather coordinates. The controller power field
  retains its API name `pi_watts`. The ESP32 default is an adjustable **0.5 W
  estimate** for the complete board, without a power measurement.
- `template` as a full Toshiba packet in hex, the last known `power` boolean,
  and `initial` as a valid `set` request with a lowercase UUID `request_id`
  and a `settings` object containing mode, temp, fan and optional eco or hi_power.
  Include `config` and `initial` together.

The board starts disarmed. Importing settings never transmits. Reprovisioning
updates connectivity only. Omitting `--relay` removes the relay configuration
from the board. No Pi pairing token, runtime journal, active OFF, phone
database or past savings are transferred.

## Move the existing hardware

Only switch controllers when ready to check the heat pump in person. Check
the current Pi state and schedule first. Wait for any scheduler-owned OFF
to finish and check that the heat pump is back on. Pause the old scheduler
and confirm that no restore is pending. Run `sudo poweroff` on the Pi,
wait about 20 seconds, then unplug both devices before moving wires. Keep
the original SD card and existing app for rollback.

Identify the two transceiver signals by their old connections. Follow GPIO
numbers printed on the ESP32 board. The Pi header numbers refer only to
the old installation. Verify the silkscreen before connecting power.

| Existing lead | Old Pi header | ESP32 |
| --- | --- | --- |
| Adafruit 5990 VIN | 1 | 3V3 |
| Transceiver ground | 6 | GND |
| IRin, receiver signal (BCM23) | 16 | GPIO23 |
| IRout, LED driver input (BCM18) | 12 | GPIO18 |
| DHT22 module supply | 17 | 3V3 |
| DHT22 data, formerly BCM4 | 7 | GPIO4 |
| DHT22 ground | 9 | GND |

On the [Adafruit 5990](https://learn.adafruit.com/adafruit-infrared-ir-remote-transceiver/pinouts),
**VIN** is the module's supply input. Connect that wire to the ESP32's **3V3**.
If there is only one 3V3 header pin, use a splitter or breadboard rail to
feed both modules. For an IR-only test, leave all three sensor leads unplugged.
Keep both modules on **3.3 V** and use the existing DHT22 pull-up to 3.3 V.
Keep the IR driver board in the circuit. Do not connect 5 V to the modules
or GPIO or share signal wires with a powered Pi. Aim the clear emitter at
the indoor receiver, then power the ESP32 over USB.

1. Check **status** again. Confirm the expected controller, storage, clock,
   Wi-Fi and prices. Check for `room.fresh` and an advancing `room.sampled_at`.
   The `ir` flag only reports driver initialization. The receiver normally
   idles high. Check that `ir_commands_received` increases after a valid
   Toshiba handset command. This count resets on boot. In bench mode the
   receiver counts commands without changing the saved `state`. Compare the
   mode, temperature and fan with the intended settings before sending IR.
2. Run `python esp32/usb.py arm --port COM6` in the tools environment.
   This enables IR and keeps the schedule paused. Arming sends no test
   packet. Check handset reception and do one supervised OFF/ON check with
   the desired settings. Confirm both responses at the indoor unit. The app
   shows last known commands. The appliance provides no status feedback.
3. Only after the check, review the schedule in **Energy** and deliberately
   switch on **Run price schedule** if wanted. The controller can now use a
   standalone USB supply. To roll back, wait for owned OFF to end, pause,
   disarm via USB, unplug, restore the original wiring and restart the Pi.
   Check its settings before resuming the old scheduler.

## Optional outbound relay

Home Wi-Fi control works without the Worker. For remote use, the ESP32 opens
an outbound TLS WebSocket to a dedicated Cloudflare Worker. One Durable
Object routes requests to the current connection. It has no application
database for prices, IR history or commands. Cloudflare terminates TLS and
can process the request and response data. The Worker accepts only the listed
API operations with relay credentials. Protected calls still require a paired
device token. There is one in-flight request, a four-second submission
deadline and a 5.8-second response timeout. When a write times out, check the
current state before retrying. Remote commands are never queued for reconnection.

Create `.local/esp-private/worker.json` privately with three **independent**
random lowercase hexadecimal strings named `BOARD` (32 random bytes), `CLIENT`
(16 bytes) and `SECRET` (32 bytes). Use an unused hostname in your own zone.
Use the project-local cf CLI in an authenticated Cloudflare account with
Workers configured and a Node version supported by the locked dependencies.

```powershell
$env:AC_RELAY_HOST = "esp-ac.example.com" # replace with your hostname
Push-Location esp32/relay
npm ci
& .\node_modules\.bin\cf.cmd deploy --secrets-file ..\..\.local\esp-private\worker.json --dry-run
& .\node_modules\.bin\cf.cmd deploy --secrets-file ..\..\.local\esp-private\worker.json
Pop-Location
```

If no custom hostname is supplied, use the deployed workers.dev hostname.
Copy the three values into the private `relay.json` and add a `host` field
with the bare hostname, without scheme or path. Use this file in **network**
as described above. Keep the two JSON files outside published source and
rotate all three values if exposed. Only test `test/relay.py` against a
dedicated, unprovisioned test endpoint.

The board prioritizes pricing and local control. The ESP32 can briefly release
the relay to fit a second TLS handshake in RAM during a price or weather
refresh. Reconnection is automatic. A bench refresh interrupted remote access
for roughly 18 seconds. Check the phone route and freshness before acting.
The relay is also required for off-site Hemma actions. An unavailable relay
can cause an arrival action to be missed.

For a paired phone without access to the relay credentials, an optional
[private Tailscale listener](relay/TAILNET.md) can provide an alternate
remote address. It uses the same outbound connection from the board.

## Operation and maintenance

- The board uses Stockholm local days with 92, 96 or 100 native quarters.
  Today and tomorrow are refreshed every 30 minutes, with seven prior days
  for the weighted average. A new OFF requires a synchronized clock, a
  matching day and a start no more than 90 seconds late. The room guard
  ignores stale data. If enabled, the outdoor guard requires a fresh forecast.
- The device writes an OFF intent before transmitting. On startup it restores
  a pending owned OFF even before time sync. A backwards clock step pauses
  automation. Explicit manual ON skips the current scheduled OFF. With
  automation enabled, manual OFF can be followed by ON after the next
  scheduled OFF interval. Use Pause for an indefinite override.
- The board stores a ring of up to 20,480 records. At one record per quarter
  this is about 213 days. Transitions consume extra records. Open the app
  periodically to sync. An uncommitted partial interval can be lost on power
  loss. The most recent 16 controller events are in memory. Long-term history,
  the simple and thermal estimates, and ZIP export live on the phone.
  Savings are model estimates. Export before uninstalling or clearing app data.
- **status** is read-only. **refresh** requests new feed data. To update,
  finish any active restoration, pause and use **disarm** first. Build the
  desired images, keep the same signing key and increment the app version
  code for updates. Commands below use the same tools environment.

```powershell
& $python esp32/usb.py disarm --port COM6
& $python esp32/flash.py update --include-apk --port COM6
& $python esp32/flash.py verify --include-apk --port COM6
& $python esp32/usb.py status --port COM6
```

Drop `--include-apk` for firmware-only updates. Use `flash.py apk` for
APK-only changes. Both operations preserve NVS and history and restart
the controller. They require a matching partition table. Recheck state
before arming and resuming.

## Software checks

From the repository root, `python esp32/test/check.py` uses g++ to compare
the C++ implementation with Pi packet fixtures and price planning. Supply
`--captures` with a private folder of mode2 captures for additional checks.
Run `python esp32/test/flash_layout.py` with pyserial installed and
`node esp32/test/plan.mjs` to check layout guards and relay expansion.
Compile `test/HistoryCheck.java` with the app's `StatsBackup.java` and
`EspEstimates.java`, adding org.json to the classpath, then run
`java -ea se.raspberryac.controller.HistoryCheck` on that classpath.
None of these checks transmit IR.

To test widgets, install the signed ESP32 APK on a dedicated, unpaired
Android emulator with empty app data. With emulator Wi-Fi and mobile data
off, run `python scripts/check_android_widgets.py --serial emulator-5554`
using your emulator's serial number. This checks an Android widget host,
captures previews in `.local/widget-qa/` and tests offline actions. Reconnect
the emulator and repeat with `--transport` to test discovery, controller
identity and pairing changes with simulated HTTP responses.
