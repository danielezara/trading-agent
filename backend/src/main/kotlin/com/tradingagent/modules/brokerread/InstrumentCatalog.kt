package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class InstrumentTypeRow(
    val id: Int,
    val name: String,
)

data class CatalogInstrumentRow(
    val instrumentId: String,
    val symbol: String,
    val name: String,
    val assetClass: String,
    val typeId: Int?,
)

object InstrumentCatalog {
    private val mapper: ObjectMapper = ObjectMapper()
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)

    fun typesUri(): URI = URI.create("https://public-api.etoro.com/api/v1/market-data/instrument-types")

    fun instrumentsUri(typeId: Int, pageSize: Int = 50): URI {
        require(typeId > 0) { "type id must be positive" }
        require(pageSize in 1..100) { "page size out of range" }
        return URI.create(
            "https://public-api.etoro.com/api/v1/market-data/instruments?instrumentTypeIds=$typeId&pageSize=$pageSize",
        )
    }

    fun searchBySymbolUri(query: String, pageSize: Int = 30): URI {
        val q = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8)
        require(q.isNotEmpty()) { "query required" }
        return URI.create(
            "https://public-api.etoro.com/api/v1/market-data/search?pageSize=$pageSize&fields=instrumentId,displayname,symbolFull,internalSymbolFull,internalAssetClassName&internalSymbolFull=$q",
        )
    }

    fun searchByNameUri(query: String, pageSize: Int = 30): URI {
        val q = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8)
        require(q.isNotEmpty()) { "query required" }
        return URI.create(
            "https://public-api.etoro.com/api/v1/market-data/search?pageSize=$pageSize&fields=instrumentId,displayname,symbolFull,internalSymbolFull,internalAssetClassName&displayname=$q",
        )
    }

    fun parseTypes(body: String): List<InstrumentTypeRow> {
        val root = runCatching { mapper.readTree(body) }.getOrNull() ?: return emptyList()
        val arr = root.get("instrumentTypes") ?: return emptyList()
        if (!arr.isArray) {
            return emptyList()
        }
        return arr.mapNotNull { node ->
            val id = node.get("instrumentTypeID")?.takeIf { it.isIntegralNumber }?.asInt() ?: return@mapNotNull null
            val name = node.get("instrumentTypeDescription")?.takeIf { it.isTextual }?.asText()?.trim().orEmpty()
            if (name.isEmpty()) return@mapNotNull null
            InstrumentTypeRow(id, name)
        }
    }

    fun parseInstruments(body: String, typeId: Int? = null, limit: Int = BROWSE_LIMIT): List<CatalogInstrumentRow> {
        val root = runCatching { mapper.readTree(body) }.getOrNull() ?: return emptyList()
        val fromDisplay = root.get("instrumentDisplayDatas")
        val raw = when {
            fromDisplay != null && fromDisplay.isArray -> fromDisplay.mapNotNull { displayRow(it) }
            else -> {
                val items = root.get("items")
                if (items != null && items.isArray) items.mapNotNull { searchRow(it) } else emptyList()
            }
        }
        return raw.asSequence()
            .filter { row -> typeId == null || row.typeId == null || row.typeId == typeId }
            .filter { row -> usableSymbol(row.symbol) }
            .distinctBy { it.instrumentId }
            .take(limit.coerceIn(1, 200))
            .toList()
    }

    private fun displayRow(node: JsonNode): CatalogInstrumentRow? {
        val id = node.get("instrumentID")?.takeIf { it.isIntegralNumber }?.asInt()?.toString() ?: return null
        val symbol = node.get("symbolFull")?.takeIf { it.isTextual }?.asText()?.trim().orEmpty()
        val name = node.get("instrumentDisplayName")?.takeIf { it.isTextual }?.asText()?.trim().orEmpty()
        val typeId = node.get("instrumentTypeID")?.takeIf { it.isIntegralNumber }?.asInt()
        return CatalogInstrumentRow(
            instrumentId = id,
            symbol = symbol.ifBlank { name.ifBlank { id } },
            name = name.ifBlank { symbol.ifBlank { id } },
            assetClass = typeName(typeId),
            typeId = typeId,
        )
    }

    private fun searchRow(node: JsonNode): CatalogInstrumentRow? {
        val id = node.get("instrumentId")?.takeIf { it.isIntegralNumber }?.asInt()?.toString()
            ?: node.get("instrumentID")?.takeIf { it.isIntegralNumber }?.asInt()?.toString()
            ?: return null
        val symbol = node.get("symbolFull")?.takeIf { it.isTextual }?.asText()?.trim()
            ?: node.get("internalSymbolFull")?.takeIf { it.isTextual }?.asText()?.trim()
            ?: ""
        val name = node.get("displayname")?.takeIf { it.isTextual }?.asText()?.trim()
            ?: node.get("instrumentDisplayName")?.takeIf { it.isTextual }?.asText()?.trim()
            ?: symbol
        val asset = node.get("internalAssetClassName")?.takeIf { it.isTextual }?.asText()?.trim().orEmpty()
        return CatalogInstrumentRow(
            instrumentId = id,
            symbol = symbol.ifBlank { name.ifBlank { id } },
            name = name.ifBlank { symbol },
            assetClass = asset.ifBlank { "Other" },
            typeId = null,
        )
    }

    private fun usableSymbol(symbol: String): Boolean {
        val s = symbol.trim()
        if (s.isEmpty()) return false
        if (s.startsWith("Drm.", ignoreCase = true)) return false
        // Keep exchange suffixes (IB01.L, BRK.B); drop dated futures (BTC.JAN26) and spot-quoted contracts.
        if (FUTURE_SUFFIX.containsMatchIn(s)) return false
        if (s.contains(".SPOT", ignoreCase = true)) return false
        return true
    }

    private val FUTURE_SUFFIX: Regex =
        Regex("""\.(JAN|FEB|MAR|APR|MAY|JUN|JUL|AUG|SEP|OCT|NOV|DEC)\d{2}$""", RegexOption.IGNORE_CASE)

    private fun typeName(typeId: Int?): String = when (typeId) {
        1 -> "Forex"
        2 -> "Commodity"
        4 -> "Indices"
        5 -> "Stocks"
        6 -> "ETF"
        10 -> "Crypto"
        else -> "Other"
    }

    const val BROWSE_LIMIT: Int = 80
}
