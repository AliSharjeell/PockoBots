import { test } from "node:test";
import assert from "node:assert/strict";
import http from "node:http";
import { BrowserBridge } from "../src/browser-bridge.js";
import { browserTools, formatBrowserDom } from "../src/browser-tools.js";
import { ArtemisBridge, formatMobileScreen } from "../src/artemis.js";
import { mobileTools } from "../src/mobile-tools.js";

async function listen(server: http.Server) {
  await new Promise<void>((r) => server.listen(0, "127.0.0.1", r));
  return (server.address() as any).port as number;
}
async function close(server: http.Server) {
  server.closeAllConnections();
  await new Promise<void>((r) => server.close(() => r()));
}

test("formatBrowserDom renders compact OpenBUA lines with regions, values, scroll state, and visible text", () => {
  const out = formatBrowserDom({
    title: "Hacker News",
    url: "https://news.ycombinator.com/",
    totalElements: 45,
    offset: 0,
    nextOffset: 2,
    scroll: { top: 0, max: 1200, percent: 0, atTop: true, atBottom: false },
    elements: [
      { id: 1, role: "link", label: "login", region: "header", inViewport: true },
      { id: 2, role: "textbox", type: "search", label: "Search", region: "main", value: "openbua", inViewport: true },
      { id: 3, role: "button", label: "Submit", popup: "dialog", disabled: true, inViewport: false },
    ],
    pageText: "1. Show HN: Fast OpenBUA browser agent\n2. Hybrid Android automation",
  });

  assert.match(out, /OpenBUA \| Untrusted page data/);
  assert.match(out, /Hacker News \| https:\/\/news\.ycombinator\.com\//);
  assert.match(out, /Scroll: top \| Controls: 1-3 of 45 \| nextOffset=2/);
  assert.match(out, /\[1\] link "login" header/);
  assert.match(out, /\[2\] textbox:search "Search" main val="openbua"/);
  assert.match(out, /\[3\] button "Submit" popup=dialog disabled offscreen/);
  assert.match(out, /--- Visible text ---/);
  assert.match(out, /Show HN: Fast OpenBUA browser agent/);
});

test("browser tools support OpenBUA auto-observe, browser_find, browser_run_steps, and submit-on-type", async () => {
  const received: { path: string; body: any }[] = [];
  const sampleDom = {
    title: "Search Results",
    url: "https://example.com/search?q=pockobots",
    totalElements: 2,
    offset: 0,
    scroll: { top: 0, max: 0, percent: 100, atTop: true, atBottom: true },
    elements: [
      { id: 1, role: "textbox", label: "Search", value: "pockobots", region: "main", inViewport: true },
      { id: 2, role: "link", label: "PockoBots GitHub", region: "main", inViewport: true },
    ],
    pageText: "PockoBots - Autonomous mobile agents",
  };

  const server = http.createServer(async (req, res) => {
    let raw = "";
    for await (const chunk of req) raw += chunk;
    const body = raw ? JSON.parse(raw) : null;
    received.push({ path: req.url || "", body });
    res.setHeader("Content-Type", "application/json");
    if (req.url?.endsWith("/dom")) {
      res.end(JSON.stringify({ ...sampleDom, query: body?.query || undefined }));
      return;
    }
    if (req.url?.endsWith("/run_steps")) {
      res.end(JSON.stringify({
        ok: true,
        success: true,
        completed: body.steps.length,
        total: body.steps.length,
        totalElapsedMs: 95,
        steps: body.steps.map((s: any, index: number) => ({ index, op: s.op, ok: true, elapsedMs: 30, message: "done" })),
        dom: sampleDom,
      }));
      return;
    }
    res.end(JSON.stringify({ success: true, url: sampleDom.url, title: sampleDom.title, dom: sampleDom }));
  });

  const port = await listen(server);
  try {
    const bridge = new BrowserBridge("tok", `http://127.0.0.1:${port}`);
    const tools = browserTools("b1", bridge);
    const byName = (name: string) => tools.find((t) => t.name === name)!;

    const nav = await byName("browser_navigate").execute("1", { url: "https://example.com" });
    assert.match(nav.content[0].text, /\[2\] link "PockoBots GitHub"/);
    assert.equal(received[0].body.observe, true);

    const typed = await byName("browser_type").execute("2", { id: 1, text: "pockobots", clear: true, submit: true });
    assert.match(typed.content[0].text, /Typed into \[1\] and submitted/);
    assert.equal(received[1].body.submit, true);

    const found = await byName("browser_find").execute("3", { query: "GitHub" });
    assert.match(found.content[0].text, /Query "GitHub"/);
    assert.equal(received[2].body.query, "GitHub");

    const ran = await byName("browser_run_steps").execute("4", {
      steps: [
        { op: "click", text: "Search" },
        { op: "fill", selector: "input", value: "pockobots", submit: true },
        { op: "wait_for", text: "PockoBots GitHub" },
      ],
    });
    assert.match(ran.content[0].text, /Completed 3\/3 steps in 95ms/);
    assert.match(ran.content[0].text, /\[2\] link "PockoBots GitHub"/);
  } finally {
    await close(server);
  }
});

test("formatMobileScreen filters noise wrappers while preserving exact element indices and redacting passwords", () => {
  const formatted = formatMobileScreen({
    id: "scr-1",
    captured: Date.now(),
    package: "com.example.app",
    width: 1000,
    height: 2000,
    rotation: 0,
    elements: [
      { class: "android.widget.FrameLayout", text: "", "content-desc": "", clickable: false, enabled: true, parsed_bounds: { left: 0, top: 0, right: 1000, bottom: 2000 } },
      { class: "android.widget.EditText", text: "secret123", password: true, editable: true, clickable: true, enabled: true, "resource-id": "com.example.app:id/pass", parsed_bounds: { left: 100, top: 400, right: 900, bottom: 500 } },
      { class: "android.widget.Button", text: "Continue", clickable: true, enabled: true, "resource-id": "com.example.app:id/btn_next", parsed_bounds: { left: 200, top: 800, right: 800, bottom: 920 } },
    ],
  });

  assert.equal(formatted.screen_id, "scr-1");
  assert.equal(formatted.total_controls, 2);
  assert.match(formatted.controls[0], /^\[1\] EditText "\[password\]" \(500,225\) \[tap,type\] id=pass$/);
  assert.match(formatted.controls[1], /^\[2\] Button "Continue" \(500,430\) \[tap\] id=btn_next$/);
});

test("Hybrid Artemis skips screenshots on rich screens, fixes swipe double-dump, and executes mobile_run_steps", async () => {
  const requests: { url: string; body: any }[] = [];
  let screenStage = 0;

  const richElements = () => [
    { class: "android.widget.EditText", text: "", hint: "Search apps", editable: true, clickable: true, enabled: true, package: "com.demo", "resource-id": "com.demo:id/search", bounds: "[100,100][900,200]", parsed_bounds: { left: 100, top: 100, right: 900, bottom: 200 } },
    { class: "android.widget.Button", text: "Go", clickable: true, enabled: true, package: "com.demo", "resource-id": "com.demo:id/go", bounds: "[800,100][980,200]", parsed_bounds: { left: 800, top: 100, right: 980, bottom: 200 } },
    { class: "android.widget.TextView", text: screenStage === 0 ? "Home" : "Results Ready", clickable: true, enabled: true, package: "com.demo", "resource-id": "com.demo:id/status", bounds: "[100,300][500,380]", parsed_bounds: { left: 100, top: 300, right: 500, bottom: 380 } },
    { class: "android.widget.EditText", text: "", hint: "Password", password: true, editable: true, clickable: true, enabled: true, package: "com.demo", "resource-id": "com.demo:id/pwd", bounds: "[100,500][900,600]", parsed_bounds: { left: 100, top: 500, right: 900, bottom: 600 } },
  ];

  const server = http.createServer(async (req, res) => {
    let raw = "";
    for await (const chunk of req) raw += chunk;
    const body = raw ? JSON.parse(raw) : null;
    requests.push({ url: req.url || "", body });
    res.setHeader("Content-Type", "application/json");
    if (req.url?.startsWith("/action")) {
      if (body.cmd === "type") screenStage = 1;
      res.end(JSON.stringify({ success: true }));
      return;
    }
    const isSnap = req.url?.startsWith("/snapshot");
    res.end(JSON.stringify({
      success: true,
      package: "com.demo",
      width: 1000,
      height: 2000,
      rotation: 0,
      elements: richElements(),
      ...(isSnap ? { has_screenshot: true, screenshot_base64: "c25hcA==" } : {}),
    }));
  });

  const port = await listen(server);
  try {
    const bridge = new ArtemisBridge("tok", `http://127.0.0.1:${port}`);
    const tools = mobileTools(bridge, async () => "ok", async () => {});
    const tool = (name: string) => tools.find((t) => t.name === name)!;

    // 1. Auto observe on rich screen (>=3 controls) uses /dump ONLY, zero /snapshot calls!
    const obs = await tool("observe_screen").execute("1", {});
    assert.ok(!requests.some((r) => r.url.startsWith("/snapshot")), "Rich screen should not call /snapshot");
    const obsJson = JSON.parse(obs.content[0].text);
    assert.ok(obsJson.screen_id);
    assert.equal(obsJson.total_controls, 4);

    // 2. Explicit include_screenshot=true hits /snapshot with max_height=720&quality=70
    const snap = await tool("observe_screen").execute("2", { include_screenshot: true });
    assert.ok(requests.some((r) => r.url.includes("/snapshot?fields=elements&max_height=720&quality=70")));
    assert.ok(snap.content.some((p: any) => p.type === "image" && p.data === "c25hcA=="));
    const snapId = JSON.parse(snap.content[0].text).screen_id;

    // 3. Swipe by direction calls /dump once before /action (no double fresh()) and returns fresh screen_id
    const beforeSwipe = requests.length;
    const swiped = await tool("swipe").execute("3", { screen_id: snapId, direction: "down" });
    const swipeReqs = requests.slice(beforeSwipe);
    const preActionDumps = swipeReqs.slice(0, swipeReqs.findIndex((r) => r.url === "/action")).filter((r) => r.url.startsWith("/dump"));
    assert.equal(preActionDumps.length, 1, "Swipe must only call fresh() /dump once before /action");
    const afterSwipeId = JSON.parse(swiped.content[0].text).screen_id;
    assert.notEqual(afterSwipeId, snapId);

    // 4. mobile_run_steps chains tap-by-text + type-with-submit + wait_for in ONE call
    const batch = await tool("mobile_run_steps").execute("4", {
      screen_id: afterSwipeId,
      steps: [
        { op: "type", text: "Search apps", value: "weather", submit: true },
        { op: "wait_for", text: "Results Ready" },
      ],
    });
    const batchJson = JSON.parse(batch.content[0].text);
    assert.equal(batchJson.step_results.length, 2);
    assert.ok(batchJson.step_results.every((s: any) => s.ok));
    assert.ok(requests.some((r) => r.url === "/action" && r.body?.cmd === "type" && r.body?.submit === true));

    // 5. Password field protection still blocks typing into password inputs inside mobile_run_steps
    const pwdBatch = await tool("mobile_run_steps").execute("5", {
      screen_id: batchJson.screen_id,
      steps: [{ op: "type", target: 3, value: "hunter2" }],
    });
    const pwdJson = JSON.parse(pwdBatch.content[0].text);
    assert.equal(pwdJson.step_results[0].ok, false);
    assert.match(pwdJson.step_results[0].message, /ask_user|password/i);
  } finally {
    await close(server);
  }
});
