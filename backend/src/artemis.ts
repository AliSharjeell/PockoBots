import { createHash, randomUUID } from "node:crypto";

export type Target = number | [number, number];
export type Screen = {
  id: string;
  captured: number;
  package: string;
  width: number;
  height: number;
  rotation: number;
  elements: any[];
  screenshot?: string;
  screenshotError?: string;
};

export type ObserveOptions = {
  /** true = always capture scaled JPEG; false = accessibility tree only (fast); undefined = auto (screenshot only if tree is sparse). */
  screenshot?: boolean;
  maxHeight?: number;
  quality?: number;
};

export type MobileStep = {
  op: "tap" | "long_press" | "type" | "swipe" | "key" | "launch" | "wait" | "wait_for";
  target?: Target;
  text?: string;
  target_description?: string;
  value?: string;
  submit?: boolean;
  direction?: "up" | "down" | "left" | "right";
  from?: [number, number];
  to?: [number, number];
  key?: "back" | "home" | "recents" | "notifications" | "enter";
  app_name?: string;
  ms?: number;
  waitForMs?: number;
};

export type ActionOutcome = {
  ok: boolean;
  message: string;
  screen?: Screen;
  result?: any;
};

const clean = (v: unknown, max = 80) =>
  String(v ?? "").replace(/[\u0000-\u001f\u007f]+/g, " ").trim().slice(0, max);

const shortClass = (cls: unknown) => {
  const s = String(cls || "");
  const dot = s.lastIndexOf(".");
  return (dot >= 0 ? s.slice(dot + 1) : s) || "View";
};

const shortResId = (resId: unknown) => {
  const s = String(resId || "");
  const slash = s.lastIndexOf("/");
  return (slash >= 0 ? s.slice(slash + 1) : s).slice(0, 40);
};

export function isMeaningfulElement(e: any): boolean {
  if (!e || typeof e !== "object") return false;
  const b = e.parsed_bounds;
  if (b && (b.right <= b.left || b.bottom <= b.top)) return false;
  const hasLabel = !!(
    (typeof e.text === "string" && e.text.trim()) ||
    (typeof e["content-desc"] === "string" && e["content-desc"].trim()) ||
    (typeof e.hint === "string" && e.hint.trim()) ||
    (typeof e.state_description === "string" && e.state_description.trim())
  );
  const interactive = !!(e.clickable || e.editable || e.checkable || e.scrollable || e["long-clickable"]);
  return hasLabel || interactive;
}

/** OpenBUA-style compact Android screen formatter: valid JSON (contains screen_id) with crisp one-line controls. */
export function formatMobileScreen(
  screen: Screen,
  opts?: { query?: string; offset?: number; limit?: number; action?: string }
) {
  const query = (opts?.query || "").trim().toLowerCase();
  const offset = Math.max(0, opts?.offset ?? 0);
  const limit = Math.max(1, Math.min(100, opts?.limit ?? 50));
  const w = Math.max(1, screen.width || 1000);
  const h = Math.max(1, screen.height || 2000);

  const meaningful: { index: number; el: any; label: string; res: string; cls: string }[] = [];
  for (let index = 0; index < screen.elements.length; index++) {
    const el = screen.elements[index];
    if (!isMeaningfulElement(el)) continue;
    const label = el.password
      ? "[password]"
      : clean(el.text || el["content-desc"] || el.hint || el.state_description || "", 80);
    const res = shortResId(el["resource-id"]);
    const cls = shortClass(el.class);
    if (query) {
      const hay = `${label} ${clean(el["content-desc"], 80)} ${clean(el.hint, 60)} ${res} ${cls}`.toLowerCase();
      if (!hay.includes(query)) continue;
    }
    meaningful.push({ index, el, label, res, cls });
  }

  const slice = meaningful.slice(offset, offset + limit);
  const controls = slice.map(({ index, el, label, res, cls }) => {
    const b = el.parsed_bounds;
    const cx = b ? Math.round(((b.left + b.right) / 2) * 1000 / w) : 0;
    const cy = b ? Math.round(((b.top + b.bottom) / 2) * 1000 / h) : 0;
    const acts: string[] = [];
    if (el.clickable) acts.push("tap");
    if (el.editable) acts.push("type");
    if (el.scrollable) acts.push("scroll");
    if (el.checkable) acts.push(el.checked ? "checked" : "unchecked");
    if (el.selected) acts.push("selected");
    if (el.enabled === false) acts.push("disabled");
    const extra = [
      acts.length ? `[${acts.join(",")}]` : "",
      res ? `id=${res}` : "",
    ].filter(Boolean).join(" ");
    return `[${index}] ${cls} ${JSON.stringify(label || res || "")} (${cx},${cy})${extra ? " " + extra : ""}`;
  });

  const nextOffset = offset + slice.length < meaningful.length ? offset + slice.length : undefined;
  return {
    ...(opts?.action ? { action: opts.action } : {}),
    screen_id: screen.id,
    package: screen.package,
    size: `${screen.width}x${screen.height}`,
    coordinate_scale: "0-1000",
    total_controls: meaningful.length,
    ...(offset > 0 ? { offset } : {}),
    ...(nextOffset !== undefined ? { next_offset: nextOffset } : {}),
    ...(query ? { query } : {}),
    controls,
    ...(screen.screenshotError ? { screenshot_error: screen.screenshotError } : {}),
  };
}

function swipePointsForDirection(direction: "up" | "down" | "left" | "right"): [[number, number], [number, number]] {
  switch (direction) {
    case "down": return [[500, 780], [500, 240]]; // scroll content down (finger drags up)
    case "up": return [[500, 260], [500, 780]];   // scroll content up (finger drags down)
    case "left": return [[820, 500], [180, 500]];
    case "right": return [[180, 500], [820, 500]];
  }
}

async function sleep(ms: number, signal?: AbortSignal) {
  if (ms <= 0) return;
  await new Promise<void>((resolve, reject) => {
    const abort = () => { clearTimeout(timer); reject(Error("Cancelled")); };
    const timer = setTimeout(() => { signal?.removeEventListener("abort", abort); resolve(); }, ms);
    if (signal?.aborted) abort(); else signal?.addEventListener("abort", abort, { once: true });
  });
}

/** Hybrid OpenBUA + Artemis helper protocol v2, transported locally without ADB or a remote host. */
export class ArtemisBridge {
  last?: Screen;
  constructor(private token: string, private base = "http://127.0.0.1:18889") {}
  private async request(path: string, body?: unknown, signal?: AbortSignal) {
    const response = await fetch(this.base + path, {
      method: body ? "POST" : "GET",
      headers: { "X-Artemis-Token": this.token, "Content-Type": "application/json" },
      body: body ? JSON.stringify(body) : undefined,
      signal: signal ? AbortSignal.any([signal, AbortSignal.timeout(12000)]) : AbortSignal.timeout(12000),
    });
    const value = await response.json() as any;
    if (!response.ok || value.success === false) throw Error(value.error || "Android accessibility operation failed");
    return value;
  }
  async health() {
    try { return { ready: true, ...await this.request("/ping") }; }
    catch { return { ready: false, task_allowed: false, error: "Enable Pocket Agent in Android Accessibility settings" }; }
  }
  private parseScreen(raw: any): Screen {
    if (!Number.isFinite(raw.width) || !Number.isFinite(raw.height) || raw.width <= 0 || raw.height <= 0)
      throw Error("Invalid display dimensions from Artemis");
    const screen: Screen = {
      id: randomUUID(),
      captured: Date.now(),
      package: raw.package || "",
      width: raw.width,
      height: raw.height,
      rotation: raw.rotation,
      elements: raw.elements || [],
      screenshot: raw.has_screenshot ? raw.screenshot_base64 : undefined,
      screenshotError: raw.screenshot_error,
    };
    this.last = screen;
    return screen;
  }
  async observe(signal?: AbortSignal, opts?: ObserveOptions): Promise<Screen> {
    const maxH = opts?.maxHeight ?? 720;
    const quality = opts?.quality ?? 70;
    if (opts?.screenshot === true) {
      const raw = await this.request(`/snapshot?fields=elements&max_height=${maxH}&quality=${quality}`, undefined, signal);
      return this.parseScreen(raw);
    }
    // Fast accessibility-first dump (~30ms, avoids Android's 333ms takeScreenshot rate limit).
    const dumpRaw = await this.request("/dump?fields=elements", undefined, signal);
    const elements: any[] = dumpRaw.elements || [];
    const meaningfulCount = elements.filter(isMeaningfulElement).length;
    if (opts?.screenshot === undefined && meaningfulCount < 3) {
      // Auto-upgrade to a lightweight 720p screenshot when the accessibility tree is sparse.
      try {
        const snapRaw = await this.request(`/snapshot?fields=elements&max_height=${maxH}&quality=${quality}`, undefined, signal);
        return this.parseScreen(snapRaw);
      } catch {
        return this.parseScreen(dumpRaw);
      }
    }
    return this.parseScreen(dumpRaw);
  }
  private signature(element: any) {
    return JSON.stringify([element.package, element["resource-id"], element.class, element.text, element["content-desc"], element.bounds, element.enabled]);
  }
  private fingerprint(screen: any) {
    return createHash("sha256").update(JSON.stringify([screen.package, screen.width, screen.height, screen.rotation,
      (screen.elements || []).map((e: any) => this.signature(e))])).digest("hex");
  }
  private async fresh(screenId: string, signal?: AbortSignal) {
    if (!this.last || screenId !== this.last.id || Date.now() - this.last.captured > 60000)
      throw Error("Observation expired. Call observe_screen again before acting.");
    const current = await this.request("/dump?fields=elements", undefined, signal);
    if (current.package !== this.last.package || current.width !== this.last.width || current.height !== this.last.height)
      throw Error("The foreground app or display changed. Observe again.");
    return current;
  }
  private coordinates(target: Target, current: any, description?: string): [number, number] {
    const screen = this.last!;
    if (typeof target === "number") {
      if (!Number.isInteger(target) || target < 0 || target >= screen.elements.length) throw Error("Invalid element index");
      const element = screen.elements[target];
      if (element.password) throw Error("Use ask_user for passwords or authentication; do not inspect or enter credentials");
      if (!element.enabled || !current.elements.some((e: any) => this.signature(e) === this.signature(element)))
        throw Error("Target changed or is disabled. Observe again.");
      const bounds = element.parsed_bounds;
      if (!bounds || bounds.right <= bounds.left || bounds.bottom <= bounds.top) throw Error("Target has no visible bounds");
      return [(bounds.left + bounds.right) / 2, (bounds.top + bounds.bottom) / 2];
    }
    if (!description?.trim()) throw Error("Coordinate targets need a meaningful target_description");
    if (this.fingerprint(current) !== this.fingerprint(screen)) throw Error("Screen changed. Observe again before using coordinates.");
    if (!Array.isArray(target) || target.length !== 2 || target.some((n) => !Number.isFinite(n) || n < 0 || n > 1000))
      throw Error("Coordinates must be in the 0–1000 scale");
    return [Math.min(screen.width - 1, target[0] * screen.width / 1000), Math.min(screen.height - 1, target[1] * screen.height / 1000)];
  }
  private findElementByText(screen: Screen, label: string, preferEditable = false): number {
    const q = label.trim().toLowerCase();
    if (!q) return -1;
    let exact = -1;
    let partial = -1;
    for (let i = 0; i < screen.elements.length; i++) {
      const e = screen.elements[i];
      if (!isMeaningfulElement(e) || e.enabled === false) continue;
      if (preferEditable && !e.editable && !String(e.class || "").includes("EditText")) continue;
      const fields = [e.text, e["content-desc"], e.hint, shortResId(e["resource-id"])]
        .map((v) => String(v || "").trim().toLowerCase())
        .filter(Boolean);
      if (fields.some((f) => f === q)) { exact = i; break; }
      if (partial < 0 && fields.some((f) => f.includes(q))) partial = i;
    }
    return exact >= 0 ? exact : partial;
  }
  private async settleAndObserve(waitMs: number, signal?: AbortSignal): Promise<Screen | undefined> {
    this.last = undefined;
    try {
      await sleep(waitMs, signal);
      return await this.observe(signal, { screenshot: false });
    } catch {
      this.last = undefined;
      return undefined;
    }
  }
  async target(cmd: string, screenId: string, target: Target, description?: string, extra: any = {}, signal?: AbortSignal): Promise<ActionOutcome> {
    const current = await this.fresh(screenId, signal);
    const [x, y] = this.coordinates(target, current, description);
    await this.request("/action", { cmd, x, y, ...extra }, signal);
    const screen = await this.settleAndObserve(150, signal);
    return { ok: true, message: `${cmd} executed`, screen };
  }
  async type(screenId: string, target: Target, text: string, description?: string, signal?: AbortSignal, submit = false): Promise<ActionOutcome> {
    if (text.length > 4000) throw Error("Text is too long");
    const current = await this.fresh(screenId, signal);
    const [x, y] = this.coordinates(target, current, description);
    await this.request("/action", { cmd: "tap", x, y }, signal);
    await sleep(80, signal);
    await this.request("/action", { cmd: "type", text, ...(submit ? { submit: true } : {}) }, signal);
    const screen = await this.settleAndObserve(submit ? 260 : 140, signal);
    return { ok: true, message: `Text entered${submit ? " and submitted" : ""}`, screen };
  }
  async command(screenId: string, cmd: string, args: any = {}, signal?: AbortSignal): Promise<ActionOutcome> {
    await this.fresh(screenId, signal);
    const result = await this.request("/action", { cmd, ...args }, signal);
    if (cmd === "apps") {
      return { ok: true, message: "Listed apps", result, screen: this.last };
    }
    const waitMs = cmd === "launch" || cmd === "open_url" ? 380 : 180;
    const screen = await this.settleAndObserve(waitMs, signal);
    return { ok: true, message: `${cmd} executed`, result, screen };
  }
  async swipe(screenId: string, from: [number, number], to: [number, number], signal?: AbortSignal): Promise<ActionOutcome> {
    const current = await this.fresh(screenId, signal);
    const [x1, y1] = this.coordinates(from, current, "swipe start");
    const [x2, y2] = this.coordinates(to, current, "swipe end");
    // Fixed: single fresh() check followed directly by /action (no redundant second /dump).
    const result = await this.request("/action", { cmd: "swipe", x1, y1, x2, y2, duration: 280 }, signal);
    const screen = await this.settleAndObserve(220, signal);
    return { ok: true, message: "Swiped", result, screen };
  }
  async swipeDirection(screenId: string, direction: "up" | "down" | "left" | "right", signal?: AbortSignal): Promise<ActionOutcome> {
    const [from, to] = swipePointsForDirection(direction);
    return this.swipe(screenId, from, to, signal);
  }
  async sequence(screenId: string, points: [number, number][], descriptions: string[], signal?: AbortSignal): Promise<ActionOutcome> {
    if (points.length < 2 || points.length > 5 || descriptions.length !== points.length) throw Error("Use 2–5 described points");
    const current = await this.fresh(screenId, signal);
    const pixels = points.map((point, i) => this.coordinates(point, current, descriptions[i]));
    const result = await this.request("/action", { cmd: "tap_sequence", points: pixels }, signal);
    const screen = await this.settleAndObserve(180, signal);
    return { ok: true, message: "Tap sequence executed", result, screen };
  }
  /** OpenBUA-style instant multi-step mobile executor with live accessibility resolution and zero LLM round-trips between steps. */
  async runSteps(screenId: string, steps: MobileStep[], stopOnError = true, signal?: AbortSignal) {
    if (!steps.length || steps.length > 8) throw Error("Provide 1–8 steps");
    if (!this.last || screenId !== this.last.id || Date.now() - this.last.captured > 60000)
      throw Error("Observation expired. Call observe_screen again before acting.");
    const t0 = Date.now();
    const trace: { index: number; op: string; ok: boolean; elapsedMs: number; message: string }[] = [];
    let completed = 0;

    const resolveLiveText = async (label: string, preferEditable: boolean, waitMs: number): Promise<number> => {
      const deadline = Date.now() + Math.max(100, Math.min(4000, waitMs));
      for (;;) {
        if (!this.last) await this.observe(signal, { screenshot: false });
        const idx = this.findElementByText(this.last!, label, preferEditable);
        if (idx >= 0) return idx;
        if (Date.now() >= deadline) return -1;
        await sleep(160, signal);
        await this.observe(signal, { screenshot: false });
      }
    };

    for (let i = 0; i < steps.length; i++) {
      const step = steps[i];
      const st0 = Date.now();
      const waitMs = step.waitForMs ?? 1500;
      try {
        if (!this.last) await this.observe(signal, { screenshot: false });
        const curId = this.last!.id;
        if (step.op === "wait") {
          await sleep(Math.max(0, Math.min(3000, step.ms ?? 500)), signal);
          await this.observe(signal, { screenshot: false });
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Waited ${step.ms ?? 500}ms` });
          completed++;
        } else if (step.op === "wait_for") {
          if (!step.text?.trim()) throw Error("wait_for requires text");
          const idx = await resolveLiveText(step.text, false, waitMs);
          if (idx < 0) throw Error(`Timed out waiting for "${step.text}"`);
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Found "${step.text}" at [${idx}]` });
          completed++;
        } else if (step.op === "tap" || step.op === "long_press") {
          let target = step.target;
          if (target === undefined && step.text) {
            const idx = await resolveLiveText(step.text, false, waitMs);
            if (idx < 0) throw Error(`Control "${step.text}" not found`);
            target = idx;
          }
          if (target === undefined) throw Error(`${step.op} requires target or text`);
          await this.target(step.op === "long_press" ? "long_press" : "tap", this.last!.id, target, step.target_description, step.op === "long_press" ? { duration: 700 } : {}, signal);
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `${step.op} ${step.text || JSON.stringify(target)}` });
          completed++;
        } else if (step.op === "type") {
          const val = step.value ?? "";
          if (val.length > 4000) throw Error("Text is too long");
          let target = step.target;
          if (target === undefined && step.text) {
            const idx = await resolveLiveText(step.text, true, waitMs);
            if (idx >= 0) target = idx;
            else {
              const fallback = await resolveLiveText(step.text, false, 300);
              if (fallback < 0) throw Error(`Input "${step.text}" not found`);
              target = fallback;
            }
          }
          if (target !== undefined) {
            await this.type(this.last!.id, target, val, step.target_description, signal, step.submit === true);
          } else {
            await this.request("/action", { cmd: "type", text: val, ...(step.submit ? { submit: true } : {}) }, signal);
            await this.settleAndObserve(step.submit ? 260 : 140, signal);
          }
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Entered ${val.length} chars${step.submit ? " + Enter" : ""}` });
          completed++;
        } else if (step.op === "swipe") {
          if (step.direction) await this.swipeDirection(curId, step.direction, signal);
          else if (step.from && step.to) await this.swipe(curId, step.from, step.to, signal);
          else throw Error("swipe requires direction or from/to");
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Swiped ${step.direction || "custom"}` });
          completed++;
        } else if (step.op === "key") {
          const k = step.key || "enter";
          await this.command(curId, "global", { action: k }, signal);
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Pressed ${k}` });
          completed++;
        } else if (step.op === "launch") {
          if (!step.app_name?.trim()) throw Error("launch requires app_name");
          await this.command(curId, "launch", { app_name: step.app_name }, signal);
          trace.push({ index: i, op: step.op, ok: true, elapsedMs: Date.now() - st0, message: `Launched ${step.app_name}` });
          completed++;
        } else {
          throw Error(`Unknown mobile step op: ${String((step as any).op)}`);
        }
      } catch (err: any) {
        trace.push({ index: i, op: step.op, ok: false, elapsedMs: Date.now() - st0, message: String(err?.message || err) });
        if (stopOnError) break;
      }
    }
    return {
      ok: completed === steps.length,
      completed,
      total: steps.length,
      totalElapsedMs: Date.now() - t0,
      steps: trace,
      screen: this.last,
    };
  }
}
