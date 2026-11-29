package com.tradingagent.modules.brokerread

import com.tradingagent.modules.configuration.SpotSelection
import com.tradingagent.modules.configuration.WatchlistEntry
import java.time.Duration
import java.time.Instant

class SpotBreakoutCandidates(
    private val selection: () -> SpotSelection,
    private val watchlist: () -> List<WatchlistEntry>,
    private val keys: () -> DemoKeyMaterial?,
    private val transport: HttpGet,
    private val sleep: (Duration) -> Unit = {},
    private val candleCount: () -> Int = { DemoClosedBars.CANDLE_COUNT },
    private val onResolved: (ticker: String, instrumentId: String, symbol: String?) -> Unit = { _, _, _ -> },
) : EntryCandidates {
    @Volatile
    var rows: List<SelectionRow> = emptyList()
        private set

    override fun load(now: Instant, heldInstrumentIds: Set<String>): List<ObservedInstrumentBars> {
        val material = keys() ?: return emptyList()
        val config = selection()
        val entries = watchlist()
        if (entries.isEmpty()) {
            rows = emptyList()
            return emptyList()
        }
        val pending = entries.filter { !isRealId(it.instrumentId) }
        val resolved = if (pending.isNotEmpty()) {
            try {
                SpotEnabledTickers.selectRows(
                    config.copy(assets = pending.map { it.ticker }),
                    transport,
                    material,
                    now,
                    sleep,
                )
            } catch (_: Exception) {
                emptyList()
            }
        } else {
            emptyList()
        }
        resolved.forEach { row ->
            val id = SpotEnabledTickers.instrumentId(row) ?: return@forEach
            val symbol = row.pair.substringBefore('#').takeIf { it.isNotBlank() }
            onResolved(row.ticker, id, symbol)
        }
        val byTicker = resolved.associateBy { it.ticker.uppercase() }
        rows = entries.map { entry ->
            val resolved = byTicker[entry.ticker.uppercase()]
            val id = realId(entry) ?: resolved?.let { SpotEnabledTickers.instrumentId(it) }
            val symbol = entry.symbol
                ?: resolved?.pair?.substringBefore('#')?.takeIf { it.isNotBlank() }
            SelectionRow(
                ticker = entry.ticker,
                exchange = "etoro",
                pair = if (id != null && symbol != null) "$symbol#$id" else id?.let { "#$it" }.orEmpty(),
                mode = "watchlist",
                outcome = if (id != null) "pass" else "fail",
                reason = if (id != null) "watchlist" else "missing",
                observed = entry.assetClass,
                threshold = "",
                entryBlocked = id == null,
                exitBlocked = false,
            )
        }
        val fetchCount = (candleCount() + FORMING_PAD).coerceAtLeast(1).coerceAtMost(1_000)
        return entries.mapNotNull { entry ->
            val resolved = byTicker[entry.ticker.uppercase()]
            val id = realId(entry)
                ?: resolved?.let { SpotEnabledTickers.instrumentId(it) }
                ?: return@mapNotNull null
            val bars = DemoClosedBars.barsFor(
                transport = transport,
                material = material,
                id = id,
                now = now,
                sleep = sleep,
                timeframe = config.timeframe,
                barSeconds = config.barSeconds,
                candleCount = fetchCount,
            )
            val asset = entry.assetClass.ifBlank { "Crypto" }.lowercase()
            ObservedInstrumentBars(id, asset, bars, includeLeverage = false, entryAllowed = true)
        }
    }

    companion object {
        private const val FORMING_PAD: Int = 2

        private fun isRealId(id: String): Boolean = id.matches(Regex("[1-9][0-9]{0,9}"))

        private fun realId(entry: WatchlistEntry): String? =
            entry.instrumentId.takeIf { isRealId(it) }
    }
}
