# Raspberry AC for Android

The native Android app provides the price dashboard, Toshiba remote and Pi
diagnostics over your home Wi-Fi. **Version 1.10.2 / version code 23** supports
**Android 8.0+** and targets SDK 36. It needs no cloud account or paid service.

For a new controller, follow [Getting started](../docs/getting-started.md),
including wiring, the Pi installer and a physical OFF/ON check before enabling
automation. Check [remote compatibility](../docs/compatibility.md) first.

## Install and pair

1. Download `raspberry-ac.apk` from the
   [v1.0.0 release](https://github.com/LEC1224/raspberry-ac/releases/tag/v1.0.0), or
   [from your installed Pi](http://raspberry-ac.local:8765/app.apk). Android may
   ask you to allow installation from that browser.
2. Join the Pi's home Wi-Fi and open **Raspberry AC**. Discovery is automatic.
3. On the Pi, using the same account selected during installation:

   ```bash
   python3 ~/raspberry-ac/ac_api.py pair --output ~/.local/state/raspberry-ac/pairing-code.txt
   cat ~/.local/state/raspberry-ac/pairing-code.txt
   ```

4. Enter the private eight-character code in the app. It expires after 15 minutes
   and can pair one phone. Remove the display file after use:

   ```bash
   rm ~/.local/state/raspberry-ac/pairing-code.txt
   ```

Run the pairing command again for another phone or an expired code. The app
remembers its pairing and reconnects after reopening, a Wi-Fi interruption or a
Pi address change. Installing an update signed with the same release key keeps
that pairing; do not create a new pairing window just to update the app.

**Displayed settings are last known**, not measured heat-pump state. Opening,
pairing and reconnecting do not issue IR commands. Controls wait for the server
result, and failed/disconnected writes are never queued for later replay. If a
connection is lost during a control, verify what happened before sending again.

## Find your way around

The home screen has three sections. Tap **Energy**, **Stats** or **Remote** to
open the full panel. The gear opens Settings, including **System**. Energy shows
the next 24 elapsed hours in Stockholm time. Each planned OFF window overlapping the chart
shows its scheduled start, end and duration. An overnight end is marked (+1d). Unpublished
intervals have a grey background. Stats summarizes estimated net SEK for the
selected model across all tracked time, alongside up to 30 daily estimates.
The Energy card estimates net SEK if the published OFF windows run. It sums
the Pi's Simple-model window estimates, including recovery costs. Windows
partly inside the next 24 hours contribute in proportion to their overlapping
OFF duration. The savings amount sits beside the schedule switch.
Remote shows the last known target, the room reading and quick controls, with Fan beside the Hemma/Borta selector.

### Hemma and Borta

Tap or slide to a profile to send one combined power-on/settings command.
Hemma defaults to Heat, NORMAL, 24 °C and fan 4. Borta defaults to Heat,
ECO, 19 °C and fan 2. Open **Settings → Hemma / Borta** to edit each profile
on this phone. Save stores the settings for the next switch. The highlighted
profile is the last profile acknowledged by the Pi on this phone.

For automatic Hemma, configure **Settings → Remote access**, then open
**Settings → Hemma / Borta → Hemzon**. With no home set, the map opens around
Göteborg. Pan or tap the map, zoom in and choose **Välj plats här** at the crosshair. You can also enter coordinates
or use the phone's current location. Location lookup tries available GPS, network
and fused providers for up to 15 seconds. It shows the accuracy of the fix.
A rough fix over 1 km opens the picker for confirmation.

Choose a radius from 6–100 km (default 20 km). The map centres on the home you choose. Its solid ring marks the outer
border and its dashed ring marks the earliest Hemma point, 5 km further in. Enable the switch and save. After updating from the
Kungälv rule you need to choose a home and enable monitoring again.

The phone must first be outside, then drive 5 km closer to home inside the
zone at more than 60 km/h. Starting inside does not trigger a command.
Allow notifications and precise location. Under **Ändra platsåtkomst**, choose
**Location → Allow all the time** for silent monitoring inside the radius.
Android delivers background GPS and zone crossings, which can be delayed.
With **While using the app**, an ongoing Android location-service notification
keeps GPS available with the screen locked. Open the app after a reboot or
force-stop to resume monitoring. Arrival tracking runs on the phone. While the
map is open, it requests visible map tiles for the surrounding area from
[OpenStreetMap](https://www.openstreetmap.org/copyright). The home coordinates
and driving history stay on the phone.

Tap **Återställ till Borta** in the confirmed Hemma notification to undo.
The next visit arms after leaving the radius. If the remote connection is
unavailable, the app reports the unconfirmed attempt without queuing a command.

| View | What it contains |
| --- | --- |
| **Energy** | Current quarter price, today/tomorrow graph, averages, planned OFF windows and worker status |
| **Remote** | Explicit power, mode, temperature, fan, swing, FIX, ECO and Hi Power controls; read-only setpoint gauge |
| **System** | Discovery/connection details, price refresh and clock health, OFF accounting and last-known IR state |
| **All data** | Plans, Prices, Worker, Events and Raw JSON views with selectable text |

Tap/drag the graph to inspect each 15-minute price. Previous/Next buttons,
keyboard arrows and accessibility actions also step between quarters. Selection
survives foreground polling. Negative prices and 92/96/100-quarter clock-change
days are supported; tables show UTC offsets to distinguish repeated times.

Planned OFF highlighting and completed worker records are separate. A completed
record means the local transmission tool succeeded, not that the appliance
acknowledged it. Offline snapshots are labelled and writes are disabled. The app
polls only while foregrounded and stops discovery/polling in the background.

**Configure** edits take effect only through **Save**. Choose your SE1–SE4 area,
daily/consecutive OFF limits, recovery, expansion rules and price floor. Duration
fields use hours and accept 0.25-hour increments. Automation starts disabled.
**Pause 24 h** prevents new automatic shutoffs; **Resume** clears a pause. Manual
controls also pause automation for 24 hours. Closing the phone app does not stop
an enabled Pi schedule. See [the scheduling guide](../docs/energy-scheduling.md)
for ownership, restoration, missing-price and clock behavior.

## Discovery and connection problems

The Pi advertises `_raspberry-ac._tcp` on IPv4 port **8765** using Avahi. The app
uses Android service discovery plus automatic `raspberry-ac.lan` and
`raspberry-ac.local` DNS fallbacks. It asks the Wi-Fi router/local DNS directly
when necessary, so strict Android Private DNS does not require a settings change.
No fixed Pi IP is embedded or saved. A paired app checks the Pi's persistent
instance ID before sending its saved token.

Use the ordinary home Wi-Fi. Guest/client isolation can block local connections;
blocked multicast can prevent service discovery, although router DNS can provide
a fallback. After 15 seconds the app shows a Wi-Fi reminder and keeps searching.
**Connection details** shows version, discovery, DNS and route results without
revealing codes or tokens.

With a VPN active, HTTP probes prefer Android's normal system route; otherwise
they prefer direct Wi-Fi. After a transport/bind failure, one alternative
unauthenticated `/v1/info` request may verify a route. Pairing, tokens and writes
then use the verified route. Writes never switch routes or automatically retry,
and network/VPN changes invalidate the session. If a VPN policy blocks LAN
access, allow local-network access or exclude Raspberry AC in that VPN.
An actual VPN-enabled phone connection remains installation-specific and needs
checking; emulator route tests do not prove a particular VPN works.

The app requires Wi-Fi even if your Pi uses Ethernet. Remote access over mobile
data, a cloud relay and general IPv6-only networks are outside this release.

## Local API

The service uses plain HTTP on a **trusted private LAN**. Pairing authenticates
phones but does not encrypt traffic. Do not port-forward it or expose it to the
internet. Browser-origin API requests and public IPv4 clients are rejected; the
APK is downloadable without pairing from the LAN. Pairing data is excluded from
Android cloud backup. See [Security](../SECURITY.md).

| Endpoint | Behavior |
| --- | --- |
| `GET /v1/info` | Product, API version, persistent instance ID and pairing availability |
| `POST /v1/pair` | One-time code and phone name → bearer token |
| `GET /v1/state` | Last-known settings and energy snapshot; bearer authentication |
| `POST /v1/commands` | Validated CLI control; bearer authentication |
| `GET /v1/energy` | Configuration, previews, runtime and source metadata; bearer authentication |
| `POST /v1/energy/config` | Validate/save partial energy settings; bearer authentication |
| `POST /v1/energy/pause` | `{"hours": 24}` pauses; `{"hours": 0}` resumes; allowed range 0–48; bearer authentication |
| `GET /app.apk` | Download the installed Android APK |

A command includes `command`, an optional `value` or `settings`, and a UUID
`request_id`. `dry_run: true` previews generated packets without transmitting or
changing saved settings. The server serializes controls and retains the last
256 command results for ten minutes per running process. Duplicate authenticated
request IDs cannot resend swing/FIX within that window. CLI locking and atomic
state persistence also apply.

To revoke **all** paired phones, run on the Pi:

```bash
python3 ~/raspberry-ac/ac_api.py revoke
```

Existing app sessions will need a new pairing code after revocation.

## Build from source

The build script uses official AAPT2, `javac`, D8, `zipalign` and `apksigner`
directly. It does not require Gradle or third-party Android runtime libraries.
Install **JDK 17**, Android SDK **platform 36** and **build-tools 36.0.0**. Set
`JAVA_HOME` and `ANDROID_HOME`, or pass `--java PATH --sdk PATH`.

From the repository root:

```bash
python scripts/build_android.py --version-code 7 --version-name 1.0.0
```

The output is `android/app/build/outputs/apk/raspberry-ac.apk`. On the first build,
a private signing key/password is created under ignored `.local/android-signing/`.
Keep both safe for future updates. A self-built key differs from the official
release key: Android cannot install one over the other. Switching signing keys
requires uninstalling the app and pairing again. Never commit a signing key,
password, token or pairing file.

For a new Pi install, use
`sudo bash scripts/install_pi.sh --user "$USER" --apk PATH_TO_APK` on the Pi.
For an APK-only update, replace `~/raspberry-ac/raspberry-ac.apk` on the Pi;
services do not need a restart. Install the updated APK on each phone separately.

## Developer checks

From the repository root:

```bash
python -m unittest discover -s tests -v
python scripts/check_android_discovery.py
```

The native Java checks exercise DNS parsing, deadlines, identity verification and
bounded route fallback. The following optional UI checks require an Android SDK,
ADB and an already paired Android emulator on the Pi's LAN. Find its serial with
`adb devices`; replace the example serial below with yours:

```bash
python scripts/check_android_dashboard.py --serial emulator-5554 --large-font
python scripts/check_android_dashboard.py --serial emulator-5554 --interactions-only
python scripts/check_android_emulator.py --serial emulator-5554 --private-dns
```

These read-only checks inspect navigation, quarter selection, tables, enlarged
text, disconnect/reconnect and Private DNS behavior. They do not press IR controls
or configuration Save, and emulator checks do not establish appliance responses.
Private screenshots/results stay under ignored `.local/`.

Sources: [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd),
[VPN routing](https://developer.android.com/develop/connectivity/vpn#bypass-vpn),
[AAPT2](https://developer.android.com/tools/aapt2),
[D8](https://developer.android.com/tools/d8).
