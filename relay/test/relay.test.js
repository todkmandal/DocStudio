import { test } from "node:test";
import assert from "node:assert/strict";
import { readFile, readdir } from "node:fs/promises";
import { fileURLToPath } from "node:url";
import path from "node:path";

import worker, { runScheduledSweep } from "../src/worker.js";
import {
  MAX_JOBS_PER_SHOP,
  cleanFileName,
  cleanText,
  hasPdfMagic,
  parseJobOptions,
  sha256Hex,
} from "../src/protocol.js";
import {
  ADMIN_TOKEN,
  adminHeaders,
  agentClaim,
  agentDownload,
  agentHeaders,
  agentList,
  agentReport,
  callWorker,
  createShop,
  createTestEnv,
  jobStatus,
  samplePdf,
  uploadJob,
} from "./helpers.js";

const HERE = path.dirname(fileURLToPath(import.meta.url));

test("ping and health endpoints describe the relay", async () => {
  const { env } = createTestEnv();
  const ping = await callWorker(env, "/api/v1/ping");
  assert.equal(ping.status, 200);
  const body = await ping.json();
  assert.equal(body.service, "docstudio-relay");
  assert.equal(body.protocol, 1);
  assert.equal(body.retentionHours, 24);
  assert.equal(ping.headers.get("Cache-Control"), "no-store");

  const health = await callWorker(env, "/healthz");
  assert.equal(health.status, 200);
  assert.deepEqual(await health.json(), { service: "docstudio-relay", protocol: 1, status: "ok" });

  const unknown = await callWorker(env, "/api/v1/nope");
  assert.equal(unknown.status, 404);
});

test("admin provisioning validates token and creates a shop with secrets and QR URL", async () => {
  const { env, clock } = createTestEnv();
  const body = JSON.stringify({ name: "  Sharma   Cyber Cafe  " });

  const noAuth = await callWorker(env, "/api/v1/shops", { method: "POST", body });
  assert.equal(noAuth.status, 401);
  const wrongAuth = await callWorker(env, "/api/v1/shops", {
    method: "POST",
    headers: { Authorization: "Bearer nope" },
    body,
  });
  assert.equal(wrongAuth.status, 401);
  const unconfigured = await callWorker({ ...env, RELAY_ADMIN_TOKEN: "" }, "/api/v1/shops", {
    method: "POST",
    headers: adminHeaders(),
    body,
  });
  assert.equal(unconfigured.status, 503);

  const shop = await createShop(env, "  Sharma   Cyber Cafe  ");
  assert.match(shop.id, /^[a-f0-9]{16}$/);
  assert.equal(shop.name, "Sharma Cyber Cafe");
  assert.match(shop.agentToken, /^[a-f0-9]{48}$/);
  assert.match(shop.intakeCode, /^[A-Z2-9]{8}$/);
  assert.equal(shop.createdAt, clock.now());
  assert.equal(shop.intakeUrl, `https://relay.test/i/${shop.id}?c=${shop.intakeCode}`);
  assert.equal(shop.apiBase, `/api/v1/shops/${shop.id}`);

  const stored = await env.SHOPS_KV.get(`shop:${shop.id}`);
  assert.equal(JSON.parse(stored).name, "Sharma Cyber Cafe");

  const fetched = await callWorker(env, `/api/v1/shops/${shop.id}`, { headers: adminHeaders() });
  assert.equal(fetched.status, 200);
  assert.equal((await fetched.json()).shop.agentToken, shop.agentToken);

  const fetchedNoAuth = await callWorker(env, `/api/v1/shops/${shop.id}`);
  assert.equal(fetchedNoAuth.status, 401);

  assert.equal((await callWorker(env, "/api/v1/shops/abcd1234ef56", { headers: adminHeaders() })).status, 404);
  assert.equal((await callWorker(env, "/api/v1/shops/not-a-shop", { headers: adminHeaders() })).status, 404);

  // Second shop gets unique secrets.
  const other = await createShop(env, "Other Shop");
  assert.notEqual(other.id, shop.id);
  assert.notEqual(other.agentToken, shop.agentToken);
  assert.notEqual(other.intakeCode, shop.intakeCode);
});

test("intake validation checks the shop code case-insensitively and returns limits", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);

  const good = await callWorker(
    env,
    `/api/v1/shops/${shop.id}/intake?code=${shop.intakeCode.toLowerCase()}`,
  );
  assert.equal(good.status, 200);
  const body = await good.json();
  assert.equal(body.shop.id, shop.id);
  assert.equal(body.shop.name, shop.name);
  assert.deepEqual(body.limits, {
    maxBytes: 262144,
    formats: ["application/pdf"],
    retentionHours: 24,
  });
  assert.ok(body.papers.includes("A4"));
  assert.ok(body.papers.includes("Letter"));

  const bad = await callWorker(env, `/api/v1/shops/${shop.id}/intake?code=WRONG123`);
  assert.equal(bad.status, 403);
  const missing = await callWorker(env, `/api/v1/shops/${shop.id}/intake`);
  assert.equal(missing.status, 403);

  // The intake response never leaks the agent token.
  const text = JSON.stringify(body);
  assert.ok(!text.includes(shop.agentToken));
});

test("uploading a PDF creates a queued job, stores bytes in R2 and deduplicates retries", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const pdf = samplePdf("first");
  const sha = await sha256Hex(pdf);

  const { response, data } = await uploadJob(env, shop, pdf, {
    title: "Passport copy",
    copies: 2,
    color: false,
    duplex: true,
    paper: "Letter",
    filename: "my passport.pdf",
    idemKey: "upload-1",
    sha256: sha,
  });
  assert.equal(response.status, 201);
  assert.equal(data.deduplicated, false);
  assert.match(data.receiptToken, /^[a-f0-9]{32}$/);
  const job = data.job;
  assert.match(job.id, /^[a-f0-9]{24}$/);
  assert.equal(job.shopId, shop.id);
  assert.equal(job.title, "Passport copy");
  assert.equal(job.fileName, "my passport.pdf");
  assert.equal(job.status, "queued");
  assert.equal(job.copies, 2);
  assert.equal(job.color, false);
  assert.equal(job.duplex, true);
  assert.equal(job.paper, "Letter");
  assert.equal(job.bytes, pdf.byteLength);
  assert.equal(job.sha256, sha);
  assert.equal(job.attempts, 0);
  assert.equal(job.source, "pwa");
  assert.equal(job.createdAt, clock.now());
  assert.equal(job.updatedAt, clock.now());
  assert.equal(job.expiresAt, clock.now() + 24 * 60 * 60 * 1000);
  assert.equal(job.error, "");
  assert.equal(job.receiptToken, undefined);
  assert.equal(job.r2Key, undefined);
  assert.equal(job.idemKey, undefined);

  // Bytes are stored once under shops/<shop>/jobs/<job>.pdf
  assert.equal(env.FILES.objects.size, 1);
  const stored = env.FILES.objects.get(`shops/${shop.id}/jobs/${job.id}.pdf`);
  assert.ok(stored);
  assert.deepEqual([...stored.bytes], [...pdf]);
  assert.equal(stored.httpMetadata.contentType, "application/pdf");

  // Retry with the same idempotency key returns the same job and does not re-upload.
  const retry = await uploadJob(env, shop, pdf, {
    title: "Passport copy",
    copies: 2,
    color: false,
    duplex: true,
    paper: "Letter",
    filename: "my passport.pdf",
    idemKey: "upload-1",
  });
  assert.equal(retry.response.status, 200);
  assert.equal(retry.data.deduplicated, true);
  assert.equal(retry.data.reason, "idempotency");
  assert.equal(retry.data.job.id, job.id);
  assert.equal(retry.data.receiptToken, data.receiptToken);
  assert.equal(env.FILES.objects.size, 1);

  // A different idempotency key with identical bytes + identical options while pending
  // collapses into the same job (zero duplicates).
  const duplicate = await uploadJob(env, shop, pdf, {
    title: "Passport copy",
    copies: 2,
    color: false,
    duplex: true,
    paper: "Letter",
    filename: "other-name.pdf",
    idemKey: "upload-2",
  });
  assert.equal(duplicate.response.status, 200);
  assert.equal(duplicate.data.deduplicated, true);
  assert.equal(duplicate.data.reason, "duplicate-pending");
  assert.equal(duplicate.data.job.id, job.id);
  assert.equal(env.FILES.objects.size, 1);

  // Same bytes but different options is a genuinely different job.
  const differentOptions = await uploadJob(env, shop, pdf, {
    title: "Passport copy",
    copies: 1,
    color: false,
    duplex: true,
    paper: "Letter",
    idemKey: "upload-3",
  });
  assert.equal(differentOptions.response.status, 201);
  assert.notEqual(differentOptions.data.job.id, job.id);
  assert.equal(env.FILES.objects.size, 2);

  // Uploads without an idempotency key are accepted and still dedupe while pending.
  const noKey = await uploadJob(env, shop, samplePdf("no-key"), { idemKey: null, title: "No key" });
  assert.equal(noKey.response.status, 201);
  assert.equal(noKey.data.deduplicated, false);
});

test("uploads without idempotency key still dedupe identical pending files", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const pdf = samplePdf("same-bytes");
  const a = await uploadJob(env, shop, pdf, { idemKey: null, title: "Aadhaar" });
  assert.equal(a.response.status, 201);
  const b = await uploadJob(env, shop, pdf, { idemKey: null, title: "Aadhaar" });
  assert.equal(b.response.status, 200);
  assert.equal(b.data.deduplicated, true);
  assert.equal(b.data.job.id, a.data.job.id);
});

test("upload validation rejects bad codes, non-PDFs, oversized files and bad checksums", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const pdf = samplePdf("validate");

  const wrongCode = await uploadJob(env, shop, pdf, { code: "BADCODE1" });
  assert.equal(wrongCode.response.status, 403);

  const missingCode = await callWorker(env, `/api/v1/shops/${shop.id}/jobs`, {
    method: "POST",
    headers: { "Content-Type": "application/pdf", "X-File-Name": "x.pdf" },
    body: pdf,
  });
  assert.equal(missingCode.status, 403);

  const notPdf = new TextEncoder().encode("this is not a pdf");
  const nonPdf = await uploadJob(env, shop, notPdf);
  assert.equal(nonPdf.response.status, 400);
  assert.equal(nonPdf.data.error, "file is not a PDF document");

  const empty = await uploadJob(env, shop, new Uint8Array(0));
  assert.equal(empty.response.status, 400);
  assert.equal(empty.data.error, "missing request body");

  // Pad past MAX_UPLOAD_BYTES (262144 in tests).
  const big = new Uint8Array(262145);
  big.set(pdf, 0);
  const oversized = await uploadJob(env, shop, big);
  assert.equal(oversized.response.status, 413);

  const badChecksum = await uploadJob(env, shop, pdf, { sha256: "0".repeat(64) });
  assert.equal(badChecksum.response.status, 400);
  assert.equal(badChecksum.data.error, "uploaded file does not match its checksum");

  assert.equal(env.FILES.objects.size, 0);
  const status = await callWorker(env, `/api/v1/shops/${shop.id}/intake?code=${shop.intakeCode}`);
  assert.equal(status.status, 200);
});

test("print options are clamped and sanitised, file names are cleaned", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const pdf = samplePdf("options");

  const low = await uploadJob(env, shop, pdf, { copies: 0, paper: "b5", title: "  Line\nbreak\u0000 ", filename: "..\\..\\evil\u0007<>name" });
  assert.equal(low.response.status, 201);
  assert.equal(low.data.job.copies, 1);
  assert.equal(low.data.job.paper, "A4");
  assert.equal(low.data.job.title, "Line break");
  assert.equal(low.data.job.fileName, "evil___name.pdf");

  const high = await uploadJob(env, shop, samplePdf("options-2"), { copies: 5000, paper: "legal", color: "false", duplex: "true", title: "x".repeat(300) });
  assert.equal(high.response.status, 201);
  assert.equal(high.data.job.copies, 99);
  assert.equal(high.data.job.paper, "Legal");
  assert.equal(high.data.job.color, false);
  assert.equal(high.data.job.duplex, true);
  assert.equal(high.data.job.title.length, 120);

  assert.equal(cleanFileName("C:\\Users\\me\\report.PDF"), "report.PDF");
  assert.equal(cleanFileName(""), "document.pdf");
  assert.equal(cleanFileName("../../"), "document.pdf");
  assert.equal(cleanFileName("photo.jpeg"), "photo.jpeg.pdf");
  assert.equal(cleanFileName(encodeURIComponent("résumé 2026.pdf")), "résumé 2026.pdf");
  assert.equal(cleanText("  a\u0001b\t c  ", 10), "a b c");
  assert.equal(cleanText("", 10, "fallback"), "fallback");
  assert.equal(hasPdfMagic(new TextEncoder().encode("%PDF-1.7")), true);
  assert.equal(hasPdfMagic(new TextEncoder().encode("%PD")), false);
  const parsed = parseJobOptions(new URLSearchParams("copies=abc&color=maybe&duplex=YES"));
  assert.deepEqual(parsed, { title: "Document", copies: 1, color: true, duplex: true, paper: "A4" });
});

test("public job status needs the receipt token and never exposes internals", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const { data } = await uploadJob(env, shop, samplePdf("receipt"), { idemKey: "receipt-key" });
  const jobId = data.job.id;

  assert.equal((await callWorker(env, `/api/v1/shops/${shop.id}/jobs/${jobId}`)).status, 404);
  assert.equal((await callWorker(env, `/api/v1/shops/${shop.id}/jobs/${jobId}?receipt=deadbeef`)).status, 404);

  const ok = await jobStatus(env, shop, jobId, data.receiptToken);
  assert.equal(ok.status, 200);
  const body = await ok.json();
  assert.equal(body.job.id, jobId);
  assert.equal(body.job.status, "queued");
  const serialized = JSON.stringify(body);
  assert.ok(!serialized.includes(data.receiptToken));
  assert.ok(!serialized.includes(shop.agentToken));
  assert.ok(!serialized.includes("r2Key"));
  assert.ok(!serialized.includes("idemKey"));
  assert.equal(body.serverTime, body.job.createdAt);

  // A receipt for job A cannot read job B.
  const second = await uploadJob(env, shop, samplePdf("receipt-2"), { idemKey: "receipt-key-2" });
  assert.equal((await jobStatus(env, shop, second.data.job.id, data.receiptToken)).status, 404);
});

test("agent auth, claim, download, status reporting and idempotent retries", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const pdf = samplePdf("agent-flow");
  const sha = await sha256Hex(pdf);
  const { data } = await uploadJob(env, shop, pdf, {
    title: "PAN card",
    copies: 2,
    color: true,
    paper: "A4",
    filename: "pan.pdf",
    idemKey: "agent-flow-key",
  });
  const jobId = data.job.id;

  // Auth is required on every agent route.
  assert.equal((await callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs`)).status, 401);
  assert.equal(
    (await callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs`, { headers: { Authorization: "Bearer wrong" } })).status,
    401,
  );
  assert.equal(
    (await callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs/${jobId}/file`, { headers: { Authorization: "Bearer wrong" } })).status,
    401,
  );

  // Listing shows queued jobs.
  const listed = await agentList(env, shop);
  assert.equal(listed.status, 200);
  const listBody = await listed.json();
  assert.equal(listBody.jobs.length, 1);
  assert.equal(listBody.jobs[0].id, jobId);
  assert.equal(listBody.leaseSeconds, 120);
  assert.equal(listBody.serverTime, clock.now());

  // The PDF cannot be downloaded before the job is claimed.
  assert.equal((await agentDownload(env, shop, jobId)).status, 409);

  // Claim moves the job to printing and starts a 2-minute lease.
  const claim = await agentClaim(env, shop, jobId);
  assert.equal(claim.status, 200);
  const claimed = (await claim.json()).job;
  assert.equal(claimed.status, "printing");
  assert.equal(claimed.attempts, 1);

  const claimAgain = await agentClaim(env, shop, jobId);
  assert.equal(claimAgain.status, 409);
  assert.equal((await claimAgain.json()).error, "job is already being printed");

  // Agent download streams the exact bytes with integrity headers.
  const file = await agentDownload(env, shop, jobId);
  assert.equal(file.status, 200);
  assert.equal(file.headers.get("Content-Type"), "application/pdf");
  assert.equal(file.headers.get("X-Content-Sha256"), sha);
  assert.equal(file.headers.get("X-Job-Id"), jobId);
  assert.deepEqual(new Uint8Array(await file.arrayBuffer()), pdf);

  // Status reports must be done/failed/cancelled.
  const badStatus = await agentReport(env, shop, jobId, "printing");
  assert.equal(badStatus.status, 400);
  assert.equal(
    (await callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs/${jobId}/status`, {
      method: "POST",
      headers: agentHeaders(shop, { "Content-Type": "application/json" }),
      body: "not json",
    })).status,
    400,
  );

  // Claiming/reporting an unknown job is 404.
  assert.equal((await agentClaim(env, shop, "missing-job")).status, 404);
  assert.equal((await agentReport(env, shop, "missing-job", "done")).status, 404);

  // Report done: bytes are removed from R2 immediately, status is public.
  const done = await agentReport(env, shop, jobId, "done");
  assert.equal(done.status, 200);
  assert.equal((await done.json()).job.status, "done");
  assert.equal(env.FILES.objects.size, 0);

  // Idempotent retries and conflicting terminal transitions.
  const doneAgain = await agentReport(env, shop, jobId, "done");
  assert.equal(doneAgain.status, 200);
  assert.equal((await doneAgain.json()).job.status, "done");
  const conflict = await agentReport(env, shop, jobId, "failed", "late failure");
  assert.equal(conflict.status, 409);
  assert.equal((await conflict.json()).error, "job is already done");
  assert.equal((await agentClaim(env, shop, jobId)).status, 409);
  const fileAfterDone = await agentDownload(env, shop, jobId);
  assert.ok([404, 409].includes(fileAfterDone.status));

  // Public status now shows done.
  const publicDone = await jobStatus(env, shop, jobId, data.receiptToken);
  assert.equal((await publicDone.json()).job.status, "done");

  // Retrying the upload with the same idempotency key after printing returns the
  // original done job and does NOT print again.
  const retry = await uploadJob(env, shop, pdf, {
    title: "PAN card",
    copies: 2,
    color: true,
    paper: "A4",
    filename: "pan.pdf",
    idemKey: "agent-flow-key",
  });
  assert.equal(retry.response.status, 200);
  assert.equal(retry.data.deduplicated, true);
  assert.equal(retry.data.job.id, jobId);
  assert.equal(retry.data.job.status, "done");
  assert.equal(env.FILES.objects.size, 0);

  // A fresh idempotency key is an intentional reprint and creates a new job.
  const reprint = await uploadJob(env, shop, pdf, {
    title: "PAN card",
    copies: 2,
    color: true,
    paper: "A4",
    filename: "pan.pdf",
    idemKey: "agent-flow-key-reprint",
  });
  assert.equal(reprint.response.status, 201);
  assert.notEqual(reprint.data.job.id, jobId);
  assert.equal(reprint.data.job.status, "queued");
  assert.equal(env.FILES.objects.size, 1);
});

test("failed jobs report their error, delete bytes and become visible to the customer", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const { data } = await uploadJob(env, shop, samplePdf("fail"), { idemKey: "fail-key" });
  const jobId = data.job.id;
  await agentClaim(env, shop, jobId);
  const failed = await agentReport(env, shop, jobId, "failed", "  Printer   offline\u0000  ");
  assert.equal(failed.status, 200);
  const job = (await failed.json()).job;
  assert.equal(job.status, "failed");
  assert.equal(job.error, "Printer offline");
  assert.equal(env.FILES.objects.size, 0);
  const status = await jobStatus(env, shop, jobId, data.receiptToken);
  assert.equal((await status.json()).job.status, "failed");

  // A failed job does not block a fresh upload of the same document.
  const retry = await uploadJob(env, shop, samplePdf("fail"), { idemKey: "fail-key-2" });
  assert.equal(retry.response.status, 201);
});

test("expired leases are requeued and can be reclaimed by the agent", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const { data } = await uploadJob(env, shop, samplePdf("lease"), { idemKey: "lease-key" });
  const jobId = data.job.id;

  assert.equal((await agentClaim(env, shop, jobId)).status, 200);

  clock.advance(60_000);
  assert.equal((await agentClaim(env, shop, jobId)).status, 409);

  clock.advance(61_000); // 121 s total > 120 s lease
  const listed = await (await agentList(env, shop)).json();
  assert.equal(listed.jobs.length, 1);
  assert.equal(listed.jobs[0].id, jobId);
  assert.equal(listed.jobs[0].status, "queued");
  assert.equal(listed.jobs[0].attempts, 1);

  const reclaim = await agentClaim(env, shop, jobId);
  assert.equal(reclaim.status, 200);
  assert.equal((await reclaim.json()).job.attempts, 2);
  assert.equal((await agentDownload(env, shop, jobId)).status, 200);
  assert.equal((await agentReport(env, shop, jobId, "done")).status, 200);
});

test("customers can cancel queued jobs but not printing jobs", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const queued = await uploadJob(env, shop, samplePdf("cancel-1"), { idemKey: "cancel-1" });
  const jobId = queued.data.job.id;

  const cancel = await callWorker(
    env,
    `/api/v1/shops/${shop.id}/jobs/${jobId}/cancel?receipt=${queued.data.receiptToken}`,
    { method: "POST" },
  );
  assert.equal(cancel.status, 200);
  assert.equal((await cancel.json()).job.status, "cancelled");
  assert.equal(env.FILES.objects.size, 0);

  // Idempotent cancel.
  const again = await callWorker(
    env,
    `/api/v1/shops/${shop.id}/jobs/${jobId}/cancel?receipt=${queued.data.receiptToken}`,
    { method: "POST" },
  );
  assert.equal(again.status, 200);
  assert.equal((await again.json()).job.status, "cancelled");

  // Wrong receipt.
  assert.equal(
    (await callWorker(env, `/api/v1/shops/${shop.id}/jobs/${jobId}/cancel?receipt=bad`, { method: "POST" })).status,
    404,
  );

  // Printing jobs cannot be cancelled.
  const printing = await uploadJob(env, shop, samplePdf("cancel-2"), { idemKey: "cancel-2" });
  await agentClaim(env, shop, printing.data.job.id);
  const late = await callWorker(
    env,
    `/api/v1/shops/${shop.id}/jobs/${printing.data.job.id}/cancel?receipt=${printing.data.receiptToken}`,
    { method: "POST" },
  );
  assert.equal(late.status, 409);
  assert.match((await late.json()).error, /already printing/i);

  // The agent queue lists queued jobs only: neither the cancelled job nor the
  // job that is already printing is offered again.
  const listed = await (await agentList(env, shop)).json();
  assert.deepEqual(listed.jobs, []);

  // Retrying the cancelled submission with its idempotency key returns the
  // cancelled job instead of silently reprinting; a new submission is accepted.
  const retryCancelled = await uploadJob(env, shop, samplePdf("cancel-1"), { idemKey: "cancel-1" });
  assert.equal(retryCancelled.response.status, 200);
  assert.equal(retryCancelled.data.deduplicated, true);
  assert.equal(retryCancelled.data.job.id, jobId);
  assert.equal(retryCancelled.data.job.status, "cancelled");
  const fresh = await uploadJob(env, shop, samplePdf("cancel-3"), { idemKey: "cancel-3" });
  assert.equal(fresh.response.status, 201);
});

test("shops are isolated: tokens, intake codes and jobs do not leak across shops", async () => {
  const { env } = createTestEnv();
  const a = await createShop(env, "Shop A");
  const b = await createShop(env, "Shop B");
  const pdf = samplePdf("isolation");

  const crossCode = await uploadJob(env, a, pdf, { code: b.intakeCode, idemKey: "iso-1" });
  assert.equal(crossCode.response.status, 403);

  const upload = await uploadJob(env, a, pdf, { idemKey: "iso-1" });
  assert.equal(upload.response.status, 201);
  const jobId = upload.data.job.id;

  // B's agent token cannot touch A's queue.
  assert.equal((await agentList(env, { ...b, id: a.id })).status, 401);
  assert.equal((await agentClaim(env, { ...b, id: a.id }, jobId)).status, 401);
  assert.equal((await agentList(env, b)).status, 200);
  assert.equal((await (await agentList(env, b)).json()).jobs.length, 0);

  // Same idempotency key in a different shop is independent.
  const uploadB = await uploadJob(env, b, pdf, { idemKey: "iso-1" });
  assert.equal(uploadB.response.status, 201);
  assert.notEqual(uploadB.data.job.id, jobId);
});

test("the queue cap returns 429 once a shop has too many jobs", async () => {
  const { env } = createTestEnv({ env: { MAX_JOBS_PER_SHOP: "2" } });
  const shop = await createShop(env);
  assert.equal((await uploadJob(env, shop, samplePdf("cap-1"), { idemKey: "cap-1" })).response.status, 201);
  assert.equal((await uploadJob(env, shop, samplePdf("cap-2"), { idemKey: "cap-2" })).response.status, 201);
  const third = await uploadJob(env, shop, samplePdf("cap-3"), { idemKey: "cap-3" });
  assert.equal(third.response.status, 429);
  assert.match(third.data.error, /queue is full/i);
  assert.equal(env.FILES.objects.size, 2);
  assert.ok(MAX_JOBS_PER_SHOP >= 100);
});

test("scheduled sweep purges jobs and orphaned R2 objects after 24 hours", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const first = await uploadJob(env, shop, samplePdf("retain-1"), { idemKey: "retain-1" });
  const second = await uploadJob(env, shop, samplePdf("retain-2"), { idemKey: "retain-2" });
  // Orphan object not referenced by any job.
  await env.FILES.put("shops/orphan/old.pdf", new TextEncoder().encode("%PDF-1.4 old"));
  assert.equal(env.FILES.objects.size, 3);

  clock.advance(23 * 60 * 60 * 1000);
  let sweep = await runScheduledSweep(env, clock.now());
  assert.equal(sweep.shops, 1);
  assert.equal(sweep.purged, 0);
  assert.equal(sweep.orphans, 0);
  assert.equal(env.FILES.objects.size, 3);
  assert.equal((await jobStatus(env, shop, first.data.job.id, first.data.receiptToken)).status, 200);

  clock.advance(60 * 60 * 1000 + 1); // just past 24h
  sweep = await runScheduledSweep(env, clock.now());
  assert.equal(sweep.shops, 1);
  assert.equal(sweep.purged, 2);
  assert.equal(sweep.orphans, 1);
  assert.equal(sweep.errors, 0);
  assert.equal(env.FILES.objects.size, 0);

  for (const upload of [first, second]) {
    assert.equal((await jobStatus(env, shop, upload.data.job.id, upload.data.receiptToken)).status, 404);
    assert.equal((await agentClaim(env, shop, upload.data.job.id)).status, 404);
  }
  assert.equal((await (await agentList(env, shop)).json()).jobs.length, 0);

  // The idempotency key is forgotten after expiry, so the same key can be used again.
  const reused = await uploadJob(env, shop, samplePdf("retain-3"), { idemKey: "retain-1" });
  assert.equal(reused.response.status, 201);
  assert.equal(reused.data.deduplicated, false);

  // Durable Object alarm() also sweeps and clears the alarm when empty.
  const room = env.SHOPS.roomFor(shop.id);
  const alarmTime = await room.storage.getAlarm();
  assert.ok(alarmTime >= clock.now());
  clock.advance(24 * 60 * 60 * 1000 + 1);
  const result = await room.alarm();
  assert.equal(result.purged, 1);
  assert.equal(await room.storage.getAlarm(), null);
  assert.equal(env.FILES.objects.size, 0);
});

test("R2 failures surface as clean errors and leave no partial job", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  env.FILES.failPut = true;
  const failed = await uploadJob(env, shop, samplePdf("r2-fail"), { idemKey: "r2-fail" });
  assert.equal(failed.response.status, 503);
  assert.match(failed.data.error, /Could not store the PDF/);
  env.FILES.failPut = false;
  const listed = await (await agentList(env, shop)).json();
  assert.equal(listed.jobs.length, 0);
  assert.equal((await (await callWorker(env, `/api/v1/shops/${shop.id}/intake?code=${shop.intakeCode}`)).json()).limits.maxBytes, 262144);
});

test("default retention and upload limit constants are production-sized", async () => {
  const { env } = createTestEnv({ env: { MAX_UPLOAD_BYTES: "" } });
  const shop = await createShop(env);
  const intake = await (await callWorker(env, `/api/v1/shops/${shop.id}/intake?code=${shop.intakeCode}`)).json();
  assert.equal(intake.limits.maxBytes, 25 * 1024 * 1024);
  assert.equal(intake.limits.retentionHours, 24);
});

test("PWA shell routes are served through ASSETS when bound", async () => {
  const publicDir = path.resolve(HERE, "..", "public");
  const files = await readdir(publicDir);
  for (const required of ["index.html", "app.js", "pdf.js", "styles.css", "sw.js", "manifest.webmanifest", "icon.svg"]) {
    assert.ok(files.includes(required), `missing public/${required}`);
  }
  const manifest = JSON.parse(await readFile(path.join(publicDir, "manifest.webmanifest"), "utf8"));
  assert.equal(manifest.display, "standalone");
  assert.ok(manifest.icons.length >= 1);

  const { env } = createTestEnv({
    env: {
      ASSETS: {
        fetch: async (request) => new Response(`asset:${new URL(request.url).pathname}`, { status: 200 }),
      },
    },
  });
  const page = await worker.fetch(new Request("https://relay.test/i/abc"), env, {});
  assert.equal(await page.text(), "asset:/i/abc");
});
