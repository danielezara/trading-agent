import { BROKER_TIMEOUT_MS, PAPER_ENDPOINT } from "./config.ts";
import { assertPaperEndpoint } from "./endpoint.ts";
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
import type { Secrets } from "./secrets.ts";

type AlpacaOrder = {
  id: string;
  client_order_id: string;
  symbol: string;
  side: string;
  qty: string;
  status: string;
  submitted_at: string;
  filled_avg_price: string | null;
};

function mapOrder(o: AlpacaOrder): BrokerOrder {
  return {
    id: o.id,
    clientOrderId: o.client_order_id,
    symbol: o.symbol,
    side: o.side === "sell" ? "sell" : "buy",
    qty: Number(o.qty),
    status: o.status,
    submittedAt: o.submitted_at,
    filledAvgPrice: o.filled_avg_price == null ? null : Number(o.filled_avg_price),
  };
}

export class AlpacaBroker implements Broker {
  private base: string;
  private key: string;
  private secret: string;

  constructor(secrets: Secrets) {
    this.base = assertPaperEndpoint(secrets.ALPACA_BASE_URL);
    this.key = secrets.ALPACA_KEY_ID;
    this.secret = secrets.ALPACA_SECRET_KEY;
  }

  private headers(): Record<string, string> {
    return {
      "APCA-API-KEY-ID": this.key,
      "APCA-API-SECRET-KEY": this.secret,
      "Content-Type": "application/json",
    };
  }

  private async request(path: string, init: RequestInit = {}, base = this.base): Promise<Response> {
    if (base === this.base && this.base !== PAPER_ENDPOINT) {
      assertPaperEndpoint(this.base);
    }
    const ctrl = new AbortController();
    const timer = setTimeout(() => ctrl.abort(), BROKER_TIMEOUT_MS);
    try {
      const res = await fetch(`${base}${path}`, { ...init, headers: this.headers(), signal: ctrl.signal });
      return res;
    } catch (err) {
      const name = (err as { name?: string }).name;
      if (name === "AbortError") throw new NetworkError("Timeout del broker dopo 30 secondi.");
      throw new NetworkError("Il broker non risponde.");
    } finally {
      clearTimeout(timer);
    }
  }

  private async json<T>(path: string, init?: RequestInit): Promise<T> {
    const res = await this.request(path, init);
    if (!res.ok) {
      const body = await res.text();
      const err = new Error(`Broker HTTP ${res.status}`) as Error & { status?: number; body?: string };
      err.status = res.status;
      err.body = body.slice(0, 200);
      throw err;
    }
    return (await res.json()) as T;
  }

  async account(): Promise<Account> {
    const a = await this.json<{
      equity: string;
      last_equity: string;
      cash: string;
      buying_power: string;
      status: string;
    }>("/v2/account");
    return {
      equity: Number(a.equity),
      lastEquity: Number(a.last_equity),
      cash: Number(a.cash),
      buyingPower: Number(a.buying_power),
      status: a.status,
    };
  }

  async positions(): Promise<Position[]> {
    const rows = await this.json<
      Array<{
        symbol: string;
        qty: string;
        avg_entry_price: string;
        current_price: string;
        market_value: string;
        unrealized_pl: string;
      }>
    >("/v2/positions");
    return rows.map((p) => ({
      symbol: p.symbol,
      qty: Number(p.qty),
      avgEntryPrice: Number(p.avg_entry_price),
      currentPrice: Number(p.current_price),
      marketValue: Number(p.market_value),
      unrealizedPl: Number(p.unrealized_pl),
    }));
  }

  async ordersSince(hours: number): Promise<BrokerOrder[]> {
    const after = new Date(Date.now() - hours * 3600_000).toISOString();
    const rows = await this.json<AlpacaOrder[]>(
      `/v2/orders?status=all&limit=500&direction=desc&after=${encodeURIComponent(after)}`,
    );
    return rows.map(mapOrder);
  }

  async clock(): Promise<MarketClock> {
    const c = await this.json<{ is_open: boolean; timestamp: string }>("/v2/clock");
    return { isOpen: Boolean(c.is_open), timestamp: c.timestamp };
  }

  async getOrderByClientId(clientOrderId: string): Promise<BrokerOrder | null> {
    const res = await this.request(`/v2/orders:by_client_order_id?client_order_id=${encodeURIComponent(clientOrderId)}`);
    if (res.status === 404) return null;
    if (!res.ok) throw new NetworkError("Rilettura ordine non riuscita.");
    return mapOrder((await res.json()) as AlpacaOrder);
  }

  async getPrice(symbol: string): Promise<number | null> {
    try {
      const res = await this.request(
        `/v2/stocks/${encodeURIComponent(symbol)}/trades/latest`,
        {},
        "https://data.alpaca.markets",
      );
      if (!res.ok) return null;
      const body = (await res.json()) as { trade?: { p?: number } };
      const price = body.trade?.p;
      return typeof price === "number" && price > 0 ? price : null;
    } catch {
      return null;
    }
  }

  async submit(order: SubmitRequest): Promise<BrokerOrder> {
    const res = await this.request("/v2/orders", {
      method: "POST",
      body: JSON.stringify({
        symbol: order.symbol,
        qty: String(order.qty),
        side: order.side as Side,
        type: "market",
        time_in_force: "day",
        client_order_id: order.clientOrderId,
      }),
    });
    if (res.status === 422) {
      const existing = await this.getOrderByClientId(order.clientOrderId);
      if (existing) return existing;
    }
    if (!res.ok) {
      throw new Error(`Invio ordine rifiutato dal broker (${res.status}).`);
    }
    return mapOrder((await res.json()) as AlpacaOrder);
  }
}
