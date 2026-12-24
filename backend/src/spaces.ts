import { randomUUID } from "node:crypto";
import { Type } from "typebox";
import type { AgentTool } from "@earendil-works/pi-agent-core";
import type { Store } from "./storage.js";
import type { Bots } from "./bots.js";

/** Structured summary rendered by the native Android home-screen Space AppWidget. */
export type SpaceWidgetCard = {
  title: string;
  headline: string;
  subtitle: string;
  badge?: string;
  accent?: string;
  /** Optional 0–100 progress bar rendered on the widget. */
  progress?: number;
  /** Up to 4 compact key/value rows displayed on the widget. */
  items?: { label: string; value: string }[];
  updatedAt: number;
};

/** One live interactive mini-app ("Space") inside PockoBots. */
export type Space = {
  id: string;
  botId: string;
  name: string;
  icon: string;
  accent: string;
  description: string;
  /** Full self-contained HTML/CSS/JS mini-app rendered in the top 50% WebView. */
  appHtml: string;
  /** Optional custom HTML/CSS/JS widget preview rendered in the Widget tab. */
  widgetHtml: string;
  /** Structured card data synced to the Android home-screen AppWidget. */
  widgetCard: SpaceWidgetCard;
  /** Durable JSON state shared between the Space app UI, the Space AI, and the Widget. */
  data: Record<string, any>;
  /** Incremented on every app, data, or widget update so clients hot-sync immediately. */
  version: number;
  created: number;
  updated: number;
};

export type SpaceSummary = {
  id: string;
  botId: string;
  name: string;
  icon: string;
  accent: string;
  description: string;
  hasApp: boolean;
  hasWidget: boolean;
  widgetCard: SpaceWidgetCard;
  version: number;
  created: number;
  updated: number;
};

const MAX_SPACES = 24;
const MAX_HTML_LENGTH = 260_000;
const MAX_DATA_JSON = 260_000;

function cleanHex(value: unknown, fallback = "#007AFF"): string {
  const s = typeof value === "string" ? value.trim() : "";
  return /^#[0-9a-fA-F]{6}$/.test(s) ? s : fallback;
}

function cleanText(value: unknown, max: number, fallback = ""): string {
  if (typeof value !== "string") return fallback;
  return value.replace(/[\x00-\x08\x0b\x0c\x0e-\x1f]/g, "").trim().slice(0, max);
}

function cleanWidgetCard(input: any, fallbackTitle: string, fallbackAccent: string, previous?: SpaceWidgetCard): SpaceWidgetCard {
  const base: SpaceWidgetCard = previous ?? {
    title: fallbackTitle,
    headline: "Ready to design",
    subtitle: "Ask the chat below to build your Space & Widget",
    accent: fallbackAccent,
    updatedAt: Date.now(),
  };
  if (!input || typeof input !== "object") return base;
  const items = Array.isArray(input.items)
    ? input.items
        .filter((item: any) => item && typeof item === "object")
        .slice(0, 4)
        .map((item: any) => ({
          label: cleanText(item.label, 40, ""),
          value: cleanText(item.value, 40, ""),
        }))
        .filter((item: { label: string; value: string }) => item.label || item.value)
    : base.items;
  let progress = base.progress;
  if (input.progress === null) progress = undefined;
  else if (typeof input.progress === "number" && Number.isFinite(input.progress)) {
    progress = Math.max(0, Math.min(100, Math.round(input.progress)));
  }
  return {
    title: cleanText(input.title, 48, base.title || fallbackTitle),
    headline: cleanText(input.headline, 60, base.headline),
    subtitle: cleanText(input.subtitle, 120, base.subtitle),
    badge: input.badge !== undefined ? cleanText(input.badge, 32, "") : base.badge,
    accent: input.accent !== undefined ? cleanHex(input.accent, base.accent || fallbackAccent) : (base.accent || fallbackAccent),
    ...(progress !== undefined ? { progress } : {}),
    ...(items && items.length ? { items } : {}),
    updatedAt: Date.now(),
  };
}

/** Built-in Space starter prompts the user can tap or customize. */
export const SPACE_STARTERS = [
  {
    id: "calories",
    name: "Calorie Tracker",
    icon: "🍽️",
    accent: "#10B981",
    description: "Snap meal photos to log daily calories & macros",
    prompt: "Build me a sleek daily calorie & macro tracker Space with a calorie ring, today's meal log (with quick delete/edit), protein/carbs/fat bars, and a matching Calorie Widget showing remaining calories for the day. When I send a food photo or message, analyze it and update the tracker right away.",
  },
  {
    id: "namaz",
    name: "Namaz Times",
    icon: "🕌",
    accent: "#06B6D4",
    description: "Daily prayer schedule with live countdown & ringing calls",
    prompt: "Build me a clean Namaz Times Space showing all 5 daily prayers (Fajr, Dhuhr, Asr, Maghrib, Isha) with a live countdown to the next prayer, daily completion checkboxes, and a Next Prayer Widget. Check my city/timezone or ask me for my city, then schedule daily ringing calls (urgent: true) for each prayer time using schedule_reminder.",
  },
  {
    id: "cut-countdown",
    name: "Cut Countdown",
    icon: "🔥",
    accent: "#F59E0B",
    description: "Track your cut days left, weight log & home widget",
    prompt: "Build me a Cut Countdown Space with a big days-remaining countdown, progress bar, daily weight check-in chart, and a sleek Cut Countdown Widget I can pin to my home screen. Ask me my target end date and goal weight so we can personalize it.",
  },
  {
    id: "blank",
    name: "New Space",
    icon: "✨",
    accent: "#007AFF",
    description: "Describe any mini-app, tracker, or widget in chat",
    prompt: "",
  },
] as const;

export class Spaces {
  private records: Space[] = [];

  constructor(
    private store: Store,
    private bots: Bots,
    private publish: (value: unknown) => void,
    private redact: (text: string) => string,
  ) {}

  async init() {
    const saved = await this.store.read<{ schema?: number; spaces?: Space[] }>("spaces", { schema: 1, spaces: [] });
    this.records = Array.isArray(saved.spaces) ? saved.spaces : [];
    // Keep only spaces whose backing bot still exists.
    const valid: Space[] = [];
    for (const space of this.records) {
      try {
        this.bots.get(space.botId);
        valid.push(space);
      } catch {}
    }
    if (valid.length !== this.records.length) {
      this.records = valid;
      await this.persist();
    }
  }

  private persist() {
    return this.store.write("spaces", { schema: 1, spaces: this.records });
  }

  private async changed(spaceId?: string, version?: number) {
    await this.persist();
    this.publish({
      type: "spaces",
      spaces: this.list(),
      ...(spaceId ? { spaceId, version } : {}),
    });
  }

  list(): SpaceSummary[] {
    return this.records
      .map((s) => ({
        id: s.id,
        botId: s.botId,
        name: s.name,
        icon: s.icon,
        accent: s.accent,
        description: s.description,
        hasApp: s.appHtml.trim().length > 0,
        hasWidget: s.widgetHtml.trim().length > 0 || Boolean(s.widgetCard?.headline && s.widgetCard.headline !== "Ready to design"),
        widgetCard: s.widgetCard,
        version: s.version,
        created: s.created,
        updated: s.updated,
      }))
      .sort((a, b) => b.updated - a.updated);
  }

  get(id: string): Space {
    const space = this.records.find((s) => s.id === id);
    if (!space) throw Error("Space not found");
    return space;
  }

  findByBotId(botId: string): Space | undefined {
    return this.records.find((s) => s.botId === botId);
  }

  async create(input: any = {}): Promise<Space> {
    if (this.records.length >= MAX_SPACES) throw Error(`Space limit reached (${MAX_SPACES})`);
    const starter = typeof input.starter === "string" ? SPACE_STARTERS.find((s) => s.id === input.starter) : undefined;
    const name = cleanText(input.name, 48, starter?.name || "New Space") || "New Space";
    const icon = cleanText(input.icon, 12, starter?.icon || "✨") || "✨";
    const accent = cleanHex(input.accent, starter?.accent || "#007AFF");
    const description = cleanText(input.description, 160, starter?.description || "Interactive mini-app & widget");
    const id = randomUUID();

    // Every Space owns a dedicated Space bot (with urgent calls & notifications enabled by default).
    const bot = await this.bots.create({
      name,
      avatar: "bot",
      accent,
      personality: "Proactive Space app builder and live mini-app controller. Concise, responsive, and visual.",
      role: `You power the PockoBots Space "${name}". Build and update the interactive Space UI, persistent data, widget, notifications, and scheduled calls as requested by the owner.`,
      kind: "unified",
      allowShell: true,
      allowUrgent: true,
      spaceId: id,
    });

    const now = Date.now();
    const space: Space = {
      id,
      botId: bot.id,
      name,
      icon,
      accent,
      description,
      appHtml: "",
      widgetHtml: "",
      widgetCard: {
        title: name,
        headline: "Ready to build",
        subtitle: description,
        accent,
        updatedAt: now,
      },
      data: {},
      version: 1,
      created: now,
      updated: now,
    };

    this.records.push(space);
    await this.changed(space.id, space.version);

    const initialPrompt = cleanText(input.prompt, 4000, "") || (input.autoRunStarter && starter?.prompt ? starter.prompt : "");
    if (initialPrompt) {
      await this.bots.enqueue(bot.id, initialPrompt, "user");
    }

    return space;
  }

  async update(id: string, input: any = {}): Promise<Space> {
    const space = this.get(id);
    if (input.name !== undefined) {
      const nextName = cleanText(input.name, 48, "");
      if (nextName) space.name = nextName;
    }
    if (input.icon !== undefined) {
      const nextIcon = cleanText(input.icon, 12, "");
      if (nextIcon) space.icon = nextIcon;
    }
    if (input.accent !== undefined) space.accent = cleanHex(input.accent, space.accent);
    if (input.description !== undefined) space.description = cleanText(input.description, 160, space.description);
    if (typeof input.appHtml === "string") {
      if (input.appHtml.length > MAX_HTML_LENGTH) throw Error("Space app HTML is too large (max 260 KB)");
      space.appHtml = input.appHtml;
    }
    if (typeof input.widgetHtml === "string") {
      if (input.widgetHtml.length > MAX_HTML_LENGTH) throw Error("Space widget HTML is too large (max 260 KB)");
      space.widgetHtml = input.widgetHtml;
    }
    if (input.widgetCard && typeof input.widgetCard === "object") {
      space.widgetCard = cleanWidgetCard(input.widgetCard, space.name, space.accent, space.widgetCard);
    }
    if (input.data && typeof input.data === "object" && !Array.isArray(input.data)) {
      const serialized = JSON.stringify(input.data);
      if (serialized.length > MAX_DATA_JSON) throw Error("Space data exceeds 260 KB limit");
      space.data = JSON.parse(serialized);
    }
    space.version += 1;
    space.updated = Date.now();
    await this.changed(space.id, space.version);
    return space;
  }

  async setData(id: string, data: Record<string, any>, mode: "merge" | "replace" = "replace", widgetCard?: any): Promise<Space> {
    const space = this.get(id);
    if (!data || typeof data !== "object" || Array.isArray(data)) throw Error("Space data must be a JSON object");
    const nextData = mode === "merge" ? { ...space.data, ...data } : data;
    const serialized = JSON.stringify(nextData);
    if (serialized.length > MAX_DATA_JSON) throw Error("Space data exceeds 260 KB limit");
    space.data = JSON.parse(serialized);
    if (widgetCard && typeof widgetCard === "object") {
      space.widgetCard = cleanWidgetCard(widgetCard, space.name, space.accent, space.widgetCard);
    }
    space.version += 1;
    space.updated = Date.now();
    await this.changed(space.id, space.version);
    return space;
  }

  async remove(id: string) {
    const space = this.get(id);
    this.records = this.records.filter((s) => s.id !== id);
    try {
      await this.bots.remove(space.botId);
    } catch {}
    await this.changed();
  }

  /** Space-specific tools attached to a Space's backing bot. */
  toolsFor(spaceId: string): AgentTool<any>[] {
    return [
      {
        name: "space_get_state",
        label: "Read Space state",
        description: "Read this Space's current persistent JSON data, widget card, metadata, and optionally its current app/widget HTML so you can inspect or modify it accurately.",
        parameters: Type.Object({
          include_html: Type.Optional(Type.Boolean({ description: "Set true to also return appHtml and widgetHtml for editing." })),
        }),
        execute: async (_id, p: any) => {
          const space = this.get(spaceId);
          const payload: any = {
            id: space.id,
            name: space.name,
            icon: space.icon,
            accent: space.accent,
            description: space.description,
            version: space.version,
            hasApp: space.appHtml.trim().length > 0,
            hasWidget: space.widgetHtml.trim().length > 0,
            data: space.data,
            widgetCard: space.widgetCard,
          };
          if (p?.include_html === true) {
            payload.appHtml = space.appHtml;
            payload.widgetHtml = space.widgetHtml;
          }
          return { content: [{ type: "text", text: this.redact(JSON.stringify(payload)) }], details: {} };
        },
      },
      {
        name: "space_update_app",
        label: "Build or update Space UI",
        description: "Create or replace this Space's interactive HTML/CSS/JS app shown in the top 50% of the screen. Must be a single self-contained HTML document (inline CSS & JS, zero external CDN links so it works offline). Use window.PockoSpace.getData(), window.PockoSpace.setData(obj), window.PockoSpace.sendToChat(text), window.PockoSpace.takePhoto(), and window.onPockoSpaceData = (data) => render(data) so both user taps and chat commands stay seamlessly synced!",
        parameters: Type.Object({
          html: Type.String({ maxLength: MAX_HTML_LENGTH, description: "Full self-contained HTML document for the top 50% mini-app." }),
          name: Type.Optional(Type.String({ maxLength: 48 })),
          icon: Type.Optional(Type.String({ maxLength: 12, description: "Short emoji icon e.g. 🍽️, 🕌, 🔥" })),
          accent: Type.Optional(Type.String({ description: "Hex accent color like #10B981" })),
          description: Type.Optional(Type.String({ maxLength: 160 })),
          data: Type.Optional(Type.Record(Type.String(), Type.Any(), { description: "Optional initial or updated JSON data for the app." })),
          widget_card: Type.Optional(Type.Object({
            title: Type.Optional(Type.String({ maxLength: 48 })),
            headline: Type.Optional(Type.String({ maxLength: 60 })),
            subtitle: Type.Optional(Type.String({ maxLength: 120 })),
            badge: Type.Optional(Type.String({ maxLength: 32 })),
            accent: Type.Optional(Type.String()),
            progress: Type.Optional(Type.Number({ minimum: 0, maximum: 100 })),
            items: Type.Optional(Type.Array(Type.Object({ label: Type.String({ maxLength: 40 }), value: Type.String({ maxLength: 40 }) }), { maxItems: 4 })),
          })),
        }),
        execute: async (_id, p: any) => {
          const updated = await this.update(spaceId, {
            appHtml: p.html,
            ...(p.name !== undefined ? { name: p.name } : {}),
            ...(p.icon !== undefined ? { icon: p.icon } : {}),
            ...(p.accent !== undefined ? { accent: p.accent } : {}),
            ...(p.description !== undefined ? { description: p.description } : {}),
            ...(p.data !== undefined ? { data: p.data } : {}),
            ...(p.widget_card !== undefined ? { widgetCard: p.widget_card } : {}),
          });
          return {
            content: [{ type: "text", text: JSON.stringify({ ok: true, id: updated.id, name: updated.name, version: updated.version }) }],
            details: {},
          };
        },
      },
      {
        name: "space_set_data",
        label: "Update Space data",
        description: "Update this Space's live JSON state without rewriting its HTML — ideal when logging a meal from a photo, correcting an entry (e.g. changing chocolate to beef), toggling a habit, or updating a countdown. Also pass widget_card to keep the home-screen widget fresh!",
        parameters: Type.Object({
          data: Type.Record(Type.String(), Type.Any(), { description: "JSON object to merge into or replace the Space's data." }),
          mode: Type.Optional(Type.Union([Type.Literal("merge"), Type.Literal("replace")])),
          widget_card: Type.Optional(Type.Object({
            title: Type.Optional(Type.String({ maxLength: 48 })),
            headline: Type.Optional(Type.String({ maxLength: 60 })),
            subtitle: Type.Optional(Type.String({ maxLength: 120 })),
            badge: Type.Optional(Type.String({ maxLength: 32 })),
            accent: Type.Optional(Type.String()),
            progress: Type.Optional(Type.Number({ minimum: 0, maximum: 100 })),
            items: Type.Optional(Type.Array(Type.Object({ label: Type.String({ maxLength: 40 }), value: Type.String({ maxLength: 40 }) }), { maxItems: 4 })),
          })),
        }),
        execute: async (_id, p: any) => {
          const updated = await this.setData(spaceId, p.data, p.mode === "merge" ? "merge" : "replace", p.widget_card);
          return {
            content: [{ type: "text", text: JSON.stringify({ ok: true, version: updated.version, data: updated.data, widgetCard: updated.widgetCard }) }],
            details: {},
          };
        },
      },
      {
        name: "space_update_widget",
        label: "Design Space Widget",
        description: "Create or update this Space's Widget (both the live HTML widget preview in the Widget tab AND the structured widget_card shown on the Android home screen). Always include widget_card so pinning to the Android home screen shows crisp live numbers, progress bar, and rows!",
        parameters: Type.Object({
          widget_html: Type.Optional(Type.String({ maxLength: MAX_HTML_LENGTH, description: "Optional self-contained HTML/CSS/JS compact widget preview for the Widget tab. Uses window.PockoSpace.getData()." })),
          widget_card: Type.Object({
            title: Type.String({ maxLength: 48 }),
            headline: Type.String({ maxLength: 60, description: "Big hero stat e.g. '1,420 / 2,200 kcal' or '38 Days Left'" }),
            subtitle: Type.String({ maxLength: 120, description: "Secondary line e.g. '780 kcal left · 112g protein'" }),
            badge: Type.Optional(Type.String({ maxLength: 32, description: "Short pill e.g. 'On Track' or 'Next: Asr 4:42 PM'" })),
            accent: Type.Optional(Type.String({ description: "Hex accent color e.g. #10B981" })),
            progress: Type.Optional(Type.Number({ minimum: 0, maximum: 100, description: "0–100 progress bar value" })),
            items: Type.Optional(Type.Array(Type.Object({
              label: Type.String({ maxLength: 40 }),
              value: Type.String({ maxLength: 40 }),
            }), { maxItems: 4 })),
          }),
        }),
        execute: async (_id, p: any) => {
          const updated = await this.update(spaceId, {
            ...(typeof p.widget_html === "string" ? { widgetHtml: p.widget_html } : {}),
            widgetCard: p.widget_card,
          });
          return {
            content: [{ type: "text", text: JSON.stringify({ ok: true, version: updated.version, widgetCard: updated.widgetCard }) }],
            details: {},
          };
        },
      },
    ];
  }

  /** Instructions injected into a Space bot's system prompt. */
  instructionsFor(spaceId: string): string {
    const space = this.records.find((s) => s.id === spaceId);
    if (!space) return "";
    const statePreview = JSON.stringify(space.data).slice(0, 3000);
    return [
      `\n=== POCKOBOTS SPACE MODE ===`,
      `You are the live AI controller and builder of the PockoBots Space "${space.name}" (id: ${space.id}).`,
      `The owner sees a 50/50 split screen: TOP 50% is the live Space App (or Widget tab when toggled to Widget), BOTTOM 50% is this chat.`,
      `Current Space state: hasApp=${space.appHtml.trim().length > 0}, hasWidget=${space.widgetHtml.trim().length > 0}, version=${space.version}, data=${statePreview}`,
      `How to build & control this Space:`,
      `1. To build or redesign the top app UI, call space_update_app with a single self-contained mobile-first HTML/CSS/JS document (no external CDN scripts/fonts). Style it sleekly for dark/light themes (check window.PockoSpace.theme === "dark").`,
      `2. Inside your HTML/JS app, ALWAYS use the injected window.PockoSpace bridge:`,
      `   - window.PockoSpace.getData() -> returns the latest persistent JSON state synchronously.`,
      `   - window.PockoSpace.setData(newData) -> persists user taps/edits back to PockoBots so you see them in chat!`,
      `   - window.PockoSpace.sendToChat(text) -> triggers a chat message to you from an app button.`,
      `   - window.PockoSpace.takePhoto() -> opens the phone camera directly (great for "Snap meal" buttons!).`,
      `   - Define window.onPockoSpaceData = function(data) { ... } so when you call space_set_data, the UI updates smoothly without losing scroll position.`,
      `3. To log data from a photo or message, or fix a previous log (e.g. "nah bro I ate rice and beef"), FIRST call space_get_state if needed, then call space_set_data (with updated data AND updated widget_card!) so the top UI and home-screen widget update immediately.`,
      `4. To create or refine a Widget (e.g. a cut countdown widget or daily calorie widget), call space_update_widget with BOTH a clean compact widget_html AND a rich structured widget_card (title, headline, subtitle, badge, progress, items) so the owner can preview it in the Widget tab AND pin it to their Android home screen.`,
      `5. Spaces can notify or ring/call the owner! Use notify_user (urgent: false for notification, urgent: true for ringing call) and schedule_reminder (repeat: "daily", time: "HH:mm", urgent: true for recurring ringing calls like Namaz prayer times!).`,
      `6. Keep your chat replies short and punchy — the live app above already shows the rich visuals.`,
    ].join("\n");
  }
}
