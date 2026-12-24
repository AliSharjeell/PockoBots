import { randomBytes, timingSafeEqual } from "node:crypto";
import type { Store } from "./storage.js";

/**
 * Gmail checking without model tokens.
 *
 * A timer asks the Gmail API for unread messages every few minutes. No model runs during this
 * check. A bot run starts only when a new message passes the owner's filters.
 *
 * The OAuth client comes from the Google Workspace connection the app already stores. The Gmail
 * read-only sign-in is kept in app state, never in a log or a message.
 */
export type GmailMessage = { id: string; from: string; subject: string; snippet: string };
export type GoogleCredentials = { clientId: string; clientSecret: string };
export type GmailWatchLog = { enabled: boolean; botId: string; senders: string[]; keywords: string[]; intervalMinutes: number;
  connected: boolean; status: "off" | "needs_credentials" | "needs_sign_in" | "ready" | "error"; lastCheck?: number; lastRun?: number;
  lastError?: string; lastMessage?: string; note: string };
type State = { enabled: boolean; botId: string; senders: string[]; keywords: string[]; intervalMinutes: number;
  known: string[]; seeded?: boolean; lastCheck?: number; lastRun?: number; lastError?: string; lastMessage?: string;
  refreshToken?: string; pendingState?: string; pendingAt?: number };

const SCOPE = "https://www.googleapis.com/auth/gmail.readonly";
const TOKEN_URL = "https://oauth2.googleapis.com/token";
const API = "https://gmail.googleapis.com/gmail/v1/users/me";
const NOTE = "Checks run every few minutes on this phone. For instant delivery, a webhook or Google Pub/Sub push is needed; this build does not set that up.";

const empty: State = { enabled: false, botId: "", senders: [], keywords: [], intervalMinutes: 10, known: [] };

function text(value: unknown, label: string, limit: number) {
  if (typeof value !== "string") throw Error(label + " must be text");
  if (value.length > limit) throw Error(label + " is too long");
  return value.trim();
}
function names(value: unknown, label: string, count: number, limit: number) {
  if (value === undefined) return [];
  if (!Array.isArray(value) || value.length > count) throw Error("Use at most " + count + " " + label);
  return [...new Set(value.map(item => text(item, label, limit)).filter(Boolean))];
}

export class GmailWatch {
  private state: State = { ...empty };
  private timer?: ReturnType<typeof setInterval>;
  private checking = false;
  private access?: { token: string; expires: number };
  constructor(private store: Store, private credentials: () => GoogleCredentials | null,
    private deliver: (botId: string, message: GmailMessage) => Promise<void>,
    private redirect: string, private fetchImpl: typeof fetch = fetch) {}
  async init() {
    this.state = { ...empty, ...await this.store.read<State>("gmail-watch", empty) };
    if (this.state.enabled) this.start();
  }
  private persist() { return this.store.write("gmail-watch", this.state); }
  private start() {
    this.stop();
    this.timer = setInterval(() => { void this.check().catch(() => {}); }, this.state.intervalMinutes * 60000);
    this.timer.unref();
  }
  stop() { if (this.timer) clearInterval(this.timer); this.timer = undefined; }
  redact(value: string) {
    let out = value;
    for (const secret of [this.state.refreshToken, this.access?.token]) {
      if (secret) out = out.split(secret).join("[redacted]");
    }
    return out;
  }
  private status(): GmailWatchLog["status"] {
    if (!this.credentials()) return "needs_credentials";
    if (!this.state.refreshToken) return "needs_sign_in";
    return this.state.lastError ? "error" : "ready";
  }
  view(): GmailWatchLog {
    return { enabled: this.state.enabled, botId: this.state.botId, senders: [...this.state.senders], keywords: [...this.state.keywords],
      intervalMinutes: this.state.intervalMinutes, connected: !!this.state.refreshToken, status: this.status(),
      lastCheck: this.state.lastCheck, lastRun: this.state.lastRun, lastError: this.state.lastError, lastMessage: this.state.lastMessage, note: NOTE };
  }
  async configure(input: any, botExists: (id: string) => boolean) {
    if (!input || typeof input !== "object" || Array.isArray(input)) throw Error("Invalid Gmail settings");
    const botId = text(input.botId ?? "", "Bot", 80);
    if (input.enabled === true && !botId) throw Error("Choose the bot that answers new email");
    if (botId && !botExists(botId)) throw Error("Bot not found");
    const interval = input.intervalMinutes === undefined ? this.state.intervalMinutes : Number(input.intervalMinutes);
    if (!Number.isInteger(interval) || interval < 5 || interval > 15) throw Error("Check every 5 to 15 minutes");
    this.state.botId = botId; this.state.enabled = input.enabled === true;
    this.state.senders = names(input.senders, "senders", 20, 120).map(sender => sender.toLowerCase());
    this.state.keywords = names(input.keywords, "keywords", 20, 40).map(word => word.toLowerCase());
    this.state.intervalMinutes = interval;
    await this.persist();
    if (this.state.enabled) this.start(); else this.stop();
    return this.view();
  }
  /** The Google sign-in link. It asks for read-only Gmail access and returns to this phone. */
  connect() {
    const credentials = this.credentials();
    if (!credentials) throw Error("Add the Google Workspace connection with its OAuth client first. The Gmail check uses the same client.");
    this.state.pendingState = randomBytes(16).toString("hex"); this.state.pendingAt = Date.now();
    void this.persist().catch(() => {});
    const url = new URL("https://accounts.google.com/o/oauth2/v2/auth");
    url.searchParams.set("client_id", credentials.clientId);
    url.searchParams.set("redirect_uri", this.redirect);
    url.searchParams.set("response_type", "code");
    url.searchParams.set("scope", SCOPE);
    url.searchParams.set("access_type", "offline");
    url.searchParams.set("prompt", "consent");
    url.searchParams.set("state", this.state.pendingState!);
    return { url: url.href };
  }
  async finish(code: unknown, state: unknown) {
    if (typeof code !== "string" || !code || code.length > 4000 || typeof state !== "string") throw Error("Invalid Google sign-in reply");
    const expected = this.state.pendingState || "";
    const match = expected.length > 0 && expected.length === state.length && timingSafeEqual(Buffer.from(expected), Buffer.from(state));
    if (!match) throw Error("This Google sign-in was not started by the app");
    if (!this.state.pendingAt || Date.now() - this.state.pendingAt > 900000) throw Error("The Google sign-in expired. Start it again.");
    const credentials = this.credentials();
    if (!credentials) throw Error("The Google Workspace OAuth client is missing");
    const reply = await this.fetchImpl(TOKEN_URL, { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ code, client_id: credentials.clientId, client_secret: credentials.clientSecret,
        redirect_uri: this.redirect, grant_type: "authorization_code" }).toString(), signal: AbortSignal.timeout(30000) });
    const data: any = await reply.json().catch(() => ({}));
    if (!reply.ok || typeof data.refresh_token !== "string" || !data.refresh_token) throw Error("Google did not return a lasting sign-in. Remove the app from your Google account, then connect again.");
    this.state.refreshToken = data.refresh_token; this.state.pendingState = undefined; this.state.pendingAt = undefined;
    this.state.lastError = undefined; this.state.known = []; this.state.seeded = false; this.access = undefined;
    await this.persist(); return this.view();
  }
  async disconnect() {
    this.state.refreshToken = undefined; this.state.known = []; this.state.seeded = false; this.state.lastError = undefined; this.access = undefined;
    await this.persist(); return this.view();
  }
  private async token() {
    if (this.access && this.access.expires > Date.now() + 60000) return this.access.token;
    const credentials = this.credentials();
    if (!credentials) throw Error("The Google Workspace OAuth client is missing");
    if (!this.state.refreshToken) throw Error("Gmail is not connected");
    const reply = await this.fetchImpl(TOKEN_URL, { method: "POST", headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ client_id: credentials.clientId, client_secret: credentials.clientSecret,
        refresh_token: this.state.refreshToken, grant_type: "refresh_token" }).toString(), signal: AbortSignal.timeout(30000) });
    const data: any = await reply.json().catch(() => ({}));
    if (!reply.ok || typeof data.access_token !== "string") throw Error("Google refused the saved Gmail sign-in. Connect Gmail again.");
    this.access = { token: data.access_token, expires: Date.now() + (Number(data.expires_in) || 3600) * 1000 };
    return data.access_token;
  }
  private query() {
    const parts = ["is:unread"];
    if (this.state.senders.length) parts.push("(" + this.state.senders.map(sender => "from:" + sender).join(" OR ") + ")");
    if (this.state.keywords.length) parts.push("(" + this.state.keywords.map(word => "subject:" + word).join(" OR ") + ")");
    return parts.join(" ");
  }
  private static senderAddress(fromHeader: string): string {
    const bracket = fromHeader.match(/<([^<>\s]+@[^<>\s]+)>/);
    if (bracket?.[1]) return bracket[1].toLowerCase();
    const bare = fromHeader.match(/[^\s<>,"']+@[^\s<>,"']+/);
    return (bare?.[0] || "").toLowerCase();
  }
  private matches(message: GmailMessage) {
    const addr = GmailWatch.senderAddress(message.from);
    const body = (message.subject + " " + message.snippet).toLowerCase();
    if (this.state.senders.length) {
      const ok = this.state.senders.some(sender => {
        if (!addr) return false;
        if (sender.startsWith("@")) return addr.endsWith(sender);
        if (sender.includes("@")) return addr === sender;
        return addr === sender || addr.endsWith("@" + sender) || addr.endsWith("." + sender);
      });
      if (!ok) return false;
    }
    if (this.state.keywords.length && !this.state.keywords.some(word => body.includes(word))) return false;
    return true;
  }
  /** One check. It uses no model tokens. */
  async check(manual = false) {
    if (this.checking) return { status: this.status(), checked: false, found: 0, delivered: 0 };
    if (!this.credentials()) return { status: this.status(), checked: false, found: 0, delivered: 0 };
    if (!this.state.refreshToken) return { status: this.status(), checked: false, found: 0, delivered: 0 };
    this.checking = true;
    try {
      const token = await this.token();
      const reply = await this.fetchImpl(API + "/messages?maxResults=15&q=" + encodeURIComponent(this.query()), {
        headers: { Authorization: "Bearer " + token }, signal: AbortSignal.timeout(30000) });
      if (reply.status === 401) { this.state.refreshToken = undefined; this.access = undefined; throw Error("Google refused the saved Gmail sign-in. Connect Gmail again."); }
      if (!reply.ok) throw Error("Gmail did not answer the check. It will try again later.");
      const list: any = await reply.json().catch(() => ({}));
      const ids: string[] = (Array.isArray(list.messages) ? list.messages : []).map((item: any) => item?.id).filter((id: any) => typeof id === "string");
      const seeded = this.state.seeded === true || this.state.known.length > 0;
      const fresh = ids.filter(id => !this.state.known.includes(id)).slice(0, 5);
      this.state.known = [...ids, ...this.state.known.filter(id => !ids.includes(id))].slice(0, 200);
      this.state.seeded = true;
      this.state.lastCheck = Date.now(); this.state.lastError = undefined;
      let delivered = 0;
      for (const id of fresh) {
        const detail = await this.fetchImpl(API + "/messages/" + encodeURIComponent(id) + "?format=metadata&metadataHeaders=From&metadataHeaders=Subject&metadataHeaders=Date", {
          headers: { Authorization: "Bearer " + token }, signal: AbortSignal.timeout(30000) });
        if (!detail.ok) continue;
        const body: any = await detail.json().catch(() => ({}));
        const header = (name: string) => (Array.isArray(body?.payload?.headers) ? body.payload.headers : []).find((item: any) => String(item?.name).toLowerCase() === name)?.value || "";
        const message: GmailMessage = { id, from: String(header("from")), subject: String(header("subject")), snippet: String(body.snippet || "") };
        if (!this.matches(message)) continue;
        if (!seeded) continue; // The first check only learns what is already in the inbox.
        if (!this.state.botId) continue;
        await this.deliver(this.state.botId, message);
        delivered++;
        this.state.lastMessage = "New email from " + (message.from || "unknown") + ": " + (message.subject || "(no subject)");
      }
      if (delivered) this.state.lastRun = Date.now();
      await this.persist();
      return { status: this.status(), checked: true, found: fresh.length, delivered };
    } catch (error: any) {
      this.state.lastError = String(error?.message || error).slice(0, 300);
      await this.persist().catch(() => {});
      if (manual) throw Error(this.state.lastError);
      return { status: this.status(), checked: false, found: 0, delivered: 0 };
    } finally { this.checking = false; }
  }
}
