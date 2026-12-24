/**
 * How full a conversation is, and when it must be summarized.
 *
 * The count is an estimate: about four characters of text are one token. It is close enough to
 * show the owner how much room is left, and to summarize before the model runs out of room.
 */

/** The room a model is assumed to have when its real size is not known. */
export const DEFAULT_CONTEXT = 128000;

/** The part of the room that starts a summary. */
export const SUMMARY_THRESHOLD = 0.8;

const KNOWN: { pattern: RegExp; limit: number }[] = [
  { pattern: /gpt-6/i, limit: 400000 },
  { pattern: /gpt-5/i, limit: 272000 },
  { pattern: /gpt-4\.1|gpt-4o|o3|o4/i, limit: 128000 },
  { pattern: /claude-(?:opus|sonnet|fable|haiku)-5/i, limit: 1000000 },
  { pattern: /claude/i, limit: 200000 },
  { pattern: /gemini/i, limit: 1000000 },
  { pattern: /grok/i, limit: 256000 },
  { pattern: /composer/i, limit: 200000 },
  { pattern: /minimax/i, limit: 1000000 },
  { pattern: /deepseek/i, limit: 128000 },
  { pattern: /auto|default/i, limit: DEFAULT_CONTEXT }
];

/** The room a model has, from its name. */
export function contextLimit(model?: string): number {
  const name = String(model ?? "");
  for (const known of KNOWN) if (known.pattern.test(name)) return known.limit;
  return DEFAULT_CONTEXT;
}

/** About four characters of text are one token. */
export function estimateTokens(text: string): number {
  const clean = String(text ?? "");
  return Math.ceil(clean.length / 4);
}

/** The tokens a conversation uses, with the instructions and the memory it is sent with. */
export function conversationTokens(messages: { content?: unknown; text?: string }[], extra = ""): number {
  let total = estimateTokens(extra);
  for (const message of messages ?? []) {
    const content = typeof message?.content === "string" ? message.content : message?.text;
    total += estimateTokens(typeof content === "string" ? content : JSON.stringify(content ?? ""));
    total += 4;
  }
  return total;
}

/** The short form the header shows: "12k / 128k". */
export function contextLabel(tokens: number, max: number): string {
  const short = (value: number) => (value >= 1000 ? Math.round(value / 1000) + "k" : String(value));
  return short(Math.max(0, Math.round(tokens))) + " / " + short(max);
}

/** Whether the conversation is full enough to summarize. */
export function shouldSummarize(tokens: number, max: number): boolean {
  return max > 0 && tokens >= max * SUMMARY_THRESHOLD;
}

/**
 * Whether a summary is due once more.
 *
 * A summary is made at the threshold, and again only after the conversation grew a quarter more.
 * The same growth can never start a second summary, so it cannot loop.
 */
export function summaryDue(tokens: number, max: number, summarizedAt?: number): boolean {
  if (!shouldSummarize(tokens, max)) return false;
  if (!summarizedAt) return true;
  return tokens > summarizedAt * 1.25;
}
