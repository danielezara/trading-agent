import { closeSync, fsyncSync, openSync, renameSync, writeSync, mkdirSync } from "node:fs";
import { dirname } from "node:path";

/** Scrive un file in modo atomico: temporaneo, fsync, poi rename. */
export function writeAtomic(path: string, contents: string): void {
  mkdirSync(dirname(path), { recursive: true });
  const tmp = `${path}.${process.pid}.${Date.now()}.tmp`;
  const fd = openSync(tmp, "w");
  try {
    writeSync(fd, contents);
    fsyncSync(fd);
  } finally {
    closeSync(fd);
  }
  if (process.env.PAPER_PAUSE_DURING_BATON === "1" && path.endsWith("baton.json")) {
    const marker = `${dirname(path)}/baton-writing`;
    const mfd = openSync(marker, "w");
    writeSync(mfd, "1");
    closeSync(mfd);
    const until = Date.now() + 60_000;
    while (Date.now() < until) {
      Bun.sleepSync(50);
    }
  }
  renameSync(tmp, path);
}
