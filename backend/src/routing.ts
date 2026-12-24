import { FALLBACK_MODELS, modelVision } from "./provider-models.js";
import type { Effort, Settings } from "./storage.js";

/**
 * Automatic model, provider and effort choice.
 *
 * The rules are small on purpose: a routine message gets a cheap model and low effort, a coding
 * task gets a strong model and high effort, and an image needs a model that can see it. The owner
 * can turn this off, and then the effort saved on the bot is used as before.
 */
export type RouteKind = "simple" | "coding" | "vision";
export type Route = { kind: RouteKind; effort: Effort; model: string; images: boolean; reason: string };

const CODING = /\b(?:code|coding|bug|fix|refactor|test|tests|build|compile|typescript|javascript|python|kotlin|java|npm|gradle|api|repo|repository|commit|branch|merge|deploy|error|stack ?trace|function|class|script|sql|docker)\b|```/i;
const CHEAP = /(?:flash|haiku|mini|lite|light|small|free|luna|hydrogen|fast|composer)/i;
const STRONG = /(?:astra|opus|neon|sol|pro\b|terra|argon|carbon|sonnet|fable|ultra|big)/i;

export function classifyTask(text: string, hasImages = false): RouteKind {
  if (hasImages) return "vision";
  return CODING.test(typeof text === "string" ? text : "") ? "coding" : "simple";
}

function firstModel(provider: string, pattern: RegExp): string {
  const models = FALLBACK_MODELS[provider] || [];
  return (models.find(model => pattern.test(model.id) || pattern.test(model.name)) || models[0])?.id || "";
}

/** The model the app names for cheap routines and for coding on this provider. */
export function routeModels(provider: string) {
  return { cheap: firstModel(provider, CHEAP), strong: firstModel(provider, STRONG) };
}

/** A model of this provider that can look at an image, or an empty string when there is none. */
export function visionModel(provider: string, current: string) {
  if (modelVision(provider, current)) return current;
  return (FALLBACK_MODELS[provider] || []).find(model => modelVision(provider, model.id))?.id || "";
}

export function decideRoute(input: { text?: string; images?: boolean; settings: Settings }): Route {
  const settings = input.settings;
  const provider = settings.executionProvider && settings.executionProvider !== "byok" ? settings.executionProvider : "byok";
  const kind = classifyTask(input.text || "", input.images === true);
  if (provider === "byok") {
    // A personal key cannot be swapped by name safely, so its own model is kept.
    const effort: Effort = kind === "coding" ? "high" : "low";
    const images = input.images === true && settings.vision === true;
    return {
      kind: images ? "vision" : kind, effort, model: settings.model, images,
      reason: images ? "Your own model sees images." : kind === "coding" ? "Coding work uses high effort." : "A routine message uses low effort.",
    };
  }
  if (kind === "vision") {
    const model = visionModel(provider, settings.providerModel || "default");
    if (model) return { kind: "vision", effort: "low", model, images: true, reason: "The image needs a model with vision." };
    return { kind: "coding", effort: "high", model: settings.providerModel || "default", images: false, reason: "No model of this provider reports vision; the image path is saved and named instead." };
  }
  if (kind === "coding") {
    const model = routeModels(provider).strong;
    return { kind: "coding", effort: "high", model: model || settings.providerModel || "default", images: false, reason: "Coding work uses the strongest model and high effort." };
  }
  const model = routeModels(provider).cheap;
  return { kind: "simple", effort: "low", model: model || settings.providerModel || "default", images: false, reason: "A routine message uses the cheapest model and low effort." };
}
