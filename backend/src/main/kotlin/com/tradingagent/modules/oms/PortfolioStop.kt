package com.tradingagent.modules.oms

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Stop di portafoglio: se il PnL aggregato (minor units, valuta budget) scende sotto la soglia,
 * arma il kill switch. Soglia persistita su file.
 */
class PortfolioStop(
    private val killSwitch: KillSwitch,
    private val file: Path = Path.of("data", "portfolio-stop.json"),
    private val mapper: ObjectMapper = jacksonObjectMapper(),
) {
    private val thresholdMinor = AtomicLong(0) // 0 = disattivo; valore negativo es. -5000 = -50.00
    private val tripped = AtomicBoolean(false)

    init {
        load()
    }

    fun thresholdMinor(): Long = thresholdMinor.get()

    fun tripped(): Boolean = tripped.get()

    fun active(): Boolean = thresholdMinor.get() < 0

    fun setThresholdMinor(minor: Long) {
        require(minor <= 0) { "la soglia di stop deve essere 0 (off) o negativa" }
        thresholdMinor.set(minor)
        if (minor == 0L) {
            tripped.set(false)
        }
        persist()
    }

    /** @return true se lo stop è scattato in questa chiamata */
    fun evaluate(aggregatePnlMinor: Long): Boolean {
        val stop = thresholdMinor.get()
        if (stop >= 0) {
            return false
        }
        if (aggregatePnlMinor > stop) {
            return false
        }
        if (tripped.compareAndSet(false, true)) {
            killSwitch.engage()
            persist()
            return true
        }
        return false
    }

    fun resetTrip() {
        tripped.set(false)
        persist()
    }

    private fun load() {
        if (!Files.isRegularFile(file)) {
            return
        }
        runCatching {
            val raw = mapper.readValue<Map<String, Any?>>(Files.readString(file))
            val thr = (raw["threshold_minor"] as? Number)?.toLong() ?: 0L
            val trip = raw["tripped"] as? Boolean ?: false
            thresholdMinor.set(thr.coerceAtMost(0))
            tripped.set(trip && thr < 0)
            if (tripped.get()) {
                killSwitch.engage()
            }
        }
    }

    private fun persist() {
        runCatching {
            Files.createDirectories(file.parent)
            val body = mapper.writerWithDefaultPrettyPrinter().writeValueAsString(
                mapOf(
                    "threshold_minor" to thresholdMinor.get(),
                    "tripped" to tripped.get(),
                ),
            )
            Files.writeString(file, body)
        }
    }
}
