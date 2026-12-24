/**
 * The parts of a bot turn that survive an interruption.
 *
 * A turn writes a checkpoint when it starts and keeps the steps it has finished. If the app stops,
 * the checkpoint says what was asked, what was done, and whether the model had already answered.
 * Nothing here retries for ever: a failure is tried a fixed number of times and then reported.
 */

/** The most tries one provider or tool call gets. */
export const MAX_ATTEMPTS = 3;

/** Waits a little between two tries, and stops after the last one. */
export async function withRetries<T>(
  action: (attempt: number) => Promise<T>,
  options: { attempts?: number; waitMs?: number; onWait?: (error: unknown, attempt: number) => void } = {}
): Promise<T> {
  const attempts = Math.max(1, Math.min(options.attempts ?? MAX_ATTEMPTS, MAX_ATTEMPTS));
  const waitMs = options.waitMs ?? 400;
  let last: unknown;
  for (let attempt = 1; attempt <= attempts; attempt++) {
    try {
      return await action(attempt);
    } catch (error) {
      last = error;
      if (attempt >= attempts) break;
      options.onWait?.(error, attempt);
      await new Promise((resolve) => setTimeout(resolve, waitMs));
    }
  }
  throw last instanceof Error ? last : Error(String(last));
}

export type CheckpointStep = { tool: string; result: string; at: number };

export type Checkpoint = {
  id: string;
  botId: string;
  /** The message the owner sent. */
  text: string;
  /** The steps that already ran, in order. */
  steps: CheckpointStep[];
  /** The answer, when the model had already produced it. */
  answer?: string;
  status: "running" | "interrupted" | "done";
  at: number;
};

/** Adds a step to a checkpoint and keeps the newest twenty. */
export function addStep(checkpoint: Checkpoint, tool: string, result: string, now = Date.now()): Checkpoint {
  const steps = [...checkpoint.steps, { tool, result: String(result ?? "").slice(0, 2000), at: now }].slice(-20);
  return { ...checkpoint, steps, at: now };
}

/** What a resume still has to do: nothing when the answer already exists. */
export function resumePlan(checkpoint: Checkpoint): { continueTurn: boolean; doneSteps: number } {
  if (checkpoint.answer && checkpoint.answer.trim()) return { continueTurn: false, doneSteps: checkpoint.steps.length };
  return { continueTurn: true, doneSteps: checkpoint.steps.length };
}

/** The text a resumed turn is given: the owner's message and what was already done. */
export function resumePrompt(checkpoint: Checkpoint): string {
  const done = checkpoint.steps.length
    ? "\nSteps already done in this turn (do not repeat them):\n" + checkpoint.steps.map((step) => "- " + step.tool + ": " + step.result.slice(0, 500)).join("\n")
    : "";
  return checkpoint.text + done;
}

/** Every running checkpoint becomes interrupted, which is what a restored app shows. */
export function interruptAll(checkpoints: Checkpoint[], now = Date.now()): { list: Checkpoint[]; changed: number } {
  let changed = 0;
  const list = checkpoints.map((checkpoint) => {
    if (checkpoint.status !== "running") return checkpoint;
    changed++;
    return { ...checkpoint, status: "interrupted" as const, at: now };
  });
  return { list, changed };
}
