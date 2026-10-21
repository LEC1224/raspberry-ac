# Command-line guide

Run `ac-ir` **on the Pi**, as the account selected during installation. It is
available after following [Getting started](getting-started.md). The normal
receiver runs in the background; ordinary controls do not need it stopped.

Generated controls implement the documented [Toshiba protocol](compatibility.md).
Raw recording/replay is a separate diagnostic tool and does not add support for
another brand to the scheduler.

## Inspect without transmitting

```bash
ac-ir --help
ac-ir commands
ac-ir status
ac-ir state
ac-ir on --dry-run
ac-ir set --mode heat --temp 23 --fan auto --dry-run
```

`status` lists receive/transmit capabilities rather than assuming fixed LIRC
device numbers. `state` shows the settings last seen or sent. A generated
control's `--dry-run` prints its intended state, packet bytes and carrier without
transmitting or changing saved settings. `ac-ir COMMAND --help` lists that
command's options.

The initial fallback is power OFF, Heat, 23 °C and Auto fan. Before your first
ON test, let the Pi receive your desired settings from the original remote and
check `state`. Displayed settings are not measured appliance feedback.

## Send a generated control

The following commands **transmit IR**. Choose the settings appropriate for your
appliance; these are examples, not a batch to run all at once.

| Command | Effect |
| --- | --- |
| `ac-ir on` | Resume the last known mode, temperature and fan |
| `ac-ir off` | Turn OFF while retaining the previous operating settings |
| `ac-ir mode heat` | Select `auto`, `heat`, `cool`, `dry` or `fan`; turns power ON |
| `ac-ir temperature 23` | Set 17–30 °C; preserve last-known power |
| `ac-ir fan auto` | Set `auto`, `1`–`5` or `quiet`; preserve last-known power |
| `ac-ir swing on` | Use `on`, `off` or `toggle`; separate louver packet |
| `ac-ir fix` | Move the louver one step |
| `ac-ir eco on` | Enable/disable ECO with `on` or `off` |
| `ac-ir hi-power on` | Enable/disable Hi Power with `on` or `off` |
| `ac-ir set --mode heat --temp 23 --fan auto` | Combine settings; providing a mode turns power ON |

`set` also accepts `--eco on|off`, `--hi-power on|off` and
`--swing on|off|step|toggle`. Dry mode requires Auto fan. ECO and Hi Power are
mutually exclusive and available only in Auto, Heat and Cool. A mode change
clears those features. Swing/FIX preserve temperature and mode; FIX uses one
frame and other recorded controls use two copies, matching the verified handset.

Successful generated commands save state atomically; failures and dry runs do
not save changed settings. With the price worker running, manual generated
controls trigger a 24-hour automation pause when the worker observes them.
Explicit manual power/mode cancels scheduler restoration ownership; other
adjustments preserve an owned restoration with the updated settings.

A successful send or flashing OUT LED is software/electrical evidence. Verify
both OFF and restored ON at the appliance using
[the single setup test](getting-started.md#6-verify-off-and-on-together).

## Record and inspect a raw command

Keep automatic control **disabled or paused** during diagnostics. If the
scheduler owns an OFF, wait for ON restoration before proceeding. Dedicated
recording needs exclusive receiver access, so stop its service temporarily.
This Bash block restarts the receiver even if recording or inspection fails:

```bash
cd ~/raspberry-ac
(
  set -e
  sudo systemctl stop raspberry-ac-receiver.service
  trap 'sudo systemctl start raspberry-ac-receiver.service' EXIT
  ac-ir record captures/my-command.mode2 --seconds 8
  ac-ir inspect captures/my-command.mode2
)
```

Aim the original remote at the board and press **one button once** during the
recording window. Use a new filename each time. The raw recorder preserves all
subframes and gaps; validation rejects overflow, incomplete/oversized data and
multiple commands separated by idle. `inspect` decodes supported Toshiba frames
and checks their packet structure/checksum. An unfamiliar protocol may be
recordable without being decodable. Never weaken checks to force a noisy capture
to pass.

Raw `record` does not update saved settings. Once the background receiver is
running again, let it receive your desired current handset settings before
resuming automation, especially if the handset also changed the appliance.

For several handset commands, replace the `record`/`inspect` lines above with:

```bash
ac-ir learn-batch captures/my-session --seconds 300
```

Pause at least one second between button presses. This records and labels each
complete supported command, writes JSON descriptions and a session summary,
and updates last-known Toshiba settings. It does not create a new generic
protocol or scheduler backend. The ordinary passive receiver keeps its own
supported command recordings under `~/raspberry-ac/captures/remote`.

## Replay a raw recording

After reviewing a recording and while you can observe the appliance:

```bash
ac-ir send captures/my-command.mode2
```

This **transmits** the raw waveform once, using **38 kHz** by default. The
receiver does not measure carrier frequency; 38 kHz was physically verified for
the documented Toshiba installation. `--carrier HZ` permits 20000–60000 for
deliberate protocol work. `send` has no dry-run mode and does not validate an
unknown protocol's semantics.

Raw `send` **does not update the saved Toshiba state or create a manual automation
pause**. Keep automation disabled/paused, and restore accurate last-known state
by receiving your desired original-remote settings before resuming. Prefer
generated `on`/`off` for the supported installation; they preserve settings and
participate in the scheduler's manual-override rules.

Record, replay, batch learning and generated controls accept `--device PATH` when
you deliberately need a specific LIRC device. Normally let capability discovery
select it. Do not assume that `/dev/lirc0` is always the receiver.

## Worker and service diagnostics

These commands do not send IR themselves:

```bash
python3 ~/raspberry-ac/energy_manager.py status
python3 ~/raspberry-ac/energy_manager.py refresh
systemctl is-active raspberry-ac-api.service raspberry-ac-receiver.service
journalctl -u raspberry-ac-api.service -u raspberry-ac-receiver.service -n 80 --no-pager
timedatectl show -p NTPSynchronized
vcgencmd get_throttled
```

An already enabled worker can independently act at its scheduled boundaries or
restore an owned OFF. Pausing before diagnostics prevents new automatic starts.
Inspect [the schedule rules](energy-scheduling.md) for clock, late-start and
restoration behavior. Pairing/revocation commands are documented in
[the Android guide](../android/README.md).

Review and redact logs, state and captures before sharing. Keep personal captures
out of Git; only intentionally sanitized protocol fixtures belong in
`tests/fixtures/`. See [Contributing](../CONTRIBUTING.md) and
[Security](../SECURITY.md).
