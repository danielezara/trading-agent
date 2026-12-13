import { existsSync, readFileSync } from "node:fs";
import { readBaton } from "./baton.ts";
import { readLock } from "./lock.ts";
import { batonPath } from "./paths.ts";
import type { Broker } from "./types.ts";

export async function printStatus(broker: Broker | null, masks: string[]): Promise<void> {
  const lock = readLock();
  const baton = readBaton();
  const lines = [
    `Lock: ${lock ? `presente, sveglia ${lock.runId || "sconosciuta"}, pid ${lock.pid}` : "assente"}`,
    `Testimone: ${baton ? `${baton.sveglia} ${baton.nome} — ${baton.piano}` : existsSync(batonPath()) ? "corrotto, vale come assente" : "assente"}`,
  ];
  if (broker) {
    try {
      const account = await broker.account();
      const positions = await broker.positions();
      lines.push(`Conto: equity ${account.equity.toFixed(2)}, cassa ${account.cash.toFixed(2)}, stato ${account.status}`);
      lines.push(
        `Posizioni: ${positions.length ? positions.map((p) => `${p.symbol} ${p.qty}`).join(", ") : "nessuna"}`,
      );
    } catch {
      lines.push("Conto: non disponibile.");
    }
  } else {
    lines.push("Conto: non disponibile.");
  }
  let text = lines.join("\n");
  for (const value of masks) {
    if (value) text = text.split(value).join("***");
  }
  process.stdout.write(text + "\n");
  void readFileSync;
}
