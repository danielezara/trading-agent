package com.tradingagent.modules.configuration

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList

data class WatchlistEntry(
    val instrumentId: String,
    val ticker: String,
    val symbol: String? = null,
    val assetClass: String = "Crypto",
    val name: String? = null,
)

class WatchlistStore(
    private val file: Path = Path.of("data", "watchlist.json"),
    private val mapper: ObjectMapper = jacksonObjectMapper()
        .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false),
) {
    private val rows = CopyOnWriteArrayList<WatchlistEntry>()

    init {
        load()
        if (rows.isEmpty()) {
            SpotSelection.FIXED_ASSETS.forEach { ticker ->
                rows += WatchlistEntry(
                    instrumentId = "pending:$ticker",
                    ticker = ticker,
                    symbol = null,
                    assetClass = "Crypto",
                    name = ticker,
                )
            }
            persist()
        }
    }

    fun list(): List<WatchlistEntry> = rows.toList()

    fun tickers(): List<String> = rows.map { it.ticker }.distinct()

    fun instrumentIds(): Set<String> =
        rows.map { it.instrumentId }.filter { it.isNotBlank() && !it.startsWith("pending:") }.toSet()

    fun add(entry: WatchlistEntry): WatchlistEntry {
        require(entry.instrumentId.isNotBlank()) { "instrumentId richiesto" }
        require(entry.ticker.isNotBlank()) { "ticker richiesto" }
        require(rows.size < MAX_ENTRIES) { "whitelist piena (max $MAX_ENTRIES)" }
        rows.removeIf { it.instrumentId == entry.instrumentId || it.ticker.equals(entry.ticker, ignoreCase = true) }
        val clean = entry.copy(
            instrumentId = entry.instrumentId.trim(),
            ticker = entry.ticker.trim().uppercase(),
            symbol = entry.symbol?.trim()?.ifBlank { null },
            assetClass = entry.assetClass.trim().ifBlank { "Crypto" },
            name = entry.name?.trim()?.ifBlank { null },
        )
        rows += clean
        persist()
        return clean
    }

    fun remove(instrumentId: String): Boolean {
        val removed = rows.removeIf { it.instrumentId == instrumentId || it.ticker.equals(instrumentId, ignoreCase = true) }
        if (removed) {
            persist()
        }
        return removed
    }

    fun resolvePending(ticker: String, instrumentId: String, symbol: String?) {
        val idx = rows.indexOfFirst { it.ticker.equals(ticker, ignoreCase = true) }
        if (idx < 0) {
            return
        }
        val current = rows[idx]
        if (!current.instrumentId.startsWith("pending:") && current.instrumentId.isNotBlank()) {
            return
        }
        rows[idx] = current.copy(instrumentId = instrumentId, symbol = symbol ?: current.symbol)
        persist()
    }

    private fun load() {
        if (!Files.isRegularFile(file)) {
            return
        }
        runCatching {
            val loaded = mapper.readValue<List<WatchlistEntry>>(Files.readString(file))
            rows.clear()
            rows.addAll(loaded.filter { it.ticker.isNotBlank() }.take(MAX_ENTRIES))
        }
    }

    private fun persist() {
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(file, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(rows.toList()))
        }
    }

    companion object {
        const val MAX_ENTRIES: Int = 24
    }
}
