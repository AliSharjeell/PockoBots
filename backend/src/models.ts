import './network.js';
import {
  createModels,
  createProvider,
  type Api,
  type Model,
} from "@earendil-works/pi-ai";
import { openAICompletionsApi } from "@earendil-works/pi-ai/api/openai-completions.lazy";
import { openAIResponsesApi } from "@earendil-works/pi-ai/api/openai-responses.lazy";
import { anthropicMessagesApi } from "@earendil-works/pi-ai/api/anthropic-messages.lazy";
import { subscriptions } from "./providers.js";
import { isLoopbackUrl, type Settings } from "./storage.js";

/** Returns the effective API key for pi-ai: uses a placeholder for keyless local servers (OmniRoute/Ollama). */
export function effectiveApiKey(settings: Settings): string | undefined {
  if (settings.apiKey) return settings.apiKey;
  return isLoopbackUrl(settings.baseUrl) ? "local" : undefined;
}

export function connection(settings: Settings, vision = false) {
  const minimax=/^MiniMax-M3/i.test(settings.model);
  const model: Model<Api> = {
    id: minimax?settings.model.replace(/\[1m\]$/i,''):settings.model,
    name: settings.model,
    api: settings.api,
    provider: settings.provider,
    baseUrl: settings.baseUrl,
    reasoning: minimax||/^(gpt-[56]|o[134](?:-|$)|claude-|gemini-4|grok-4)/i.test(settings.model),
    ...(minimax?{thinkingLevelMap:{off:null,low:'low',medium:'medium',high:'high',xhigh:'xhigh',max:'max'},...(settings.api==='anthropic-messages'?{compat:{forceAdaptiveThinking:true}}:{})}:{}),
    input: vision || settings.vision === true ? ["text", "image"] : ["text"],
    cost: { input: 0, output: 0, cacheRead: 0, cacheWrite: 0 },
    contextWindow: settings.contextWindow,
    maxTokens: settings.maxTokens,
  };
  const models = createModels();
  models.setProvider(
    createProvider({
      id: settings.provider,
      baseUrl: settings.baseUrl,
      models: [model],
      auth: {
        apiKey: {
          name: "BYOK",
          resolve: async () => ({
            auth: { apiKey: effectiveApiKey(settings) },
          }),
        },
      },
      api:
        settings.api === "anthropic-messages"
          ? anthropicMessagesApi()
          : settings.api === "openai-responses"
            ? openAIResponsesApi()
            : openAICompletionsApi(),
    }),
  );
  return { model, models };
}
export async function testConnection(settings: Settings) {
  if (settings.executionProvider && settings.executionProvider !== "byok") {
    const started=Date.now();const status=(await subscriptions.status()).find(p=>p.id===settings.executionProvider);
    if (!status?.supported || !status.installed) throw Error("Install the selected provider CLI before checking its account");
    if (status.authenticated === false) throw Error("Sign in through the selected provider's terminal login first");
    if (status.authenticated === null) throw Error("This provider does not expose a verified login-status command. Complete its terminal login and send a task to check model access.");
    return {ok:true,latencyMs:Date.now()-started,text:"The vendor CLI reports a signed-in account. Model entitlement and inference were not tested."};
  }
  const { models, model } = connection(settings);
  const started = Date.now();
  const result = await models.completeSimple(
    model,
    {
      messages: [
        { role: "user", content: "Reply with OK only.", timestamp: Date.now() },
      ],
    },
    { signal: AbortSignal.timeout(30000), maxTokens: 1024, reasoning: model.reasoning?'low':undefined },
  );
  if (result.stopReason === "error" || result.stopReason === "aborted"){
    const message=result.errorMessage||'Connection test failed';
    if(/connection error|fetch failed|network error|timed? ?out/i.test(message))throw Error('Could not reach '+new URL(settings.baseUrl).host+'. Check the device internet connection and provider Base URL, then retry Test API. The saved key has not been removed.');
    throw Error(message);
  }
  return {
    ok: true,
    latencyMs: Date.now() - started,
    text: result.content
      .filter((c) => c.type === "text")
      .map((c) => c.text)
      .join(""),
  };
}

/** Fetches live model IDs from an OpenAI-compatible /models endpoint (e.g. OmniRoute, Ollama, LM Studio). */
export async function fetchProviderModels(settings: Settings): Promise<string[]> {
  const base = settings.baseUrl.replace(/\/$/, "");
  const headers: Record<string, string> = { Accept: "application/json" };
  if (settings.apiKey) {
    if (settings.provider === "anthropic") headers["x-api-key"] = settings.apiKey;
    else headers.Authorization = `Bearer ${settings.apiKey}`;
  }
  const response = await fetch(`${base}/models`, { headers, signal: AbortSignal.timeout(10000) });
  if (!response.ok) throw Error(`Could not fetch models from ${new URL(base).host} (HTTP ${response.status})`);
  const body: any = await response.json().catch(() => ({}));
  const list = Array.isArray(body?.data) ? body.data : Array.isArray(body?.models) ? body.models : [];
  const ids: string[] = list
    .map((item: any) => (typeof item === "string" ? item : String(item?.id || item?.name || "")).trim())
    .filter(Boolean);
  return [...new Set(ids)].slice(0, 200);
}
