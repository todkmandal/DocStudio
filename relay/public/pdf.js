// Pure PDF helpers for the PWA. `buildImagePdf` is dependency-free and runs in
// both the browser and Node (unit tests); `imageFileToPdfBytes` is browser-only
// and converts a photo to a single-page A4 PDF using a canvas.

export const PDF_MAGIC = Object.freeze([0x25, 0x50, 0x44, 0x46, 0x2d]); // "%PDF-"
export const A4_WIDTH_PT = 595.28;
export const A4_HEIGHT_PT = 841.89;
export const DEFAULT_MARGIN_PT = 28.35; // 10 mm

export function isPdfBytes(bytes) {
  if (!(bytes instanceof Uint8Array) || bytes.length < PDF_MAGIC.length) return false;
  for (let i = 0; i < PDF_MAGIC.length; i++) {
    if (bytes[i] !== PDF_MAGIC[i]) return false;
  }
  return true;
}

export function formatBytes(bytes) {
  if (!Number.isFinite(bytes) || bytes < 0) return "";
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(bytes < 10240 ? 1 : 0)} KB`;
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`;
}

/** Formats a number for PDF content streams: max 3 decimals, no trailing zeros. */
export function pdfNumber(value) {
  const rounded = Math.round(value * 1000) / 1000;
  return Object.is(rounded, -0) ? "0" : String(rounded);
}

/** Keeps printable ASCII only so the PDF string is always valid. */
export function sanitizePdfText(value, maxLength = 120) {
  let out = "";
  for (const ch of String(value ?? "")) {
    const code = ch.codePointAt(0);
    if (code >= 0x20 && code <= 0x7e) out += ch;
    else if (code === 0x09 || code === 0x0a || code === 0x0d) out += " ";
  }
  out = out.replace(/\s+/g, " ").trim();
  if (out.length > maxLength) out = out.slice(0, maxLength).trim();
  return out;
}

function escapePdfString(text) {
  return text.replace(/\\/g, "\\\\").replace(/\(/g, "\\(").replace(/\)/g, "\\)");
}

function pdfDate(date) {
  const d = date instanceof Date && !Number.isNaN(date.getTime()) ? date : new Date();
  const pad = (n, width = 2) => String(n).padStart(width, "0");
  return (
    "D:" +
    d.getUTCFullYear() +
    pad(d.getUTCMonth() + 1) +
    pad(d.getUTCDate()) +
    pad(d.getUTCHours()) +
    pad(d.getUTCMinutes()) +
    pad(d.getUTCSeconds()) +
    "Z"
  );
}

const encoder = new TextEncoder();

function utf8(text) {
  return encoder.encode(text);
}

function concatBytes(chunks) {
  let total = 0;
  for (const chunk of chunks) total += chunk.length;
  const out = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    out.set(chunk, offset);
    offset += chunk.length;
  }
  return out;
}

/**
 * Builds a single-page PDF that embeds one baseline JPEG at its natural aspect
 * ratio, centered on the page (A4 portrait by default).
 *
 * @param {object} input
 * @param {Uint8Array} input.jpeg JPEG bytes (DCTDecode stream, RGB or grayscale)
 * @param {number} input.width  pixel width of the JPEG
 * @param {number} input.height pixel height of the JPEG
 */
export function buildImagePdf({
  jpeg,
  width,
  height,
  pageWidth = A4_WIDTH_PT,
  pageHeight = A4_HEIGHT_PT,
  margin = DEFAULT_MARGIN_PT,
  title = "Photo",
  now = new Date(),
}) {
  if (!(jpeg instanceof Uint8Array) || jpeg.length === 0) {
    throw new Error("The converted image is empty.");
  }
  if (!Number.isFinite(width) || !Number.isFinite(height) || width <= 0 || height <= 0) {
    throw new Error("Invalid image dimensions.");
  }
  if (!Number.isFinite(pageWidth) || !Number.isFinite(pageHeight) || pageWidth <= 0 || pageHeight <= 0) {
    throw new Error("Invalid page size.");
  }
  if (!Number.isFinite(margin) || margin < 0 || margin * 2 >= pageWidth || margin * 2 >= pageHeight) {
    throw new Error("Invalid page margin.");
  }

  const imgW = Math.round(width);
  const imgH = Math.round(height);
  const scale = Math.min((pageWidth - margin * 2) / imgW, (pageHeight - margin * 2) / imgH);
  const drawW = imgW * scale;
  const drawH = imgH * scale;
  const drawX = (pageWidth - drawW) / 2;
  const drawY = (pageHeight - drawH) / 2;

  const contentStream = utf8(
    `q\n${pdfNumber(drawW)} 0 0 ${pdfNumber(drawH)} ${pdfNumber(drawX)} ${pdfNumber(drawY)} cm\n/Im0 Do\nQ\n`,
  );
  const safeTitle = escapePdfString(sanitizePdfText(title, 120) || "Photo");

  const chunks = [];
  let length = 0;
  const push = (chunk) => {
    const bytes = typeof chunk === "string" ? utf8(chunk) : chunk;
    chunks.push(bytes);
    length += bytes.length;
  };

  // Binary comment with high-bit bytes marks the file as binary for tools.
  push(new Uint8Array([0x25, 0x50, 0x44, 0x46, 0x2d, 0x31, 0x2e, 0x34, 0x0a, 0x25, 0xe2, 0xe3, 0xcf, 0xd3, 0x0a]));

  const offsets = [0];
  const beginObject = (id) => {
    offsets[id] = length;
    push(`${id} 0 obj\n`);
  };
  const endObject = () => push("endobj\n");

  beginObject(1);
  push("<< /Type /Catalog /Pages 2 0 R >>\n");
  endObject();

  beginObject(2);
  push("<< /Type /Pages /Kids [3 0 R] /Count 1 >>\n");
  endObject();

  beginObject(3);
  push(
    `<< /Type /Page /Parent 2 0 R /MediaBox [0 0 ${pdfNumber(pageWidth)} ${pdfNumber(pageHeight)}] ` +
      `/Resources << /XObject << /Im0 4 0 R >> >> /Contents 5 0 R >>\n`,
  );
  endObject();

  beginObject(4);
  push(
    `<< /Type /XObject /Subtype /Image /Width ${imgW} /Height ${imgH} ` +
      `/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length ${jpeg.length} >>\nstream\n`,
  );
  push(jpeg);
  push("\nendstream\n");
  endObject();

  beginObject(5);
  push(`<< /Length ${contentStream.length} >>\nstream\n`);
  push(contentStream);
  push("endstream\n");
  endObject();

  beginObject(6);
  push(
    `<< /Title (${safeTitle}) /Producer (DocStudio PWA) /Creator (DocStudio PWA) ` +
      `/CreationDate (${pdfDate(now)}) >>\n`,
  );
  endObject();

  const xrefOffset = length;
  push("xref\n0 7\n");
  push("0000000000 65535 f \n");
  for (let id = 1; id <= 6; id++) {
    push(`${String(offsets[id]).padStart(10, "0")} 00000 n \n`);
  }
  push(`trailer\n<< /Size 7 /Root 1 0 R /Info 6 0 R >>\nstartxref\n${xrefOffset}\n%%EOF\n`);

  return concatBytes(chunks);
}

function loadImageElement(file) {
  return new Promise((resolve, reject) => {
    const url = URL.createObjectURL(file);
    const img = new Image();
    img.onload = () => {
      URL.revokeObjectURL(url);
      resolve(img);
    };
    img.onerror = () => {
      URL.revokeObjectURL(url);
      reject(new Error("This image could not be opened."));
    };
    img.src = url;
  });
}

/**
 * Converts a photo (JPEG/PNG/WebP) to an A4 PDF on the device. Browser only.
 * Photos are drawn on a white background and JPEG-encoded at high quality.
 */
export async function imageFileToPdfBytes(
  file,
  { title = "Photo", pageWidth = A4_WIDTH_PT, pageHeight = A4_HEIGHT_PT, margin = DEFAULT_MARGIN_PT, maxDimension = 2400, quality = 0.92 } = {},
) {
  if (typeof document === "undefined") throw new Error("Image conversion needs a browser.");
  let source;
  let bitmap = null;
  try {
    if (typeof createImageBitmap === "function") {
      bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
      source = bitmap;
    } else {
      source = await loadImageElement(file);
    }
  } catch {
    try {
      source = await loadImageElement(file);
    } catch {
      throw new Error("This image could not be opened. Try JPG, PNG or WebP.");
    }
  }
  try {
    const sourceWidth = source.width || source.naturalWidth || 0;
    const sourceHeight = source.height || source.naturalHeight || 0;
    if (!sourceWidth || !sourceHeight) throw new Error("Could not read the image size.");
    const scale = Math.min(1, maxDimension / Math.max(sourceWidth, sourceHeight));
    const width = Math.max(1, Math.round(sourceWidth * scale));
    const height = Math.max(1, Math.round(sourceHeight * scale));
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext("2d");
    if (!ctx) throw new Error("Image conversion is not supported on this browser.");
    ctx.fillStyle = "#ffffff";
    ctx.fillRect(0, 0, width, height);
    ctx.drawImage(source, 0, 0, width, height);
    const blob = await new Promise((resolve, reject) => {
      canvas.toBlob(
        (result) => (result ? resolve(result) : reject(new Error("Could not convert the photo to PDF."))),
        "image/jpeg",
        quality,
      );
    });
    const jpeg = new Uint8Array(await blob.arrayBuffer());
    return buildImagePdf({ jpeg, width, height, pageWidth, pageHeight, margin, title });
  } finally {
    if (bitmap && typeof bitmap.close === "function") bitmap.close();
  }
}
