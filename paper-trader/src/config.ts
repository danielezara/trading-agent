/** Endpoint paper, scritto nel codice. Nessun altro host è ammesso. */
export const PAPER_ENDPOINT = "https://paper-api.alpaca.markets";

export const UNIVERSE = ["SPY", "QQQ", "IWM", "AAPL", "MSFT", "NVDA", "GLD", "TLT"] as const;

export const MAX_POSITIONS = 5;
export const MAX_WEIGHT = 0.2;
export const STOP_LOSS = -0.03;

export const SLOTS = [
  { hhmm: "0900", label: "09:00", name: "briefing" },
  { hhmm: "1540", label: "15:40", name: "apertura" },
  { hhmm: "1830", label: "18:30", name: "metà seduta" },
  { hhmm: "2140", label: "21:40", name: "chiusura" },
] as const;

export type SlotHhmm = (typeof SLOTS)[number]["hhmm"];

export const BROKER_TIMEOUT_MS = Number(process.env.PAPER_BROKER_TIMEOUT_MS || 30_000);

export const STATUS_PORT = 8787;
