# DocStudio PC Agent

The DocStudio PC agent runs on the print shop's Windows or Linux computer. It
lets the DocStudio Android app print PDFs on **wired USB / shared printers**
attached to that computer over the local Wi-Fi / hotspot / USB-tethered
network. No cloud account or internet connection is needed.

- Finds printers installed on the PC (Windows spooler / CUPS on Linux).
- Accepts PDF jobs from the Android app over LAN with a pairing token.
- Auto-discovers on the LAN using a UDP broadcast probe.
- Watches USB inbox folders and prints PDFs copied over USB.
- Polls the optional DocStudio cloud relay outbound (no inbound ports) so jobs
  uploaded from the PWA QR intake page at the shop also print here.
- Serves a built-in **PC editor** at `http://<pc-address>:47820/editor` — the
  full editing suite (crop, rotate, flip, brightness/contrast/saturation/blur,
  B&W, text, shapes, passport/Aadhaar/grid sheets, custom page size in
  mm/cm/inch/px, exact-KB and original-size export) plus direct printing on
  this PC's printers and loading relay Received files. Works fully offline;
  the pairing token stays required for every API it calls.
- Lets the Android app **download/share this exact agent executable** from
  Settings → Shop setup → PC agent software (Download agent / Share agent).
- Deletes job files automatically after **24 hours**.
- One static binary per platform, no installer or runtime needed.

> Phase 3 of the DocStudio roadmap with the Phase 4 relay client included.
> Bluetooth and document conversion arrive in later phases; the relay server and
> PWA live in [`../relay`](../relay/README.md).

## Quick start (Windows)

1. Download `docstudio-agent-windows-amd64.exe` (build it with `build.ps1` or
   take it from `agent\dist\`).
2. Double-click it. If Windows shows **"Windows protected your PC"**
   (SmartScreen, because the exe is unsigned), click **More info → Run anyway**.
   First run creates the config + pairing token automatically and opens the
   built-in PC editor in your browser. Windows Firewall asks for network access:
   allow it on **Private networks** (or run `New-NetFirewallRule` for TCP 47820
   and UDP 47821, see below). Keep the console window open while using the agent
   (Ctrl+C or closing it stops the agent).
3. The console prints the agent name, pairing token and API URLs, e.g.:
   ```
   DocStudio PC agent 1.0.0 (windows/amd64)
   agent name: SHOP-PC
   pairing token: K7M4Q2XA
   API: http://192.168.1.20:47820
   Editor (is PC par editing): http://192.168.1.20:47820/editor
   UDP discovery port: 47821
   USB inbox: C:\Users\shop\AppData\Roaming\docstudio-agent\inbox
   spool: C:\Users\shop\AppData\Roaming\docstudio-agent\data\jobs (jobs are deleted automatically after 24h)
   ```
4. For reliable USB printing install **SumatraPDF** (recommended; honours
   printer, copies, duplex, paper and colour):
   `winget install SumatraPDF.SumatraPDF`
   If SumatraPDF is missing the agent tries **Ghostscript** (`gswin64c`), and
   finally the Windows PDF association (`Start-Process -Verb PrintTo`), which is
   best effort only (no copies/duplex control).
5. In the Android app open a document → **Print preview** → **Shop PC agent**
   → **Find PC agents on Wi-Fi** (or **Enter PC address manually**) → enter the
   pairing token → choose a printer → **Print via PC agent**.

## Quick start (Linux)

```sh
chmod +x docstudio-agent-linux-amd64
./docstudio-agent-linux-amd64
```

- Printing uses CUPS: install `cups` / `cups-client` (`lp`, `lpstat`) and add
  the shop's printers in the CUPS web UI (`http://localhost:631`). The user that
  runs the agent must be allowed to print (add it to the `lp` group or configure
  CUPS `SystemGroup`).
- The config lives in `~/.config/docstudio-agent/config.json`, the USB inbox in
  `~/.config/docstudio-agent/inbox` and the spool in
  `~/.config/docstudio-agent/data/jobs`.
- To run at boot, create `/etc/systemd/system/docstudio-agent.service`:

```ini
[Unit]
Description=DocStudio PC Agent
After=network-online.target cups.service
Wants=network-online.target

[Service]
ExecStart=/opt/docstudio-agent/docstudio-agent-linux-amd64
Restart=on-failure
User=shop

[Install]
WantedBy=multi-user.target
```

## Command line flags

Flags override the stored config and are saved back to `config.json`.

| Flag | Default | Description |
| --- | --- | --- |
| `-port` | `47820` | HTTP API port. |
| `-discovery-port` | `47821` | UDP discovery port. |
| `-bind` | `0.0.0.0` | Address the HTTP API binds to. |
| `-name` | hostname | Agent name shown on phones. |
| `-token` | random 8 chars | Pairing token (alphabet `ABCDEFGHJKLMNPQRSTUVWXYZ23456789`). |
| `-inbox` | `<config dir>/inbox` | Comma-separated USB inbox directories. |
| `-config` | user config dir + `config.json` | Config file path. |
| `-data` | `<config dir>/data` | Spool/data directory (jobs live under `data/jobs`). |
| `-sumatra` | auto-detected | Path to `SumatraPDF.exe` (Windows). |
| `-ghostscript` | auto-detected | Path to `gswin64c.exe` (Windows). |
| `-dry-run` | `false` | Accept and log jobs without touching a real printer. |
| `-version` | | Print version/protocol and exit. |
| `-relay-url` | unset | Relay base URL, e.g. `https://relay.example.com` (optional, Phase 4). |
| `-relay-shop` | unset | Relay shop id from shop provisioning. |
| `-relay-token` | unset | Relay agent token from shop provisioning (separate from the LAN pairing token). |

Example headless start on Windows:

```powershell
.\docstudio-agent-windows-amd64.exe -name "CSC Shop PC" -port 47820 -inbox "D:\DocStudio\Inbox"
```

Windows config path: `%AppData%\docstudio-agent\config.json` (contains the
pairing token, file permissions restricted).

### Firewall

Allow inbound TCP `47820` (API) and UDP `47821` (discovery) on private
networks. Example PowerShell rule (run as Administrator):

```powershell
New-NetFirewallRule -DisplayName "DocStudio Agent" -Direction Inbound `
  -Protocol TCP -LocalPort 47820 -Profile Private -Action Allow
New-NetFirewallRule -DisplayName "DocStudio Agent Discovery" -Direction Inbound `
  -Protocol UDP -LocalPort 47821 -Profile Private -Action Allow
```

On Linux open the ports with `ufw allow 47820/tcp && ufw allow 47821/udp`.

## USB inbox (no Wi-Fi required)

Copy any `.pdf` file into the inbox folder (for example while the phone is
connected over USB file transfer). The agent polls the folder every 3 seconds,
waits until the file size is stable for two scans, queues the PDF to the default
printer and moves the file to `<inbox>/printed/` (never overwriting earlier
copies). Files that fail validation (not a PDF, empty, >100 MB) stay in the
inbox for inspection. Use `-inbox "D:\Inbox,E:\Inbox"` for multiple folders.

## Cloud relay (QR / remote printing, optional)

When `-relay-url`, `-relay-shop` and `-relay-token` are all set (or stored in
`config.json` as `relayUrl`, `relayShopId`, `relayToken`), the agent polls the
relay for jobs uploaded through the shop's PWA QR page:

```powershell
.\docstudio-agent-windows-amd64.exe -name "Shop PC" `
  -relay-url "https://relay.example.com" `
  -relay-shop "0123456789abcdef" `
  -relay-token "AGENT_TOKEN_FROM_SHOP_PROVISIONING"
```

- **Outbound HTTPS only** — the shop firewall needs no new inbound ports. If
  the shop is offline, polling errors are rate-limited in the log and LAN/USB
  printing keeps working.
- Every 3 seconds the agent lists queued relay jobs (`GET .../agent/jobs`),
  claims one (`POST .../claim`), downloads it (`GET .../file`, SHA-256 checked
  against the job), prints it on the **system default printer** through the
  same local queue and backends as LAN jobs (SumatraPDF → Ghostscript →
  PrintTo on Windows, CUPS on Linux), then reports `done`, `failed` or
  `cancelled` (`POST .../status`, with the error message on failure).
- Claim leases are 120 seconds. If a download fails transiently the agent does
  not report anything; the relay requeues the job after the lease. If the agent
  printed a job but could not deliver the status (network drop), the outcome is
  remembered in memory and reported on the next claim of that job **without
  printing it again**.
- Job options from the PWA (title, copies, colour, duplex, paper, file name)
  are honoured; the relay deletes the PDF from R2 as soon as the status report
  arrives and always within 24 hours.
- Set the three flags to empty strings (`-relay-url "" -relay-shop "" -relay-token ""`)
  to disable relay polling.

## HTTP API (v1)

Base URL: `http://<agent-ip>:47820`. JSON bodies, UTF-8.
Protected routes need `X-DocStudio-Token: <token>` or
`Authorization: Bearer <token>`. Unauthenticated requests get `401` with
`{"error":"..."}`.

| Method | Path | Auth | Description |
| --- | --- | --- | --- |
| `GET` | `/healthz` | no | `ok` text, for monitors. |
| `GET` | `/api/v1/ping` | no | `{service, version, protocol, name, platform, authRequired}`. |
| `GET` | `/api/v1/printers` | yes | `{printers:[{name,isDefault,status,driver,port}], default}`. |
| `POST` | `/api/v1/convert?filename=doc.docx` | yes | Convert an Office document to PDF (LibreOffice/soffice). Raw body or multipart `file`. Returns `application/pdf` bytes. |
| `POST` | `/api/v1/jobs` | yes | Upload a PDF (raw body `Content-Type: application/pdf`, or multipart field `file`). Query/form params: `title`, `printer`, `copies` (0–99, 0→1), `duplex`, `color` (default `true`), `paper`, `filename`, `source`. Returns `201 {"job": {...}}`. |
| `GET` | `/api/v1/jobs` | yes | `{"jobs":[...]}` newest first. |
| `GET` | `/api/v1/jobs/{id}` | yes | `{"job": {...}}`; `404` when missing. |
| `DELETE` | `/api/v1/jobs/{id}` | yes | Deletes a queued/finished job. `409` with the job when it is printing. |

Job status: `queued` → `printing` → `done` or `failed` (or `cancelled`).
Jobs interrupted by an agent restart are marked `failed` instead of being
printed twice. Finished jobs are removed after 24 hours (files are deleted even
if the agent is running, cleanup runs every 10 minutes and at startup).

Example:

```sh
curl -H "X-DocStudio-Token: K7M4Q2XA" http://192.168.1.20:47820/api/v1/printers
curl -X POST -H "X-DocStudio-Token: K7M4Q2XA" -H "Content-Type: application/pdf" \
  --data-binary @sheet.pdf \
  "http://192.168.1.20:47820/api/v1/jobs?title=Passport&copies=2&duplex=false&color=true&paper=A4"
```

### Discovery protocol

Phones broadcast the UDP datagram `DOCSTUDIO_DISCOVER_V1` to port `47821`
(global broadcast and each interface's broadcast address). The agent replies
with JSON:

```json
{"service":"docstudio-agent","protocol":1,"name":"SHOP-PC","version":"0.1.0","platform":"windows","port":47820,"authRequired":true,"printers":["HP LaserJet","PDF"]}
```

`printers` is cached for 15 seconds so discovery stays fast. Only plain text
probes get a reply. The API token is never sent in the discovery reply; the
phone sends it on the first authenticated request.

## Security & privacy

- Pairing token: 8 characters from a 32-character alphabet (~40 bits) plus
  LAN-only binding; rotate it with `-token` or by editing `config.json`.
- The agent is meant for a trusted shop LAN / hotspot. Do not expose port 47820
  to the internet; use the Phase 4 relay for remote printing.
- The relay agent token is stored in `config.json` with user-only permissions
  and is never written to the log (only the relay URL and shop id are).
- Uploaded PDFs must start with `%PDF-`, are stored with `0600`-style
  permissions under `data/jobs/<id>/document.pdf` and removed after 24 hours.
- `config.json` stores the token and is written with user-only permissions
  (`0600`, directory `0700`).

## Development

Requires Go 1.24+ (built and tested with Go 1.27).

```sh
cd agent
go vet ./...
go test ./...
sh build.sh            # Linux/macOS shell
powershell -File build.ps1   # Windows PowerShell
```

Layout:

- `cmd/docstudio-agent` – flags, wiring, startup banner, graceful shutdown.
- `internal/config` – `config.json`, token generation, defaults.
- `internal/discovery` – UDP probe responder.
- `internal/printer` – printer backends: dry-run, CUPS (`lp`/`lpstat`),
  Windows (PowerShell printer list, SumatraPDF/Ghostscript/PrintTo printing).
- `internal/jobs` – JSON-backed job store, sequential print worker, queue,
  100 MB / 99 copies limits, 24h cleanup, restart recovery.
- `internal/usbinbox` – stable-size PDF inbox watcher with `printed/` archive.
- `internal/server` – HTTP API with token auth and Go 1.22 method routing.
- `internal/relay` – outbound relay client: poll, claim, download, SHA-256
  check, print through the local queue, report status, lease recovery.
- `internal/version` – version and protocol constants.
