import { existsSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { stateDir } from "./paths.ts";
import { parseBrainJson } from "./brain-parse.ts";
import type { BrainDecision } from "./types.ts";

/** Risposta fissa del cervello finto, in italiano. */
export const RISPOSTA_FINTA = {
  orders: [
    {
      symbol: "SPY",
      side: "buy",
      qty: 1,
      why: "Ingresso piccolo su SPY, dentro l'universo e sotto il limite per titolo.",
    },
  ],
  reasoning:
    "Il conto è liquido e non ci sono allarmi sul testimone. Propongo un acquisto piccolo di SPY. La quantità resta sotto il quinto del conto. Non uso leva e non apro short. Alla prossima sveglia controllo lo stop.",
  planNext: "Controllare se SPY è ancora sopra lo stop del tre per cento e se il mercato è aperto.",
};

export async function askFakeBrain(): Promise<BrainDecision> {
  const override = process.env.PAPER_FAKE_BRAIN;
  const file = override && override.trim() !== "" ? override : join(stateDir(), "fake-brain.json");
  if (existsSync(file)) {
    const raw = readFileSync(file, "utf8");
    return parseBrainJson(raw);
  }
  return parseBrainJson(JSON.stringify(RISPOSTA_FINTA));
}

export function fakeBrainRaw(): string {
  const override = process.env.PAPER_FAKE_BRAIN;
  const file = override && override.trim() !== "" ? override : join(stateDir(), "fake-brain.json");
  if (existsSync(file)) return readFileSync(file, "utf8");
  return JSON.stringify(RISPOSTA_FINTA);
}
