package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.tradingagent.modules.configuration.CandleInterval
import com.tradingagent.modules.configuration.SpotSelection
import com.tradingagent.modules.configuration.WatchlistEntry
import java.math.BigDecimal
import java.time.Instant
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class WhitelistCandle(
    val start: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val forming: Boolean,
)

data class WhitelistCard(
    val ticker: String,
    val symbol: String?,
    val instrumentId: String?,
    val reason: String?,
    val candles: List<WhitelistCandle>,
    val price: String?,
    val stale: Boolean,
    val quotedAt: String?,
    val assetClass: String? = null,
)

/**
 * Independent per-ticker Demo market reads for the console UI.
 * Uses only the free public Demo API over HTTPS.
 */
class WhitelistMarketData(
    private val keys: () -> DemoKeyMaterial?,
    private val transport: HttpGet,
    private val entries: () -> List<WatchlistEntry> = {
        SpotSelection.FIXED_ASSETS.map { ticker ->
            WatchlistEntry(instrumentId = "pending:$ticker", ticker = ticker, assetClass = "Crypto", name = ticker)
        }
    },
    private val onResolved: (ticker: String, instrumentId: String, symbol: String?) -> Unit = { _, _, _ -> },
    private val clock: () -> Instant = Instant::now,
    private val maxParallel: Int = 6,
    private val interval: () -> CandleInterval.Spec = { CandleInterval.require("FiveMinutes") },
    private val candleCount: () -> Long = { CANDLE_COUNT },
) {
    private val slots = ConcurrentHashMap<String, Slot>()
    private val pool = Executors.newFixedThreadPool(maxParallel)
    private val activeInterval = AtomicReference(interval().name)
    private val activeCount = AtomicReference(candleCount())

    fun snapshot(): List<WhitelistCard> {
        val list = entries()
        val material = keys()
        if (material == null) {
            return list.map { empty(it.ticker, "Chiavi non disponibili", it.assetClass) }
        }
        val spec = interval()
        val count = candleCount().coerceIn(1, 1_000)
        // Charts show two extra bars for context only; breakout still uses the selected count.
        val chartCount = (count + CHART_EXTRA_CANDLES).coerceIn(1, 1_000)
        val intervalChanged = activeInterval.getAndSet(spec.name) != spec.name
        val countChanged = activeCount.getAndSet(chartCount) != chartCount
        if (intervalChanged || countChanged) {
            slots.clear()
        }
        val wanted = list.map { it.ticker.uppercase() }.toSet()
        slots.keys.removeIf { it !in wanted }
        val at = clock()
        val due = list.filter { due(it, at) }.take(maxParallel)
        val jobs = due.map { entry -> pool.submit<Unit> { refresh(entry, material, at, spec, chartCount) } }
        jobs.forEach { job -> await(job) }
        return list.map { entry ->
            slots[entry.ticker.uppercase()]?.card
                ?: empty(entry.ticker, "Lettura in corso", entry.assetClass, entry.symbol, entry.instrumentId.takeIf { isRealId(it) })
        }
    }

    /** Instrument IDs currently resolved for the dynamic whitelist. */
    fun instrumentIds(): Set<String> {
        val fromStore = entries().mapNotNull { it.instrumentId.takeIf(::isRealId) }.toSet()
        val fromSlots = slots.values.mapNotNull { it.card.instrumentId?.takeIf(String::isNotBlank) }.toSet()
        return fromStore + fromSlots
    }

    fun allows(instrumentId: String): Boolean {
        val id = instrumentId.trim()
        return id.isNotEmpty() && id in instrumentIds()
    }

    private fun refresh(
        entry: WatchlistEntry,
        material: DemoKeyMaterial,
        at: Instant,
        spec: CandleInterval.Spec,
        count: Long,
    ) {
        val key = entry.ticker.uppercase()
        val previous = slots[key]
        val knownId = entry.instrumentId.takeIf(::isRealId)
        if (knownId != null) {
            if (previous?.card?.instrumentId != knownId || !catalogFresh(previous, at)) {
                slots[key] = Slot(
                    card = WhitelistCard(
                        ticker = entry.ticker,
                        symbol = entry.symbol ?: previous?.card?.symbol,
                        instrumentId = knownId,
                        reason = if (previous?.card?.candles?.isNotEmpty() == true) null else "Candele non disponibili",
                        candles = previous?.card?.candles.orEmpty(),
                        price = previous?.card?.price,
                        stale = previous?.card?.stale == true,
                        quotedAt = previous?.card?.quotedAt,
                        assetClass = entry.assetClass,
                    ),
                    catalogAt = at,
                    candleAt = previous?.candleAt,
                    pauseUntil = Instant.EPOCH,
                )
            }
        } else if (!catalogFresh(previous, at)) {
            val search = read(transport, material, SpotCatalog.uri(entry.ticker))
            if (search == null) {
                if (previous?.card?.candles?.isNotEmpty() == true) {
                    slots[key] = previous.copy(
                        card = previous.card.copy(stale = true, reason = "Ultimo disponibile"),
                        catalogAt = at,
                        pauseUntil = at.plusSeconds(FAIL_COOLDOWN_SECONDS),
                    )
                } else {
                    slots[key] = Slot(
                        card = empty(entry.ticker, "Ricerca non disponibile", entry.assetClass),
                        catalogAt = at,
                        candleAt = null,
                        pauseUntil = at.plusSeconds(FAIL_COOLDOWN_SECONDS),
                    )
                }
                return
            }
            val pair = listedPair(entry.ticker, SpotCatalog.parse(search))
            if (pair == null) {
                slots[key] = Slot(
                    card = empty(entry.ticker, "Coppia assente", entry.assetClass),
                    catalogAt = at,
                    candleAt = null,
                    pauseUntil = Instant.EPOCH,
                )
                return
            }
            onResolved(entry.ticker, pair.second, pair.first)
            slots[key] = Slot(
                card = WhitelistCard(
                    ticker = entry.ticker,
                    symbol = pair.first,
                    instrumentId = pair.second,
                    reason = if (previous?.card?.candles?.isNotEmpty() == true) null else "Candele non disponibili",
                    candles = previous?.card?.candles.orEmpty(),
                    price = previous?.card?.price,
                    stale = previous?.card?.stale == true,
                    quotedAt = previous?.card?.quotedAt,
                    assetClass = entry.assetClass,
                ),
                catalogAt = at,
                candleAt = previous?.candleAt,
                pauseUntil = Instant.EPOCH,
            )
        }
        val ready = slots[key] ?: return
        val instrumentId = ready.card.instrumentId ?: return
        if (!candlesDue(ready, at)) {
            return
        }
        val body = read(transport, material, SpotCatalog.candlesUri(instrumentId, spec.name, count))
        val candles = body?.let { parseCandles(it, at, spec) }
        if (candles != null && candles.isNotEmpty()) {
            slots[key] = ready.copy(
                card = WhitelistCard(
                    ticker = entry.ticker,
                    symbol = ready.card.symbol,
                    instrumentId = instrumentId,
                    reason = null,
                    candles = candles,
                    price = candles.last().close.toString(),
                    stale = false,
                    quotedAt = at.toString(),
                    assetClass = entry.assetClass,
                ),
                candleAt = at,
                pauseUntil = Instant.EPOCH,
            )
            return
        }
        val kept = if (ready.card.candles.isNotEmpty() && ready.card.price != null) {
            ready.card.copy(stale = true, reason = "Ultimo disponibile", assetClass = entry.assetClass)
        } else {
            ready.card.copy(
                candles = emptyList(),
                price = null,
                stale = false,
                reason = if (body == null) "Candele non disponibili" else "Nessuna candela",
                assetClass = entry.assetClass,
            )
        }
        slots[key] = ready.copy(
            card = kept,
            candleAt = at,
            pauseUntil = at.plusSeconds(FAIL_COOLDOWN_SECONDS),
        )
    }

    private fun due(entry: WatchlistEntry, at: Instant): Boolean {
        val slot = slots[entry.ticker.uppercase()]
        if (slot != null && at.isBefore(slot.pauseUntil)) {
            return false
        }
        if (isRealId(entry.instrumentId)) {
            return slot == null || candlesDue(slot, at) || !catalogFresh(slot, at)
        }
        if (!catalogFresh(slot, at)) {
            return true
        }
        return slot!!.card.instrumentId != null && candlesDue(slot, at)
    }

    private fun catalogFresh(slot: Slot?, at: Instant): Boolean {
        if (slot == null) {
            return false
        }
        val ttl = if (slot.card.reason == "Ricerca non disponibile") FAIL_COOLDOWN_SECONDS else CATALOG_TTL_SECONDS
        return at.epochSecond - slot.catalogAt.epochSecond < ttl
    }

    private fun candlesDue(slot: Slot, at: Instant): Boolean =
        slot.candleAt == null || at.epochSecond - slot.candleAt.epochSecond >= CANDLE_TTL_SECONDS

    private data class Slot(
        val card: WhitelistCard,
        val catalogAt: Instant,
        val candleAt: Instant?,
        val pauseUntil: Instant,
    )

    companion object {
        private const val CANDLE_COUNT: Long = 30
        private const val CHART_EXTRA_CANDLES: Long = 2
        private const val CATALOG_TTL_SECONDS: Long = 600
        private const val CANDLE_TTL_SECONDS: Long = 20
        private const val FAIL_COOLDOWN_SECONDS: Long = 30
        private val mapper: ObjectMapper = ObjectMapper()
            .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)

        fun euroPair(asset: String, page: CatalogPage): Pair<String, String>? =
            listedPair(asset, page, preferredQuotes = listOf("EUR"), fallbackOtherQuotes = false)

        /**
         * Prefers EUR, then USD/USDT/USDC/GBP, then any other listed crypto quote.
         */
        fun listedPair(
            asset: String,
            page: CatalogPage,
            preferredQuotes: List<String> = PREFERRED_QUOTES,
            fallbackOtherQuotes: Boolean = true,
        ): Pair<String, String>? {
            if (!page.complete) {
                return null
            }
            val pairs = page.rows.mapNotNull { row ->
                if (!row.assetClass.equals("Crypto", ignoreCase = true) || row.symbol.contains('.')) {
                    return@mapNotNull null
                }
                val quote = quoteSuffix(asset, row.symbol) ?: return@mapNotNull null
                Triple(row.symbol, row.instrumentId, quote)
            }
            for (wanted in preferredQuotes) {
                pickUnique(pairs.filter { it.third.equals(wanted, ignoreCase = true) })?.let { return it }
            }
            if (!fallbackOtherQuotes) {
                return null
            }
            val quoted = pairs.filter { it.third.isNotEmpty() }
            val leftovers = quoted.filter { pair ->
                preferredQuotes.none { it.equals(pair.third, ignoreCase = true) }
            }
            pickUnique(leftovers)?.let { return it }
            // eToro often lists crypto as bare tickers (BNB, TRX) without a quote suffix.
            return pickUnique(pairs.filter { it.third.isEmpty() })
        }

        private fun pickUnique(rows: List<Triple<String, String, String>>): Pair<String, String>? {
            val ids = rows.map { it.second }.distinct()
            if (ids.size != 1) {
                return null
            }
            return rows.first().first to ids.first()
        }

        private fun quoteSuffix(asset: String, symbol: String): String? {
            if (!symbol.startsWith(asset)) {
                return null
            }
            val rest = symbol.removePrefix(asset)
            if (rest.isEmpty()) {
                return ""
            }
            if (rest.length !in 3..4 || rest.any { !it.isLetter() }) {
                return null
            }
            return rest.uppercase()
        }

        private val PREFERRED_QUOTES: List<String> = listOf("EUR", "USD", "USDT", "USDC", "GBP")

        fun parseCandles(
            body: String,
            now: Instant,
            spec: CandleInterval.Spec = CandleInterval.require("FiveMinutes"),
        ): List<WhitelistCandle> {
            val root = try {
                mapper.readTree(body)
            } catch (_: Exception) {
                return emptyList()
            }
            if (!root.isObject) {
                return emptyList()
            }
            val interval = root.get("interval")?.takeIf { it.isTextual }?.asText()
            if (interval != null && interval != spec.name) {
                return emptyList()
            }
            val groups = root.get("candles") ?: return emptyList()
            if (!groups.isArray) {
                return emptyList()
            }
            val bars = mutableListOf<WhitelistCandle>()
            groups.forEach { group ->
                val rows = group.get("candles") ?: return@forEach
                if (!rows.isArray) {
                    return@forEach
                }
                rows.forEach { row -> candle(row, now, spec.barSeconds)?.let { bars += it } }
            }
            return bars.sortedBy { it.start }.distinctBy { it.start }
        }

        private fun candle(node: JsonNode, now: Instant, barSeconds: Long): WhitelistCandle? {
            if (!node.isObject) {
                return null
            }
            val startText = node.get("fromDate")?.takeIf { it.isTextual }?.asText() ?: return null
            val start = runCatching { Instant.parse(startText) }.getOrNull() ?: return null
            if (start.isAfter(now)) {
                return null
            }
            val open = price(node.get("open")) ?: return null
            val high = price(node.get("high")) ?: return null
            val low = price(node.get("low")) ?: return null
            val close = price(node.get("close")) ?: return null
            if (low.signum() < 0 || low > open || low > close || high < open || high < close) {
                return null
            }
            return WhitelistCandle(
                start = startText,
                open = open.toDouble(),
                high = high.toDouble(),
                low = low.toDouble(),
                close = close.toDouble(),
                forming = start.plusSeconds(barSeconds).isAfter(now),
            )
        }

        private fun price(node: JsonNode?): BigDecimal? {
            val value = when {
                node == null || node.isNull -> return null
                node.isNumber -> node.decimalValue()
                node.isTextual -> node.asText().trim().toBigDecimalOrNull() ?: return null
                else -> return null
            }
            return value.takeIf { it.signum() >= 0 }
        }

        private fun isRealId(id: String): Boolean = id.matches(Regex("[1-9][0-9]{0,9}"))

        private fun empty(
            ticker: String,
            reason: String,
            assetClass: String? = null,
            symbol: String? = null,
            instrumentId: String? = null,
        ) = WhitelistCard(
            ticker = ticker,
            symbol = symbol,
            instrumentId = instrumentId,
            reason = reason,
            candles = emptyList(),
            price = null,
            stale = false,
            quotedAt = null,
            assetClass = assetClass,
        )

        private fun read(transport: HttpGet, material: DemoKeyMaterial, uri: java.net.URI): String? {
            val response = try {
                transport.get(uri, material.headers())
            } catch (_: Exception) {
                return null
            }
            if (response.status != 200 || response.body.isBlank()) {
                return null
            }
            return response.body
        }

        private fun await(job: Future<Unit>) {
            try {
                job.get(12, TimeUnit.SECONDS)
            } catch (_: Exception) {
                job.cancel(true)
            }
        }
    }
}
