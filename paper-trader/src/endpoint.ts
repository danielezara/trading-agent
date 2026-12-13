import { PAPER_ENDPOINT } from "./config.ts";

export class EndpointRifiutato extends Error {
  constructor(message: string) {
    super(message);
    this.name = "EndpointRifiutato";
  }
}

function normalize(url: string): string {
  return url.trim().replace(/\/+$/, "");
}

/** Rifiuta l'avvio se l'endpoint configurato non è esattamente quello paper. */
export function assertPaperEndpoint(configured?: string | null): string {
  const fromEnv = process.env.ALPACA_BASE_URL;
  const candidate = configured && configured.trim() !== ""
    ? configured
    : fromEnv && fromEnv.trim() !== ""
      ? fromEnv
      : PAPER_ENDPOINT;
  const value = normalize(candidate);
  if (value !== PAPER_ENDPOINT) {
    throw new EndpointRifiutato(
      "Endpoint non consentito: il programma accetta solo https://paper-api.alpaca.markets e si rifiuta di partire.",
    );
  }
  return PAPER_ENDPOINT;
}

export function isLiveEndpoint(url: string): boolean {
  const value = normalize(url).toLowerCase();
  return value.includes("api.alpaca.markets") && !value.includes("paper-api.alpaca.markets");
}
