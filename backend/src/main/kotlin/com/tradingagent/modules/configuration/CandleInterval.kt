package com.tradingagent.modules.configuration

/**
 * Candle intervals offered by the Demo console.
 *
 * eToro documents: OneMinute, FiveMinutes, TenMinutes, FifteenMinutes, ThirtyMinutes, …
 * ThirtySeconds / TwentyMinutes are included for testing; the broker may reject them.
 */
object CandleInterval {
    data class Spec(
        val name: String,
        val barSeconds: Long,
        val label: String,
        val etoroDocumented: Boolean,
    )

    val ALLOWED: List<Spec> = listOf(
        Spec("ThirtySeconds", 30, "30 secondi", etoroDocumented = false),
        Spec("OneMinute", 60, "1 minuto", etoroDocumented = true),
        Spec("FiveMinutes", 300, "5 minuti", etoroDocumented = true),
        Spec("TenMinutes", 600, "10 minuti", etoroDocumented = true),
        Spec("FifteenMinutes", 900, "15 minuti", etoroDocumented = true),
        Spec("TwentyMinutes", 1_200, "20 minuti", etoroDocumented = false),
    )

    val CANDLE_COUNTS: List<Int> = listOf(5, 10, 15, 20)

    fun require(name: String): Spec {
        val trimmed = name.trim()
        return ALLOWED.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: throw IllegalArgumentException("timeframe non supportato: $name")
    }

    fun isAllowed(name: String): Boolean =
        ALLOWED.any { it.name.equals(name.trim(), ignoreCase = true) }

    fun requireCount(count: Int): Int {
        require(count in CANDLE_COUNTS) { "numero candele non supportato: $count" }
        return count
    }
}
