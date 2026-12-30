import { test } from "node:test";
import assert from "node:assert/strict";

import { sha256Hex } from "../src/protocol.js";
import { runScheduledSweep } from "../src/worker.js";
import {
  agentHeaders,
  callWorker,
  createShop,
  createTestEnv,
  samplePdf,
} from "./helpers.js";

function sampleJpeg(tag = "photo") {
  const body = new TextEncoder().encode(`\n fake jpeg payload ${tag} ${Math.random()}`);
  const out = new Uint8Array(3 + body.byteLength);
  out.set([0xff, 0xd8, 0xff], 0);
  out.set(body, 3);
  return out;
}

function samplePng(tag = "photo") {
  const body = new TextEncoder().encode(`\n fake png payload ${tag} ${Math.random()}`);
  const out = new Uint8Array(8 + body.byteLength);
  out.set([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a], 0);
  out.set(body, 8);
  return out;
}

let idemCounter = 0;

async function uploadInbox(env, shop, bytes, options = {}) {
  const params = new URLSearchParams();
  params.set("code", options.code ?? shop.intakeCode);
  params.set("title", options.title ?? "Customer photo");
  params.set("source", options.source ?? "pwa");
  const headers = {};
  if (options.contentType !== null) headers["Content-Type"] = options.contentType ?? "application/octet-stream";
  headers["X-File-Name"] = encodeURIComponent(options.filename ?? "photo.jpg");
  const idemKey = options.idemKey === undefined ? `inbox-${++idemCounter}` : options.idemKey;
  if (idemKey !== null) headers["X-Idempotency-Key"] = idemKey;
  if (options.sha256) headers["X-Sha256"] = options.sha256;
  const response = await callWorker(env, `/api/v1/shops/${shop.id}/inbox?${params.toString()}`, {
    method: "POST",
    headers,
    body: bytes,
  });
  const data = await response.json().catch(() => ({}));
  return { response, data };
}

async function listInbox(env, shop) {
  return callWorker(env, `/api/v1/shops/${shop.id}/inbox`, { headers: agentHeaders(shop) });
}

test("intake config advertises the Received files inbox without changing legacy limits", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const response = await callWorker(env, `/api/v1/shops/${shop.id}/intake?code=${shop.intakeCode}`);
  assert.equal(response.status, 200);
  const body = await response.json();
  assert.deepEqual(body.limits.formats, ["application/pdf"]);
  assert.equal(body.inbox.maxBytes, 262144);
  assert.deepEqual(body.inbox.formats, ["application/pdf", "image/jpeg", "image/png", "image/webp"]);
  assert.ok(body.inbox.maxItems > 0);
});

test("photo upload lands in Received files with original bytes and dedupes retries", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const jpeg = sampleJpeg("first");
  const sha = await sha256Hex(jpeg);

  const { response, data } = await uploadInbox(env, shop, jpeg, {
    title: "Aadhaar photo",
    filename: "my photo.JPG",
    sha256: sha,
    idemKey: "inbox-1",
  });
  assert.equal(response.status, 201);
  assert.equal(data.deduplicated, false);
  const item = data.item;
  assert.match(item.id, /^[a-f0-9]{24}$/);
  assert.equal(item.shopId, shop.id);
  assert.equal(item.title, "Aadhaar photo");
  assert.equal(item.fileName, "my photo.jpg");
  assert.equal(item.contentType, "image/jpeg");
  assert.equal(item.kind, "image");
  assert.equal(item.bytes, jpeg.byteLength);
  assert.equal(item.sha256, sha);
  assert.equal(item.source, "pwa");
  assert.equal(item.createdAt, clock.now());
  assert.equal(item.expiresAt, clock.now() + 24 * 60 * 60 * 1000);
  assert.equal(item.r2Key, undefined);
  assert.equal(item.idemKey, undefined);

  assert.equal(env.FILES.objects.size, 1);
  const stored = env.FILES.objects.get(`shops/${shop.id}/inbox/${item.id}.jpg`);
  assert.ok(stored);
  assert.deepEqual([...stored.bytes], [...jpeg]);
  assert.equal(stored.httpMetadata.contentType, "image/jpeg");

  // Same idempotency key returns the same item, even with different bytes.
  const retry = await uploadInbox(env, shop, jpeg, { idemKey: "inbox-1", filename: "my photo.JPG" });
  assert.equal(retry.response.status, 200);
  assert.equal(retry.data.deduplicated, true);
  assert.equal(retry.data.reason, "idempotency");
  assert.equal(retry.data.item.id, item.id);
  assert.equal(env.FILES.objects.size, 1);

  // Identical bytes with a fresh key collapse into the existing item.
  const duplicate = await uploadInbox(env, shop, jpeg, { idemKey: null, filename: "again.jpg" });
  assert.equal(duplicate.response.status, 200);
  assert.equal(duplicate.data.deduplicated, true);
  assert.equal(duplicate.data.reason, "duplicate");
  assert.equal(duplicate.data.item.id, item.id);
  assert.equal(env.FILES.objects.size, 1);
});

test("inbox accepts PNG and PDF and rejects bad codes, unsupported files and bad checksums", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);

  const png = await uploadInbox(env, shop, samplePng("id"), { filename: "scan.bin" });
  assert.equal(png.response.status, 201);
  assert.equal(png.data.item.contentType, "image/png");
  assert.equal(png.data.item.fileName, "scan.png");

  const pdf = samplePdf("inbox-doc");
  const pdfUpload = await uploadInbox(env, shop, pdf, { filename: "form.pdf", title: "Form", source: "mobile" });
  assert.equal(pdfUpload.response.status, 201);
  assert.equal(pdfUpload.data.item.contentType, "application/pdf");
  assert.equal(pdfUpload.data.item.kind, "pdf");
  assert.equal(pdfUpload.data.item.source, "mobile");
  assert.ok(env.FILES.objects.has(`shops/${shop.id}/inbox/${pdfUpload.data.item.id}.pdf`));

  const wrongCode = await uploadInbox(env, shop, sampleJpeg("x"), { code: "BADCODE1" });
  assert.equal(wrongCode.response.status, 403);

  const missingCode = await callWorker(env, `/api/v1/shops/${shop.id}/inbox`, {
    method: "POST",
    headers: { "Content-Type": "image/jpeg", "X-File-Name": "x.jpg" },
    body: sampleJpeg("y"),
  });
  assert.equal(missingCode.status, 403);

  const text = new TextEncoder().encode("not an image or pdf");
  const unsupported = await uploadInbox(env, shop, text, { filename: "notes.txt" });
  assert.equal(unsupported.response.status, 400);

  const empty = await uploadInbox(env, shop, new Uint8Array(0));
  assert.equal(empty.response.status, 400);

  const big = new Uint8Array(300_000);
  big.set([0xff, 0xd8, 0xff], 0);
  const oversized = await uploadInbox(env, shop, big);
  assert.equal(oversized.response.status, 413);

  const badHash = await uploadInbox(env, shop, sampleJpeg("hash"), { sha256: "0".repeat(64) });
  assert.equal(badHash.response.status, 400);
});

test("shop app lists, downloads and deletes Received files with the agent token", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const jpeg = sampleJpeg("one");
  const first = (await uploadInbox(env, shop, jpeg, { title: "First", filename: "first.jpg" })).data.item;
  clock.advance(1000);
  const pdf = samplePdf("second");
  const second = (await uploadInbox(env, shop, pdf, { title: "Second", filename: "second.pdf" })).data.item;

  const noAuth = await callWorker(env, `/api/v1/shops/${shop.id}/inbox`);
  assert.equal(noAuth.status, 401);
  const wrongAuth = await callWorker(env, `/api/v1/shops/${shop.id}/inbox`, {
    headers: { Authorization: "Bearer nope" },
  });
  assert.equal(wrongAuth.status, 401);

  const list = await listInbox(env, shop);
  assert.equal(list.status, 200);
  const body = await list.json();
  assert.equal(body.items.length, 2);
  assert.equal(body.retentionHours, 24);
  assert.deepEqual(body.items.map((item) => item.id), [second.id, first.id]);

  const fileResponse = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${first.id}/file`, {
    headers: agentHeaders(shop),
  });
  assert.equal(fileResponse.status, 200);
  assert.equal(fileResponse.headers.get("Content-Type"), "image/jpeg");
  assert.equal(fileResponse.headers.get("X-Content-Sha256"), first.sha256);
  assert.match(fileResponse.headers.get("Content-Disposition"), /first\.jpg/);
  const downloaded = new Uint8Array(await fileResponse.arrayBuffer());
  assert.deepEqual([...downloaded], [...jpeg]);

  const fileNoAuth = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${first.id}/file`);
  assert.equal(fileNoAuth.status, 401);
  const missingFile = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${"0".repeat(24)}/file`, {
    headers: agentHeaders(shop),
  });
  assert.equal(missingFile.status, 404);

  const deleted = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${first.id}`, {
    method: "DELETE",
    headers: agentHeaders(shop),
  });
  assert.equal(deleted.status, 200);
  assert.equal((await deleted.json()).deleted, true);
  assert.equal(env.FILES.objects.has(`shops/${shop.id}/inbox/${first.id}.jpg`), false);
  assert.equal((await (await listInbox(env, shop)).json()).items.length, 1);

  const deleteAgain = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${first.id}`, {
    method: "DELETE",
    headers: agentHeaders(shop),
  });
  assert.equal(deleteAgain.status, 404);
});

test("Received files expire after 24 hours and the sweep removes their bytes", async () => {
  const { env, clock } = createTestEnv();
  const shop = await createShop(env);
  const jpeg = sampleJpeg("expire");
  const item = (await uploadInbox(env, shop, jpeg, { filename: "expire.jpg" })).data.item;
  const key = `shops/${shop.id}/inbox/${item.id}.jpg`;
  assert.ok(env.FILES.objects.has(key));

  clock.advance(24 * 60 * 60 * 1000 - 1);
  assert.equal((await (await listInbox(env, shop)).json()).items.length, 1);

  clock.advance(1);
  const list = await listInbox(env, shop);
  assert.equal(list.status, 200);
  assert.equal((await list.json()).items.length, 0);
  assert.equal(env.FILES.objects.has(key), false);

  const expired = await callWorker(env, `/api/v1/shops/${shop.id}/inbox/${item.id}/file`, {
    headers: agentHeaders(shop),
  });
  assert.equal(expired.status, 404);

  // Sweep also clears expired inbox items that were never listed.
  const kept = (await uploadInbox(env, shop, sampleJpeg("sweep"), {})).data.item;
  const key2 = env.FILES.objects.has(`shops/${shop.id}/inbox/${kept.id}.jpg`);
  assert.ok(key2);
  clock.advance(24 * 60 * 60 * 1000);
  const summary = await runScheduledSweep(env, clock.now());
  assert.equal(summary.errors, 0);
  assert.equal(summary.shops, 1);
  assert.equal([...env.FILES.objects.keys()].filter((k) => k.includes("/inbox/")).length, 0);
  assert.equal((await (await listInbox(env, shop)).json()).items.length, 0);
});

test("Received files inbox enforces its per-shop capacity", async () => {
  const { env } = createTestEnv();
  const shop = await createShop(env);
  const first = await uploadInbox(env, shop, sampleJpeg("cap1"));
  const second = await uploadInbox(env, shop, sampleJpeg("cap2"));
  assert.equal(first.response.status, 201);
  assert.equal(second.response.status, 201);
  // Default capacity is much higher than two items; verify the limit with a tiny override.
  const { env: tinyEnv } = createTestEnv({ env: { MAX_INBOX_PER_SHOP: "2" } });
  const tinyShop = await createShop(tinyEnv);
  assert.equal((await uploadInbox(tinyEnv, tinyShop, sampleJpeg("t1"))).response.status, 201);
  assert.equal((await uploadInbox(tinyEnv, tinyShop, sampleJpeg("t2"))).response.status, 201);
  const full = await uploadInbox(tinyEnv, tinyShop, sampleJpeg("t3"));
  assert.equal(full.response.status, 429);
});
