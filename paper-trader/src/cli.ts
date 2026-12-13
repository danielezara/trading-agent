import { ensureState } from "./paths.ts";
import { assertPaperEndpoint, EndpointRifiutato } from "./endpoint.ts";
import { loadSecrets, secretValues, maskText } from "./secrets.ts";
import { setLogMasks } from "./logger.ts";
import { AlpacaBroker } from "./alpaca.ts";
import { FakeBroker } from "./fake-broker.ts";
import { runWake } from "./wake.ts";
import { mostRecentSlot, normalizeSlot, dueSlot, runId, romeNow, nowDate } from "./time.ts";
import { readBaton } from "./baton.ts";
import { printStatus } from "./status.ts";
import { startStatusServer } from "./server.ts";
import { readLock } from "./lock.ts";
import { reconcileOrders, reconcileText } from "./reconcile.ts";
import type { Broker } from "./types.ts";

type Args = {
  cmd: string;
  fake: boolean;
  force: boolean;
  slot: string | null;
};

function parseArgs(argv: string[]): Args {
  const cmd = argv[0] ?? "status";
  let fake = false;
  let force = false;
  let slot: string | null = null;
  for (let i = 1; i < argv.length; i++) {
    const a = argv[i]!;
    if (a === "--fake") fake = true;
    else if (a === "--force") force = true;
    else if (a === "--slot") slot = argv[++i] ?? null;
    else if (a.startsWith("--slot=")) slot = a.slice("--slot=".length);
  }
  return { cmd, fake, force, slot };
}

async function makeBroker(fake: boolean, secrets: Awaited<ReturnType<typeof loadSecrets>>): Promise<Broker> {
  assertPaperEndpoint(secrets.ALPACA_BASE_URL);
  if (fake) return new FakeBroker();
  if (!secrets.ALPACA_KEY_ID || !secrets.ALPACA_SECRET_KEY) {
    throw new Error("Manca secrets.ts con le chiavi Alpaca. Per provare senza chiavi usa --fake.");
  }
  return new AlpacaBroker(secrets);
}

async function once(args: Args): Promise<number> {
  const secrets = await loadSecrets();
  const masks = secretValues(secrets);
  setLogMasks(masks);
  const broker = await makeBroker(args.fake, secrets);
  let date: string;
  let hhmm: string;
  if (args.slot) {
    const normalized = normalizeSlot(args.slot);
    if (!normalized) {
      process.stderr.write("Slot non valido. Usa 09:00, 15:40, 18:30 o 21:40.\n");
      return 1;
    }
    hhmm = normalized;
    date = args.slot && process.env.PAPER_SLOT_DATE ? process.env.PAPER_SLOT_DATE : romeNow().date;
    if (!process.env.PAPER_SLOT_DATE) date = romeNow(nowDate()).date;
  } else {
    const recent = mostRecentSlot();
    date = recent.date;
    hhmm = recent.hhmm;
  }
  void args.force;
  return runWake({ fake: args.fake, date, hhmm, broker, secrets, masks });
}

async function schedule(args: Args): Promise<number> {
  const secrets = await loadSecrets();
  const masks = secretValues(secrets);
  setLogMasks(masks);
  const broker = await makeBroker(args.fake, secrets);
  try {
    startStatusServer(broker, masks);
    process.stdout.write("Pagina di stato su http://127.0.0.1:8787\n");
  } catch {
    process.stdout.write("Pagina di stato non avviata: porta 8787 occupata.\n");
  }
  process.stdout.write("Scheduler avviato. Controllo ogni 30 secondi.\n");
  for (;;) {
    const due = dueSlot();
    if (due) {
      const id = runId(due.date, due.hhmm);
      const baton = readBaton();
      const newer = !baton || id > baton.sveglia;
      if (newer) {
        await runWake({ fake: args.fake, date: due.date, hhmm: due.hhmm, broker, secrets, masks });
      }
    }
    await Bun.sleep(30_000);
  }
}

async function reconcile(args: Args): Promise<number> {
  const secrets = await loadSecrets();
  const masks = secretValues(secrets);
  const broker = await makeBroker(args.fake, secrets);
  const lock = readLock();
  if (!lock) {
    process.stdout.write("Nessun lock da riconciliare.\n");
    return 0;
  }
  const rows = await reconcileOrders(broker, lock);
  process.stdout.write(maskText(`Lock ${lock.runId}: ${reconcileText(rows)}\n`, masks));
  return 0;
}

async function main(): Promise<void> {
  ensureState();
  const args = parseArgs(process.argv.slice(2));
  try {
    if (args.cmd === "once") process.exit(await once(args));
    if (args.cmd === "schedule") process.exit(await schedule(args));
    if (args.cmd === "status") {
      const secrets = await loadSecrets();
      const masks = secretValues(secrets);
      let broker: Broker | null = null;
      try {
        broker = await makeBroker(args.fake, secrets);
      } catch (err) {
        if (err instanceof EndpointRifiutato) throw err;
        broker = null;
      }
      await printStatus(broker, masks);
      process.exit(0);
    }
    if (args.cmd === "reconcile") process.exit(await reconcile(args));
    process.stderr.write("Comando sconosciuto.\n");
    process.exit(1);
  } catch (err) {
    const message = err instanceof Error ? err.message : "Errore";
    process.stderr.write(message + "\n");
    process.exit(err instanceof EndpointRifiutato ? 2 : 1);
  }
}

await main();
