package com.tradingagent.api

import com.tradingagent.kernel.Money
import com.tradingagent.modules.brokerread.ClosedTradeRead
import com.tradingagent.modules.brokerread.DemoInstrumentNameRead
import com.tradingagent.modules.brokerread.DemoKeyMaterial
import com.tradingagent.modules.brokerread.DemoOperationJournal
import com.tradingagent.modules.brokerread.DemoPortfolioRead
import com.tradingagent.modules.brokerread.DemoReportedRateRead
import com.tradingagent.modules.brokerread.JdkHttpGet
import com.tradingagent.modules.brokerread.OperationAction
import com.tradingagent.modules.brokerread.OperationSource
import com.tradingagent.modules.brokerread.ReadOutcome
import com.tradingagent.modules.brokerread.WhitelistMarketData
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.decision.ProgramPositions
import com.tradingagent.modules.notify.TradeAlert
import com.tradingagent.modules.oms.PortfolioStop
import com.tradingagent.modules.strategy.PayloadRate
import com.tradingagent.modules.strategy.TradingAmount
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant
import java.util.concurrent.atomic.AtomicReference

@RestController
@RequestMapping("/api/v1/demo")
class BotPortfolioController(
    private val whitelist: WhitelistMarketData,
    private val configurationService: ConfigurationService,
    private val programPositions: ProgramPositions,
    private val journal: DemoOperationJournal,
    private val closedTrades: ClosedTradeRead,
    private val portfolioStop: PortfolioStop,
    private val tradeAlert: TradeAlert,
) {
    private val transport = JdkHttpGet()
    private val names = DemoInstrumentNameRead(
        keys = { DemoKeyMaterial.fromEnvironment(System.getenv()) },
        transport = transport,
    )
    private val rates = DemoReportedRateRead(
        keys = { DemoKeyMaterial.fromEnvironment(System.getenv()) },
        transport = transport,
    )
    private val lastGood = AtomicReference<BotPortfolioResponse?>(null)
    private val cache = AtomicReference<CachedPortfolio?>(null)
    private val realizedCache = AtomicReference<CachedRealized?>(null)

    @GetMapping("/bot-portfolio")
    fun botPortfolio(
        response: HttpServletResponse,
        @RequestParam(name = "fresh", defaultValue = "false") fresh: Boolean,
    ): BotPortfolioResponse {
        response.setHeader("Cache-Control", "no-store")
        if (!fresh) {
            cache.get()?.takeIf { it.fresh() }?.let { return it.body }
        } else {
            cache.set(null)
        }

        whitelist.snapshot()
        val allowed = whitelist.instrumentIds()
        val material = DemoKeyMaterial.fromEnvironment(System.getenv())
            ?: return empty("KEYS_MISSING")
        val outcome = when (
            val pnl = DemoPortfolioRead.execute(transport, material, endpoint = DemoPortfolioRead.PNL_ENDPOINT)
        ) {
            is ReadOutcome.Pass -> pnl
            else -> DemoPortfolioRead.execute(transport, material, endpoint = DemoPortfolioRead.ENDPOINT)
        }
        if (outcome !is ReadOutcome.Pass) {
            val error = when (outcome) {
                is ReadOutcome.Failed -> outcome.errorClass
                is ReadOutcome.Unverified -> outcome.errorClass
                else -> "UNAVAILABLE"
            }
            lastGood.get()?.let { good ->
                return good.copy(error = error)
            }
            return empty(error)
        }
        val owned = programPositions.ids()
        val bot = outcome.account.positions.orEmpty()
            .filter { it.instrumentId in allowed && it.instrumentId in owned }
        val nameMap = names.read(bot.map { it.instrumentId }).orEmpty()
        val rows = bot.map { ConsolePositionRow.from(it, nameMap[it.instrumentId]) }
        val valueMinor = bot.mapNotNull { it.value?.minorUnits }.sum()
        val currency = bot.firstNotNullOfOrNull { it.value?.currency } ?: "USD"
        val unrealizedUsd = when {
            rows.isEmpty() -> 0L
            else -> rows.mapNotNull { it.pnlMinor }.sum()
        }
        val realizedUsd = realizedBotPnlMinorCached()
        val totalUsd = realizedUsd + unrealizedUsd
        val budgetCurrency = configurationService.active().budget.baseCurrency ?: "EUR"
        val baseMinor = configurationService.active().budget.assignedBudgetMinor
        val displayCurrency = budgetCurrency
        val eurUsd = eurUsdRate()
        val realizedDisp = toBudgetMinor(realizedUsd, currency, budgetCurrency, eurUsd)
        val unrealizedDisp = toBudgetMinor(unrealizedUsd, currency, budgetCurrency, eurUsd)
        val totalDisp = realizedDisp + unrealizedDisp
        if (portfolioStop.evaluate(totalDisp)) {
            tradeAlert.send("STOP PORTAFOGLIO · PnL $totalDisp (soglia ${portfolioStop.thresholdMinor()}) · kill switch ON")
        }
        val botValue = if (bot.any { it.value != null }) {
            val valueDisp = toBudgetMinor(valueMinor, currency, budgetCurrency, eurUsd)
            ConsoleController.formatMoney(Money(valueDisp, displayCurrency))
        } else {
            "0 $displayCurrency"
        }
        val body = BotPortfolioResponse(
            connected = true,
            assignedBudget = formatBudget(),
            botValue = botValue,
            portfolioReturn = ConsoleController.formatReturn(totalDisp, baseMinor, displayCurrency),
            realizedReturn = ConsoleController.formatReturn(realizedDisp, baseMinor, displayCurrency),
            unrealizedReturn = ConsoleController.formatReturn(unrealizedDisp, baseMinor, displayCurrency),
            positions = rows.map {
                BotPositionDto(
                    positionId = it.positionId,
                    instrumentId = it.instrumentId,
                    name = it.name,
                    quantity = it.quantity,
                    amount = it.amount,
                    pnl = it.pnl,
                )
            },
            error = null,
        )
        lastGood.set(body)
        cache.set(CachedPortfolio(body, System.currentTimeMillis()))
        return body
    }

    private fun empty(error: String): BotPortfolioResponse {
        val budgetCurrency = configurationService.active().budget.baseCurrency ?: "EUR"
        val base = configurationService.active().budget.assignedBudgetMinor
        val realized = realizedCache.get()?.minor ?: 0L
        val eurUsd = eurUsdRate()
        val realizedDisp = toBudgetMinor(realized, "USD", budgetCurrency, eurUsd)
        return BotPortfolioResponse(
            connected = false,
            assignedBudget = formatBudget(),
            botValue = "0 $budgetCurrency",
            portfolioReturn = ConsoleController.formatReturn(realizedDisp, base, budgetCurrency),
            realizedReturn = ConsoleController.formatReturn(realizedDisp, base, budgetCurrency),
            unrealizedReturn = ConsoleController.formatReturn(0L, base, budgetCurrency),
            positions = emptyList(),
            error = error,
        )
    }

    private fun eurUsdRate(): BigDecimal? {
        val list = runCatching { rates.load() }.getOrNull().orEmpty()
        val payload = list.map { PayloadRate(it.currency, it.displayCurrency, it.rate) }
        val usdFor100Eur = TradingAmount.usd(10_000, payload) ?: return null
        return usdFor100Eur.divide(BigDecimal("100"), 8, RoundingMode.HALF_UP)
            .takeIf { it.signum() > 0 }
    }

    private fun toBudgetMinor(
        amountMinor: Long,
        fromCurrency: String,
        budgetCurrency: String,
        eurUsd: BigDecimal?,
    ): Long {
        if (fromCurrency.equals(budgetCurrency, ignoreCase = true)) {
            return amountMinor
        }
        if (fromCurrency.equals("USD", ignoreCase = true) && budgetCurrency.equals("EUR", ignoreCase = true)) {
            val rate = eurUsd ?: return amountMinor
            return BigDecimal.valueOf(amountMinor)
                .divide(rate, 0, RoundingMode.HALF_UP)
                .longValueExact()
        }
        return amountMinor
    }

    private fun formatBudget(): String {
        val budget = configurationService.active().budget
        val minor = budget.assignedBudgetMinor ?: return "—"
        return ConsoleController.formatMoney(Money(minor, budget.baseCurrency ?: "EUR"))
    }

    private fun realizedBotPnlMinorCached(): Long {
        realizedCache.get()?.takeIf { it.fresh() }?.let { return it.minor }
        val minor = realizedBotPnlMinor()
        realizedCache.set(CachedRealized(minor, System.currentTimeMillis()))
        return minor
    }

    /** Sum net profit of bot closes matched to eToro closed-trade history. */
    private fun realizedBotPnlMinor(): Long {
        val closed = closedTrades.read(Instant.now()).orEmpty()
        val byPosition = closed.associateBy { it.positionId }
        return journal.list()
            .filter {
                it.action == OperationAction.CLOSE &&
                    it.source == OperationSource.BOT &&
                    it.status == "ACCEPTED"
            }
            .mapNotNull { row ->
                val fromRow = parsePnlMinor(row.pnl)
                if (fromRow != null) {
                    return@mapNotNull fromRow
                }
                val profit = row.positionId?.let { byPosition[it]?.netProfit } ?: return@mapNotNull null
                parsePnlMinor(profit)
            }
            .sum()
    }

    private fun parsePnlMinor(raw: String?): Long? {
        if (raw.isNullOrBlank() || raw == "—") {
            return null
        }
        val token = raw.trim().substringBefore(" ").trim()
        val value = token.toBigDecimalOrNull() ?: return null
        return value.movePointRight(2).setScale(0, RoundingMode.HALF_UP).longValueExact()
    }

    private data class CachedPortfolio(
        val body: BotPortfolioResponse,
        val atMs: Long,
    ) {
        fun fresh(now: Long = System.currentTimeMillis()) = now - atMs < CACHE_MS
    }

    private data class CachedRealized(
        val minor: Long,
        val atMs: Long,
    ) {
        fun fresh(now: Long = System.currentTimeMillis()) = now - atMs < REALIZED_CACHE_MS
    }

    companion object {
        private const val CACHE_MS = 1_000L
        private const val REALIZED_CACHE_MS = 30_000L
    }
}

data class BotPositionDto(
    val positionId: String?,
    val instrumentId: String,
    val name: String,
    val quantity: String?,
    val amount: String,
    val pnl: String,
)

data class BotPortfolioResponse(
    val connected: Boolean,
    val assignedBudget: String,
    val botValue: String,
    val portfolioReturn: String,
    val realizedReturn: String,
    val unrealizedReturn: String,
    val positions: List<BotPositionDto>,
    val error: String?,
)
