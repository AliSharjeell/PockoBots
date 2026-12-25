import { randomUUID } from "node:crypto";
import tls from "node:tls";
import { Type } from "typebox";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import type { Store } from "./storage.js";

export const GOOGLE_APP_PASSWORDS_URL = "https://myaccount.google.com/apppasswords";

export type GmailAccountRecord = {
  id: string;
  email: string;
  displayName: string;
  appPassword: string;
  sentToday: number;
  sentTodayDate: string;
  status: "ready" | "error";
  lastError?: string;
  lastSentAt?: number;
  createdAt: number;
};

export type PublicGmailAccount = Omit<GmailAccountRecord, "appPassword">;

export type GmailMailRecord = {
  id: string;
  accountEmail: string;
  direction: "outbound" | "inbound";
  fromEmail: string;
  toEmail: string;
  subject: string;
  snippet: string;
  body: string;
  uid?: string;
  messageId?: string;
  inReplyTo?: string;
  botId?: string;
  botName?: string;
  time: number;
};

export type GmailTransport = {
  verify(email: string, appPassword: string): Promise<void>;
  send(input: {
    fromEmail: string;
    displayName: string;
    appPassword: string;
    to: string[];
    cc: string[];
    replyTo?: string;
    subject: string;
    body: string;
    html?: boolean;
    messageId: string;
    inReplyTo?: string;
  }): Promise<void>;
  listInbox(email: string, appPassword: string, options: { query?: string; unreadOnly?: boolean; limit?: number }): Promise<Array<{
    uid: string;
    from: string;
    to: string;
    subject: string;
    date: string;
    messageId: string;
    inReplyTo: string;
    snippet: string;
    unread: boolean;
  }>>;
  readMessage(email: string, appPassword: string, uid: string): Promise<{
    uid: string;
    from: string;
    to: string;
    subject: string;
    date: string;
    messageId: string;
    inReplyTo: string;
    body: string;
  }>;
};

const MAX_ACCOUNTS = 20;
const MAX_HISTORY = 300;
const EMAIL_RE = /^[^\s<>,"'@]+@[^\s<>,"'@]+\.[^\s<>,"'@]+$/;

function normalizeEmail(raw: unknown): string {
  const value = typeof raw === "string" ? raw.trim().toLowerCase() : "";
  if (!EMAIL_RE.test(value) || value.length > 160) throw Error("Enter a valid Gmail address (e.g. you@gmail.com)");
  return value;
}

export function normalizeAppPassword(raw: unknown): string {
  if (typeof raw !== "string") throw Error("Enter your 16-character Google App Password");
  const compact = raw.replace(/[\s-]+/g, "").trim();
  if (compact.length < 8 || compact.length > 64) {
    throw Error("Enter a valid 16-character Google App Password (spaces are stripped automatically)");
  }
  if (/[\r\n\x00]/.test(compact)) throw Error("Invalid characters in App Password");
  return compact;
}

function parseAddressList(raw: unknown): string[] {
  if (!raw) return [];
  const items = Array.isArray(raw) ? raw : String(raw).split(/[,;\n]+/);
  const out: string[] = [];
  for (const item of items) {
    const trimmed = String(item ?? "").trim();
    if (!trimmed) continue;
    const bracket = trimmed.match(/<([^<>\s]+@[^<>\s]+)>/);
    const addr = (bracket?.[1] || trimmed).trim().toLowerCase();
    if (!EMAIL_RE.test(addr)) throw Error(`Invalid recipient email address: ${trimmed}`);
    if (!out.includes(addr)) out.push(addr);
  }
  return out;
}

function encodeHeaderWord(value: string): string {
  const clean = value.replace(/[\r\n]+/g, " ").trim();
  if (/^[\x20-\x7e]*$/.test(clean)) return clean;
  return `=?UTF-8?B?${Buffer.from(clean, "utf8").toString("base64")}?=`;
}

function decodeMimeHeader(raw: string): string {
  if (!raw) return "";
  return raw
    .replace(/\r?\n[ \t]+/g, " ")
    .replace(/=\?([^?]+)\?([bBqQ])\?([^?]*)\?=/g, (_m, _charset, enc, data) => {
      try {
        if (enc.toUpperCase() === "B") return Buffer.from(data, "base64").toString("utf8");
        const bytes: number[] = [];
        const norm = data.replace(/_/g, " ");
        for (let i = 0; i < norm.length; i++) {
          if (norm[i] === "=" && /^[0-9a-fA-F]{2}$/.test(norm.slice(i + 1, i + 3))) {
            bytes.push(parseInt(norm.slice(i + 1, i + 3), 16));
            i += 2;
          } else {
            bytes.push(norm.charCodeAt(i));
          }
        }
        return Buffer.from(bytes).toString("utf8");
      } catch {
        return data;
      }
    })
    .trim();
}

function decodeQuotedPrintable(input: string): string {
  const joined = input.replace(/=\r?\n/g, "");
  const bytes: number[] = [];
  for (let i = 0; i < joined.length; i++) {
    if (joined[i] === "=" && /^[0-9a-fA-F]{2}$/.test(joined.slice(i + 1, i + 3))) {
      bytes.push(parseInt(joined.slice(i + 1, i + 3), 16));
      i += 2;
    } else {
      bytes.push(joined.charCodeAt(i) & 0xff);
    }
  }
  return Buffer.from(bytes).toString("utf8");
}

function extractReadableBody(raw: string): string {
  const cleaned = raw.replace(/\r\n/g, "\n");
  // Handle simple MIME multipart by finding a text/plain part first, then text/html.
  const boundaryMatch = cleaned.match(/boundary="?([^"\n;]+)"?/i);
  if (boundaryMatch?.[1]) {
    const parts = cleaned.split("--" + boundaryMatch[1]);
    let plain = "";
    let html = "";
    for (const part of parts) {
      const splitIdx = part.indexOf("\n\n");
      if (splitIdx < 0) continue;
      const head = part.slice(0, splitIdx).toLowerCase();
      let content = part.slice(splitIdx + 2).replace(/\n--$/, "").trim();
      if (head.includes("content-transfer-encoding: base64")) {
        try { content = Buffer.from(content.replace(/\s+/g, ""), "base64").toString("utf8"); } catch {}
      } else if (head.includes("content-transfer-encoding: quoted-printable")) {
        content = decodeQuotedPrintable(content);
      }
      if (head.includes("text/plain") && !plain) plain = content;
      else if (head.includes("text/html") && !html) html = content.replace(/<style[\s\S]*?<\/style>/gi, " ").replace(/<[^>]+>/g, " ");
    }
    if (plain) return plain.replace(/\n{3,}/g, "\n\n").trim();
    if (html) return html.replace(/\s+/g, " ").trim();
  }
  const bodyOnly = cleaned.includes("\n\n") ? cleaned.slice(cleaned.indexOf("\n\n") + 2) : cleaned;
  return bodyOnly.replace(/<style[\s\S]*?<\/style>/gi, " ").replace(/<[^>]+>/g, " ").replace(/\s+\n/g, "\n").trim();
}

function parseHeaders(raw: string): Record<string, string> {
  const unfolded = raw.replace(/\r\n/g, "\n").replace(/\n[ \t]+/g, " ");
  const out: Record<string, string> = {};
  for (const line of unfolded.split("\n")) {
    const idx = line.indexOf(":");
    if (idx <= 0) continue;
    const key = line.slice(0, idx).trim().toLowerCase();
    const val = decodeMimeHeader(line.slice(idx + 1).trim());
    if (!out[key]) out[key] = val;
  }
  return out;
}

/** Pure Node TLS SMTP client for Gmail (`smtp.gmail.com:465`). */
async function smtpRun(
  email: string,
  appPassword: string,
  action: (cmd: (line: string) => Promise<{ code: number; text: string }>, sendRaw: (data: string) => Promise<{ code: number; text: string }>) => Promise<void>,
): Promise<void> {
  const socket = tls.connect({ host: "smtp.gmail.com", port: 465, servername: "smtp.gmail.com" });
  socket.setTimeout(25000);
  let buffer = "";
  const waiters: Array<{ resolve: (r: { code: number; text: string }) => void; reject: (e: Error) => void }> = [];

  const failAll = (err: Error) => {
    while (waiters.length) waiters.shift()!.reject(err);
  };
  socket.on("error", (err) => failAll(err instanceof Error ? err : Error(String(err))));
  socket.on("timeout", () => {
    socket.destroy();
    failAll(Error("Timed out connecting to Gmail SMTP (smtp.gmail.com:465)"));
  });
  socket.on("close", () => failAll(Error("Gmail SMTP connection closed unexpectedly")));

  const tryFlush = () => {
    while (waiters.length) {
      const lines = buffer.split("\r\n");
      if (lines.length < 2) return;
      let completeIdx = -1;
      for (let i = 0; i < lines.length - 1; i++) {
        if (/^\d{3} /.test(lines[i]!)) {
          completeIdx = i;
          break;
        }
      }
      if (completeIdx < 0) return;
      const chunk = lines.slice(0, completeIdx + 1).join("\n");
      const code = parseInt(lines[completeIdx]!.slice(0, 3), 10);
      buffer = lines.slice(completeIdx + 1).join("\r\n");
      waiters.shift()!.resolve({ code, text: chunk });
    }
  };
  socket.on("data", (d: Buffer) => {
    buffer += d.toString("utf8");
    tryFlush();
  });

  const readReply = () => new Promise<{ code: number; text: string }>((resolve, reject) => {
    waiters.push({ resolve, reject });
    tryFlush();
  });
  const cmd = async (line: string) => {
    socket.write(line + "\r\n");
    return readReply();
  };
  const sendRaw = async (data: string) => {
    socket.write(data);
    return readReply();
  };

  try {
    const greeting = await readReply();
    if (greeting.code !== 220) throw Error(`Gmail SMTP rejected connection (${greeting.code})`);
    const ehlo = await cmd("EHLO pockobots.local");
    if (ehlo.code !== 250) throw Error(`Gmail SMTP EHLO failed (${ehlo.code})`);
    const authToken = Buffer.from(`\u0000${email}\u0000${appPassword}`, "utf8").toString("base64");
    const auth = await cmd(`AUTH PLAIN ${authToken}`);
    if (auth.code !== 235) {
      throw Error("Google rejected this email or App Password. Make sure 2-Step Verification is on and you created a 16-character App Password at myaccount.google.com/apppasswords.");
    }
    await action(cmd, sendRaw);
    await cmd("QUIT").catch(() => {});
  } finally {
    try { socket.end(); } catch {}
    try { socket.destroy(); } catch {}
  }
}

/** Pure Node TLS IMAP client for Gmail (`imap.gmail.com:993`). */
async function imapRun<T>(
  email: string,
  appPassword: string,
  action: (cmd: (statement: string) => Promise<{ ok: boolean; raw: string; statusLine: string }>) => Promise<T>,
): Promise<T> {
  const socket = tls.connect({ host: "imap.gmail.com", port: 993, servername: "imap.gmail.com" });
  socket.setTimeout(25000);
  let buffer = "";
  let tagSeq = 0;
  let current: { tag: string | null; resolve: (v: { ok: boolean; raw: string; statusLine: string }) => void; reject: (e: Error) => void } | null = null;

  const fail = (err: Error) => {
    if (current) {
      const w = current;
      current = null;
      w.reject(err);
    }
  };
  socket.on("error", (err) => fail(err instanceof Error ? err : Error(String(err))));
  socket.on("timeout", () => {
    socket.destroy();
    fail(Error("Timed out connecting to Gmail IMAP (imap.gmail.com:993)"));
  });
  socket.on("close", () => fail(Error("Gmail IMAP connection closed")));

  const checkDone = () => {
    if (!current) return;
    if (current.tag === null) {
      const nl = buffer.indexOf("\r\n");
      if (nl < 0) return;
      const line = buffer.slice(0, nl);
      buffer = buffer.slice(nl + 2);
      const w = current;
      current = null;
      w.resolve({ ok: line.startsWith("* OK"), raw: line, statusLine: line });
      return;
    }
    const re = new RegExp(`(^|\\r\\n)(${current.tag} (OK|NO|BAD)[^\\r\\n]*)\\r\\n`);
    const m = re.exec(buffer);
    if (!m) return;
    const endIdx = m.index + m[0].length;
    const raw = buffer.slice(0, m.index);
    const statusLine = m[2]!;
    const ok = m[3] === "OK";
    buffer = buffer.slice(endIdx);
    const w = current;
    current = null;
    w.resolve({ ok, raw, statusLine });
  };

  socket.on("data", (d: Buffer) => {
    buffer += d.toString("utf8");
    checkDone();
  });

  const waitGreeting = () => new Promise<{ ok: boolean; raw: string; statusLine: string }>((resolve, reject) => {
    current = { tag: null, resolve, reject };
    checkDone();
  });

  const cmd = (statement: string) => new Promise<{ ok: boolean; raw: string; statusLine: string }>((resolve, reject) => {
    const tag = `A${++tagSeq}`;
    current = { tag, resolve, reject };
    socket.write(`${tag} ${statement}\r\n`);
    checkDone();
  });

  const imapQuote = (s: string) => `"${s.replace(/\\/g, "\\\\").replace(/"/g, '\\"')}"`;

  try {
    const hello = await waitGreeting();
    if (!hello.ok) throw Error("Gmail IMAP did not accept the connection");
    const login = await cmd(`LOGIN ${imapQuote(email)} ${imapQuote(appPassword)}`);
    if (!login.ok) {
      throw Error("Google IMAP rejected this email or App Password. Check that IMAP is enabled and your 16-character App Password is valid.");
    }
    const result = await action(cmd);
    await cmd("LOGOUT").catch(() => {});
    return result;
  } finally {
    try { socket.end(); } catch {}
    try { socket.destroy(); } catch {}
  }
}

function parseImapLiterals(raw: string): Array<{ prefix: string; literal: string }> {
  const out: Array<{ prefix: string; literal: string }> = [];
  let pos = 0;
  while (pos < raw.length) {
    const m = /\{(\d+)\}\r\n/.exec(raw.slice(pos));
    if (!m) break;
    const abs = pos + m.index;
    const len = parseInt(m[1]!, 10);
    const prefix = raw.slice(pos, abs);
    const bodyStart = abs + m[0].length;
    const buf = Buffer.from(raw.slice(bodyStart), "utf8");
    const literal = buf.subarray(0, len).toString("utf8");
    out.push({ prefix, literal });
    pos = bodyStart + literal.length;
  }
  return out;
}

export const defaultGmailTransport: GmailTransport = {
  async verify(email, appPassword) {
    await smtpRun(email, appPassword, async () => {});
  },

  async send(input) {
    await smtpRun(input.fromEmail, input.appPassword, async (cmd, sendRaw) => {
      const fromRes = await cmd(`MAIL FROM:<${input.fromEmail}>`);
      if (fromRes.code !== 250) throw Error(`Gmail rejected sender (${fromRes.code}): ${fromRes.text}`);
      const allRcpts = [...input.to, ...input.cc];
      for (const rcpt of allRcpts) {
        const rcptRes = await cmd(`RCPT TO:<${rcpt}>`);
        if (rcptRes.code !== 250 && rcptRes.code !== 251) {
          throw Error(`Gmail rejected recipient ${rcpt} (${rcptRes.code}): ${rcptRes.text}`);
        }
      }
      const dataStart = await cmd("DATA");
      if (dataStart.code !== 354) throw Error(`Gmail SMTP DATA refused (${dataStart.code})`);

      const fromHeader = input.displayName
        ? `${encodeHeaderWord(input.displayName)} <${input.fromEmail}>`
        : input.fromEmail;
      const lines = [
        `From: ${fromHeader}`,
        `To: ${input.to.join(", ")}`,
        ...(input.cc.length ? [`Cc: ${input.cc.join(", ")}`] : []),
        ...(input.replyTo ? [`Reply-To: ${input.replyTo}`] : []),
        `Subject: ${encodeHeaderWord(input.subject)}`,
        `Date: ${new Date().toUTCString()}`,
        `Message-ID: ${input.messageId}`,
        ...(input.inReplyTo ? [`In-Reply-To: ${input.inReplyTo}`, `References: ${input.inReplyTo}`] : []),
        "MIME-Version: 1.0",
        `Content-Type: ${input.html ? "text/html" : "text/plain"}; charset=UTF-8`,
        "Content-Transfer-Encoding: 8bit",
        "",
        input.body.replace(/\r?\n/g, "\r\n").replace(/^\./gm, ".."),
      ];
      const sent = await sendRaw(lines.join("\r\n") + "\r\n.\r\n");
      if (sent.code !== 250) throw Error(`Gmail SMTP failed to accept email (${sent.code}): ${sent.text}`);
    });
  },

  async listInbox(email, appPassword, options) {
    const limit = Math.max(1, Math.min(30, options.limit ?? 12));
    return imapRun(email, appPassword, async (cmd) => {
      const sel = await cmd("EXAMINE INBOX");
      if (!sel.ok) throw Error("Could not open Gmail INBOX");
      const criteria: string[] = [];
      if (options.unreadOnly) criteria.push("UNSEEN");
      const q = (options.query || "").replace(/[\r\n"]/g, " ").trim();
      if (q) criteria.push(`TEXT "${q}"`);
      const searchExpr = criteria.length ? criteria.join(" ") : "ALL";
      const search = await cmd(`UID SEARCH ${searchExpr}`);
      if (!search.ok) return [];
      const searchLine = search.raw.split("\r\n").find((l) => l.startsWith("* SEARCH")) || "";
      const uids = searchLine
        .replace(/^\* SEARCH\s*/, "")
        .trim()
        .split(/\s+/)
        .filter((x) => /^\d+$/.test(x));
      if (!uids.length) return [];
      const slice = uids.slice(-limit).reverse();
      const fetched = await cmd(
        `UID FETCH ${slice.join(",")} (UID FLAGS BODY.PEEK[HEADER.FIELDS (FROM TO SUBJECT DATE MESSAGE-ID IN-REPLY-TO)] BODY.PEEK[TEXT]<0.1000>)`,
      );
      if (!fetched.ok) return [];

      // Split into per-message FETCH blocks
      const blocks = fetched.raw.split(/(?=\* \d+ FETCH )/).filter((b) => b.startsWith("* "));
      const results: Array<{
        uid: string;
        from: string;
        to: string;
        subject: string;
        date: string;
        messageId: string;
        inReplyTo: string;
        snippet: string;
        unread: boolean;
      }> = [];
      for (const block of blocks) {
        const uid = block.match(/UID (\d+)/i)?.[1] || "";
        if (!uid) continue;
        const unread = !/\\Seen/i.test(block.match(/FLAGS \(([^)]*)\)/i)?.[1] || "");
        const literals = parseImapLiterals(block);
        const headerRaw = literals.find((l) => /HEADER\.FIELDS/i.test(l.prefix))?.literal || literals[0]?.literal || "";
        const textRaw = literals.find((l) => /BODY\[TEXT\]/i.test(l.prefix))?.literal || literals[1]?.literal || "";
        const h = parseHeaders(headerRaw);
        const snippet = extractReadableBody(textRaw).replace(/\s+/g, " ").slice(0, 260);
        results.push({
          uid,
          from: h.from || "",
          to: h.to || email,
          subject: h.subject || "(no subject)",
          date: h.date || "",
          messageId: h["message-id"] || "",
          inReplyTo: h["in-reply-to"] || "",
          snippet,
          unread,
        });
      }
      return results.sort((a, b) => Number(b.uid) - Number(a.uid));
    });
  },

  async readMessage(email, appPassword, uid) {
    if (!/^\d+$/.test(uid.trim())) throw Error("Message UID must be a number");
    return imapRun(email, appPassword, async (cmd) => {
      const sel = await cmd("EXAMINE INBOX");
      if (!sel.ok) throw Error("Could not open Gmail INBOX");
      const fetched = await cmd(
        `UID FETCH ${uid.trim()} (UID BODY.PEEK[HEADER.FIELDS (FROM TO SUBJECT DATE MESSAGE-ID IN-REPLY-TO)] BODY.PEEK[TEXT]<0.16000>)`,
      );
      if (!fetched.ok) throw Error("Message not found in Gmail INBOX");
      const literals = parseImapLiterals(fetched.raw);
      const headerRaw = literals.find((l) => /HEADER\.FIELDS/i.test(l.prefix))?.literal || literals[0]?.literal || "";
      const bodyRaw = literals.find((l) => /BODY\[TEXT\]/i.test(l.prefix))?.literal || literals[1]?.literal || "";
      const h = parseHeaders(headerRaw);
      return {
        uid: uid.trim(),
        from: h.from || "",
        to: h.to || email,
        subject: h.subject || "(no subject)",
        date: h.date || "",
        messageId: h["message-id"] || "",
        inReplyTo: h["in-reply-to"] || "",
        body: extractReadableBody(bodyRaw).slice(0, 12000),
      };
    });
  },
};

export class GmailAccounts {
  private accounts: GmailAccountRecord[] = [];
  private history: GmailMailRecord[] = [];

  constructor(
    private store: Store,
    private transport: GmailTransport = defaultGmailTransport,
    private now: () => number = () => Date.now(),
  ) {}

  async init() {
    const saved = await this.store.read<{ schema?: number; accounts?: GmailAccountRecord[]; history?: GmailMailRecord[] }>(
      "gmail-accounts",
      { schema: 1, accounts: [], history: [] },
    );
    this.accounts = Array.isArray(saved.accounts) ? saved.accounts : [];
    this.history = Array.isArray(saved.history) ? saved.history : [];
  }

  private persist() {
    return this.store.write("gmail-accounts", {
      schema: 1,
      accounts: this.accounts,
      history: this.history.slice(-MAX_HISTORY),
    });
  }

  private todayKey(): string {
    return new Date(this.now()).toISOString().slice(0, 10);
  }

  private refreshDailyCounts() {
    const today = this.todayKey();
    for (const acc of this.accounts) {
      if (acc.sentTodayDate !== today) {
        acc.sentToday = 0;
        acc.sentTodayDate = today;
      }
    }
  }

  private toPublic(acc: GmailAccountRecord): PublicGmailAccount {
    const { appPassword: _secret, ...pub } = acc;
    return pub;
  }

  /** Redacts every stored Google App Password from logs, API errors, and tool outputs. */
  redact(value: string): string {
    let out = value;
    for (const acc of this.accounts) {
      if (!acc.appPassword) continue;
      out = out.split(acc.appPassword).join("[redacted]");
      // Also redact 4-char space-grouped form if echoed.
      if (acc.appPassword.length === 16) {
        const grouped = acc.appPassword.match(/.{1,4}/g)?.join(" ");
        if (grouped) out = out.split(grouped).join("[redacted]");
      }
    }
    return out;
  }

  list(): PublicGmailAccount[] {
    this.refreshDailyCounts();
    return this.accounts.map((a) => this.toPublic(a));
  }

  messages(options: { account?: string; direction?: "outbound" | "inbound"; limit?: number } = {}): GmailMailRecord[] {
    const limit = Math.max(1, Math.min(200, options.limit ?? 50));
    const acct = options.account?.trim().toLowerCase();
    return this.history
      .filter((m) => (!acct || m.accountEmail === acct) && (!options.direction || m.direction === options.direction))
      .slice(-limit)
      .reverse();
  }

  private findAccount(emailOrId?: string): GmailAccountRecord {
    this.refreshDailyCounts();
    if (!this.accounts.length) {
      throw Error("No Gmail accounts connected yet. Open Settings → Gmail accounts and add a Google App Password.");
    }
    if (emailOrId && emailOrId.trim()) {
      const needle = emailOrId.trim().toLowerCase();
      const match = this.accounts.find((a) => a.email === needle || a.id.toLowerCase() === needle);
      if (!match) throw Error(`Gmail account not found: ${emailOrId}`);
      return match;
    }
    // Automatic multi-Gmail rotation: choose the ready account with the fewest emails sent today.
    const sorted = [...this.accounts].sort((a, b) => a.sentToday - b.sentToday || (a.lastSentAt ?? 0) - (b.lastSentAt ?? 0));
    return sorted[0]!;
  }

  async add(input: { email: unknown; appPassword: unknown; displayName?: unknown; skipVerify?: boolean }): Promise<PublicGmailAccount> {
    const email = normalizeEmail(input.email);
    const appPassword = normalizeAppPassword(input.appPassword);
    const displayName = typeof input.displayName === "string" ? input.displayName.replace(/[\r\n]+/g, " ").trim().slice(0, 80) : "";

    if (!input.skipVerify) {
      await this.transport.verify(email, appPassword);
    }

    const existing = this.accounts.find((a) => a.email === email);
    const today = this.todayKey();
    if (existing) {
      existing.appPassword = appPassword;
      if (displayName) existing.displayName = displayName;
      existing.status = "ready";
      existing.lastError = undefined;
      await this.persist();
      return this.toPublic(existing);
    }
    if (this.accounts.length >= MAX_ACCOUNTS) throw Error(`Gmail account limit reached (${MAX_ACCOUNTS})`);
    const record: GmailAccountRecord = {
      id: randomUUID(),
      email,
      displayName,
      appPassword,
      sentToday: 0,
      sentTodayDate: today,
      status: "ready",
      createdAt: this.now(),
    };
    this.accounts.push(record);
    await this.persist();
    return this.toPublic(record);
  }

  async test(emailOrId: string): Promise<{ ok: true; email: string }> {
    const acc = this.findAccount(emailOrId);
    try {
      await this.transport.verify(acc.email, acc.appPassword);
      acc.status = "ready";
      acc.lastError = undefined;
      await this.persist();
      return { ok: true, email: acc.email };
    } catch (error: any) {
      acc.status = "error";
      acc.lastError = this.redact(String(error?.message || error)).slice(0, 240);
      await this.persist();
      throw Error(acc.lastError);
    }
  }

  async remove(emailOrId: string): Promise<{ ok: true; removed: string }> {
    const acc = this.findAccount(emailOrId);
    this.accounts = this.accounts.filter((a) => a.id !== acc.id);
    await this.persist();
    return { ok: true, removed: acc.email };
  }

  async send(input: {
    to: unknown;
    subject: unknown;
    body: unknown;
    fromEmail?: unknown;
    cc?: unknown;
    replyTo?: unknown;
    inReplyTo?: unknown;
    html?: boolean;
    botId?: string;
    botName?: string;
  }) {
    const to = parseAddressList(input.to);
    if (!to.length) throw Error("Enter at least one recipient email address in 'to'");
    const cc = parseAddressList(input.cc);
    const subject = typeof input.subject === "string" ? input.subject.replace(/[\r\n]+/g, " ").trim().slice(0, 300) : "";
    if (!subject) throw Error("Email subject is required");
    const body = typeof input.body === "string" ? input.body.slice(0, 40000) : "";
    if (!body.trim()) throw Error("Email body is required");
    const replyTo = typeof input.replyTo === "string" && input.replyTo.trim() ? normalizeEmail(input.replyTo) : undefined;
    const inReplyTo = typeof input.inReplyTo === "string" ? input.inReplyTo.replace(/[\r\n]+/g, "").trim().slice(0, 240) || undefined : undefined;

    const acc = this.findAccount(typeof input.fromEmail === "string" ? input.fromEmail : undefined);
    const domain = acc.email.split("@")[1] || "gmail.com";
    const messageId = `<${randomUUID()}@${domain}>`;

    try {
      await this.transport.send({
        fromEmail: acc.email,
        displayName: acc.displayName,
        appPassword: acc.appPassword,
        to,
        cc,
        replyTo,
        subject,
        body,
        html: input.html === true,
        messageId,
        inReplyTo,
      });
      acc.sentToday += 1;
      acc.sentTodayDate = this.todayKey();
      acc.lastSentAt = this.now();
      acc.status = "ready";
      acc.lastError = undefined;

      const record: GmailMailRecord = {
        id: randomUUID(),
        accountEmail: acc.email,
        direction: "outbound",
        fromEmail: acc.email,
        toEmail: to.join(", "),
        subject,
        snippet: body.replace(/\s+/g, " ").trim().slice(0, 220),
        body: body.slice(0, 8000),
        messageId,
        inReplyTo,
        botId: input.botId,
        botName: input.botName,
        time: this.now(),
      };
      this.history.push(record);
      await this.persist();
      return { ok: true, id: record.id, messageId, fromEmail: acc.email, toEmail: record.toEmail, subject, sentToday: acc.sentToday, sentAt: record.time };
    } catch (error: any) {
      acc.status = "error";
      acc.lastError = this.redact(String(error?.message || error)).slice(0, 240);
      await this.persist();
      throw Error(acc.lastError);
    }
  }

  async listInbox(options: { account?: string; query?: string; unreadOnly?: boolean; limit?: number } = {}) {
    const targets = options.account?.trim() ? [this.findAccount(options.account)] : [...this.accounts];
    if (!targets.length) throw Error("No Gmail accounts connected yet. Add one in Settings → Gmail accounts.");
    const perAccountLimit = Math.max(1, Math.min(25, options.limit ?? 10));
    const all: Array<{
      accountEmail: string;
      uid: string;
      from: string;
      to: string;
      subject: string;
      date: string;
      messageId: string;
      inReplyTo: string;
      snippet: string;
      unread: boolean;
    }> = [];
    const errors: string[] = [];

    for (const acc of targets) {
      try {
        const msgs = await this.transport.listInbox(acc.email, acc.appPassword, {
          query: options.query,
          unreadOnly: options.unreadOnly,
          limit: perAccountLimit,
        });
        for (const msg of msgs) {
          all.push({ accountEmail: acc.email, ...msg });
        }
      } catch (error: any) {
        errors.push(`${acc.email}: ${this.redact(String(error?.message || error))}`);
      }
    }
    return { messages: all, errors };
  }

  async syncInbox(account?: string, limit = 15) {
    const { messages, errors } = await this.listInbox({ account, limit });
    let syncedCount = 0;
    for (const msg of messages) {
      const dedupeKey = msg.messageId || `${msg.accountEmail}:${msg.uid}`;
      const exists = this.history.some(
        (h) => h.direction === "inbound" && ((msg.messageId && h.messageId === msg.messageId) || (h.accountEmail === msg.accountEmail && h.uid === msg.uid)),
      );
      if (exists) continue;
      const parsedTime = msg.date ? Date.parse(msg.date) : NaN;
      this.history.push({
        id: randomUUID(),
        accountEmail: msg.accountEmail,
        direction: "inbound",
        fromEmail: msg.from,
        toEmail: msg.to || msg.accountEmail,
        subject: msg.subject,
        snippet: msg.snippet,
        body: msg.snippet,
        uid: msg.uid,
        messageId: dedupeKey,
        inReplyTo: msg.inReplyTo,
        time: Number.isFinite(parsedTime) ? parsedTime : this.now(),
      });
      syncedCount++;
    }
    if (syncedCount > 0) await this.persist();
    return { syncedCount, totalMessages: messages.length, errors };
  }

  async readMessage(account: string | undefined, uid: string) {
    const acc = this.findAccount(account);
    const full = await this.transport.readMessage(acc.email, acc.appPassword, uid);
    return { accountEmail: acc.email, ...full };
  }

  /** Agent tools automatically attached to every PockoBots bot and Space. */
  toolsFor(botId: string, botName: string): AgentTool<any>[] {
    return [
      {
        name: "gmail_list_accounts",
        label: "List connected Gmail accounts",
        description: "List all Gmail accounts connected via Google App Password on this phone (supports multiple inboxes). Never returns passwords.",
        parameters: Type.Object({}),
        execute: async () => ({
          content: [{ type: "text", text: JSON.stringify({ accounts: this.list(), appPasswordsUrl: GOOGLE_APP_PASSWORDS_URL }) }],
          details: {},
        }),
      },
      {
        name: "gmail_send_email",
        label: "Send an email via Gmail",
        description: "Send an email from a connected Gmail account (App Password SMTP). If from_email is omitted, automatically picks/rotates across connected Gmail accounts. Supports to, cc, reply_to, in_reply_to (for threading replies), and optional HTML.",
        parameters: Type.Object({
          to: Type.String({ description: "Recipient email address (or comma-separated list)" }),
          subject: Type.String({ maxLength: 300 }),
          body: Type.String({ maxLength: 40000 }),
          from_email: Type.Optional(Type.String({ description: "Specific connected Gmail address to send from; omit to auto-rotate." })),
          cc: Type.Optional(Type.String({ description: "Optional comma-separated CC addresses" })),
          reply_to: Type.Optional(Type.String()),
          in_reply_to: Type.Optional(Type.String({ description: "Original Message-ID when replying to an email thread" })),
          html: Type.Optional(Type.Boolean({ description: "Set true if body is HTML" })),
        }),
        execute: async (_id, p: any) => {
          const sent = await this.send({
            to: p.to,
            subject: p.subject,
            body: p.body,
            fromEmail: p.from_email,
            cc: p.cc,
            replyTo: p.reply_to,
            inReplyTo: p.in_reply_to,
            html: p.html === true,
            botId,
            botName,
          });
          return { content: [{ type: "text", text: this.redact(JSON.stringify(sent)) }], details: {} };
        },
      },
      {
        name: "gmail_list_messages",
        label: "Read Gmail inbox",
        description: "Read or search recent emails from one or all connected Gmail accounts via IMAP (no OAuth needed). Returns UID, sender, subject, date, and snippet.",
        parameters: Type.Object({
          account: Type.Optional(Type.String({ description: "Connected Gmail email; omit to check all connected Gmail accounts." })),
          query: Type.Optional(Type.String({ description: "Optional text search query" })),
          unread_only: Type.Optional(Type.Boolean({ description: "Set true to return only unread emails" })),
          limit: Type.Optional(Type.Number({ minimum: 1, maximum: 25 })),
        }),
        execute: async (_id, p: any) => {
          const result = await this.listInbox({
            account: p.account,
            query: p.query,
            unreadOnly: p.unread_only === true,
            limit: p.limit,
          });
          return { content: [{ type: "text", text: this.redact(JSON.stringify(result)) }], details: {} };
        },
      },
      {
        name: "gmail_read_message",
        label: "Read full Gmail message",
        description: "Read the full headers and text body of a specific Gmail message by UID (from gmail_list_messages).",
        parameters: Type.Object({
          uid: Type.String({ description: "Numeric IMAP UID returned by gmail_list_messages" }),
          account: Type.Optional(Type.String({ description: "Connected Gmail address that owns this message" })),
        }),
        execute: async (_id, p: any) => {
          const msg = await this.readMessage(p.account, String(p.uid || ""));
          return { content: [{ type: "text", text: this.redact(JSON.stringify(msg)) }], details: {} };
        },
      },
    ];
  }

  promptSummary(): string {
    const connected = this.list();
    if (!connected.length) {
      return "Gmail (App Password): no Gmail accounts connected yet. If the owner asks to read or send Gmail, direct them to Settings → Gmail accounts (or Marketplace → Gmail) to paste a Google App Password from https://myaccount.google.com/apppasswords (no OAuth required).";
    }
    const list = connected.map((a) => `${a.email} (${a.sentToday} sent today)`).join(", ");
    return `Connected Gmail accounts (App Password — read & send ready): ${list}. Use gmail_list_accounts, gmail_list_messages, gmail_read_message, and gmail_send_email directly (omit from_email to auto-rotate across accounts, or specify from_email to send from a particular Gmail).`;
  }
}
