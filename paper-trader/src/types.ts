export type Side = "buy" | "sell";

export type ProposedOrder = {
  symbol: string;
  side: Side;
  qty: number;
  why: string;
};

export type BrainDecision = {
  orders: ProposedOrder[];
  reasoning: string;
  planNext: string;
};

export type Account = {
  equity: number;
  lastEquity: number;
  cash: number;
  buyingPower: number;
  status: string;
};

export type Position = {
  symbol: string;
  qty: number;
  avgEntryPrice: number;
  currentPrice: number;
  marketValue: number;
  unrealizedPl: number;
};

export type BrokerOrder = {
  id: string;
  clientOrderId: string;
  symbol: string;
  side: Side;
  qty: number;
  status: string;
  submittedAt: string;
  filledAvgPrice: number | null;
};

export type MarketClock = {
  isOpen: boolean;
  timestamp: string;
};

export type SubmitRequest = {
  symbol: string;
  side: Side;
  qty: number;
  clientOrderId: string;
};

export type RejectedOrder = {
  symbol: string;
  side: string;
  qty: number;
  reason: string;
};

export type SentOrder = {
  symbol: string;
  side: string;
  qty: number;
  clientOrderId: string;
  esito: string;
};

export type Baton = {
  sveglia: string;
  data: string;
  ora: string;
  nome: string;
  scrittoIl: string;
  piano: string;
  motivazione: string;
  ordini: SentOrder[];
  rifiutati: RejectedOrder[];
  saltate: string[];
  equity: number | null;
  nota: string;
};

export type LockInfo = {
  pid: number;
  startMark: string;
  runId: string;
  startedAt: string;
  orders: string[];
};

export interface Broker {
  account(): Promise<Account>;
  positions(): Promise<Position[]>;
  ordersSince(hours: number): Promise<BrokerOrder[]>;
  clock(): Promise<MarketClock>;
  getOrderByClientId(clientOrderId: string): Promise<BrokerOrder | null>;
  getPrice(symbol: string): Promise<number | null>;
  submit(order: SubmitRequest): Promise<BrokerOrder>;
}

export class NetworkError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "NetworkError";
  }
}

export class BrainError extends Error {
  constructor(message: string) {
    super(message);
    this.name = "BrainError";
  }
}
