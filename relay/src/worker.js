// DocStudio relay Worker.
//
// Public entry point for:
//   • shop provisioning (admin token) and the PWA intake API (shop intake code),
//   • the shop PC agent API (per-shop agent token, bearer auth),
//   • the static PWA served from ./public via the ASSETS binding,
//   • scheduled 24-hour cleanup (Durable Object sweep + orphaned R2 objects).
//
// All job state lives in one Durable Object (ShopRoom) per shop; PDF bytes live
// in R2 under shops/<shopId>/jobs/<jobId>.pdf and are deleted as soon as a job
// finishes (or after 24 hours at the latest).

import {
  MAX_PDF_BYTES,
  PROTOCOL,
  RETENTION_MS,
  SERVICE,
  VERSION,
  bearerToken,
  errorResponse,
  hasPdfMagic,
  intakeCode,
  isValidShopId,
  jsonResponse,
  randomToken,
  safeEqual,
  sha256Hex,
} from "./protocol.js";

export { ShopRoom } from "./room.js";

const ROOM_ORIGIN = "https://docstudio-relay.internal";

class HttpError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

function maxUploadBytes(env) {
  const configured = Number.parseInt(env?.MAX_UPLOAD_BYTES ?? "", 10);
  if (Number.isFinite(configured) && configured > 0) return configured;
  return MAX_PDF_BYTES;
}

function requireAdmin(request, env) {
  const expected = String(env?.RELAY_ADMIN_TOKEN ?? "").trim();
  if (!expected) throw new HttpError(503, "relay admin token is not configured");
  const provided = bearerToken(request);
  if (!provided || !safeEqual(provided, expected)) {
    throw new HttpError(401, "invalid admin token");
  }
}

function publicBaseUrl(env) {
  return String(env?.RELAY_PUBLIC_URL ?? "").trim().replace(/\/+$/, "");
}

function intakeUrl(env, shop) {
  const path = `/i/${shop.id}?c=${shop.intakeCode}`;
  const base = publicBaseUrl(env);
  return base ? `${base}${path}` : path;
}

async function roomStub(env, shopId) {
  const id = env.SHOPS.idFromName(shopId);
  return env.SHOPS.get(id);
}

async function toRoom(env, shopId, pathAndQuery, init = {}) {
  const stub = await roomStub(env, shopId);
  return stub.fetch(`${ROOM_ORIGIN}${pathAndQuery}`, init);
}

async function readBodyLimited(request, maxBytes, message) {
  const declared = Number.parseInt(request.headers.get("Content-Length") ?? "", 10);
  if (Number.isFinite(declared) && declared > maxBytes) throw new HttpError(413, message);
  if (!request.body) return new Uint8Array(0);
  const reader = request.body.getReader();
  const chunks = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    if (!value || value.byteLength === 0) continue;
    total += value.byteLength;
    if (total > maxBytes) {
      try {
        await reader.cancel();
      } catch {
        // already closed
      }
      throw new HttpError(413, message);
    }
    chunks.push(value);
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

async function readJson(request) {
  try {
    const text = await request.text();
    if (!text) return {};
    const parsed = JSON.parse(text);
    return parsed && typeof parsed === "object" ? parsed : {};
  } catch {
    throw new HttpError(400, "invalid JSON body");
  }
}

function forwardHeaders(request, extra = {}) {
  const headers = new Headers();
  for (const name of ["Authorization", "Content-Type", "X-Idempotency-Key", "X-Intake-Code", "X-File-Name", "X-Sha256"]) {
    const value = request.headers.get(name);
    if (value !== null) headers.set(name, value);
  }
  for (const [name, value] of Object.entries(extra)) {
    if (value !== undefined && value !== null) headers.set(name, String(value));
  }
  return headers;
}

/** POST /api/v1/shops — provisions a shop and returns its agent token + intake QR URL. */
async function createShop(request, env) {
  requireAdmin(request, env);
  const body = await readJson(request);
  const rawName = typeof body.name === "string" ? body.name : "";
  const name = rawName.replace(/\s+/g, " ").trim().slice(0, 80) || "DocStudio Shop";
  const now = typeof env.NOW === "function" ? env.NOW() : Date.now();
  const shop = {
    id: randomToken(8),
    name,
    agentToken: randomToken(24),
    intakeCode: intakeCode(8),
    createdAt: now,
  };
  const initResponse = await toRoom(env, shop.id, "/init", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(shop),
  });
  if (!initResponse.ok) return initResponse;

  if (env.SHOPS_KV) {
    try {
      await env.SHOPS_KV.put(
        `shop:${shop.id}`,
        JSON.stringify({ id: shop.id, name: shop.name, createdAt: shop.createdAt }),
      );
    } catch (error) {
      // The shop still works; only the cron index would miss it until retried.
      console.error("relay: could not index shop in KV", error);
    }
  }
  return jsonResponse(
    {
      shop: {
        ...shop,
        intakeUrl: intakeUrl(env, shop),
        apiBase: `/api/v1/shops/${shop.id}`,
      },
    },
    201,
  );
}

async function getShop(env, shopId) {
  const response = await toRoom(env, shopId, "/shop");
  if (!response.ok) return response;
  const data = await response.json();
  return jsonResponse({
    shop: {
      ...data.shop,
      intakeUrl: intakeUrl(env, data.shop),
      apiBase: `/api/v1/shops/${shopId}`,
    },
  });
}

/**
 * POST /api/v1/shops/:id/inbox?code=... — QR intake upload into Received files
 * (raw PDF or photo body; type is detected from bytes, never from headers).
 */
async function uploadInboxItem(request, env, shopId, url) {
  const code = (url.searchParams.get("code") ?? "").trim().toUpperCase();
  if (!code) throw new HttpError(403, "Invalid or expired intake code");
  const limit = maxUploadBytes(env);
  const body = await readBodyLimited(
    request,
    limit,
    "This file is larger than the relay upload limit.",
  );
  if (body.byteLength === 0) throw new HttpError(400, "missing request body");
  const params = new URLSearchParams();
  const title = url.searchParams.get("title");
  const source = url.searchParams.get("source");
  if (title) params.set("title", title);
  if (source) params.set("source", source);
  const headers = forwardHeaders(request, { "X-Intake-Code": code });
  if (!headers.has("X-File-Name") && url.searchParams.get("filename")) {
    headers.set("X-File-Name", encodeURIComponent(url.searchParams.get("filename")));
  }
  return toRoom(env, shopId, `/inbox?${params.toString()}`, {
    method: "POST",
    headers,
    body,
  });
}

/** POST /api/v1/shops/:id/jobs — PWA/QR intake upload (raw PDF body). */
async function uploadJob(request, env, shopId, url) {
  const code = (url.searchParams.get("code") ?? "").trim();
  if (!code) throw new HttpError(403, "Invalid or expired intake code");
  const limit = maxUploadBytes(env);
  const bytes = await readBodyLimited(request, limit, "This PDF is larger than the relay upload limit.");
  if (bytes.byteLength === 0) throw new HttpError(400, "missing request body");
  if (!hasPdfMagic(bytes)) throw new HttpError(400, "file is not a PDF document");
  // A caller-supplied X-Sha256 header is forwarded untouched; the Durable Object
  // computes SHA-256 itself and rejects a mismatch.
  const headers = forwardHeaders(request, {
    "Content-Type": "application/pdf",
    "X-Intake-Code": code,
  });
  return toRoom(env, shopId, `/jobs?${url.searchParams.toString()}`, {
    method: "POST",
    headers,
    body: bytes,
  });
}

async function handleApi(request, env, url) {
  const path = url.pathname;
  const method = request.method.toUpperCase();

  if (path === "/api/v1/ping" && method === "GET") {
    return jsonResponse({
      service: SERVICE,
      version: VERSION,
      protocol: PROTOCOL,
      retentionHours: RETENTION_MS / 3_600_000,
      authRequired: false,
    });
  }

  if (path === "/api/v1/shops") {
    if (method === "POST") return createShop(request, env);
    return errorResponse(405, "method not allowed", { Allow: "POST" });
  }

  const match = /^\/api\/v1\/shops\/([^/]+)(\/.*)?$/.exec(path);
  if (!match) return errorResponse(404, "not found");
  const shopId = match[1];
  const subPath = match[2] ?? "";
  if (!isValidShopId(shopId)) return errorResponse(404, "shop not found");

  if (subPath === "" || subPath === "/") {
    if (method === "GET") {
      requireAdmin(request, env);
      return getShop(env, shopId);
    }
    return errorResponse(405, "method not allowed", { Allow: "GET" });
  }

  if (subPath === "/intake") {
    if (method !== "GET") return errorResponse(405, "method not allowed", { Allow: "GET" });
    const code = url.searchParams.get("code") ?? "";
    return toRoom(env, shopId, `/intake?code=${encodeURIComponent(code)}`);
  }

  if (subPath === "/jobs") {
    if (method !== "POST") return errorResponse(405, "method not allowed", { Allow: "POST" });
    return uploadJob(request, env, shopId, url);
  }

  if (subPath === "/inbox") {
    if (method === "POST") return uploadInboxItem(request, env, shopId, url);
    if (method === "GET") {
      return toRoom(env, shopId, "/inbox", {
        method: "GET",
        headers: forwardHeaders(request),
      });
    }
    return errorResponse(405, "method not allowed", { Allow: "GET, POST" });
  }

  let inboxMatch = /^\/inbox\/([^/]+)\/file$/.exec(subPath);
  if (inboxMatch) {
    if (method !== "GET") return errorResponse(405, "method not allowed", { Allow: "GET" });
    return toRoom(env, shopId, `/inbox/${encodeURIComponent(inboxMatch[1])}/file`, {
      method: "GET",
      headers: forwardHeaders(request),
    });
  }

  inboxMatch = /^\/inbox\/([^/]+)$/.exec(subPath);
  if (inboxMatch) {
    if (method !== "DELETE") return errorResponse(405, "method not allowed", { Allow: "DELETE" });
    return toRoom(env, shopId, `/inbox/${encodeURIComponent(inboxMatch[1])}`, {
      method: "DELETE",
      headers: forwardHeaders(request),
    });
  }

  let jobMatch = /^\/jobs\/([^/]+)$/.exec(subPath);
  if (jobMatch) {
    if (method !== "GET") return errorResponse(405, "method not allowed", { Allow: "GET" });
    const receipt = url.searchParams.get("receipt") ?? "";
    return toRoom(env, shopId, `/jobs/${encodeURIComponent(jobMatch[1])}?receipt=${encodeURIComponent(receipt)}`);
  }

  jobMatch = /^\/jobs\/([^/]+)\/cancel$/.exec(subPath);
  if (jobMatch) {
    if (method !== "POST") return errorResponse(405, "method not allowed", { Allow: "POST" });
    const receipt = url.searchParams.get("receipt") ?? "";
    return toRoom(env, shopId, `/jobs/${encodeURIComponent(jobMatch[1])}/cancel?receipt=${encodeURIComponent(receipt)}`, {
      method: "POST",
    });
  }

  if (subPath === "/agent/jobs") {
    if (method !== "GET") return errorResponse(405, "method not allowed", { Allow: "GET" });
    return toRoom(env, shopId, "/agent/jobs", {
      method: "GET",
      headers: forwardHeaders(request),
    });
  }

  jobMatch = /^\/agent\/jobs\/([^/]+)\/(claim|file|status)$/.exec(subPath);
  if (jobMatch) {
    const jobId = encodeURIComponent(jobMatch[1]);
    const action = jobMatch[2];
    if (action === "file") {
      if (method !== "GET") return errorResponse(405, "method not allowed", { Allow: "GET" });
      return toRoom(env, shopId, `/agent/jobs/${jobId}/file`, {
        method: "GET",
        headers: forwardHeaders(request),
      });
    }
    if (method !== "POST") return errorResponse(405, "method not allowed", { Allow: "POST" });
    const body = action === "status" ? await request.text() : undefined;
    return toRoom(env, shopId, `/agent/jobs/${jobId}/${action}`, {
      method: "POST",
      headers: forwardHeaders(request, action === "status" ? { "Content-Type": "application/json" } : {}),
      body,
    });
  }

  return errorResponse(404, "not found");
}

/** Sweeps all shops and orphaned R2 objects older than 24h. Exported for tests. */
export async function runScheduledSweep(env, now = Date.now()) {
  const summary = { shops: 0, purged: 0, orphans: 0, errors: 0 };
  if (env.SHOPS_KV) {
    let cursor;
    do {
      let page;
      try {
        page = await env.SHOPS_KV.list({ prefix: "shop:", cursor });
      } catch (error) {
        summary.errors++;
        console.error("relay: KV list failed", error);
        break;
      }
      for (const key of page.keys ?? []) {
        const shopId = String(key.name ?? "").slice("shop:".length);
        if (!isValidShopId(shopId)) continue;
        try {
          const response = await toRoom(env, shopId, "/sweep", { method: "POST" });
          summary.shops++;
          if (response.ok) {
            const data = await response.json();
            summary.purged += Number(data.purged) || 0;
          } else {
            summary.errors++;
          }
        } catch (error) {
          summary.errors++;
          console.error("relay: shop sweep failed", shopId, error);
        }
      }
      cursor = page.list_complete === false ? page.cursor : undefined;
    } while (cursor);
  }

  if (env.FILES) {
    let r2Cursor;
    do {
      let page;
      try {
        page = await env.FILES.list({ prefix: "shops/", cursor: r2Cursor });
      } catch (error) {
        summary.errors++;
        console.error("relay: R2 list failed", error);
        break;
      }
      for (const object of page.objects ?? []) {
        const uploaded = object.uploaded instanceof Date ? object.uploaded.getTime() : Date.parse(object.uploaded ?? 0);
        if (Number.isFinite(uploaded) && now - uploaded >= RETENTION_MS) {
          try {
            await env.FILES.delete(object.key);
            summary.orphans++;
          } catch (error) {
            summary.errors++;
            console.error("relay: R2 orphan delete failed", object.key, error);
          }
        }
      }
      r2Cursor = page.truncated ? page.cursor : undefined;
    } while (r2Cursor);
  }
  return summary;
}

export default {
  async fetch(request, env, ctx) {
    try {
      const url = new URL(request.url);
      if (url.pathname === "/healthz") {
        if (request.method.toUpperCase() !== "GET") {
          return errorResponse(405, "method not allowed", { Allow: "GET" });
        }
        return jsonResponse({ service: SERVICE, protocol: PROTOCOL, status: "ok" });
      }
      if (url.pathname.startsWith("/api/")) {
        return await handleApi(request, env, url);
      }
      // Static PWA fallback when the Worker is invoked directly (e.g. wrangler dev).
      if (env.ASSETS && (request.method === "GET" || request.method === "HEAD")) {
        return env.ASSETS.fetch(request);
      }
      return errorResponse(404, "not found");
    } catch (error) {
      if (error instanceof HttpError) return errorResponse(error.status, error.message);
      console.error("relay: unhandled error", error);
      return errorResponse(500, "relay error. Try again.");
    }
  },

  async scheduled(event, env, ctx) {
    const summary = await runScheduledSweep(env, Date.now());
    console.log("relay sweep", JSON.stringify(summary));
  },
};
