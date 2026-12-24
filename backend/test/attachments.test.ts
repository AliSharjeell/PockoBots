import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm, readFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { deflateSync } from "node:zlib";
import { Workspace } from "../src/workspace.js";
import {
  attachmentKind,
  attachmentNote,
  extractPdfText,
  loadImageData,
  saveAttachments,
  userContent,
  ATTACHMENT_LIMITS,
  TEXT_CONTEXT_LIMIT,
} from "../src/attachments.js";

/** A one-pixel PNG, as the app sends it. */
const PNG = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==";

/** A small PDF whose text sits in one Flate-compressed content stream. */
function pdfWithText(text: string): Buffer {
  const stream = `BT /F1 12 Tf 72 720 Td (${text}) Tj ET`;
  const compressed = deflateSync(Buffer.from(stream, "latin1"));
  return Buffer.concat([
    Buffer.from("%PDF-1.4\n1 0 obj<<>>endobj\n2 0 obj<< /Length " + compressed.length + " >>stream\n", "latin1"),
    compressed,
    Buffer.from("\nendstream\nendobj\ntrailer<<>>\n%%EOF\n", "latin1"),
  ]);
}

test("a text message with no files is sent as it was written", () => {
  const content = userContent("Fix the failing test", [], false, "byok");
  assert.deepEqual(content, [{ type: "text", text: "Fix the failing test" }]);
  assert.equal(attachmentNote([], true, "byok"), "");
});

test("an image with a vision model becomes an image content part", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    const saved = await saveAttachments(workspace, [{ name: "shot.png", mime: "image/png", kind: "image", data: PNG }]);
    assert.equal(saved.length, 1);
    assert.equal(saved[0]!.kind, "image");
    assert.match(saved[0]!.path, /^uploads\//);
    // The file is on the phone, in the bot's project folder.
    const onDisk = await readFile(join(root, saved[0]!.path));
    assert.deepEqual(onDisk, Buffer.from(PNG, "base64"));
    // A job that keeps only the path reads the bytes again for the model.
    saved[0]!.data = undefined;
    await loadImageData(workspace, saved);
    const content = userContent("What is in this picture?", saved, true, "byok");
    assert.equal(content[0]!.type, "text");
    const image = content.find(part => part.type === "image") as { type: string; data: string; mimeType: string } | undefined;
    assert.ok(image, "the image part is missing");
    assert.equal(image!.mimeType, "image/png");
    assert.equal(image!.data, PNG);
    assert.match((content[0] as { text: string }).text, /you can see it/);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("an image with a model that cannot see is not sent as media", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    const saved = await saveAttachments(workspace, [{ name: "photo.jpg", mime: "image/jpeg", kind: "image", data: PNG }]);
    const content = userContent("Describe this photo", saved, false, "byok");
    assert.equal(content.length, 1);
    assert.equal(content[0]!.type, "text");
    const text = (content[0] as { text: string }).text;
    assert.match(text, /cannot see images/);
    assert.match(text, /uploads\/.+photo\.jpg/);
    assert.doesNotMatch(text, /you can see it/);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("a text file is added to the context and cut at the limit", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    const body = "x".repeat(TEXT_CONTEXT_LIMIT + 50);
    const saved = await saveAttachments(workspace, [{ name: "notes.md", mime: "text/markdown", kind: "text", data: Buffer.from(body).toString("base64") }]);
    assert.equal(saved[0]!.text?.length, TEXT_CONTEXT_LIMIT);
    assert.equal(saved[0]!.truncated, true);
    const note = attachmentNote(saved, false, "byok");
    assert.match(note, /first 20000 characters/);
    assert.match(note, /uploads\/.+notes\.md/);
    assert.ok(note.includes("x".repeat(100)));
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("a PDF gives its text, and is saved even when no text can be read", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    const pdf = pdfWithText("Invoice total 42 dollars");
    assert.match(extractPdfText(pdf), /Invoice total 42 dollars/);
    const saved = await saveAttachments(workspace, [{ name: "invoice.pdf", mime: "application/pdf", kind: "pdf", data: pdf.toString("base64") }]);
    assert.equal(saved[0]!.kind, "pdf");
    assert.match(saved[0]!.text || "", /Invoice total 42 dollars/);
    assert.match(attachmentNote(saved, false, "byok"), /Text read from the PDF follows/);

    const unreadable = await saveAttachments(workspace, [{ name: "scan.pdf", mime: "application/pdf", kind: "pdf", data: Buffer.from("%PDF-1.4\nscanned").toString("base64") }]);
    assert.equal(unreadable[0]!.text, "");
    assert.match(attachmentNote(unreadable, false, "byok"), /No text could be read from this PDF/);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("a file that is too large is refused before it is queued", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    const big = Buffer.alloc(ATTACHMENT_LIMITS.audio + 1).toString("base64");
    await assert.rejects(saveAttachments(workspace, [{ name: "call.m4a", mime: "audio/mp4", kind: "audio", data: big }]), /too large/);
    await assert.rejects(saveAttachments(workspace, Array.from({ length: 11 }, (_value, index) => ({ name: "a" + index + ".txt", kind: "text" as const, data: Buffer.from("a").toString("base64") }))), /at most 10 files/);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("a file kind is read from its name when the app did not say", () => {
  assert.equal(attachmentKind({ name: "report.pdf" }), "pdf");
  assert.equal(attachmentKind({ name: "main.dart" }), "document");
  assert.equal(attachmentKind({ name: "main.ts" }), "text");
  assert.equal(attachmentKind({ name: "clip.mp4" }), "video");
  assert.equal(attachmentKind({ name: "voice.ogg", mime: "audio/ogg" }), "audio");
});

test("path traversal in attachment paths is rejected", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-attach-"));
  const workspace = new Workspace(root);
  await workspace.init();
  try {
    await assert.rejects(
      saveAttachments(workspace, [{ name: "leak.png", mime: "image/png", kind: "image", path: "../../settings.json" }]),
      /outside workspace/i,
    );
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
