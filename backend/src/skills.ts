import { randomUUID } from "node:crypto";
import type { Store } from "./storage.js";

/**
 * Reusable slash-command skills for bots.
 *
 * Skills can be invoked in chat with `/<slug> [input]` (e.g., `/x-outliers @OGMayank`),
 * or managed from Settings and `/skills`.
 */
export type Skill = {
  id: string;
  slug: string;
  name: string;
  description: string;
  prompt: string;
  builtin?: boolean;
};

export const BUILTIN_SKILLS: Skill[] = [
  {
    id: "builtin-x-outliers",
    slug: "x-outliers",
    name: "X Outlier Research",
    description: "Find 10x+ view outliers for an X creator or niche and draft original adaptations.",
    prompt: "Use the installed X (Twitter) API integration (x_find_outliers, x_user_recent_posts, x_search_posts) to research the target creator or niche. Calculate average views, identify posts performing 10x+ above average, explain why those hooks/formats worked, and propose 3 original content adaptations without copying.",
    builtin: true,
  },
  {
    id: "builtin-code-review",
    slug: "code-review",
    name: "Code Review",
    description: "Review recent git changes or target files for bugs and security issues.",
    prompt: "Inspect the requested files or recent git diff in the workspace. Report concrete bugs, security risks, and edge cases ordered by severity, with exact file paths and concise fixes.",
    builtin: true,
  },
  {
    id: "builtin-deep-research",
    slug: "deep-research",
    name: "Deep Research",
    description: "Research a topic with public readers and integrations, returning a cited brief.",
    prompt: "Research the topic thoroughly using available web readers and installed integrations. Cross-check facts, never invent sources, and deliver a concise structured summary with links.",
    builtin: true,
  },
  {
    id: "builtin-mcp-setup",
    slug: "mcp-setup",
    name: "MCP & API Setup",
    description: "Configure and verify a custom MCP server or REST API connection.",
    prompt: "Help configure the requested MCP server or REST API using add_integration. Keep all API keys in env/headers (never in command args), verify available tools with integration_tools, and report exact status.",
    builtin: true,
  },
];

export function normalizeSlug(raw: unknown): string {
  const slug = String(raw ?? "").trim().toLowerCase().replace(/^\/+/, "").replace(/[^a-z0-9-]+/g, "-").replace(/^-+|-+$/g, "").slice(0, 32);
  if (!slug) throw Error("Enter a skill command name (letters, numbers, hyphens)");
  if (["mcp", "api", "skills", "skill", "model", "memory", "summarize", "clear", "backup", "help"].includes(slug)) {
    throw Error(`/${slug} is a built-in command; choose another skill name`);
  }
  return slug;
}

export class Skills {
  private custom: Skill[] = [];
  constructor(private store: Store) {}

  async init() {
    const saved = await this.store.read<Skill[]>("skills", []);
    this.custom = Array.isArray(saved) ? saved.filter(s => s && typeof s.slug === "string" && typeof s.prompt === "string") : [];
  }

  private persist() {
    return this.store.write("skills", this.custom);
  }

  list(): Skill[] {
    const customSlugs = new Set(this.custom.map(s => s.slug));
    return [...this.custom, ...BUILTIN_SKILLS.filter(s => !customSlugs.has(s.slug))];
  }

  find(slugOrId: string): Skill | undefined {
    const key = slugOrId.trim().toLowerCase().replace(/^\/+/, "");
    return this.list().find(s => s.slug === key || s.id === slugOrId);
  }

  async save(input: any): Promise<Skill> {
    if (!input || typeof input !== "object") throw Error("Invalid skill");
    const slug = normalizeSlug(input.slug || input.name);
    const name = String(input.name ?? slug).trim().slice(0, 60);
    if (!name) throw Error("Enter a skill name");
    const description = String(input.description ?? "").trim().slice(0, 160);
    const prompt = String(input.prompt ?? "").trim();
    if (!prompt || prompt.length > 8000) throw Error("Enter skill instructions (1–8000 characters)");
    const existingIndex = this.custom.findIndex(s => (input.id && s.id === input.id) || s.slug === slug);
    if (existingIndex < 0 && this.custom.length >= 64) throw Error("Skill limit reached (64)");
    const skill: Skill = {
      id: existingIndex >= 0 ? this.custom[existingIndex]!.id : randomUUID(),
      slug,
      name,
      description,
      prompt,
      builtin: false,
    };
    if (existingIndex >= 0) this.custom[existingIndex] = skill;
    else this.custom.push(skill);
    await this.persist();
    return skill;
  }

  async remove(id: string) {
    const before = this.custom.length;
    this.custom = this.custom.filter(s => s.id !== id && s.slug !== id);
    if (this.custom.length === before) throw Error("Custom skill not found (built-in skills cannot be deleted)");
    await this.persist();
  }
}
