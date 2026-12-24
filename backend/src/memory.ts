/**
 * Shared and private memory of the bots.
 *
 * A bot keeps its own notes for its own work. The shared memory is one text that every bot can
 * read and write, so a fact the owner gives to one bot is known by the others. A bot that is set to
 * isolated memory reads and writes none of it.
 */

/** The most a shared memory can hold. The newest text is kept. */
export const SHARED_MEMORY_LIMIT = 8000;

/** The most a single bot's own memory can hold. */
export const BOT_MEMORY_LIMIT = 12000;

/** A memory of a text that is too long keeps its newest part. */
export function trimMemory(text: string, limit: number): string {
  const clean = String(text ?? "").replace(/\r\n/g, "\n").trim();
  if (clean.length <= limit) return clean;
  return clean.slice(clean.length - limit).replace(/^\s+/, "");
}

/**
 * Adds text to a memory without losing what was already there.
 *
 * Text that the memory already holds is not added twice, so importing the same file again leaves
 * the memory as it was.
 */
export function mergeMemory(existing: string, incoming: string, limit = SHARED_MEMORY_LIMIT): { text: string; added: number } {
  const base = String(existing ?? "").replace(/\r\n/g, "\n").trim();
  const extra = String(incoming ?? "").replace(/\r\n/g, "\n").trim();
  if (!extra) return { text: trimMemory(base, limit), added: 0 };
  if (!base) return { text: trimMemory(extra, limit), added: extra.length };
  if (base.includes(extra)) return { text: trimMemory(base, limit), added: 0 };
  return { text: trimMemory(base + "\n\n" + extra, limit), added: extra.length };
}

/** The rule every bot reads, even when the shared memory is still empty. */
export const SHARED_MEMORY_RULE =
  "Shared memory: every bot reads and writes one shared memory. Use remember_shared to add anything the owner says that other bots may need, and keep it short and factual. Never put passwords, keys or payment details in it. When the owner asks for a file that summarizes everything discussed, write that summary as a text or Markdown file with the file-writing tool, so the owner can import it back into memory.";

/** The shared-memory part of the instructions, or nothing for an isolated bot. */
export function memoryBlock(options: { isolated?: boolean; shared: string }): string {
  if (options.isolated) return "";
  const shared = trimMemory(options.shared, SHARED_MEMORY_LIMIT);
  if (!shared) return "";
  return `\nShared memory, written by you and your teammates:\n${shared}\n`;
}
