import { BrainError, type BrainDecision, type ProposedOrder, type Side } from "./types.ts";

export function parseBrainJson(text: string): BrainDecision {
  const trimmed = text.trim();
  const start = trimmed.indexOf("{");
  const end = trimmed.lastIndexOf("}");
  if (start < 0 || end <= start) throw new BrainError("Il cervello non ha restituito un JSON.");
  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed.slice(start, end + 1));
  } catch {
    throw new BrainError("JSON del cervello troncato o non valido.");
  }
  if (!parsed || typeof parsed !== "object") throw new BrainError("JSON del cervello non valido.");
  const obj = parsed as Record<string, unknown>;
  if (!Array.isArray(obj.orders)) throw new BrainError("Campo orders mancante.");
  if (typeof obj.reasoning !== "string" || obj.reasoning.trim() === "") {
    throw new BrainError("Campo reasoning mancante.");
  }
  if (typeof obj.planNext !== "string" || obj.planNext.trim() === "") {
    throw new BrainError("Campo planNext mancante.");
  }
  const orders: ProposedOrder[] = [];
  for (const item of obj.orders) {
    if (!item || typeof item !== "object") throw new BrainError("Ordine del cervello non valido.");
    const row = item as Record<string, unknown>;
    if (typeof row.symbol !== "string" || row.symbol.trim() === "") throw new BrainError("Campo symbol mancante.");
    if (row.side !== "buy" && row.side !== "sell") throw new BrainError("Campo side mancante o non valido.");
    if (typeof row.qty !== "number" || !Number.isFinite(row.qty)) throw new BrainError("Campo qty mancante.");
    if (typeof row.why !== "string") throw new BrainError("Campo why mancante.");
    orders.push({
      symbol: row.symbol,
      side: row.side as Side,
      qty: row.qty,
      why: row.why,
    });
  }
  return { orders, reasoning: obj.reasoning, planNext: obj.planNext };
}
