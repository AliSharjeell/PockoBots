import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { callXApiTool } from "../src/x-api.js";
import { Connectors } from "../src/connectors.js";
import { installMarketplace, listMarketplace } from "../src/marketplace.js";
import { Skills } from "../src/skills.js";
import { BackupModel } from "../src/backup-model.js";
import { Store, defaults, isLoopbackUrl, publicSettings, validateSettings } from "../src/storage.js";
import { effectiveApiKey } from "../src/models.js";

test("X API v2 outlier detector calculates average views and finds 10x+ outliers", async () => {
  const fakeFetch = (async (input: any) => {
    const url = String(input);
    if (url.includes("/users/by/username/OGMayank")) {
      return { ok: true, status: 200, json: async () => ({ data: { id: "42", username: "OGMayank", name: "Mayank", public_metrics: { followers_count: 5000 } } }) } as any;
    }
    if (url.includes("/users/42/tweets")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          data: [
            { id: "1001", author_id: "42", text: "Normal post 1", created_at: "2026-12-20T00:00:00Z", public_metrics: { impression_count: 1000, like_count: 10 } },
            { id: "1002", author_id: "42", text: "Normal post 2", created_at: "2026-12-21T00:00:00Z", public_metrics: { impression_count: 1000, like_count: 12 } },
            { id: "1003", author_id: "42", text: "Normal post 3", created_at: "2026-12-22T00:00:00Z", public_metrics: { impression_count: 1000, like_count: 9 } },
            { id: "1004", author_id: "42", text: "Normal post 4", created_at: "2026-12-23T00:00:00Z", public_metrics: { impression_count: 1000, like_count: 11 } },
            { id: "1005", author_id: "42", text: "Viral 10x outlier!", created_at: "2026-12-24T00:00:00Z", public_metrics: { impression_count: 96000, like_count: 2500 } },
          ],
        }),
      } as any;
    }
    if (url.includes("/tweets/999999")) {
      return {
        ok: true,
        status: 200,
        json: async () => ({
          data: { id: "999999", author_id: "42", text: "Single tweet body", created_at: "2026-12-24T00:00:00Z", public_metrics: { impression_count: 54321, like_count: 500 } },
          includes: { users: [{ id: "42", username: "OGMayank", name: "Mayank" }] },
        }),
      } as any;
    }
    return { ok: false, status: 404, json: async () => ({ detail: "not found" }) } as any;
  }) as typeof fetch;

  // Avg = (1000*4 + 96000)/5 = 20000; 96000 / 20000 = 4.8x -> min_multiplier: 4 catches it, 10 excludes it
  const out4: any = await callXApiTool("x_find_outliers", { username: "@OGMayank", min_multiplier: 4 }, "test-bearer", undefined, fakeFetch);
  assert.equal(out4.stats.average_views, 20000);
  assert.equal(out4.outlier_count, 1);
  assert.equal(out4.outliers[0].url, "https://x.com/OGMayank/status/1005");
  assert.equal(out4.outliers[0].view_multiplier, 4.8);

  const single: any = await callXApiTool("x_get_post", { id_or_url: "https://x.com/OGMayank/status/999999" }, "test-bearer", undefined, fakeFetch);
  assert.equal(single.post.views, 54321);
  assert.equal(single.post.text, "Single tweet body");
});

test("X API Marketplace entry and Custom REST API connector register, inspect, and redact secrets", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-x-conn-"));
  const store = new Store(root);
  await store.init();
  const connectors = new Connectors(store);
  await connectors.init();
  try {
    const catalog = listMarketplace(connectors);
    assert.ok(catalog.some(entry => entry.id === "x-api"), "X API must be in Marketplace");
    const installed = await installMarketplace(connectors, "x-api", { credentials: { "bearer-token": "super-secret-x-token" } });
    assert.equal(installed.connection.marketplaceId, "x-api");
    const inspected = await connectors.inspect(installed.connection.id);
    assert.equal(inspected.connected, true);
    assert.ok(inspected.tools.some(t => t.name === "x_find_outliers"));
    assert.equal(connectors.redact("leak super-secret-x-token here"), "leak [redacted] here");

    const rest = await connectors.save({
      name: "My Custom API",
      transport: "rest",
      url: "https://api.example.com/v1",
      token: "custom-rest-secret",
      headers: { "X-Custom": "hdr-secret" },
      notes: "GET /items lists items",
    });
    const restInspect = await connectors.inspect(rest.id);
    assert.equal(restInspect.tools[0].name, "api_request");
    assert.equal(connectors.redact("token=custom-rest-secret hdr=hdr-secret"), "token=[redacted] hdr=[redacted]");
    await assert.rejects(connectors.call(rest.id, "api_request", { path: "https://evil.com/steal" }), /relative path/i);
  } finally {
    await connectors.close();
    await rm(root, { recursive: true, force: true });
  }
});

test("Skills store built-in and custom slash-command skills", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-skills-"));
  const store = new Store(root);
  await store.init();
  const skills = new Skills(store);
  await skills.init();
  try {
    assert.ok(skills.list().some(s => s.slug === "x-outliers"));
    const custom = await skills.save({ slug: "hook-rewrite", name: "Hook Rewrite", description: "Rewrite viral hooks", prompt: "Rewrite the hook in 3 punchy variants." });
    assert.equal(custom.slug, "hook-rewrite");
    assert.equal(skills.find("hook-rewrite")?.name, "Hook Rewrite");
    await assert.rejects(skills.save({ slug: "mcp", name: "MCP", prompt: "conflict" }), /built-in command/);
    await skills.remove(custom.id);
    assert.equal(skills.find("hook-rewrite"), undefined);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});

test("OmniRoute and keyless local loopback endpoints work without an API key and default to chat completions", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-local-"));
  const store = new Store(root);
  await store.init();
  try {
    assert.equal(isLoopbackUrl("http://127.0.0.1:20128/v1"), true);
    assert.equal(isLoopbackUrl("http://localhost:20128/v1"), true);
    assert.equal(isLoopbackUrl("https://api.openai.com/v1"), false);

    // Changing baseUrl to OmniRoute without specifying api switches openai-responses -> openai-completions
    const omni = validateSettings({ baseUrl: "http://127.0.0.1:20128/v1", model: "auto", apiKey: "" }, defaults);
    assert.equal(omni.api, "openai-completions");
    assert.equal(effectiveApiKey(omni), "local");
    assert.equal(publicSettings(omni).localEndpoint, true);
    assert.equal(publicSettings(omni).hasKey, false);

    const backup = new BackupModel(store);
    await backup.init();
    assert.equal(backup.view(omni).hasActiveKey, true);
    assert.equal(backup.view(defaults).hasActiveKey, false);
  } finally {
    await rm(root, { recursive: true, force: true });
  }
});
