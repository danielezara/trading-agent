import { appendFileSync, mkdirSync } from "node:fs";
import { dirname } from "node:path";
import { logPath } from "./paths.ts";
import { maskText } from "./secrets.ts";

let masks: string[] = [];

export function setLogMasks(values: string[]): void {
  masks = values;
}

export function logLine(runId: string, message: string): void {
  const safe = maskText(message, masks);
  const line = `${new Date().toISOString()} ${safe}\n`;
  const path = logPath(runId);
  mkdirSync(dirname(path), { recursive: true });
  appendFileSync(path, line);
  process.stdout.write(safe + "\n");
}
