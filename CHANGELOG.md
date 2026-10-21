# Changelog

## 1.0.0 — First public release

Raspberry AC combines a Raspberry Pi infrared controller, Swedish quarter-hour
spot-price scheduling and a native Android app. This release documents and
packages the existing Toshiba installation for other builders.

### Included

- Toshiba full-state packet generation/validation for remote **WH-TG01NE 20316A**:
  power, five modes, 17–30 °C, fan speeds/Quiet, swing, FIX, ECO and Hi Power.
- Passive original-remote reception and atomic, locked last-known state.
- Native **15-minute SE1–SE4** prices, today/tomorrow previews, duration-weighted
  averages and Stockholm daylight-saving handling.
- Configurable OFF budgets, consecutive limits, recovery, split-peak and
  expensive-day rules, and a minimum eligible price.
- Persistent scheduler ownership/accounting, first-sync clock guard, manual
  pauses, bounded restoration, backwards-clock protection and late-start skips.
- Android **1.0.0 / code 7**, Android 8.0+: Energy/Remote/System navigation,
  interactive quarter-price charts, tables, events, diagnostics and raw data.
- One-time phone pairing, automatic service/router-DNS discovery, Private DNS
  fallback, paired identity checks and bounded VPN-route probing.
- A public Pi installer that supports the selected Linux user, configures
  dependencies/GPIO/services and preserves settings/pairing during updates.
- Beginner setup, explicit compatibility/security guides, contribution guidance
  and release checksums.
- Optional compact V2 wall-case source, STL files and drilling template.

### Release downloads

| Asset | Purpose |
| --- | --- |
| `raspberry-ac.apk` | Signed Android app |
| `raspberry-ac-pi-1.0.0.tar.gz` | Pi runtime, installer, APK, tests and documentation |
| `raspberry-ac-wall-case-v2.zip` | Optional print bundle with editable source |
| `release.json` | Version, source commit, asset sizes and hashes |
| `SHA256SUMS` | SHA-256 checksums for release assets |

Use a standard Raspberry Pi OS Lite 64-bit installation. No personalized OS
image, Wi-Fi credential or signing key is distributed. New installations start
with automation disabled.

### Compatibility and known limits

- Physical protocol/control verification is from one Toshiba installation using
  a Pi 3 B+ and Adafruit 5990 at 3.3 V. Other models/brands require validation
  or additional implementation; raw learning does not add scheduler support.
- Prices cover Sweden only. No room-temperature, consumption or savings
  measurement is included, and displayed IR settings are last known.
- HTTP is for a trusted private IPv4 LAN and is not encrypted; do not expose it
  through port forwarding. Particular VPN configurations require local testing.
- V2 case mesh/clearance checks are software evidence. Physical print fit,
  cooling and mounted IR range remain unverified.
- Each new installation must confirm both OFF and restored ON at the appliance
  before enabling automatic control.

Pre-1.0 versions were development iterations. The public installation guide and
release assets supersede their installation-specific setup notes.
