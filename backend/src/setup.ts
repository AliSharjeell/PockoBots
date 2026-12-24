/**
 * The first run of the app sets up what the agent needs.
 *
 * Each folder is made once. A step that fails is tried three times and then reported, so the app
 * never waits for ever on a first start.
 */
import { mkdir } from "node:fs/promises";
import { MAX_ATTEMPTS } from "./resilience.js";

export type SetupResult = { created: string[]; failed: string[]; ran: boolean };

/**
 * Makes the folders the agent works in.
 *
 * When the state file already says the setup is done, nothing is made again.
 */
export async function ensureFolders(dirs: { path: string; label: string }[], done: boolean, make = mkdir): Promise<SetupResult> {
  if (done) return { created: [], failed: [], ran: false };
  const created: string[] = [];
  const failed: string[] = [];
  for (const dir of dirs) {
    let ok = false;
    for (let attempt = 1; attempt <= MAX_ATTEMPTS && !ok; attempt++) {
      try {
        await make(dir.path, { recursive: true, mode: 0o700 });
        ok = true;
      } catch {
        if (attempt < MAX_ATTEMPTS) await new Promise((resolve) => setTimeout(resolve, 200 * attempt));
      }
    }
    if (ok) created.push(dir.label); else failed.push(dir.label);
  }
  return { created, failed, ran: true };
}

/** The line the owner sees while the setup runs. */
export function setupLine(result: SetupResult): string {
  if (!result.ran) return "";
  if (result.failed.length) return "Some folders could not be made: " + result.failed.join(", ") + ". Check the storage and start the app again.";
  if (!result.created.length) return "";
  return "Ready. Set up " + result.created.join(", ") + ".";
}
