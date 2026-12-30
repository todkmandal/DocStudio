# DocStudio relay (Phase 4)

Cloudflare Worker + Durable Object + R2 + KV + static PWA that lets a customer upload a PDF or
photo from a QR code and have it printed at the shop, even when the phone is not on the shop's
Wi-Fi. It is optional: LAN printing through the PC agent keeps working with no internet at all.

```
Customer phone (PWA)  ──QR /i/<shopId>?c=<code>──▶  Worker ──▶ ShopRoom (Durable Object) ──▶ R2 (PDF bytes)
                                                                  ▲
Shop PC agent  ── outbound HTTPS poll (agent token) ─────────────┘  claim → download → print → report
```

## Guarantees

| Requirement | How it is enforced |
| --- | --- |
| 24-hour deletion | 1) PDF bytes are deleted from R2 the moment a job reaches `done`, `failed`, `cancelled` (or when a customer cancels a queued job). 2) Each `ShopRoom` sets a Durable Object alarm for the earliest `expiresAt` and purges expired jobs on access and in `alarm()`. 3) A cron trigger (`*/10 * * * *`) sweeps every shop in KV plus orphaned R2 objects older than 24 h. 4) R2 lifecycle rule [`r2-lifecycle.json`](r2-lifecycle.json) expires anything still under `shops/` after 1 day as a backstop. |
| Zero duplicates | Every upload carries an `X-Idempotency-Key` (the PWA keeps one key per composed submission and rotates it only when the file/options change). Retrying the same key always returns the original job and receipt, even after it finished. Independently, an identical SHA-256 + identical options while the first job is still pending collapses into the same job. A deliberate reprint uses a new idempotency key. |
| No leaks between shops | One Durable Object per shop (`SHOPS.idFromName(shopId)`), a per-shop agent bearer token, a per-shop intake code and a per-job receipt token. Public responses never include R2 keys, tokens or idempotency keys. |
| Print exactly once per job | The agent must claim a job (`queued → printing`) before downloading the PDF. Claims hold a 120-second lease; if the agent disappears the job returns to `queued` and can be reclaimed. Status reports are idempotent (`done` twice is fine, `done` then `failed` is `409`). |
| Safe uploads | Raw body only, PDF magic checked at the edge and again in the room, optional `X-Sha256` verified, size capped (`MAX_UPLOAD_BYTES`, default 25 MB), queue capped (`MAX_JOBS_PER_SHOP`, default 500), copies clamped 1–99, paper restricted to A3/A4/A5/Letter/Legal/Custom, file names and titles sanitised. |
| Privacy | No accounts, no cookies; intake code lives in the QR link, status polling needs the receipt token, all API responses are `Cache-Control: no-store`. The PWA stores only the active receipt in `sessionStorage` and forgets it when the job finishes. |

## HTTP API

`<shopId>` is 8 random bytes as 16 hex chars, `<jobId>` is 24 hex chars.

### Admin (header `Authorization: Bearer <RELAY_ADMIN_TOKEN>`)

| Method | Path | Purpose |
| --- | --- | --- |
| `POST` | `/api/v1/shops` | Body `{"name": "Sharma Cyber Cafe"}`. Returns `shop` with `id`, `name`, `agentToken`, `intakeCode`, `intakeUrl`, `apiBase`. |
| `GET` | `/api/v1/shops/<shopId>` | Re-read shop credentials / intake URL. |

### Customer PWA (no admin token)

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/shops/<shopId>/intake?code=<intakeCode>` | Validates the QR code; returns shop name, upload limits, retention hours and paper list. `403` on bad code. |
| `POST` | `/api/v1/shops/<shopId>/jobs?code=<intakeCode>&title=&copies=&color=&duplex=&paper=&source=pwa` | Raw `application/pdf` body, headers `X-Idempotency-Key`, `X-File-Name` (URI-encoded), optional `X-Sha256`. `201` new job, `200` deduplicated job, both `{job, receiptToken, deduplicated}`. |
| `GET` | `/api/v1/shops/<shopId>/jobs/<jobId>?receipt=<receiptToken>` | Poll status: `{job, serverTime}`. `404` for wrong receipt or after expiry. |
| `POST` | `/api/v1/shops/<shopId>/jobs/<jobId>/cancel?receipt=<receiptToken>` | Cancels a `queued` job (`409` once printing). |

Job statuses: `queued`, `printing`, `done`, `failed`, `cancelled`. Public job fields: `id, shopId, title,
fileName, bytes, sha256, copies, color, duplex, paper, status, error, source, attempts, createdAt,
updatedAt, expiresAt`.

### Shop PC agent (header `Authorization: Bearer <agentToken>`)

| Method | Path | Purpose |
| --- | --- | --- |
| `GET` | `/api/v1/shops/<shopId>/agent/jobs` | Lists up to 20 queued jobs oldest-first, reclaiming jobs whose lease expired. `{jobs, serverTime, leaseSeconds}`. |
| `POST` | `/api/v1/shops/<shopId>/agent/jobs/<jobId>/claim` | Atomically moves `queued → printing` and starts the lease. `409` if another agent already holds it. |
| `GET` | `/api/v1/shops/<shopId>/agent/jobs/<jobId>/file` | Streams the PDF for a claimed job with `X-Content-Sha256` and `X-Job-Id`. `409` if not claimed, `404` when already deleted. |
| `POST` | `/api/v1/shops/<shopId>/agent/jobs/<jobId>/status` | Body `{"status":"done"\|"failed"\|"cancelled","error":"..."}`. Deletes R2 bytes immediately. |

### Service

- `GET /healthz` → `{service: "docstudio-relay", protocol: 1, status: "ok"}`
- `GET /api/v1/ping` → `{service, version, protocol, retentionHours, authRequired: false}`

## PWA

`public/` is served by Workers Static Assets through the `ASSETS` binding (`run_worker_first` keeps
`/api/*` and `/healthz` on the Worker).

- `index.html`, `styles.css` — mobile-first intake UI (light + dark).
- `app.js` — QR parsing, file selection, client-side photo → PDF conversion, upload with retry,
  live status polling, cancel, receipt restore from `sessionStorage`. Pure helpers are exported and
  unit-tested in Node.
- `pdf.js` — dependency-free single-page A4 PDF writer that embeds a JPEG at native resolution
  centered inside 10 mm margins (same offset as `buildImagePdf` tests); also exported for tests.
- `sw.js`, `manifest.webmanifest`, `icon.svg` — installable app shell; network-first for navigations,
  cache-first for static files, never caches `/api/*` or uploads.

## Deploy

### Automated (recommended, Windows PowerShell 5.1+)

```powershell
cd relay
npx wrangler@4 login
cd ..
.\scripts\setup-cloudflare.ps1 -ShopName "Sharma Cyber Cafe"
```

This creates the R2 bucket and `SHOPS_KV`, patches the KV id (and detected workers.dev URL) into
[`wrangler.toml`](wrangler.toml), sets `RELAY_ADMIN_TOKEN`, deploys, provisions the first shop and
saves the credentials to `relay/shop-credentials.json` (git-ignored). Re-running is safe.

### GitHub Actions continuous deploy

[`.github/workflows/deploy-relay.yml`](../.github/workflows/deploy-relay.yml) runs `npm test` and
then `wrangler deploy` on every push to `main` that touches `relay/` (and on manual dispatch) when
these repository secrets are configured:

| Secret / variable | Purpose |
| --- | --- |
| `CLOUDFLARE_API_TOKEN` | API token with Workers Scripts + Workers KV + R2 edit |
| `CLOUDFLARE_ACCOUNT_ID` | Cloudflare account id |
| `CLOUDFLARE_KV_NAMESPACE_ID` | Replaces the KV id placeholder in `wrangler.toml` |
| `RELAY_ADMIN_TOKEN` | Uploaded as the Worker secret before deploying |
| `RELAY_PUBLIC_URL` (variable) | Replaces `https://relay.example.com` in `[vars]` |

Without the Cloudflare secrets the deploy job is skipped with a notice, so tests still run.

### Manual steps

Requirements: a Cloudflare account and Node 20+.

```bash
cd relay
npx wrangler login
npx wrangler r2 bucket create docstudio-relay-files
npx wrangler kv namespace create SHOPS_KV
```

1. Put the KV namespace `id` from the last command into `wrangler.toml`.
2. Set `RELAY_PUBLIC_URL` in `wrangler.toml` to the public origin of the Worker (custom domain or
   `https://docstudio-relay.<subdomain>.workers.dev`). It is used to build the QR intake URL.
3. Store the admin secret (choose a long random value):
   ```bash
   npx wrangler secret put RELAY_ADMIN_TOKEN
   ```
4. Optional: tighten or relax `MAX_UPLOAD_BYTES` / add `MAX_JOBS_PER_SHOP` in `[vars]`.
5. Deploy:
   ```bash
   npx wrangler deploy
   ```
6. Apply the R2 lifecycle backstop (R2 → bucket `docstudio-relay-files` → Settings → Object lifecycle
   rules → add rule matching [`r2-lifecycle.json`](r2-lifecycle.json): prefix `shops/`, delete after
   1 day), or use the CLI if your Wrangler version supports it (`npx wrangler r2 bucket lifecycle --help`).
7. Provision a shop and print its QR code from the returned `intakeUrl`:
   ```bash
   curl -X POST https://relay.example.com/api/v1/shops \
     -H "Authorization: Bearer $RELAY_ADMIN_TOKEN" \
     -H "Content-Type: application/json" \
     -d '{"name":"Sharma Cyber Cafe"}'
   ```
8. In the Android app, open **Settings → Shop setup** → **Online** → paste `intakeUrl` → **Verify &
   save relay pairing**.

### App update manifest and ads

- The release workflow commits `public/app/version.json` (served at `/app/version.json`); the Android
  app checks it automatically alongside GitHub raw `relay/public/app/version.json`.
- PWA ads are native labelled AdSense blocks in `public/index.html`; replace
  `ca-pub-0000000000000000` (script `client`) and `data-ad-client` / `data-ad-slot="0000000000"`
  with your real AdSense values before going live. They sit in their own card and never cover the
  intake form or upload controls.

Local development: `npx wrangler dev` (R2/KV/Durable Objects run locally). Unit tests need no
dependencies or network: `npm test` (runs `node --test`) or `node --test test/` from `relay/`.

## Tests

`relay/test/` runs against in-memory fakes (`helpers.js` provides `FakeStorage`, `FakeBucket`,
`FakeKV`, `FakeNamespace` and a controllable clock) and covers:

- provisioning, intake validation, upload/dedupe/reprint, size/type/checksum validation, option
  clamping, receipt-protected status, cancellation rules, shop isolation, queue cap;
- agent auth, list/claim/download/status, lease expiry and reclaim, immediate R2 deletion, failure
  reporting;
- 24 h sweep (cron logic + Durable Object `alarm()`), R2 orphan cleanup, R2 failure handling;
- PWA helpers and the PDF writer (valid `%PDF-1.4` structure, xref offsets, A4 fit maths).

## Limits and notes

- Cloudflare KV list is eventually consistent; the 10-minute cron is the main sweep and R2 lifecycle
  is the backstop, so expiry never depends on KV being fresh.
- The Worker holds the upload body in memory up to `MAX_UPLOAD_BYTES` (default 25 MB, well below the
  Workers memory limit). PWA photos are downscaled to at most 2400 px before PDF conversion.
- PDF merge/split/reorder and Office conversion are out of scope for the relay (Office conversion is
  planned for the PC agent in Phase 5).
- The PC agent's relay client is documented in [`../agent/README.md`](../agent/README.md).
