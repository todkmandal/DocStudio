# DocStudio release checklist

Most of this is automated by `.github/workflows/release.yml` (tag `v*` or manual dispatch) and
`.github/workflows/deploy-relay.yml` (push to `main` touching `relay/`). See `SETUP.md` for the
one-time setup and `RELEASE.md` for manual verification.

## App (Android)
- [ ] Confirm `applicationId` (`com.docstudio.app`), app name (`DocStudio`), icon, and version
      (`docstudio.versionCode` / `docstudio.versionName`, workflow derives them from the tag/run).
- [ ] Run: `.\gradlew.bat :app:assembleDebug :app:assembleRelease testDebugUnitTest test` (remove `--offline` if deps missing).
- [ ] Verify first-launch setup wizard (SHOP → CONNECTION → AGENT → DEFAULTS) and "Later" skip.
- [ ] Verify Offline mode (Received files hidden, PC agent first) and Online mode (relay pairing,
      Received files shown, relay first in Print preview), plus switching mode in Settings.
- [ ] Verify print defaults propagate to new agent/relay/IPP jobs and received-PDF printing.
- [ ] Verify release APK opens, editor, export, print, relay, and Office-convert flows.
- [ ] Optional signing: set `ANDROID_KEYSTORE_BASE64`, `ANDROID_KEYSTORE_PASSWORD`,
      `ANDROID_KEY_ALIAS`, `ANDROID_KEY_PASSWORD` secrets for the workflow (or `keystore.properties`
      locally); otherwise the release APK is debug-signed for direct sideload. Use Play App Signing
      before Play upload.
- [ ] Review permissions: camera, storage/media, network; keep least-privilege.
- [ ] Privacy/Data safety: relay uploads are user-initiated; agent token stays on LAN; no analytics by default.

## PC Agent
- [ ] Release workflow builds `docstudio-agent-windows-amd64.exe` and `docstudio-agent-linux-amd64`
      (locally: `agent/dist/`).
- [ ] Verify `/api/v1/ping`, `/printers`, `/jobs`, `/convert`, `/api/v1/inbox*`,
      `/api/v1/printers/default`, `/api/v1/software*` on Windows + Linux.
- [ ] Verify `docstudio-agent --install` writes auto-start and saves the default printer.
- [ ] Confirm LibreOffice/soffice install path notes for Office conversion.

## Relay (Cloudflare)
- [ ] Run `.\scripts\setup-cloudflare.ps1 -ShopName "<shop>"` once (R2, KV id, `RELAY_ADMIN_TOKEN`,
      deploy, `RELAY_PUBLIC_URL`, first shop credentials).
- [ ] Apply R2 lifecycle rule from `relay/r2-lifecycle.json` (prefix `shops/`, 1 day) — dashboard step.
- [ ] Add GitHub secrets `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`,
      `CLOUDFLARE_KV_NAMESPACE_ID`, `RELAY_ADMIN_TOKEN` and variable `RELAY_PUBLIC_URL`.
- [ ] Verify QR intake + status + cancel, and agent outbound polling/printing.
- [ ] Replace AdSense placeholders (`ca-pub-0000000000000000`, `0000000000`) in
      `relay/public/index.html` with real publisher/slot IDs (or remove the ad block if not approved).
- [ ] Run `cd relay && npm test`.

## Release + update manifest
- [ ] Push `main`, then create a tag: `git tag v0.3.0 && git push origin v0.3.0` (or run the
      **Release** workflow with a version + notes input).
- [ ] Confirm the GitHub Release has the APK, both agent binaries and `version.json`.
- [ ] Confirm `relay/public/app/version.json` on `main` and the relay's `/app/version.json` report
      the new `versionCode`; Settings in an older APK shows the update banner/dialog automatically.
- [ ] Never commit tokens, account ids, keystores or `relay/shop-credentials.json`.

## Smoke tests
- [ ] Photo -> edit -> PDF export (300 DPI) -> system print.
- [ ] LAN agent print.
- [ ] Relay QR upload + status + cancel.
- [ ] Office file -> agent convert -> PDF save/share.
- [ ] Direct IPP print to Wi-Fi printer.
