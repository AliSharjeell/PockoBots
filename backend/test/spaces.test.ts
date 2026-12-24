import { test } from "node:test";
import assert from "node:assert/strict";
import { mkdtemp, rm } from "node:fs/promises";
import { join } from "node:path";
import { tmpdir } from "node:os";
import { Store } from "../src/storage.js";
import { Bots } from "../src/bots.js";
import { Spaces, SPACE_STARTERS } from "../src/spaces.js";

function makeBots(store: Store) {
  return new Bots(
    store,
    {} as any,
    { create: async () => ({ id: "sess-" + Math.random().toString(36).slice(2) }), progress: () => undefined, stop: () => {}, state: () => ({ busy: false, messages: [], approvals: [] }), context: () => ({ tokens: 0, max: 128000, label: "0 / 128k", summarized: false, summarizeError: "" }) } as any,
    {} as any,
    { require: () => {}, list: () => [], tools: async () => [] } as any,
    () => {},
    (v) => v,
  );
}

test("Spaces create a dedicated urgent-capable bot, build app HTML, update data, design widgets, and persist", async () => {
  const root = await mkdtemp(join(tmpdir(), "pocko-spaces-"));
  const store = new Store(root);
  await store.init();
  const bots = makeBots(store);
  await bots.init();
  const events: any[] = [];
  const spaces = new Spaces(store, bots, (e) => events.push(e), (v) => v);
  await spaces.init();
  bots.setSpaceHook(spaces);

  try {
    assert.ok(SPACE_STARTERS.some((s) => s.id === "calories"));
    assert.ok(SPACE_STARTERS.some((s) => s.id === "namaz"));
    assert.ok(SPACE_STARTERS.some((s) => s.id === "cut-countdown"));

    const space = await spaces.create({ starter: "calories", name: "Calories" });
    assert.equal(space.name, "Calories");
    assert.equal(space.icon, "🍽️");
    assert.equal(space.version, 1);

    // Backing bot exists, has urgent calls enabled (for namaz/calorie reminders), and carries spaceId.
    const bot = bots.get(space.botId);
    assert.equal(bot.spaceId, space.id);
    assert.equal(bot.allowUrgent, true);

    // Space agent tools update the app, data, and widget seamlessly.
    const tools = spaces.toolsFor(space.id);
    const updateApp = tools.find((t) => t.name === "space_update_app")!;
    const setData = tools.find((t) => t.name === "space_set_data")!;
    const updateWidget = tools.find((t) => t.name === "space_update_widget")!;
    const getState = tools.find((t) => t.name === "space_get_state")!;

    await updateApp.execute("1", {
      html: "<!doctype html><html><body><h1>Calories</h1></body></html>",
      data: { goal: 2200, meals: [{ name: "Rice & Chocolate", kcal: 650 }] },
      widget_card: { title: "Calories", headline: "650 / 2,200 kcal", subtitle: "1,550 kcal left", progress: 30 },
    });
    assert.equal(spaces.get(space.id).version, 2);
    assert.equal(spaces.get(space.id).data.meals[0].name, "Rice & Chocolate");

    // User says: "nah bro I ate rice and beef" -> AI patches data + widgetCard.
    await setData.execute("2", {
      mode: "merge",
      data: { meals: [{ name: "Rice & Beef", kcal: 720 }] },
      widget_card: { headline: "720 / 2,200 kcal", subtitle: "1,480 kcal left · 52g protein", progress: 33 },
    });
    assert.equal(spaces.get(space.id).data.meals[0].name, "Rice & Beef");
    assert.equal(spaces.get(space.id).widgetCard.headline, "720 / 2,200 kcal");
    assert.equal(spaces.get(space.id).widgetCard.progress, 33);

    // Design widget preview + home screen widget card.
    await updateWidget.execute("3", {
      widget_html: "<!doctype html><html><body><div>38 days left</div></body></html>",
      widget_card: {
        title: "Cut Countdown",
        headline: "38 Days Left",
        subtitle: "720 / 2,200 kcal today",
        badge: "On Track",
        progress: 62,
        items: [{ label: "Protein", value: "52g / 170g" }],
      },
    });
    const inspected = JSON.parse((await getState.execute("4", { include_html: true })).content[0].text);
    assert.equal(inspected.hasApp, true);
    assert.equal(inspected.hasWidget, true);
    assert.equal(inspected.widgetCard.badge, "On Track");
    assert.equal(inspected.widgetCard.items[0].label, "Protein");

    // Space instructions mention the 50/50 bridge, widgets, and ringing calls.
    const prompt = spaces.instructionsFor(space.id);
    assert.match(prompt, /window\.PockoSpace/);
    assert.match(prompt, /schedule_reminder/);
    assert.match(prompt, /space_update_widget/);

    // Persists across restart.
    const reloaded = new Spaces(store, bots, () => {}, (v) => v);
    await reloaded.init();
    assert.equal(reloaded.list().length, 1);
    assert.equal(reloaded.get(space.id).data.meals[0].name, "Rice & Beef");

    // Deleting a Space cleans up its linked bot too.
    await reloaded.remove(space.id);
    assert.equal(reloaded.list().length, 0);
    assert.throws(() => bots.get(space.botId), /Bot not found/);
  } finally {
    await bots.close();
    await rm(root, { recursive: true, force: true });
  }
});
