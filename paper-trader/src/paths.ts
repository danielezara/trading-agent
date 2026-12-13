import { mkdirSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

export const ROOT = dirname(dirname(fileURLToPath(import.meta.url)));

export function stateDir(): string {
  return process.env.PAPER_STATE_DIR || join(ROOT, "state");
}

export function ensureState(): string {
  const dir = stateDir();
  mkdirSync(join(dir, "history"), { recursive: true });
  mkdirSync(join(dir, "logs"), { recursive: true });
  return dir;
}

export function batonPath(): string {
  return join(stateDir(), "baton.json");
}

export function lockPath(): string {
  return join(stateDir(), "run.lock");
}

export function historyDir(): string {
  return join(stateDir(), "history");
}

export function logPath(runId: string): string {
  return join(stateDir(), "logs", `run-${runId}.log`);
}

export function fakeBrokerPath(): string {
  return join(stateDir(), "fake-broker.json");
}

export function telegramLogPath(): string {
  return join(stateDir(), "telegram.jsonl");
}

export function equityPath(): string {
  return join(stateDir(), "equity.json");
}
