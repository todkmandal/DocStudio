import { test } from "node:test";
import assert from "node:assert/strict";

import {
  A4_HEIGHT_PT,
  A4_WIDTH_PT,
  DEFAULT_MARGIN_PT,
  buildImagePdf,
  formatBytes,
  isPdfBytes,
  pdfNumber,
  sanitizePdfText,
} from "../public/pdf.js";

// A tiny JPEG-shaped payload: SOI + APP0/JFIF + EOI. buildImagePdf embeds bytes
// verbatim in a DCTDecode stream, so the payload does not have to decode.
const FAKE_JPEG = new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x10, 0x4a, 0x46, 0x49, 0x46, 0x00, 0xff, 0xd9]);

const decoder = new TextDecoder("latin1");

function asLatin1(bytes) {
  return decoder.decode(bytes);
}

function indexOfBytes(haystack, needle) {
  outer: for (let i = 0; i <= haystack.length - needle.length; i++) {
    for (let j = 0; j < needle.length; j++) {
      if (haystack[i + j] !== needle[j]) continue outer;
    }
    return i;
  }
  return -1;
}

function findObject(text, id) {
  const marker = `${id} 0 obj\n`;
  const start = text.indexOf(marker);
  assert.ok(start >= 0, `object ${id} missing`);
  const end = text.indexOf("endobj", start);
  return { start, body: text.slice(start + marker.length, end) };
}

test("formatBytes and pdfNumber format human-friendly values", () => {
  assert.equal(formatBytes(0), "0 B");
  assert.equal(formatBytes(512), "512 B");
  assert.equal(formatBytes(2048), "2.0 KB");
  assert.equal(formatBytes(1024 * 1024 * 3.25), "3.3 MB");
  assert.equal(formatBytes(-1), "");
  assert.equal(formatBytes(Number.NaN), "");

  assert.equal(pdfNumber(1), "1");
  assert.equal(pdfNumber(595.2756), "595.276");
  assert.equal(pdfNumber(0.1 + 0.2), "0.3");
  assert.equal(pdfNumber(-0), "0");
  assert.equal(pdfNumber(-12.5), "-12.5");
});

test("sanitizePdfText strips non-printable and non-ASCII characters", () => {
  assert.equal(sanitizePdfText("  Hello\tWorld\n"), "Hello World");
  assert.equal(sanitizePdfText("résumé 2026"), "rsum 2026");
  assert.equal(sanitizePdfText("A\u0000B\u0007C"), "ABC");
  assert.equal(sanitizePdfText("x".repeat(300), 10), "x".repeat(10));
  assert.equal(sanitizePdfText(null), "");
});

test("isPdfBytes checks the %PDF- magic", () => {
  assert.equal(isPdfBytes(new TextEncoder().encode("%PDF-1.7\n")), true);
  assert.equal(isPdfBytes(new TextEncoder().encode("%PDF-")), true);
  assert.equal(isPdfBytes(new TextEncoder().encode("%PD")), false);
  assert.equal(isPdfBytes(new TextEncoder().encode("hello")), false);
  assert.equal(isPdfBytes("not bytes"), false);
});

test("buildImagePdf embeds a JPEG in a valid single-page A4 PDF", () => {
  const bytes = buildImagePdf({
    jpeg: FAKE_JPEG,
    width: 1600,
    height: 1200,
    title: "Passport (front)",
    now: new Date("2026-12-29T10:00:00.000Z"),
  });

  assert.equal(isPdfBytes(bytes), true);
  const text = asLatin1(bytes);
  assert.ok(text.startsWith("%PDF-1.4\n"));
  assert.ok(text.includes("%\xe2\xe3\xcf\xd3"));
  assert.ok(text.endsWith("%%EOF\n"));

  // Catalog, pages and single A4 portrait page.
  assert.match(findObject(text, 1).body, /\/Type \/Catalog \/Pages 2 0 R/);
  assert.match(findObject(text, 2).body, /\/Type \/Pages \/Kids \[3 0 R\] \/Count 1/);
  const page = findObject(text, 3).body;
  assert.ok(page.includes(`/MediaBox [0 0 ${pdfNumber(A4_WIDTH_PT)} ${pdfNumber(A4_HEIGHT_PT)}]`));
  assert.ok(page.includes("/XObject << /Im0 4 0 R >>"));
  assert.ok(page.includes("/Contents 5 0 R"));

  // The embedded image keeps its pixel dimensions and the exact JPEG bytes.
  const image = findObject(text, 4).body;
  assert.ok(image.includes("/Subtype /Image /Width 1600 /Height 1200"));
  assert.ok(image.includes("/ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode"));
  assert.ok(image.includes(`/Length ${FAKE_JPEG.length}`));

  // Image is scaled to fit inside the margins and centred.
  const content = findObject(text, 5).body;
  const match = /q\n([\d.]+) 0 0 ([\d.]+) ([\d.]+) ([\d.]+) cm\n\/Im0 Do\nQ\n/.exec(content);
  assert.ok(match, `unexpected content stream: ${content}`);
  const [, drawW, drawH, drawX, drawY] = match.map(Number);
  const maxW = A4_WIDTH_PT - 2 * DEFAULT_MARGIN_PT;
  const maxH = A4_HEIGHT_PT - 2 * DEFAULT_MARGIN_PT;
  assert.ok(Math.abs(drawW - maxW) <= 0.001, "landscape photo spans the printable width");
  assert.ok(Math.abs(drawH - drawW * (1200 / 1600)) <= 0.002);
  assert.ok(drawH <= maxH);
  assert.ok(Math.abs(drawX - (A4_WIDTH_PT - drawW) / 2) <= 0.001);
  assert.ok(Math.abs(drawY - (A4_HEIGHT_PT - drawH) / 2) <= 0.001);

  // Info dictionary keeps printable metadata and escapes parentheses.
  const info = findObject(text, 6).body;
  assert.ok(info.includes("/Title (Passport \\(front\\))"));
  assert.ok(info.includes("/Producer (DocStudio PWA)"));
  assert.ok(info.includes("/CreationDate (D:20261229100000Z)"));

  // JPEG payload is present verbatim inside the object 4 stream.
  const jpegOffset = indexOfBytes(bytes, FAKE_JPEG);
  assert.ok(jpegOffset > 0);
  const imageObjectOffset = text.indexOf("4 0 obj\n");
  const streamStart = text.indexOf("stream\n", imageObjectOffset) + "stream\n".length;
  assert.equal(jpegOffset, streamStart);

  // xref offsets point at the matching "N 0 obj" markers and startxref is right.
  const xrefMatch = /startxref\n(\d+)\n%%EOF\n$/.exec(text);
  assert.ok(xrefMatch);
  const xrefOffset = Number(xrefMatch[1]);
  assert.equal(text.slice(xrefOffset, xrefOffset + 4), "xref");
  const lines = text.slice(xrefOffset).split("\n");
  assert.equal(lines[0], "xref");
  assert.equal(lines[1], "0 7");
  assert.equal(lines[2], "0000000000 65535 f ");
  for (let id = 1; id <= 6; id++) {
    const entry = lines[2 + id];
    assert.match(entry, /^\d{10} 00000 n $/);
    const offset = Number(entry.slice(0, 10));
    assert.equal(text.slice(offset, offset + `${id} 0 obj\n`.length), `${id} 0 obj\n`, `xref offset for object ${id}`);
  }
  assert.ok(text.includes("trailer\n<< /Size 7 /Root 1 0 R /Info 6 0 R >>"));
});

test("buildImagePdf handles portrait, square and custom page sizes", () => {
  // Portrait tall image is limited by height.
  const tall = asLatin1(
    buildImagePdf({ jpeg: FAKE_JPEG, width: 1000, height: 4000, title: "Tall" }),
  );
  const tallContent = /([\d.]+) 0 0 ([\d.]+) ([\d.]+) ([\d.]+) cm/.exec(findObject(tall, 5).body);
  const tallH = Number(tallContent[2]);
  assert.ok(Math.abs(tallH - (A4_HEIGHT_PT - 2 * DEFAULT_MARGIN_PT)) <= 0.002);
  assert.ok(Number(tallContent[1]) <= A4_WIDTH_PT - 2 * DEFAULT_MARGIN_PT + 0.001);

  // Square image on a landscape Letter-sized page with a 1-inch margin.
  const wide = asLatin1(
    buildImagePdf({
      jpeg: FAKE_JPEG,
      width: 800,
      height: 800,
      pageWidth: 792,
      pageHeight: 612,
      margin: 72,
      title: "Landscape",
    }),
  );
  const widePage = findObject(wide, 3).body;
  assert.ok(widePage.includes("/MediaBox [0 0 792 612]"));
  const wideContent = /([\d.]+) 0 0 ([\d.]+) ([\d.]+) ([\d.]+) cm/.exec(findObject(wide, 5).body);
  assert.equal(wideContent[1], "468"); // 612 - 2*72 limits a square
  assert.equal(wideContent[2], "468");
  assert.equal(wideContent[3], "162"); // (792 - 468) / 2
  assert.equal(wideContent[4], "72");

  // Non-ASCII and control characters never reach the PDF Info dictionary.
  const messy = asLatin1(
    buildImagePdf({ jpeg: FAKE_JPEG, width: 10, height: 10, title: "A\u0000 (B) \\ C\u00e9" }),
  );
  const info = findObject(messy, 6).body;
  assert.ok(info.includes("/Title (A \\(B\\) \\\\ C)"));
});

test("buildImagePdf rejects invalid input", () => {
  assert.throws(() => buildImagePdf({ jpeg: new Uint8Array(0), width: 10, height: 10 }), /empty/);
  assert.throws(() => buildImagePdf({ jpeg: "nope", width: 10, height: 10 }), /empty/);
  assert.throws(() => buildImagePdf({ jpeg: FAKE_JPEG, width: 0, height: 10 }), /dimensions/);
  assert.throws(() => buildImagePdf({ jpeg: FAKE_JPEG, width: 10, height: -5 }), /dimensions/);
  assert.throws(() => buildImagePdf({ jpeg: FAKE_JPEG, width: 10, height: 10, pageWidth: 0 }), /page size/);
  assert.throws(() => buildImagePdf({ jpeg: FAKE_JPEG, width: 10, height: 10, margin: 400 }), /margin/);
});
