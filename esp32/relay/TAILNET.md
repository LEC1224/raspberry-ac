# Private Tailscale access for ESP32 AC

The direct route is **Settings → Remote access → Load from controller** on
home Wi-Fi. Pairing alone does not import the relay settings.

A paired phone can also use a trusted computer on its Tailscale network.
This works even if the computer is at a different site. The computer connects
to a separate HTTPS Worker, which uses the original controller's open
WebSocket. Both routes require that socket. The computer sees the phone's
bearer token in transit and must be trusted. The service does not store it.

## Connect a phone

1. Turn on Tailscale and allow ESP32 AC to use the VPN.
2. Open **Settings → Remote access**. In the address field, enter
   `http://100.x.y.z:8765`, using the relay computer's Tailscale IPv4 address.
   Clear both credential fields and tap **Save**.
3. Switch off Wi-Fi. In **Settings → System → Connection details** check the
   remote address, VPN state and selected route. Confirm the app reports a
   remote connection and loads state. This check needs no IR transmission.

The app saves one remote address. **Load from controller** on home Wi-Fi
switches back to direct access. Local discovery and pairing stay in place.
If the phone is replaced or re-enrolled, check the Tailscale device identity
before changing the permitted address.

## Deploy the separate Worker

Use the same account as the primary relay. Keep the primary Worker and its
`Controller` class deployed. The gateway has a different name, two independent
credentials and no board credential. It uses the same API allowlist. It cannot
pair devices, disclose remote settings or register a board socket.

From the repository root, privately create `.local/gateway.json` with
`CLIENT` (16 random bytes, lowercase hex) and `SECRET` (32 independent random
bytes, lowercase hex). Generate these afresh for this gateway. Use a unique
name starting with `esp32-ac-gateway-` and 10–20 lowercase letters or digits.
Run the following in a fresh PowerShell session with the project CLI.

```powershell
$env:AC_TAILNET_ENTRY = "esp32-ac-gateway-example12345" # replace with your gateway name
Push-Location esp32/relay
try {
    npm ci
    if ($LASTEXITCODE) { throw "Dependency installation failed" }
    & .\node_modules\.bin\cf.cmd deploy --secrets-file ..\..\.local\gateway.json --dry-run
    if ($LASTEXITCODE) { throw "Gateway build failed" }
    $build = Get-Content .cloudflare/output/v1/workers/default/worker.config.json -Raw | ConvertFrom-Json
    if ($build.name -ne $env:AC_TAILNET_ENTRY -or $build.env.BOARD) { throw "Wrong build" }
    & .\node_modules\.bin\cf.cmd deploy --prebuilt --secrets-file ..\..\.local\gateway.json
} finally {
    Pop-Location
    Remove-Item Env:AC_TAILNET_ENTRY
}
```

## Run the private listener

Install Node.js 24 and copy `phone.mjs` and `tailnet.mjs` together into a
private service directory. Put `private.json` next to them, encoded as UTF-8
without a BOM. Allow only administrators and SYSTEM to write there. Give the
service identity read and execute access. Keep the file out of Git and logs.

| Field | Value |
| --- | --- |
| `listen` | Computer's Tailscale IPv4 address |
| `phone` | Allowed phone's distinct Tailscale IPv4 address |
| `host` | Gateway's exact workers.dev hostname without scheme or path |
| `instance` | ESP32 instance ID verified on the trusted LAN at `/v1/info` |
| `CLIENT`, `SECRET` | Gateway credentials from the private file above |

On Windows run `node.exe tailnet.mjs` from that directory as a startup task
under Local Service, with restart on failure and no execution time limit.
Restrict the inbound TCP rule to the Node executable, Tailscale interface,
local Tailscale address, port 8765 and the phone's Tailscale address. The
process also enforces the source and destination independently. Do not
forward a router port or enable public sharing. Restart the task after
changing the file.

The phone and gateway implementations are tested with
`node --test esp32/test/tailnet.mjs` and `node esp32/test/plan.mjs`.
A successful identity check verifies the board route. Only a paired phone can
check authenticated state. A failed write is never retried by the listener.

To retire this route, switch the phone back to direct access, stop and remove
the startup task and its firewall rule, and delete only the separate gateway
Worker. Retire the corresponding secret files. The primary relay and the
ESP32 configuration are independent of this listener.
