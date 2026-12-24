import { Type } from "typebox";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import { ArtemisBridge, formatMobileScreen, type ActionOutcome, type MobileStep } from "./artemis.js";

const point = Type.Tuple([Type.Number({ minimum: 0, maximum: 1000 }), Type.Number({ minimum: 0, maximum: 1000 })]);
const target = Type.Union([Type.Integer({ minimum: 0 }), point]);
const observed = { screen_id: Type.String() };
const targeted = { ...observed, target, target_description: Type.Optional(Type.String()) };
const text = (value: unknown): any => ({ content: [{ type: "text", text: typeof value === "string" ? value : JSON.stringify(value) }], details: {} });

function outcomeResult(outcome: ActionOutcome, label?: string): any {
  if (outcome.screen) {
    return text(formatMobileScreen(outcome.screen, { action: label || outcome.message }));
  }
  return text({ ok: outcome.ok, action: label || outcome.message, note: "Call observe_screen to verify the screen." });
}

const mobileStepSchema = Type.Object({
  op: Type.Union([
    Type.Literal("tap"),
    Type.Literal("long_press"),
    Type.Literal("type"),
    Type.Literal("swipe"),
    Type.Literal("key"),
    Type.Literal("launch"),
    Type.Literal("wait"),
    Type.Literal("wait_for"),
  ]),
  target: Type.Optional(target),
  text: Type.Optional(Type.String({ maxLength: 200, description: "Visible label text to tap, find input, or wait for" })),
  target_description: Type.Optional(Type.String({ maxLength: 160 })),
  value: Type.Optional(Type.String({ maxLength: 4000, description: "Text to type for op='type'" })),
  submit: Type.Optional(Type.Boolean({ description: "Press IME Enter / Search after typing" })),
  direction: Type.Optional(Type.Union([Type.Literal("up"), Type.Literal("down"), Type.Literal("left"), Type.Literal("right")])),
  from: Type.Optional(point),
  to: Type.Optional(point),
  key: Type.Optional(Type.Union([Type.Literal("back"), Type.Literal("home"), Type.Literal("recents"), Type.Literal("notifications"), Type.Literal("enter")])),
  app_name: Type.Optional(Type.String({ maxLength: 200 })),
  ms: Type.Optional(Type.Integer({ minimum: 0, maximum: 3000 })),
  waitForMs: Type.Optional(Type.Integer({ minimum: 100, maximum: 4000 })),
});

export function mobileTools(bridge: ArtemisBridge, ask: (question: string, signal?: AbortSignal) => Promise<string>,
  report: (status: "completed" | "failed", summary: string) => Promise<void>): AgentTool<any>[] {
  return [
    {
      name: "open_url",
      label: "Open phone browser",
      description: "Navigate the phone's default browser to an HTTP/HTTPS URL and return the updated compact screen.",
      parameters: Type.Object({ ...observed, url: Type.String({ maxLength: 8000 }) }),
      execute: async (_id, p: any, signal) => {
        const url = new URL(p.url);
        if (!["http:", "https:"].includes(url.protocol) || url.username || url.password)
          throw Error("Use an HTTP/HTTPS URL without embedded credentials");
        return outcomeResult(await bridge.command(p.screen_id, "open_url", { url: url.href }, signal), `Opened ${url.href}`);
      },
    },
    {
      name: "observe_screen",
      label: "Observe screen",
      description:
        "Inspect the current Android screen in compact OpenBUA-hybrid format (screen_id + indexed controls). Fast accessibility-first by default; auto-includes a lightweight 720p screenshot on sparse screens, or pass include_screenshot=true when visual layout is unclear. Use query to filter long lists.",
      parameters: Type.Object({
        query: Type.Optional(Type.String({ maxLength: 200, description: "Optional keyword to filter visible controls" })),
        offset: Type.Optional(Type.Integer({ minimum: 0, description: "Pagination offset (default 0)" })),
        limit: Type.Optional(Type.Integer({ minimum: 1, maximum: 100, description: "Max controls to return (default 50)" })),
        include_screenshot: Type.Optional(Type.Boolean({ description: "Set true to force a 720p JPEG screenshot, false for instant tree-only, or omit for auto" })),
      }),
      execute: async (_id, p: any, signal) => {
        const screen = await bridge.observe(signal, {
          screenshot: typeof p?.include_screenshot === "boolean" ? p.include_screenshot : undefined,
        });
        const value = formatMobileScreen(screen, {
          query: p?.query,
          offset: p?.offset,
          limit: p?.limit,
        });
        const result = text(value);
        if (screen.screenshot) result.content.push({ type: "image", data: screen.screenshot, mimeType: "image/jpeg" });
        return result;
      },
    },
    {
      name: "click",
      label: "Tap",
      description: "Tap an observed element index (or 0-1000 coordinate pair with target_description). Immediately returns the updated compact screen and new screen_id.",
      parameters: Type.Object(targeted),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.target("tap", p.screen_id, p.target, p.target_description, {}, signal), `Tapped ${JSON.stringify(p.target)}`),
    },
    {
      name: "long_press",
      label: "Long press",
      description: "Long press a freshly observed target and return the updated compact screen.",
      parameters: Type.Object(targeted),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.target("long_press", p.screen_id, p.target, p.target_description, { duration: 700 }, signal), `Long-pressed ${JSON.stringify(p.target)}`),
    },
    {
      name: "input_text",
      label: "Enter text",
      description: "Tap and enter text into an observed editable field (set submit=true to press Enter/Search), and immediately return the updated compact screen. Ask the user to handle passwords/authentication in the target app.",
      parameters: Type.Object({
        ...targeted,
        text: Type.String({ maxLength: 4000 }),
        submit: Type.Optional(Type.Boolean({ description: "Press IME Enter / Search after entering text (default false)" })),
      }),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.type(p.screen_id, p.target, p.text, p.target_description, signal, p.submit === true)),
    },
    {
      name: "mobile_run_steps",
      label: "Run mobile step sequence",
      description:
        "Hybrid OpenBUA batch executor: run 1-8 predictable Android steps (tap by index or live label text, type with submit=true, swipe direction, key, launch, wait_for) in ONE call with zero LLM round-trip lag between steps, then return the updated compact screen and new screen_id.",
      parameters: Type.Object({
        ...observed,
        steps: Type.Array(mobileStepSchema, { minItems: 1, maxItems: 8 }),
        stopOnError: Type.Optional(Type.Boolean({ description: "Stop if any step fails (default true)" })),
      }),
      execute: async (_id, p: any, signal) => {
        const res = await bridge.runSteps(p.screen_id, p.steps as MobileStep[], p.stopOnError !== false, signal);
        const summary = `Completed ${res.completed}/${res.total} steps in ${res.totalElapsedMs}ms`;
        const payload = res.screen
          ? { ...formatMobileScreen(res.screen, { action: summary }), step_results: res.steps }
          : { ok: res.ok, action: summary, step_results: res.steps };
        return text(payload);
      },
    },
    {
      name: "swipe",
      label: "Scroll",
      description: "Scroll the screen using direction ('up'|'down'|'left'|'right') or explicit 0-1000 from/to points, and immediately return the updated compact screen.",
      parameters: Type.Object({
        ...observed,
        direction: Type.Optional(Type.Union([Type.Literal("up"), Type.Literal("down"), Type.Literal("left"), Type.Literal("right")])),
        from: Type.Optional(point),
        to: Type.Optional(point),
      }),
      execute: async (_id, p: any, signal) => {
        if (p.direction) {
          return outcomeResult(await bridge.swipeDirection(p.screen_id, p.direction, signal), `Swiped ${p.direction}`);
        }
        if (p.from && p.to) {
          return outcomeResult(await bridge.swipe(p.screen_id, p.from, p.to, signal), "Swiped");
        }
        throw Error("Provide direction ('up'|'down'|'left'|'right') or from/to points");
      },
    },
    {
      name: "click_sequence",
      label: "Tap sequence",
      description: "Catch transient controls with 2–5 observed coordinate taps, 50ms apart. Supply a meaningful description for each point.",
      parameters: Type.Object({ ...observed, sequence: Type.Array(point, { minItems: 2, maxItems: 5 }), target_descriptions: Type.Array(Type.String()) }),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.sequence(p.screen_id, p.sequence, p.target_descriptions, signal), "Tap sequence"),
    },
    {
      name: "manage_app",
      label: "Open app",
      description: "Launch an installed app by exact package ID or unambiguous launcher label and immediately return the updated compact screen. No force-stop, uninstall, ADB or shell access.",
      parameters: Type.Object({ ...observed, app_name: Type.String() }),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.command(p.screen_id, "launch", { app_name: p.app_name }, signal), `Launched ${p.app_name}`),
    },
    {
      name: "list_apps",
      label: "Find app",
      description: "List visible launcher app labels and packages.",
      parameters: Type.Object(observed),
      execute: async (_id, p: any, signal) => {
        const res = await bridge.command(p.screen_id, "apps", {}, signal);
        return text(res.result ?? res);
      },
    },
    {
      name: "press_key",
      label: "Navigate",
      description: "Android Back, Home, Recents, Notifications, or Enter. Immediately returns the updated compact screen.",
      parameters: Type.Object({
        ...observed,
        key: Type.Union([Type.Literal("back"), Type.Literal("home"), Type.Literal("recents"), Type.Literal("notifications"), Type.Literal("enter")]),
      }),
      execute: async (_id, p: any, signal) =>
        outcomeResult(await bridge.command(p.screen_id, "global", { action: p.key }, signal), `Pressed ${p.key}`),
    },
    {
      name: "wait_for_delay",
      label: "Wait",
      description: "Wait 0–5 seconds for a transition, then return a fresh compact screen observation.",
      parameters: Type.Object({ milliseconds: Type.Integer({ minimum: 0, maximum: 5000 }) }),
      execute: async (_id, p: any, signal) => {
        await new Promise<void>((resolve, reject) => {
          const abort = () => { clearTimeout(timer); reject(Error("Cancelled")); };
          const timer = setTimeout(() => { signal?.removeEventListener("abort", abort); resolve(); }, p.milliseconds);
          if (signal?.aborted) abort(); else signal?.addEventListener("abort", abort, { once: true });
        });
        try {
          const screen = await bridge.observe(signal, { screenshot: false });
          return text(formatMobileScreen(screen, { action: `Waited ${p.milliseconds}ms` }));
        } catch {
          return text("Wait finished. Observe the screen.");
        }
      },
    },
    {
      name: "ask_user",
      label: "Ask you",
      description: "Pause device actions and ask for missing information, a decision, or a manual login. Reply arrives through the floating panel. Do not ask for passwords or payment secrets in chat.",
      parameters: Type.Object({ question: Type.String({ minLength: 1, maxLength: 2000 }) }),
      execute: async (_id, p: any, signal) => text(await ask(p.question, signal)),
    },
    {
      name: "report_task_status",
      label: "Task result",
      description: "Report completed only after verifying the goal on a fresh screen. Report failed with the specific blocking reason.",
      parameters: Type.Object({ status: Type.Union([Type.Literal("completed"), Type.Literal("failed")]), summary: Type.String({ minLength: 1, maxLength: 6000 }) }),
      execute: async (_id, p: any) => { await report(p.status, p.summary); return text("Result recorded"); },
    },
  ];
}
