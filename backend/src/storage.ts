import { mkdir, readFile, writeFile, rename, chmod } from "node:fs/promises";
import { randomBytes } from "node:crypto";
import { join } from "node:path";
export class Store {
  private writes = new Map<string, Promise<void>>();
  constructor(readonly dir: string) {}
  async init() {
    await mkdir(this.dir, { recursive: true, mode: 0o700 });
    await chmod(this.dir, 0o700);
  }
  async read<T>(name: string, fallback: T): Promise<T> {
    try {
      return JSON.parse(await readFile(join(this.dir, name + ".json"), "utf8"));
    } catch (e: any) {
      if (e.code === "ENOENT") return fallback;
      throw e;
    }
  }
  async write(name: string, value: unknown) {
    const data = JSON.stringify(value);
    const prior = this.writes.get(name) || Promise.resolve();
    const operation = prior
      .catch(() => {})
      .then(async () => {
        const path = join(this.dir, name + ".json");
        const temp = path + "." + randomBytes(6).toString("hex") + ".tmp";
        await writeFile(temp, data, { mode: 0o600 });
        await rename(temp, path);
        await chmod(path, 0o600);
      });
    this.writes.set(name, operation);
    try {
      await operation;
    } finally {
      if (this.writes.get(name) === operation) this.writes.delete(name);
    }
  }
  async token() {
    let token = await this.read<string>("token", "");
    if (!token) {
      token = randomBytes(32).toString("hex");
      await this.write("token", token);
    }
    return token;
  }
}
export type Effort='low'|'medium'|'high'|'xhigh'|'max';
export type Settings = {
  executionProvider?: "byok" | "codex" | "claude" | "opencode" | "gemini" | "grok" | "cursor";
  providerModel?: string;
  provider: "openai" | "anthropic";
  api: "openai-completions" | "openai-responses" | "anthropic-messages";
  baseUrl: string;
  model: string;
  apiKey: string;
  contextWindow: number;
  maxTokens: number;
  /** Set when the owner's own model can look at images. Media is sent only then. */
  vision?: boolean;
  /** Choose the model and effort by rule: cheap for routines, strong for coding, vision for images. */
  autoRoute?: boolean;
  /** Optional name or title bots use to address the owner. Empty means default neutral address. */
  addressAs?: string;
};

/**
 * Optional owner-preferred form of address.
 *
 * Returns an empty string when unset so bots speak naturally unless the owner explicitly
 * configured a preferred name or title in Settings.
 */
export function ownerAddressLine(addressAs?: string): string {
  const name = String(addressAs ?? "").replace(/[\r\n]+/g, " ").trim().slice(0, 60).replace(/["`]/g, "");
  if (!name) return "";
  return `Address the owner as "${name}".`;
}
/** True when a Base URL targets the local device loopback (e.g. OmniRoute, Ollama, LM Studio). */
export function isLoopbackUrl(rawUrl: string): boolean {
  try {
    const url = new URL(rawUrl);
    return ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname.toLowerCase());
  } catch {
    return false;
  }
}

export const defaults: Settings = {
  provider: "openai",
  api: "openai-responses",
  baseUrl: "https://api.openai.com/v1",
  model: "gpt-6-luna",
  apiKey: "",
  contextWindow: 400000,
  maxTokens: 16384,
  addressAs: "",
};
export function validateSettings(input: any, previous: Settings): Settings {
  const s = {
    ...previous,
    ...input,
    apiKey:
      input.apiKey === undefined || input.apiKey === ""
        ? input.provider && input.provider !== previous.provider
          ? ""
          : previous.apiKey
        : input.apiKey,
  };
  s.executionProvider ??= "byok"; s.providerModel ??= "default";
  if (input.vision !== undefined && typeof input.vision !== "boolean") throw Error("Invalid image setting");
  s.vision = s.vision === true;
  if (input.autoRoute !== undefined && typeof input.autoRoute !== "boolean") throw Error("Invalid automatic choice setting");
  s.autoRoute = s.autoRoute === true;
  if (!["byok","codex","claude","opencode","gemini","grok","cursor"].includes(s.executionProvider) || typeof s.providerModel !== "string" || s.providerModel.length > 200) throw Error("Invalid execution provider or provider model");
  if (input.addressAs !== undefined && typeof input.addressAs !== "string") throw Error("Invalid name for the owner");
  // The name is one line of text, so a pasted paragraph cannot take over the instructions.
  s.addressAs = String(s.addressAs ?? "").replace(/[\r\n]+/g, " ").trim().slice(0, 60);
  if (input.clearKey === true) s.apiKey = "";
  if (
    !["openai", "anthropic"].includes(s.provider) ||
    !["openai-completions", "openai-responses", "anthropic-messages"].includes(
      s.api,
    )
  )
    throw Error("Unsupported provider or API");
  if ((s.provider === "anthropic") !== (s.api === "anthropic-messages"))
    throw Error("Provider and API protocol must match");
  const url = new URL(s.baseUrl);
  if (url.username || url.password || url.search || url.hash)
    throw Error("Base URL must not contain credentials, query, or fragment");
  if (
    url.protocol !== "https:" &&
    !(
      url.protocol === "http:" &&
      ["localhost", "127.0.0.1", "[::1]"].includes(url.hostname)
    )
  )
    throw Error("Use HTTPS, or HTTP for localhost");
  // Local and third-party OpenAI-compatible gateways (OmniRoute, Ollama, LM Studio, OpenRouter)
  // generally implement /v1/chat/completions rather than OpenAI's /v1/responses API.
  if (
    s.provider === "openai" &&
    s.api === "openai-responses" &&
    input.api === undefined &&
    url.hostname.toLowerCase() !== "api.openai.com"
  ) {
    s.api = "openai-completions";
  }
  if (
    typeof s.model !== "string" ||
    !s.model.trim() ||
    s.model.length > 200 ||
    typeof s.apiKey !== "string"
  )
    throw Error("Model and key must be strings");
  for (const k of ["contextWindow", "maxTokens"] as const)
    if (!Number.isInteger(s[k]) || s[k] < 128 || s[k] > 2000000)
      throw Error("Invalid token limits");
  if (s.maxTokens > s.contextWindow)
    throw Error("Output limit exceeds context window");
  return {
    executionProvider: s.executionProvider,
    providerModel: s.providerModel,
    provider: s.provider,
    api: s.api,
    baseUrl: s.baseUrl.replace(/\/$/, ""),
    model: s.model.trim(),
    apiKey: s.apiKey,
    contextWindow: s.contextWindow,
    maxTokens: s.maxTokens,
    vision: s.vision,
    autoRoute: s.autoRoute,
    addressAs: s.addressAs,
  };
}
export function publicSettings(s: Settings) {
  const { apiKey, ...rest } = s;
  return { ...rest, hasKey: !!apiKey, localEndpoint: isLoopbackUrl(s.baseUrl) };
}
