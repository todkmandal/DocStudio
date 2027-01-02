# DocStudio

Photo & document editing plus accurate printing for print shops, cyber cafés and CSC centres.
Local-first, privacy-first, no mandatory login, and automatic 24-hour deletion of user content.

## Status

Phase 0 (foundation) — Android app shell with a working Home (projects list stored in Room with TTL),
Shop profile (offline, DataStore) and Settings (theme) on a Material 3 + Navigation 3 bottom-nav shell,
backed by a non-destructive `Project -> Pages[] -> Layers[]` document model and a 24-hour cleanup worker.

Phase 1 (editor, export & print preview) — full-screen editor with select/move, crop, perspective
correction, rotate, image adjustments, background colour replacement, text, shapes, freehand
draw/signature, offline QR codes, layers, page setup (A3/A4/A5/Letter/Legal, orientation, background),
undo/redo and autosave. Exports PDF (exact mm page boxes, tiled 300/600 DPI render), JPG, PNG and WebP
with optional target file size (±10%, minimum 4 KB), share sheet and Save to Downloads. Print preview
renders a print-ready PDF and hands it to Android's print framework (Wi-Fi/IPP/Bluetooth printers, exact
paper size, no margins). Everything stays on-device; exports and captures inherit the 24-hour cleanup.

Phase 2 (templates, multi-page & QR poster) — the Home "New document" sheet creates blank projects,
passport photo sheets, ID card front+back sheets and QR posters. Passport sheets tile a chosen country
standard (India Passport, USA, UK, Schengen/EU, Canada, Australia, China, Japan, UAE) on A4, A5 or
4 × 6 in with cut frames and print-at-100% instructions. ID card sheets place Aadhaar or PAN front and
back at the actual ISO ID-1 size (85.6 × 54 mm). In the editor, selecting a photo and tapping a frame
(or "Copy photo into all frames") center-crops and places it exactly into the frame without stretching,
as one undoable step. The editor now manages multiple pages: add, duplicate, delete, reorder, switch,
apply one paper size to all pages, and remove template guides. QR posters are generated offline with a
shop title, subtitle, caption and footer on A4. Multi-page projects export as multi-page PDF and print
through the existing preview/print flow.

Phase 3 (PC agent & transports) — a standalone Go agent (`agent/`) runs on the shop computer under Windows
or Linux and exposes a local HTTP API for ping, printer listing, raw-PDF print jobs and job polling, plus
UDP broadcast discovery on port 47821. It prints through SumatraPDF / Ghostscript / PowerShell `PrintTo`
on Windows and CUPS (`lp`) on Linux, with a dry-run backend for testing, and watches a USB inbox folder.
The Android app pairs with the agent over the shop Wi-Fi/hotspot (auto-discovery or manual address +
token), picks a printer, copies, duplex and colour, then uploads the print-ready PDF from Print preview
and follows the job status live. Android's system print dialog remains available for Wi-Fi/IPP/Bluetooth
printers. LAN is tried first; the optional cloud relay covers printing from other networks. PDF
merge/split/reorder tools are deferred to a later phase.

Phase 4 (cloud relay + PWA QR intake) — `relay/` is a Cloudflare Worker with one SQLite-backed Durable
Object per shop, R2 for PDF bytes and a cron sweep. Shops are provisioned with an admin token and get an
agent token plus a short intake code shown as a QR link (`/i/<shopId>?c=<code>`). Customers open that link
in the PWA (`relay/public/`), pick a PDF or photo (photos are converted to a single-page A4 PDF on-device),
choose copies/colour/duplex/paper and send it. The worker streams and validates the upload (PDF magic,
configurable 25 MB default limit) and the Durable Object deduplicates by `X-Idempotency-Key` and by content
hash while the first copy is pending, so retries and double taps never create duplicate jobs. The PC agent
polls outbound (no new inbound ports), claims a job with a 120 s lease, verifies SHA-256, prints through the
local queue on the default printer and reports `done`/`failed`/`cancelled`. PDF bytes are deleted from R2 as
soon as a job reaches a terminal status (and always within 24 hours by Durable Object alarm, cron sweep and
R2 lifecycle rule); job metadata is purged after 24 hours. The Android app has the matching relay print
section in Print preview: pair with the shop's intake link or URL + shop id + code, print via relay, watch
the job and cancel while it is queued; the last receipt is kept on-device so reopening the screen shows the
job instead of uploading again. LAN agent and Android system print keep working without any relay.

## Modules

| Module | Type | Purpose |
| --- | --- | --- |
| `:app` | Android app | Hilt application, Navigation 3 shell, bottom navigation, launcher icon |
| `:core:model` | Kotlin JVM | Document model (mm-based pages/layers), page operations, template slots, crop math, JSON codec, retention constants |
| `:core:templates` | Kotlin JVM | Photo standards, passport sheet / ID card sheet layout builders, QR poster builder |
| `:core:agent` | Kotlin JVM | PC agent protocol models, HTTP client, UDP discovery, cloud relay client (upload/status/cancel + intake-link parsing), transport selection |
| `:core:geometry` | Kotlin JVM | Units (mm/pt/px/DIP), rects, fit modes |
| `:core:common` | Android lib | Dispatchers, app scope, clock, SHA-256, countdown formatting |
| `:core:database` | Android lib | Room database, project metadata + JSON blob, `ProjectRepository`, draft cache, TTL filtering |
| `:core:datastore` | Android lib | DataStore preferences: theme, offline/online connection mode, print defaults, setup state, shop profile, PC agent pairing, relay pairing + last job receipt |
| `:core:files` | Android lib | Per-project asset storage, SHA-256 imports, project file GC, 24h `ExpiryCleaner` + WorkManager worker |
| `:core:image` | Android lib | Subsampled image decoding, non-destructive pixel pipeline (rotate/perspective/background/crop/adjust), offline QR generator |
| `:core:rendering` | Android lib | mm-accurate preview renderer, 2048 px tiled 300/600 DPI pipeline, PDF/JPG/PNG/WebP encoder with target-KB search, PDF writer (PdfBox-Android) |
| `:core:print` | Android lib | System print framework PDF adapter, FileProvider share sheet, Save to Downloads (MediaStore) |
| `:core:designsystem` | Android lib | Material 3 theme, colors, typography, shared empty state |
| `:feature:home` | Android lib | Recent projects list, new-document sheet (blank, passport sheet, ID sheet, QR poster), live expiry countdown, Received files (Online mode), Office→PDF via PC agent |
| `:feature:editor` | Android lib | Full-screen editor: gestures, live preview, panels, layers, template frames, multi-page manager, undo/redo |
| `:feature:export` | Android lib | Format/DPI/target-KB export screen with share and save |
| `:feature:printpreview` | Android lib | Multi-page print preview, DPI choice, system print dialog, share PDF, PC agent pairing & job status, cloud relay pairing, upload, tracking & cancel |
| `:feature:shop` | Android lib | Offline shop profile form |
| `:feature:settings` | Android lib | One-time 4-step shop setup wizard (reopenable), offline/online mode, PC agent + default printer + auto-start install, print defaults, theme, automatic update check, privacy & about |
| `build-logic` | Included build | Convention plugins (`docstudio.jvm.library`, `docstudio.android.library`, `.compose`, `.application`, `.hilt`) |
| `agent/` | Go 1.24 module | Standalone DocStudio PC agent for Windows and Linux (HTTP API, UDP discovery, printer backends, USB inbox, outbound relay client) |
| `relay/` | Cloudflare Worker | Relay API + Durable Object per shop + R2 PDF storage + 24h purges + static PWA QR intake page (`public/`) + Node tests |
| `scripts/` | PowerShell | One-time automation: `setup-github.ps1` (create repo + first push), `setup-cloudflare.ps1` (R2/KV/secret/deploy/shop) |
| `.github/workflows/` | GitHub Actions | `ci.yml` (Android + Go + relay tests), `release.yml` (APK + Windows/Linux agent + `version.json` GitHub Release), `deploy-relay.yml` (Cloudflare deploy) |

## First-run shop setup (one time)

On first launch the app opens a guided 4-step setup wizard; every step is saved on-device and the
wizard can be skipped with **Later** and reopened anytime from **Settings → Shop setup**:

1. **Shop** — shop name, owner, phone, address and receipt footer (used on receipts and QR posters).
2. **Connection** — choose **Offline (LAN only)** or **Online (Cloud relay + LAN)**. Online can pair
   the Cloudflare relay by pasting the intake link (`/i/<shopId>?c=<code>`) or entering relay URL,
   shop id and intake code; the app verifies the relay protocol before saving.
3. **Shop PC agent** — find the agent on the same Wi-Fi or enter PC address, port and pairing token.
   Pick a default printer, then enable **PC agent auto-start** and save that printer as the shop
   default in one tap. This step is optional and can be skipped.
4. **Print defaults** — copies, colour/B&W, single/duplex and DPI (150/300/600), applied to new PC
   agent, cloud relay and direct IPP jobs. Editable later in Settings.

Offline vs Online:

| | Offline (LAN only) | Online (Cloud relay + LAN) |
| --- | --- | --- |
| PC agent over shop Wi-Fi/hotspot | Yes | Yes |
| Android system print (Wi-Fi/IPP/Bluetooth) | Yes | Yes |
| Cloud relay print from another network | Hidden first, still reachable | Shown first |
| QR intake page + Home **Received files** | Hidden (with a hint) | Shown and refreshed on mode switch |
| Internet required | No | Only for relay features |

The mode is stored in DataStore (`connection_mode`) and can be switched in **Settings → Connection
mode** at any time; saved defaults live in the same place (`print_*` keys).

## PC agent

Prebuilt binaries are attached to every GitHub Release
(`docstudio-agent-windows-amd64.exe`, `docstudio-agent-linux-amd64`); local builds go to `agent/dist/`.
Just **double-click the exe** on Windows — first run generates the config/token,
opens the built-in PC editor, and prints the pairing token in the console.
(If SmartScreen appears: **More info → Run anyway**; allow Private network in
the Firewall prompt. There is no installer — the exe is portable.) To preset
values from PowerShell:

```powershell
docstudio-agent-windows-amd64.exe -name "Shop PC" -token YOUR-SECRET
```

Then open Print preview in the app, find the agent under "Shop PC agent" (or enter its address and token
manually), pick a printer and tap "Print via PC agent". See [`agent/README.md`](agent/README.md) for flags,
firewall notes, the HTTP API and the Linux systemd unit.

## Cloud relay (optional, Online mode)

The relay is only needed when the phone is not on the shop's Wi-Fi (for example a customer sending a
document over mobile data, or a shop that wants a QR intake poster). Everything else works offline.

**One-time Cloudflare setup (automated):** log in once with `npx wrangler login`, then run from the
repository root:

```powershell
.\scripts\setup-cloudflare.ps1 -ShopName "Sharma Digital Seva"
```

The script creates the R2 bucket and `SHOPS_KV` namespace, writes the KV id and worker URL into
`relay/wrangler.toml`, stores `RELAY_ADMIN_TOKEN`, deploys the Worker + PWA, and provisions the first
shop into `relay/shop-credentials.json` (git-ignored). It can be re-run safely. Manual steps and the
HTTP API are documented in [`relay/README.md`](relay/README.md); the full one-time checklist (GitHub
repo, Cloudflare token, secrets, first release) is in [`SETUP.md`](SETUP.md).

1. Deploy the Worker from `relay/` (or let `.github/workflows/deploy-relay.yml` deploy on every push to
   `main` that touches `relay/`). The `*/10 * * * *` cron and the 1-day R2 lifecycle rule guarantee
   24-hour cleanup:

   ```powershell
   npx wrangler r2 bucket create docstudio-relay-files
   npx wrangler kv namespace create SHOPS_KV          # put the id in wrangler.toml
   npx wrangler secret put RELAY_ADMIN_TOKEN
   npx wrangler deploy
   # R2 lifecycle backstop: dashboard → R2 → bucket → Settings → Object lifecycle rules
   # matching relay/r2-lifecycle.json (prefix shops/, delete after 1 day)
   ```

2. Provision a shop (admin token) and note `shop.id`, `shop.agentToken`, `shop.intakeCode` and
   `shop.intakeUrl` (`setup-cloudflare.ps1` does this for the first shop):

   ```powershell
   curl -X POST https://YOUR-RELAY.workers.dev/api/v1/shops `
     -H "Authorization: Bearer $env:RELAY_ADMIN_TOKEN" `
     -H "Content-Type: application/json" -d '{\"name\":\"Sharma Digital Seva\"}'
   ```

3. Start the shop PC agent with outbound polling (no new firewall ports):

   ```powershell
   docstudio-agent-windows-amd64.exe -relay-url https://YOUR-RELAY.workers.dev `
     -relay-shop SHOP_ID -relay-token AGENT_TOKEN
   ```

4. Print the QR poster for `https://YOUR-RELAY.workers.dev/i/SHOP_ID?c=INTAKE_CODE` (the PWA lives at that
   link). On the phone, switch to **Online** and paste the intake link in **Settings → Shop setup** (or
   Print preview → "Cloud relay"). Tap "Print via relay" to print on the shop PC from any network.
   Customers scan the same QR with their own phone and upload a PDF or photo without installing anything;
   shop staff see it on Home → **Received files** (Online mode only) with Edit / Print / Share / Delete.

Security: the intake code only allows uploading to that shop and reading jobs uploaded with its receipt
token; the agent token never leaves the PC agent and the relay. The code can be rotated by re-provisioning
the shop; the old shop id stays isolated.

## GitHub + Cloudflare automation

- **`.github/workflows/ci.yml`** — Android debug build + all unit tests, Go `vet`/tests, relay Node tests.
- **`.github/workflows/release.yml`** — on a `v*` tag (or manual dispatch): builds the release APK, the
  Windows/Linux PC agent binaries, a `version.json` update manifest, publishes them to a GitHub Release,
  and commits the refreshed `relay/public/app/version.json` to `main`. The Android app checks
  `docstudio.updateManifestUrl` (default: raw `version.json` on `main`) and the paired relay's
  `/app/version.json`, and notifies automatically in Settings when a newer `versionCode` exists.
- **`.github/workflows/deploy-relay.yml`** — runs relay tests, then deploys the Cloudflare Worker + PWA
  using the `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`, `CLOUDFLARE_KV_NAMESPACE_ID` and
  `RELAY_ADMIN_TOKEN` repository secrets (skipped with a notice when they are not configured).
- **`scripts/setup-github.ps1`** — creates `todkmandal/DocStudio` via the GitHub API, commits and pushes
  the workspace (token never stored in `.git/config`).
- **`scripts/setup-cloudflare.ps1`** — one-time R2/KV/secret/deploy/shop provisioning described above.

Release signing is optional: if the `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
`ANDROID_KEY_ALIAS` and `ANDROID_KEY_PASSWORD` secrets are set, the release workflow signs with that
keystore; otherwise the release APK is debug-signed for direct sideload/testing.

## Build

Requirements: JDK 17+ and the Android SDK (platform 37.1, build-tools 36.0.0). Modules compile against
`compileSdk 37.1`, `minSdk 26`, and the app targets SDK 37.

```bash
./gradlew :app:assembleDebug
./gradlew testDebugUnitTest test
./gradlew :app:assembleRelease          # release/default-signed APK
./gradlew :app:assembleRelease -Pdocstudio.versionName=0.3.0 -Pdocstudio.versionCode=1003
```

On Windows use `gradlew.bat`. `local.properties` is machine-specific and git-ignored. Optional Gradle
properties: `docstudio.versionCode`, `docstudio.versionName` (defaults 2 / 0.2.0) and
`docstudio.updateManifestUrl` (default raw GitHub `relay/public/app/version.json` on `main`).

## Data & retention

- Projects live in a Room database (`projects` table); list screens never load the JSON blob.
- Imported files live under `files/docstudio/projects/<projectId>/`; deleting a project removes its folder.
- Exports and camera captures go to `files/docstudio/exports/` and `files/docstudio/staging/` and are exposed to other
  apps only through a non-exported `FileProvider`. "Save to Downloads" copies files to `Downloads/DocStudio`.
- Every project has `expiresAtMillis` (rolling 24 hours from the last edit). Expired projects are hidden immediately
  and physically removed by `ExpiryCleaner`, which runs on app start and hourly through WorkManager.
- Orphan project folders not present in the database are swept once they are older than 24 hours.
- Editing is non-destructive: `Project -> Pages[] -> Layers[]` in physical millimetres, with layers stored as
  parameters (crop rect, perspective quad, adjustments, text, strokes) and the original asset bytes kept untouched.
  Preview renders at screen width; exports render in 2048 px tiles at 300/600 DPI and embed exact mm page boxes in PDF.
- Templates are ordinary projects: guide frames are locked, removable `Guide ·` layers; photo frames are marked with
  a `slotLabel` on the guide rectangle. Filling a frame only updates the photo layer's transform and center crop —
  assets are never re-encoded. Passport/ID photo rules change, so the app labels standards as reference presets.

## Roadmap

- Phase 0: project foundation
- Phase 1: editor (crop/rotate/perspective/adjust/background/text/shapes/draw/QR/layers), export (PDF/JPG/PNG/WebP + target KB),
  print preview + system printing
- Phase 2: passport photo sheets (country standards), ID templates, multi-page, QR poster (this milestone)
- Phase 3: Go PC agent (Windows + Linux), transport manager (LAN/hotspot/USB/cloud), USB & system printing — agent,
  Android client library, pairing UI and live job status complete
- Phase 4: Cloudflare relay + PWA QR intake, 24h R2 lifecycle, zero-duplicate job pipeline — relay Worker, Durable
  Object per shop, PWA intake (PDF or photo), agent outbound relay client and Android relay transport complete
- Phase 5: direct IPP Wi-Fi printing, Office conversion via PC agent, font packs, store release
  - Started: PC agent `POST /api/v1/convert` (LibreOffice/soffice) + Android agent client `convertOfficeToPdf(...)` + Home "Convert Office to PDF (PC agent)" action (convert → save/share PDF)
  - Started: Direct Wi-Fi IPP print (Android -> `ipp://` printer URL) from Print Preview; copies/color/duplex + saved printer URL
  - Started: Text font families (Sans/Serif/Mono/Cursive/Condensed) in editor + renderer
  - Started: Release signing scaffold (`keystore.properties.example`, app release config)
- Deferred: PDF merge/split/reorder tools (skipped in Phase 2, planned for a later phase)
