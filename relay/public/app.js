// DocStudio QR intake PWA. Pure helpers are exported for Node unit tests; the
// DOM wiring only runs in a browser.

import { formatBytes, imageFileToPdfBytes, isPdfBytes, sanitizePdfText } from "./pdf.js";

const MAX_COPIES = 99;
const POLL_INTERVAL_MS = 3000;
const TERMINAL = new Set(["done", "failed", "cancelled", "expired"]);
const ACCEPTED_IMAGE_TYPES = new Set(["image/jpeg", "image/png", "image/webp"]);
const IMAGE_CONTENT_TYPES = Object.freeze(["image/jpeg", "image/png", "image/webp"]);

// ------------------------------------------------------------ pure helpers

export function parseIntakeLocation(locationLike) {
  const pathname = String(locationLike?.pathname ?? "");
  const match = /^\/i\/([a-f0-9]{8,32})\/?$/.exec(pathname);
  if (!match) return null;
  const params = new URLSearchParams(locationLike?.search ?? "");
  const code = (params.get("c") ?? params.get("code") ?? "").trim().toUpperCase();
  if (!code) return null;
  return { shopId: match[1], code };
}

/** Shop branding shown on the intake page, carried in the QR link (?shop=&owner=&phone=&addr=&note=). */
export function shopDisplayFromSearch(search) {
  const params = new URLSearchParams(String(search ?? ""));
  const clean = (value, max) => sanitizePdfText(value ?? "", max).trim();
  const phone = clean(params.get("phone"), 24).replace(/[^0-9+ ]/g, "").trim();
  return {
    name: clean(params.get("shop") ?? params.get("name"), 80),
    owner: clean(params.get("owner"), 80),
    phone,
    address: clean(params.get("addr") ?? params.get("address"), 160),
    note: clean(params.get("note"), 200),
  };
}

export function shopInitials(name) {
  const clean = sanitizePdfText(name ?? "", 80).trim();
  if (!clean) return "DS";
  const parts = clean.split(/\s+/).filter(Boolean);
  const first = parts[0]?.[0] ?? "D";
  const second = parts.length > 1 ? parts[1][0] : (parts[0][1] ?? "S");
  return (first + second).toUpperCase();
}

export function clampCopies(value) {
  const parsed = Number.parseInt(value, 10);
  if (!Number.isFinite(parsed)) return 1;
  return Math.min(Math.max(parsed, 1), MAX_COPIES);
}

export function defaultTitleFromFile(fileName) {
  const base = String(fileName ?? "").split(/[\\/]/).pop() ?? "";
  const dot = base.lastIndexOf(".");
  const stem = dot >= 0 ? base.slice(0, dot) : base;
  const cleaned = sanitizePdfText(stem, 120).trim();
  return /[A-Za-z0-9]/.test(cleaned) ? cleaned : "Document";
}

export function buildJobUploadUrl(origin, shopId, code, options = {}) {
  const url = new URL(`/api/v1/shops/${shopId}/jobs`, origin);
  url.searchParams.set("code", code);
  url.searchParams.set("title", options.title ?? "Document");
  url.searchParams.set("copies", String(clampCopies(options.copies ?? 1)));
  url.searchParams.set("color", options.color === false ? "false" : "true");
  url.searchParams.set("duplex", options.duplex === true ? "true" : "false");
  url.searchParams.set("paper", options.paper ?? "A4");
  url.searchParams.set("filename", options.filename ?? "document.pdf");
  url.searchParams.set("source", options.source ?? "pwa");
  return url.toString();
}

/** URL for uploading a photo/PDF into the shop's Received files inbox. */
export function buildInboxUploadUrl(origin, shopId, code, options = {}) {
  const url = new URL(`/api/v1/shops/${shopId}/inbox`, origin);
  url.searchParams.set("code", code);
  url.searchParams.set("title", options.title ?? "Document");
  url.searchParams.set("source", options.source ?? "pwa");
  return url.toString();
}

/** Best content type for an accepted image file, based on MIME type then extension. */
export function imageContentType(file) {
  if (!file) return "";
  const type = String(file.type ?? "").toLowerCase();
  if (ACCEPTED_IMAGE_TYPES.has(type)) return type;
  const name = String(file.name ?? "").toLowerCase();
  if (/\.jpe?g$/.test(name)) return "image/jpeg";
  if (/\.png$/.test(name)) return "image/png";
  if (/\.webp$/.test(name)) return "image/webp";
  return "";
}

export function buildStatusUrl(origin, shopId, jobId, receiptToken) {
  const url = new URL(`/api/v1/shops/${shopId}/jobs/${encodeURIComponent(jobId)}`, origin);
  url.searchParams.set("receipt", receiptToken);
  return url.toString();
}

export function isRetryableStatus(status) {
  return status === 408 || status === 425 || status === 429 || status >= 500;
}

export function describeStatus(status, error = "") {
  switch (status) {
    case "queued":
      return {
        label: "In queue",
        detail: "Your document is waiting for the shop PC to pick it up.",
        tone: "pending",
      };
    case "printing":
      return {
        label: "Printing",
        detail: "Your document is printing at the shop.",
        tone: "pending",
      };
    case "done":
      return {
        label: "Printed",
        detail: "Your document has been printed. Please collect it at the counter.",
        tone: "ok",
      };
    case "failed":
      return {
        label: "Print failed",
        detail: error || "The shop PC could not print this document. Please show this screen to the shop staff.",
        tone: "error",
      };
    case "cancelled":
      return {
        label: "Cancelled",
        detail: error || "This job was cancelled.",
        tone: "error",
      };
    case "expired":
      return {
        label: "Expired",
        detail: "This job expired after 24 hours.",
        tone: "error",
      };
    default:
      return {
        label: "Unknown",
        detail: "Status is not available yet.",
        tone: "pending",
      };
  }
}

export function isAcceptedImage(file) {
  if (!file) return false;
  if (ACCEPTED_IMAGE_TYPES.has(String(file.type ?? "").toLowerCase())) return true;
  return /\.(jpe?g|png|webp)$/i.test(String(file.name ?? ""));
}

export function isAcceptedPdf(file) {
  if (!file) return false;
  if (String(file.type ?? "").toLowerCase() === "application/pdf") return true;
  return /\.pdf$/i.test(String(file.name ?? ""));
}

// ------------------------------------------------------------ browser app

function boot() {
  const $ = (id) => document.getElementById(id);
  const els = {
    shopName: $("shop-name"),
    shopHero: $("shop-hero"),
    shopInitials: $("shop-initials"),
    shopHeroName: $("shop-hero-name"),
    shopOwner: $("shop-owner"),
    shopAddress: $("shop-address"),
    shopPhoneLine: $("shop-phone-line"),
    shopNote: $("shop-note"),
    shopServices: $("shop-services"),
    callShopBtn: $("call-shop-btn"),
    intakeError: $("intake-error"),
    intakeErrorText: $("intake-error-text"),
    intakeContent: $("intake-content"),
    uploadCard: $("upload-card"),
    fileInput: $("file-input"),
    cameraInput: $("camera-input"),
    chooseBtn: $("choose-btn"),
    cameraBtn: $("camera-btn"),
    fileSummary: $("file-summary"),
    fileThumb: $("file-thumb"),
    filePdfBadge: $("file-pdf-badge"),
    fileName: $("file-name"),
    fileMeta: $("file-meta"),
    clearFileBtn: $("clear-file-btn"),
    titleInput: $("title-input"),
    paperSelect: $("paper-select"),
    copiesMinus: $("copies-minus"),
    copiesPlus: $("copies-plus"),
    copiesValue: $("copies-value"),
    colorToggle: $("color-toggle"),
    duplexToggle: $("duplex-toggle"),
    directPrintBtn: $("direct-print-btn"),
    formError: $("form-error"),
    uploadBtn: $("upload-btn"),
    limitsNote: $("limits-note"),
    progressCard: $("progress-card"),
    progressTitle: $("progress-title"),
    progressText: $("progress-text"),
    resultCard: $("result-card"),
    resultKicker: $("result-kicker"),
    resultTitle: $("result-title"),
    resultStatus: $("result-status"),
    resultDetail: $("result-detail"),
    resultError: $("result-error"),
    resultMetaList: $("result-meta-list"),
    resultReceipt: $("result-receipt"),
    resultMeta: $("result-meta"),
    resultFootnote: $("result-footnote"),
    cancelBtn: $("cancel-btn"),
    newJobBtn: $("new-job-btn"),
    offlineCard: $("offline-card"),
  };

  const location = parseIntakeLocation(window.location);
  if (!location) {
    els.intakeError.hidden = false;
    return;
  }
  const { shopId, code } = location;
  const receiptStorageKey = `docstudio.receipt.${shopId}`;
  const origin = window.location.origin;

  const state = {
    config: null,
    file: null,
    fileKind: "",
    contentType: "",
    fileBytes: null,
    fileName: "",
    previewUrl: "",
    pdfBytes: null,
    copies: 1,
    idemKey: "",
    printIdemKey: "",
    busy: false,
    result: null,
    pollTimer: null,
    terminal: false,
  };

  function showIntakeError(message) {
    els.intakeErrorText.textContent = message;
    els.intakeError.hidden = false;
    els.intakeContent.hidden = true;
  }

  function setFormError(message) {
    els.formError.textContent = message || "";
    els.formError.hidden = !message;
  }

  function setResultError(message) {
    els.resultError.textContent = message || "";
    els.resultError.hidden = !message;
  }

  function inboxLimit() {
    return state.config?.inbox?.maxBytes ?? state.config?.limits?.maxBytes ?? 25 * 1024 * 1024;
  }

  function updateUploadState() {
    const hasFile = Boolean(state.file);
    els.uploadBtn.disabled = state.busy || !hasFile;
    els.uploadBtn.textContent = state.busy ? "Sending…" : "Send to shop";
    els.directPrintBtn.disabled = state.busy || !hasFile;
    els.directPrintBtn.textContent = state.busy ? "Sending…" : "Send to PC print queue";
  }

  function resetIdempotency() {
    state.idemKey = "";
  }

  function resetPrintIdempotency() {
    state.printIdemKey = "";
  }

  function clearPreview() {
    if (state.previewUrl) {
      URL.revokeObjectURL(state.previewUrl);
      state.previewUrl = "";
    }
  }

  function clearFile() {
    state.file = null;
    state.fileKind = "";
    state.contentType = "";
    state.fileBytes = null;
    state.pdfBytes = null;
    state.fileName = "";
    clearPreview();
    els.fileInput.value = "";
    els.cameraInput.value = "";
    els.fileSummary.hidden = true;
    els.fileThumb.hidden = true;
    els.fileThumb.removeAttribute("src");
    resetIdempotency();
    resetPrintIdempotency();
    setFormError("");
    updateUploadState();
  }

  function showFileSummary({ fileName, label, bytes, isImage, previewUrl }) {
    els.fileName.textContent = label;
    els.fileMeta.textContent = `${formatBytes(bytes)} · ${fileName}`;
    els.filePdfBadge.hidden = isImage;
    els.fileThumb.hidden = !isImage;
    if (isImage && previewUrl) {
      els.fileThumb.src = previewUrl;
    } else {
      els.fileThumb.removeAttribute("src");
    }
    els.fileSummary.hidden = false;
  }

  async function handleFile(file) {
    if (!file) return;
    setFormError("");
    const config = state.config;
    if (!config) return;
    if (!isAcceptedPdf(file) && !isAcceptedImage(file)) {
      setFormError("Choose a PDF or a photo (JPG, PNG or WebP).");
      return;
    }
    clearFile();
    state.busy = true;
    updateUploadState();
    try {
      const limit = inboxLimit();
      if (isAcceptedPdf(file)) {
        if (file.size > limit) {
          throw new Error(`This PDF is ${formatBytes(file.size)}. The limit is ${formatBytes(limit)}.`);
        }
        const bytes = new Uint8Array(await file.arrayBuffer());
        if (!isPdfBytes(bytes)) throw new Error("This file is not a valid PDF document.");
        state.file = file;
        state.fileKind = "pdf";
        state.contentType = "application/pdf";
        state.fileBytes = bytes;
        state.fileName = sanitizePdfText(String(file.name ?? "").replace(/\.pdf$/i, ""), 80).replace(/^$/, "document") + ".pdf";
        state.pdfBytes = bytes;
        const title = defaultTitleFromFile(file.name);
        els.titleInput.value = title;
        showFileSummary({ fileName: state.fileName, label: file.name || state.fileName, bytes: bytes.byteLength, isImage: false, previewUrl: "" });
      } else {
        if (file.size > limit) {
          throw new Error(`This photo is ${formatBytes(file.size)}. The limit is ${formatBytes(limit)}.`);
        }
        const bytes = new Uint8Array(await file.arrayBuffer());
        state.file = file;
        state.fileKind = "image";
        state.contentType = imageContentType(file) || "image/jpeg";
        state.fileBytes = bytes;
        const ext = { "image/jpeg": "jpg", "image/png": "png", "image/webp": "webp" }[state.contentType] || "jpg";
        const base = (file.name || `photo-${Date.now()}`).replace(/\.[A-Za-z0-9]{1,8}$/, "").trim() || "photo";
        state.fileName = `${base}.${ext}`;
        const title = defaultTitleFromFile(file.name) || "Photo";
        els.titleInput.value = title === "Document" ? "Photo" : title;
        let previewUrl = "";
        try {
          previewUrl = URL.createObjectURL(file);
        } catch {
          previewUrl = "";
        }
        state.previewUrl = previewUrl;
        showFileSummary({ fileName: state.fileName, label: file.name || state.fileName, bytes: bytes.byteLength, isImage: true, previewUrl });
      }
      els.fileMeta.textContent = `${formatBytes(state.fileBytes.byteLength)} · ready to send`;
    } catch (error) {
      clearFile();
      setFormError(error?.message || "Could not read that file.");
    } finally {
      state.busy = false;
      updateUploadState();
    }
  }

  async function readError(response, fallback) {
    try {
      const data = await response.json();
      if (data && typeof data.error === "string" && data.error.trim()) return data.error.trim();
    } catch {
      // not JSON
    }
    return fallback;
  }

  function sleep(ms) {
    return new Promise((resolve) => setTimeout(resolve, ms));
  }

  async function uploadInboxWithRetry() {
    const title = sanitizePdfText(els.titleInput.value, 120) || (state.fileKind === "image" ? "Photo" : "Document");
    const url = buildInboxUploadUrl(origin, shopId, code, { title, source: "pwa" });
    const attempts = 3;
    let lastError = "Upload failed. Check your internet connection and try again.";
    for (let attempt = 1; attempt <= attempts; attempt++) {
      els.progressText.textContent =
        attempt === 1 ? "Sending your file to the shop's Received files…" : `Connection problem, retrying (${attempt} of ${attempts})…`;
      try {
        const response = await fetch(url, {
          method: "POST",
          headers: {
            "Content-Type": state.contentType,
            "X-Idempotency-Key": state.idemKey,
            "X-File-Name": encodeURIComponent(state.fileName),
          },
          body: state.fileBytes,
        });
        if (response.ok) {
          const data = await response.json();
          if (!data?.item?.id) throw new Error("Unexpected response from the relay.");
          return data;
        }
        const message = await readError(response, `Upload failed (HTTP ${response.status}).`);
        lastError = message;
        if (!isRetryableStatus(response.status) || attempt === attempts) {
          const error = new Error(message);
          error.userFacing = true;
          throw error;
        }
      } catch (error) {
        if (error?.userFacing) throw error;
        lastError = "Could not reach the relay. Check your internet connection and try again.";
      }
      await sleep(900 * attempt);
    }
    const error = new Error(lastError);
    error.userFacing = true;
    throw error;
  }

  async function uploadPrintJobWithRetry() {
    let pdfBytes = state.pdfBytes;
    if (state.fileKind === "image") {
      els.progressText.textContent = "Preparing PDF for the print queue…";
      const title = sanitizePdfText(els.titleInput.value, 120) || "Photo";
      pdfBytes = await imageFileToPdfBytes(state.file, { title });
    }
    const options = {
      title: sanitizePdfText(els.titleInput.value, 120) || "Document",
      copies: state.copies,
      color: els.colorToggle.checked,
      duplex: els.duplexToggle.checked,
      paper: els.paperSelect.value,
      filename: state.fileKind === "image" ? state.fileName.replace(/\.[^.]+$/, "") + ".pdf" : state.fileName,
      source: "pwa",
    };
    const url = buildJobUploadUrl(origin, shopId, code, options);
    const attempts = 3;
    let lastError = "Upload failed. Check your internet connection and try again.";
    for (let attempt = 1; attempt <= attempts; attempt++) {
      els.progressText.textContent =
        attempt === 1 ? "Sending your document to the shop's print queue…" : `Connection problem, retrying (${attempt} of ${attempts})…`;
      try {
        const response = await fetch(url, {
          method: "POST",
          headers: {
            "Content-Type": "application/pdf",
            "X-Idempotency-Key": state.printIdemKey,
            "X-File-Name": encodeURIComponent(options.filename),
          },
          body: pdfBytes,
        });
        if (response.ok) {
          const data = await response.json();
          if (!data?.job?.id || !data?.receiptToken) throw new Error("Unexpected response from the relay.");
          return data;
        }
        const message = await readError(response, `Upload failed (HTTP ${response.status}).`);
        lastError = message;
        if (!isRetryableStatus(response.status) || attempt === attempts) {
          const error = new Error(message);
          error.userFacing = true;
          throw error;
        }
      } catch (error) {
        if (error?.userFacing) throw error;
        lastError = "Could not reach the relay. Check your internet connection and try again.";
      }
      await sleep(900 * attempt);
    }
    const error = new Error(lastError);
    error.userFacing = true;
    throw error;
  }

  function beginUpload(title, text) {
    els.uploadCard.hidden = true;
    els.resultCard.hidden = true;
    els.progressCard.hidden = false;
    els.progressTitle.textContent = title;
    els.progressText.textContent = text;
  }

  async function submitInbox() {
    if (state.busy || !state.file) return;
    setFormError("");
    if (!state.idemKey) {
      state.idemKey = typeof crypto.randomUUID === "function"
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
    }
    state.busy = true;
    updateUploadState();
    beginUpload("Sending…", "Sending your file to the shop's Received files…");
    try {
      const data = await uploadInboxWithRetry();
      state.busy = false;
      els.progressCard.hidden = true;
      showInboxResult(data.item, data.deduplicated);
    } catch (error) {
      state.busy = false;
      els.progressCard.hidden = true;
      els.uploadCard.hidden = false;
      updateUploadState();
      setFormError(error?.message || "Upload failed. Try again.");
    }
  }

  async function submitDirectPrint() {
    if (state.busy || !state.file) return;
    setFormError("");
    if (!state.printIdemKey) {
      state.printIdemKey = typeof crypto.randomUUID === "function"
        ? crypto.randomUUID()
        : `${Date.now()}-${Math.random().toString(16).slice(2)}`;
    }
    state.busy = true;
    updateUploadState();
    beginUpload("Uploading…", "Sending your document to the shop's print queue…");
    try {
      const data = await uploadPrintJobWithRetry();
      state.busy = false;
      els.progressCard.hidden = true;
      showPrintResult(data.job, data.receiptToken);
    } catch (error) {
      state.busy = false;
      els.progressCard.hidden = true;
      els.uploadCard.hidden = false;
      updateUploadState();
      setFormError(error?.message || "Upload failed. Try again.");
    }
  }

  function showInboxResult(item, deduplicated = false) {
    stopPolling();
    state.result = { mode: "inbox", item };
    state.terminal = true;
    const kind = item.kind === "pdf" ? "PDF document" : "Photo";
    els.resultKicker.textContent = "Received files";
    els.resultTitle.textContent = item.title || item.fileName || "File";
    els.resultStatus.textContent = deduplicated ? "Already sent" : "Received";
    els.resultStatus.dataset.tone = "ok";
    els.resultDetail.textContent =
      `${kind} · ${item.fileName} · ${formatBytes(item.bytes)}. ` +
      "The shop has received your file and can edit, print, share or export it.";
    els.resultMetaList.hidden = true;
    els.cancelBtn.hidden = true;
    els.resultFootnote.hidden = false;
    els.resultFootnote.textContent =
      `Reference #${String(item.id).slice(0, 8).toUpperCase()}. Files are removed from the relay automatically within 24 hours.`;
    setResultError("");
    els.progressCard.hidden = true;
    els.uploadCard.hidden = true;
    els.resultCard.hidden = false;
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  // ------------------------------------------------------------ direct print (PC agent queue)

  function rememberReceipt(jobId, receiptToken) {
    try {
      sessionStorage.setItem(receiptStorageKey, JSON.stringify({ jobId, receiptToken }));
    } catch {
      // private mode or storage disabled
    }
  }

  function forgetReceipt() {
    try {
      sessionStorage.removeItem(receiptStorageKey);
    } catch {
      // ignore
    }
  }

  function renderPrintResult(job, errorMessage = "") {
    const info = describeStatus(job.status, job.error);
    els.resultKicker.textContent = "Print job";
    els.resultTitle.textContent = job.title || "Document";
    els.resultStatus.textContent = info.label;
    els.resultStatus.dataset.tone = info.tone;
    els.resultDetail.textContent = info.detail;
    els.resultError.hidden = !errorMessage;
    els.resultError.textContent = errorMessage;
    const copiesText = job.copies === 1 ? "1 copy" : `${job.copies} copies`;
    els.resultMeta.textContent = [
      copiesText,
      job.color ? "Colour" : "Black & white",
      job.duplex ? "Double-sided" : "Single-sided",
      job.paper,
    ].join(" · ");
    els.resultReceipt.textContent = `#${String(job.id).slice(0, 8).toUpperCase()}`;
    els.resultMetaList.hidden = false;
    els.cancelBtn.hidden = job.status !== "queued";
    els.cancelBtn.disabled = state.busy;
    els.resultFootnote.hidden = false;
    els.resultFootnote.textContent =
      "Keep the receipt code to check the status. The file is removed from the relay after printing or within 24 hours.";
    state.terminal = TERMINAL.has(job.status);
  }

  function stopPolling() {
    if (state.pollTimer) {
      clearTimeout(state.pollTimer);
      state.pollTimer = null;
    }
  }

  function schedulePoll(delay = POLL_INTERVAL_MS) {
    stopPolling();
    if (state.terminal || !state.result || state.result.mode !== "print") return;
    state.pollTimer = setTimeout(pollStatus, delay);
  }

  async function pollStatus() {
    const result = state.result;
    if (!result || result.mode !== "print") return;
    try {
      const url = buildStatusUrl(origin, shopId, result.job.id, result.receiptToken);
      const response = await fetch(url, { headers: { Accept: "application/json" } });
      if (response.status === 404) {
        state.terminal = true;
        renderPrintResult({ ...result.job, status: "expired" });
        forgetReceipt();
        return;
      }
      if (!response.ok) throw new Error(`HTTP ${response.status}`);
      const data = await response.json();
      if (data?.job) {
        result.job = data.job;
        renderPrintResult(data.job);
        if (state.terminal) {
          forgetReceipt();
          return;
        }
      }
    } catch {
      // Offline: keep the last known state and try again.
    }
    schedulePoll();
  }

  function showPrintResult(job, receiptToken) {
    state.result = { mode: "print", job, receiptToken };
    state.terminal = TERMINAL.has(job.status);
    rememberReceipt(job.id, receiptToken);
    els.progressCard.hidden = true;
    els.uploadCard.hidden = true;
    els.resultCard.hidden = false;
    renderPrintResult(job);
    setResultError("");
    window.scrollTo({ top: 0, behavior: "smooth" });
    if (state.terminal) forgetReceipt();
    schedulePoll(1200);
  }

  function resetToForm() {
    stopPolling();
    state.result = null;
    state.terminal = false;
    forgetReceipt();
    setResultError("");
    els.resultCard.hidden = true;
    els.uploadCard.hidden = false;
    clearFile();
    window.scrollTo({ top: 0, behavior: "smooth" });
  }

  async function cancelJob() {
    const result = state.result;
    if (!result || result.mode !== "print" || state.busy) return;
    state.busy = true;
    setResultError("");
    renderPrintResult(result.job);
    try {
      const cancelUrl = new URL(`/api/v1/shops/${shopId}/jobs/${encodeURIComponent(result.job.id)}/cancel`, origin);
      cancelUrl.searchParams.set("receipt", result.receiptToken);
      const response = await fetch(cancelUrl.toString(), { method: "POST" });
      const data = await response.json().catch(() => ({}));
      if (response.ok && data?.job) {
        result.job = data.job;
        renderPrintResult(data.job);
        if (state.terminal) forgetReceipt();
      } else {
        if (data?.job) {
          result.job = data.job;
          renderPrintResult(data.job);
        }
        setResultError(data?.error || "This job could not be cancelled.");
      }
    } catch {
      setResultError("Could not reach the relay. Try again.");
    } finally {
      state.busy = false;
      els.cancelBtn.disabled = false;
      if (!state.terminal) schedulePoll();
    }
  }

  function selectCopies(next) {
    state.copies = clampCopies(next);
    els.copiesValue.textContent = String(state.copies);
    resetPrintIdempotency();
  }

  function bindEvents() {
    els.chooseBtn.addEventListener("click", () => els.fileInput.click());
    els.cameraBtn.addEventListener("click", () => els.cameraInput.click());
    els.fileInput.addEventListener("change", () => handleFile(els.fileInput.files?.[0]));
    els.cameraInput.addEventListener("change", () => handleFile(els.cameraInput.files?.[0]));
    els.clearFileBtn.addEventListener("click", () => {
      if (!state.busy) clearFile();
    });
    els.copiesMinus.addEventListener("click", () => {
      if (!state.busy) selectCopies(state.copies - 1);
    });
    els.copiesPlus.addEventListener("click", () => {
      if (!state.busy) selectCopies(state.copies + 1);
    });
    els.titleInput.addEventListener("input", () => {
      resetIdempotency();
      resetPrintIdempotency();
    });
    els.paperSelect.addEventListener("change", resetPrintIdempotency);
    els.colorToggle.addEventListener("change", resetPrintIdempotency);
    els.duplexToggle.addEventListener("change", resetPrintIdempotency);
    els.uploadBtn.addEventListener("click", submitInbox);
    els.directPrintBtn.addEventListener("click", submitDirectPrint);
    els.cancelBtn.addEventListener("click", cancelJob);
    els.newJobBtn.addEventListener("click", resetToForm);
    window.addEventListener("offline", () => {
      els.offlineCard.hidden = false;
    });
    window.addEventListener("online", () => {
      els.offlineCard.hidden = true;
    });
  }

  async function restoreReceipt() {
    let saved = null;
    try {
      const raw = sessionStorage.getItem(receiptStorageKey);
      if (raw) saved = JSON.parse(raw);
    } catch {
      saved = null;
    }
    if (!saved?.jobId || !saved?.receiptToken) return false;
    try {
      const url = buildStatusUrl(origin, shopId, saved.jobId, saved.receiptToken);
      const response = await fetch(url, { headers: { Accept: "application/json" } });
      if (!response.ok) {
        forgetReceipt();
        return false;
      }
      const data = await response.json();
      if (!data?.job) return false;
      showPrintResult(data.job, saved.receiptToken);
      return true;
    } catch {
      return false;
    }
  }

  function initAds() {
    try {
      if (!Array.isArray(window.adsbygoogle)) window.adsbygoogle = [];
      document.querySelectorAll("ins.adsbygoogle").forEach(() => {
        try { window.adsbygoogle.push({}); } catch { /* ignore ad errors */ }
      });
    } catch { /* ads must never break the intake flow */ }
  }

  function applyShopBranding(config) {
    const display = shopDisplayFromSearch(window.location.search);
    const name = display.name || config?.shop?.name || "Send files to shop";
    els.shopName.textContent = name;
    if (!els.shopHero) return;
    els.shopHero.hidden = false;
    if (els.shopInitials) els.shopInitials.textContent = shopInitials(name);
    if (els.shopHeroName) els.shopHeroName.textContent = name;
    if (els.shopOwner) {
      els.shopOwner.hidden = !display.owner;
      els.shopOwner.textContent = display.owner ? `Proprietor: ${display.owner}` : "";
    }
    if (els.shopPhoneLine) {
      els.shopPhoneLine.hidden = !display.phone;
      els.shopPhoneLine.textContent = display.phone ? `☎ ${display.phone}` : "";
    }
    if (els.callShopBtn) {
      const digits = display.phone.replace(/[^0-9+]/g, "");
      els.callShopBtn.hidden = !digits;
      els.callShopBtn.href = digits ? `tel:${digits}` : "#";
    }
    if (els.shopAddress) {
      els.shopAddress.hidden = !display.address;
      els.shopAddress.textContent = display.address ? `📍 ${display.address}` : "";
    }
    if (els.shopNote) {
      els.shopNote.hidden = !display.note;
      els.shopNote.textContent = display.note;
    }
    if (els.shopServices) els.shopServices.hidden = false;
    document.title = `${name} · Send files`;
  }

  async function start() {
    try {
      const response = await fetch(
        `/api/v1/shops/${shopId}/intake?code=${encodeURIComponent(code)}`,
        { headers: { Accept: "application/json" } },
      );
      if (!response.ok) {
        showIntakeError(
          response.status === 403
            ? "This QR code is not valid for this shop. Please scan the latest QR code at the counter."
            : "The shop relay is not reachable right now. Please try again in a moment.",
        );
        return;
      }
      const config = await response.json();
      state.config = config;
      applyShopBranding(config);
      const inboxMax = config.inbox?.maxBytes ?? config.limits?.maxBytes;
      els.limitsNote.textContent = `Photo or PDF up to ${formatBytes(inboxMax ?? 25 * 1024 * 1024)}. Files are deleted automatically within ${config.limits?.retentionHours ?? 24} hours.`;
      els.intakeContent.hidden = false;
      bindEvents();
      updateUploadState();
      els.offlineCard.hidden = navigator.onLine !== false;
      initAds();
      await restoreReceipt();
    } catch {
      showIntakeError("Could not connect to the shop relay. Check your internet connection and reload this page.");
    }
  }

  start().catch(() => {
    showIntakeError("Something went wrong while opening this page. Please reload.");
  });

  if ("serviceWorker" in navigator) {
    window.addEventListener("load", () => {
      navigator.serviceWorker.register("/sw.js").catch(() => {});
    });
  }
}

if (typeof document !== "undefined" && typeof window !== "undefined") {
  boot();
}
