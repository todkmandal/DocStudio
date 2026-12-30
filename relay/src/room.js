// ShopRoom — one Durable Object per shop. It owns the job queue, idempotency
// indexes, print leases and the 24-hour expiry sweep. PDF bytes live in R2 and
// are deleted as soon as a job reaches a terminal state (or after 24 hours).

import {
  AGENT_REPORT_STATUSES,
  DEFAULT_TITLE,
  INBOX_CONTENT_TYPES,
  JOB_STATUS,
  LEASE_MS,
  MAX_COPIES,
  MAX_ERROR_LENGTH,
  MAX_IDEMPOTENCY_LENGTH,
  MAX_INBOX_PER_SHOP,
  MAX_JOBS_PER_SHOP,
  MAX_PDF_BYTES,
  PAPERS,
  PDF_CONTENT_TYPE,
  RETENTION_MS,
  bearerToken,
  cleanFileName,
  cleanIdempotencyKey,
  cleanInboxFileName,
  cleanText,
  dedupeHashKey,
  errorResponse,
  hasPdfMagic,
  inboxKindFor,
  isTerminal,
  jsonResponse,
  parseJobOptions,
  publicInboxItem,
  publicJob,
  randomToken,
  safeEqual,
  sha256Hex,
  sniffInboxContentType,
} from "./protocol.js";

const KEY = {
  shop: "shop",
  jobPrefix: "job:",
  job: (id) => `job:${id}`,
  idem: (key) => `idem:${key}`,
  receipt: (token) => `receipt:${token}`,
  hash: (key) => `hash:${key}`,
  inboxPrefix: "inbox:",
  inbox: (id) => `inbox:${id}`,
  inboxIdem: (key) => `inbox_idem:${key}`,
  inboxHash: (key) => `inbox_hash:${key}`,
};

export class ShopRoom {
  constructor(state, env) {
    this.state = state;
    this.env = env;
    this.storage = state.storage;
    /** Serialises every mutating operation inside this object. */
    this.queue = Promise.resolve();
  }

  now() {
    return typeof this.env?.NOW === "function" ? this.env.NOW() : Date.now();
  }

  maxUploadBytes() {
    const configured = Number.parseInt(this.env?.MAX_UPLOAD_BYTES ?? "", 10);
    if (Number.isFinite(configured) && configured > 0) return configured;
    return MAX_PDF_BYTES;
  }

  maxJobsPerShop() {
    const configured = Number.parseInt(this.env?.MAX_JOBS_PER_SHOP ?? "", 10);
    if (Number.isFinite(configured) && configured > 0) return configured;
    return MAX_JOBS_PER_SHOP;
  }

  maxInboxPerShop() {
    const configured = Number.parseInt(this.env?.MAX_INBOX_PER_SHOP ?? "", 10);
    if (Number.isFinite(configured) && configured > 0) return configured;
    return MAX_INBOX_PER_SHOP;
  }

  exclusive(fn) {
    const run = this.queue.then(fn, fn);
    this.queue = run.then(
      () => undefined,
      () => undefined,
    );
    return run;
  }

  async fetch(request) {
    try {
      return await this.exclusive(() => this.route(request));
    } catch (error) {
      if (error instanceof HttpError) {
        return errorResponse(error.status, error.message);
      }
      console.error("ShopRoom error", error);
      return errorResponse(500, "Relay storage error. Try again.");
    }
  }

  async route(request) {
    const url = new URL(request.url);
    const path = url.pathname;
    const method = request.method.toUpperCase();

    if (method === "POST" && path === "/init") return this.handleInit(request);
    if (method === "GET" && path === "/shop") return this.handleGetShop();
    if (method === "GET" && path === "/intake") return this.handleValidateIntake(url);
    if (method === "POST" && path === "/jobs") return this.handleCreateJob(request, url);
    if (method === "POST" && path === "/inbox") return this.handleCreateInboxItem(request, url);
    if (method === "GET" && path === "/inbox") return this.handleListInbox(request);
    if (method === "POST" && path === "/sweep") return this.handleSweep();

    let inboxMatch = /^\/inbox\/([^/]+)\/file$/.exec(path);
    if (inboxMatch && method === "GET") return this.handleInboxFile(request, inboxMatch[1]);
    inboxMatch = /^\/inbox\/([^/]+)$/.exec(path);
    if (inboxMatch && method === "DELETE") return this.handleDeleteInboxItem(request, inboxMatch[1]);

    let match = /^\/jobs\/([^/]+)$/.exec(path);
    if (match && method === "GET") return this.handleGetJobStatus(match[1], url);
    if (match && method === "POST") {
      // POST /jobs/:id/cancel is routed below; plain POST /jobs/:id is invalid.
    }

    match = /^\/jobs\/([^/]+)\/cancel$/.exec(path);
    if (match && method === "POST") return this.handleCancelJob(match[1], url);

    if (method === "GET" && path === "/agent/jobs") return this.handleAgentList(request);
    match = /^\/agent\/jobs\/([^/]+)\/claim$/.exec(path);
    if (match && method === "POST") return this.handleAgentClaim(request, match[1]);
    match = /^\/agent\/jobs\/([^/]+)\/file$/.exec(path);
    if (match && method === "GET") return this.handleAgentFile(request, match[1]);
    match = /^\/agent\/jobs\/([^/]+)\/status$/.exec(path);
    if (match && method === "POST") return this.handleAgentStatus(request, match[1]);

    return errorResponse(404, "not found");
  }

  // ------------------------------------------------------------ helpers

  async getShop() {
    return (await this.storage.get(KEY.shop)) ?? null;
  }

  async requireShop() {
    const shop = await this.getShop();
    if (!shop) throw new HttpError(404, "shop not found");
    return shop;
  }

  async getJob(id) {
    return (await this.storage.get(KEY.job(id))) ?? null;
  }

  async listJobs() {
    const entries = await this.storage.list({ prefix: KEY.jobPrefix });
    const jobs = [];
    for (const value of entries.values()) {
      if (value && typeof value === "object" && value.id) jobs.push(value);
    }
    return jobs;
  }

  requireAgent(request, shop) {
    const token = bearerToken(request);
    if (!token || !safeEqual(token, shop.agentToken)) {
      throw new HttpError(401, "invalid or missing agent token");
    }
  }

  async deleteHashIndex(job) {
    if (!job.hashKey) return;
    const mapped = await this.storage.get(KEY.hash(job.hashKey));
    if (mapped === job.id) await this.storage.delete(KEY.hash(job.hashKey));
  }

  async deleteIdemIndex(job) {
    if (!job.idemKey) return;
    const mapped = await this.storage.get(KEY.idem(job.idemKey));
    if (mapped === job.id) await this.storage.delete(KEY.idem(job.idemKey));
  }

  async deleteFile(job) {
    if (!job.r2Key) return;
    try {
      await this.env.FILES.delete(job.r2Key);
    } catch (error) {
      console.error("relay: could not delete R2 object", job.r2Key, error);
    }
  }

  /** Removes a job after its 24h retention window (bytes, receipt and indexes). */
  async purgeJob(job) {
    await this.deleteFile(job);
    await this.storage.delete(KEY.job(job.id));
    await this.storage.delete(KEY.receipt(job.receiptToken));
    await this.deleteIdemIndex(job);
    await this.deleteHashIndex(job);
  }

  async getInboxItem(id) {
    return (await this.storage.get(KEY.inbox(id))) ?? null;
  }

  async listInboxItems() {
    const entries = await this.storage.list({ prefix: KEY.inboxPrefix });
    const items = [];
    for (const value of entries.values()) {
      if (value && typeof value === "object" && value.id) items.push(value);
    }
    return items;
  }

  async deleteInboxHashIndex(item) {
    if (!item.hashKey) return;
    const mapped = await this.storage.get(KEY.inboxHash(item.hashKey));
    if (mapped === item.id) await this.storage.delete(KEY.inboxHash(item.hashKey));
  }

  async deleteInboxIdemIndex(item) {
    if (!item.idemKey) return;
    const mapped = await this.storage.get(KEY.inboxIdem(item.idemKey));
    if (mapped === item.id) await this.storage.delete(KEY.inboxIdem(item.idemKey));
  }

  async deleteInboxFile(item) {
    if (!item.r2Key) return;
    try {
      await this.env.FILES.delete(item.r2Key);
    } catch (error) {
      console.error("relay: could not delete inbox R2 object", item.r2Key, error);
    }
  }

  /** Removes a Received-files item immediately (bytes, metadata and indexes). */
  async purgeInboxItem(item) {
    await this.deleteInboxFile(item);
    await this.storage.delete(KEY.inbox(item.id));
    await this.deleteInboxHashIndex(item);
    await this.deleteInboxIdemIndex(item);
  }

  async purgeExpiredInbox(now) {
    const items = await this.listInboxItems();
    let purged = 0;
    for (const item of items) {
      if (item.expiresAt <= now) {
        await this.purgeInboxItem(item);
        purged++;
      }
    }
    return purged;
  }

  /** Purges every job and inbox item whose expiresAt has passed. Returns the number of jobs removed. */
  async purgeExpired(now) {
    const jobs = await this.listJobs();
    let purged = 0;
    for (const job of jobs) {
      if (job.expiresAt <= now) {
        await this.purgeJob(job);
        purged++;
      }
    }
    await this.purgeExpiredInbox(now);
    return purged;
  }

  async rescheduleAlarm(now) {
    if (typeof this.storage.getAlarm !== "function") return;
    const jobs = await this.listJobs();
    const inbox = await this.listInboxItems();
    if (jobs.length === 0 && inbox.length === 0) {
      if (typeof this.storage.deleteAlarm === "function") await this.storage.deleteAlarm();
      return;
    }
    let next = Infinity;
    for (const job of jobs) {
      if (job.expiresAt < next) next = job.expiresAt;
    }
    for (const item of inbox) {
      if (item.expiresAt < next) next = item.expiresAt;
    }
    const target = Math.max(next, now + 1000);
    const current = await this.storage.getAlarm();
    if (current === null || current === undefined || current > target) {
      await this.storage.setAlarm(target);
    }
  }

  /** Durable Object alarm handler: purge expired jobs, re-arm if needed. */
  async alarm() {
    return this.exclusive(async () => {
      const now = this.now();
      const purged = await this.purgeExpired(now);
      await this.rescheduleAlarm(now);
      return { purged, now };
    });
  }

  // ------------------------------------------------------------ shop / intake

  async handleInit(request) {
    const existing = await this.getShop();
    if (existing) return jsonResponse({ shop: existing, created: false });
    let body;
    try {
      body = await request.json();
    } catch {
      throw new HttpError(400, "invalid JSON body");
    }
    const shop = {
      id: String(body.id ?? ""),
      name: cleanText(body.name, 80, "DocStudio Shop"),
      agentToken: String(body.agentToken ?? ""),
      intakeCode: String(body.intakeCode ?? "").toUpperCase(),
      createdAt: Number(body.createdAt) || this.now(),
    };
    if (!shop.id || !shop.agentToken || !shop.intakeCode) {
      throw new HttpError(400, "shop id, agentToken and intakeCode are required");
    }
    await this.storage.put(KEY.shop, shop);
    return jsonResponse({ shop, created: true }, 201);
  }

  async handleGetShop() {
    const shop = await this.getShop();
    if (!shop) return errorResponse(404, "shop not found");
    return jsonResponse({ shop });
  }

  async handleValidateIntake(url) {
    const shop = await this.getShop();
    const code = (url.searchParams.get("code") ?? "").trim().toUpperCase();
    if (!shop || !safeEqual(code, shop.intakeCode)) {
      throw new HttpError(403, "Invalid or expired intake code");
    }
    return jsonResponse({
      shop: { id: shop.id, name: shop.name },
      limits: {
        maxBytes: this.maxUploadBytes(),
        formats: [PDF_CONTENT_TYPE],
        retentionHours: RETENTION_MS / 3_600_000,
      },
      // Received-files inbox: photo or PDF with no print options needed.
      inbox: {
        maxBytes: this.maxUploadBytes(),
        maxItems: this.maxInboxPerShop(),
        formats: [...INBOX_CONTENT_TYPES],
      },
      papers: PAPERS,
    });
  }

  // ------------------------------------------------------------ received files inbox

  /** PWA / customer upload into the shop's Received files section (intake code auth). */
  async handleCreateInboxItem(request, url) {
    const shop = await this.requireShop();
    const code = (
      request.headers.get("X-Intake-Code") ??
      url.searchParams.get("code") ??
      ""
    ).trim().toUpperCase();
    if (!safeEqual(code, shop.intakeCode)) {
      throw new HttpError(403, "Invalid or expired intake code");
    }
    const now = this.now();
    await this.purgeExpired(now);

    const idemKey = cleanIdempotencyKey(request.headers.get("X-Idempotency-Key") ?? "");
    if (idemKey) {
      const existingId = await this.storage.get(KEY.inboxIdem(idemKey));
      if (existingId) {
        const existing = await this.getInboxItem(existingId);
        if (existing) {
          return jsonResponse(
            { item: publicInboxItem(existing), deduplicated: true, reason: "idempotency", serverTime: now },
            200,
          );
        }
        await this.storage.delete(KEY.inboxIdem(idemKey));
      }
    }

    const maxBytes = this.maxUploadBytes();
    const declaredLength = Number.parseInt(request.headers.get("Content-Length") ?? "", 10);
    if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
      throw new HttpError(413, "This file is larger than the relay upload limit.");
    }
    const bytes = new Uint8Array(await request.arrayBuffer());
    if (bytes.byteLength === 0) throw new HttpError(400, "missing request body");
    if (bytes.byteLength > maxBytes) {
      throw new HttpError(413, "This file is larger than the relay upload limit.");
    }
    const contentType = sniffInboxContentType(bytes);
    if (!contentType) {
      throw new HttpError(400, "file must be a PDF or a photo (JPG, PNG or WebP)");
    }
    const sha256 = await sha256Hex(bytes);
    const declaredHash = (request.headers.get("X-Sha256") ?? "").trim().toLowerCase();
    if (declaredHash && !safeEqual(declaredHash, sha256)) {
      throw new HttpError(400, "uploaded file does not match its checksum");
    }

    // Same bytes arriving twice (retry without idempotency key) collapse into one item.
    const hashItemId = await this.storage.get(KEY.inboxHash(sha256));
    if (hashItemId) {
      const existing = await this.getInboxItem(hashItemId);
      if (existing) {
        return jsonResponse(
          { item: publicInboxItem(existing), deduplicated: true, reason: "duplicate", serverTime: now },
          200,
        );
      }
      await this.storage.delete(KEY.inboxHash(sha256));
    }

    const pending = await this.listInboxItems();
    if (pending.length >= this.maxInboxPerShop()) {
      throw new HttpError(429, "The shop's Received files inbox is full. Try again later.");
    }

    const fileName = cleanInboxFileName(
      request.headers.get("X-File-Name") ?? url.searchParams.get("filename") ?? "",
      contentType,
    );
    const fallbackTitle = contentType === PDF_CONTENT_TYPE ? "Document" : "Photo";
    const title = cleanText(url.searchParams.get("title") ?? "", 120, fallbackTitle);
    const source = cleanText(url.searchParams.get("source") ?? "pwa", 20, "pwa");
    const itemId = randomToken(12);
    const ext = fileName.slice(fileName.lastIndexOf(".") + 1).toLowerCase() || "bin";
    const r2Key = `shops/${shop.id}/inbox/${itemId}.${ext}`;
    const item = {
      id: itemId,
      shopId: shop.id,
      title,
      fileName,
      contentType,
      kind: inboxKindFor(contentType),
      bytes: bytes.byteLength,
      sha256,
      source,
      createdAt: now,
      expiresAt: now + RETENTION_MS,
      r2Key,
      idemKey,
      hashKey: sha256,
    };

    try {
      await this.env.FILES.put(r2Key, bytes, {
        httpMetadata: { contentType, cacheControl: "no-store" },
        customMetadata: { shopId: shop.id, itemId, sha256 },
      });
    } catch (error) {
      console.error("relay: inbox R2 put failed", error);
      throw new HttpError(503, "Could not store the file. Try again.");
    }

    const entries = {
      [KEY.inbox(itemId)]: item,
      [KEY.inboxHash(sha256)]: itemId,
    };
    if (idemKey) entries[KEY.inboxIdem(idemKey)] = itemId;
    try {
      await this.storage.put(entries);
    } catch (error) {
      console.error("relay: inbox storage failed", error);
      await this.deleteInboxFile(item);
      throw new HttpError(500, "Could not save the file. Try again.");
    }
    await this.rescheduleAlarm(now);
    return jsonResponse({ item: publicInboxItem(item), deduplicated: false, serverTime: now }, 201);
  }

  /** Shop app lists Received files (agent token auth). */
  async handleListInbox(request) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    await this.purgeExpired(now);
    const items = await this.listInboxItems();
    items.sort((a, b) => b.createdAt - a.createdAt || a.id.localeCompare(b.id));
    await this.rescheduleAlarm(now);
    return jsonResponse({
      items: items.map(publicInboxItem),
      serverTime: now,
      retentionHours: RETENTION_MS / 3_600_000,
    });
  }

  /** Shop app downloads one Received file's original bytes (agent token auth). */
  async handleInboxFile(request, itemId) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    const item = await this.getInboxItem(itemId);
    if (!item || item.shopId !== shop.id) throw new HttpError(404, "file not found");
    if (item.expiresAt <= now) {
      await this.purgeInboxItem(item);
      await this.rescheduleAlarm(now);
      throw new HttpError(404, "file expired");
    }
    const object = await this.env.FILES.get(item.r2Key);
    if (!object) throw new HttpError(404, "file is no longer available");
    const headers = new Headers({
      "Content-Type": item.contentType,
      "Content-Length": String(object.size ?? item.bytes),
      "Cache-Control": "no-store",
      "Content-Disposition": `inline; filename*=UTF-8''${encodeURIComponent(item.fileName)}`,
      "X-Content-Sha256": item.sha256,
      "X-Item-Id": item.id,
      "X-File-Name": encodeURIComponent(item.fileName),
    });
    return new Response(object.body, { status: 200, headers });
  }

  /** Shop app removes a Received file once handled (agent token auth). */
  async handleDeleteInboxItem(request, itemId) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    const item = await this.getInboxItem(itemId);
    if (!item || item.shopId !== shop.id) throw new HttpError(404, "file not found");
    await this.purgeInboxItem(item);
    await this.rescheduleAlarm(now);
    return jsonResponse({ deleted: true, id: itemId });
  }

  // ------------------------------------------------------------ intake jobs

  async handleCreateJob(request, url) {
    const shop = await this.requireShop();
    const code = (request.headers.get("X-Intake-Code") ?? "").trim().toUpperCase();
    if (!safeEqual(code, shop.intakeCode)) {
      throw new HttpError(403, "Invalid or expired intake code");
    }
    const now = this.now();
    await this.purgeExpired(now);

    const options = parseJobOptions(url.searchParams);
    const source = cleanText(url.searchParams.get("source") ?? "pwa", 20, "pwa");
    const fileName = cleanFileName(request.headers.get("X-File-Name") ?? "document.pdf");
    const idemKey = cleanIdempotencyKey(request.headers.get("X-Idempotency-Key") ?? "");

    // 1. Retry of the exact same submission: always return the original job.
    if (idemKey) {
      const existingId = await this.storage.get(KEY.idem(idemKey));
      if (existingId) {
        const existing = await this.getJob(existingId);
        if (existing) {
          return jsonResponse(
            {
              job: publicJob(existing),
              receiptToken: existing.receiptToken,
              deduplicated: true,
              reason: "idempotency",
            },
            200,
          );
        }
        await this.storage.delete(KEY.idem(idemKey));
      }
    }

    const declaredLength = Number.parseInt(request.headers.get("Content-Length") ?? "", 10);
    const maxBytes = this.maxUploadBytes();
    if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
      throw new HttpError(413, "This PDF is larger than the relay upload limit.");
    }
    const buffer = await request.arrayBuffer();
    const bytes = new Uint8Array(buffer);
    if (bytes.byteLength === 0) throw new HttpError(400, "missing request body");
    if (bytes.byteLength > maxBytes) {
      throw new HttpError(413, "This PDF is larger than the relay upload limit.");
    }
    if (!hasPdfMagic(bytes)) throw new HttpError(400, "file is not a PDF document");

    const sha256 = await sha256Hex(bytes);
    const declaredHash = (request.headers.get("X-Sha256") ?? "").trim().toLowerCase();
    if (declaredHash && !safeEqual(declaredHash, sha256)) {
      throw new HttpError(400, "uploaded file does not match its checksum");
    }

    // 2. Same bytes + same options while the first job is still pending.
    const hashKey = dedupeHashKey(sha256, options);
    const hashJobId = await this.storage.get(KEY.hash(hashKey));
    if (hashJobId) {
      const existing = await this.getJob(hashJobId);
      if (existing && !isTerminal(existing.status)) {
        return jsonResponse(
          {
            job: publicJob(existing),
            receiptToken: existing.receiptToken,
            deduplicated: true,
            reason: "duplicate-pending",
          },
          200,
        );
      }
    }

    const pending = await this.listJobs();
    if (pending.length >= this.maxJobsPerShop()) {
      throw new HttpError(429, "Print queue is full. Try again in a few minutes.");
    }

    const jobId = randomToken(12);
    const receiptToken = randomToken(16);
    const r2Key = `shops/${shop.id}/jobs/${jobId}.pdf`;
    const job = {
      id: jobId,
      shopId: shop.id,
      title: options.title || DEFAULT_TITLE,
      fileName,
      bytes: bytes.byteLength,
      sha256,
      copies: options.copies,
      color: options.color,
      duplex: options.duplex,
      paper: options.paper,
      status: JOB_STATUS.QUEUED,
      error: "",
      source,
      attempts: 0,
      createdAt: now,
      updatedAt: now,
      expiresAt: now + RETENTION_MS,
      leaseUntil: 0,
      receiptToken,
      r2Key,
      idemKey,
      hashKey,
    };

    try {
      await this.env.FILES.put(r2Key, bytes, {
        httpMetadata: { contentType: PDF_CONTENT_TYPE, cacheControl: "no-store" },
        customMetadata: { shopId: shop.id, jobId, sha256 },
      });
    } catch (error) {
      console.error("relay: R2 put failed", error);
      throw new HttpError(503, "Could not store the PDF. Try again.");
    }

    const entries = {
      [KEY.job(jobId)]: job,
      [KEY.receipt(receiptToken)]: jobId,
      [KEY.hash(hashKey)]: jobId,
    };
    if (idemKey) entries[KEY.idem(idemKey)] = jobId;
    try {
      await this.storage.put(entries);
    } catch (error) {
      console.error("relay: job storage failed", error);
      await this.deleteFile(job);
      throw new HttpError(500, "Could not queue the print job. Try again.");
    }
    await this.rescheduleAlarm(now);

    return jsonResponse(
      {
        job: publicJob(job),
        receiptToken,
        deduplicated: false,
      },
      201,
    );
  }

  async handleGetJobStatus(jobId, url) {
    const now = this.now();
    const job = await this.getJob(jobId);
    const receipt = url.searchParams.get("receipt") ?? "";
    if (!job || !safeEqual(receipt, job.receiptToken)) {
      throw new HttpError(404, "job not found");
    }
    if (job.expiresAt <= now) {
      await this.purgeJob(job);
      await this.rescheduleAlarm(now);
      throw new HttpError(404, "job not found");
    }
    return jsonResponse({ job: publicJob(job), serverTime: now });
  }

  async handleCancelJob(jobId, url) {
    const now = this.now();
    const job = await this.getJob(jobId);
    const receipt = url.searchParams.get("receipt") ?? "";
    if (!job || !safeEqual(receipt, job.receiptToken) || job.expiresAt <= now) {
      throw new HttpError(404, "job not found");
    }
    if (job.status === JOB_STATUS.CANCELLED) {
      return jsonResponse({ job: publicJob(job) });
    }
    if (job.status === JOB_STATUS.QUEUED) {
      job.status = JOB_STATUS.CANCELLED;
      job.error = "Cancelled by customer";
      job.updatedAt = now;
      job.leaseUntil = 0;
      await this.storage.put(KEY.job(job.id), job);
      await this.deleteFile(job);
      await this.deleteHashIndex(job);
      return jsonResponse({ job: publicJob(job) });
    }
    if (job.status === JOB_STATUS.PRINTING) {
      return jsonResponse(
        { error: "The document is already printing at the shop.", job: publicJob(job) },
        409,
      );
    }
    return jsonResponse(
      { error: "This job can no longer be cancelled.", job: publicJob(job) },
      409,
    );
  }

  // ------------------------------------------------------------ agent API

  async handleAgentList(request) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    await this.purgeExpired(now);

    const jobs = await this.listJobs();
    let changed = false;
    const queued = [];
    for (const job of jobs) {
      if (job.status === JOB_STATUS.PRINTING && job.leaseUntil <= now) {
        // The agent that claimed this job went away; make it available again.
        job.status = JOB_STATUS.QUEUED;
        job.leaseUntil = 0;
        job.updatedAt = now;
        await this.storage.put(KEY.job(job.id), job);
        changed = true;
      }
      if (job.status === JOB_STATUS.QUEUED) queued.push(job);
    }
    if (changed) await this.rescheduleAlarm(now);
    queued.sort((a, b) => a.createdAt - b.createdAt);
    return jsonResponse({
      jobs: queued.slice(0, 20).map(publicJob),
      serverTime: now,
      leaseSeconds: LEASE_MS / 1000,
    });
  }

  async handleAgentClaim(request, jobId) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    await this.purgeExpired(now);
    const job = await this.getJob(jobId);
    if (!job) throw new HttpError(404, "job not found");

    if (job.status === JOB_STATUS.QUEUED) {
      job.status = JOB_STATUS.PRINTING;
      job.attempts = (job.attempts ?? 0) + 1;
      job.leaseUntil = now + LEASE_MS;
      job.updatedAt = now;
      await this.storage.put(KEY.job(job.id), job);
      return jsonResponse({ job: publicJob(job), leaseSeconds: LEASE_MS / 1000 });
    }
    if (job.status === JOB_STATUS.PRINTING && job.leaseUntil <= now) {
      job.attempts = (job.attempts ?? 0) + 1;
      job.leaseUntil = now + LEASE_MS;
      job.updatedAt = now;
      await this.storage.put(KEY.job(job.id), job);
      return jsonResponse({ job: publicJob(job), leaseSeconds: LEASE_MS / 1000 });
    }
    const reason =
      job.status === JOB_STATUS.PRINTING
        ? "job is already being printed"
        : `job is ${job.status}`;
    return jsonResponse({ error: reason, job: publicJob(job) }, 409);
  }

  async handleAgentFile(request, jobId) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    const job = await this.getJob(jobId);
    if (!job) throw new HttpError(404, "job not found");
    if (job.expiresAt <= now) throw new HttpError(404, "job expired");
    if (job.status !== JOB_STATUS.PRINTING) {
      return errorResponse(409, "job is not claimed", { "X-Job-Status": job.status });
    }
    const object = await this.env.FILES.get(job.r2Key);
    if (!object) throw new HttpError(404, "file is no longer available");
    const headers = new Headers({
      "Content-Type": PDF_CONTENT_TYPE,
      "Content-Length": String(object.size ?? job.bytes),
      "Cache-Control": "no-store",
      "X-Content-Sha256": job.sha256,
      "X-Job-Id": job.id,
    });
    return new Response(object.body, { status: 200, headers });
  }

  async handleAgentStatus(request, jobId) {
    const shop = await this.requireShop();
    this.requireAgent(request, shop);
    const now = this.now();
    let body = {};
    try {
      const text = await request.text();
      if (text) body = JSON.parse(text);
    } catch {
      throw new HttpError(400, "invalid JSON body");
    }
    const status = String(body.status ?? "").toLowerCase();
    if (!AGENT_REPORT_STATUSES.has(status)) {
      throw new HttpError(400, "status must be done, failed or cancelled");
    }
    const job = await this.getJob(jobId);
    if (!job) throw new HttpError(404, "job not found");
    if (isTerminal(job.status)) {
      if (job.status === status) return jsonResponse({ job: publicJob(job) });
      return jsonResponse(
        { error: `job is already ${job.status}`, job: publicJob(job) },
        409,
      );
    }
    if (job.status !== JOB_STATUS.PRINTING) {
      return jsonResponse({ error: "job has not been claimed", job: publicJob(job) }, 409);
    }

    job.status = status;
    job.leaseUntil = 0;
    job.updatedAt = now;
    if (status === JOB_STATUS.FAILED) {
      job.error = cleanText(body.error, MAX_ERROR_LENGTH, "Printing failed on the PC agent");
    } else if (status === JOB_STATUS.CANCELLED) {
      job.error = cleanText(body.error, MAX_ERROR_LENGTH, "Cancelled on the PC agent");
    } else {
      job.error = "";
    }
    await this.storage.put(KEY.job(job.id), job);
    // Bytes are only needed while the job is pending: delete them right away.
    await this.deleteFile(job);
    await this.deleteHashIndex(job);
    return jsonResponse({ job: publicJob(job) });
  }

  // ------------------------------------------------------------ sweep

  async handleSweep() {
    const now = this.now();
    const beforeInbox = (await this.listInboxItems()).length;
    const purged = await this.purgeExpired(now);
    const afterInbox = (await this.listInboxItems()).length;
    await this.rescheduleAlarm(now);
    const remaining = (await this.listJobs()).length;
    return jsonResponse({
      purged,
      purgedInbox: Math.max(0, beforeInbox - afterInbox),
      remaining,
      remainingInbox: afterInbox,
      now,
    });
  }
}

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

// Exported for unit tests that want to assert option bounds directly.
export const ROOM_LIMITS = Object.freeze({
  MAX_COPIES,
  MAX_IDEMPOTENCY_LENGTH,
  MAX_ERROR_LENGTH,
  MAX_JOBS_PER_SHOP,
});
