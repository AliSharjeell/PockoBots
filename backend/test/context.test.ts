import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { SUMMARY_THRESHOLD, contextLabel, contextLimit, conversationTokens, estimateTokens, shouldSummarize, summaryDue } from "../src/context.js";
import { Bots } from "../src/bots.js";
import { Store } from "../src/storage.js";
import { Workspace } from "../src/workspace.js";
import { Sessions } from "../src/sessions.js";
import { Processes } from "../src/processes.js";
import type { SubscriptionProviders } from "../src/providers.js";

async function makeBots() {
  const root = await mkdtemp(join(tmpdir(), "pocko-context-"));
  const store = new Store(join(root, "state"));
  await store.init();
  const workspace = new Workspace(join(root, "workspace"));
  await workspace.init();
  const seen: any[] = [];
  let answer = "A short summary of the work";
  let fail = false;
  const runtime = {
    run: async (_id: string, options: any) => {
      seen.push(options);
      if (fail) throw Error("Provider refused the summary");
      return answer;
    },
  } as unknown as SubscriptionProviders;
  const settings = { executionProvider: "codex", providerModel: "default", addressAs: "" } as any;
  const sessions = new Sessions(store, workspace, new Processes(() => {}), () => settings, () => {}, undefined, runtime);
  await sessions.init();
  const bots = new Bots(
    store, { workspace: async () => workspace, list: () => [] } as any, sessions,
    { anyBusy: () => false } as any,
    { list: () => [], require: () => {}, tools: async () => [] } as any,
    () => {}, (text: string) => text
  );
  await bots.init();
  return { bots, sessions, seen, setAnswer: (value: string) => { answer = value; }, setFail: (value: boolean) => { fail = value; } };
}

async function waitFor(seen: any[], count: number) {
  for (let i = 0; i < 400 && seen.length < count; i++) await new Promise((r) => setTimeout(r, 15));
  assert.ok(seen.length >= count, "the bot did not run");
}

test("the estimate grows with the conversation and with the prompt", () => {
  assert.equal(estimateTokens("abcd"), 1);
  const one = conversationTokens([{ content: "Hello there" }]);
  const two = conversationTokens([{ content: "Hello there" }, { content: "And a longer answer about the project files" }]);
  assert.ok(two > one);
  assert.ok(conversationTokens([{ content: "Hi" }], "system prompt text") > conversationTokens([{ content: "Hi" }]));
});

test("the header shows the estimate and the model limit is known", () => {
  assert.equal(contextLabel(12400, 128000), "12k / 128k");
  assert.equal(contextLimit("claude-sonnet"), 200000);
  assert.equal(contextLimit("gemini-2.5-pro"), 1000000);
  assert.equal(contextLimit("some-local-model"), 128000);
});

test("the threshold is crossed once and a growth of a quarter starts the next summary", () => {
  const max = 1000;
  const threshold = max * SUMMARY_THRESHOLD;
  assert.equal(shouldSummarize(threshold - 1, max), false);
  assert.equal(shouldSummarize(threshold, max), true);
  assert.equal(summaryDue(threshold, max, undefined), true);
  // After a summary at 800, the same size never starts another one.
  assert.equal(summaryDue(threshold, max, threshold), false);
  assert.equal(summaryDue(threshold + 50, max, threshold), false);
  assert.equal(summaryDue(threshold * 1.3, max, threshold), true);
});

test("a bot with a model reaches its own model, and a bot without one keeps the default", async () => {
  const { bots, sessions, seen } = await makeBots();
  const withModel = await bots.create({ name: "Alpha", role: "Helper", model: "claude-sonnet" });
  const plain = await bots.create({ name: "Beta", role: "Helper" });
  for (const bot of [withModel, plain]) sessions.setTrust(bot.sessionId, true);
  await bots.sendOwnerMessage(withModel.id, "Hello");
  await waitFor(seen, 1);
  assert.equal(seen[0].model, "claude-sonnet");
  await bots.sendOwnerMessage(plain.id, "Hello");
  await waitFor(seen, 2);
  // No model of its own, so the provider path uses the app's model.
  assert.equal(seen[1].model, "default");
  await bots.close();
});

test("custom instructions come after the role and before the shared memory", async () => {
  const { bots, sessions, seen } = await makeBots();
  await bots.appendSharedMemory("The owner works in Algiers.");
  const bot = await bots.create({ name: "Alpha", role: "You are the helper bot.", systemPrompt: "Answer in short lines." });
  sessions.setTrust(bot.sessionId, true);
  await bots.sendOwnerMessage(bot.id, "Hello");
  await waitFor(seen, 1);
  const prompt = String(seen[0].prompt);
  const role = prompt.indexOf("You are the helper bot.");
  const custom = prompt.indexOf("Answer in short lines.");
  const shared = prompt.indexOf("The owner works in Algiers.");
  assert.ok(role >= 0 && custom > role, "the custom instructions follow the role");
  assert.ok(shared > custom, "the shared memory comes after the custom instructions");
  await bots.close();
});

test("a summary replaces the sent history and a failed summary keeps it", async () => {
  const { bots, sessions, seen, setAnswer, setFail } = await makeBots();
  const bot = await bots.create({ name: "Alpha", role: "Helper" });
  sessions.setTrust(bot.sessionId, true);
  await bots.sendOwnerMessage(bot.id, "The owner chose the blue theme.");
  await waitFor(seen, 1);

  setAnswer("The owner chose the blue theme.");
  const summary = await bots.summarize(bot.id);
  assert.equal(summary, "The owner chose the blue theme.");
  assert.deepEqual(seen[1].tools, [], "summarization must run with zero tools");
  const context = bots.context(bot.id);
  assert.equal(context.summarized, true);

  // The next turn is sent with the summary as its context.
  await bots.sendOwnerMessage(bot.id, "Continue");
  await waitFor(seen, 3);
  assert.match(String(seen[seen.length - 1].prompt), /Summary of the earlier conversation/);

  // A summary that fails changes nothing and reports why.
  setFail(true);
  await assert.rejects(bots.summarize(bot.id), /Provider refused the summary/);
  assert.match(bots.context(bot.id).summarizeError, /Provider refused the summary/);
  assert.match(bots.context(bot.id).label, /\/ 128k/);
  await bots.close();
});
