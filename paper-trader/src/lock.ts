import { closeSync, existsSync, openSync, readFileSync, renameSync, unlinkSync, writeSync } from "node:fs";
import { lockPath } from "./paths.ts";
import type { LockInfo } from "./types.ts";
import { writeAtomic } from "./atomic.ts";

function procStartMark(pid: number): string | null {
  try {
    const stat = readFileSync(`/proc/${pid}/stat`, "utf8");
    const close = stat.lastIndexOf(")");
    const rest = stat.slice(close + 2).split(" ");
    return rest[19] ?? null;
  } catch {
    return null;
  }
}

export function processAlive(info: LockInfo): boolean {
  if (!info.pid || info.pid <= 0) return false;
  const mark = procStartMark(info.pid);
  if (mark === null) return false;
  if (info.startMark && info.startMark !== mark) return false;
  return true;
}

export function readLock(): LockInfo | null {
  const path = lockPath();
  if (!existsSync(path)) return null;
  try {
    const parsed = JSON.parse(readFileSync(path, "utf8")) as LockInfo;
    if (typeof parsed.pid !== "number") return null;
    return parsed;
  } catch {
    return { pid: -1, startMark: "", runId: "", startedAt: "", orders: [] };
  }
}

function writeNewLock(info: LockInfo): boolean {
  try {
    const fd = openSync(lockPath(), "wx");
    try {
      writeSync(fd, JSON.stringify(info));
    } finally {
      closeSync(fd);
    }
    return true;
  } catch (err) {
    const code = (err as { code?: string }).code;
    if (code === "EEXIST") return false;
    throw err;
  }
}

export function currentLockInfo(runId: string): LockInfo {
  return {
    pid: process.pid,
    startMark: procStartMark(process.pid) ?? "",
    runId,
    startedAt: new Date().toISOString(),
    orders: [],
  };
}

export type AcquireResult =
  | { status: "acquired"; previous: null }
  | { status: "acquired-after-death"; previous: LockInfo }
  | { status: "busy" };

/**
 * Prende il lucchetto. Se una sveglia viva lo tiene, esce.
 * Se il lucchetto è di una sveglia morta, il passaggio di proprietà è un rename:
 * un solo processo riesce a spostare il file.
 */
export function acquireLock(runId: string): AcquireResult {
  const mine = currentLockInfo(runId);
  if (writeNewLock(mine)) return { status: "acquired", previous: null };

  let existing = readLock();
  if (!existing) {
    if (writeNewLock(mine)) return { status: "acquired", previous: null };
    existing = readLock();
    if (!existing) return { status: "busy" };
  }

  if (existing.pid > 0 && processAlive(existing)) return { status: "busy" };

  const claim = `${lockPath()}.dead.${process.pid}.${Math.random().toString(16).slice(2)}`;
  try {
    renameSync(lockPath(), claim);
  } catch {
    return { status: "busy" };
  }

  let previous = existing;
  try {
    previous = JSON.parse(readFileSync(claim, "utf8")) as LockInfo;
  } catch {
    previous = existing;
  }
  try {
    unlinkSync(claim);
  } catch {
    /* il file di reclamo può già mancare */
  }

  if (!writeNewLock(mine)) return { status: "busy" };
  return { status: "acquired-after-death", previous };
}

export function updateLockOrders(orders: string[]): void {
  const current = readLock();
  if (!current || current.pid !== process.pid) return;
  current.orders = orders;
  writeAtomic(lockPath(), JSON.stringify(current));
}

export function releaseLock(): void {
  const current = readLock();
  if (!current) return;
  if (current.pid !== process.pid) return;
  try {
    unlinkSync(lockPath());
  } catch {
    /* già tolto */
  }
}
