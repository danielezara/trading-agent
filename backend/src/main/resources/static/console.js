async function refreshWhitelist() {
  const grid = document.getElementById("crypto-grid");
  const asof = document.getElementById("whitelist-asof");
  const select = document.getElementById("instrument-select");
  try {
    const response = await fetch("/api/v1/whitelist", { cache: "no-store" });
    if (!response.ok) {
      throw new Error("whitelist failed");
    }
    const cards = await response.json();
    asof.textContent = "Aggiornamento indipendente · " + new Date().toLocaleString("it-IT");
    grid.innerHTML = cards.length
      ? cards.map(renderCard).join("")
      : `<p class="muted">Whitelist vuota. Aggiungi uno strumento dalla categoria sopra.</p>`;
    if (select) {
      const previous = select.value;
      const tradable = cards.filter((card) => card.instrument_id);
      select.innerHTML = `<option value="" disabled ${previous ? "" : "selected"}>Scegli un ticker</option>` +
        tradable.map((card) => {
          const label = `${card.ticker} · ${card.symbol || card.ticker} #${card.instrument_id}`;
          const selected = previous === String(card.instrument_id) ? " selected" : "";
          return `<option value="${card.instrument_id}"${selected}>${label}</option>`;
        }).join("");
    }
  } catch (error) {
    asof.textContent = "Aggiornamento non riuscito";
  }
}

function renderCard(card) {
  const title = card.symbol && card.instrument_id
    ? `${card.symbol} #${card.instrument_id}`
    : (card.reason || "non disponibile");
  const asset = card.asset_class ? `<span class="pill">${escapeHtml(card.asset_class)}</span>` : "";
  const chart = card.candles && card.candles.length
    ? renderChart(card.candles)
    : `<p class="muted">${escapeHtml(card.reason || "Candele non disponibili")}</p>`;
  const price = card.price || "non disponibile";
  const stale = card.stale ? " · ultimo disponibile" : "";
  const removeId = card.instrument_id || card.ticker;
  return `<article class="card">
    <header class="row-between card-head">
      <div>
        <p class="symbol">${escapeHtml(card.ticker)} ${asset}</p>
        <p class="order">${escapeHtml(title)}</p>
      </div>
      <button type="button" class="danger ghost" data-remove-id="${escapeHtml(removeId)}" onclick="removeFromWatchlist(this.dataset.removeId)">Rimuovi</button>
    </header>
    ${chart}
    <p>Prezzo ${escapeHtml(price)}${stale}</p>
  </article>`;
}

const FALLBACK_TYPES = [
  { id: 10, name: "Crypto" },
  { id: 6, name: "ETF" },
  { id: 5, name: "Stocks" },
  { id: 4, name: "Indices" },
  { id: 2, name: "Commodity" },
  { id: 1, name: "Forex" },
];

function fillTypeOptions(types, selectedId) {
  const select = document.getElementById("instrument-type");
  if (!select) return;
  const preferred = ["Crypto", "ETF", "Stocks", "Indices", "Commodity", "Forex"];
  const sorted = [...types].sort((a, b) => {
    const ai = preferred.findIndex((p) => a.name?.toLowerCase().includes(p.toLowerCase()));
    const bi = preferred.findIndex((p) => b.name?.toLowerCase().includes(p.toLowerCase()));
    return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi);
  });
  const current = selectedId || select.value || "10";
  select.innerHTML = sorted.map((t) => {
    const selected = String(t.id) === String(current) ? " selected" : "";
    return `<option value="${t.id}"${selected}>${escapeHtml(t.name)}</option>`;
  }).join("");
}

async function loadInstrumentTypes() {
  fillTypeOptions(FALLBACK_TYPES, "10");
  try {
    const response = await fetch("/api/v1/instrument-types", { cache: "no-store" });
    if (!response.ok) return;
    const types = await response.json();
    if (Array.isArray(types) && types.length) {
      fillTypeOptions(types, "10");
    }
  } catch (_) {
    // keep fallback types
  }
}

async function loadCatalogInstruments() {
  const typeSelect = document.getElementById("instrument-type");
  const queryInput = document.getElementById("instrument-query");
  const catalog = document.getElementById("catalog-select");
  if (!catalog) return;
  const typeId = typeSelect?.value || "";
  const q = queryInput?.value?.trim() || "";
  const params = new URLSearchParams();
  if (q.length >= 2) {
    params.set("q", q);
    if (typeId) params.set("typeId", typeId);
  } else if (typeId === "10") {
    // Full non-crypto dumps burn eToro rate limits; only auto-browse Crypto.
    params.set("typeId", typeId);
  } else {
    catalog.innerHTML = `<option value="" disabled selected>Digita un ticker (es. SPY, NVDA)</option>`;
    return;
  }
  catalog.innerHTML = `<option value="" disabled selected>Caricamento…</option>`;
  try {
    const response = await fetch(`/api/v1/instruments?${params}`, { cache: "no-store" });
    if (!response.ok) {
      throw new Error(response.status === 429 ? "429" : "instruments failed");
    }
    const rows = await response.json();
    if (!rows.length) {
      catalog.innerHTML = `<option value="" disabled selected>${q ? "Nessun risultato" : "Digita un ticker per cercare"}</option>`;
      return;
    }
    catalog.innerHTML = `<option value="" disabled selected>Scegli strumento</option>` +
      rows.map((row) => {
        const ticker = tickerFromCatalog(row);
        const label = `${row.symbol || row.name} · ${row.asset_class || ""} #${row.instrument_id}`;
        const payload = encodeURIComponent(JSON.stringify({
          instrument_id: String(row.instrument_id),
          ticker,
          symbol: row.symbol || null,
          asset_class: row.asset_class || "Other",
          name: row.name || null,
        }));
        return `<option value="${payload}">${escapeHtml(label)}</option>`;
      }).join("");
  } catch (error) {
    const msg = error?.message?.includes("429")
      ? "Rate limit eToro · digita un ticker e riprova"
      : "Ricerca non disponibile · riprova tra poco";
    catalog.innerHTML = `<option value="" disabled selected>${msg}</option>`;
  }
}

async function addToWatchlist(event) {
  event.preventDefault();
  const result = document.getElementById("watchlist-result");
  const catalog = document.getElementById("catalog-select");
  const raw = catalog?.value;
  if (!raw || !result) return;
  result.hidden = false;
  let body;
  try {
    body = JSON.parse(decodeURIComponent(raw));
  } catch (_) {
    result.textContent = "Selezione non valida";
    return;
  }
  result.textContent = "Aggiunta…";
  try {
    const response = await fetch("/api/v1/watchlist", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({
        instrument_id: body.instrument_id,
        ticker: body.ticker,
        symbol: body.symbol,
        asset_class: body.asset_class,
        name: body.name,
      }),
    });
    const text = await response.text();
    if (!response.ok) {
      result.textContent = text || "Aggiunta non riuscita";
      return;
    }
    result.textContent = `OK · aggiunto ${body.ticker || body.instrument_id}`;
    await async function refreshEvents() {
  const container = document.getElementById("events-live");
  const asof = document.getElementById("events-asof");
  const daySelect = document.getElementById("events-day");
  const filterSelect = document.getElementById("events-type-filter");
  if (!container) return;
  const selectedDay = daySelect?.value || "";
  const url = selectedDay
    ? `/api/v1/demo/events?date=${encodeURIComponent(selectedDay)}&limit=100`
    : "/api/v1/demo/events?limit=100";
  try {
    const response = await fetch(url, { cache: "no-store" });
    if (!response.ok) throw new Error("events failed");
    const body = await response.json();
    if (daySelect && Array.isArray(body.days)) {
      const current = selectedDay || body.date || "";
      daySelect.innerHTML = body.days.map((d) => {
        const sel = d === current ? " selected" : "";
        return `<option value="${escapeHtml(d)}"${sel}>${escapeHtml(d)}</option>`;
      }).join("");
    }
    const prefix = filterSelect?.value || "";
    const events = (body.events || []).filter((e) => !prefix || String(e.type || "").startsWith(prefix));
    if (!events.length) {
      container.innerHTML = `<p class="muted">Nessun evento per il filtro selezionato.</p>`;
    } else {
      const rows = events.map((e) => {
        const time = e.at ? new Date(e.at).toLocaleTimeString("it-IT") : "—";
        const inst = e.instrument_label || e.instrument_id || "—";
        return `<tr>
          <td>${escapeHtml(time)}</td>
          <td><code>${escapeHtml(e.type)}</code></td>
          <td>${escapeHtml(inst)}</td>
          <td>${escapeHtml(e.summary)}</td>
        </tr>`;
      }).join("");
      container.innerHTML = `<table>
        <thead><tr><th>Ora</th><th>Tipo</th><th>Strumento</th><th>Dettaglio</th></tr></thead>
        <tbody>${rows}</tbody>
      </table>`;
    }
    if (asof) asof.textContent = `Aggiornato · ${new Date().toLocaleTimeString("it-IT")}`;
  } catch (_) {
    if (asof) asof.textContent = "Nastro non disponibile";
  }
}

document.getElementById("events-day")?.addEventListener("change", refreshEvents);
document.getElementById("events-type-filter")?.addEventListener("change", refreshEvents);

refreshWhitelist();
  } catch (error) {
    result.textContent = "Aggiunta non riuscita";
  }
}

function tickerFromCatalog(row) {
  const symbol = String(row.symbol || "").toUpperCase();
  for (const quote of ["USDT", "USDC", "EUR", "USD", "GBP"]) {
    if (symbol.endsWith(quote) && symbol.length > quote.length && !symbol.includes(".")) {
      return symbol.slice(0, -quote.length).replace(/[^A-Z0-9.]/g, "").slice(0, 16);
    }
  }
  // Keep exchange suffixes (IB01.L) and class shares (BRK.B).
  const cleaned = (symbol || String(row.name || "").toUpperCase())
    .replace(/[^A-Z0-9.]/g, "")
    .slice(0, 16);
  return cleaned || String(row.instrument_id);
}

async function removeFromWatchlist(id) {
  const result = document.getElementById("watchlist-result");
  if (!id) return;
  if (result) {
    result.hidden = false;
    result.textContent = "Rimozione…";
  }
  try {
    const response = await fetch(`/api/v1/watchlist/${encodeURIComponent(id)}`, { method: "DELETE" });
    if (!response.ok) {
      if (result) result.textContent = "Rimozione non riuscita";
      return;
    }
    if (result) result.textContent = "OK · rimosso dalla whitelist";
    await async function refreshEvents() {
  const container = document.getElementById("events-live");
  const asof = document.getElementById("events-asof");
  const daySelect = document.getElementById("events-day");
  const filterSelect = document.getElementById("events-type-filter");
  if (!container) return;
  const selectedDay = daySelect?.value || "";
  const url = selectedDay
    ? `/api/v1/demo/events?date=${encodeURIComponent(selectedDay)}&limit=100`
    : "/api/v1/demo/events?limit=100";
  try {
    const response = await fetch(url, { cache: "no-store" });
    if (!response.ok) throw new Error("events failed");
    const body = await response.json();
    if (daySelect && Array.isArray(body.days)) {
      const current = selectedDay || body.date || "";
      daySelect.innerHTML = body.days.map((d) => {
        const sel = d === current ? " selected" : "";
        return `<option value="${escapeHtml(d)}"${sel}>${escapeHtml(d)}</option>`;
      }).join("");
    }
    const prefix = filterSelect?.value || "";
    const events = (body.events || []).filter((e) => !prefix || String(e.type || "").startsWith(prefix));
    if (!events.length) {
      container.innerHTML = `<p class="muted">Nessun evento per il filtro selezionato.</p>`;
    } else {
      const rows = events.map((e) => {
        const time = e.at ? new Date(e.at).toLocaleTimeString("it-IT") : "—";
        const inst = e.instrument_label || e.instrument_id || "—";
        return `<tr>
          <td>${escapeHtml(time)}</td>
          <td><code>${escapeHtml(e.type)}</code></td>
          <td>${escapeHtml(inst)}</td>
          <td>${escapeHtml(e.summary)}</td>
        </tr>`;
      }).join("");
      container.innerHTML = `<table>
        <thead><tr><th>Ora</th><th>Tipo</th><th>Strumento</th><th>Dettaglio</th></tr></thead>
        <tbody>${rows}</tbody>
      </table>`;
    }
    if (asof) asof.textContent = `Aggiornato · ${new Date().toLocaleTimeString("it-IT")}`;
  } catch (_) {
    if (asof) asof.textContent = "Nastro non disponibile";
  }
}

document.getElementById("events-day")?.addEventListener("change", refreshEvents);
document.getElementById("events-type-filter")?.addEventListener("change", refreshEvents);

refreshWhitelist();
  } catch (error) {
    if (result) result.textContent = "Rimozione non riuscita";
  }
}

function formatCloseLabel(value) {
  const n = Number(value);
  if (!Number.isFinite(n)) return String(value ?? "");
  const abs = Math.abs(n);
  if (abs >= 1000) return n.toFixed(0);
  if (abs >= 1) return n.toFixed(2);
  if (abs >= 0.01) return n.toFixed(4);
  return n.toFixed(6).replace(/0+$/, "").replace(/\.$/, "");
}

function entryLookback() {
  const raw = Number(document.getElementById("mon-entry")?.textContent);
  return Number.isFinite(raw) && raw >= 1 ? Math.floor(raw) : 4;
}

function renderChart(candles) {
  const width = 280;
  const labelH = 16;
  const chartH = 92;
  const height = labelH + chartH;
  const high = Math.max(...candles.map((c) => c.high));
  const low = Math.min(...candles.map((c) => c.low));
  const span = high - low || 1;
  const slot = width / candles.length;
  const y = (price) => labelH + ((high - price) / span) * (chartH - 8) + 4;
  const xAt = (index) => index * slot + slot / 2;
  const lastClosed = (() => {
    for (let i = candles.length - 1; i >= 0; i -= 1) {
      if (!candles[i].forming) return i;
    }
    return -1;
  })();
  const lookback = entryLookback();
  let guide = "";
  if (lastClosed >= 1) {
    const from = Math.max(0, lastClosed - lookback);
    const prior = candles.slice(from, lastClosed);
    if (prior.length) {
      const ceiling = Math.max(...prior.map((c) => Number(c.high)));
      if (Number.isFinite(ceiling)) {
        const yy = y(ceiling);
        const broken = Number(candles[lastClosed].close) > ceiling;
        guide = `<line class="breakout-guide${broken ? " broken" : ""}" x1="${xAt(from)}" x2="${xAt(lastClosed)}" y1="${yy}" y2="${yy}" />`;
      }
    }
  }
  const bars = candles.map((candle, index) => {
    const x = xAt(index);
    const up = candle.close >= candle.open;
    const top = y(Math.max(candle.open, candle.close));
    const bottom = y(Math.min(candle.open, candle.close));
    const body = Math.max(1, bottom - top);
    const cls = `${up ? "up" : "down"}${candle.forming ? " forming" : ""}`;
    const closeText = formatCloseLabel(candle.close) + (candle.forming ? "*" : "");
    const labelY = Math.max(10, y(candle.high) - 4);
    return `<g class="${cls}">
      <text class="close-label" x="${x}" y="${labelY}" text-anchor="middle">${escapeHtml(closeText)}</text>
      <line x1="${x}" x2="${x}" y1="${y(candle.high)}" y2="${y(candle.low)}"></line>
      <rect x="${x - Math.max(1, slot * 0.28)}" y="${top}" width="${Math.max(2, slot * 0.56)}" height="${body}"></rect>
    </g>`;
  }).join("");
  return `<svg class="chart" viewBox="0 0 ${width} ${height}" role="img" aria-label="Candele">${guide}${bars}</svg>`;
}

function renderPositions(positions) {
  if (!positions || !positions.length) {
    return `<p>Nessuna posizione del bot.</p>`;
  }
  const rows = positions.map((p) => {
    const close = p.position_id
      ? `<button type="button" class="danger" data-position-id="${p.position_id}" onclick="closePosition(this.dataset.positionId)">Chiudi</button>`
      : "";
    return `<tr>
      <td>${escapeHtml(p.name)}</td>
      <td>${escapeHtml(p.position_id || "—")}</td>
      <td>${escapeHtml(p.instrument_id)}</td>
      <td>${escapeHtml(p.quantity || "—")}</td>
      <td>${escapeHtml(p.amount)}</td>
      <td>${escapeHtml(p.pnl || "—")}</td>
      <td>${close}</td>
    </tr>`;
  }).join("");
  return `<table>
    <thead><tr><th>Nome</th><th>Position</th><th>Instrument</th><th>Qty</th><th>Valore</th><th>Rendimento</th><th></th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function renderHoldings(positions) {
  if (!positions || !positions.length) {
    return `<p class="muted">Nessuna posizione aperta. Il rendimento aggregato e delle chiuse resta sopra.</p>`;
  }
  const rows = positions.map((p) => `<tr>
    <td>${escapeHtml(p.name)}</td>
    <td>${escapeHtml(p.amount)}</td>
    <td>${escapeHtml(p.pnl)}</td>
  </tr>`).join("");
  return `<table>
    <thead><tr><th>Nome</th><th>Ammontare</th><th>Rendimento</th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function escapeHtml(value) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
}

function portfolioFingerprint(body) {
  if (!body || !Array.isArray(body.positions)) {
    return "";
  }
  return [
    body.portfolio_return || "",
    body.realized_return || "",
    body.unrealized_return || "",
    ...body.positions.map((p) => `${p.position_id || ""}:${p.instrument_id}:${p.amount}:${p.pnl}`).sort(),
  ].join("|");
}

function applyBotPortfolio(body) {
  const positionsNode = document.getElementById("positions-live");
  const holdingsNode = document.getElementById("holdings-live");
  const asof = document.getElementById("positions-asof");
  const pnlAsof = document.getElementById("bot-pnl-asof");
  const assigned = document.getElementById("bot-assigned");
  const value = document.getElementById("bot-value");
  const ret = document.getElementById("bot-return");
  const realized = document.getElementById("bot-realized");
  const unrealized = document.getElementById("bot-unrealized");
  if (positionsNode) positionsNode.innerHTML = renderPositions(body.positions);
  if (holdingsNode) holdingsNode.innerHTML = renderHoldings(body.positions);
  if (assigned) assigned.textContent = body.assigned_budget || "—";
  if (value) value.textContent = body.bot_value || "0 USD";
  if (ret) ret.textContent = body.portfolio_return || "0 USD (0%)";
  if (realized) realized.textContent = body.realized_return || "0 USD (0%)";
  if (unrealized) unrealized.textContent = body.unrealized_return || "0 USD (0%)";
  const stamp = new Date().toLocaleString("it-IT");
  const openCount = body.positions?.length || 0;
  if (asof) {
    asof.textContent = body.error
      ? `Aggiornamento posizioni · ${stamp} · ${body.error} (ultimo noto)`
      : `Aggiornamento posizioni · ${stamp} · ${openCount} aperte`;
  }
  if (pnlAsof) {
    pnlAsof.textContent = body.error
      ? `PnL · ${stamp} · ${body.error}`
      : `Aggregato + aperte aggiornati · ${stamp} · ogni 5s`;
  }
}

async function refreshBotPortfolio(options = {}) {
  const asof = document.getElementById("positions-asof");
  const fresh = options.fresh ? "?fresh=true" : "";
  try {
    const response = await fetch(`/api/v1/demo/bot-portfolio${fresh}`, { cache: "no-store" });
    if (!response.ok) {
      throw new Error("bot portfolio failed");
    }
    const body = await response.json();
    const hasRows = Array.isArray(body.positions) && body.positions.length > 0;
    if (body.error && !hasRows && !body.connected) {
      if (asof) {
        asof.textContent = `Aggiornamento posizioni · ${body.error} · mantengo vista precedente`;
      }
      return body;
    }
    applyBotPortfolio(body);
    return body;
  } catch (error) {
    if (asof) asof.textContent = "Aggiornamento posizioni non riuscito · mantengo vista precedente";
    return null;
  }
}

async function waitForPortfolioChange(previousFingerprint, attempts = 16) {
  for (let i = 0; i < attempts; i += 1) {
    await new Promise((resolve) => setTimeout(resolve, 1200));
    const body = await refreshBotPortfolio({ fresh: true });
    if (!body) {
      continue;
    }
    if (portfolioFingerprint(body) !== previousFingerprint) {
      return body;
    }
  }
  return refreshBotPortfolio({ fresh: true });
}

function sourceLabel(source) {
  if (source === "bot") return "Bot";
  if (source === "manuale") return "Manuale";
  return "Sconosciuto";
}

function sourceClass(source) {
  if (source === "bot") return "source source-bot";
  if (source === "manuale") return "source source-manuale";
  return "source source-sconosciuto";
}

function pnlClass(pnl) {
  const text = String(pnl || "");
  if (text.startsWith("-")) return "pnl-neg";
  if (/^\d|^[+]/.test(text.trim())) return "pnl-pos";
  return "";
}

function formatOpsTime(value) {
  if (!value) return "—";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return escapeHtml(value);
  return date.toLocaleString("it-IT");
}

function opsOutcome(op) {
  if (!op) return "—";
  if (op.status === "NON_IN_PORTAFOGLIO" || op.reason === "NON_IN_PORTAFOGLIO") {
    return "NON_IN_PORTAFOGLIO";
  }
  if (op.reason === "POI_CHIUSA") return "ACCEPTED · poi chiusa";
  if (op.reason === "ADOTTATA") return "ACCEPTED · adottata dal broker";
  if (op.reason && op.status !== "NON_IN_PORTAFOGLIO") return `${op.status} · ${op.reason}`;
  return op.status || "—";
}

let opsCache = [];

function uniqueSorted(values) {
  return [...new Set(values.filter(Boolean))].sort((a, b) => String(a).localeCompare(String(b), "it"));
}

function fillOpsFilter(selectId, values, allLabel) {
  const select = document.getElementById(selectId);
  if (!select) return;
  const previous = select.value;
  select.innerHTML = `<option value="">${allLabel}</option>` +
    values.map((value) => `<option value="${escapeHtml(value)}">${escapeHtml(value)}</option>`).join("");
  if (previous && values.includes(previous)) {
    select.value = previous;
  }
}

function syncOpsFilters(operations) {
  fillOpsFilter("ops-filter-tipo", uniqueSorted(operations.map((op) => op.action)), "Tutti");
  fillOpsFilter(
    "ops-filter-origine",
    uniqueSorted(operations.map((op) => sourceLabel(op.source))),
    "Tutte",
  );
  fillOpsFilter("ops-filter-strumento", uniqueSorted(operations.map((op) => op.name)), "Tutti");
  fillOpsFilter("ops-filter-esito", uniqueSorted(operations.map((op) => opsOutcome(op))), "Tutti");
}

function filteredOperations(operations = opsCache) {
  const tipo = document.getElementById("ops-filter-tipo")?.value || "";
  const origine = document.getElementById("ops-filter-origine")?.value || "";
  const strumento = document.getElementById("ops-filter-strumento")?.value || "";
  const esito = document.getElementById("ops-filter-esito")?.value || "";
  return operations.filter((op) => {
    if (tipo && op.action !== tipo) return false;
    if (origine && sourceLabel(op.source) !== origine) return false;
    if (strumento && op.name !== strumento) return false;
    if (esito && opsOutcome(op) !== esito) return false;
    return true;
  });
}

function renderOperations(operations) {
  if (!operations || !operations.length) {
    return `<p class="muted">Nessuna operazione con i filtri selezionati.</p>`;
  }
  const rows = operations.map((op) => `<tr>
    <td>${formatOpsTime(op.at)}</td>
    <td>${escapeHtml(op.action)}</td>
    <td><span class="${sourceClass(op.source)}">${sourceLabel(op.source)}</span></td>
    <td>${escapeHtml(op.name)}</td>
    <td>${escapeHtml(op.amount)}</td>
    <td class="${pnlClass(op.pnl)}">${escapeHtml(op.pnl)}</td>
    <td class="${op.status === "NON_IN_PORTAFOGLIO" ? "pnl-neg" : ""}">${escapeHtml(opsOutcome(op))}</td>
    <td>${escapeHtml(op.order_id || op.position_id || "—")}</td>
  </tr>`).join("");
  return `<table>
    <thead><tr>
      <th>Quando</th><th>Tipo</th><th>Origine</th><th>Strumento</th>
      <th>Importo</th><th>P&amp;L</th><th>Esito</th><th>Order/Pos</th>
    </tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function paintOperations() {
  const node = document.getElementById("ops-live");
  const asof = document.getElementById("ops-asof");
  const filtered = filteredOperations();
  if (node) node.innerHTML = renderOperations(filtered);
  if (asof && opsCache.length) {
    asof.textContent =
      `Aggiornamento operazioni · ${new Date().toLocaleString("it-IT")} · ${filtered.length}/${opsCache.length}`;
  }
}

function csvCell(value) {
  const text = String(value ?? "");
  if (/[",\n\r]/.test(text)) {
    return `"${text.replaceAll('"', '""')}"`;
  }
  return text;
}

function exportOperationsExcel() {
  const rows = filteredOperations();
  const header = ["Quando", "Tipo", "Origine", "Strumento", "Importo", "P&L", "Esito", "Order/Pos"];
  const lines = [header.map(csvCell).join(";")];
  rows.forEach((op) => {
    lines.push([
      formatOpsTime(op.at).replace(/<[^>]+>/g, ""),
      op.action,
      sourceLabel(op.source),
      op.name,
      op.amount,
      op.pnl,
      opsOutcome(op),
      op.order_id || op.position_id || "—",
    ].map(csvCell).join(";"));
  });
  const bom = "\uFEFF";
  const blob = new Blob([bom + lines.join("\r\n")], { type: "text/csv;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const stamp = new Date().toISOString().slice(0, 19).replaceAll(":", "");
  const link = document.createElement("a");
  link.href = url;
  link.download = `operazioni-bot-${stamp}.csv`;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

async function refreshOperations() {
  const asof = document.getElementById("ops-asof");
  try {
    const response = await fetch("/api/v1/demo/operations", { cache: "no-store" });
    if (!response.ok) {
      throw new Error("operations failed");
    }
    const body = await response.json();
    opsCache = Array.isArray(body.operations) ? body.operations : [];
    syncOpsFilters(opsCache);
    paintOperations();
    return body;
  } catch (error) {
    if (asof) asof.textContent = "Aggiornamento operazioni non riuscito";
    return null;
  }
}

async function closePosition(positionId) {
  const result = document.getElementById("trade-result");
  result.hidden = false;
  result.textContent = "Chiusura in corso…";
  const before = portfolioFingerprint(await refreshBotPortfolio());
  const response = await fetch(`/api/v1/demo/orders/close/${encodeURIComponent(positionId)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
  });
  const body = await response.json();
  result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""} · aggiornamento…`;
  await waitForPortfolioChange(before);
  await refreshOperations();
  result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""}`;
}

document.getElementById("settings-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const result = document.getElementById("settings-result");
  result.hidden = false;
  result.textContent = "Salvataggio…";
  const response = await fetch("/api/v1/demo/settings", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({
      timeframe: form.timeframe.value,
      candle_count: Number(form.candleCount.value),
      budget_amount: form.budgetAmount.value.trim(),
      budget_currency: form.budgetCurrency.value.trim().toUpperCase(),
    }),
  });
  if (!response.ok) {
    result.textContent = "Salvataggio non riuscito";
    return;
  }
  const body = await response.json();
  const summary = body.summary ||
    `${body.timeframe_label} · ${body.candle_count} candele · ${body.budget_amount} ${body.budget_currency}`;
  result.textContent = `OK · ${summary}`;
  const monTf = document.getElementById("mon-timeframe");
  const monBar = document.getElementById("mon-bar");
  const monCount = document.getElementById("mon-count");
  const monBudget = document.getElementById("mon-budget");
  const monEntry = document.getElementById("mon-entry");
  const monExit = document.getElementById("mon-exit");
  const monSummary = document.getElementById("settings-summary");
  if (monTf) monTf.textContent = `${body.timeframe_label} (${body.timeframe})`;
  if (monBar) monBar.textContent = String(body.bar_seconds);
  if (monCount) monCount.textContent = String(body.candle_count);
  if (monBudget) monBudget.textContent = `${body.budget_amount} ${body.budget_currency}`;
  if (monEntry) monEntry.textContent = String(body.entry_lookback);
  if (monExit) monExit.textContent = String(body.exit_lookback);
  if (monSummary) monSummary.textContent = summary;
  console.log("console_settings", body);
  setTimeout(() => { window.location.href = "/?t=" + Date.now(); }, 500);
});

document.getElementById("open-form").addEventListener("submit", async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const instrument = form.elements.namedItem("instrumentId");
  const amount = form.elements.namedItem("amount");
  const payload = {
    instrument_id: String(instrument && "value" in instrument ? instrument.value : "").trim(),
    amount: String(amount && "value" in amount ? amount.value : "").trim(),
    leverage: 1,
  };
  const result = document.getElementById("trade-result");
  result.hidden = false;
  result.textContent = "Invio ordine…";
  const before = portfolioFingerprint(await refreshBotPortfolio());
  const response = await fetch("/api/v1/demo/orders/open", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  const body = await response.json();
  result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""} · aggiornamento…`;
  await waitForPortfolioChange(before);
  await refreshOperations();
  result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""}`;
});

["ops-filter-tipo", "ops-filter-origine", "ops-filter-strumento", "ops-filter-esito"]
  .forEach((id) => {
    document.getElementById(id)?.addEventListener("change", paintOperations);
  });
document.getElementById("ops-export")?.addEventListener("click", exportOperationsExcel);

const STATUS_HELP = {
  all: `
    <p><strong>Bot attivo?</strong> È la risposta sì/no più importante. <em>Sì</em> = può aprire e chiudere da solo. <em>No</em> = è fermo (STOP o stop di perdita).</p>
    <p><strong>Badge (BOT ATTIVO / FERMO)</strong> Riepilogo immediato: in ascolto, sta aprendo, sta chiudendo, oppure fermo.</p>
    <p><strong>Cosa sta facendo ora</strong> Frase in italiano sul motivo dell’ultimo ciclo (perché aspetta, apre o chiude).</p>
    <p><strong>Posizioni del bot</strong> Solo ciò che ha aperto lui. Non include posizioni manuali sul conto demo.</p>
    <p><strong>Limiti operativi</strong> Quante posizioni può tenere, quanto investe per ingresso, tetto massimo.</p>
    <p><strong>Stop di perdita</strong> Se il rendimento aggregato (EUR) scende sotto la soglia, il bot si ferma da solo.</p>
    <p><strong>Connessione demo</strong> Collegamento a eToro Demo, chiavi API e cassa del conto.</p>
    <p><strong>Alert Telegram</strong> Se configurato in .env, ricevi messaggi su aperture/chiusure/reject.</p>
    <p><strong>Emergenza</strong> STOP ferma tutto; Riprendi riattiva; soglia = perdita massima tollerata; paper = prova la strategia senza ordini reali.</p>
  `,
  summary: `<p><strong>Cosa sta facendo ora</strong></p><p>Spiega l’ultimo ragionamento del bot: aspetta un breakout, non apre perché c’è già una posizione, sta comprando, sta vendendo, oppure è bloccato.</p>`,
  owned: `<p><strong>Posizioni del bot</strong></p><p>Elenco titoli aperti <em>dal bot</em>. Se qui è vuoto, il portafoglio bot non ha posizioni anche se sul conto demo ce ne sono altre (manuali o vecchie).</p>`,
  room: `<p><strong>Limiti operativi</strong></p><p>Regole di rischio: numero massimo di posizioni, importo tipico di un ingresso, tetto di soldi investibili e quanto è già usato.</p>`,
  stop: `<p><strong>Stop di perdita</strong></p><p>Assicurazione: se il PnL aggregato (chiuse + aperte, in EUR) scende sotto la soglia (es. -50), il bot si ferma automaticamente. Impostala sotto e premi «Salva soglia».</p>`,
  conn: `<p><strong>Connessione demo</strong></p><p><em>ok</em> = parla con eToro Demo. Chiavi = API key presenti. Cassa = saldo del conto demo (non è il budget del bot).</p>`,
  alerts: `<p><strong>Alert Telegram</strong></p><p>Per attivarli metti in <code>.env</code> le variabili <code>TELEGRAM_BOT_TOKEN</code> e <code>TELEGRAM_CHAT_ID</code>, poi riavvia. Altrimenti resta «non configurati».</p>`,
  emergency: `<p><strong>Emergenza</strong></p><p><em>STOP bot</em> blocca aperture e chiusure. <em>Riprendi bot</em> toglie il blocco. <em>Soglia perdita</em> ferma il bot se perdi troppo. <em>Prova strategia (paper)</em> simula i segnali breakout sulle candele senza inviare ordini.</p>`,
};

function openStatusHelp(topic = "all") {
  const dialog = document.getElementById("status-help-dialog");
  const title = document.getElementById("status-help-title");
  const body = document.getElementById("status-help-body");
  if (!dialog || !body) return;
  const titles = {
    all: "Guida: Cosa fa il bot",
    summary: "Cosa sta facendo ora",
    owned: "Posizioni del bot",
    room: "Limiti operativi",
    stop: "Stop di perdita",
    conn: "Connessione demo",
    alerts: "Alert Telegram",
    emergency: "Emergenza",
  };
  if (title) title.textContent = titles[topic] || titles.all;
  body.innerHTML = STATUS_HELP[topic] || STATUS_HELP.all;
  if (typeof dialog.showModal === "function") dialog.showModal();
}

function renderPendingProposals(proposals) {
  const container = document.getElementById("proposals-live");
  if (!container) return;
  if (!proposals || !proposals.length) {
    container.innerHTML = `<p class="muted">Nessuna proposta in attesa.</p>`;
    return;
  }
  const rows = proposals.map((p) => {
    const exp = p.expires_at ? new Date(p.expires_at).toLocaleTimeString("it-IT") : "—";
    const amt = p.amount_usd ? `${p.amount_usd} USD` : "chiusura";
    return `<tr>
      <td><code>#${escapeHtml(p.id)}</code></td>
      <td>${escapeHtml(p.action)}</td>
      <td>${escapeHtml(p.instrument_label)} (#${escapeHtml(p.instrument_id)})</td>
      <td>${escapeHtml(amt)}</td>
      <td>${escapeHtml(p.manager_decision)} (${escapeHtml(p.manager_confidence)}) · ${escapeHtml(p.manager_reason || "")}</td>
      <td>${escapeHtml(exp)}</td>
      <td class="row" style="gap:0.4rem">
        <button type="button" onclick="actOnProposal('${escapeHtml(p.id)}', 'approve')">✅ Procedi</button>
        <button type="button" class="danger" onclick="actOnProposal('${escapeHtml(p.id)}', 'reject')">❌ Lascia stare</button>
      </td>
    </tr>`;
  }).join("");
  container.innerHTML = `<table>
    <thead><tr><th>ID</th><th>Azione</th><th>Strumento</th><th>Importo</th><th>Parere AI</th><th>Scade</th><th></th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

async function actOnProposal(id, action) {
  const resEl = document.getElementById("proposals-result");
  if (resEl) {
    resEl.hidden = false;
    resEl.textContent = action === "approve" ? "Invio ordine Demo…" : "Rifiuto proposta…";
  }
  try {
    const response = await fetch(`/api/v1/demo/proposals/${encodeURIComponent(id)}/${action}`, { method: "POST" });
    const body = await response.json();
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = body.message || "Operazione completata.";
    }
    refreshBotStatus();
    refreshBotPortfolio({ fresh: true });
    refreshOperations();
  } catch (_) {
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = "Errore nella richiesta.";
    }
  }
}

async function refreshBotStatus() {
  const asof = document.getElementById("bot-status-asof");
  try {
    const response = await fetch("/api/v1/demo/bot-status", { cache: "no-store" });
    if (!response.ok) throw new Error("status failed");
    const body = await response.json();
    const set = (id, value) => {
      const node = document.getElementById(id);
      if (node) node.textContent = value;
    };
    const active = !!body.active;
    const flag = document.getElementById("bot-active-flag");
    if (flag) {
      flag.textContent = active ? "SÌ" : "NO";
      flag.className = active ? "active-yes" : "active-no";
    }
    const mode = document.getElementById("bot-mode");
    if (mode) {
      mode.textContent = body.headline || (active ? "BOT ATTIVO · in ascolto" : "BOT FERMO");
      mode.className = "status-banner " + (
        !active ? "stopped"
          : body.last_action === "Aprire" ? "opening"
            : body.last_action === "Chiudere" ? "closing"
              : "listening"
      );
    }
    set("bot-active-label", body.active_label || (active ? "Sì: il bot può aprire e chiudere da solo" : "No: il bot è fermo"));
    set("bot-summary", body.summary || body.why_no_trade || "—");
    set("bot-owned", body.owned_label || "—");
    set("bot-room", body.room_label || "—");
    set("bot-stop-label", body.stop_label || "—");
    set("ctl-alerts", body.alerts_configured ? "ok" : "non configurati");
    set("ai-status-badge", body.ai_configured ? `attivo · ${body.ai_model}` : "disattivato (imposta GEMINI_API_KEY)");
    set("ai-verdict", `${body.last_ai_decision || "—"} (${body.last_ai_confidence || "—"}) · ${body.last_ai_reason || "—"}`);
    set("ai-brief", body.morning_brief_summary || "—");
    set("ai-sources", (body.morning_brief_sources || []).length ? body.morning_brief_sources.join(" | ") : "—");
    set("ai-diary-count", `${body.diary_notes_count || 0} appunti salvati`);
    set("approval-mode-badge", body.approval_mode === "TELEGRAM" ? "conferma Telegram attiva (10 min)" : "automatico (Telegram non attivo)");
    renderPendingProposals(body.pending_proposals || []);
    if (asof) asof.textContent = `Aggiornato · ${new Date().toLocaleString("it-IT")}`;
  } catch (error) {
    if (asof) asof.textContent = "Stato non disponibile";
  }
}

function showControlsResult(text) {
  const node = document.getElementById("controls-result");
  if (!node) return;
  node.hidden = false;
  node.textContent = text;
}

document.getElementById("status-help-open")?.addEventListener("click", () => openStatusHelp("all"));
document.querySelectorAll(".help-inline[data-help]").forEach((btn) => {
  btn.addEventListener("click", () => openStatusHelp(btn.getAttribute("data-help") || "all"));
});

document.getElementById("kill-engage")?.addEventListener("click", async () => {
  const response = await fetch("/api/v1/demo/kill-switch", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ armed: true }),
  });
  const body = await response.json();
  showControlsResult(`Kill switch: ${body.armed ? "inserito" : "disinserito"}`);
  refreshBotStatus();
});

document.getElementById("kill-reset")?.addEventListener("click", async () => {
  const response = await fetch("/api/v1/demo/kill-switch", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ armed: false }),
  });
  const body = await response.json();
  showControlsResult(`Kill switch: ${body.armed ? "inserito" : "disinserito"}`);
  refreshBotStatus();
});

document.getElementById("stop-save")?.addEventListener("click", async () => {
  const value = document.getElementById("stop-threshold")?.value?.trim() || "0";
  const response = await fetch("/api/v1/demo/portfolio-stop", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ threshold_amount: value }),
  });
  const body = await response.json();
  showControlsResult(`Stop portafoglio: ${body.threshold} · attivo=${body.active}`);
  refreshBotStatus();
});

document.getElementById("paper-run")?.addEventListener("click", async () => {
  const out = document.getElementById("paper-report");
  showControlsResult("Calcolo paper report…");
  const response = await fetch("/api/v1/demo/paper-report", { cache: "no-store" });
  const body = await response.json();
  if (out) {
    out.hidden = false;
    const lines = (body.trades || []).slice(0, 40).map(
      (t) => `${t.action} ${t.instrument_id} · ${t.reason} · bar ${t.bar_index}`,
    );
    out.textContent = [
      `instruments=${body.instruments} entries=${body.entries} exits=${body.exits} holds=${body.holds}`,
      body.note || "",
      ...lines,
    ].join("\n");
  }
  showControlsResult(`Paper: ${body.entries || 0} entry / ${body.exits || 0} exit`);
});

document.getElementById("ai-refresh-brief")?.addEventListener("click", async () => {
  const resEl = document.getElementById("ai-action-result");
  if (resEl) {
    resEl.hidden = false;
    resEl.textContent = "Aggiornamento notizie con Gemini Analista…";
  }
  const response = await fetch("/api/v1/demo/ai/brief", { method: "POST" });
  const body = await response.json();
  if (resEl) {
    resEl.hidden = false;
    resEl.textContent = `Analista (${body.provider}): ${body.summary}`;
  }
  refreshBotStatus();
});

document.getElementById("ai-diary-add")?.addEventListener("click", async () => {
  const ticker = document.getElementById("ai-diary-ticker")?.value?.trim() || "GENERALE";
  const lessonInput = document.getElementById("ai-diary-lesson");
  const lesson = lessonInput?.value?.trim() || "";
  const resEl = document.getElementById("ai-action-result");
  if (!lesson) {
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = "Inserisci il testo dell'appunto.";
    }
    return;
  }
  const response = await fetch("/api/v1/demo/ai/diary", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ ticker, lesson }),
  });
  if (response.ok) {
    if (lessonInput) lessonInput.value = "";
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = `Appunto salvato per ${ticker}.`;
    }
    refreshBotStatus();
  }
});

document.getElementById("watchlist-picker")?.addEventListener("submit", addToWatchlist);
document.getElementById("instrument-type")?.addEventListener("change", () => {
  loadCatalogInstruments();
});
let catalogSearchTimer = null;
document.getElementById("instrument-query")?.addEventListener("input", () => {
  clearTimeout(catalogSearchTimer);
  catalogSearchTimer = setTimeout(loadCatalogInstruments, 400);
});

loadInstrumentTypes();
// Search-first: avoid dumping huge ETF/Stocks catalogs on every page load.
const catalogHint = document.getElementById("catalog-select");
if (catalogHint) {
  catalogHint.innerHTML = `<option value="" disabled selected>Digita un ticker per cercare</option>`;
}
async function refreshEvents() {
  const container = document.getElementById("events-live");
  const asof = document.getElementById("events-asof");
  const daySelect = document.getElementById("events-day");
  const filterSelect = document.getElementById("events-type-filter");
  if (!container) return;
  const selectedDay = daySelect?.value || "";
  const url = selectedDay
    ? `/api/v1/demo/events?date=${encodeURIComponent(selectedDay)}&limit=100`
    : "/api/v1/demo/events?limit=100";
  try {
    const response = await fetch(url, { cache: "no-store" });
    if (!response.ok) throw new Error("events failed");
    const body = await response.json();
    if (daySelect && Array.isArray(body.days)) {
      const current = selectedDay || body.date || "";
      daySelect.innerHTML = body.days.map((d) => {
        const sel = d === current ? " selected" : "";
        return `<option value="${escapeHtml(d)}"${sel}>${escapeHtml(d)}</option>`;
      }).join("");
    }
    const prefix = filterSelect?.value || "";
    const events = (body.events || []).filter((e) => !prefix || String(e.type || "").startsWith(prefix));
    if (!events.length) {
      container.innerHTML = `<p class="muted">Nessun evento per il filtro selezionato.</p>`;
    } else {
      const rows = events.map((e) => {
        const time = e.at ? new Date(e.at).toLocaleTimeString("it-IT") : "—";
        const inst = e.instrument_label || e.instrument_id || "—";
        return `<tr>
          <td>${escapeHtml(time)}</td>
          <td><code>${escapeHtml(e.type)}</code></td>
          <td>${escapeHtml(inst)}</td>
          <td>${escapeHtml(e.summary)}</td>
        </tr>`;
      }).join("");
      container.innerHTML = `<table>
        <thead><tr><th>Ora</th><th>Tipo</th><th>Strumento</th><th>Dettaglio</th></tr></thead>
        <tbody>${rows}</tbody>
      </table>`;
    }
    if (asof) asof.textContent = `Aggiornato · ${new Date().toLocaleTimeString("it-IT")}`;
  } catch (_) {
    if (asof) asof.textContent = "Nastro non disponibile";
  }
}

document.getElementById("events-day")?.addEventListener("change", refreshEvents);
document.getElementById("events-type-filter")?.addEventListener("change", refreshEvents);

refreshWhitelist();
refreshBotPortfolio({ fresh: true });
refreshOperations();
refreshBotStatus();
refreshEvents();
setInterval(refreshWhitelist, 8000);
setInterval(() => refreshBotPortfolio({ fresh: true }), 5000);
setInterval(refreshOperations, 8000);
setInterval(refreshBotStatus, 5000);
setInterval(refreshEvents, 8000);
