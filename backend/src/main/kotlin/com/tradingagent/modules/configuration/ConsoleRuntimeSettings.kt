package com.tradingagent.modules.configuration

import org.slf4j.LoggerFactory
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Live Demo-console knobs (candle count + last applied labels for the monitor).
 */
class ConsoleRuntimeSettings(
    initialCount: Int = 20,
) {
    private val candleCount = AtomicInteger(CandleInterval.requireCount(initialCount))
    private val lastSummary = AtomicReference("—")

    fun candleCount(): Int = candleCount.get()

    fun summary(): String = lastSummary.get()

    fun apply(timeframe: String, count: Int, budgetAmount: String, budgetCurrency: String): String {
        val interval = CandleInterval.require(timeframe)
        val candles = CandleInterval.requireCount(count)
        candleCount.set(candles)
        val note = if (interval.etoroDocumented) "documentato eToro" else "test (può essere rifiutato da eToro)"
        val text = listOf(
            "timeframe=${interval.name}",
            "label=${interval.label}",
            "bar_seconds=${interval.barSeconds}",
            "candle_count=$candles",
            "budget=$budgetAmount $budgetCurrency",
            "api=$note",
        ).joinToString(" · ")
        lastSummary.set(text)
        log.info("console_settings {}", text)
        return text
    }

    private companion object {
        val log = LoggerFactory.getLogger(ConsoleRuntimeSettings::class.java)
    }
}
