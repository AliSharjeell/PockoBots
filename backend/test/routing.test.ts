import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { classifyTask, decideRoute, routeModels, visionModel } from "../src/routing.js";
import { FALLBACK_MODELS } from "../src/provider-models.js";
import { BOT_TEMPLATES, botTemplate } from "../src/templates.js";
import { Bots } from "../src/bots.js";
import { Store, defaults } from "../src/storage.js";
import { mobileTaskCwd } from "../src/mobile-tasks.js";

test("the automatic rules tell routines, coding and images apart", () => {
  assert.equal(classifyTask("Remind me to call the dentist"), "simple");
  assert.equal(classifyTask("Fix the failing test in backend/src/bots.ts"), "coding");
  assert.equal(classifyTask("Look at this", true), "vision");
});

test("a routine gets low effort and a coding task gets high effort", () => {
  const byok = { ...defaults, apiKey: "key", executionProvider: "byok" as const, model: "my-model" };
  const simple = decideRoute({ text: "What is on my calendar tomorrow?", settings: byok });
  assert.equal(simple.kind, "simple"); assert.equal(simple.effort, "low"); assert.equal(simple.model, "my-model");
  const coding = decideRoute({ text: "Refactor the scheduler and run the tests", settings: byok });
  assert.equal(coding.kind, "coding"); assert.equal(coding.effort, "high"); assert.equal(coding.model, "my-model");
  // An image is sent only when the owner said the model can see one.
  assert.equal(decideRoute({ text: "What is this?", images: true, settings: byok }).images, false);
  assert.equal(decideRoute({ text: "What is this?", images: true, settings: { ...byok, vision: true } }).images, true);
});

test("subscription routes pick the cheap, strong and vision models of the provider", () => {
  for (const provider of ["codex", "claude", "opencode", "gemini", "grok", "cursor"] as const) {
    const settings = { ...defaults, apiKey: "", executionProvider: provider, providerModel: "default" };
    const simple = decideRoute({ text: "Say hello", settings });
    const coding = decideRoute({ text: "Debug the build script", settings });
    const vision = decideRoute({ text: "Read this photo", images: true, settings });
    const ids = (FALLBACK_MODELS[provider] || []).map(model => model.id);
    assert.equal(simple.effort, "low"); assert.ok(ids.includes(simple.model), provider + " cheap model");
    assert.equal(coding.effort, "high"); assert.ok(ids.includes(coding.model), provider + " strong model");
    assert.equal(routeModels(provider).cheap, simple.model);
    // A provider that names a vision model uses it; one that does not must not claim it sees the image.
    if (visionModel(provider, "default")) { assert.ok(vision.model === "default" || ids.includes(vision.model), provider + " vision model"); assert.equal(vision.images, true); }
    else assert.equal(vision.images, false);
  }
});

test("the personal assistant template fills a role, a memory style and a look", () => {
  const template = botTemplate("assistant");
  assert.equal(template.name, "Personal assistant");
  assert.match(template.role, /personal assistant/i);
  assert.match(template.role, /notes \(memory\)/i);
  assert.ok(template.avatar);
  assert.throws(() => botTemplate("nope"), /template/i);
  assert.ok(BOT_TEMPLATES.some(entry => entry.id === "inbox"));
});

test("a bot made from the assistant template keeps an editable role and memory", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-template-")), store = new Store(root); await store.init();
  const bots = new Bots(store, {} as any, { create: async () => ({ id: "session" }), progress: () => undefined, stop: () => {} } as any,
    {} as any, { require: () => {}, list: () => [], tools: async () => [] } as any, () => {}, value => value);
  await bots.init();
  try {
    const bot = await bots.create({ template: "assistant" });
    assert.equal(bot.name, "Personal assistant");
    assert.match(bot.role, /personal assistant/i);
    assert.equal(bot.memory, "");
    const renamed = await bots.create({ template: "assistant", name: "Amina" });
    assert.equal(renamed.name, "Amina");
    assert.match(renamed.role, /personal assistant/i);
  } finally { await bots.close(); await rm(root, { recursive: true, force: true }); }
});

test("phone tasks run in a real workspace folder, not the home folder", () => {
  assert.equal(mobileTaskCwd("/data/workspace"), join("/data/workspace", "mobile-tasks"));
  assert.ok(mobileTaskCwd("/data/workspace").replace(/\\/g, "/").startsWith("/data/workspace/"));
});
