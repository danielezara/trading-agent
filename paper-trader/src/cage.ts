import { MAX_POSITIONS, MAX_WEIGHT, STOP_LOSS, UNIVERSE } from "./config.ts";
import type { Account, Position, ProposedOrder, RejectedOrder, Side } from "./types.ts";

const ALLOWED = new Set<string>(UNIVERSE);

export type CageContext = {
  briefing: boolean;
  marketOpen: boolean;
  account: Account;
  positions: Position[];
  prices: Record<string, number | null>;
};

export type CageOrder = {
  symbol: string;
  side: Side;
  qty: number;
  why: string;
  source: "modello" | "stop";
};

export type CageResult = {
  accepted: CageOrder[];
  rejected: RejectedOrder[];
};

function reject(order: { symbol: string; side: string; qty: number }, reason: string): RejectedOrder {
  return { symbol: order.symbol, side: order.side, qty: order.qty, reason };
}

function positionMap(positions: Position[]): Map<string, Position> {
  const map = new Map<string, Position>();
  for (const p of positions) map.set(p.symbol.toUpperCase(), { ...p, symbol: p.symbol.toUpperCase() });
  return map;
}

/** Stop loss a −3% dal prezzo di carico. Vale anche se il modello non lo chiede. */
export function stopLossOrders(positions: Position[]): CageOrder[] {
  const out: CageOrder[] = [];
  for (const p of positions) {
    if (!(p.avgEntryPrice > 0) || !(p.currentPrice > 0) || !(p.qty > 0)) continue;
    const change = (p.currentPrice - p.avgEntryPrice) / p.avgEntryPrice;
    if (change <= STOP_LOSS) {
      const qty = Math.floor(p.qty);
      if (qty < 1) continue;
      out.push({
        symbol: p.symbol.toUpperCase(),
        side: "sell",
        qty,
        why: `Stop loss: il titolo è a ${(change * 100).toFixed(2)}% dal prezzo di carico.`,
        source: "stop",
      });
    }
  }
  return out;
}

export function applyCage(proposed: ProposedOrder[], ctx: CageContext): CageResult {
  const rejected: RejectedOrder[] = [];
  const accepted: CageOrder[] = [];
  const held = positionMap(ctx.positions);
  const stops = stopLossOrders(ctx.positions);
  const stopped = new Set(stops.map((s) => s.symbol));

  const consider = (order: CageOrder) => {
    const symbol = order.symbol.toUpperCase();
    const side = order.side;
    const qty = order.qty;

    if (ctx.briefing) {
      rejected.push(reject({ symbol, side, qty }, "nessun ordine nel briefing"));
      return;
    }
    if (!ctx.marketOpen) {
      rejected.push(reject({ symbol, side, qty }, "mercato chiuso"));
      return;
    }
    if (!ALLOWED.has(symbol)) {
      rejected.push(reject({ symbol, side, qty }, "titolo fuori universo"));
      return;
    }
    if (side !== "buy" && side !== "sell") {
      rejected.push(reject({ symbol, side, qty }, "lato non ammesso"));
      return;
    }
    if (!Number.isInteger(qty) || qty < 1) {
      rejected.push(reject({ symbol, side, qty }, "solo azioni intere e quantità positiva"));
      return;
    }

    if (side === "sell") {
      const pos = held.get(symbol);
      const available = pos ? Math.floor(pos.qty) : 0;
      if (!pos || available < qty) {
        rejected.push(reject({ symbol, side, qty }, "niente short: quantità superiore a quella posseduta"));
        return;
      }
      pos.qty -= qty;
      if (pos.qty <= 0) held.delete(symbol);
      accepted.push({ ...order, symbol, side, qty });
      return;
    }

    if (stopped.has(symbol)) {
      rejected.push(reject({ symbol, side, qty }, "acquisto rifiutato: il titolo è in stop loss"));
      return;
    }

    const price = ctx.prices[symbol];
    if (price == null || !(price > 0)) {
      rejected.push(reject({ symbol, side, qty }, "prezzo non disponibile, ordine rifiutato"));
      return;
    }

    const existing = held.get(symbol);
    const openCount = [...held.values()].filter((p) => p.qty > 0).length;
    if (!existing && openCount >= MAX_POSITIONS) {
      rejected.push(reject({ symbol, side, qty }, "massimo 5 titoli in portafoglio"));
      return;
    }

    const cost = price * qty;
    if (cost > ctx.account.cash + 1e-9) {
      rejected.push(reject({ symbol, side, qty }, "niente leva: il costo supera la cassa"));
      return;
    }

    const currentValue = existing ? existing.qty * (existing.currentPrice || price) : 0;
    const nextValue = currentValue + cost;
    if (nextValue > ctx.account.equity * MAX_WEIGHT + 1e-6) {
      rejected.push(reject({ symbol, side, qty }, "massimo 20% del conto per titolo"));
      return;
    }

    ctx.account = { ...ctx.account, cash: ctx.account.cash - cost };
    if (existing) {
      existing.qty += qty;
      existing.currentPrice = price;
    } else {
      held.set(symbol, {
        symbol,
        qty,
        avgEntryPrice: price,
        currentPrice: price,
        marketValue: cost,
        unrealizedPl: 0,
      });
    }
    accepted.push({ ...order, symbol, side, qty });
  };

  for (const stop of stops) consider(stop);

  for (const raw of proposed) {
    const symbol = String(raw.symbol ?? "").toUpperCase();
    const side = raw.side;
    if (side === "sell" && stopped.has(symbol)) {
      rejected.push(reject({ symbol, side, qty: Number(raw.qty) }, "vendita già coperta dallo stop loss"));
      continue;
    }
    consider({
      symbol,
      side,
      qty: Number(raw.qty),
      why: String(raw.why ?? ""),
      source: "modello",
    });
  }

  return { accepted, rejected };
}
