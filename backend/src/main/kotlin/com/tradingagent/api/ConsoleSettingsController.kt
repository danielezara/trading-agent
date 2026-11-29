package com.tradingagent.api

import com.tradingagent.modules.configuration.BudgetPolicy
import com.tradingagent.modules.configuration.CandleInterval
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.configuration.ConsoleRuntimeSettings
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.math.RoundingMode

@RestController
@RequestMapping("/api/v1/demo")
class ConsoleSettingsController(
    private val configurationService: ConfigurationService,
    private val consoleRuntimeSettings: ConsoleRuntimeSettings,
) {
    @GetMapping("/settings")
    fun get(response: HttpServletResponse): ConsoleSettingsResponse {
        response.setHeader("Cache-Control", "no-store")
        return currentSettings()
    }

    @PostMapping("/settings")
    fun update(@RequestBody body: ConsoleSettingsRequest, response: HttpServletResponse): ConsoleSettingsResponse {
        response.setHeader("Cache-Control", "no-store")
        val timeframe = body.timeframe?.trim().orEmpty()
        if (!CandleInterval.isAllowed(timeframe)) {
            throw IllegalArgumentException("timeframe non supportato")
        }
        val candleCount = body.candleCount
            ?: throw IllegalArgumentException("candle_count mancante")
        CandleInterval.requireCount(candleCount)
        val amount = body.budgetAmount?.let { runCatching { BigDecimal(it) }.getOrNull() }
            ?: throw IllegalArgumentException("budget non valido")
        if (amount.signum() <= 0 || amount.scale() > 2 || amount > BigDecimal("100000")) {
            throw IllegalArgumentException("budget fuori range")
        }
        val currency = body.budgetCurrency?.trim()?.uppercase().orEmpty().ifBlank { "EUR" }
        if (currency.length != 3 || !currency.all { it.isLetter() }) {
            throw IllegalArgumentException("valuta non valida")
        }
        val minor = amount.movePointRight(2).setScale(0, RoundingMode.UNNECESSARY).longValueExact()
        val amountText = amount.stripTrailingZeros().toPlainString()
        configurationService.applyConsole(
            author = "console",
            reason = "Aggiornamento timeframe/candele/budget dalla console Demo",
            budget = BudgetPolicy(
                baseCurrency = currency,
                assignedBudgetMinor = minor,
                cashBufferMinor = configurationService.active().budget.cashBufferMinor,
                maxPositions = configurationService.active().budget.maxPositions,
            ),
            timeframe = timeframe,
            candleCount = candleCount,
        )
        consoleRuntimeSettings.apply(
            timeframe = timeframe,
            count = candleCount,
            budgetAmount = amountText,
            budgetCurrency = currency,
        )
        return currentSettings()
    }

    private fun currentSettings(): ConsoleSettingsResponse {
        val active = configurationService.active()
        val minor = active.budget.assignedBudgetMinor
        val amount = if (minor == null) {
            null
        } else {
            BigDecimal.valueOf(minor).movePointLeft(2).stripTrailingZeros().toPlainString()
        }
        val interval = CandleInterval.require(active.parameters.breakout.timeframe)
        return ConsoleSettingsResponse(
            timeframe = interval.name,
            timeframeLabel = interval.label,
            barSeconds = interval.barSeconds,
            candleCount = consoleRuntimeSettings.candleCount(),
            budgetAmount = amount,
            budgetCurrency = active.budget.baseCurrency,
            entryLookback = active.parameters.breakout.entryLookback,
            exitLookback = active.parameters.breakout.exitLookback,
            summary = consoleRuntimeSettings.summary(),
            intervals = CandleInterval.ALLOWED.map {
                ConsoleIntervalOption(it.name, it.label, it.barSeconds, it.etoroDocumented)
            },
            candleCounts = CandleInterval.CANDLE_COUNTS,
        )
    }
}

data class ConsoleSettingsRequest(
    val timeframe: String? = null,
    val candleCount: Int? = null,
    val budgetAmount: String? = null,
    val budgetCurrency: String? = null,
)

data class ConsoleIntervalOption(
    val name: String,
    val label: String,
    val barSeconds: Long,
    val etoroDocumented: Boolean,
)

data class ConsoleSettingsResponse(
    val timeframe: String,
    val timeframeLabel: String,
    val barSeconds: Long,
    val candleCount: Int,
    val budgetAmount: String?,
    val budgetCurrency: String?,
    val entryLookback: Int,
    val exitLookback: Int,
    val summary: String,
    val intervals: List<ConsoleIntervalOption>,
    val candleCounts: List<Int>,
)
