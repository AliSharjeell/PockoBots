import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { Store } from "../src/storage.js";
import { GmailAccounts, GOOGLE_APP_PASSWORDS_URL, normalizeAppPassword, type GmailTransport } from "../src/gmail-accounts.js";

test("multi-Gmail App Password connects multiple accounts, strips spaces, rotates sends, reads inbox, and redacts secrets", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-gmail-accts-"));
  const store = new Store(root);
  await store.init();

  const verified: Array<{ email: string; pass: string }> = [];
  const sentLog: Array<{ fromEmail: string; to: string[]; subject: string; body: string }> = [];

  const transport: GmailTransport = {
    async verify(email, pass) {
      if (pass === "badpassword12345") throw Error("Invalid App Password");
      verified.push({ email, pass });
    },
    async send(input) {
      sentLog.push({ fromEmail: input.fromEmail, to: input.to, subject: input.subject, body: input.body });
    },
    async listInbox(email) {
      return [
        {
          uid: "101",
          from: "Client <client@example.com>",
          to: email,
          subject: "Quick question",
          date: "2026-12-25T10:00:00Z",
          messageId: `<msg-101-${email}@example.com>`,
          inReplyTo: "",
          snippet: "Can we meet tomorrow?",
          unread: true,
        },
      ];
    },
    async readMessage(email, _pass, uid) {
      return {
        uid,
        from: "Client <client@example.com>",
        to: email,
        subject: "Quick question",
        date: "2026-12-25T10:00:00Z",
        messageId: `<msg-101-${email}@example.com>`,
        inReplyTo: "",
        body: "Can we meet tomorrow at 3 PM?",
      };
    },
  };

  try {
    assert.equal(GOOGLE_APP_PASSWORDS_URL, "https://myaccount.google.com/apppasswords");
    assert.equal(normalizeAppPassword("abcd efgh ijkl mnop"), "abcdefghijklmnop");

    const gmail = new GmailAccounts(store, transport);
    await gmail.init();

    // Connect two separate Gmail accounts with spaces in App Passwords.
    const first = await gmail.add({ email: "One@Gmail.com", appPassword: "abcd efgh ijkl mnop", displayName: "Ali Main" });
    const second = await gmail.add({ email: "two@gmail.com", appPassword: "qrst uvwx yzab cdef", displayName: "Ali Outreach" });
    assert.equal(first.email, "one@gmail.com");
    assert.equal(second.email, "two@gmail.com");
    assert.equal(verified[0]?.pass, "abcdefghijklmnop");
    assert.equal("appPassword" in first, false);

    // Rejects invalid App Passwords cleanly.
    await assert.rejects(
      gmail.add({ email: "bad@gmail.com", appPassword: "badp assw ord1 2345" }),
      /Invalid App Password/,
    );

    // Bot tools: auto-rotate across connected accounts when from_email is omitted!
    const tools = gmail.toolsFor("bot-1", "Outreach Bot");
    const sendTool = tools.find((t) => t.name === "gmail_send_email")!;
    const listTool = tools.find((t) => t.name === "gmail_list_messages")!;
    const readTool = tools.find((t) => t.name === "gmail_read_message")!;

    const r1 = JSON.parse((await sendTool.execute("c1", { to: "alice@example.com", subject: "Hello 1", body: "First email" })).content[0].text);
    const r2 = JSON.parse((await sendTool.execute("c2", { to: "bob@example.com", subject: "Hello 2", body: "Second email" })).content[0].text);
    assert.equal(r1.fromEmail, "one@gmail.com");
    assert.equal(r2.fromEmail, "two@gmail.com");
    assert.equal(sentLog.length, 2);

    // Explicit from_email targets that exact Gmail account.
    const r3 = JSON.parse((await sendTool.execute("c3", { from_email: "one@gmail.com", to: "carol@example.com", subject: "Hello 3", body: "Third email" })).content[0].text);
    assert.equal(r3.fromEmail, "one@gmail.com");

    // Read across all connected inboxes + read full message.
    const inbox = JSON.parse((await listTool.execute("c4", { unread_only: true })).content[0].text);
    assert.equal(inbox.messages.length, 2);
    const full = JSON.parse((await readTool.execute("c5", { account: "two@gmail.com", uid: "101" })).content[0].text);
    assert.match(full.body, /3 PM/);

    // Sync inbox stores inbound messages alongside sent messages.
    const sync = await gmail.syncInbox();
    assert.equal(sync.syncedCount, 2);
    assert.equal(gmail.messages().length, 5);

    // Secret redaction covers both compact and space-grouped App Passwords.
    assert.equal(gmail.redact("leaked abcdefghijklmnop and abcd efgh ijkl mnop"), "leaked [redacted] and [redacted]");

    // Persists across restart and removes cleanly.
    const reloaded = new GmailAccounts(store, transport);
    await reloaded.init();
    assert.equal(reloaded.list().length, 2);
    await reloaded.remove("one@gmail.com");
    assert.deepEqual(reloaded.list().map((a) => a.email), ["two@gmail.com"]);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
