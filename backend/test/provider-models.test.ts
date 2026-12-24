import { test } from "node:test";
import assert from "node:assert/strict";
import { fileURLToPath } from "node:url";
import { discoverModels, catalogFor, claudeModelName, parseGeminiModels, FALLBACK_MODELS, DISCOVERY_ARGS } from "../src/provider-models.js";

const fixture = (name: string) => fileURLToPath(new URL("./fixtures/" + name, import.meta.url));

test("a model list is asked of the CLI that owns it, not hardcoded", async () => {
  const acp = await discoverModels("opencode", {
    command: process.execPath,
    args: [fixture("acp-cli.mjs")],
    cwd: process.cwd(),
    env: process.env,
    timeoutMs: 5000,
  });
  assert.deepEqual(
    acp?.map((model) => model.id),
    ["vendor/model-one", "vendor/model-two"]
  );
  assert.equal(acp?.[0]?.name, "Vendor Model One");
  assert.equal(acp?.[1]?.description, "");
});

test("each provider is asked with the arguments its own CLI needs", () => {
  assert.deepEqual(DISCOVERY_ARGS.opencode, [["acp"]]);
  assert.deepEqual(DISCOVERY_ARGS.cursor, [["acp"]]);
  assert.deepEqual(DISCOVERY_ARGS.grok, [["--no-auto-update", "agent", "stdio"]]);
  assert.deepEqual(DISCOVERY_ARGS.codex[0], ["app-server", "--listen", "stdio://"]);
});

test("Codex is asked for its model list over the app server", async () => {
  const codex = await discoverModels("codex", {
    command: process.execPath,
    args: [fixture("codex-app-server.mjs")],
    cwd: process.cwd(),
    env: process.env,
    timeoutMs: 5000,
  });
  assert.deepEqual(
    codex?.map((model) => model.id),
    ["gpt-6-luna", "gpt-5.6-sol"]
  );
  assert.equal(codex?.[0]?.name, "GPT-6 Luna");
});

test("a CLI that cannot be asked leaves the shipped list in place", async () => {
  const discovered = await discoverModels("gemini", { command: process.execPath, cwd: process.cwd(), env: process.env, timeoutMs: 2000 });
  assert.equal(discovered, null);
  const catalog = catalogFor("gemini", discovered);
  assert.equal(catalog.source, "fallback");
  // The shipped names and order are kept; each model also says whether it can see an image.
  assert.deepEqual(catalog.models.map(({ vision, ...model }) => model), FALLBACK_MODELS.gemini);
  assert.ok(catalog.models.every(model => model.vision === true));
  assert.ok(catalog.models.length > 0);
});

test("a CLI that answers owns the list the app shows", () => {
  const catalog = catalogFor("codex", [{ id: "from-cli", name: "From the CLI", description: "" }]);
  assert.equal(catalog.source, "cli");
  assert.equal(catalog.models[0]?.id, "from-cli");
});

test("Gemini shows the names the app ships, not the older ones its CLI lists", () => {
  const catalog = catalogFor("gemini", [
    { id: "auto", name: "Auto", description: "" },
    { id: "gemini-2.5-pro", name: "gemini-2.5-pro", description: "" },
  ]);
  assert.equal(catalog.source, "fallback");
  assert.deepEqual(
    catalog.models.map((m) => m.id),
    ["auto", "gemini-4-neon", "gemini-4-carbon", "gemini-4-hydrogen", "gemini-4-argon", "gemini-3.8-flash"]
  );
});

test("shipped fallback catalogs include latest Codex, Claude, Gemini, Grok and Cursor models", () => {
  assert.equal(FALLBACK_MODELS.codex[0]?.id, "gpt-6.3-astra");
  assert.ok(FALLBACK_MODELS.codex.some((m) => m.id === "gpt-6.2-sol"));
  assert.ok(FALLBACK_MODELS.codex.some((m) => m.id === "gpt-6.1-terra"));
  assert.ok(FALLBACK_MODELS.codex.some((m) => m.id === "gpt-6-luna"));
  assert.ok(FALLBACK_MODELS.claude.some((m) => m.id === "claude-opus-5-5"));
  assert.ok(FALLBACK_MODELS.claude.some((m) => m.id === "claude-sonnet-5-5"));
  assert.ok(FALLBACK_MODELS.claude.some((m) => m.id === "claude-haiku-5-5"));
  assert.ok(FALLBACK_MODELS.claude.some((m) => m.id === "claude-fable-5-2"));
  assert.ok(FALLBACK_MODELS.cursor.some((m) => m.id === "composer-2.5"));
  assert.ok(FALLBACK_MODELS.grok.some((m) => m.id === "grok-4.6"));
});

test("Auto is the first Gemini model, and a named model is still offered", () => {
  const catalog = catalogFor("gemini", null);
  assert.equal(catalog.models[0]?.id, "auto");
  assert.equal(catalog.models[0]?.name, "Auto");
  assert.ok(catalog.models.some((model) => model.id === "gemini-3.8-flash"));
  assert.ok(catalog.models.some((model) => model.id === "gemini-4-argon"));
  // Auto still reads images, because the CLI routes the request to a model that can.
  assert.equal(catalog.models[0]?.vision, true);
});

test("OpenRouter's Auto models join the OpenCode list only once OpenRouter is configured", () => {
  const plain = catalogFor("opencode", null).models.map((model) => model.id);
  assert.ok(plain.every((id) => !id.startsWith("openrouter/")));
  assert.ok(plain.includes("opencode/big-pickle"), "the free models stay");

  const configured = catalogFor("opencode", null, { openrouter: true }).models.map((model) => model.id);
  assert.deepEqual(configured.slice(0, 2), ["openrouter/openrouter/auto", "openrouter/openrouter/auto-code"]);
  assert.ok(configured.includes("opencode/big-pickle"), "the free models stay");

  // A model the CLI already listed is not listed a second time.
  const fromCli = catalogFor("opencode", [{ id: "openrouter/openrouter/auto", name: "Auto", description: "" }], { openrouter: true }).models.map((model) => model.id);
  assert.equal(fromCli.filter((id) => id === "openrouter/openrouter/auto").length, 1);
  assert.ok(fromCli.includes("openrouter/openrouter/auto-code"));

  // Another provider never gets OpenRouter's models.
  const codex = catalogFor("codex", null, { openrouter: true }).models.map((model) => model.id);
  assert.ok(codex.every((id) => !id.startsWith("openrouter/")));
});

test("a Claude model id becomes the name a person would say", () => {
  assert.equal(claudeModelName("claude-opus-4-6"), "Claude Opus 4.6");
  assert.equal(claudeModelName("claude-sonnet-4-6-20260101"), "Claude Sonnet 4.6");
  assert.equal(claudeModelName("claude-haiku-4-5[1m]"), "Claude Haiku 4.5 (1M context)");
  assert.equal(claudeModelName("gpt-6-luna"), null);
  assert.equal(claudeModelName("claude-opus"), null);
});

test("a CLI that lists its models in plain text is read", () => {
  const listing = [
    "Available Gemini Models:",
    "",
    "auto (Auto)",
    "  Description:   Let Gemini CLI decide the best model for the task",
    "  Context limit: 1,048,576 input tokens / 8,192 output tokens",
    "",
    "gemini-3.5-flash (gemini-3.5-flash)",
    "  Context limit: 1,048,576 input tokens / 8,192 output tokens",
    "",
    "gemini-2.5-pro (gemini-2.5-pro)",
    "  Context limit: 1,048,576 input tokens / 8,192 output tokens",
  ].join("\n");
  const models = parseGeminiModels(listing);
  assert.deepEqual(models.map((m) => m.id), ["auto", "gemini-3.5-flash", "gemini-2.5-pro"]);
  assert.equal(models[0].name, "Auto");
  assert.equal(models[1].name, "gemini-3.5-flash");
});

test("a Gemini model list is asked of the Gemini CLI", async () => {
  const listing = "Available Gemini Models:\n\ngemini-3.5-flash (gemini-3.5-flash)\n";
  const models = await discoverModels("gemini", {
    command: process.execPath,
    args: ["-e", `console.log(${JSON.stringify(listing)})`],
    cwd: process.cwd(),
    env: process.env,
  });
  assert.deepEqual(models?.map((m) => m.id), ["gemini-3.5-flash"]);
});
