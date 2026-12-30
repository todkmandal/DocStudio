// In-memory Cloudflare bindings for Node tests (Durable Object storage, R2, KV).
import { ShopRoom } from "../src/room.js";
import worker from "../src/worker.js";

export const ADMIN_TOKEN = "ADMIN_SECRET";

export class FakeStorage {
  constructor() {
    this.map = new Map();
    this.alarm = null;
  }

  async get(keyOrKeys) {
    if (Array.isArray(keyOrKeys)) return keyOrKeys.map((key) => clone(this.map.get(key)));
    if (typeof keyOrKeys === "object" && keyOrKeys !== null) {
      const out = {};
      for (const key of Object.keys(keyOrKeys)) out[key] = clone(this.map.get(key));
      return out;
    }
    return clone(this.map.get(keyOrKeys));
  }

  async put(keyOrEntries, value) {
    if (typeof keyOrEntries === "string") {
      this.map.set(keyOrEntries, clone(value));
      return;
    }
    for (const [key, entry] of Object.entries(keyOrEntries)) {
      this.map.set(key, clone(entry));
    }
  }

  async delete(keyOrKeys) {
    if (Array.isArray(keyOrKeys)) {
      let removed = 0;
      for (const key of keyOrKeys) if (this.map.delete(key)) removed++;
      return removed;
    }
    return this.map.delete(keyOrKeys);
  }

  async list({ prefix = "" } = {}) {
    const out = new Map();
    for (const key of [...this.map.keys()].sort()) {
      if (key.startsWith(prefix)) out.set(key, clone(this.map.get(key)));
    }
    return out;
  }

  async getAlarm() {
    return this.alarm;
  }

  async setAlarm(ts) {
    this.alarm = ts;
  }

  async deleteAlarm() {
    this.alarm = null;
  }
}

export class FakeBucket {
  constructor(clock) {
    this.objects = new Map();
    this.clock = clock ?? (() => Date.now());
    this.failPut = false;
    this.failDelete = false;
  }

  async put(key, value, options = {}) {
    if (this.failPut) throw new Error("R2 put failed");
    let bytes;
    if (value instanceof Uint8Array) bytes = value.slice();
    else if (value instanceof ArrayBuffer) bytes = new Uint8Array(value.slice(0));
    else if (typeof value === "string") bytes = new TextEncoder().encode(value);
    else throw new TypeError("unsupported R2 value");
    this.objects.set(key, {
      key,
      bytes,
      uploaded: new Date(this.clock()),
      httpMetadata: options.httpMetadata ?? {},
      customMetadata: options.customMetadata ?? {},
    });
  }

  async get(key) {
    const record = this.objects.get(key);
    if (!record) return null;
    return {
      key: record.key,
      size: record.bytes.byteLength,
      uploaded: record.uploaded,
      httpMetadata: record.httpMetadata,
      customMetadata: record.customMetadata,
      body: new Blob([record.bytes]).stream(),
      arrayBuffer: async () => record.bytes.slice().buffer,
    };
  }

  async delete(key) {
    if (this.failDelete) throw new Error("R2 delete failed");
    this.objects.delete(key);
  }

  async list({ prefix = "", cursor } = {}) {
    const objects = [...this.objects.values()]
      .filter((object) => object.key.startsWith(prefix))
      .sort((a, b) => a.key.localeCompare(b.key))
      .map((object) => ({ key: object.key, size: object.bytes.byteLength, uploaded: object.uploaded }));
    return { objects, truncated: false, cursor: undefined };
  }
}

export class FakeKV {
  constructor() {
    this.map = new Map();
  }

  async put(key, value) {
    this.map.set(key, String(value));
  }

  async get(key) {
    const value = this.map.get(key);
    return value === undefined ? null : value;
  }

  async delete(key) {
    this.map.delete(key);
  }

  async list({ prefix = "", cursor } = {}) {
    const keys = [...this.map.keys()]
      .filter((key) => key.startsWith(prefix))
      .sort()
      .map((name) => ({ name }));
    return { keys, list_complete: true, cursor: undefined };
  }
}

export class FakeNamespace {
  constructor(env) {
    this.env = env;
    this.rooms = new Map();
  }

  idFromName(name) {
    return { name: String(name), toString: () => String(name) };
  }

  roomFor(name) {
    let room = this.rooms.get(name);
    if (!room) {
      room = new ShopRoom({ storage: new FakeStorage() }, this.env);
      this.rooms.set(name, room);
    }
    return room;
  }

  get(id) {
    const room = this.roomFor(id.name);
    return {
      fetch: (input, init) => room.fetch(new Request(input, init)),
    };
  }
}

function clone(value) {
  if (value === undefined) return undefined;
  return structuredClone(value);
}

export function createTestEnv(options = {}) {
  let current = options.startAt ?? Date.parse("2026-12-29T10:00:00.000Z");
  const clock = {
    now: () => current,
    advance: (ms) => {
      current += ms;
      return current;
    },
    set: (ms) => {
      current = ms;
      return current;
    },
  };
  const env = {
    RELAY_ADMIN_TOKEN: ADMIN_TOKEN,
    RELAY_PUBLIC_URL: "https://relay.test",
    MAX_UPLOAD_BYTES: "262144",
    NOW: () => clock.now(),
    SHOPS_KV: new FakeKV(),
  };
  env.FILES = new FakeBucket(() => clock.now());
  env.SHOPS = new FakeNamespace(env);
  Object.assign(env, options.env ?? {});
  return { env, clock };
}

export async function callWorker(env, path, init = {}) {
  const request = new Request(`https://relay.test${path}`, init);
  return worker.fetch(request, env, {});
}

export function adminHeaders(extra = {}) {
  return { Authorization: `Bearer ${ADMIN_TOKEN}`, ...extra };
}

export function agentHeaders(shop, extra = {}) {
  return { Authorization: `Bearer ${shop.agentToken}`, ...extra };
}

export async function createShop(env, name = "Sharma Cyber Cafe") {
  const response = await callWorker(env, "/api/v1/shops", {
    method: "POST",
    headers: adminHeaders({ "Content-Type": "application/json" }),
    body: JSON.stringify({ name }),
  });
  if (response.status !== 201) throw new Error(`createShop failed: ${response.status} ${await response.text()}`);
  return (await response.json()).shop;
}

let counter = 0;
let idemCounter = 0;

export function samplePdf(tag = "doc") {
  counter++;
  const text =
    `%PDF-1.4\n% DocStudio relay test ${tag} #${counter}\n` +
    `1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n` +
    `2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n` +
    `3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] >>\nendobj\n` +
    `trailer\n<< /Root 1 0 R >>\n%%EOF\n`;
  return new TextEncoder().encode(text);
}

export function uploadInit(shop, pdf, options = {}) {
  const params = new URLSearchParams();
  params.set("code", options.code ?? shop.intakeCode);
  params.set("title", options.title ?? "Passport copy");
  params.set("copies", String(options.copies ?? 1));
  params.set("color", String(options.color ?? true));
  params.set("duplex", String(options.duplex ?? false));
  params.set("paper", options.paper ?? "A4");
  if (options.filename) params.set("filename", options.filename);
  const headers = {
    "Content-Type": "application/pdf",
    "X-File-Name": encodeURIComponent(options.filename ?? "passport.pdf"),
  };
  // Each call gets a fresh idempotency key unless the test pins one (or passes null).
  const idemKey = options.idemKey === undefined ? `idem-${++idemCounter}` : options.idemKey;
  if (idemKey !== null) headers["X-Idempotency-Key"] = idemKey;
  if (options.sha256) headers["X-Sha256"] = options.sha256;
  return {
    path: `/api/v1/shops/${shop.id}/jobs?${params.toString()}`,
    init: { method: "POST", headers, body: pdf },
  };
}

export async function uploadJob(env, shop, pdf, options = {}) {
  const { path, init } = uploadInit(shop, pdf, options);
  const response = await callWorker(env, path, init);
  const data = await response.json().catch(() => ({}));
  return { response, data };
}

export async function agentList(env, shop) {
  return callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs`, { headers: agentHeaders(shop) });
}

export async function agentClaim(env, shop, jobId) {
  return callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs/${jobId}/claim`, {
    method: "POST",
    headers: agentHeaders(shop),
  });
}

export async function agentDownload(env, shop, jobId) {
  return callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs/${jobId}/file`, {
    headers: agentHeaders(shop),
  });
}

export async function agentReport(env, shop, jobId, status, error = "") {
  return callWorker(env, `/api/v1/shops/${shop.id}/agent/jobs/${jobId}/status`, {
    method: "POST",
    headers: agentHeaders(shop, { "Content-Type": "application/json" }),
    body: JSON.stringify({ status, error }),
  });
}

export async function jobStatus(env, shop, jobId, receiptToken) {
  return callWorker(env, `/api/v1/shops/${shop.id}/jobs/${jobId}?receipt=${encodeURIComponent(receiptToken)}`);
}
