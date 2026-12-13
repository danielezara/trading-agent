import { existsSync, readFileSync, writeFileSync } from "node:fs";
import { applyCage } from "./cage.ts";
import { askClaude } from "./brain.ts";
import { askFakeBrain } from "./fake-brain.ts";
import { readBaton, writeBaton } from "./baton.ts";
import { acquireLock, releaseLock, updateLockOrders } from "./lock.ts";
import { logLine } from "./logger.ts";
import { batonPath, equityPath, stateDir } from "./paths.ts";
import { reconcileOrders, reconcileText } from "./reconcile.ts";
import { sendTelegram, type TelegramMode } from "./telegram.ts";
import { isWeekendDate, missedSlots, nextSlotAfter, orderId, runId, slotMeta } from "./time.ts";
import { writeAtomic } from "./atomic.ts";
import {
  BrainError,
  NetworkError,
  type Baton,
  type BrainDecision,
  type Broker,
  type RejectedOrder,
  type SentOrder,
} from "./types.ts";
import type { Secrets } from "./secrets.ts";

export type WakeOptions = {
  fake: boolean;
  date: string;
  hhmm: string;
  broker: Broker;
  secrets: Secrets;
  masks: string[];
};

function twoLines(text: string): string {
  const parts = text.split(/(?<=[.!?])\s+/).filter(Boolean);
  return parts.slice(0, 2).join(" ") || text.slice(0, 240);
}

function appendEquity(equity: number): void {
  let rows: Array<{ t: string; equity: number }> = [];
  try {
    rows = JSON.parse(readFileSync(equityPath(), "utf8")) as Array<{ t: string; equity: number }>;
  } catch {
    rows = [];
  }
  rows.push({ t: new Date().toISOString(), equity });
  writeAtomic(equityPath(), JSON.stringify(rows, null, 2) + "\n");
}

async function pauseAfterFirst(): Promise<void> {
  if (process.env.PAPER_PAUSE_AFTER_FIRST_ORDER !== "1") return;
  writeFileSync(`${stateDir()}/after-first-order`, "1");
  await Bun.sleep(60_000);
}

export async function runWake(opts: WakeOptions): Promise<number> {
  const id = runId(opts.date, opts.hhmm);
  const meta = slotMeta(opts.hhmm);
  const tg: TelegramMode = { fake: opts.fake, secrets: opts.secrets, masks: opts.masks };

  const lock = acquireLock(id);
  if (lock.status === "busy") {
    logLine(id, "Lucchetto occupato da una sveglia ancora viva. Questa esecuzione si ferma.");
    return 3;
  }

  const sent: SentOrder[] = [];
  const rejected: RejectedOrder[] = [];
  const alarms: string[] = [];
  let decision: BrainDecision | null = null;
  let equity: number | null = null;
  let dayPl: number | null = null;
  let note = "Sveglia completata.";

  try {
    await sendTelegram(tg, id, `Sveglia partita: ${meta.name} delle ${meta.label}.`);

    if (lock.status === "acquired-after-death") {
      const rows = await reconcileOrders(opts.broker, lock.previous);
      const text = `⚠ Sveglia precedente interrotta (${lock.previous.runId || "id sconosciuto"}). Riconciliazione: ${reconcileText(rows)}`;
      alarms.push(text);
      logLine(id, text);
      await sendTelegram(tg, id, text);
    }

    const baton = readBaton();
    if (!baton && existsSync(batonPath())) {
      logLine(id, "Testimone corrotto: vale come nessun testimone. La sveglia va avanti col broker.");
    }

    let missed: string[] = [];
    if (baton) {
      const skipped = missedSlots(baton.sveglia, opts.date, opts.hhmm);
      if (skipped.length > 0) {
        missed = skipped.map((s) => `${s.date} ${s.hhmm}`);
        const labels = skipped.map((s) => s.hhmm.replace(/^(\d{2})(\d{2})$/, "$1:$2")).join(", ");
        const text = `⚠ Sveglie saltate: ${labels}. Non le recupero.`;
        alarms.push(text);
        logLine(id, text);
        await sendTelegram(tg, id, text);
      }
    }

    let account;
    let positions;
    let clock;
    try {
      account = await opts.broker.account();
      positions = await opts.broker.positions();
      await opts.broker.ordersSince(48);
      clock = await opts.broker.clock();
    } catch (err) {
      const text = `⚠ Errore del broker: ${err instanceof Error ? err.message : "lettura fallita"}.`;
      alarms.push(text);
      logLine(id, text);
      await sendTelegram(tg, id, text);
      note = "Sveglia fermata per errore del broker. Nessun ordine nuovo.";
      const failBaton: Baton = {
        sveglia: id,
        data: opts.date,
        ora: meta.label,
        nome: meta.name,
        scrittoIl: new Date().toISOString(),
        piano: baton?.piano ?? "Nessun piano: il broker non ha risposto.",
        motivazione: note,
        ordini: [],
        rifiutati: [],
        saltate: missed,
        equity: null,
        nota: note,
      };
      writeBaton(failBaton);
      await sendTelegram(tg, id, `Fine sveglia. ${note}`);
      return 1;
    }

    equity = account.equity;
    dayPl = account.equity - account.lastEquity;

    try {
      decision = opts.fake
        ? await askFakeBrain()
        : await askClaude(
            {
              baton,
              account,
              positions,
              marketOpen: clock.isOpen,
              slotName: meta.name,
              runId: id,
            },
            opts.secrets,
          );
    } catch (err) {
      const why = err instanceof BrainError || err instanceof Error ? err.message : "risposta non valida";
      const text = `⚠ Errore del cervello: ${why}`;
      alarms.push(text);
      logLine(id, text);
      await sendTelegram(tg, id, text);
      decision = {
        orders: [],
        reasoning: "Il cervello non ha dato una decisione valida. Non eseguo proposte del modello.",
        planNext: baton?.piano ?? "Ricontrollare conto e posizioni alla prossima sveglia.",
      };
      note = "Decisione del modello scartata.";
    }

    const negative = decision.orders.filter((o) => !(o.qty > 0) || !Number.isInteger(o.qty));
    const usable = decision.orders.filter((o) => o.qty > 0 && Number.isInteger(o.qty));
    for (const bad of negative) {
      const reason = "quantità non valida";
      rejected.push({ symbol: bad.symbol, side: bad.side, qty: bad.qty, reason });
      logLine(id, `Rifiutato ${bad.symbol} ${bad.side} ${bad.qty}: ${reason}`);
    }

    const prices: Record<string, number | null> = {};
    for (const order of usable) {
      const symbol = order.symbol.toUpperCase();
      if (prices[symbol] === undefined) prices[symbol] = await opts.broker.getPrice(symbol);
    }
    for (const pos of positions) {
      if (prices[pos.symbol] === undefined) prices[pos.symbol] = pos.currentPrice;
    }

    const weekendQuiet = isWeekendDate(opts.date) && opts.hhmm !== "0900";
    const caged = applyCage(usable, {
      briefing: opts.hhmm === "0900" || weekendQuiet,
      marketOpen: clock.isOpen,
      account: { ...account },
      positions: positions.map((p) => ({ ...p })),
      prices,
    });
    rejected.push(...caged.rejected);
    for (const row of caged.rejected) {
      logLine(id, `Rifiutato ${row.symbol} ${row.side} ${row.qty}: ${row.reason}`);
    }

    const placedIds: string[] = [];
    let firstSent = false;
    for (const order of caged.accepted) {
      const clientOrderId = orderId(opts.date, opts.hhmm, order.symbol, order.side);
      let marketOpen = false;
      try {
        const again = await opts.broker.clock();
        marketOpen = again.isOpen;
      } catch (err) {
        const text = `⚠ Errore del broker: controllo mercato fallito prima dell'invio.`;
        alarms.push(text);
        logLine(id, text);
        await sendTelegram(tg, id, text);
        rejected.push({ symbol: order.symbol, side: order.side, qty: order.qty, reason: "controllo mercato fallito" });
        continue;
      }
      if (!marketOpen || opts.hhmm === "0900" || weekendQuiet) {
        const reason = opts.hhmm === "0900" || weekendQuiet ? "nessun ordine nel briefing" : "mercato chiuso";
        rejected.push({ symbol: order.symbol, side: order.side, qty: order.qty, reason });
        logLine(id, `Rifiutato ${order.symbol} ${order.side} ${order.qty}: ${reason}`);
        continue;
      }

      let already = null;
      try {
        already = await opts.broker.getOrderByClientId(clientOrderId);
      } catch {
        already = null;
      }
      if (already) {
        logLine(id, `Ordine ${clientOrderId} già presente sul broker: non lo rimando.`);
        sent.push({
          symbol: order.symbol,
          side: order.side,
          qty: order.qty,
          clientOrderId,
          esito: "già presente, non rimandato",
        });
        continue;
      }

      placedIds.push(clientOrderId);
      updateLockOrders(placedIds);

      try {
        const result = await opts.broker.submit({
          symbol: order.symbol,
          side: order.side,
          qty: order.qty,
          clientOrderId,
        });
        sent.push({
          symbol: order.symbol,
          side: order.side,
          qty: order.qty,
          clientOrderId,
          esito: result.status || "inviato",
        });
        logLine(id, `Inviato ${clientOrderId} ${order.symbol} ${order.side} ${order.qty}`);
      } catch (err) {
        const duplicate = Boolean((err as { duplicate?: boolean }).duplicate);
        if (duplicate) {
          logLine(id, `Ordine ${clientOrderId} rifiutato come doppione: non lo rimando.`);
          sent.push({
            symbol: order.symbol,
            side: order.side,
            qty: order.qty,
            clientOrderId,
            esito: "già presente, non rimandato",
          });
        } else if (err instanceof NetworkError || (err instanceof Error && /timeout|non risponde/i.test(err.message))) {
          let esito = "esito sconosciuto";
          try {
            const found = await opts.broker.getOrderByClientId(clientOrderId);
            esito = found ? "arrivato" : "non partito";
          } catch {
            esito = "esito sconosciuto";
          }
          logLine(id, `Dopo errore di rete, ordine ${clientOrderId}: ${esito}`);
          if (esito === "arrivato") {
            sent.push({
              symbol: order.symbol,
              side: order.side,
              qty: order.qty,
              clientOrderId,
              esito: "arrivato dopo errore di rete",
            });
          } else if (esito === "non partito") {
            rejected.push({
              symbol: order.symbol,
              side: order.side,
              qty: order.qty,
              reason: "non partito dopo errore di rete",
            });
          } else {
            const text = `⚠ Esito sconosciuto per l'ordine ${clientOrderId}. Non lo rimando.`;
            alarms.push(text);
            logLine(id, text);
            await sendTelegram(tg, id, text);
            sent.push({
              symbol: order.symbol,
              side: order.side,
              qty: order.qty,
              clientOrderId,
              esito: "esito sconosciuto",
            });
          }
        } else {
          const text = `⚠ Errore del broker durante l'invio di ${clientOrderId}.`;
          alarms.push(text);
          logLine(id, text);
          await sendTelegram(tg, id, text);
          rejected.push({
            symbol: order.symbol,
            side: order.side,
            qty: order.qty,
            reason: "errore del broker",
          });
        }
      }

      if (!firstSent) {
        firstSent = true;
        await pauseAfterFirst();
      }
    }

    const next = nextSlotAfter(opts.date, opts.hhmm);
    const nextMeta = slotMeta(next.hhmm);
    const batonOut: Baton = {
      sveglia: id,
      data: opts.date,
      ora: meta.label,
      nome: meta.name,
      scrittoIl: new Date().toISOString(),
      piano: decision.planNext,
      motivazione: decision.reasoning,
      ordini: sent,
      rifiutati: rejected,
      saltate: missed,
      equity,
      nota: note,
    };
    writeBaton(batonOut);
    if (equity != null) appendEquity(equity);

    const sentText = sent.length
      ? sent.map((s) => `${s.clientOrderId} ${s.esito}`).join("; ")
      : "nessuno";
    const rejText = rejected.length
      ? rejected.map((r) => `${r.symbol} ${r.side}: ${r.reason}`).join("; ")
      : "nessuno";
    const end = [
      "Fine sveglia.",
      `Ordini inviati: ${sentText}.`,
      `Ordini rifiutati: ${rejText}.`,
      `Motivazione: ${twoLines(decision.reasoning)}`,
      `Conto: ${equity?.toFixed(2) ?? "n.d."}. P&L del giorno: ${dayPl?.toFixed(2) ?? "n.d."}.`,
      `Prossima sveglia: ${next.date} ${nextMeta.label} ${nextMeta.name}.`,
    ].join("\n");
    await sendTelegram(tg, id, end);
    logLine(id, "Sveglia finita.");
    return 0;
  } finally {
    releaseLock();
  }
}
