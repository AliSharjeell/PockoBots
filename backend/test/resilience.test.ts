import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { MAX_ATTEMPTS, addStep, interruptAll, resumePlan, resumePrompt, withRetries } from "../src/resilience.js";
import { BACKUP_VERSION, backupDocument, readBackup, restoreSummary } from "../src/backup.js";
import { ensureFolders, setupLine } from "../src/setup.js";
import { Bots } from "../src/bots.js";
import { Store, defaults } from "../src/storage.js";
import { Workspace } from "../src/workspace.js";
import { Sessions } from "../src/sessions.js";
import { Processes } from "../src/processes.js";

test("a checkpoint is saved with its steps and resumes only the rest", () => {
  let checkpoint: any = { id: "c1", botId: "b1", text: "Fix the build", steps: [], status: "running", at: 1 };
  checkpoint = addStep(checkpoint, "bash", "npm test failed", 2);
  checkpoint = addStep(checkpoint, "write_file", "src/a.ts written", 3);
  assert.equal(checkpoint.steps.length, 2);
  assert.deepEqual(resumePlan(checkpoint), { continueTurn: true, doneSteps: 2 });
  const prompt = resumePrompt(checkpoint);
  assert.match(prompt, /Fix the build/);
  assert.match(prompt, /npm test failed/);
  // An answer that already exists is kept, so the turn is not run again.
  checkpoint = { ...checkpoint, answer: "The build passes" };
  assert.equal(resumePlan(checkpoint).continueTurn, false);
});

test("a checkpoint that was running when the app stopped becomes interrupted", () => {
  const list = [
    { id: "a", botId: "b", text: "one", steps: [], status: "running" as const, at: 1 },
    { id: "b", botId: "b", text: "two", steps: [], status: "done" as const, at: 1 }
  ];
  const result = interruptAll(list, 9);
  assert.equal(result.changed, 1);
  assert.equal(result.list[0].status, "interrupted");
  assert.equal(result.list[1].status, "done");
});

test("a failing call stops after three tries", async () => {
  let calls = 0;
  await assert.rejects(withRetries(async () => { calls++; throw Error("provider down"); }, { waitMs: 1 }), /provider down/);
  assert.equal(calls, MAX_ATTEMPTS);
  assert.equal(MAX_ATTEMPTS, 3);
  // A call that works on the second try is not tried again.
  let tries = 0;
  const value = await withRetries(async () => { tries++; if (tries < 2) throw Error("again"); return "ok"; }, { waitMs: 1 });
  assert.equal(value, "ok");
  assert.equal(tries, 2);
});

test("a backup leaves the keys out unless they are asked for, and restores", () => {
  const bots = [{ id: "b1", name: "Alpha", role: "Helper", memory: "likes short answers", model: "claude-sonnet", isolatedMemory: true }];
  const plain = backupDocument({ bots, settings: { apiKey: "secret-key", model: "gpt-4.1" }, sharedMemory: "Owner is in Algiers", summaries: { b1: "Decided the blue theme" } });
  assert.equal(plain.version, BACKUP_VERSION);
  assert.equal(plain.settings.apiKey, "");
  assert.equal(plain.bots[0].memory, "likes short answers");
  assert.equal(plain.sharedMemory, "Owner is in Algiers");
  const withKeys = backupDocument({ bots, settings: { apiKey: "secret-key" }, sharedMemory: "", summaries: {}, includeKeys: true });
  assert.equal(withKeys.settings.apiKey, "secret-key");

  const read = readBackup(JSON.parse(JSON.stringify(plain)));
  assert.equal(read.bots.length, 1);
  assert.equal(read.summaries.b1, "Decided the blue theme");
  assert.match(restoreSummary(read), /1 bots/);
  assert.throws(() => readBackup({ version: 99, bots: [] }), /another version/);
  assert.throws(() => readBackup({ version: BACKUP_VERSION }), /no bots/);
});

test("the first-run setup makes the folders once and stops after three tries", async () => {
  const made: string[] = [];
  const first = await ensureFolders([{ path: "/tmp/x", label: "App storage" }], false, (async (path: string) => { made.push(path); }) as any);
  assert.equal(first.ran, true);
  assert.deepEqual(first.created, ["App storage"]);
  assert.match(setupLine(first), /Ready/);
  // The second run does nothing.
  const second = await ensureFolders([{ path: "/tmp/x", label: "App storage" }], true, (async () => { made.push("again"); }) as any);
  assert.equal(second.ran, false);
  assert.equal(made.length, 1);
  // A folder that never works is tried three times and then reported.
  let attempts = 0;
  const failed = await ensureFolders([{ path: "/tmp/y", label: "Workspace" }], false, (async () => { attempts++; throw Error("no space"); }) as any);
  assert.equal(attempts, MAX_ATTEMPTS);
  assert.deepEqual(failed.failed, ["Workspace"]);
  assert.match(setupLine(failed), /could not be made/);
});

test("restoring a backup onto a fresh install recreates bots, memories, summaries and settings", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-restore-"));
  const store = new Store(join(root, "state"));
  await store.init();
  const workspace = new Workspace(join(root, "workspace"));
  await workspace.init();
  const sessions = new Sessions(store, workspace, new Processes(() => {}), () => defaults, () => {});
  await sessions.init();
  const bots = new Bots(
    store, { workspace: async () => workspace, list: () => [] } as any, sessions,
    { anyBusy: () => false } as any,
    { list: () => [], require: () => {}, tools: async () => [] } as any,
    () => {}, (t: string) => t
  );
  await bots.init();
  try {
    const doc = backupDocument({
      bots: [{ id: "b-fresh", name: "Researcher", role: "Research topics", memory: "Prefers bullet points", model: "gpt-4.1", isolatedMemory: false }],
      settings: { model: "gpt-4.1", addressAs: "Ali" },
      sharedMemory: "Shared note",
      summaries: { "b-fresh": "Earlier summary" },
    });
    let restoredSettingsArg: any = null;
    const result = await bots.restore(doc, async (s) => { restoredSettingsArg = s; return true; });
    assert.equal(result.bots, 1);
    assert.equal(result.memories, 1);
    assert.equal(result.summaries, 1);
    assert.equal(result.settings, true);
    assert.equal(restoredSettingsArg.addressAs, "Ali");
    const restored = bots.get("b-fresh");
    assert.equal(restored.name, "Researcher");
    assert.equal(restored.memory, "Prefers bullet points");
    assert.equal(bots.sharedMemoryText(), "Shared note");
    assert.equal(sessions.summaryOf(restored.sessionId), "Earlier summary");
  } finally {
    await bots.close();
    sessions.stopAll();
    await rm(root, { recursive: true, force: true });
  }
});
