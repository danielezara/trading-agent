import { existsSync, readFileSync } from "node:fs";
import { writeAtomic } from "./atomic.ts";
import { fakeBrokerPath } from "./paths.ts";
import {
  NetworkError,
  type Account,
  type Broker,
  type BrokerOrder,
  type MarketClock,
  type Position,
  type Side,
  type SubmitRequest,
} from "./types.ts";

/** Prezzi di prova del broker finto. Non sono quotazioni di mercato. */
export const PREZZI_FINTI: Record<string, number> = {
  SPY: 100,
  QQQ: 100,
  IWM: 100,
  AAPL: 100,
  MSFT: 100,
  NVDA: 100,
  GLD: 100,
  TLT: 100,
};

export type FakeState = {
  cash: number;
  equity: number;
  lastEquity: number;
  positions: Position[];
  orders: BrokerOrder[];
  clockOpen: boolean;
  prices: Record<string, number>;
  timeoutMode?: "arrived" | "missing" | "unknown" | "";
  delaySubmitMs?: number;
  closeAfterChecks?: number;
  clockChecks?: number;
};

export function defaultFakeState(): FakeState {
  return {
    cash: 100_000,
    equity: 100_000,
    lastEquity: 100_000,
    positions: [],
    orders: [],
    clockOpen: true,
    prices: { ...PREZZI_FINTI },
    timeoutMode: "",
    delaySubmitMs: 0,
    clockChecks: 0,
  };
}

export function loadFakeState(): FakeState {
  const path = fakeBrokerPath();
  if (!existsSync(path)) {
    const fresh = defaultFakeState();
    saveFakeState(fresh);
    return fresh;
  }
  const parsed = JSON.parse(readFileSync(path, "utf8")) as FakeState;
  return { ...defaultFakeState(), ...parsed, prices: { ...PREZZI_FINTI, ...(parsed.prices ?? {}) } };
}

export function saveFakeState(state: FakeState): void {
  writeAtomic(fakeBrokerPath(), JSON.stringify(state, null, 2) + "\n");
}

function markEquity(state: FakeState): void {
  let value = state.cash;
  for (const p of state.positions) {
    const price = state.prices[p.symbol] ?? p.currentPrice;
    p.currentPrice = price;
    p.marketValue = price * p.qty;
    p.unrealizedPl = (price - p.avgEntryPrice) * p.qty;
    value += p.marketValue;
  }
  state.equity = value;
}

export class FakeBroker implements Broker {
  async account(): Promise<Account> {
    const state = loadFakeState();
    markEquity(state);
    saveFakeState(state);
    return {
      equity: state.equity,
      lastEquity: state.lastEquity,
      cash: state.cash,
      buyingPower: state.cash,
      status: "ACTIVE",
    };
  }

  async positions(): Promise<Position[]> {
    const state = loadFakeState();
    markEquity(state);
    saveFakeState(state);
    return state.positions.filter((p) => p.qty !== 0).map((p) => ({ ...p }));
  }

  async ordersSince(hours: number): Promise<BrokerOrder[]> {
    const state = loadFakeState();
    const cutoff = Date.now() - hours * 3600_000;
    return state.orders.filter((o) => Date.parse(o.submittedAt) >= cutoff || Number.isNaN(Date.parse(o.submittedAt)));
  }

  async clock(): Promise<MarketClock> {
    const state = loadFakeState();
    state.clockChecks = (state.clockChecks ?? 0) + 1;
    let open = state.clockOpen;
    if (state.closeAfterChecks != null && state.clockChecks > state.closeAfterChecks) open = false;
    saveFakeState(state);
    return { isOpen: open, timestamp: new Date().toISOString() };
  }

  async getOrderByClientId(clientOrderId: string): Promise<BrokerOrder | null> {
    const state = loadFakeState();
    if (state.timeoutMode === "unknown") {
      throw new NetworkError("Rilettura ordine non riuscita.");
    }
    return state.orders.find((o) => o.clientOrderId === clientOrderId) ?? null;
  }

  async getPrice(symbol: string): Promise<number | null> {
    const state = loadFakeState();
    const price = state.prices[symbol.toUpperCase()];
    return typeof price === "number" ? price : null;
  }

  async submit(order: SubmitRequest): Promise<BrokerOrder> {
    const state = loadFakeState();
    const delay = state.delaySubmitMs ?? 0;
    const mode = state.timeoutMode ?? "";

    const existing = state.orders.find((o) => o.clientOrderId === order.clientOrderId);
    if (existing) {
      const err = new Error("client_order_id già presente") as Error & { duplicate?: boolean };
      err.duplicate = true;
      throw err;
    }

    const place = () => {
      const price = state.prices[order.symbol] ?? 0;
      const filled: BrokerOrder = {
        id: `fake-${state.orders.length + 1}`,
        clientOrderId: order.clientOrderId,
        symbol: order.symbol,
        side: order.side,
        qty: order.qty,
        status: "filled",
        submittedAt: new Date().toISOString(),
        filledAvgPrice: price,
      };
      if (order.side === "buy") {
        state.cash -= price * order.qty;
        const pos = state.positions.find((p) => p.symbol === order.symbol);
        if (pos) {
          const total = pos.avgEntryPrice * pos.qty + price * order.qty;
          pos.qty += order.qty;
          pos.avgEntryPrice = total / pos.qty;
        } else {
          state.positions.push({
            symbol: order.symbol,
            qty: order.qty,
            avgEntryPrice: price,
            currentPrice: price,
            marketValue: price * order.qty,
            unrealizedPl: 0,
          });
        }
      } else {
        const pos = state.positions.find((p) => p.symbol === order.symbol);
        if (pos) {
          pos.qty -= order.qty;
          state.cash += price * order.qty;
          if (pos.qty <= 0) state.positions = state.positions.filter((p) => p.symbol !== order.symbol);
        }
      }
      state.orders.push(filled);
      markEquity(state);
      saveFakeState(state);
      return filled;
    };

    if (mode === "arrived") {
      place();
      if (delay > 0) await Bun.sleep(delay);
      throw new NetworkError("Timeout del broker durante l'invio.");
    }
    if (mode === "missing" || mode === "unknown") {
      if (delay > 0) await Bun.sleep(delay);
      throw new NetworkError("Timeout del broker durante l'invio.");
    }
    if (delay > 0) await Bun.sleep(delay);
    return place();
  }
}

export function sideOf(value: string): Side {
  return value === "sell" ? "sell" : "buy";
}
