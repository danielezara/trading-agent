package com.tradingagent.api

import com.tradingagent.modules.brokerread.CatalogInstrumentRow
import com.tradingagent.modules.brokerread.DemoKeyMaterial
import com.tradingagent.modules.brokerread.InstrumentCatalog
import com.tradingagent.modules.brokerread.InstrumentTypeRow
import com.tradingagent.modules.brokerread.JdkHttpGet
import com.tradingagent.modules.configuration.WatchlistEntry
import com.tradingagent.modules.configuration.WatchlistStore
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException

@RestController
@RequestMapping("/api/v1")
class WatchlistManageController(
    private val watchlistStore: WatchlistStore,
) {
    private val transport = JdkHttpGet.forCatalog()
    @Volatile private var typesCache: Pair<Long, List<InstrumentTypeRow>>? = null
    private val instrumentsCache = java.util.concurrent.ConcurrentHashMap<Int, Pair<Long, List<CatalogInstrumentRow>>>()

    @GetMapping("/watchlist")
    fun list(response: HttpServletResponse): List<WatchlistEntry> {
        response.setHeader("Cache-Control", "no-store")
        return watchlistStore.list()
    }

    @PostMapping("/watchlist", "/demo/watchlist")
    fun add(@RequestBody body: AddWatchlistRequest, response: HttpServletResponse): WatchlistEntry {
        response.setHeader("Cache-Control", "no-store")
        val id = body.instrumentId?.trim().orEmpty()
        val ticker = body.ticker?.trim().orEmpty()
        if (id.isBlank() || !id.matches(Regex("[1-9][0-9]{0,9}"))) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "instrumentId non valido")
        }
        if (ticker.isBlank()) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "ticker richiesto")
        }
        return try {
            watchlistStore.add(
                WatchlistEntry(
                    instrumentId = id,
                    ticker = ticker.uppercase(),
                    symbol = body.symbol?.trim()?.ifBlank { null },
                    assetClass = body.assetClass?.trim()?.ifBlank { "Crypto" } ?: "Crypto",
                    name = body.name?.trim()?.ifBlank { null },
                ),
            )
        } catch (ex: IllegalArgumentException) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, ex.message)
        }
    }

    @DeleteMapping("/watchlist/{id}", "/demo/watchlist/{id}")
    fun remove(@PathVariable id: String, response: HttpServletResponse): Map<String, Boolean> {
        response.setHeader("Cache-Control", "no-store")
        val removed = watchlistStore.remove(id)
        if (!removed) {
            throw ResponseStatusException(HttpStatus.NOT_FOUND, "non in whitelist")
        }
        return mapOf("removed" to true)
    }

    @GetMapping("/instrument-types")
    fun types(response: HttpServletResponse): List<InstrumentTypeRow> {
        response.setHeader("Cache-Control", "no-store")
        val cached = typesCache
        val now = System.currentTimeMillis()
        if (cached != null && now - cached.first < TYPES_TTL_MS) {
            return cached.second
        }
        val material = keysOrNull() ?: return cached?.second ?: FALLBACK_TYPES
        val fetched = try {
            getBody(material, InstrumentCatalog.typesUri(), softRateLimit = true)
        } catch (_: ResponseStatusException) {
            null
        }
        if (fetched != null) {
            val rows = InstrumentCatalog.parseTypes(fetched).ifEmpty { FALLBACK_TYPES }
            typesCache = now to rows
            return rows
        }
        return cached?.second ?: FALLBACK_TYPES
    }

    @GetMapping("/instruments")
    fun instruments(
        @RequestParam(required = false) typeId: Int?,
        @RequestParam(required = false) q: String?,
        response: HttpServletResponse,
    ): List<CatalogInstrumentRow> {
        response.setHeader("Cache-Control", "no-store")
        val material = keys()
        val query = q?.trim().orEmpty()
        if (query.isNotEmpty()) {
            if (query.length < 2) {
                throw ResponseStatusException(HttpStatus.BAD_REQUEST, "cerca con almeno 2 caratteri")
            }
            val variants = searchVariants(query)
            val found = linkedMapOf<String, CatalogInstrumentRow>()
            for (variant in variants) {
                softGet(material, InstrumentCatalog.searchBySymbolUri(variant))
                    ?.let { InstrumentCatalog.parseInstruments(it, typeId = null) }
                    ?.forEach { found.putIfAbsent(it.instrumentId, it) }
                if (found.isNotEmpty()) {
                    break
                }
            }
            if (found.isEmpty()) {
                for (variant in variants) {
                    softGet(material, InstrumentCatalog.searchByNameUri(variant))
                        ?.let { InstrumentCatalog.parseInstruments(it, typeId = null) }
                        ?.forEach { found.putIfAbsent(it.instrumentId, it) }
                    if (found.isNotEmpty()) {
                        break
                    }
                }
            }
            val rows = found.values.toList()
            if (typeId == null || typeId <= 0) {
                return rows
            }
            val typed = rows.filter { it.typeId == null || it.typeId == typeId || matchesTypeName(it.assetClass, typeId) }
            // Prefer type match, but don't hide a clear ticker hit (e.g. IB01.L under ETF).
            return typed.ifEmpty { rows }
        }
        if (typeId == null || typeId <= 0) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "typeId o q richiesto")
        }
        val now = System.currentTimeMillis()
        val hit = instrumentsCache[typeId]
        if (hit != null && now - hit.first < INSTRUMENTS_TTL_MS) {
            return hit.second
        }
        val body = softGet(material, InstrumentCatalog.instrumentsUri(typeId))
        if (body == null) {
            // Stale cache beats empty when eToro rate-limits the huge type dump.
            return hit?.second.orEmpty()
        }
        val rows = InstrumentCatalog.parseInstruments(body, typeId)
        instrumentsCache[typeId] = now to rows
        return rows
    }

    private fun keys(): DemoKeyMaterial =
        DemoKeyMaterial.fromEnvironment(System.getenv())
            ?: throw ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "chiavi Demo assenti")

    private fun keysOrNull(): DemoKeyMaterial? = DemoKeyMaterial.fromEnvironment(System.getenv())

    private fun softGet(material: DemoKeyMaterial, uri: java.net.URI): String? =
        try {
            getBody(material, uri, softRateLimit = true)
        } catch (_: ResponseStatusException) {
            null
        }

    private fun searchVariants(query: String): List<String> {
        val raw = query.trim()
        val noExchange = raw.substringBeforeLast('.').takeIf {
            raw.contains('.') && raw.substringAfterLast('.').length in 1..3
        }
        return listOfNotNull(raw, noExchange).distinct().filter { it.length >= 2 }
    }

    private fun matchesTypeName(assetClass: String, typeId: Int): Boolean {
        val wanted = when (typeId) {
            1 -> "forex"
            2 -> "commodity"
            4 -> "indices"
            5 -> "stocks"
            6 -> "etf"
            10 -> "crypto"
            else -> return true
        }
        return assetClass.contains(wanted, ignoreCase = true)
    }

    private fun getBody(material: DemoKeyMaterial, uri: java.net.URI, softRateLimit: Boolean = false): String? {
        val response = try {
            transport.get(uri, material.headers())
        } catch (_: Exception) {
            return null
        }
        if (response.status == 429) {
            if (softRateLimit) {
                return null
            }
            throw ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "eToro rate limit, riprova tra poco")
        }
        if (response.status != 200 || response.body.isBlank()) {
            return null
        }
        return response.body
    }

    companion object {
        val FALLBACK_TYPES: List<InstrumentTypeRow> = listOf(
            InstrumentTypeRow(10, "Crypto"),
            InstrumentTypeRow(6, "ETF"),
            InstrumentTypeRow(5, "Stocks"),
            InstrumentTypeRow(4, "Indices"),
            InstrumentTypeRow(2, "Commodity"),
            InstrumentTypeRow(1, "Forex"),
            InstrumentTypeRow(3, "CFD"),
            InstrumentTypeRow(7, "Bonds"),
        )
    }
}

data class AddWatchlistRequest(
    val instrumentId: String? = null,
    val ticker: String? = null,
    val symbol: String? = null,
    val assetClass: String? = null,
    val name: String? = null,
)

private const val TYPES_TTL_MS: Long = 30 * 60_000L
private const val INSTRUMENTS_TTL_MS: Long = 10 * 60_000L
