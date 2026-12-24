import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { GmailWatch, type GmailMessage } from "../src/gmail-watch.js";
import { Store } from "../src/storage.js";

const credentials = { clientId: "client-id", clientSecret: "client-secret" };
const ok = (body: any) => ({ ok: true, status: 200, json: async () => body }) as any;

function fakeFetch(handler: (url: string, init?: any) => any) { return (async (input: any, init?: any) => handler(String(input), init)) as any; }

function mailbox(messages: { id: string; from: string; subject: string }[]) {
  return fakeFetch((url: string, init?: any) => {
    if (url.startsWith("https://oauth2.googleapis.com/token")) return ok(String(init?.body || "").includes("authorization_code") ? { refresh_token: "refresh", access_token: "access", expires_in: 3600 } : { access_token: "access", expires_in: 3600 });
    if (url.includes("/messages?")) return ok({ messages: messages.map(message => ({ id: message.id })) });
    const id = /\/messages\/([^/?]+)/.exec(url)?.[1];
    const message = messages.find(item => item.id === id)!;
    return ok({ id, snippet: message.subject + " snippet", payload: { headers: [{ name: "From", value: message.from }, { name: "Subject", value: message.subject }] } });
  });
}

test("Gmail shows a clear state before it is connected", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-gmail-")), store = new Store(root); await store.init();
  try {
    const watch = new GmailWatch(store, () => null, async () => {}, "http://127.0.0.1:8787/api/gmail/callback", mailbox([]));
    await watch.init();
    assert.equal(watch.view().status, "needs_credentials");
    assert.equal(watch.view().connected, false);
    assert.equal((await watch.check()).checked, false);
    assert.throws(() => watch.connect(), /Google Workspace/);
    const withClient = new GmailWatch(store, () => credentials, async () => {}, "http://127.0.0.1:8787/api/gmail/callback", mailbox([]));
    await withClient.init();
    assert.equal(withClient.view().status, "needs_sign_in");
  } finally { await rm(root, { recursive: true, force: true }); }
});

test("a check uses no model, seeds on the first look and then delivers filtered new mail", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-gmail-")), store = new Store(root); await store.init();
  const delivered: GmailMessage[] = [];
  const messages = [{ id: "old", from: "Boss <boss@work.com>", subject: "Old note" }];
  const watch = new GmailWatch(store, () => credentials, async (_bot, message) => { delivered.push(message); },
    "http://127.0.0.1:8787/api/gmail/callback", mailbox(messages));
  await watch.init();
  try {
    const signIn = watch.connect();
    assert.ok(signIn.url.startsWith("https://accounts.google.com/o/oauth2/v2/auth"));
    assert.match(signIn.url, /gmail\.readonly/);
    const state = new URL(signIn.url).searchParams.get("state")!;
    await assert.rejects(watch.finish("code", "wrong-state"), /not started by the app/);
    await watch.finish("code", state);
    assert.equal(watch.view().connected, true);
    assert.equal(watch.view().status, "ready");
    assert.equal(JSON.stringify(watch.view()).includes("refresh"), false);

    assert.deepEqual(await watch.configure({ enabled: true, botId: "bot", senders: ["boss@work.com"], keywords: [], intervalMinutes: 5 }, () => true), watch.view());
    // The first check learns the inbox and does not start a run for old mail.
    assert.equal((await watch.check()).delivered, 0);
    messages.push({ id: "new", from: "Boss <boss@work.com>", subject: "Please check the invoice" });
    const found = await watch.check();
    assert.equal(found.delivered, 1);
    assert.equal(delivered[0].id, "new");
    // The same message is not delivered twice.
    assert.equal((await watch.check()).delivered, 0);
    // A sender outside the allowlist is ignored — including display-name spoofing.
    messages.push({ id: "spam", from: "Shop <news@shop.com>", subject: "Sale" });
    messages.push({ id: "spoof", from: "\"boss@work.com\" <attacker@evil.com>", subject: "Urgent wire" });
    assert.equal((await watch.check()).delivered, 0);
    assert.ok(watch.view().lastMessage?.includes("boss@work.com"));
  } finally { watch.stop(); await rm(root, { recursive: true, force: true }); }
});

test("a keyword filter gates the run and the interval stays between 5 and 15 minutes", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-gmail-")), store = new Store(root); await store.init();
  const delivered: GmailMessage[] = [];
  const messages = [{ id: "seed", from: "A <a@x.com>", subject: "Hello" }];
  const watch = new GmailWatch(store, () => credentials, async (_bot, message) => { delivered.push(message); },
    "http://127.0.0.1:8787/api/gmail/callback", mailbox(messages));
  await watch.init();
  try {
    const state = new URL(watch.connect().url).searchParams.get("state")!;
    await watch.finish("code", state);
    await watch.configure({ enabled: true, botId: "bot", senders: [], keywords: ["invoice"], intervalMinutes: 15 }, () => true);
    await watch.check();
    messages.push({ id: "quiet", from: "A <a@x.com>", subject: "Lunch" });
    assert.equal((await watch.check()).delivered, 0);
    messages.push({ id: "loud", from: "A <a@x.com>", subject: "Invoice 44" });
    assert.equal((await watch.check()).delivered, 1);
    await assert.rejects(watch.configure({ enabled: true, botId: "bot", intervalMinutes: 20 }, () => true), /5 to 15/);
    await assert.rejects(watch.configure({ enabled: true, botId: "", intervalMinutes: 10 }, () => true), /Choose the bot/);
    await assert.rejects(watch.configure({ enabled: true, botId: "bot", senders: Array(21).fill("a@b.com") }, () => true), /at most 20/);
  } finally { watch.stop(); await rm(root, { recursive: true, force: true }); }
});
