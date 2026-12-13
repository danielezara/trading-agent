import { BrainError, type Account, type Baton, type BrainDecision, type Position } from "./types.ts";
import { parseBrainJson } from "./brain-parse.ts";
import type { Secrets } from "./secrets.ts";

export type BrainInput = {
  baton: Baton | null;
  account: Account;
  positions: Position[];
  marketOpen: boolean;
  slotName: string;
  runId: string;
};

function promptFor(input: BrainInput): string {
  return [
    "Sei il cervello di un trader paper. Rispondi solo con un JSON, senza markdown.",
    "Schema fisso: {\"orders\":[{\"symbol\":\"SPY\",\"side\":\"buy\",\"qty\":1,\"why\":\"una frase\"}],\"reasoning\":\"3-5 frasi\",\"planNext\":\"cosa controllare\"}.",
    "Tutto il testo in italiano. side è buy oppure sell. qty è un intero positivo.",
    "Non usare strumenti. Non aggiungere altri campi obbligatori.",
    `Sveglia: ${input.runId} (${input.slotName}). Mercato aperto: ${input.marketOpen ? "sì" : "no"}.`,
    `Testimone: ${input.baton ? JSON.stringify(input.baton) : "nessuno"}.`,
    `Conto: equity ${input.account.equity}, cassa ${input.account.cash}, P&L di riferimento lastEquity ${input.account.lastEquity}.`,
    `Posizioni: ${JSON.stringify(input.positions)}.`,
  ].join("\n");
}

export async function askClaude(input: BrainInput, secrets: Secrets): Promise<BrainDecision> {
  const bin = Bun.which("claude");
  if (!bin) {
    throw new BrainError("claude non è nel PATH. Il cervello reale non può partire.");
  }
  const env = { ...process.env };
  if (secrets.CLAUDE_CODE_OAUTH_TOKEN) env.CLAUDE_CODE_OAUTH_TOKEN = secrets.CLAUDE_CODE_OAUTH_TOKEN;
  const proc = Bun.spawn(
    [bin, "-p", promptFor(input), "--output-format", "text", "--disallowedTools", "Bash,Edit,Write,Read,Glob,Grep,WebFetch,WebSearch"],
    { stdout: "pipe", stderr: "pipe", env },
  );
  const [stdout, stderr, code] = await Promise.all([
    new Response(proc.stdout).text(),
    new Response(proc.stderr).text(),
    proc.exited,
  ]);
  if (code !== 0) {
    throw new BrainError(`Il cervello è uscito con codice ${code}. ${stderr.slice(0, 180)}`);
  }
  return parseBrainJson(stdout);
}
