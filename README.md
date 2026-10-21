# Raspberry AC

**Connect a Toshiba heat pump to Swedish electricity prices with a Raspberry Pi, infrared and an Android app.**

Raspberry AC plans OFF periods around expensive **15-minute spot prices**, then
restores the heat pump's last known settings. It runs on your Pi, keeps working
when the phone is closed, and gives you a normal remote control alongside the
price dashboard. No cloud account, Tibber integration or paid price API is required.

**Start here:** [Installation guide](docs/getting-started.md) ·
[Download v1.0.0](https://github.com/LEC1224/raspberry-ac/releases/tag/v1.0.0) ·
[Compatibility](docs/compatibility.md) · [Scheduling rules](docs/energy-scheduling.md)

<p>
  <img src="docs/images/energy.png" width="280" alt="Android energy dashboard with quarter-hour prices and planned OFF periods">
  <img src="docs/images/remote.png" width="280" alt="Android remote control with last-known setpoint and explicit power controls">
</p>

*Example screens from an existing installation. Its selected limits differ from
the defaults; new installations start with automation disabled.*

## Is it for my heat pump?

The verified installation uses a **Toshiba remote WH-TG01NE 20316A**, a
**Raspberry Pi 3 Model B+**, and an **Adafruit 5990 IR transceiver**. This release
implements that Toshiba protocol. It is not a universal AC controller: another
Toshiba model needs testing, and another brand needs a protocol implementation.
Recording an unfamiliar remote does not automatically add price control for it.
Check [compatibility before buying hardware](docs/compatibility.md).

The price service covers **SE1–SE4**, with times in **Europe/Stockholm**. A
quarter-hour spot-price electricity contract is the best match. These are spot
prices before VAT, taxes and supplier additions; the app does not measure energy
use or calculate actual savings.

## What you get

- **Price dashboard:** today/tomorrow graphs, individual quarter prices, planned
  OFF periods, averages and worker events, including daylight-saving days.
- **Configurable scheduling:** area, daily and consecutive OFF limits, recovery
  time, two-peak and expensive-day policies, and a minimum eligible price.
- **Android remote:** ON/OFF, 17–30 °C, Auto/Heat/Cool/Dry/Fan, fan speed and
  Quiet, swing, FIX, ECO and Hi Power. Android 8.0 or later.
- **Local operation:** one-time phone pairing, automatic LAN discovery, persisted
  settings and a receiver that follows supported original-remote commands.
- **Command-line tools:** packet previews, diagnostics, validated IR recording
  and replay, and protocol tests.
- **Optional printable case:** editable OpenSCAD, STL files and a wall template.

```mermaid
flowchart LR
    Prices[Swedish quarter-hour prices] --> Pi[Raspberry Pi scheduler]
    Phone[Android app on home Wi-Fi] <--> Pi
    Remote[Original Toshiba remote] -->|infrared reception| Pi
    Pi -->|infrared commands| AC[Toshiba heat pump]
```

IR is one-way: the app shows **last known settings**, not measured appliance
state. A completed transmission does not prove the heat pump received it. The
system has no room-temperature sensor, and a Pi power failure can prevent an ON
restoration. Choose OFF limits suitable for your building and verify the IR path
before enabling automation.

## Get started

You need the supported heat pump/remote, Pi, a reliable power supply, microSD,
Adafruit 5990, four jumper wires, home Wi-Fi and an Android phone. A monitor and
keyboard are optional if you enable SSH in Raspberry Pi Imager.

1. Install **Raspberry Pi OS Lite 64-bit (Trixie)** with Raspberry Pi Imager. Set
   the hostname to `raspberry-ac`, choose your own user and configure Wi-Fi/SSH.
2. With power disconnected, wire the transceiver at **3.3 V** as shown below.
3. Install the [Pi release bundle](https://github.com/LEC1224/raspberry-ac/releases/tag/v1.0.0)
   using `sudo bash scripts/install_pi.sh --user "$USER"`. Reboot when the
   installer requests it to load the GPIO overlays.
4. Install the release APK, open a one-phone pairing window on the Pi, and pair
   on the same home Wi-Fi.
5. Verify a complete OFF/ON cycle at the heat pump, choose your electricity area
   and limits, then deliberately enable automatic price control.

The [step-by-step guide](docs/getting-started.md) includes download commands,
pairing, the single physical test, updating and troubleshooting. New installs
start with **automation disabled**; installing or pairing sends no IR commands.

### Wiring

| Adafruit 5990 pad | Pi connection | Physical header pin |
| --- | --- | ---: |
| VIN | 3.3 V | 1 |
| GND | Ground | 6 |
| IRin | BCM GPIO23, receive | 16 |
| IRout | BCM GPIO18, transmit | 12 |

The receiver output follows VIN, so use **3.3 V, not 5 V**. GPIO numbering is
different from physical pin numbering. The transceiver already has an IR LED
driver. Aim its clear emitter directly at the heat pump's receiver; plastic case
walls can block IR.

## How automatic control behaves

The normal defaults allow up to **four OFF hours per day**, at most four
consecutively, with **two hours of recovery**. Two separated qualifying peaks
can expand the budget to eight hours; an unusually expensive day can use twelve
hours with at most six consecutive. Every duration is configurable in 15-minute
steps, and the graph previews the resulting plan before you enable it.

Manual controls pause automation for 24 hours. Explicit manual power/mode wins;
the scheduler restores only an OFF it owns. Missing or malformed prices do not
create a schedule, new shutoffs wait for this boot's clock synchronization, and
missed starts more than 90 seconds late are skipped. A valid current-day cache
can continue through an internet outage. See the
[complete policy and recovery behavior](docs/energy-scheduling.md).

## Downloads and documentation

| I want to… | Go to |
| --- | --- |
| Set up a new controller | [Getting started](docs/getting-started.md) |
| Check a remote, Pi or price area | [Compatibility](docs/compatibility.md) |
| Install/build the phone app or inspect the API | [Android guide](android/README.md) |
| Use controls, dry runs or raw recordings | [Command-line guide](docs/cli.md) |
| Understand the planner and manual overrides | [Scheduling guide](docs/energy-scheduling.md) |
| Print a wall enclosure | [Case files and assembly](https://github.com/LEC1224/raspberry-ac/tree/main/mechanical) |
| Report a bug or add another protocol | [Contributing](CONTRIBUTING.md) |
| Build and publish a release | [Release guide](docs/releasing.md) |
| Understand local network security | [Security](SECURITY.md) |
| See release changes | [Changelog](CHANGELOG.md) |

The [v1.0.0 release](https://github.com/LEC1224/raspberry-ac/releases/tag/v1.0.0)
contains the signed Android APK, an installable Pi software archive, a case
bundle, an asset manifest and SHA-256 checksums. It uses a standard Raspberry Pi OS installation;
there is no customized OS image or embedded Wi-Fi credential.

The compact V2 case is **94 × 72 × 31 mm** and fits the modeled Pi 3 B+/5990
arrangement. Its meshes and clearances have software checks. **Physical V2 print
fit, cooling and mounted IR range are still unverified.**

## Development and acknowledgments

Pi software uses Python's standard library and Linux `ir-ctl`; the Android app
uses native Java without third-party runtime libraries. Run the regression suite
with `python -m unittest discover -s tests -v`. The source layout and development
checks are described in [Contributing](CONTRIBUTING.md). See [LICENSE](LICENSE)
and [third-party notices](THIRD_PARTY_NOTICES.md) for attribution and license terms.

Thanks to [Elpriset just nu](https://www.elprisetjustnu.se/elpris-api) for the
public Swedish price feed, [IRremoteESP8266](https://github.com/crankyoldgit/IRremoteESP8266)
for published Toshiba protocol references, and
[Adafruit](https://github.com/adafruit/Adafruit-Infrared-IR-Remote-Transceiver)
for the open transceiver hardware design.
