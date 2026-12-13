import { existsSync, mkdirSync, readFileSync, copyFileSync } from "node:fs";
import { join } from "node:path";
import { writeAtomic } from "./atomic.ts";
import { batonPath, historyDir } from "./paths.ts";
import type { Baton } from "./types.ts";

function isBaton(value: unknown): value is Baton {
  if (!value || typeof value !== "object") return false;
  const b = value as Record<string, unknown>;
  return typeof b.sveglia === "string" && typeof b.piano === "string" && typeof b.data === "string";
}

/** Testimone corrotto o assente vale come nessun testimone. */
export function readBaton(): Baton | null {
  const path = batonPath();
  if (!existsSync(path)) return null;
  try {
    const raw = readFileSync(path, "utf8");
    const parsed = JSON.parse(raw) as unknown;
    if (!isBaton(parsed)) return null;
    return parsed;
  } catch {
    return null;
  }
}

export function writeBaton(baton: Baton): void {
  const path = batonPath();
  const body = JSON.stringify(baton, null, 2) + "\n";
  writeAtomic(path, body);
  mkdirSync(historyDir(), { recursive: true });
  const stamp = baton.scrittoIl.replace(/[:.]/g, "-");
  const copy = join(historyDir(), `${baton.sveglia}-${stamp}.json`);
  copyFileSync(path, copy);
}
