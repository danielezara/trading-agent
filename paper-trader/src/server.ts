import { existsSync, readdirSync, readFileSync } from "node:fs";
import { join } from "node:path";
import { STATUS_PORT } from "./config.ts";
import { readBaton } from "./baton.ts";
import { equityPath, historyDir, stateDir } from "./paths.ts";
import { dueSlot, nextSlotAfter, romeNow, slotMeta } from "./time.ts";
import { maskText } from "./secrets.ts";
import type { Broker } from "./types.ts";

function esc(value: string): string {
  return value
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

export async function renderStatus(broker: Broker | null, masks: string[]): Promise<string> {
  const baton = readBaton();
  let accountHtml = "<p>Conto non disponibile.</p>";
  let positionsHtml = "<p>Posizioni non disponibili.</p>";
  if (broker) {
    try {
      const account = await broker.account();
      const positions = await broker.positions();
      accountHtml = `<p>Equity ${account.equity.toFixed(2)}, cassa ${account.cash.toFixed(2)}, P&amp;L del giorno ${(account.equity - account.lastEquity).toFixed(2)}.</p>`;
      positionsHtml = positions.length
        ? `<ul>${positions.map((p) => `<li>${esc(p.symbol)} ${p.qty} a ${p.currentPrice}</li>`).join("")}</ul>`
        : "<p>Nessuna posizione.</p>";
    } catch {
      accountHtml = "<p>Conto non disponibile.</p>";
    }
  }

  let curve = "<p>Nessun punto ancora.</p>";
  try {
    const rows = JSON.parse(readFileSync(equityPath(), "utf8")) as Array<{ t: string; equity: number }>;
    curve = `<ul>${rows.map((r) => `<li>${esc(r.t)}: ${r.equity.toFixed(2)}</li>`).join("")}</ul>`;
  } catch {
    /* nessun storico equity */
  }

  const rome = romeNow();
  const due = dueSlot();
  const next = due
    ? nextSlotAfter(due.date, due.hhmm)
    : { date: rome.date, hhmm: "0900", id: `${rome.date}-0900` };
  const nextMeta = slotMeta(next.hhmm);

  let history = "<p>Nessuno storico.</p>";
  const dir = historyDir();
  if (existsSync(dir)) {
    const files = readdirSync(dir).filter((f) => f.endsWith(".json")).sort();
    if (files.length) {
      history = `<ul>${files.map((f) => `<li>${esc(f)}</li>`).join("")}</ul>`;
    }
  }

  const decision = baton
    ? `<p>${esc(baton.sveglia)} — ${esc(baton.motivazione)}</p><p>Piano: ${esc(baton.piano)}</p>`
    : "<p>Nessuna decisione.</p>";

  const html = `<!doctype html>
<html lang="it">
<head><meta charset="utf-8"><title>Stato trader paper</title></head>
<body>
<h1>Stato trader paper</h1>
<p>Pagina in sola lettura. Le chiavi non vengono mostrate.</p>
<h2>Conto</h2>
${accountHtml}
<h2>Curva</h2>
${curve}
<h2>Posizioni</h2>
${positionsHtml}
<h2>Prossime sveglie</h2>
<p>${esc(next.date)} ${esc(nextMeta.label)} ${esc(nextMeta.name)}</p>
<h2>Ultima decisione</h2>
${decision}
<h2>Storico</h2>
${history}
</body>
</html>`;
  void stateDir;
  void join;
  return maskText(html, masks);
}

export function startStatusServer(broker: Broker | null, masks: string[], port = STATUS_PORT) {
  return Bun.serve({
    hostname: "127.0.0.1",
    port,
    async fetch(req) {
      if (req.method !== "GET" && req.method !== "HEAD") {
        return new Response("Sola lettura", { status: 405 });
      }
      const html = await renderStatus(broker, masks);
      return new Response(html, { headers: { "Content-Type": "text/html; charset=utf-8" } });
    },
  });
}
