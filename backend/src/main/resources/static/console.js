// ==================== TABS ====================
const ACTIVE_TAB_KEY = "trading_desk_active_tab";

function activateTab(tabId) {
  document.querySelectorAll(".tab-btn[data-tab]").forEach((btn) => {
    const match = btn.getAttribute("data-tab") === tabId;
    btn.classList.toggle("active", match);
    btn.setAttribute("aria-selected", match ? "true" : "false");
  });
  document.querySelectorAll(".tab-pane[data-pane]").forEach((pane) => {
    pane.classList.toggle("active", pane.getAttribute("data-pane") === tabId);
  });
  try {
    localStorage.setItem(ACTIVE_TAB_KEY, tabId);
  } catch (_) {
    // ignore storage errors
  }
}

document.querySelectorAll(".tab-btn[data-tab]").forEach((btn) => {
  btn.addEventListener("click", () => activateTab(btn.getAttribute("data-tab") || "overview"));
});

try {
  const saved = localStorage.getItem(ACTIVE_TAB_KEY);
  if (saved && document.querySelector(`.tab-pane[data-pane="${saved}"]`)) {
    activateTab(saved);
  }
} catch (_) {
  // default tab
}

// ==================== UTILITIES ====================
function escapeHtml(value) {
  return String(value ?? "")
    .replaceAll("&", "&amp;")
    .replaceAll("<", "&lt;")
    .replaceAll(">", "&gt;")
    .replaceAll('"', "&quot;");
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

function renderFormattedBrief(rawText) {
  const text = String(rawText || "").trim();
  if (!text || text === "—") return `<span class="muted">Nessuna nota disponibile.</span>`;
  const lines = text.split(/\r?\n/).map((l) => l.trim()).filter(Boolean);
  const bullets = lines.map((line) => {
    const clean = line.replace(/^[-*•]\s+/, "");
    const safe = escapeHtml(clean).replace(/\*\*(.+?)\*\*/g, "<strong>$1</strong>");
    return `<li>${safe}</li>`;
  });
  return `<ul>${bullets.join("")}</ul>`;
}

function renderSourceChips(sources) {
  if (!Array.isArray(sources) || !sources.length) return "";
  return sources.map((entry) => {
    const str = String(entry || "").trim();
    const match = str.match(/^(.+?)\s*\((https?:\/\/[^)]+)\)$/);
    if (match) {
      return `<a class="source-chip" href="${escapeHtml(match[2])}" target="_blank" rel="noopener noreferrer">${escapeHtml(match[1])} ↗</a>`;
    }
    if (/^https?:\/\//.test(str)) {
      const host = (() => {
        try { return new URL(str).hostname.replace(/^www\./, ""); } catch (_) { return "Fonte"; }
      })();
      return `<a class="source-chip" href="${escapeHtml(str)}" target="_blank" rel="noopener noreferrer">${escapeHtml(host)} ↗</a>`;
    }
    return `<span class="source-chip">${escapeHtml(str)}</span>`;
  }).join("");
}

function eventBadgeClass(type) {
  const t = String(type || "");
  if (t === "ORDER_EXECUTED" || t === "BOT_RESUMED") return "ev-badge ev-green";
  if (t === "ORDER_FAILED" || t === "BOT_STOPPED" || t === "PROPOSAL_REJECTED") return "ev-badge ev-red";
  if (t.startsWith("PROPOSAL_")) return "ev-badge ev-amber";
  if (t.startsWith("AI_")) return "ev-badge ev-purple";
  if (t.startsWith("MODE_") || t.startsWith("APPROVAL_") || t === "DIARY_NOTE") return "ev-badge ev-blue";
  return "ev-badge ev-muted";
}

function pnlClass(pnl) {
  const text = String(pnl || "").trim();
  if (text.startsWith("-")) return "pnl-neg";
  if (/^[+]?[1-9]/.test(text) || /^0\.[0-9]*[1-9]/.test(text)) return "pnl-pos";
  return "";
}

// ==================== WHITELIST & CHARTS ====================
let whitelistCache = [];

function entryLookback() {
  const raw = Number(document.getElementById("mon-entry")?.textContent);
  return Number.isFinite(raw) && raw >= 1 ? Math.floor(raw) : 4;
}

function renderChart(candles) {
  const width = 280;
  const labelH = 16;
  const chartH = 94;
  const height = labelH + chartH;
  const high = Math.max(...candles.map((c) => c.high));
  const low = Math.min(...candles.map((c) => c.low));
  const span = high - low || 1;
  const slot = width / candles.length;
  const y = (price) => labelH + ((high - price) / span) * (chartH - 8) + 4;
  const xAt = (index) => index * slot + slot / 2;

  const gridLines = [0.25, 0.5, 0.75].map((ratio) => {
    const gy = labelH + ratio * chartH;
    return `<line class="grid-line" x1="0" x2="${width}" y1="${gy}" y2="${gy}" />`;
  }).join("");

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
    const body = Math.max(1.5, bottom - top);
    const cls = `${up ? "up" : "down"}${candle.forming ? " forming" : ""}`;
    const closeText = formatCloseLabel(candle.close) + (candle.forming ? "*" : "");
    const labelY = Math.max(10, y(candle.high) - 4);
    const showLabel = index === candles.length - 1 || index === lastClosed || candles.length <= 12;
    return `<g class="${cls}">
      ${showLabel ? `<text class="close-label" x="${x}" y="${labelY}" text-anchor="middle">${escapeHtml(closeText)}</text>` : ""}
      <line x1="${x}" x2="${x}" y1="${y(candle.high)}" y2="${y(candle.low)}"></line>
      <rect x="${x - Math.max(1.2, slot * 0.28)}" y="${top}" width="${Math.max(2.4, slot * 0.56)}" height="${body}"></rect>
    </g>`;
  }).join("");
  return `<svg class="chart" viewBox="0 0 ${width} ${height}" role="img" aria-label="Candele">${gridLines}${guide}${bars}</svg>`;
}

function renderCard(card) {
  const title = card.symbol && card.instrument_id
    ? `${card.symbol} #${card.instrument_id}`
    : (card.reason || "non disponibile");
  const asset = card.asset_class ? `<span class="pill">${escapeHtml(card.asset_class)}</span>` : "";
  const chart = card.candles && card.candles.length
    ? renderChart(card.candles)
    : `<p class="muted" style="padding:1.4rem 0">${escapeHtml(card.reason || "Candele non disponibili")}</p>`;
  const price = card.price || "non disponibile";
  const stale = card.stale ? `<span class="muted small">ultimo noto</span>` : `<span class="muted small">live</span>`;
  const removeId = card.instrument_id || card.ticker;
  return `<article class="card">
    <header class="card-head">
      <div>
        <p class="symbol">${escapeHtml(card.ticker)} ${asset}</p>
        <p class="order">${escapeHtml(title)}</p>
      </div>
      <button type="button" class="danger ghost" data-remove-id="${escapeHtml(removeId)}" onclick="removeFromWatchlist(this.dataset.removeId)">Rimuovi</button>
    </header>
    ${chart}
    <p class="card-price"><span>${escapeHtml(price)}</span>${stale}</p>
  </article>`;
}

function paintWhitelistCards() {
  const grid = document.getElementById("crypto-grid");
  if (!grid) return;
  const q = (document.getElementById("wl-local-filter")?.value || "").trim().toLowerCase();
  const filtered = q
    ? whitelistCache.filter((c) => `${c.ticker} ${c.symbol || ""} ${c.asset_class || ""} ${c.instrument_id || ""}`.toLowerCase().includes(q))
    : whitelistCache;
  grid.innerHTML = filtered.length
    ? filtered.map(renderCard).join("")
    : `<p class="muted">${whitelistCache.length ? "Nessuna card corrisponde al filtro." : "Whitelist vuota. Aggiungi uno strumento sopra."}</p>`;
}

async function refreshWhitelist() {
  const asof = document.getElementById("whitelist-asof");
  const select = document.getElementById("instrument-select");
  const tabCount = document.getElementById("tab-wl-count");
  try {
    const response = await fetch("/api/v1/whitelist", { cache: "no-store" });
    if (!response.ok) throw new Error("whitelist failed");
    const cards = await response.json();
    whitelistCache = Array.isArray(cards) ? cards : [];
    if (tabCount) tabCount.textContent = String(whitelistCache.length);
    if (asof) asof.textContent = `${whitelistCache.length} strumenti · aggiornato ${new Date().toLocaleTimeString("it-IT")}`;
    paintWhitelistCards();
    if (select) {
      const previous = select.value;
      const tradable = whitelistCache.filter((card) => card.instrument_id);
      select.innerHTML = `<option value="" disabled ${previous ? "" : "selected"}>Scegli un ticker</option>` +
        tradable.map((card) => {
          const label = `${card.ticker} · ${card.symbol || card.ticker} #${card.instrument_id}`;
          const selected = previous === String(card.instrument_id) ? " selected" : "";
          return `<option value="${card.instrument_id}"${selected}>${escapeHtml(label)}</option>`;
        }).join("");
    }
  } catch (_) {
    if (asof) asof.textContent = "Aggiornamento non riuscito";
  }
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
  const preferred = ["ETF", "Crypto", "Stocks", "Indices", "Commodity", "Forex"];
  const sorted = [...types].sort((a, b) => {
    const ai = preferred.findIndex((p) => a.name?.toLowerCase().includes(p.toLowerCase()));
    const bi = preferred.findIndex((p) => b.name?.toLowerCase().includes(p.toLowerCase()));
    return (ai < 0 ? 99 : ai) - (bi < 0 ? 99 : bi);
  });
  const current = selectedId || select.value || "6";
  select.innerHTML = sorted.map((t) => {
    const selected = String(t.id) === String(current) ? " selected" : "";
    return `<option value="${t.id}"${selected}>${escapeHtml(t.name)}</option>`;
  }).join("");
}

async function loadInstrumentTypes() {
  fillTypeOptions(FALLBACK_TYPES, "6");
  try {
    const response = await fetch("/api/v1/instrument-types", { cache: "no-store" });
    if (!response.ok) return;
    const types = await response.json();
    if (Array.isArray(types) && types.length) fillTypeOptions(types, "6");
  } catch (_) {
    // keep fallback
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
    params.set("typeId", typeId);
  } else {
    catalog.innerHTML = `<option value="" disabled selected>Digita un ticker (es. SPY, EWI, DAX)</option>`;
    return;
  }
  catalog.innerHTML = `<option value="" disabled selected>Caricamento…</option>`;
  try {
    const response = await fetch(`/api/v1/instruments?${params}`, { cache: "no-store" });
    if (!response.ok) throw new Error(response.status === 429 ? "429" : "instruments failed");
    const rows = await response.json();
    if (!rows.length) {
      catalog.innerHTML = `<option value="" disabled selected>${q ? "Nessun risultato su eToro" : "Digita un ticker per cercare"}</option>`;
      return;
    }
    catalog.innerHTML = `<option value="" disabled selected>Scegli strumento</option>` +
      rows.map((row) => {
        const ticker = tickerFromCatalog(row);
        const label = `${row.symbol || row.name} · ${row.name || ""} (${row.asset_class || ""}) #${row.instrument_id}`;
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
      ? "Rate limit eToro · riprova tra poco"
      : "Ricerca non disponibile · riprova tra poco";
    catalog.innerHTML = `<option value="" disabled selected>${msg}</option>`;
  }
}

function tickerFromCatalog(row) {
  const symbol = String(row.symbol || "").toUpperCase();
  for (const quote of ["USDT", "USDC", "EUR", "USD", "GBP"]) {
    if (symbol.endsWith(quote) && symbol.length > quote.length && !symbol.includes(".")) {
      return symbol.slice(0, -quote.length).replace(/[^A-Z0-9.]/g, "").slice(0, 16);
    }
  }
  const cleaned = (symbol || String(row.name || "").toUpperCase())
    .replace(/[^A-Z0-9.]/g, "")
    .slice(0, 16);
  return cleaned || String(row.instrument_id);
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
  result.textContent = "Aggiunta in corso…";
  try {
    const response = await fetch("/api/v1/demo/watchlist", {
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
    result.textContent = `Aggiunto ${body.ticker || body.instrument_id} alla whitelist.`;
    await refreshWhitelist();
  } catch (_) {
    result.textContent = "Aggiunta non riuscita";
  }
}

async function removeFromWatchlist(id) {
  const result = document.getElementById("watchlist-result");
  if (!id) return;
  if (result) {
    result.hidden = false;
    result.textContent = "Rimozione in corso…";
  }
  try {
    const response = await fetch(`/api/v1/demo/watchlist/${encodeURIComponent(id)}`, { method: "DELETE" });
    if (!response.ok) {
      if (result) result.textContent = "Rimozione non riuscita";
      return;
    }
    if (result) result.textContent = "Strumento rimosso dalla whitelist.";
    await refreshWhitelist();
  } catch (_) {
    if (result) result.textContent = "Rimozione non riuscita";
  }
}

// ==================== PORTFOLIO & POSITIONS ====================
function renderPositions(positions) {
  if (!positions || !positions.length) {
    return `<p class="muted">Nessuna posizione aperta dal bot al momento.</p>`;
  }
  const rows = positions.map((p) => {
    const close = p.position_id
      ? `<button type="button" class="btn danger sm" data-position-id="${escapeHtml(p.position_id)}" onclick="closePosition(this.dataset.positionId)">Chiudi</button>`
      : "";
    return `<tr>
      <td><strong>${escapeHtml(p.name)}</strong><div class="muted small">#${escapeHtml(p.instrument_id)}</div></td>
      <td>${escapeHtml(p.quantity || "—")}</td>
      <td>${escapeHtml(p.amount)}</td>
      <td class="${pnlClass(p.pnl)}">${escapeHtml(p.pnl || "—")}</td>
      <td>${close}</td>
    </tr>`;
  }).join("");
  return `<table>
    <thead><tr><th>Strumento</th><th>Qty</th><th>Valore</th><th>P&amp;L</th><th></th></tr></thead>
    <tbody>${rows}</tbody>
  </table>`;
}

function portfolioFingerprint(body) {
  if (!body || !Array.isArray(body.positions)) return "";
  return [
    body.portfolio_return || "",
    body.realized_return || "",
    body.unrealized_return || "",
    ...body.positions.map((p) => `${p.position_id || ""}:${p.instrument_id}:${p.amount}:${p.pnl}`).sort(),
  ].join("|");
}

function applyBotPortfolio(body) {
  const positionsNode = document.getElementById("positions-live");
  const asof = document.getElementById("positions-asof");
  const pnlAsof = document.getElementById("bot-pnl-asof");
  const assigned = document.getElementById("bot-assigned");
  const value = document.getElementById("bot-value");
  const ret = document.getElementById("bot-return");
  const hudRet = document.getElementById("hud-return");
  const realized = document.getElementById("bot-realized");
  const unrealized = document.getElementById("bot-unrealized");
  if (positionsNode) positionsNode.innerHTML = renderPositions(body.positions);
  if (assigned) assigned.textContent = body.assigned_budget || "—";
  if (value) value.textContent = body.bot_value || "0 USD";
  const retText = body.portfolio_return || "0 USD (0%)";
  if (ret) {
    ret.textContent = retText;
    ret.className = pnlClass(retText);
  }
  if (hudRet) {
    hudRet.textContent = retText;
    hudRet.className = "kpi-val " + pnlClass(retText);
  }
  if (realized) {
    realized.textContent = body.realized_return || "0 USD (0%)";
    realized.className = pnlClass(body.realized_return);
  }
  if (unrealized) {
    unrealized.textContent = body.unrealized_return || "0 USD (0%)";
    unrealized.className = pnlClass(body.unrealized_return);
  }
  const stamp = new Date().toLocaleTimeString("it-IT");
  const openCount = body.positions?.length || 0;
  const hudPos = document.getElementById("hud-positions");
  if (hudPos) hudPos.textContent = String(openCount);
  if (asof) asof.textContent = body.error ? `${body.error} · ultimo noto` : `${openCount} aperte · ${stamp}`;
  if (pnlAsof) pnlAsof.textContent = body.error ? `PnL · ${body.error}` : `Live ogni 5s · ${stamp}`;
}

async function refreshBotPortfolio(options = {}) {
  const asof = document.getElementById("positions-asof");
  const fresh = options.fresh ? "?fresh=true" : "";
  try {
    const response = await fetch(`/api/v1/demo/bot-portfolio${fresh}`, { cache: "no-store" });
    if (!response.ok) throw new Error("bot portfolio failed");
    const body = await response.json();
    const hasRows = Array.isArray(body.positions) && body.positions.length > 0;
    if (body.error && !hasRows && !body.connected) {
      if (asof) asof.textContent = `${body.error} · mantengo vista precedente`;
      return body;
    }
    applyBotPortfolio(body);
    return body;
  } catch (_) {
    if (asof) asof.textContent = "Aggiornamento non riuscito";
    return null;
  }
}

async function waitForPortfolioChange(previousFingerprint, attempts = 16) {
  for (let i = 0; i < attempts; i += 1) {
    await new Promise((resolve) => setTimeout(resolve, 1200));
    const body = await refreshBotPortfolio({ fresh: true });
    if (!body) continue;
    if (portfolioFingerprint(body) !== previousFingerprint) return body;
  }
  return refreshBotPortfolio({ fresh: true });
}

async function closePosition(positionId) {
  const result = document.getElementById("trade-result");
  if (result) {
    result.hidden = false;
    result.textContent = "Chiusura in corso…";
  }
  const before = portfolioFingerprint(await refreshBotPortfolio());
  const response = await fetch(`/api/v1/demo/orders/close/${encodeURIComponent(positionId)}`, {
    method: "POST",
    headers: { "Content-Type": "application/json" },
  });
  const body = await response.json();
  if (result) result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""} · aggiornamento…`;
  await waitForPortfolioChange(before);
  await refreshOperations();
  if (result) result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""}`;
}

// ==================== OPERATIONS ====================
function sourceLabel(source, engine) {
  if (source === "bot") {
    if (engine === "FULL_AI") return "Bot · Full AI";
    if (engine === "HYBRID") return "Bot · Ibrido";
    if (engine === "FULL_DETERMINISTIC") return "Bot · Deterministico";
    return "Bot";
  }
  if (source === "manuale") return "Manuale";
  return "Sconosciuto";
}

function sourceClass(source, engine) {
  if (source === "bot") {
    if (engine === "FULL_AI") return "ev-badge ev-amber";
    if (engine === "HYBRID") return "ev-badge ev-purple";
    return "source source-bot";
  }
  if (source === "manuale") return "source source-manuale";
  return "source source-sconosciuto";
}

function formatOpsTime(value) {
  if (!value) return "—";
  const date = new Date(value);
  if (Number.isNaN(date.getTime())) return escapeHtml(value);
  return date.toLocaleString("it-IT");
}

function opsOutcome(op) {
  if (!op) return "—";
  if (op.status === "NON_IN_PORTAFOGLIO" || op.reason === "NON_IN_PORTAFOGLIO") return "NON_IN_PORTAFOGLIO";
  if (op.reason === "POI_CHIUSA") return "ACCEPTED · poi chiusa";
  if (op.reason === "ADOTTATA") return "ACCEPTED · adottata dal broker";
  if (op.reason) return `${op.status} · ${op.reason}`;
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
    values.map((v) => `<option value="${escapeHtml(v)}">${escapeHtml(v)}</option>`).join("");
  if (previous && values.includes(previous)) select.value = previous;
}

function syncOpsFilters(operations) {
  fillOpsFilter("ops-filter-tipo", uniqueSorted(operations.map((op) => op.action)), "Tutti");
  fillOpsFilter("ops-filter-origine", uniqueSorted(operations.map((op) => sourceLabel(op.source, op.engine))), "Tutte");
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
    if (origine && sourceLabel(op.source, op.engine) !== origine) return false;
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
    <td><strong>${escapeHtml(op.action)}</strong></td>
    <td><span class="${sourceClass(op.source, op.engine)}">${sourceLabel(op.source, op.engine)}</span></td>
    <td>${escapeHtml(op.name)}</td>
    <td>${escapeHtml(op.amount)}</td>
    <td class="${pnlClass(op.pnl)}">${escapeHtml(op.pnl)}</td>
    <td class="${op.status === "NON_IN_PORTAFOGLIO" ? "pnl-neg" : ""}">${escapeHtml(opsOutcome(op))}</td>
    <td><code>${escapeHtml(op.order_id || op.position_id || "—")}</code></td>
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
    asof.textContent = `${filtered.length}/${opsCache.length} operazioni · ${new Date().toLocaleTimeString("it-IT")}`;
  }
}

function csvCell(value) {
  const text = String(value ?? "");
  return /[",\n\r]/.test(text) ? `"${text.replaceAll('"', '""')}"` : text;
}

function exportOperationsExcel() {
  const rows = filteredOperations();
  const header = ["Quando", "Tipo", "Origine", "Strumento", "Importo", "P&L", "Esito", "Order/Pos"];
  const lines = [header.map(csvCell).join(";")];
  rows.forEach((op) => {
    lines.push([
      formatOpsTime(op.at).replace(/<[^>]+>/g, ""),
      op.action,
      sourceLabel(op.source, op.engine),
      op.name,
      op.amount,
      op.pnl,
      opsOutcome(op),
      op.order_id || op.position_id || "—",
    ].map(csvCell).join(";"));
  });
  const blob = new Blob(["\uFEFF" + lines.join("\r\n")], { type: "text/csv;charset=utf-8" });
  const url = URL.createObjectURL(blob);
  const link = document.createElement("a");
  link.href = url;
  link.download = `operazioni-bot-${new Date().toISOString().slice(0, 19).replaceAll(":", "")}.csv`;
  document.body.appendChild(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

async function refreshOperations() {
  const asof = document.getElementById("ops-asof");
  try {
    const response = await fetch("/api/v1/demo/operations", { cache: "no-store" });
    if (!response.ok) throw new Error("operations failed");
    const body = await response.json();
    opsCache = Array.isArray(body.operations) ? body.operations : [];
    syncOpsFilters(opsCache);
    paintOperations();
    return body;
  } catch (_) {
    if (asof) asof.textContent = "Aggiornamento operazioni non riuscito";
    return null;
  }
}

// ==================== PROPOSALS, STATUS, DIARY & EVENTS ====================
function renderPendingProposals(proposals) {
  const container = document.getElementById("proposals-live");
  const panel = document.getElementById("proposals-panel");
  const hudCount = document.getElementById("hud-proposals");
  const hudChip = document.getElementById("hud-proposals-chip");
  const count = proposals ? proposals.length : 0;
  if (hudCount) hudCount.textContent = String(count);
  if (hudChip) hudChip.classList.toggle("alert-pulse", count > 0);
  if (panel) panel.classList.toggle("has-pending", count > 0);
  if (!container) return;
  if (!count) {
    container.innerHTML = `<p class="muted">Nessuna proposta in attesa di conferma.</p>`;
    return;
  }
  const rows = proposals.map((p) => {
    const exp = p.expires_at ? new Date(p.expires_at).toLocaleTimeString("it-IT") : "—";
    const amt = p.amount_usd ? `${p.amount_usd} USD` : "chiusura";
    return `<tr>
      <td><code>#${escapeHtml(p.id)}</code></td>
      <td><span class="ev-badge ev-amber">${escapeHtml(p.action)}</span></td>
      <td><strong>${escapeHtml(p.instrument_label)}</strong> <span class="muted small">#${escapeHtml(p.instrument_id)}</span></td>
      <td>${escapeHtml(amt)}</td>
      <td>${escapeHtml(p.manager_decision)} (${escapeHtml(p.manager_confidence)}) · ${escapeHtml(p.manager_reason || "")}</td>
      <td>${escapeHtml(exp)}</td>
      <td class="row" style="gap:0.4rem;flex-wrap:nowrap">
        <button type="button" class="btn primary sm" onclick="actOnProposal('${escapeHtml(p.id)}', 'approve')">✅ Procedi</button>
        <button type="button" class="btn danger sm" onclick="actOnProposal('${escapeHtml(p.id)}', 'reject')">❌ Lascia stare</button>
      </td>
    </tr>`;
  }).join("");
  container.innerHTML = `<div class="table-wrap"><table>
    <thead><tr><th>ID</th><th>Azione</th><th>Strumento</th><th>Importo</th><th>Parere AI</th><th>Scade</th><th></th></tr></thead>
    <tbody>${rows}</tbody>
  </table></div>`;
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
    refreshEvents();
  } catch (_) {
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = "Errore nella richiesta.";
    }
  }
}

function updateDecisionModeUi(mode, label, desc) {
  const badge = document.getElementById("mode-active-badge");
  const descEl = document.getElementById("mode-active-desc");
  if (badge) badge.textContent = label || mode;
  if (descEl && desc) descEl.textContent = desc;
  document.querySelectorAll(".mode-card[data-mode]").forEach((btn) => {
    btn.classList.toggle("active", btn.getAttribute("data-mode") === mode);
  });
  const aiPanel = document.getElementById("ai-engine-panel");
  const aiState = document.getElementById("ai-engine-state");
  const detPanel = document.getElementById("deterministic-engine-panel");
  const detState = document.getElementById("det-engine-state");
  if (aiPanel && aiState) {
    const aiUsed = mode !== "FULL_DETERMINISTIC";
    aiPanel.classList.toggle("dimmed", !aiUsed);
    aiState.className = "engine-badge" + (aiUsed ? "" : " paused");
    aiState.textContent = mode === "FULL_AI" ? "ATTIVO · Decisore" : mode === "HYBRID" ? "ATTIVO · Filtro" : "IN PAUSA";
  }
  if (detPanel && detState) {
    const detSignals = mode !== "FULL_AI";
    detPanel.classList.toggle("dimmed", !detSignals);
    detState.className = "engine-badge" + (detSignals ? "" : " paused");
    detState.textContent = detSignals ? "ATTIVO · Breakout" : "SOLO LIMITI RISCHIO";
  }
}

function updateApprovalModeUi(approvalMode) {
  document.querySelectorAll(".approval-btn[data-approval]").forEach((btn) => {
    btn.classList.toggle("active", btn.getAttribute("data-approval") === approvalMode);
  });
}

async function refreshDiary() {
  const listEl = document.getElementById("ai-diary-list");
  if (!listEl) return;
  try {
    const response = await fetch("/api/v1/demo/ai/diary", { cache: "no-store" });
    if (!response.ok) return;
    const body = await response.json();
    const notes = Array.isArray(body.notes) ? body.notes : [];
    listEl.innerHTML = notes.length
      ? notes.map((n) => `<div class="diary-item">${escapeHtml(n)}</div>`).join("")
      : `<p class="muted small">Nessun appunto salvato in <code>appunti.md</code>.</p>`;
  } catch (_) {
    // ignore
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
    const dot = document.getElementById("hud-dot");
    if (dot) dot.className = "pulse-dot" + (active ? "" : " stopped");
    const hudActive = document.getElementById("hud-active");
    if (hudActive) {
      hudActive.textContent = active ? "ATTIVO" : "FERMO";
      hudActive.className = "kpi-val " + (active ? "pnl-pos" : "pnl-neg");
    }
    set("hud-mode-sub", `${body.decision_mode_label || "—"} · ${body.execution_approval_label || "—"}`);

    const flag = document.getElementById("bot-active-flag");
    if (flag) {
      flag.textContent = active ? "SÌ" : "NO";
      flag.className = active ? "active-yes" : "active-no";
    }
    const modeBanner = document.getElementById("bot-mode");
    if (modeBanner) {
      modeBanner.textContent = body.headline || (active ? "BOT ATTIVO · in ascolto" : "BOT FERMO");
      modeBanner.className = "status-banner " + (
        !active ? "stopped"
          : body.last_action === "Aprire" ? "opening"
            : body.last_action === "Chiudere" ? "closing"
              : "listening"
      );
    }
    set("bot-active-label", body.active_label || (active ? "Bot operativo" : "Bot fermo"));
    set("bot-summary", body.summary || body.why_no_trade || "—");
    set("bot-owned", body.owned_label || "—");
    set("bot-room", body.room_label || "—");
    set("bot-stop-label", body.stop_label || "—");
    set("ctl-alerts", body.alerts_configured ? "ok · Telegram collegato" : "non configurati");
    set("ai-status-badge", body.ai_configured ? `Gemini attivo · ${body.ai_model}` : "disattivato (imposta GEMINI_API_KEY)");
    set("ai-verdict", `${body.last_ai_decision || "—"} (${body.last_ai_confidence || "—"}) · ${body.last_ai_reason || "—"}`);
    set(
      "ai-full-verdict",
      `${body.full_ai_action || "—"} ${body.full_ai_instrument && body.full_ai_instrument !== "—" ? "(" + body.full_ai_instrument + ") " : ""}[${body.full_ai_confidence || "—"}] · ${body.full_ai_reason || "—"}`,
    );
    const briefEl = document.getElementById("ai-brief");
    if (briefEl) briefEl.innerHTML = renderFormattedBrief(body.morning_brief_summary);
    const sourcesEl = document.getElementById("ai-sources");
    if (sourcesEl) sourcesEl.innerHTML = renderSourceChips(body.morning_brief_sources);
    set("ai-diary-count", `${body.diary_notes_count || 0}/10 appunti`);
    set(
      "approval-mode-badge",
      body.approval_mode === "TELEGRAM"
        ? "Conferma Telegram (10 min)"
        : body.approval_mode === "NOTIFY_ONLY"
          ? "Solo notifica (automatico Demo)"
          : "Automatico (Telegram off)",
    );
    updateDecisionModeUi(body.decision_mode || "HYBRID", body.decision_mode_label || "", body.decision_mode_description || "");
    updateApprovalModeUi(body.execution_approval_mode || "REQUIRE_CONFIRMATION");
    renderPendingProposals(body.pending_proposals || []);
    if (asof) asof.textContent = `Aggiornato · ${new Date().toLocaleTimeString("it-IT")}`;
  } catch (_) {
    if (asof) asof.textContent = "Stato non disponibile";
  }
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
          <td><span class="${eventBadgeClass(e.type)}">${escapeHtml(e.type)}</span></td>
          <td><strong>${escapeHtml(inst)}</strong></td>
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

// ==================== CONTROLS & LISTENERS ====================
function showControlsResult(text) {
  const node = document.getElementById("controls-result");
  if (!node) return;
  node.hidden = false;
  node.textContent = text;
}

async function setKillSwitch(armed) {
  const response = await fetch("/api/v1/demo/kill-switch", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify({ armed }),
  });
  const body = await response.json();
  showControlsResult(`Kill switch: ${body.armed ? "inserito (BOT FERMO)" : "disinserito (BOT ATTIVO)"}`);
  refreshBotStatus();
  refreshEvents();
}

document.getElementById("kill-engage")?.addEventListener("click", () => setKillSwitch(true));
document.getElementById("kill-reset")?.addEventListener("click", () => setKillSwitch(false));
document.getElementById("hud-quick-stop")?.addEventListener("click", () => setKillSwitch(true));
document.getElementById("hud-quick-resume")?.addEventListener("click", () => setKillSwitch(false));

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
  if (out) {
    out.hidden = false;
    out.textContent = "Calcolo paper report sulle candele della whitelist…";
  }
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
});

document.getElementById("settings-form")?.addEventListener("submit", async (event) => {
  event.preventDefault();
  const form = event.currentTarget;
  const result = document.getElementById("settings-result");
  if (result) {
    result.hidden = false;
    result.textContent = "Salvataggio parametri…";
  }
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
    if (result) result.textContent = "Salvataggio non riuscito";
    return;
  }
  const body = await response.json();
  const summary = body.summary ||
    `${body.timeframe_label} · ${body.candle_count} candele · ${body.budget_amount} ${body.budget_currency}`;
  if (result) result.textContent = `OK · ${summary}`;
  setTimeout(() => { window.location.href = "/?t=" + Date.now(); }, 500);
});

document.getElementById("open-form")?.addEventListener("submit", async (event) => {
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
  if (result) {
    result.hidden = false;
    result.textContent = "Invio ordine Demo…";
  }
  const before = portfolioFingerprint(await refreshBotPortfolio());
  const response = await fetch("/api/v1/demo/orders/open", {
    method: "POST",
    headers: { "Content-Type": "application/json" },
    body: JSON.stringify(payload),
  });
  const body = await response.json();
  if (result) result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""} · aggiornamento…`;
  await waitForPortfolioChange(before);
  await refreshOperations();
  if (result) result.textContent = `${body.status}: ${body.reason}${body.order_id ? " · " + body.order_id : ""}`;
});

document.querySelectorAll(".mode-card[data-mode]").forEach((btn) => {
  btn.addEventListener("click", async () => {
    const mode = btn.getAttribute("data-mode");
    const resEl = document.getElementById("mode-result");
    if (!mode) return;
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = "Cambio approccio operativo…";
    }
    try {
      const response = await fetch("/api/v1/demo/decision-mode", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mode }),
      });
      const body = await response.json();
      if (resEl) resEl.textContent = `Modalità attiva: ${body.label || mode}`;
      refreshBotStatus();
      refreshEvents();
    } catch (_) {
      if (resEl) resEl.textContent = "Errore nel cambio modalità.";
    }
  });
});

document.querySelectorAll(".approval-btn[data-approval]").forEach((btn) => {
  btn.addEventListener("click", async () => {
    const mode = btn.getAttribute("data-approval");
    const resEl = document.getElementById("mode-result");
    if (!mode) return;
    if (resEl) {
      resEl.hidden = false;
      resEl.textContent = "Aggiornamento modalità esecuzione…";
    }
    try {
      const response = await fetch("/api/v1/demo/approval-mode", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ mode }),
      });
      const body = await response.json();
      if (resEl) resEl.textContent = `Esecuzione attiva: ${body.label || mode}`;
      refreshBotStatus();
      refreshEvents();
    } catch (_) {
      if (resEl) resEl.textContent = "Errore nel cambio esecuzione.";
    }
  });
});

document.getElementById("ai-refresh-brief")?.addEventListener("click", async () => {
  const resEl = document.getElementById("ai-action-result");
  if (resEl) {
    resEl.hidden = false;
    resEl.textContent = "Aggiornamento notizie con Gemini Analista…";
  }
  const response = await fetch("/api/v1/demo/ai/brief", { method: "POST" });
  const body = await response.json();
  if (resEl) resEl.textContent = `Analista (${body.provider}) aggiornato (${(body.sources || []).length} fonti).`;
  refreshBotStatus();
  refreshEvents();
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
    refreshDiary();
    refreshEvents();
  }
});

// ==================== HELP DIALOG ====================
const STATUS_HELP = {
  all: `
    <p><strong>Sala Operativa:</strong> monitora stato bot, proposte Telegram, posizioni aperte e PnL live.</p>
    <p><strong>Motori &amp; AI:</strong> scegli l'approccio (<em>Full Deterministico</em>, <em>Ibrido</em> o <em>Full AI</em>) e se chiedere conferma su Telegram oppure inviare solo notifica.</p>
    <p><strong>Whitelist &amp; Grafici:</strong> aggiungi/rimuovi ETF o Crypto e osserva le candele live.</p>
    <p><strong>Operazioni &amp; Nastro:</strong> storico ordini esportabile e nastro cronologico persistente.</p>
  `,
  owned: `<p><strong>Posizioni del bot:</strong> solo i titoli aperti da questo bot (mai posizioni manuali già sul conto).</p>`,
  room: `<p><strong>Limiti operativi:</strong> numero massimo di posizioni, importo per ingresso e tetto totale di esposizione.</p>`,
  stop: `<p><strong>Stop di perdita:</strong> se il rendimento aggregato (EUR) scende sotto la soglia impostata, il bot si ferma automaticamente.</p>`,
  conn: `<p><strong>Connessione Demo:</strong> collegamento a eToro Public API Demo, stato chiavi e cassa virtuale.</p>`,
  alerts: `<p><strong>Alert Telegram:</strong> notifiche e conferme collegate al tuo <code>TELEGRAM_CHAT_ID</code>.</p>`,
  emergency: `<p><strong>Controlli rapidi:</strong> <em>STOP</em> blocca subito nuove aperture/chiusure; <em>Riprendi</em> riattiva il loop.</p>`,
};

function openStatusHelp(topic = "all") {
  const dialog = document.getElementById("status-help-dialog");
  const title = document.getElementById("status-help-title");
  const body = document.getElementById("status-help-body");
  if (!dialog || !body) return;
  if (title) title.textContent = topic === "all" ? "Guida Sala Operativa" : "Dettaglio";
  body.innerHTML = STATUS_HELP[topic] || STATUS_HELP.all;
  if (typeof dialog.showModal === "function") dialog.showModal();
}

document.getElementById("status-help-open")?.addEventListener("click", () => openStatusHelp("all"));
document.querySelectorAll(".help-inline[data-help]").forEach((btn) => {
  btn.addEventListener("click", () => openStatusHelp(btn.getAttribute("data-help") || "all"));
});

["ops-filter-tipo", "ops-filter-origine", "ops-filter-strumento", "ops-filter-esito"].forEach((id) => {
  document.getElementById(id)?.addEventListener("change", paintOperations);
});
document.getElementById("ops-export")?.addEventListener("click", exportOperationsExcel);
document.getElementById("events-day")?.addEventListener("change", refreshEvents);
document.getElementById("events-type-filter")?.addEventListener("change", refreshEvents);
document.getElementById("wl-local-filter")?.addEventListener("input", paintWhitelistCards);

document.getElementById("watchlist-picker")?.addEventListener("submit", addToWatchlist);
document.getElementById("instrument-type")?.addEventListener("change", loadCatalogInstruments);
let catalogSearchTimer = null;
document.getElementById("instrument-query")?.addEventListener("input", () => {
  clearTimeout(catalogSearchTimer);
  catalogSearchTimer = setTimeout(loadCatalogInstruments, 400);
});

// ==================== BOOT ====================
loadInstrumentTypes();
refreshWhitelist();
refreshBotPortfolio({ fresh: true });
refreshOperations();
refreshBotStatus();
refreshDiary();
refreshEvents();

setInterval(refreshWhitelist, 8000);
setInterval(() => refreshBotPortfolio({ fresh: true }), 5000);
setInterval(refreshOperations, 8000);
setInterval(refreshBotStatus, 5000);
setInterval(refreshDiary, 15000);
setInterval(refreshEvents, 8000);
