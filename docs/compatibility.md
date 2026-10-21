# Compatibility

Raspberry AC 1.0 implements one Toshiba infrared protocol and Swedish electricity
pricing. Use the verified combination below as the starting point.

## Heat pump and remote

| Item | Support in v1.0 |
| --- | --- |
| Toshiba remote **WH-TG01NE 20316A** | Captured protocol and generated common controls verified on one installation |
| Other Toshiba remotes/indoor units | Unverified; compare packets and test before enabling automation |
| Other brands | No built-in protocol support |
| A generic learned ON/OFF recording | Can be recorded/replayed manually; not a configurable scheduler backend |

The remote model is the known compatibility reference; an indoor-unit model
number is not available for a broader supported-model list. Toshiba branding or
a visually similar handset alone does not establish compatibility. A successful
decode also does not prove that an appliance accepts a generated packet.

Supported controls are power, Auto/Heat/Cool/Dry/Fan, 17–30 °C, fan Auto/1–5/Quiet,
swing on/off/toggle, FIX, ECO and Hi Power. Dry uses Auto fan; ECO/Hi Power are
restricted to Auto, Heat and Cool. Mode changes turn power on and clear ECO/Hi
Power. Temperature and fan changes preserve last-known power. No claim is made
for timers, sleep, frost protection or unrecognized special buttons.

The implementation preserves Toshiba packet templates, reserved bits, lengths,
checksums, repeat counts and subframe gaps. The verified carrier is 38 kHz. Its
receiver cannot measure carrier frequency.

## Hardware and operating system

| Component | Verified configuration |
| --- | --- |
| Pi | Raspberry Pi **3 Model B+**, 40-pin GPIO header |
| OS | Raspberry Pi OS Lite **64-bit, Trixie** |
| IR board | Adafruit **5990**, powered at **3.3 V** |
| Receive/transmit | BCM GPIO23 / GPIO18, using kernel `gpio-ir` / `gpio-ir-tx` |
| Clock service | `systemd-timesyncd`, with a successful synchronization in this boot |
| Phone | Android **8.0+**; native app targets SDK 36 |
| Network | Trusted private IPv4 LAN, phone connected to Wi-Fi |

Other GPIO-capable Raspberry Pi models or Linux systems may be adaptable, but
are not verified by this release. Raspberry Pi Pico is a microcontroller and
cannot run this Linux installer. The supplied enclosure is specific to the Pi
3 B+ and Adafruit board arrangement. Changing GPIO pins requires matching
overlays, wiring and installation changes.

Use a stable supply appropriate for the Pi. Undervoltage, resets and a blocked
emitter can break restoration regardless of the schedule's software safeguards.
The optional V2 case has software geometry checks; its actual fit, temperatures
and IR range have not been physically validated.

## Prices and electricity contracts

- Areas **SE1, SE2, SE3 and SE4** through the public Elpriset just nu/ENTSO-E feed.
- Native **15-minute** data is required to execute today's/tomorrow's plan.
  Historical hourly data can contribute to the preceding-week average.
- All scheduling dates use **Europe/Stockholm**, including 92/96/100-quarter
  days when clocks change. Price and duration averages use elapsed time.
- A quarter-hour spot-price contract follows the planner's resolution. An hourly
  contract bills differently; fixed and monthly-price contracts do not follow
  these quarter prices. No retailer account or Tibber subscription is required.
- Feed prices exclude VAT, taxes and retailer/grid additions. Actual consumption,
  room temperature and savings are not measured.

The planner does not yet support other countries, price sources, thermostatic
temperature control or household-demand optimization. See
[the detailed rules](energy-scheduling.md) before selecting OFF limits.

## Adding or testing another device

Keep automatic control disabled. Start with receive-only captures from your
original handset, validate complete frames and compare the decoded settings.
Do not assume that an ON/OFF toggle is suitable: safe restoration needs explicit
power commands and preserved settings. Test generated OFF and ON together while
you can observe the appliance, then report the hardware/remote model and
sanitized fixtures in a [compatibility issue](https://github.com/LEC1224/raspberry-ac/issues).

Protocol changes need focused tests for state, checksum, repeat behavior and
restoration. See [Contributing](../CONTRIBUTING.md). Do not upload personal
captures, paired tokens, Wi-Fi credentials or diagnostic state wholesale.
