# Contributing

Bug reports, documentation improvements and carefully tested compatibility
contributions are welcome. Start with [Compatibility](docs/compatibility.md) and
[the scheduler's rules](docs/energy-scheduling.md) so the project stays clear
about which hardware it can control.

## Report a problem

Open a [GitHub issue](https://github.com/LEC1224/raspberry-ac/issues) with:

- Raspberry AC/app version, Pi model, OS version and remote model.
- What you expected, what happened and repeatable steps.
- Whether it concerns discovery, prices, a software transmission record or an
  observed physical appliance response. Distinguish these explicitly.
- Relevant **redacted** errors/events and the selected electricity area, if useful.

Never upload your complete state directory, captures folder, private provisioning
files, signing keys, tokens, pairing codes, Wi-Fi details or a customized disk
image. Review screenshots and logs before sharing them. Use the
[security reporting process](SECURITY.md) for vulnerabilities.

## Source layout

| Path | Purpose |
| --- | --- |
| `pi/ac_ir.py` | CLI, raw capture/replay and capability-based device discovery |
| `pi/toshiba.py` | Pure Toshiba encoding, decoding, waveforms and frame assembly |
| `pi/controller.py` | Atomic/locked last-known state, handset listener and controls |
| `pi/ac_api.py` | Pairing, local HTTP API and serialized app controls |
| `pi/energy_*.py` | Price validation, planning, clock guard and durable execution |
| `scripts/install_pi.*` | Public installation and generated service configuration |
| `android/app/src/main` | Native Java UI, discovery, network routing and resources |
| `tests/` | Hardware-independent Python regression suite and sanitized fixtures |
| `mechanical/` | OpenSCAD, exports, validation and packaging tools |
| `docs/` | Setup, compatibility and policy guides |

Runtime Python dependencies are in the standard library. Actual IR uses Linux
`ir-ctl`; installing dependencies and configuring services is the installer's job.
The Pi runtime is copied directly to `~/raspberry-ac`, without a nested `pi/`.
Local development material and credentials belong in ignored `.local/`.

## Make and verify a change

Keep changes focused and describe the user-visible behavior in your pull request.
For a demonstrated protocol, capture, state or scheduler bug, add a focused
regression test, then run:

```bash
python -m unittest discover -s tests -v
```

These tests run without Pi hardware on Linux and Windows. For Pi runtime changes,
also test the same suite on a Pi. `ac-ir ... --dry-run` can inspect generated
controls without transmitting or changing saved state. Documentation-only changes
need a review of rendered text and links; they need no IR transmission or reboot.

For Android changes, follow [the build and verification guide](android/README.md).
Use the same private signing key for your own updates. UI checks must distinguish
emulator results from physical phone discovery and appliance responses.

For case changes, regenerate all derived meshes, validation, previews and the
print bundle using [the mechanical guide](https://github.com/LEC1224/raspberry-ac/tree/main/mechanical). Retain collision,
bearing, optical-centre and mesh checks. Geometry validation does not establish
physical fit or cooling.

## Preserve the control guarantees

- New installs leave automation disabled, and the passive receiver only listens.
  Worker startup may resume an existing enabled schedule or owned restoration;
  it must not add a startup test/control command.
- Failed transmissions and dry runs must not update saved IR settings. Keep
  state updates locked/atomic and reject delayed receive data after newer sends.
- Preserve complete frames, checksums, lengths, reserved bits, repeats and gaps.
  Do not weaken validation to accept a noisy capture.
- Explicit manual power/mode wins. Restore only a scheduler-owned OFF, retain
  bounded recovery intents across crashes and never replay an uncertain OFF.
- Keep clock synchronization, backwards-clock, stale-price and late-start
  protections. Account for elapsed time across midnight and daylight-saving days.
- Network changes must not replay failed/queued writes or send a saved token to
  an endpoint before verifying the paired Pi's identity.

When physical testing is needed, prepare commands as a batch and verify OFF and
ON together while someone can observe the unit. Avoid leaving a heat pump OFF
while debugging. Include what was physically observed in the pull request;
successful `ir-ctl` output alone is software evidence.

## Add another protocol

Open an issue first with the handset/model and intended scope. The current
scheduler uses Toshiba full-state commands; generic raw capture is not a
pluggable multi-brand scheduler. A new protocol needs explicit power semantics,
settings preservation, validated fixtures and tests for repeats/toggles as well
as an actual OFF/ON check. Attribute third-party sources and keep their license
requirements in [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).

Contributions are provided under the repository's [MIT license](LICENSE), subject
to the third-party terms identified in the notices. Maintainers can follow the
[release guide](docs/releasing.md) for versioning, packaging and publication.
