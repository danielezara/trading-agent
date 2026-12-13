import { mkdtempSync, readFileSync, existsSync, writeFileSync, mkdirSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ROOT } from "../src/paths.ts";

export function tempState(): string {
  const dir = mkdtempSync(join(tmpdir(), "paper-test-"));
  mkdirSync(join(dir, "history"), { recursive: true });
  mkdirSync(join(dir, "logs"), { recursive: true });
  return dir;
}

export function brokerOrders(dir: string): Array<{ clientOrderId: string; symbol: string; side: string; qty: number }> {
  const path = join(dir, "fake-broker.json");
  if (!existsSync(path)) return [];
  const state = JSON.parse(readFileSync(path, "utf8")) as {
    orders: Array<{ clientOrderId: string; symbol: string; side: string; qty: number }>;
  };
  return state.orders ?? [];
}

export function telegramMessages(dir: string): Array<{ runId: string; text: string }> {
  const path = join(dir, "telegram.jsonl");
  if (!existsSync(path)) return [];
  return readFileSync(path, "utf8")
    .split("\n")
    .filter(Boolean)
    .map((line) => JSON.parse(line) as { runId: string; text: string });
}

export async function runOnce(
  dir: string,
  slot: string,
  extra: Record<string, string> = {},
): Promise<{ code: number; out: string }> {
  const proc = Bun.spawn(["bun", "src/cli.ts", "once", "--fake", "--slot", slot], {
    cwd: ROOT,
    env: { ...process.env, PAPER_STATE_DIR: dir, ...extra },
    stdout: "pipe",
    stderr: "pipe",
  });
  const out = await new Response(proc.stdout).text();
  const err = await new Response(proc.stderr).text();
  const code = await proc.exited;
  return { code, out: out + err };
}

export function spawnOnce(dir: string, slot: string, extra: Record<string, string> = {}) {
  return Bun.spawn(["bun", "src/cli.ts", "once", "--fake", "--slot", slot], {
    cwd: ROOT,
    env: { ...process.env, PAPER_STATE_DIR: dir, ...extra },
    stdout: "pipe",
    stderr: "pipe",
  });
}

export async function waitForFile(path: string, ms = 8000): Promise<void> {
  const start = Date.now();
  while (Date.now() - start < ms) {
    if (existsSync(path)) return;
    await Bun.sleep(30);
  }
  throw new Error(`Timeout in attesa di ${path}`);
}

export function writeJson(path: string, value: unknown): void {
  writeFileSync(path, JSON.stringify(value, null, 2));
}

export const NOW_1540 = "2026-09-24T13:40:00.000Z";
export const NOW_0900 = "2026-09-24T07:00:00.000Z";
export const NOW_1830 = "2026-09-24T16:30:00.000Z";
export const NOW_2140 = "2026-09-24T19:40:00.000Z";
export const NOW_2205 = "2026-09-24T20:05:00.000Z";
