import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { BOT_MEMORY_LIMIT, SHARED_MEMORY_LIMIT, SHARED_MEMORY_RULE, memoryBlock, mergeMemory, trimMemory } from "../src/memory.js";
import { Bots } from "../src/bots.js";
import { Store } from "../src/storage.js";
import { Workspace } from "../src/workspace.js";
import { Sessions } from "../src/sessions.js";
import { Processes } from "../src/processes.js";
import type { SubscriptionProviders } from "../src/providers.js";

/** A Bots store with a silent model, so the prompts the model is given can be read. */
async function makeBots() {
  const root = await mkdtemp(join(tmpdir(), "pocko-memory-"));
  const store = new Store(join(root, "state"));
  await store.init();
  const workspace = new Workspace(join(root, "workspace"));
  await workspace.init();
  const seen: any[] = [];
  const runtime = {
    run: async (_id: string, options: any) => {
      seen.push(options);
      return "Finished";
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
  return { bots, sessions, root, seen };
}

async function waitFor(seen: any[], count: number) {
  for (let i = 0; i < 400 && seen.length < count; i++) await new Promise((r) => setTimeout(r, 15));
  assert.ok(seen.length >= count, "the bot did not run");
}

test("a memory that is too long keeps its newest text", () => {
  assert.equal(trimMemory("  hello  ", 100), "hello");
  const long = "a".repeat(SHARED_MEMORY_LIMIT) + "NEW";
  const trimmed = trimMemory(long, SHARED_MEMORY_LIMIT);
  assert.equal(trimmed.length, SHARED_MEMORY_LIMIT);
  assert.ok(trimmed.endsWith("NEW"));
});

test("a merge keeps what was there and adds what is new once", () => {
  const first = mergeMemory("", "Owner uses TypeScript");
  assert.equal(first.added, "Owner uses TypeScript".length);
  const second = mergeMemory(first.text, "Project is PockoBots");
  assert.match(second.text, /Owner uses TypeScript/);
  assert.match(second.text, /Project is PockoBots/);
  // The same text again adds nothing.
  assert.equal(mergeMemory(second.text, "Project is PockoBots").added, 0);
  assert.equal(mergeMemory(second.text, "   ").added, 0);
  // A very long merge keeps the newest part.
  assert.equal(mergeMemory("old", "b".repeat(SHARED_MEMORY_LIMIT), SHARED_MEMORY_LIMIT).text.length, SHARED_MEMORY_LIMIT);
});

test("an isolated bot reads no shared memory and other bots do", () => {
  const shared = "The owner's timezone is Africa/Algiers.";
  assert.match(memoryBlock({ shared }), /Africa\/Algiers/);
  assert.equal(memoryBlock({ isolated: true, shared }), "");
  assert.match(SHARED_MEMORY_RULE, /remember_shared/);
  assert.match(SHARED_MEMORY_RULE, /summarizes everything discussed/);
});

test("bots A and B share one memory, an isolated bot does not, and private memory stays", async () => {
  const { bots, sessions, root, seen } = await makeBots();
  try {
    const a = await bots.create({ name: "Alpha", role: "Helper" });
    const b = await bots.create({ name: "Beta", role: "Helper" });
    const isolated = await bots.create({ name: "Solo", role: "Helper", isolatedMemory: true });
    assert.equal(isolated.isolatedMemory, true);
    assert.equal(a.isolatedMemory, false);
    for (const bot of [a, b, isolated]) sessions.setTrust(bot.sessionId, true);

    assert.ok((await bots.appendSharedMemory("Owner's timezone is Africa/Algiers.")).added > 0);
    assert.equal((await bots.appendSharedMemory("Owner's timezone is Africa/Algiers.")).added, 0);
    assert.match(bots.sharedMemoryText(), /Africa\/Algiers/);

    // Bot A is given the shared memory and the tool that writes it.
    await bots.sendOwnerMessage(a.id, "What is my timezone?");
    await waitFor(seen, 1);
    assert.match(String(seen[0].prompt), /Africa\/Algiers/);
    assert.ok(seen[0].tools.some((tool: any) => tool.name === "remember_shared"));

    // Bot B reads the same memory.
    await bots.sendOwnerMessage(b.id, "And for you?");
    await waitFor(seen, 2);
    assert.match(String(seen[1].prompt), /Africa\/Algiers/);

    // The isolated bot has neither the shared memory nor the tool.
    await bots.sendOwnerMessage(isolated.id, "Hello");
    await waitFor(seen, 3);
    assert.doesNotMatch(String(seen[2].prompt), /Africa\/Algiers/);
    assert.ok(!seen[2].tools.some((tool: any) => tool.name === "remember_shared"));

    // Per-bot memory still works, and it does not write the shared memory.
    const before = bots.sharedMemoryText();
    await bots.setMemory(a.id, "Alpha likes short answers");
    assert.equal(bots.get(a.id).memory, "Alpha likes short answers");
    assert.equal(bots.get(b.id).memory, "");
    assert.equal(bots.sharedMemoryText(), before);
    assert.ok(bots.get(a.id).memory.length <= BOT_MEMORY_LIMIT);
  } finally {
    sessions.stopAll();
    await bots.close();
    // A last write can still arrive after close, so the temporary folder is left to the system.
    void root;
  }
});
