# DocStudio — one-time full-system setup

Everything below is done **once per shop** (or once per maintainer account for releases).
After that, the Android app's first-run wizard handles daily configuration and everything can be
edited later from **Settings → Shop setup**. Offline shops only need the PC agent; the Cloudflare
relay and GitHub release pipeline are optional.

## 0. What you need

| Component | Needed for | Notes |
| --- | --- | --- |
| Android phone (API 26+) | Counter app | Install the APK from a GitHub Release |
| Shop PC (Windows 10/11 or Linux x64) | Wired printer / Office conversion / relay polling | Run `docstudio-agent` |
| Node.js 20+ | Relay deploy + relay tests | Only for maintainers |
| Go 1.24+ | Building the PC agent locally | Optional: GitHub Releases already ship binaries |
| GitHub account | Releases, CI, update manifest | Default owner/repo: `todkmandal/DocStudio` |
| Cloudflare account | Online mode (QR intake + remote print) | Optional; offline mode works without it |

## 1. Publish the repository on GitHub (once per maintainer)

1. Create a personal access token (classic or fine-grained) with **repo** and **workflow** access:
   <https://github.com/settings/tokens>.
2. From the repository root in PowerShell:

   ```powershell
   $env:GITHUB_TOKEN = "ghp_..."        # not written to .git/config
   .\scripts\setup-github.ps1
   ```

   The script creates `todkmandal/DocStudio` if missing, initialises git on `main`, commits the
   workspace and pushes it. Use `-Owner <you> -Repo <name>` for a different repository, or
   `-Private` for a private repo (raw `version.json` URLs then need a token; prefer public or rely
   on the relay's `/app/version.json`).

3. Manual alternative if you prefer the GitHub UI: create an empty repository, then:

   ```powershell
   git init -b main
   git add -A
   git commit -m "chore: DocStudio app, PC agent and Cloudflare relay"
   git remote add origin https://github.com/todkmandal/DocStudio.git
   git push -u origin main
   ```

## 2. Set up Cloudflare relay (once per maintainer; required for Online mode)

Create a Cloudflare API token at <https://dash.cloudflare.com/profile/api-tokens> with
**Workers Scripts: Edit**, **Workers KV Storage: Edit**, **R2: Edit**, and account read.
Note the Account ID from the Cloudflare dashboard.

Local terminal route (easiest, no API token needed):

```powershell
cd relay
npx wrangler@4 login
cd ..
.\scripts\setup-cloudflare.ps1 -ShopName "Sharma Digital Seva"
```

The script:

1. creates the R2 bucket `docstudio-relay-files`,
2. creates the KV namespace `SHOPS_KV` and writes its id into `relay/wrangler.toml`,
3. sets the `RELAY_ADMIN_TOKEN` Worker secret (pass `-AdminToken` or accept a generated one),
4. deploys the Worker + PWA, detects the `https://docstudio-relay.<subdomain>.workers.dev` URL and
   writes it as `RELAY_PUBLIC_URL` in `relay/wrangler.toml`,
5. provisions the first shop and saves `relay/shop-credentials.json` (git-ignored) containing
   `shop.id`, `shop.agentToken`, `shop.intakeCode`, `shop.intakeUrl`.

Then apply the R2 lifecycle backstop once: Cloudflare dashboard → R2 → `docstudio-relay-files` →
Settings → Object lifecycle rules → rule with prefix `shops/`, delete after 1 day (matches
[`relay/r2-lifecycle.json`](relay/r2-lifecycle.json)).

### Let GitHub Actions deploy the relay automatically

Add these repository secrets (GitHub → Settings → Secrets and variables → Actions):

| Secret / variable | Value |
| --- | --- |
| `CLOUDFLARE_API_TOKEN` | API token with Workers Scripts/KV/R2 edit |
| `CLOUDFLARE_ACCOUNT_ID` | Cloudflare account id |
| `CLOUDFLARE_KV_NAMESPACE_ID` | KV id written into `wrangler.toml` by the script |
| `RELAY_ADMIN_TOKEN` | Same admin token used by the script |
| `RELAY_PUBLIC_URL` (variable) | `https://docstudio-relay.<subdomain>.workers.dev` |

After that, every push to `main` touching `relay/` runs the tests and redeploys via
`.github/workflows/deploy-relay.yml`. Without these secrets the workflow skips deployment cleanly.

## 3. Create the first release (APK + PC agent + update manifest)

Push a tag or run the **Release** workflow from the GitHub Actions tab:

```powershell
git tag v0.3.0
git push origin v0.3.0
```

The workflow builds:

- `DocStudio-<version>.apk` — Android app (release build; debug-signed unless the optional Android
  keystore secrets below are set),
- `docstudio-agent-windows-amd64.exe` and `docstudio-agent-linux-amd64` — PC agent,
- `version.json` — in-app update manifest `{versionCode, versionName, downloadUrl, notes}`.

It publishes a GitHub Release and commits the refreshed `relay/public/app/version.json` to `main`,
which serves both GitHub raw and the relay's `/app/version.json`. The app checks it automatically
when Settings opens and shows an update banner/dialog when `versionCode` is newer.

Optional Android signing secrets (for Play Store or stable signing keys):

| Secret | Value |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Base64 of the `.jks` keystore (`[Convert]::ToBase64String([IO.File]::ReadAllBytes("release.jks"))`) |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

Never commit `keystore.properties`, `*.jks` or `relay/shop-credentials.json` (already in `.gitignore`).

## 4. Install the shop PC agent (once per shop PC)

1. Download `docstudio-agent-windows-amd64.exe` (or the Linux binary) from the GitHub Release.
2. Start it with a pairing token you choose (the app asks for this same token):

   ```powershell
   .\docstudio-agent-windows-amd64.exe -name "Shop PC" -token YOUR-SECRET
   ```

   For Online mode add the relay flags from `relay/shop-credentials.json`:

   ```powershell
   .\docstudio-agent-windows-amd64.exe -name "Shop PC" -token YOUR-SECRET `
     -relay-url https://YOUR-RELAY.workers.dev -relay-shop SHOP_ID -relay-token AGENT_TOKEN
   ```

3. Keep the agent running; the Android setup wizard can enable auto-start (Windows Startup folder /
   Linux autostart entry) and save the default printer over the LAN. You can also do it locally:

   ```powershell
   .\docstudio-agent-windows-amd64.exe --install -token YOUR-SECRET -relay-url ... -relay-shop ... -relay-token ...
   ```

   `--install` persists the config, writes the auto-start entry and prints its path and saved
   default printer.

## 5. Install the Android app and run the first-launch wizard

1. Install `DocStudio-<version>.apk` (allow install from unknown sources for the file manager).
2. The app opens **Shop setup** automatically on first launch:
   - **Shop**: enter the shop name (used on receipts, QR posters and print headers).
   - **Connection**: pick **Offline (LAN only)** or **Online (Cloud relay + LAN)**. For Online, paste
     `shop.intakeUrl` from `relay/shop-credentials.json` (the `/i/<shopId>?c=<code>` link) and tap
     **Verify & save relay pairing**.
   - **Shop PC agent**: tap **Search PC agents** on the same Wi-Fi or enter PC address, port and
     pairing token → **Connect PC agent** → pick the default printer → **Enable auto-start & save
     "<printer>"**. Skippable with **Skip PC setup for now**.
   - **Print defaults**: copies, colour/B&W, single/duplex and DPI (150/300/600) → **Finish setup**.
3. Tap **Later** at any time to skip; the app marks setup as seen and never blocks the main tabs.
   Everything is editable later in **Settings → Shop setup**, **Connection mode** and **Print
   defaults**.

How the selected mode changes the app:

- **Offline**: Home hides Received files and shows an Offline hint instead; Print preview shows the
  shop PC agent first and Android system print works with no internet.
- **Online**: Home loads **Received files** through the PC agent's relay inbox proxy; Print preview
  shows Cloud relay first, then PC agent, then direct IPP/system print. Both transports stay
  available in either mode.

## 6. Daily use & later changes

- **Photo / document editing**: Home → New document (blank, passport sheet, ID sheet, QR poster) →
  editor live preview with non-modal control dock → export PDF/JPG/PNG/WebP at target KB ±10%, share
  or Save to Downloads.
- **Printing**: Print preview → pick DPI → choose PC agent (LAN), Cloud relay (remote) or direct
  IPP / Android print. Print defaults are pre-filled and can be changed per job.
- **Shop QR poster**: Shop tab → edit shop profile → QR poster for the relay intake link.
- **Customer QR intake**: customer scans the poster, uploads a PDF or photo (converted on-device to
  A4 PDF), chooses copies/colour/duplex and sends; files auto-delete within 24 h; the shop PC agent
  claims, prints and reports automatically.
- **App updates**: install the new APK from the Update banner in Settings, or re-run the Release
  workflow with a higher version (tag `v0.4.0` etc.). Version code is derived from the workflow run
  number (`1000 + run_number`) and is always higher than previous releases.
- **Default values**: change password-free settings anytime in Settings; to change shipped defaults
  edit `PrintDefaults` / `AppPreferences` in
  `core/datastore/src/main/kotlin/com/docstudio/core/datastore/Models.kt`, default update URL in
  `feature/settings/build.gradle.kts`, or `relay/public/app/version.json` for the current manifest.

## Troubleshooting

| Symptom | Fix |
| --- | --- |
| `setup-github.ps1` returns 404/403 | Token missing `repo` + `workflow` scopes, or wrong `-Owner` |
| `setup-cloudflare.ps1` says not logged in | Run `npx wrangler@4 login` (or set `CLOUDFLARE_API_TOKEN`/`CLOUDFLARE_ACCOUNT_ID`) |
| Relay health check fails right after deploy | New `*.workers.dev` URLs can take a minute; re-run with `-SkipDeploy` or wait and ping `/api/v1/ping` |
| App update check shows "no source" | Repository is private or `main` has no `relay/public/app/version.json` yet; pair the relay (it serves `/app/version.json`) or make the repo public |
| PC agent not discovered | Same Wi-Fi/hotspot subnet, allow port 47820/TCP + UDP 47821 through Windows Firewall, or enter PC IP manually |
| PC agent auto-start button disabled | Select a printer after connecting, or install a printer driver on the PC and reconnect |
| Relay upload rejected 413 | File exceeds `MAX_UPLOAD_BYTES` (default 25 MB) in `relay/wrangler.toml` |
| AdSense ads don't show on PWA | Replace `ca-pub-0000000000000000` / `0000000000` placeholders in `relay/public/index.html` with real IDs |
