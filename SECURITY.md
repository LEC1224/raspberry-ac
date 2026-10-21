# Security

Raspberry AC is a **trusted private LAN** controller for a physical appliance.
The current supported public release is **1.0.x**. This is a community project;
there is no guaranteed response time or long-term maintenance commitment.

## Report a vulnerability

Use [GitHub private vulnerability reporting](https://github.com/LEC1224/raspberry-ac/security/advisories/new)
when available. Include the affected version, impact and a minimal reproduction
without real credentials. If private reporting is unavailable, open an issue
asking for a private contact channel, without publishing exploit details or
secrets. Ordinary setup or compatibility problems belong in public issues with
redacted diagnostics.

## Deployment boundary

- The API listens on TCP **8765** using **plain HTTP**. A one-time pairing code
  creates a bearer token; HTTP does **not** encrypt either in transit.
- Use a trusted home LAN. **Do not port-forward the API**, expose it publicly or
  pair over an untrusted/shared network. IPv4 address and browser-origin checks
  are defense in depth, not an encrypted transport or network firewall.
- LAN clients can read public identity/pairing availability and download the APK.
  State, prices/configuration and control endpoints require pairing.
- The app verifies the persistent Pi identity before sending a saved token.
  Failed/queued writes are not replayed on reconnection, and writes do not retry
  over a different route. This does not make a hostile LAN safe.
- Keep the Pi OS updated, use SSH keys where practical and use a stable power
  supply. Local/root access to the Pi can read controller secrets and send IR.

## Protect private material

Pi state is under `~/.local/state/raspberry-ac/`; its `network/` subdirectory
contains pairing data, hashed token records and the persistent instance ID.
Keep that directory and backups private. Pairing-code display files should be
deleted after use. The Android app disables cloud backup for its pairing data.

Never commit `.local/`, captures, private images, Wi-Fi provisioning material,
SSH keys, APK signing keys/passwords, bearer tokens or pairing codes. Inspect
logs, screenshots, archive contents and Git history before publishing. A checksum
helps detect an incorrect download but cannot authenticate a compromised release
account on its own.

If a phone or token is lost, revoke all paired phones on the Pi:

```bash
python3 ~/raspberry-ac/ac_api.py revoke
```

Then open fresh pairing windows for the phones you trust. Revocation is not
needed for an ordinary APK update. If you suspect broader compromise, disable
automation, use the original remote to leave the appliance as desired, isolate
the Pi and rotate the affected credentials.

## Physical-control limits

IR provides no appliance feedback. Last-known state, a worker event and a
successful transmission cannot establish actual power, room temperature or
safe heating conditions. A power outage or blocked IR path can prevent ON
restoration. This controller must not be the sole protection against freezing,
overheating or other conditions requiring reliable temperature supervision.
