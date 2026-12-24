import { mkdir, readFile, stat, writeFile } from "node:fs/promises";
import { basename, extname, join, relative as relativePath } from "node:path";
import { inflateSync } from "node:zlib";
import type { ImageContent } from "@earendil-works/pi-ai";
import type { Workspace } from "./workspace.js";

/** The kind of file an owner attached to a message. */
export type AttachmentKind = "image" | "video" | "audio" | "pdf" | "text" | "document";

/** What the app sent. `path` names a file that is already saved in the project. */
export interface AttachmentInput {
  name?: string;
  mime?: string;
  kind?: AttachmentKind;
  /** Base64 of the file. */
  data?: string;
  /** A path that is already saved under the project, relative to its root. */
  path?: string;
  size?: number;
  /** Text already read from a text file or a PDF. */
  text?: string;
  truncated?: boolean;
}

/** A file that is on the phone now, in the bot's own `uploads` folder. */
export interface SavedAttachment {
  name: string;
  mime: string;
  kind: AttachmentKind;
  path: string;
  size: number;
  text?: string;
  truncated?: boolean;
  /** Base64 of an image, held in memory for the model request and never saved to disk again. */
  data?: string;
}

/** The bytes an attachment may have, by kind. The app applies the same limits. */
export const ATTACHMENT_LIMITS: Record<AttachmentKind, number> = {
  image: 12 * 1024 * 1024,
  video: 64 * 1024 * 1024,
  audio: 24 * 1024 * 1024,
  pdf: 24 * 1024 * 1024,
  document: 24 * 1024 * 1024,
  text: 4 * 1024 * 1024,
};

/** How much of a text file reaches the model. */
export const TEXT_CONTEXT_LIMIT = 20000;

const IMAGE_TYPES = ["image/png", "image/jpeg", "image/webp", "image/gif"];
const TEXT_EXTENSIONS = new Set([
  ".txt", ".md", ".markdown", ".json", ".jsonc", ".yml", ".yaml", ".toml", ".ini", ".csv", ".tsv",
  ".js", ".mjs", ".cjs", ".jsx", ".ts", ".tsx", ".java", ".kt", ".kts", ".py", ".rb", ".go", ".rs",
  ".c", ".h", ".cc", ".cpp", ".hpp", ".cs", ".php", ".swift", ".sh", ".bash", ".zsh", ".ps1",
  ".sql", ".html", ".htm", ".css", ".scss", ".sass", ".less", ".xml", ".svg", ".vue", ".svelte",
  ".gradle", ".properties", ".conf", ".cfg", ".log", ".diff", ".patch", ".env", ".dockerfile",
]);
const TEXT_NAMES = new Set(["dockerfile", "makefile", "readme", "license", "procfile"]);

/** Kinds that a file name alone can tell, when the app did not send a MIME type. */
const EXTENSION_KINDS: Record<string, AttachmentKind> = {
  ".png": "image", ".jpg": "image", ".jpeg": "image", ".webp": "image", ".gif": "image", ".heic": "image",
  ".mp4": "video", ".mov": "video", ".webm": "video", ".mkv": "video", ".3gp": "video", ".avi": "video",
  ".mp3": "audio", ".m4a": "audio", ".ogg": "audio", ".oga": "audio", ".wav": "audio", ".aac": "audio", ".flac": "audio", ".opus": "audio",
};

/** The kind of a file, from what the app said and then from its name and MIME type. */
export function attachmentKind(input: AttachmentInput): AttachmentKind {
  if (input.kind && input.kind in ATTACHMENT_LIMITS) return input.kind;
  const mime = (input.mime || "").toLowerCase();
  const name = (input.name || input.path || "").toLowerCase();
  const extension = extname(name);
  if (mime.startsWith("image/")) return "image";
  if (mime.startsWith("video/")) return "video";
  if (mime.startsWith("audio/")) return "audio";
  if (mime === "application/pdf" || extension === ".pdf") return "pdf";
  if (EXTENSION_KINDS[extension]) return EXTENSION_KINDS[extension]!;
  if (mime.startsWith("text/") || TEXT_EXTENSIONS.has(extension) || TEXT_NAMES.has(basename(name))) return "text";
  return "document";
}

/** A short, safe name for a file that a shell tool can open. */
function safeName(input: AttachmentInput): string {
  const raw = basename(input.name || input.path || "file").replace(/[^A-Za-z0-9._-]/g, "_").replace(/^\.+/, "");
  const cleaned = raw.slice(-80) || "file";
  return Date.now().toString(36) + "-" + Math.random().toString(36).slice(2, 6) + "-" + cleaned;
}

/**
 * Text of a PDF, read without a native library.
 *
 * Most PDFs hold their page text in a Flate-compressed content stream. The text is drawn between
 * `BT` and `ET` by `Tj` and `TJ`, so the strings of those operators are joined. A PDF that keeps
 * its text another way gives no text here, and the file is still saved for the bot to open.
 */
export function extractPdfText(buffer: Buffer): string {
  const parts: string[] = [];
  const raw = buffer.toString("latin1");
  const streamPattern = /stream\r?\n/g;
  let match: RegExpExecArray | null;
  while ((match = streamPattern.exec(raw))) {
    const start = match.index + match[0].length;
    const end = raw.indexOf("endstream", start);
    if (end < 0) break;
    const slice = buffer.subarray(start, end);
    let content = "";
    try {
      content = inflateSync(slice, { maxOutputLength: 10 * 1024 * 1024 }).toString("latin1");
    } catch {
      content = slice.toString("latin1");
    }
    if (!/\bBT\b/.test(content)) continue;
    const textPattern = /\((?:\\.|[^()\\])*\)|<([0-9A-Fa-f\s]+)>|\bTJ\b|\bTj\b|\bTd\b|\bTD\b|\bT\*\b|\bET\b/g;
    let token: RegExpExecArray | null;
    while ((token = textPattern.exec(content))) {
      const value = token[0];
      if (value.startsWith("(")) {
        parts.push(unescapePdfString(value.slice(1, -1)));
      } else if (value.startsWith("<") && token[1]) {
        const hex = token[1].replace(/\s+/g, "");
        let decoded = "";
        for (let index = 0; index + 4 <= hex.length; index += 4) {
          const code = parseInt(hex.slice(index, index + 4), 16);
          if (code >= 32 && code < 0xffff) decoded += String.fromCharCode(code);
        }
        if (decoded) parts.push(decoded);
      } else if (/\b(Td|TD|T\*|ET)\b/.test(value)) {
        parts.push("\n");
      }
    }
    parts.push("\n");
  }
  return parts.join("").replace(/[ \t]+\n/g, "\n").replace(/\n{3,}/g, "\n\n").trim();
}

function unescapePdfString(value: string): string {
  return value.replace(/\\([nrtbf()\\]|[0-7]{1,3})/g, (_all, code: string) => {
    if (code.length > 1 || /[0-7]/.test(code)) return String.fromCharCode(parseInt(code, 8));
    return ({ n: "\n", r: "\r", t: "\t", b: "\b", f: "\f", "(": "(", ")": ")", "\\": "\\" } as Record<string, string>)[code] ?? code;
  });
}

/**
 * Saves the attachments of one message into `uploads` inside the project.
 *
 * A file the app already saved is kept as it is. Every file gets a name that is unique, so two
 * files with the same name from two messages do not replace each other.
 */
export async function saveAttachments(workspace: Workspace, inputs: AttachmentInput[]): Promise<SavedAttachment[]> {
  if (!Array.isArray(inputs) || !inputs.length) return [];
  if (inputs.length > 10) throw Error("Attach at most 10 files to one message");
  const folder = await workspace.path("uploads", true);
  await mkdir(folder, { recursive: true });
  const saved: SavedAttachment[] = [];
  for (const input of inputs) {
    const kind = attachmentKind(input);
    if (input.path && !input.data) {
      const resolved = await workspace.path(input.path, true);
      const safeRelative = relativePath(workspace.root, resolved).split("\\").join("/");
      let size = input.size ?? 0;
      try { size = (await stat(resolved)).size; } catch {}
      const boundedText = typeof input.text === "string" ? input.text.slice(0, TEXT_CONTEXT_LIMIT) : undefined;
      saved.push({ name: basename(safeRelative), mime: input.mime || "", kind, path: safeRelative, size, text: boundedText, truncated: input.truncated });
      continue;
    }
    if (typeof input.data !== "string" || !input.data) throw Error("An attachment has no content");
    const buffer = Buffer.from(input.data, "base64");
    const limit = ATTACHMENT_LIMITS[kind];
    if (!buffer.length) throw Error("An attachment is empty");
    if (buffer.length > limit) throw Error(`${kind === "image" ? "The image" : "The file"} is too large. Attach one up to ${Math.round(limit / (1024 * 1024))} MB.`);
    const name = safeName(input);
    await writeFile(join(folder, name), buffer, { mode: 0o600 });
    const relative = join("uploads", name).split("\\").join("/");
    let text: string | undefined;
    let truncated = false;
    if (kind === "text") {
      const body = buffer.toString("utf8");
      truncated = body.length > TEXT_CONTEXT_LIMIT;
      text = truncated ? body.slice(0, TEXT_CONTEXT_LIMIT) : body;
    }
    if (kind === "pdf") {
      const body = extractPdfText(buffer);
      truncated = body.length > TEXT_CONTEXT_LIMIT;
      text = truncated ? body.slice(0, TEXT_CONTEXT_LIMIT) : body;
    }
    saved.push({ name: basename(name), mime: input.mime || "", kind, path: relative, size: buffer.length, text, truncated, ...(kind === "image" && buffer.length <= 8 * 1024 * 1024 ? { data: input.data } : {}) });
  }
  return saved;
}

/**
 * Reads the bytes of an image that is already on disk.
 *
 * A file is saved once, when the message arrives. A job that waits in the queue keeps only its
 * path, so the bytes are read again here when the model is asked.
 */
export async function loadImageData(workspace: Workspace, saved: SavedAttachment[]): Promise<void> {
  for (const file of saved) {
    if (file.kind !== "image" || file.data) continue;
    try {
      const resolved = await workspace.path(file.path);
      const bytes = await readFile(resolved);
      if (bytes.length > 8 * 1024 * 1024) continue;
      file.data = bytes.toString("base64");
    } catch {}
  }
}

/** The attachments of a message, in the shape the app reads back. */
export function attachmentSummary(saved: SavedAttachment[]) {
  return saved.map(file => ({ name: file.name, kind: file.kind, mime: file.mime, path: file.path, size: file.size }));
}

/**
 * What the model is told about the files.
 *
 * Media reaches a model only when the model can take it. The note says the truth either way, so
 * the bot never claims to have seen a file that it only has a path to.
 */
export function attachmentNote(saved: SavedAttachment[], vision: boolean, provider: string): string {
  if (!saved.length) return "";
  const lines = ["Files the owner attached to this message are saved inside the project:"];
  for (const file of saved) {
    lines.push(`- ${file.name} (${file.kind}, ${file.path}, ${file.size} bytes)`);
    if (file.kind === "image") {
      lines.push(vision
        ? provider === "byok"
          ? "  The image is attached to this message and you can see it."
          : "  This CLI model can open images: read the file with your file tools if you need to look at it."
        : "  This model cannot see images. The file is saved on the phone only; use tools to process it or tell the owner that you cannot view it.");
    } else if (file.kind === "video" || file.kind === "audio") {
      lines.push("  This model cannot watch video or hear audio. Use a shell tool to inspect or convert the file, or tell the owner that you cannot play it.");
    } else if (file.kind === "pdf") {
      lines.push(file.text ? "  Text read from the PDF follows." : "  No text could be read from this PDF. Open the file with a shell tool if you need it.");
    } else if (file.kind === "text") {
      lines.push("  Its content follows.");
    } else {
      lines.push("  Open the file with a shell tool if you need its content.");
    }
  }
  for (const file of saved) {
    if (!file.text) continue;
    lines.push("", `--- ${file.path}${file.truncated ? " (first 20000 characters)" : ""} ---`, file.text);
  }
  return "\n\n" + lines.join("\n");
}

/** The message parts the agent receives: the text, then the images it is allowed to see. */
export function userContent(text: string, saved: SavedAttachment[], vision: boolean, provider: string): Array<{ type: "text"; text: string } | ImageContent> {
  const body = text + attachmentNote(saved, vision, provider);
  const images = saved
    .filter(file => file.kind === "image" && IMAGE_TYPES.includes(file.mime.toLowerCase()) && file.data)
    .slice(0, 4)
    .map(file => ({ type: "image" as const, data: file.data as string, mimeType: file.mime.toLowerCase() }));
  return vision && images.length ? [{ type: "text", text: body }, ...images] : [{ type: "text", text: body }];
}
