import { mkdtempSync, readFileSync, writeFileSync, existsSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { ROOT } from "./paths.ts";

const which = process.argv[2] ?? "1";

function envFor(dir: string, extra: Record<string, string> = {}): Record<string, string> {
  return {
    ...process.env,
    PAPER_STATE_DIR: dir,
    ...extra,
  } as Record<string, string>;
}

async function runOnce(dir: string, slot: string, extra: Record<string, string> = {}): Promise<{ code: number; out: string }> {
  const proc = Bun.spawn(["bun", "src/cli.ts", "once", "--fake", "--slot", slot], {
    cwd: ROOT,
    env: envFor(dir, extra),
    stdout: "pipe",
    stderr: "pipe",
  });
  const out = await new Response(proc.stdout).text();
  const err = await new Response(proc.stderr).text();
  const code = await proc.exited;
  return { code, out: out + err };
}

function orders(dir: string): unknown[] {
  const path = join(dir, "fake-broker.json");
  if (!existsSync(path)) return [];
  return (JSON.parse(readFileSync(path, "utf8")) as { orders: unknown[] }).orders ?? [];
}

async function demo1(): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "paper-demo1-"));
  const day = "2026-09-24T07:00:00.000Z";
  console.log("Demo 1 — giornata intera (broker finto, prezzi di prova).");
  for (const [slot, when] of [
    ["0900", "2026-09-24T07:00:00.000Z"],
    ["1540", "2026-09-24T13:40:00.000Z"],
    ["1830", "2026-09-24T16:30:00.000Z"],
    ["2140", "2026-09-24T19:40:00.000Z"],
  ] as const) {
    const res = await runOnce(dir, slot, { PAPER_NOW: when });
    console.log(`Sveglia ${slot}: codice ${res.code}`);
    console.log(res.out.trim());
  }
  console.log(`Ordini sul broker finto: ${orders(dir).length}`);
  void day;
}

async function demo2(): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "paper-demo2-"));
  console.log("Demo 2 — doppio ordine.");
  const extra = { PAPER_NOW: "2026-09-24T13:40:00.000Z" };
  await runOnce(dir, "1540", extra);
  await runOnce(dir, "1540", extra);
  const list = orders(dir) as Array<{ clientOrderId: string }>;
  console.log(`Ordini dopo due lanci della stessa sveglia: ${list.length}`);
  console.log(list.map((o) => o.clientOrderId).join(", ") || "nessuno");
}

async function demo3(): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "paper-demo3-"));
  console.log("Demo 3 — sveglia interrotta.");
  const proc = Bun.spawn(["bun", "src/cli.ts", "once", "--fake", "--slot", "1540"], {
    cwd: ROOT,
    env: envFor(dir, { PAPER_NOW: "2026-09-24T13:40:00.000Z", PAPER_PAUSE_AFTER_FIRST_ORDER: "1" }),
    stdout: "pipe",
    stderr: "pipe",
  });
  const marker = join(dir, "after-first-order");
  const start = Date.now();
  while (!existsSync(marker) && Date.now() - start < 8000) await Bun.sleep(30);
  proc.kill(9);
  await proc.exited;
  console.log(`Ordini dopo l'interruzione: ${orders(dir).length}`);
  const again = await runOnce(dir, "1540", { PAPER_NOW: "2026-09-24T13:40:00.000Z" });
  console.log(again.out.trim());
  console.log(`Ordini dopo il rilancio: ${orders(dir).length}`);
}

async function demo4(): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "paper-demo4-"));
  console.log("Demo 4 — macchina spenta.");
  await runOnce(dir, "0900", { PAPER_NOW: "2026-09-24T07:00:00.000Z" });
  const later = await runOnce(dir, "2140", { PAPER_NOW: "2026-09-24T19:40:00.000Z" });
  console.log(later.out.trim());
}

async function demo5(): Promise<void> {
  const dir = mkdtempSync(join(tmpdir(), "paper-demo5-"));
  console.log("Demo 5 — gabbia e stop.");
  writeFileSync(
    join(dir, "fake-broker.json"),
    JSON.stringify({
      cash: 90000,
      equity: 99600,
      lastEquity: 100000,
      clockOpen: true,
      prices: { SPY: 96, QQQ: 100, IWM: 100, AAPL: 100, MSFT: 100, NVDA: 100, GLD: 100, TLT: 100 },
      positions: [
        {
          symbol: "SPY",
          qty: 10,
          avgEntryPrice: 100,
          currentPrice: 96,
          marketValue: 960,
          unrealizedPl: -40,
        },
      ],
      orders: [],
    }),
  );
  writeFileSync(
    join(dir, "fake-brain.json"),
    JSON.stringify({
      orders: [
        { symbol: "TSLA", side: "buy", qty: 1, why: "Titolo fuori universo." },
        { symbol: "QQQ", side: "buy", qty: 400, why: "Quota troppo grande." },
        { symbol: "SPY", side: "buy", qty: 1, why: "Tieni e aggiungi." },
      ],
      reasoning: "Il modello chiede di tenere. La gabbia decide lo stop e i rifiuti.",
      planNext: "Controllare il portafoglio dopo lo stop.",
    }),
  );
  const res = await runOnce(dir, "1830", { PAPER_NOW: "2026-09-24T16:30:00.000Z" });
  console.log(res.out.trim());
  console.log(JSON.stringify(orders(dir), null, 2));
}

const demos: Record<string, () => Promise<void>> = {
  "1": demo1,
  "2": demo2,
  "3": demo3,
  "4": demo4,
  "5": demo5,
};

const fn = demos[which];
if (!fn) {
  console.error("Demo sconosciuta. Usa 1, 2, 3, 4 o 5.");
  process.exit(1);
}
await fn();
