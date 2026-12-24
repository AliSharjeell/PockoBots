/**
 * One backup file for the whole app.
 *
 * The file holds the bots, the settings, the memories and the conversation summaries. API keys are
 * left out unless the owner asks for them, so a backup can be shared or kept without secrets.
 */

export const BACKUP_VERSION = 1;

export type BackupInput = {
  bots: any[];
  settings: any;
  sharedMemory: string;
  /** bot id → its conversation summary. */
  summaries: Record<string, string>;
  includeKeys?: boolean;
};

/** The document that is written to the file. */
export function backupDocument(input: BackupInput) {
  const includeKeys = input.includeKeys === true;
  const settings = { ...(input.settings || {}) };
  if (!includeKeys) settings.apiKey = "";
  return {
    version: BACKUP_VERSION,
    exportedAt: new Date().toISOString(),
    includesKeys: includeKeys,
    settings,
    sharedMemory: String(input.sharedMemory ?? ""),
    summaries: { ...(input.summaries || {}) },
    bots: (input.bots || []).map((bot) => ({
      id: bot.id,
      name: bot.name,
      avatar: bot.avatar,
      accent: bot.accent,
      personality: bot.personality,
      role: bot.role,
      memory: bot.memory,
      kind: bot.kind,
      effort: bot.effort,
      model: bot.model,
      systemPrompt: bot.systemPrompt,
      isolatedMemory: bot.isolatedMemory === true,
      connectors: bot.connectors || []
    }))
  };
}

/** Reads a backup file, and refuses one that is not a backup of a version this app knows. */
export function readBackup(body: any) {
  const doc = typeof body === "string" ? JSON.parse(body) : body;
  if (!doc || typeof doc !== "object") throw Error("That file is not a PockoBots backup");
  if (doc.version !== BACKUP_VERSION) throw Error("This backup was made by another version of the app");
  if (!Array.isArray(doc.bots)) throw Error("This backup has no bots");
  return {
    version: doc.version as number,
    settings: doc.settings && typeof doc.settings === "object" ? doc.settings : {},
    sharedMemory: typeof doc.sharedMemory === "string" ? doc.sharedMemory : "",
    summaries: doc.summaries && typeof doc.summaries === "object" ? doc.summaries as Record<string, string> : {},
    bots: doc.bots.filter((bot: any) => bot && typeof bot.id === "string"),
    includesKeys: doc.includesKeys === true
  };
}

/** What a restore tells the owner it did. */
export function restoreSummary(backup: ReturnType<typeof readBackup>) {
  const memories = backup.bots.filter((bot: any) => typeof bot.memory === "string" && bot.memory.trim()).length;
  const summaries = Object.keys(backup.summaries).length;
  return `Restored ${backup.bots.length} bots, ${memories} bot memories, ${summaries} summaries and the shared memory.`;
}
