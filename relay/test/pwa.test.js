import { test } from "node:test";
import assert from "node:assert/strict";

import {
  buildInboxUploadUrl,
  buildJobUploadUrl,
  buildStatusUrl,
  clampCopies,
  defaultTitleFromFile,
  describeStatus,
  imageContentType,
  isAcceptedImage,
  isAcceptedPdf,
  isRetryableStatus,
  parseIntakeLocation,
} from "../public/app.js";

test("parseIntakeLocation reads shop id and intake code from a QR URL", () => {
  assert.deepEqual(parseIntakeLocation({ pathname: "/i/0123456789abcdef", search: "?c=abcd2345" }), {
    shopId: "0123456789abcdef",
    code: "ABCD2345",
  });
  assert.deepEqual(parseIntakeLocation({ pathname: "/i/0123456789abcdef/", search: "?code=wxyz6789" }), {
    shopId: "0123456789abcdef",
    code: "WXYZ6789",
  });
  assert.equal(parseIntakeLocation({ pathname: "/", search: "?c=ABCD2345" }), null);
  assert.equal(parseIntakeLocation({ pathname: "/i/short", search: "?c=ABCD2345" }), null);
  assert.equal(parseIntakeLocation({ pathname: "/i/0123456789abcdef", search: "" }), null);
  assert.equal(parseIntakeLocation({ pathname: "/i/ZZZZZZZZZZZZZZZZ", search: "?c=ABCD2345" }), null);
  assert.equal(parseIntakeLocation(null), null);
});

test("clampCopies keeps copies in 1..99", () => {
  assert.equal(clampCopies(0), 1);
  assert.equal(clampCopies(-5), 1);
  assert.equal(clampCopies("3"), 3);
  assert.equal(clampCopies(99), 99);
  assert.equal(clampCopies(100), 99);
  assert.equal(clampCopies("abc"), 1);
  assert.equal(clampCopies(undefined), 1);
  assert.equal(clampCopies(2.9), 2);
});

test("defaultTitleFromFile derives a printable title from the file name", () => {
  assert.equal(defaultTitleFromFile("Aadhaar Card.pdf"), "Aadhaar Card");
  assert.equal(defaultTitleFromFile("C:\\Users\\me\\photo (1).JPG"), "photo (1)");
  assert.equal(defaultTitleFromFile("résumé.pdf"), "rsum");
  assert.equal(defaultTitleFromFile(".pdf"), "Document");
  assert.equal(defaultTitleFromFile(""), "Document");
  assert.equal(defaultTitleFromFile(undefined), "Document");
  assert.equal(defaultTitleFromFile("a".repeat(200) + ".pdf").length, 120);
});

test("buildJobUploadUrl encodes all print options", () => {
  const url = new URL(
    buildJobUploadUrl("https://relay.test", "0123456789abcdef", "ABCD2345", {
      title: "My Aadhaar & PAN",
      copies: 500,
      color: false,
      duplex: true,
      paper: "Letter",
      filename: "scan 1.pdf",
      source: "pwa",
    }),
  );
  assert.equal(url.origin, "https://relay.test");
  assert.equal(url.pathname, "/api/v1/shops/0123456789abcdef/jobs");
  assert.equal(url.searchParams.get("code"), "ABCD2345");
  assert.equal(url.searchParams.get("title"), "My Aadhaar & PAN");
  assert.equal(url.searchParams.get("copies"), "99");
  assert.equal(url.searchParams.get("color"), "false");
  assert.equal(url.searchParams.get("duplex"), "true");
  assert.equal(url.searchParams.get("paper"), "Letter");
  assert.equal(url.searchParams.get("filename"), "scan 1.pdf");
  assert.equal(url.searchParams.get("source"), "pwa");

  // Defaults: one copy, colour on, single-sided, A4.
  const defaults = new URL(buildJobUploadUrl("https://relay.test", "0123456789abcdef", "ABCD2345"));
  assert.equal(defaults.searchParams.get("copies"), "1");
  assert.equal(defaults.searchParams.get("color"), "true");
  assert.equal(defaults.searchParams.get("duplex"), "false");
  assert.equal(defaults.searchParams.get("paper"), "A4");
  assert.equal(defaults.searchParams.get("title"), "Document");
});

test("buildStatusUrl scopes the job to its shop and carries the receipt", () => {
  const url = new URL(buildStatusUrl("https://relay.test", "0123456789abcdef", "job/1", "rcpt 2"));
  assert.equal(url.pathname, "/api/v1/shops/0123456789abcdef/jobs/job%2F1");
  assert.equal(url.searchParams.get("receipt"), "rcpt 2");
});

test("retryable statuses cover transient failures only", () => {
  for (const status of [408, 425, 429, 500, 502, 503, 504]) {
    assert.equal(isRetryableStatus(status), true, `expected ${status} to be retryable`);
  }
  for (const status of [200, 400, 401, 403, 404, 409, 413, 422]) {
    assert.equal(isRetryableStatus(status), false, `expected ${status} not to be retryable`);
  }
});

test("describeStatus maps every job state to customer-facing copy", () => {
  assert.deepEqual(describeStatus("queued"), {
    label: "In queue",
    detail: "Your document is waiting for the shop PC to pick it up.",
    tone: "pending",
  });
  assert.equal(describeStatus("printing").label, "Printing");
  assert.equal(describeStatus("done").tone, "ok");
  assert.match(describeStatus("done").detail, /collect it at the counter/i);

  const failed = describeStatus("failed", "Printer offline");
  assert.equal(failed.label, "Print failed");
  assert.equal(failed.detail, "Printer offline");
  assert.equal(failed.tone, "error");
  assert.match(describeStatus("failed").detail, /show this screen to the shop staff/i);

  assert.equal(describeStatus("cancelled", "Cancelled by customer").detail, "Cancelled by customer");
  assert.match(describeStatus("expired").detail, /24 hours/);
  assert.equal(describeStatus("something-else").tone, "pending");
});

test("inbox upload URL carries the shop/code and optional title without print options", () => {
  const url = new URL(
    buildInboxUploadUrl("https://relay.test", "0123456789abcdef", "ABCD2345", {
      title: "Aadhaar photo — Rahul",
      source: "pwa",
    }),
  );
  assert.equal(url.pathname, "/api/v1/shops/0123456789abcdef/inbox");
  assert.equal(url.searchParams.get("code"), "ABCD2345");
  assert.equal(url.searchParams.get("title"), "Aadhaar photo — Rahul");
  assert.equal(url.searchParams.get("source"), "pwa");
  assert.equal(url.searchParams.get("paper"), null);

  const defaults = new URL(buildInboxUploadUrl("https://relay.test", "0123456789abcdef", "ABCD2345"));
  assert.equal(defaults.searchParams.get("title"), "Document");
});

test("imageContentType normalises MIME types and extensions for upload", () => {
  assert.equal(imageContentType({ type: "image/jpeg", name: "a.jpg" }), "image/jpeg");
  assert.equal(imageContentType({ type: "", name: "photo.PNG" }), "image/png");
  assert.equal(imageContentType({ type: "", name: "scan.webp" }), "image/webp");
  assert.equal(imageContentType({ type: "", name: "camera.JPEG" }), "image/jpeg");
  assert.equal(imageContentType({ type: "image/heic", name: "photo.heic" }), "");
  assert.equal(imageContentType(null), "");
});

test("accepted file types are detected by MIME type or extension", () => {
  assert.equal(isAcceptedPdf({ type: "application/pdf", name: "blob" }), true);
  assert.equal(isAcceptedPdf({ type: "", name: "Report.PDF" }), true);
  assert.equal(isAcceptedPdf({ type: "text/plain", name: "notes.txt" }), false);
  assert.equal(isAcceptedPdf(null), false);

  for (const name of ["a.jpg", "b.JPEG", "c.png", "d.webp"]) {
    assert.equal(isAcceptedImage({ type: "", name }), true, name);
  }
  assert.equal(isAcceptedImage({ type: "image/heic", name: "photo.heic" }), false);
  assert.equal(isAcceptedImage({ type: "image/jpeg", name: "no-extension" }), true);
  assert.equal(isAcceptedImage({ type: "application/pdf", name: "a.pdf" }), false);
  assert.equal(isAcceptedImage(undefined), false);
});
