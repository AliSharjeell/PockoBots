export type BrowserObserveOptions = {
  query?: string;
  offset?: number;
  limit?: number;
  includeText?: boolean;
};

export type BrowserStep = {
  op: "click" | "type" | "fill" | "key" | "scroll" | "wait_for";
  id?: number;
  text?: string;
  selector?: string;
  value?: string;
  clear?: boolean;
  submit?: boolean;
  enter?: boolean;
  key?: string;
  direction?: "down" | "up" | "top" | "bottom";
  amount?: number;
  gone?: boolean;
  waitForMs?: number;
};

export class BrowserBridge {
  constructor(private token: string, private base = "http://127.0.0.1:18890") {}

  private async request(path: string, body?: unknown, timeoutMs = 15000, signal?: AbortSignal) {
    const combinedSignal = signal
      ? AbortSignal.any([signal, AbortSignal.timeout(timeoutMs)])
      : AbortSignal.timeout(timeoutMs);

    const response = await fetch(this.base + path, {
      method: body ? "POST" : "GET",
      headers: {
        "Authorization": `Bearer ${this.token}`,
        "X-Bot-Token": this.token,
        "Content-Type": "application/json",
      },
      body: body ? JSON.stringify(body) : undefined,
      signal: combinedSignal,
    });

    const value = (await response.json()) as any;
    if (!response.ok || value.error) {
      throw Error(value.error || `Browser bridge request failed (${response.status})`);
    }
    return value;
  }

  async health() {
    try {
      const res = await fetch(this.base + "/ping", { signal: AbortSignal.timeout(3000) });
      return { ready: res.ok, ...(await res.json() as any) };
    } catch {
      return { ready: false, service: "pocket-bot-browser" };
    }
  }

  async state(botId: string) {
    return this.request(`/browser/${botId}/state`);
  }

  async navigate(botId: string, url: string, waitForLoad = true, signal?: AbortSignal, tab?: number) {
    return this.request(`/browser/${botId}/navigate`, { url, waitForLoad, tab, observe: true }, 30000, signal);
  }

  async tabs(botId: string, signal?: AbortSignal) {
    return this.request(`/browser/${botId}/tabs`, undefined, 10000, signal);
  }

  async newTab(botId: string, url = "", signal?: AbortSignal) {
    return this.request(`/browser/${botId}/newtab`, { url, observe: true }, 20000, signal);
  }

  async switchTab(botId: string, index: number, signal?: AbortSignal) {
    return this.request(`/browser/${botId}/switchtab`, { index, observe: true }, 10000, signal);
  }

  async closeTab(botId: string, index: number, signal?: AbortSignal) {
    return this.request(`/browser/${botId}/closetab`, { index }, 10000, signal);
  }

  async observe(botId: string, signal?: AbortSignal, opts?: BrowserObserveOptions) {
    const hasOpts = !!(opts && (opts.query || opts.offset || opts.limit !== undefined || opts.includeText !== undefined));
    return this.request(
      `/browser/${botId}/dom`,
      hasOpts ? { query: opts?.query || "", offset: opts?.offset || 0, limit: opts?.limit ?? 40, includeText: opts?.includeText !== false } : undefined,
      15000,
      signal
    );
  }

  async screenshot(botId: string, width = 540, height = 960, signal?: AbortSignal, quality = 70) {
    return this.request(`/browser/${botId}/screenshot`, { width, height, quality }, 15000, signal);
  }

  async click(
    botId: string,
    id?: number,
    x?: number,
    y?: number,
    signal?: AbortSignal,
    opts?: { text?: string; selector?: string }
  ) {
    return this.request(
      `/browser/${botId}/click`,
      {
        ...(id !== undefined ? { id } : {}),
        ...(x !== undefined ? { x } : {}),
        ...(y !== undefined ? { y } : {}),
        ...(opts?.text ? { text: opts.text } : {}),
        ...(opts?.selector ? { selector: opts.selector } : {}),
        observe: true,
      },
      15000,
      signal
    );
  }

  async type(botId: string, id: number, text: string, clear = false, signal?: AbortSignal, submit = false) {
    return this.request(`/browser/${botId}/type`, { id, text, clear, submit, observe: true }, 15000, signal);
  }

  async key(botId: string, key: string, signal?: AbortSignal) {
    return this.request(`/browser/${botId}/key`, { key, observe: true }, 12000, signal);
  }

  async scroll(
    botId: string,
    direction: "up" | "down" | "top" | "bottom" = "down",
    signal?: AbortSignal,
    opts?: { selector?: string; amount?: number }
  ) {
    return this.request(
      `/browser/${botId}/scroll`,
      { direction, ...(opts?.selector ? { selector: opts.selector } : {}), ...(opts?.amount ? { amount: opts.amount } : {}), observe: true },
      12000,
      signal
    );
  }

  async runSteps(botId: string, steps: BrowserStep[], stopOnError = true, signal?: AbortSignal) {
    return this.request(`/browser/${botId}/run_steps`, { steps, stopOnError, observe: true }, 30000, signal);
  }

  async askHuman(botId: string, reason: string, signal?: AbortSignal) {
    // 5 minutes timeout for human handoff
    return this.request(`/browser/${botId}/ask_human`, { reason, timeoutMs: 300000 }, 310000, signal);
  }

  async action(botId: string, cmd: "back" | "forward" | "reload", signal?: AbortSignal) {
    return this.request(`/browser/${botId}/action`, { cmd, observe: true }, 15000, signal);
  }
}
