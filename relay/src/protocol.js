// Shared constants, parsing and id helpers for the DocStudio relay Worker and
// Durable Object. Kept dependency-free so it runs in Workers and Node tests.

export const SERVICE = "docstudio-relay";
export const PROTOCOL = 1;
export const VERSION = "0.1.0";

/** How long a job and its PDF may exist on the relay. */
export const RETENTION_MS = 24 * 60 * 60 * 1000;
/** How long an agent may hold a claimed job before the relay requeues it. */
export const LEASE_MS = 2 * 60 * 1000;
/** Identical, still-pending uploads inside this window collapse into one job. */
export const DEDUPE_WINDOW_MS = 5 * 60 * 1000;
export const MAX_COPIES = 99;
export const MAX_TITLE_LENGTH = 120;
export const MAX_FILENAME_LENGTH = 160;
export const MAX_ERROR_LENGTH = 400;
export const MAX_IDEMPOTENCY_LENGTH = 120;
export const MAX_PDF_BYTES = 25 * 1024 * 1024;
export const MAX_JOBS_PER_SHOP = 500;
export const MAX_INBOX_PER_SHOP = 100;
export const DEFAULT_TITLE = "Document";

/** File types accepted into the shop's Received files inbox (QR intake). */
export const INBOX_IMAGE_TYPES = Object.freeze(["image/jpeg", "image/png", "image/webp"]);
export const INBOX_CONTENT_TYPES = Object.freeze(["application/pdf", ...INBOX_IMAGE_TYPES]);

export const INBOX_KIND = Object.freeze({
  PDF: "pdf",
  IMAGE: "image",
});

export const JOB_STATUS = Object.freeze({
  QUEUED: "queued",
  PRINTING: "printing",
  DONE: "done",
  FAILED: "failed",
  CANCELLED: "cancelled",
  EXPIRED: "expired",
});

export const TERMINAL_STATUSES = new Set([
  JOB_STATUS.DONE,
  JOB_STATUS.FAILED,
  JOB_STATUS.CANCELLED,
  JOB_STATUS.EXPIRED,
]);

/** Statuses an agent may report through the status endpoint. */
export const AGENT_REPORT_STATUSES = new Set([
  JOB_STATUS.DONE,
  JOB_STATUS.FAILED,
  JOB_STATUS.CANCELLED,
]);

export const PAPERS = Object.freeze(["A3", "A4", "A5", "Letter", "Legal", "Custom"]);
export const ALLOWED_PAPERS = new Set(PAPERS);
export const PDF_CONTENT_TYPE = "application/pdf";
export const PDF_MAGIC = [0x25, 0x50, 0x44, 0x46, 0x2d]; // "%PDF-"

export class RelayHttpError extends Error {
  /**
   * @param {number} status
   * @param {string} message
   */
  constructor(status, message) {
    super(message);
    this.name = "RelayHttpError";
    this.status = status;
  }
}

export function jsonResponse(body, status = 200, extraHeaders = {}) {
  const headers = new Headers(extraHeaders);
  if (!headers.has("Content-Type")) headers.set("Content-Type", "application/json; charset=utf-8");
  headers.set("Cache-Control", "no-store");
  return new Response(JSON.stringify(body), { status, headers });
}

export function errorResponse(status, message, extraHeaders = {}) {
  return jsonResponse({ error: message }, status, extraHeaders);
}

/** Constant-time string comparison (length is allowed to leak). */
export function safeEqual(a, b) {
  const left = String(a ?? "");
  const right = String(b ?? "");
  let diff = left.length ^ right.length;
  const max = Math.max(left.length, right.length);
  for (let i = 0; i < max; i++) {
    diff |= (left.charCodeAt(i) || 0) ^ (right.charCodeAt(i) || 0);
  }
  return diff === 0;
}

export function hex(buffer) {
  const bytes = buffer instanceof Uint8Array ? buffer : new Uint8Array(buffer);
  let out = "";
  for (const byte of bytes) out += byte.toString(16).padStart(2, "0");
  return out;
}

/** Cryptographically random lowercase hex token of `bytes` bytes. */
export function randomToken(bytes = 16) {
  const data = new Uint8Array(bytes);
  crypto.getRandomValues(data);
  return hex(data);
}

const INTAKE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";

/** Short, human-readable pairing code shown in QR links (32^8 ≈ 2^40). */
export function intakeCode(length = 8) {
  const data = new Uint8Array(length);
  crypto.getRandomValues(data);
  let out = "";
  for (const value of data) out += INTAKE_ALPHABET[value % INTAKE_ALPHABET.length];
  return out;
}

export async function sha256Hex(bytes) {
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return hex(digest);
}

export function hasPdfMagic(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length < PDF_MAGIC.length) return false;
  for (let i = 0; i < PDF_MAGIC.length; i++) {
    if (bytes[i] !== PDF_MAGIC[i]) return false;
  }
  return true;
}

function startsWithBytes(bytes, signature, offset = 0) {
  if (!(bytes instanceof Uint8Array) || bytes.length < offset + signature.length) return false;
  for (let i = 0; i < signature.length; i++) {
    if (bytes[offset + i] !== signature[i]) return false;
  }
  return true;
}

export function hasJpegMagic(bytes) {
  return startsWithBytes(bytes, [0xff, 0xd8, 0xff]);
}

export function hasPngMagic(bytes) {
  return startsWithBytes(bytes, [0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
}

export function hasWebpMagic(bytes) {
  return (
    startsWithBytes(bytes, [0x52, 0x49, 0x46, 0x46]) &&
    startsWithBytes(bytes, [0x57, 0x45, 0x42, 0x50], 8)
  );
}

/** Detects a supported inbox file type from its bytes. Returns "" if unsupported. */
export function sniffInboxContentType(bytes) {
  if (hasPdfMagic(bytes)) return PDF_CONTENT_TYPE;
  if (hasJpegMagic(bytes)) return "image/jpeg";
  if (hasPngMagic(bytes)) return "image/png";
  if (hasWebpMagic(bytes)) return "image/webp";
  return "";
}

export function inboxKindFor(contentType) {
  return contentType === PDF_CONTENT_TYPE ? INBOX_KIND.PDF : INBOX_KIND.IMAGE;
}

export function inboxExtension(contentType) {
  switch (contentType) {
    case PDF_CONTENT_TYPE:
      return ".pdf";
    case "image/jpeg":
      return ".jpg";
    case "image/png":
      return ".png";
    case "image/webp":
      return ".webp";
    default:
      return ".bin";
  }
}

/** Cleans an uploaded file name and forces an extension matching its detected type. */
export function cleanInboxFileName(value, contentType) {
  let name = typeof value === "string" ? value : "";
  try {
    name = decodeURIComponent(name);
  } catch {
    // Not percent-encoded; use as-is.
  }
  const parts = name.split(/[\\/]/);
  name = parts[parts.length - 1] || "";
  // eslint-disable-next-line no-control-regex
  name = name.replace(/[\u0000-\u001f\u007f<>:"|?*]/g, "_").replace(/\s+/g, " ").trim();
  name = name.replace(/\.[A-Za-z0-9]{1,8}$/, "");
  if (!name || name === "." || name === "..") {
    name = contentType === PDF_CONTENT_TYPE ? "document" : "photo";
  }
  const ext = inboxExtension(contentType);
  const maxStem = MAX_FILENAME_LENGTH - ext.length;
  if (name.length > maxStem) name = name.slice(0, maxStem).trim();
  return name + ext;
}

/** Public view of a Received-files inbox item (never exposes storage keys or tokens). */
export function publicInboxItem(item) {
  if (!item) return null;
  return {
    id: item.id,
    shopId: item.shopId,
    title: item.title,
    fileName: item.fileName,
    contentType: item.contentType,
    kind: item.kind,
    bytes: item.bytes,
    sha256: item.sha256,
    source: item.source,
    createdAt: item.createdAt,
    expiresAt: item.expiresAt,
  };
}

/** Strips control characters and collapses whitespace. */
export function cleanText(value, maxLength, fallback = "") {
  if (typeof value !== "string") return fallback;
  let out = "";
  for (const ch of value) {
    const code = ch.codePointAt(0);
    if (code < 0x20 || code === 0x7f) {
      // Control characters separate words instead of gluing them together.
      out += " ";
      continue;
    }
    out += ch;
  }
  out = out.replace(/\s+/g, " ").trim();
  if (out.length > maxLength) out = out.slice(0, maxLength).trim();
  return out || fallback;
}

/** Cleans an uploaded file name, keeping only its base name. */
export function cleanFileName(value) {
  let name = typeof value === "string" ? value : "";
  try {
    name = decodeURIComponent(name);
  } catch {
    // Not percent-encoded; use as-is.
  }
  const parts = name.split(/[\\/]/);
  name = parts[parts.length - 1] || "";
  // eslint-disable-next-line no-control-regex
  name = name.replace(/[\u0000-\u001f\u007f<>:"|?*]/g, "_").replace(/\s+/g, " ").trim();
  if (name.length > MAX_FILENAME_LENGTH) {
    const dot = name.lastIndexOf(".");
    const ext = dot > 0 && name.length - dot <= 8 ? name.slice(dot) : "";
    name = name.slice(0, MAX_FILENAME_LENGTH - ext.length).trim() + ext;
  }
  if (!name || name === "." || name === "..") name = "document.pdf";
  if (!/\.pdf$/i.test(name)) name += ".pdf";
  return name;
}

function parseBool(value, fallback) {
  if (value === null || value === undefined || value === "") return fallback;
  const text = String(value).trim().toLowerCase();
  if (["1", "true", "yes", "on"].includes(text)) return true;
  if (["0", "false", "no", "off"].includes(text)) return false;
  return fallback;
}

/** Extracts and clamps print options from a query string. */
export function parseJobOptions(searchParams) {
  const rawCopies = Number.parseInt(searchParams.get("copies") ?? "1", 10);
  const copies = Number.isFinite(rawCopies) ? Math.min(Math.max(rawCopies, 1), MAX_COPIES) : 1;
  const rawPaper = (searchParams.get("paper") ?? "A4").trim();
  const paper = PAPERS.find((p) => p.toLowerCase() === rawPaper.toLowerCase()) ?? "A4";
  const rawTitle = searchParams.get("title") ?? "";
  const title = cleanText(rawTitle, MAX_TITLE_LENGTH, DEFAULT_TITLE);
  return {
    title,
    copies,
    color: parseBool(searchParams.get("color"), true),
    duplex: parseBool(searchParams.get("duplex"), false),
    paper,
  };
}

/** Normalises the X-Idempotency-Key header; returns "" when absent/invalid. */
export function cleanIdempotencyKey(value) {
  if (typeof value !== "string") return "";
  const key = value.trim();
  if (!key) return "";
  if (key.length > MAX_IDEMPOTENCY_LENGTH) return key.slice(0, MAX_IDEMPOTENCY_LENGTH);
  if (!/^[A-Za-z0-9_.:-]+$/.test(key)) return "";
  return key;
}

/** Hash key used to detect identical uploads while the first one is pending. */
export function dedupeHashKey(sha256, options) {
  return [
    sha256,
    options.copies,
    options.color ? "c" : "m",
    options.duplex ? "d" : "s",
    options.paper,
    options.title.toLowerCase(),
  ].join("|");
}

export function isTerminal(status) {
  return TERMINAL_STATUSES.has(status);
}

/** Public view of a job (never exposes storage keys, idempotency keys or tokens). */
export function publicJob(job) {
  if (!job) return null;
  return {
    id: job.id,
    shopId: job.shopId,
    title: job.title,
    fileName: job.fileName,
    bytes: job.bytes,
    sha256: job.sha256,
    copies: job.copies,
    color: job.color,
    duplex: job.duplex,
    paper: job.paper,
    status: job.status,
    error: job.error ?? "",
    source: job.source,
    attempts: job.attempts,
    createdAt: job.createdAt,
    updatedAt: job.updatedAt,
    expiresAt: job.expiresAt,
  };
}

/** Validates a shop id path segment. */
export function isValidShopId(value) {
  return typeof value === "string" && /^[a-f0-9]{8,32}$/.test(value);
}

export function bearerToken(request) {
  const header = request.headers.get("Authorization") ?? "";
  const match = /^Bearer\s+(.+)$/i.exec(header.trim());
  return match ? match[1].trim() : "";
}
