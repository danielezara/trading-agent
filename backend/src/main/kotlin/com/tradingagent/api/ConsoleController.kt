package com.tradingagent.api

import com.tradingagent.config.DemoKeySlot
import com.tradingagent.kernel.Money
import com.tradingagent.modules.brokerread.ObservedPosition
import com.tradingagent.modules.brokerread.WhitelistMarketData
import com.tradingagent.modules.configuration.CandleInterval
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.configuration.ConsoleRuntimeSettings
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.readmodel.DashboardReadModel
import org.springframework.stereotype.Controller
import org.springframework.ui.Model
import org.springframework.web.bind.annotation.GetMapping
import java.math.BigDecimal
import java.math.RoundingMode

@Controller
class ConsoleController(
    private val readModel: DashboardReadModel,
    private val killSwitch: KillSwitch,
    private val whitelist: WhitelistMarketData,
    private val configurationService: ConfigurationService,
    private val consoleRuntimeSettings: ConsoleRuntimeSettings,
) {
    @GetMapping("/", "/console")
    fun home(model: Model): String {
        val portfolio = readModel.portfolio()
        val keys = DemoKeySlot.fromEnvironment(System.getenv())
        val names = portfolio.instrumentNames.orEmpty()
        val cards = whitelist.snapshot()
        val allowed = whitelist.instrumentIds()
        val active = configurationService.active()
        val interval = CandleInterval.require(active.parameters.breakout.timeframe)
        val budgetMinor = active.budget.assignedBudgetMinor
        val budgetAmount = if (budgetMinor == null) {
            ""
        } else {
            BigDecimal.valueOf(budgetMinor).movePointLeft(2).stripTrailingZeros().toPlainString()
        }
        if (consoleRuntimeSettings.summary() == "—") {
            consoleRuntimeSettings.apply(
                timeframe = interval.name,
                count = consoleRuntimeSettings.candleCount(),
                budgetAmount = budgetAmount.ifBlank { "—" },
                budgetCurrency = active.budget.baseCurrency ?: "EUR",
            )
        }
        // Only bot-universe positions: instruments from the crypto whitelist.
        val botPositions = portfolio.positions.orEmpty().filter { it.instrumentId in allowed }
        val rows = botPositions.map { position ->
            ConsolePositionRow.from(position, names[position.instrumentId])
        }
        val investedMinor = rows.mapNotNull { it.costMinor }.sum()
        val valueMinor = botPositions.mapNotNull { it.value?.minorUnits }.sum()
        val valueCurrency = botPositions.firstNotNullOfOrNull { it.value?.currency } ?: "USD"
        val pnlMinor = rows.mapNotNull { it.pnlMinor }.takeIf { it.isNotEmpty() && it.size == rows.size }?.sum()
        val botValue = if (botPositions.any { it.value != null }) {
            Money(valueMinor, valueCurrency)
        } else {
            null
        }
        model.addAttribute("keysReady", keys.complete())
        model.addAttribute("killSwitch", killSwitch.armed())
        model.addAttribute("operationalState", portfolio.operationalState.wire)
        model.addAttribute("connected", portfolio.brokerConnected)
        model.addAttribute("positions", rows)
        model.addAttribute("brokerCash", formatMoney(portfolio.brokerCash))
        model.addAttribute("cashBalances", portfolio.cashBalances.orEmpty())
        model.addAttribute("assignedBudget", formatMoney(portfolio.assignedBudget))
        model.addAttribute("botValue", formatMoney(botValue))
        model.addAttribute(
            "portfolioReturn",
            formatReturn(
                pnlMinor = pnlMinor,
                baseMinor = investedMinor.takeIf { it > 0 } ?: portfolio.assignedBudget?.minorUnits,
                currency = valueCurrency,
            ),
        )
        model.addAttribute("holdings", rows)
        model.addAttribute(
            "whitelistChoices",
            cards.filter { !it.instrumentId.isNullOrBlank() },
        )
        model.addAttribute("candleIntervals", CandleInterval.ALLOWED)
        model.addAttribute("candleCounts", CandleInterval.CANDLE_COUNTS)
        model.addAttribute("selectedTimeframe", interval.name)
        model.addAttribute("selectedCandleCount", consoleRuntimeSettings.candleCount())
        model.addAttribute("budgetAmountInput", budgetAmount)
        model.addAttribute("budgetCurrencyInput", active.budget.baseCurrency ?: "EUR")
        model.addAttribute("settingsSummary", consoleRuntimeSettings.summary())
        model.addAttribute("selectedTimeframeLabel", interval.label)
        model.addAttribute("selectedBarSeconds", interval.barSeconds)
        model.addAttribute("entryLookback", active.parameters.breakout.entryLookback)
        model.addAttribute("exitLookback", active.parameters.breakout.exitLookback)
        return "console"
    }

    companion object {
        fun formatMoney(money: Money?): String {
            if (money == null) {
                return "—"
            }
            val major = BigDecimal.valueOf(money.minorUnits).movePointLeft(2).stripTrailingZeros().toPlainString()
            return "$major ${money.currency}"
        }

        fun formatReturn(pnlMinor: Long?, baseMinor: Long?, currency: String): String {
            if (pnlMinor == null) {
                return "—"
            }
            val absolute = formatMoney(Money(pnlMinor, currency))
            if (baseMinor == null || baseMinor == 0L) {
                return absolute
            }
            val percent = BigDecimal.valueOf(pnlMinor)
                .multiply(BigDecimal("100"))
                .divide(BigDecimal.valueOf(baseMinor), 2, RoundingMode.HALF_UP)
                .stripTrailingZeros()
                .toPlainString()
            return "$absolute ($percent%)"
        }
    }
}

data class ConsolePositionRow(
    val positionId: String?,
    val instrumentId: String,
    val name: String,
    val quantity: String?,
    val amount: String,
    val pnl: String,
    val costMinor: Long?,
    val pnlMinor: Long?,
) {
    companion object {
        fun from(position: ObservedPosition, displayName: String?): ConsolePositionRow {
            val currency = position.value?.currency ?: "USD"
            val cost = position.initialDollarsMinor
            val value = position.value?.minorUnits
            val pnlMinor = position.unrealizedPnlMinor
                ?: if (value != null && cost != null) value - cost else null
            return ConsolePositionRow(
                positionId = position.positionId,
                instrumentId = position.instrumentId,
                name = displayName?.takeIf { it.isNotBlank() } ?: "Instrument #${position.instrumentId}",
                quantity = position.quantity,
                amount = ConsoleController.formatMoney(position.value),
                pnl = ConsoleController.formatReturn(pnlMinor, cost, currency),
                costMinor = cost,
                pnlMinor = pnlMinor,
            )
        }
    }
}
