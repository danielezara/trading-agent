package com.tradingagent.api

import com.tradingagent.modules.brokerread.DemoInstrumentNameRead
import com.tradingagent.modules.brokerread.DemoKeyMaterial
import com.tradingagent.modules.brokerread.DemoClosedBars
import com.tradingagent.modules.brokerread.JdkHttpGet
import com.tradingagent.modules.brokerread.ObservedBar
import com.tradingagent.modules.brokerread.WhitelistMarketData
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.decision.DecisionCycle
import com.tradingagent.modules.decision.ProgramPositions
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.oms.PortfolioStop
import com.tradingagent.modules.strategy.BreakoutBar
import com.tradingagent.modules.strategy.BreakoutPaperReport
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Instant

@RestController
@RequestMapping("/api/v1/demo")
class BotControlController(
    private val killSwitch: KillSwitch,
    private val portfolioStop: PortfolioStop,
    private val decisionCycle: DecisionCycle,
    private val programPositions: ProgramPositions,
    private val configurationService: ConfigurationService,
    private val whitelist: WhitelistMarketData,
) {
    private val transport = JdkHttpGet()
    private val names = DemoInstrumentNameRead(
        keys = { DemoKeyMaterial.fromEnvironment(System.getenv()) },
        transport = transport,
    )

    @GetMapping("/bot-status")
    fun botStatus(response: HttpServletResponse): BotStatusResponse {
        response.setHeader("Cache-Control", "no-store")
        val breakout = configurationService.active().parameters.breakout
        val latest = runCatching { decisionCycle.latest() }.getOrNull()
        val rule = latest?.rule
        val blocked = killSwitch.armed() || portfolioStop.tripped()
        val ownedIds = programPositions.ids().toList()
        val nameMap = names.read((ownedIds + listOfNotNull(rule?.instrumentId)).distinct()).orEmpty()
        val instrumentLabel = { id: String? ->
            if (id.isNullOrBlank()) "—" else nameMap[id] ?: "strumento #$id"
        }
        val active = !killSwitch.armed() && !portfolioStop.tripped()
        val headline = when {
            !active -> "BOT FERMO"
            rule?.action == "ENTER" -> "BOT ATTIVO · sta aprendo"
            rule?.action == "EXIT" -> "BOT ATTIVO · sta chiudendo"
            else -> "BOT ATTIVO · in ascolto"
        }
        val summary = when {
            killSwitch.armed() && portfolioStop.tripped() ->
                "Trading bloccato: hai premuto STOP e lo stop di perdita è scattato."
            killSwitch.armed() ->
                "Trading bloccato: hai premuto STOP. Premi «Riprendi bot» per riattivarlo."
            portfolioStop.tripped() ->
                "Trading bloccato: perdita oltre la soglia di stop. Premi «Riprendi bot» dopo aver controllato."
            rule?.action == "ENTER" ->
                "Segnale di acquisto su ${instrumentLabel(rule.instrumentId)} (breakout al rialzo)."
            rule?.action == "EXIT" ->
                "Segnale di vendita su ${instrumentLabel(rule.instrumentId)}."
            rule?.action == "NO-TRADE" -> humanRuleReason(rule.reason, instrumentLabel(rule.instrumentId))
            else -> "Il bot guarda i grafici e aspetta un breakout sulla whitelist."
        }
        val ownedLabel = if (ownedIds.isEmpty()) {
            "Nessuna posizione aperta dal bot"
        } else {
            "Aperte dal bot: " + ownedIds.joinToString(", ") { instrumentLabel(it) }
        }
        return BotStatusResponse(
            killSwitch = killSwitch.armed(),
            portfolioStopActive = portfolioStop.active(),
            portfolioStopTripped = portfolioStop.tripped(),
            portfolioStopThreshold = formatMinor(portfolioStop.thresholdMinor(), "EUR"),
            maxPositions = breakout.maxPositions,
            openPositions = programPositions.count(),
            maxExposure = formatMinor(breakout.maxExposureMinor, "USD"),
            invested = formatMinor(programPositions.investedMinor(), "USD"),
            positionSize = formatMinor(breakout.positionSizeMinor, "USD"),
            entriesBlocked = blocked,
            lastAction = plainAction(rule?.action),
            lastReason = rule?.reason ?: "—",
            lastInstrument = instrumentLabel(rule?.instrumentId),
            whyNoTrade = summary,
            entryLoop = decisionCycle.entryLoop,
            alertsConfigured = !System.getenv("TELEGRAM_BOT_TOKEN").isNullOrBlank() &&
                !System.getenv("TELEGRAM_CHAT_ID").isNullOrBlank(),
            headline = headline,
            summary = summary,
            ownedLabel = ownedLabel,
            roomLabel = "Può tenere fino a ${breakout.maxPositions} posizioni · ora ${programPositions.count()} · " +
                "ogni ingresso circa ${formatMinor(breakout.positionSizeMinor, "USD")} · " +
                "tetto ${formatMinor(breakout.maxExposureMinor, "USD")} (usati ${formatMinor(programPositions.investedMinor(), "USD")})",
            stopLabel = when {
                !portfolioStop.active() -> "Nessuno stop di perdita impostato"
                portfolioStop.tripped() -> "Stop attivo a ${formatMinor(portfolioStop.thresholdMinor(), "EUR")} · SCATTATO"
                else -> "Stop di perdita a ${formatMinor(portfolioStop.thresholdMinor(), "EUR")} (se il rendimento aggregato scende sotto, il bot si ferma)"
            },
            active = active,
            activeLabel = if (active) {
                "Sì: il bot può aprire e chiudere da solo"
            } else {
                "No: il bot non opera finché non premi «Riprendi bot»"
            },
        )
    }

    @PostMapping("/kill-switch")
    fun killSwitch(@RequestBody body: KillSwitchRequest): Map<String, Any?> {
        if (body.armed) {
            killSwitch.engage()
        } else {
            killSwitch.reset()
            portfolioStop.resetTrip()
        }
        return mapOf(
            "armed" to killSwitch.armed(),
            "portfolio_stop_tripped" to portfolioStop.tripped(),
        )
    }

    @PostMapping("/portfolio-stop")
    fun portfolioStop(@RequestBody body: PortfolioStopRequest): Map<String, Any?> {
        val minor = body.thresholdAmount
            ?.toBigDecimalOrNull()
            ?.movePointRight(2)
            ?.setScale(0, RoundingMode.HALF_UP)
            ?.longValueExact()
            ?: 0L
        require(minor <= 0) { "soglia deve essere 0 (off) o negativa, es. -50" }
        portfolioStop.setThresholdMinor(minor)
        if (minor == 0L) {
            portfolioStop.resetTrip()
        }
        return mapOf(
            "threshold" to formatMinor(portfolioStop.thresholdMinor(), "EUR"),
            "active" to portfolioStop.active(),
            "tripped" to portfolioStop.tripped(),
        )
    }

    @GetMapping("/paper-report")
    fun paperReport(response: HttpServletResponse): PaperReportResponse {
        response.setHeader("Cache-Control", "no-store")
        val keys = DemoKeyMaterial.fromEnvironment(System.getenv())
            ?: return PaperReportResponse(0, 0, 0, 0, emptyList(), "KEYS_MISSING")
        val breakout = configurationService.active().parameters.breakout
        whitelist.snapshot()
        val ids = whitelist.instrumentIds().take(8)
        val books = linkedMapOf<String, List<BreakoutBar>>()
        val now = Instant.now()
        ids.forEach { id ->
            val bars = DemoClosedBars.barsFor(
                transport = transport,
                material = keys,
                id = id,
                now = now,
                timeframe = breakout.timeframe,
                barSeconds = breakout.barSeconds,
                candleCount = 40,
            )
            if (bars.isNotEmpty()) {
                books[id] = bars.map { it.toBreakoutBar(breakout.barSeconds) }
            }
            Thread.sleep(200)
        }
        val report = BreakoutPaperReport.run(books, breakout)
        return PaperReportResponse(
            instruments = report.instruments,
            entries = report.entries,
            exits = report.exits,
            holds = report.holds,
            trades = report.trades.map {
                PaperTradeDto(it.instrumentId, it.action, it.reason, it.barIndex, it.priceMinor)
            },
            note = report.note,
        )
    }

    private fun plainAction(action: String?): String = when (action) {
        "ENTER" -> "Aprire"
        "EXIT" -> "Chiudere"
        "NO-TRADE" -> "Aspettare"
        null, "" -> "—"
        else -> action
    }

    private fun humanRuleReason(reason: String, instrument: String): String = when (reason) {
        "history" -> "Ancora poche candele o nessun breakout chiaro: aspetta."
        "none" -> "Nessun breakout al momento: il bot resta fermo."
        "existing_position" ->
            "Non apre $instrument perché risulta già una posizione su quel titolo (del bot o già sul conto demo)."
        "EXPOSURE_LIMIT" -> "Ha raggiunto il massimo di soldi investibili: non apre altre posizioni."
        "KILL_SWITCH" -> "Bloccato dallo STOP."
        else -> "Non opera ora ($reason) su $instrument."
    }

    private fun formatMinor(minor: Long, currency: String): String {
        val major = BigDecimal.valueOf(minor).movePointLeft(2).stripTrailingZeros().toPlainString()
        return "$major $currency"
    }

    private fun ObservedBar.toBreakoutBar(barSeconds: Long) = BreakoutBar(
        startEpochSecond = start.epochSecond,
        openMinor = Long.MAX_VALUE,
        highMinor = highMinor,
        lowMinor = lowMinor,
        closeMinor = closeMinor,
    )
}

data class KillSwitchRequest(val armed: Boolean = true)

data class PortfolioStopRequest(val thresholdAmount: String? = null)

data class BotStatusResponse(
    val killSwitch: Boolean,
    val portfolioStopActive: Boolean,
    val portfolioStopTripped: Boolean,
    val portfolioStopThreshold: String,
    val maxPositions: Int,
    val openPositions: Int,
    val maxExposure: String,
    val invested: String,
    val positionSize: String,
    val entriesBlocked: Boolean,
    val lastAction: String,
    val lastReason: String,
    val lastInstrument: String,
    val whyNoTrade: String,
    val entryLoop: String,
    val alertsConfigured: Boolean,
    val headline: String,
    val summary: String,
    val ownedLabel: String,
    val roomLabel: String,
    val stopLabel: String,
    val active: Boolean,
    val activeLabel: String,
)

data class PaperTradeDto(
    val instrumentId: String,
    val action: String,
    val reason: String,
    val barIndex: Int,
    val priceMinor: Long?,
)

data class PaperReportResponse(
    val instruments: Int,
    val entries: Int,
    val exits: Int,
    val holds: Int,
    val trades: List<PaperTradeDto>,
    val note: String,
)
