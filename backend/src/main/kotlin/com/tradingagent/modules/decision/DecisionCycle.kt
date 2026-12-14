package com.tradingagent.modules.decision

import com.tradingagent.modules.approval.ProposalAction
import com.tradingagent.modules.approval.ProposalStore
import com.tradingagent.modules.approval.TradeProposal
import com.tradingagent.modules.audit.AuditEvent
import com.tradingagent.modules.audit.AuditLog
import com.tradingagent.modules.audit.DeskEventJournal
import com.tradingagent.modules.brain.AnalystBrief
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.DisabledFullAiBrain
import com.tradingagent.modules.brain.DisabledManagerBrain
import com.tradingagent.modules.brain.FullAiBrain
import com.tradingagent.modules.brain.FullAiCandidate
import com.tradingagent.modules.brain.FullAiRequest
import com.tradingagent.modules.brain.FullAiVerdict
import com.tradingagent.modules.brain.ManagerBrain
import com.tradingagent.modules.brain.ManagerRequest
import com.tradingagent.modules.brain.ManagerVerdict
import com.tradingagent.modules.configuration.DecisionMode
import com.tradingagent.modules.brokerread.CapabilityProbe
import com.tradingagent.modules.brokerread.ClosedBarSource
import com.tradingagent.modules.brokerread.DemoEntrySubmit
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.brokerread.DemoOperation
import com.tradingagent.modules.brokerread.EntryCandidates
import com.tradingagent.modules.brokerread.EuroFxRead
import com.tradingagent.modules.brokerread.ObservedBars
import com.tradingagent.modules.brokerread.OperationAction
import com.tradingagent.modules.brokerread.OperationSource
import com.tradingagent.modules.brokerread.ReportedRateSource
import com.tradingagent.modules.brokerread.ObservedInstrumentBars
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.configuration.ConfigurationVersion
import com.tradingagent.modules.configuration.EvidenceGate
import com.tradingagent.modules.ingestion.ChannelHealth
import com.tradingagent.modules.ingestion.IngestionAssessment
import com.tradingagent.modules.ingestion.IngestionPipeline
import com.tradingagent.modules.ledger.CashInputs
import com.tradingagent.modules.ledger.Ledger
import com.tradingagent.modules.operational.OperationalStateService
import com.tradingagent.modules.risk.DispatchPreconditions
import com.tradingagent.modules.risk.PolicyGate
import com.tradingagent.modules.risk.PolicyVerdict
import com.tradingagent.modules.strategy.BarBook
import com.tradingagent.modules.strategy.BreakoutCycleInput
import com.tradingagent.modules.strategy.BreakoutLive
import com.tradingagent.modules.strategy.BudgetLoss
import com.tradingagent.modules.strategy.ChannelObservation
import com.tradingagent.modules.strategy.ClosedBarEvaluation
import com.tradingagent.modules.strategy.InstrumentBars
import com.tradingagent.modules.strategy.PayloadRate
import com.tradingagent.modules.strategy.PriceBar
import com.tradingagent.modules.strategy.RuleDecision
import com.tradingagent.modules.strategy.DecisionInput
import com.tradingagent.modules.strategy.StrategyEngine
import com.tradingagent.modules.strategy.StrategyOutcome
import com.tradingagent.modules.strategy.TradingAmount
import java.time.Instant

data class RecordedDecision(
    val outcome: StrategyOutcome,
    val configuration: ConfigurationVersion,
    val auditEvent: AuditEvent,
    val policy: PolicyVerdict,
    val rule: RuleDecision,
    val closedBarCount: Int,
    val bookLossMinor: Long? = null,
    val bookLossCurrency: String? = null,
    val lossBlocksEntries: Boolean = false,
    val demoEntry: DemoOpenResult = DemoOpenResult("NOT_SENT", "WARMUP"),
    val programOpenPositions: Int = 0,
    val programInvestedMinor: Long = 0,
    val managerVerdict: ManagerVerdict? = null,
    val decisionMode: DecisionMode = DecisionMode.HYBRID,
    val fullAiVerdict: FullAiVerdict? = null,
)

class DecisionCycle(
    private val strategyEngine: StrategyEngine,
    private val ingestionPipeline: IngestionPipeline,
    private val evidenceGate: EvidenceGate,
    private val operationalStateService: OperationalStateService,
    private val configurationService: ConfigurationService,
    private val auditLog: AuditLog,
    private val policyGate: PolicyGate,
    private val clock: () -> Instant = Instant::now,
    private val ledger: Ledger = Ledger(),
    private val capabilityProbe: CapabilityProbe = CapabilityProbe.offline(),
    private val assess: (Instant) -> IngestionAssessment = { instant -> ingestionPipeline.assess(instant) },
    private val euroFx: EuroFxRead = EuroFxRead { _, _, _ -> null },
    private val closedBars: ClosedBarSource = ClosedBarSource { null },
    private val reportedRates: ReportedRateSource = ReportedRateSource { emptyList() },
    private val entriesBlocked: () -> Boolean = { false },
    private val entryCandidates: EntryCandidates = EntryCandidates { _, _ -> emptyList() },
    private val demoEntries: DemoEntrySubmit = DemoEntrySubmit { _, _, _, _ -> DemoOpenResult("NOT_SENT", "UNWIRED") },
    private val demoExits: DemoExitSubmit = DemoExitSubmit { _, _ -> DemoOpenResult("NOT_SENT", "UNWIRED") },
    private val programPositions: ProgramPositions = ProgramPositions(),
    private val breakout: Boolean = false,
    private val managerBrain: ManagerBrain = DisabledManagerBrain,
    private val analystBriefProvider: () -> AnalystBrief? = { null },
    private val diaryNotesProvider: () -> List<String> = { emptyList() },
    private val instrumentLabelProvider: (String) -> String = { it },
    private val proposalStore: ProposalStore? = null,
    private val requireApproval: () -> Boolean = { false },
    private val onProposalCreated: (TradeProposal) -> Unit = {},
    private val eventJournal: DeskEventJournal? = null,
    private val decisionModeProvider: () -> DecisionMode = { DecisionMode.HYBRID },
    private val fullAiBrain: FullAiBrain = DisabledFullAiBrain,
    private val fullAiMinInterval: java.time.Duration = java.time.Duration.ofSeconds(60),
    private val ensureFreshBrief: (Instant) -> AnalystBrief? = { analystBriefProvider() },
) {
    private var recorded: RecordedDecision? = null
    private var storedBars: List<ObservedInstrumentBars> = emptyList()
    private var lastNoTradeSignature: String? = null
    private var lastFullAiVerdict: FullAiVerdict? = null
    private var lastFullAiAt: Instant? = null

    @Volatile
    var entryLoop: String = "OFF"

    @Volatile
    var breakoutSignals: String = "-"

    fun storedBars(): List<ObservedInstrumentBars> = storedBars

    fun latest(): RecordedDecision = recorded
        ?: throw IllegalStateException("Nessuna decisione è stata registrata.")

    fun record(): RecordedDecision {
        val at = clock()
        val assessment = assess(at)
        val configuration = configurationService.active()
        val brokerCash = capabilityProbe.current().brokerCash
        val fx = euroFx.read(
            at,
            configuration.parameters.economic.fxHaircutBps,
            configuration.parameters.technical.fxReferenceMaxAgeDays,
        )
        val quote = ledger.quote(
            CashInputs(
                currency = configuration.budget.baseCurrency,
                brokerCashMinor = brokerCash?.minorUnits,
                brokerCurrency = brokerCash?.currency,
                assignedBudgetMinor = configuration.budget.assignedBudgetMinor,
                externalHoldingsMinor = if (fx == null) null else 0,
                reservedCashMinor = if (fx == null) null else 0,
                cashBufferMinor = if (fx == null) configuration.budget.cashBufferMinor else configuration.budget.cashBufferMinor ?: 0,
                fx = fx,
            ),
        )
        val observed = try {
            closedBars.load(at)
        } catch (_: Exception) {
            null
        } ?: ObservedBars(0, emptyList())
        storedBars = observed.instruments
        // Bot book = only what this process opened. Broker positions never get adopted.
        val specialBlockedIds = if (breakout) observed.blockedEntryIds else emptySet()
        val observedHeld = observed.instruments.map { it.instrumentId }.filter { it.isNotBlank() }.toSet()
        val programHeld = programPositions.ids()
        val candidates = try {
            entryCandidates.load(at, programHeld + specialBlockedIds + observedHeld)
        } catch (_: Exception) {
            emptyList()
        }
        val probed = capabilityProbe.refreshIfStale(java.time.Duration.ofSeconds(15))
        val brokerIds = probed.positions.orEmpty().map { it.instrumentId }.filter { it.isNotBlank() }.toSet()
        // Drop ghosts: bot ACCEPTED opens that never appeared (or vanished) on eToro, after a short grace.
        if (probed.connected) {
            programPositions.syncBroker(brokerIds, at)
        }
        val openBotIds = programPositions.ids()
        // Entry may not reopen broker/observed holdings; EXIT only uses openBotIds.
        val entryBlockedIds = specialBlockedIds + brokerIds + observedHeld
        val entryHeld = openBotIds + entryBlockedIds
        val rates = try {
            reportedRates.load().map { rate ->
                PayloadRate(rate.currency, rate.displayCurrency, rate.rate)
            }
        } catch (_: Exception) {
            emptyList()
        }
        val programInvested = programPositions.investedMinor()
        val book = BarBook(
            openPositions = programPositions.count(),
            instruments = candidates.map { instrument ->
                InstrumentBars(
                    instrumentId = instrument.instrumentId,
                    assetClass = instrument.assetClass,
                    bars = instrument.bars.map { bar ->
                        PriceBar(bar.start, bar.end, bar.closeMinor, bar.highMinor, bar.lowMinor)
                    },
                )
            },
            reportedLossMinor = observed.bookLossMinor,
            reportedLossCurrency = observed.bookLossCurrency,
            payloadRates = rates,
            entriesBlocked = entriesBlocked(),
            investedMinor = programInvested,
            // Il feed non assegna un settore comune: il tetto di settore non accorpa nomi diversi.
            sectorInvestedMinor = 0,
            heldInstrumentIds = entryHeld,
        )
        val lossBlocksEntries = BudgetLoss.blocksNewEntries(
            observed.bookLossMinor,
            observed.bookLossCurrency,
            configuration.parameters.economic,
            rates,
        )
        val mode = decisionModeProvider()
        val enabled = candidates.filter { it.entryAllowed }.map { it.instrumentId }.toSet() + openBotIds
        var fullAiVerdict: FullAiVerdict? = null
        val rule = if (mode == DecisionMode.FULL_AI && breakout) {
            if (entriesBlocked()) {
                RuleDecision("NO-TRADE", null, "NONE", null, false, "KILL_SWITCH")
            } else if (lossBlocksEntries) {
                RuleDecision("NO-TRADE", null, "NONE", null, false, "LOSS_LIMIT")
            } else {
                val verdict = evaluateFullAi(
                    candidates = candidates,
                    openBotIds = openBotIds,
                    entryBlockedIds = entryBlockedIds,
                    programInvested = programInvested,
                    configuration = configuration,
                    at = at,
                )
                fullAiVerdict = verdict
                validateFullAiVerdict(
                    verdict = verdict,
                    candidates = candidates,
                    openBotIds = openBotIds,
                    entryHeld = entryHeld,
                    programPositionsCount = programPositions.count(),
                    programInvested = programInvested,
                    params = configuration.parameters.breakout,
                )
            }
        } else if (breakout) {
            val input = BreakoutCycleInput(
                candidates = book.instruments,
                openIds = openBotIds,
                enabledIds = enabled,
                parameters = configuration.parameters.breakout,
                entriesBlocked = entriesBlocked(),
                lossBlocksEntries = lossBlocksEntries,
                entryBlockedIds = entryBlockedIds,
            )
            breakoutSignals = BreakoutLive.signals(input)
                .joinToString(",") { "${it.instrumentId}:${it.action}" }
                .ifEmpty { "-" }
            BreakoutLive.decide(input)
        } else {
            ClosedBarEvaluation.decide(
                at,
                book,
                configuration.parameters.economic,
                configuration.parameters.technical,
            )
        }
        val closedBarCount = book.instruments
            .filter { it.instrumentId !in entryHeld }
            .maxOfOrNull { it.bars.size } ?: 0
        when (rule.action) {
            "ENTER" -> check(rule.orderable && rule.direction == "LONG") { "un ingresso della regola è long e inviabile" }
            "EXIT" -> {
                check(rule.orderable && rule.direction == "FLAT") { "un'uscita della regola è flat e inviabile" }
                check(rule.instrumentId != null && rule.instrumentId in openBotIds) {
                    "il bot può chiudere solo posizioni aperte da lui"
                }
            }
            else -> check(!rule.orderable) { "solo ingresso o uscita possono essere inviabili" }
        }
        if (!breakout && closedBarCount < configuration.parameters.technical.int("regime_atr_bars")) {
            check(rule.action == "NO-TRADE") {
                "senza abbastanza barre chiuse il ciclo non può proporre un ingresso"
            }
        }
        val outcome = strategyEngine.evaluate(
            DecisionInput(
                operationalState = operationalStateService.current(),
                evidenceAllowsActive = evidenceGate.allowsActive(),
                channels = assessment.channels.map { channel ->
                    ChannelObservation(
                        channel = channel.channel,
                        acceptedCount = channel.acceptedCount,
                        stale = channel.stale,
                        conflict = channel.conflict,
                        qualityMillis = channel.qualityMillis,
                    )
                },
                evaluatedAt = at,
                fxStatus = quote.fxStatus,
            ),
        )
        check(outcome.action == "NO-TRADE") { "il ciclo di osservazione non può emettere un ordine" }
        check(!outcome.signal.orderable && outcome.signal.direction == "NONE" && outcome.signal.instrumentId == null) {
            "un segnale di osservazione non è eseguibile"
        }
        val prices = assessment.channels.firstOrNull { it.channel == "prices" }
        val news = assessment.channels.firstOrNull { it.channel == "news" }
        val macro = assessment.channels.firstOrNull { it.channel == "macro" }
        val fundamentals = assessment.channels.firstOrNull { it.channel == "fundamentals" }
        val managerVerdict = if (mode == DecisionMode.HYBRID &&
            (rule.action == "ENTER" || rule.action == "EXIT") &&
            rule.orderable &&
            rule.instrumentId != null
        ) {
            val brief = if (rule.action == "ENTER") ensureFreshBrief(at) else analystBriefProvider()
            val request = ManagerRequest(
                action = rule.action,
                instrumentId = rule.instrumentId,
                instrumentLabel = instrumentLabelProvider(rule.instrumentId),
                direction = rule.direction,
                notionalMinor = rule.notionalMinor,
                ruleReason = rule.reason,
                morningBrief = brief,
                diaryNotes = diaryNotesProvider(),
                openPositionsCount = programPositions.count(),
                investedMinor = programInvested,
                maxExposureMinor = configuration.parameters.breakout.maxExposureMinor,
                asOf = at,
            )
            runCatching { managerBrain.evaluate(request) }.getOrElse {
                ManagerVerdict(
                    decision = com.tradingagent.modules.brain.ManagerDecision.SCARTA,
                    reason = "Errore interno nella valutazione AI: segnale scartato.",
                    confidence = com.tradingagent.modules.brain.BrainConfidence.BASSA,
                    provider = "error",
                    evaluatedAt = at,
                )
            }
        } else {
            null
        }
        val demoTrade = when (rule.action) {
            "ENTER" -> {
                if (mode == DecisionMode.HYBRID && managerVerdict != null && !managerVerdict.approves()) {
                    DemoOpenResult("NOT_SENT", "AI_REJECTED: ${managerVerdict.reason}")
                } else if (requireApproval() && proposalStore != null) {
                    proposeEntry(
                        rule = rule,
                        rates = rates,
                        held = entryHeld,
                        candidates = candidates,
                        managerDecision = fullAiVerdict?.let { "FULL_AI" } ?: managerVerdict?.decision?.name ?: "NESSUNO",
                        managerReason = fullAiVerdict?.reason ?: managerVerdict?.reason ?: "Regola deterministica (${mode.label})",
                        managerConfidence = fullAiVerdict?.confidence?.name ?: managerVerdict?.confidence?.name ?: "—",
                        at = at,
                    )
                } else {
                    val opened = demoEntry(rule, rates, entryHeld, candidates)
                    if (opened.status == "ACCEPTED" && rule.instrumentId != null && rule.notionalMinor != null) {
                        programPositions.note(
                            rule.instrumentId,
                            rule.notionalMinor,
                            pendingUntil = at.plusSeconds(90),
                        )
                    }
                    opened
                }
            }
            "EXIT" -> {
                if (mode == DecisionMode.HYBRID && managerVerdict != null && !managerVerdict.approves()) {
                    DemoOpenResult("NOT_SENT", "AI_REJECTED: ${managerVerdict.reason}")
                } else if (requireApproval() && proposalStore != null) {
                    proposeExit(
                        rule = rule,
                        ownedIds = openBotIds,
                        managerDecision = fullAiVerdict?.let { "FULL_AI" } ?: managerVerdict?.decision?.name ?: "NESSUNO",
                        managerReason = fullAiVerdict?.reason ?: managerVerdict?.reason ?: "Regola deterministica (${mode.label})",
                        managerConfidence = fullAiVerdict?.confidence?.name ?: managerVerdict?.confidence?.name ?: "—",
                        at = at,
                    )
                } else {
                    val closed = demoExit(rule, openBotIds)
                    if (closed.status == "ACCEPTED" && rule.instrumentId != null) {
                        programPositions.drop(rule.instrumentId)
                    }
                    closed
                }
            }
            else -> DemoOpenResult("NOT_SENT", rule.reason)
        }
        val payload = decisionPayload(
            outcome,
            prices,
            news,
            macro,
            fundamentals,
            ruleAction = rule.action,
            ruleReason = rule.reason,
            ruleInstrument = rule.instrumentId.orEmpty(),
            ruleOrderable = rule.orderable,
            closedBars = closedBarCount,
            bookLossMinor = observed.bookLossMinor,
            bookLossCurrency = observed.bookLossCurrency.orEmpty(),
            lossBlocksEntries = lossBlocksEntries,
            demoStatus = demoTrade.status,
            demoReason = demoTrade.reason,
            demoHttpStatus = demoTrade.httpStatus,
            demoOrderId = demoTrade.orderId.orEmpty(),
            managerDecision = managerVerdict?.decision?.name.orEmpty(),
            managerReason = managerVerdict?.reason.orEmpty(),
            managerConfidence = managerVerdict?.confidence?.name.orEmpty(),
            managerProvider = managerVerdict?.provider.orEmpty(),
        )
        val auditEvent = auditLog.append(
            occurredAt = at,
            correlationId = outcome.inputHash,
            eventType = "DecisionRecorded",
            configVersionId = configuration.versionId.toString(),
            configContentSha256 = configuration.contentSha256,
            componentVersion = COMPONENT_VERSION,
            payload = payload,
        )
        val policy = policyGate.evaluate(DispatchPreconditions())
        check(!policy.accepted && !policy.brokerCalled) { "la policy non può accettare un invio" }
        val result = RecordedDecision(
            outcome,
            configuration,
            auditEvent,
            policy,
            rule,
            closedBarCount,
            observed.bookLossMinor,
            observed.bookLossCurrency,
            lossBlocksEntries,
            demoTrade,
            programPositions.count(),
            programPositions.investedMinor(),
            managerVerdict,
            mode,
            fullAiVerdict,
        )
        recorded = result
        recordDeskEvents(result, at)
        return result
    }

    private fun recordDeskEvents(result: RecordedDecision, at: Instant) {
        val journal = eventJournal ?: return
        val rule = result.rule
        val instId = rule.instrumentId
        val label = instId?.let { instrumentLabelProvider(it) }
        if (rule.action == "ENTER" || rule.action == "EXIT") {
            lastNoTradeSignature = null
            journal.record(
                type = "DECISION_SIGNAL",
                instrumentId = instId,
                instrumentLabel = label,
                summary = "Segnale tecnico ${rule.action} su ${label ?: instId ?: "—"} (${rule.reason})",
                detail = mapOf(
                    "rule_action" to rule.action,
                    "rule_reason" to rule.reason,
                    "demo_status" to result.demoEntry.status,
                ),
                at = at,
            )
            result.managerVerdict?.let { verdict ->
                journal.record(
                    type = "AI_MANAGER_VERDICT",
                    instrumentId = instId,
                    instrumentLabel = label,
                    summary = "Gestore AI ${verdict.decision} (${verdict.confidence}) su ${label ?: instId ?: "—"}: ${verdict.reason}",
                    detail = mapOf(
                        "decision" to verdict.decision.name,
                        "confidence" to verdict.confidence.name,
                        "provider" to verdict.provider,
                    ),
                    at = at,
                )
            }
        } else {
            val sig = "${rule.action}:${rule.reason}:${instId.orEmpty()}"
            if (sig != lastNoTradeSignature) {
                lastNoTradeSignature = sig
                journal.record(
                    type = "DECISION_SIGNAL",
                    instrumentId = instId,
                    instrumentLabel = label,
                    summary = "Stato ciclo: ${rule.action} (${rule.reason})${label?.let { " · $it" } ?: ""}",
                    detail = mapOf("rule_action" to rule.action, "rule_reason" to rule.reason),
                    at = at,
                )
            }
        }
    }

    private fun demoEntry(
        rule: RuleDecision,
        rates: List<PayloadRate>,
        held: Set<String>,
        candidates: List<ObservedInstrumentBars>,
    ): DemoOpenResult {
        if (rule.action != "ENTER" || !rule.orderable || rule.instrumentId == null || rule.notionalMinor == null) {
            return DemoOpenResult("NOT_SENT", rule.reason)
        }
        if (rule.instrumentId in held) {
            return DemoOpenResult("NOT_SENT", "EXISTING_POSITION")
        }
        val amount = TradingAmount.usd(rule.notionalMinor, rates)
            ?: return DemoOpenResult("NOT_SENT", "RATE_MISSING")
        if (!TradingAmount.acceptable(amount)) {
            return DemoOpenResult("NOT_SENT", "AMOUNT")
        }
        val leverage = if (candidates.firstOrNull { it.instrumentId == rule.instrumentId }?.includeLeverage == true) 1 else null
        return demoEntries.submit(rule.instrumentId, amount, held, leverage)
    }

    private fun demoExit(rule: RuleDecision, ownedIds: Set<String>): DemoOpenResult {
        if (rule.action != "EXIT" || !rule.orderable || rule.instrumentId == null) {
            return DemoOpenResult("NOT_SENT", rule.reason)
        }
        if (rule.instrumentId !in ownedIds) {
            return DemoOpenResult("NOT_SENT", "NOT_BOT_POSITION")
        }
        if (entriesBlocked()) {
            return DemoOpenResult("NOT_SENT", "KILL_SWITCH")
        }
        val held = capabilityProbe.refresh().positions.orEmpty()
            .firstOrNull { it.instrumentId == rule.instrumentId }
            ?: return DemoOpenResult("NOT_SENT", "POSITION_UNKNOWN")
        val positionId = held.positionId ?: return DemoOpenResult("NOT_SENT", "POSITION_UNKNOWN")
        return demoExits.close(positionId, held.instrumentId)
    }

    fun executeApprovedProposal(proposal: TradeProposal, at: Instant = clock()): DemoOpenResult {
        return when (proposal.action) {
            ProposalAction.OPEN -> {
                val amount = proposal.amountUsd ?: return DemoOpenResult("NOT_SENT", "AMOUNT")
                val held = programPositions.ids()
                if (proposal.instrumentId in held) {
                    return DemoOpenResult("NOT_SENT", "EXISTING_POSITION")
                }
                val opened = demoEntries.submit(proposal.instrumentId, amount, held, proposal.leverage)
                if (opened.status == "ACCEPTED") {
                    val notionalMinor = amount.movePointRight(2).toLong()
                    programPositions.note(
                        proposal.instrumentId,
                        notionalMinor,
                        pendingUntil = at.plusSeconds(90),
                    )
                }
                opened
            }
            ProposalAction.CLOSE -> {
                if (proposal.instrumentId !in programPositions.ids()) {
                    return DemoOpenResult("NOT_SENT", "NOT_BOT_POSITION")
                }
                if (entriesBlocked()) {
                    return DemoOpenResult("NOT_SENT", "KILL_SWITCH")
                }
                val held = capabilityProbe.refresh().positions.orEmpty()
                    .firstOrNull { it.instrumentId == proposal.instrumentId }
                    ?: return DemoOpenResult("NOT_SENT", "POSITION_UNKNOWN")
                val positionId = held.positionId ?: return DemoOpenResult("NOT_SENT", "POSITION_UNKNOWN")
                val closed = demoExits.close(positionId, held.instrumentId)
                if (closed.status == "ACCEPTED") {
                    programPositions.drop(proposal.instrumentId)
                }
                closed
            }
        }
    }

    private fun evaluateFullAi(
        candidates: List<ObservedInstrumentBars>,
        openBotIds: Set<String>,
        entryBlockedIds: Set<String>,
        programInvested: Long,
        configuration: ConfigurationVersion,
        at: Instant,
    ): FullAiVerdict {
        val prevAt = lastFullAiAt
        val prevVerdict = lastFullAiVerdict
        if (prevAt != null && prevVerdict != null && java.time.Duration.between(prevAt, at) < fullAiMinInterval) {
            return prevVerdict
        }
        val aiCandidates = candidates.map { inst ->
            val last = inst.bars.lastOrNull()
            FullAiCandidate(
                instrumentId = inst.instrumentId,
                label = instrumentLabelProvider(inst.instrumentId),
                heldByBot = inst.instrumentId in openBotIds,
                entryAllowed = inst.entryAllowed && inst.instrumentId !in openBotIds && inst.instrumentId !in entryBlockedIds,
                lastClose = last?.closeMinor?.toString() ?: "0",
                lastHigh = last?.highMinor?.toString() ?: "0",
                lastLow = last?.lowMinor?.toString() ?: "0",
                recentCloses = inst.bars.takeLast(6).map { it.closeMinor.toString() },
            )
        }
        val request = FullAiRequest(
            candidates = aiCandidates,
            morningBrief = ensureFreshBrief(at),
            diaryNotes = diaryNotesProvider(),
            openPositionsCount = openBotIds.size,
            maxPositions = configuration.parameters.breakout.maxPositions,
            investedMinor = programInvested,
            maxExposureMinor = configuration.parameters.breakout.maxExposureMinor,
            asOf = at,
        )
        val verdict = runCatching { fullAiBrain.decide(request) }.getOrElse {
            FullAiVerdict("HOLD", null, "Errore Full AI: attende.", BrainConfidence.BASSA, "error", at)
        }
        lastFullAiAt = at
        lastFullAiVerdict = verdict
        return verdict
    }

    private fun validateFullAiVerdict(
        verdict: FullAiVerdict,
        candidates: List<ObservedInstrumentBars>,
        openBotIds: Set<String>,
        entryHeld: Set<String>,
        programPositionsCount: Int,
        programInvested: Long,
        params: com.tradingagent.modules.configuration.BreakoutParameters,
    ): RuleDecision {
        val instId = verdict.instrumentId
        return when (verdict.action) {
            "ENTER" -> {
                val cand = candidates.firstOrNull { it.instrumentId == instId }
                when {
                    instId == null || cand == null || !cand.entryAllowed ->
                        RuleDecision("NO-TRADE", instId, "NONE", null, false, "full_ai_blocked")
                    instId in entryHeld ->
                        RuleDecision("NO-TRADE", instId, "NONE", null, false, "existing_position")
                    programPositionsCount >= params.maxPositions ||
                        programInvested + params.positionSizeMinor > params.maxExposureMinor ->
                        RuleDecision("NO-TRADE", instId, "NONE", null, false, "EXPOSURE_LIMIT")
                    else ->
                        RuleDecision("ENTER", instId, "LONG", params.positionSizeMinor, true, "full_ai")
                }
            }
            "EXIT" -> {
                if (instId != null && instId in openBotIds) {
                    RuleDecision("EXIT", instId, "FLAT", null, true, "full_ai_exit")
                } else {
                    RuleDecision("NO-TRADE", instId, "NONE", null, false, "full_ai_blocked")
                }
            }
            else -> RuleDecision("NO-TRADE", instId, "NONE", null, false, "full_ai_hold")
        }
    }

    private fun proposeEntry(
        rule: RuleDecision,
        rates: List<PayloadRate>,
        held: Set<String>,
        candidates: List<ObservedInstrumentBars>,
        managerDecision: String,
        managerReason: String,
        managerConfidence: String,
        at: Instant,
    ): DemoOpenResult {
        val store = proposalStore ?: return DemoOpenResult("NOT_SENT", "UNWIRED")
        if (rule.action != "ENTER" || !rule.orderable || rule.instrumentId == null || rule.notionalMinor == null) {
            return DemoOpenResult("NOT_SENT", rule.reason)
        }
        if (rule.instrumentId in held) {
            return DemoOpenResult("NOT_SENT", "EXISTING_POSITION")
        }
        val amount = TradingAmount.usd(rule.notionalMinor, rates)
            ?: return DemoOpenResult("NOT_SENT", "RATE_MISSING")
        if (!TradingAmount.acceptable(amount)) {
            return DemoOpenResult("NOT_SENT", "AMOUNT")
        }
        val leverage = if (candidates.firstOrNull { it.instrumentId == rule.instrumentId }?.includeLeverage == true) 1 else null
        val created = store.propose(
            action = ProposalAction.OPEN,
            instrumentId = rule.instrumentId,
            instrumentLabel = instrumentLabelProvider(rule.instrumentId),
            amountUsd = amount,
            leverage = leverage,
            ruleReason = rule.reason,
            managerDecision = managerDecision,
            managerReason = managerReason,
            managerConfidence = managerConfidence,
            now = at,
        )
        if (created.created) {
            runCatching { onProposalCreated(created.proposal) }
        }
        return DemoOpenResult("PENDING_APPROVAL", "PROPOSAL_${created.proposal.id}")
    }

    private fun proposeExit(
        rule: RuleDecision,
        ownedIds: Set<String>,
        managerDecision: String,
        managerReason: String,
        managerConfidence: String,
        at: Instant,
    ): DemoOpenResult {
        val store = proposalStore ?: return DemoOpenResult("NOT_SENT", "UNWIRED")
        if (rule.action != "EXIT" || !rule.orderable || rule.instrumentId == null) {
            return DemoOpenResult("NOT_SENT", rule.reason)
        }
        if (rule.instrumentId !in ownedIds) {
            return DemoOpenResult("NOT_SENT", "NOT_BOT_POSITION")
        }
        if (entriesBlocked()) {
            return DemoOpenResult("NOT_SENT", "KILL_SWITCH")
        }
        val created = store.propose(
            action = ProposalAction.CLOSE,
            instrumentId = rule.instrumentId,
            instrumentLabel = instrumentLabelProvider(rule.instrumentId),
            amountUsd = null,
            leverage = null,
            ruleReason = rule.reason,
            managerDecision = managerDecision,
            managerReason = managerReason,
            managerConfidence = managerConfidence,
            now = at,
        )
        if (created.created) {
            runCatching { onProposalCreated(created.proposal) }
        }
        return DemoOpenResult("PENDING_APPROVAL", "PROPOSAL_${created.proposal.id}")
    }

    companion object {
        const val COMPONENT_VERSION: String = "observation-decision/1"

        fun decisionPayload(
            outcome: StrategyOutcome,
            prices: ChannelHealth? = null,
            news: ChannelHealth? = null,
            macro: ChannelHealth? = null,
            fundamentals: ChannelHealth? = null,
            ruleAction: String = "NO-TRADE",
            ruleReason: String = "WARMUP",
            ruleInstrument: String = "",
            ruleOrderable: Boolean = false,
            closedBars: Int = 0,
            bookLossMinor: Long? = null,
            bookLossCurrency: String = "",
            lossBlocksEntries: Boolean = false,
            demoStatus: String = "NOT_SENT",
            demoReason: String = "WARMUP",
            demoHttpStatus: Int? = null,
            demoOrderId: String = "",
            managerDecision: String = "",
            managerReason: String = "",
            managerConfidence: String = "",
            managerProvider: String = "",
        ): String = listOf(
            "action=${outcome.action}",
            "reasons=${outcome.reasonCodes.joinToString(",") { it.name }}",
            "input_hash=${outcome.inputHash}",
            "signal_id=${outcome.signal.signalId}",
            "signal_orderable=${outcome.signal.orderable}",
            "prices_source=${prices?.source.orEmpty()}",
            "prices_category=${prices?.category.orEmpty()}",
            "prices_event_time=${prices?.eventTime ?: ""}",
            "prices_ingested_at=${prices?.ingestedAt ?: ""}",
            "prices_license=${prices?.license.orEmpty()}",
            "prices_stale=${prices?.stale ?: false}",
            "prices_accepted=${prices?.acceptedCount ?: 0}",
            "news_source=${news?.source.orEmpty()}",
            "news_category=${news?.category.orEmpty()}",
            "news_event_time=${news?.eventTime ?: ""}",
            "news_ingested_at=${news?.ingestedAt ?: ""}",
            "news_license=${news?.license.orEmpty()}",
            "news_stale=${news?.stale ?: false}",
            "news_accepted=${news?.acceptedCount ?: 0}",
            "macro_source=${macro?.source.orEmpty()}",
            "macro_category=${macro?.category.orEmpty()}",
            "macro_event_time=${macro?.eventTime ?: ""}",
            "macro_ingested_at=${macro?.ingestedAt ?: ""}",
            "macro_license=${macro?.license.orEmpty()}",
            "macro_stale=${macro?.stale ?: false}",
            "macro_accepted=${macro?.acceptedCount ?: 0}",
            "fundamentals_source=${fundamentals?.source.orEmpty()}",
            "fundamentals_category=${fundamentals?.category.orEmpty()}",
            "fundamentals_event_time=${fundamentals?.eventTime ?: ""}",
            "fundamentals_ingested_at=${fundamentals?.ingestedAt ?: ""}",
            "fundamentals_license=${fundamentals?.license.orEmpty()}",
            "fundamentals_stale=${fundamentals?.stale ?: false}",
            "fundamentals_accepted=${fundamentals?.acceptedCount ?: 0}",
            "rule_action=$ruleAction",
            "rule_reason=$ruleReason",
            "rule_instrument=$ruleInstrument",
            "rule_orderable=$ruleOrderable",
            "closed_bars=$closedBars",
            "book_loss_minor=${bookLossMinor ?: ""}",
            "book_loss_currency=$bookLossCurrency",
            "loss_blocks_entries=$lossBlocksEntries",
            "demo_entry_status=$demoStatus",
            "demo_entry_reason=$demoReason",
            "demo_entry_http_status=${demoHttpStatus ?: ""}",
            "demo_entry_order_id=$demoOrderId",
            "manager_decision=$managerDecision",
            "manager_reason=$managerReason",
            "manager_confidence=$managerConfidence",
            "manager_provider=$managerProvider",
        ).joinToString("\n")
    }
}

class ProgramPositions(
    seed: Map<String, Long> = emptyMap(),
    private val store: java.nio.file.Path? = null,
) {
    private val notionals = linkedMapOf<String, Long>()
    private val pendingUntil = linkedMapOf<String, Instant>()
    private val mapper = com.fasterxml.jackson.module.kotlin.jacksonObjectMapper()

    init {
        seed.forEach { (instrumentId, notionalMinor) ->
            require(instrumentId.isNotBlank() && notionalMinor > 0) { "una posizione del programma ha un nominale positivo" }
            notionals.putIfAbsent(instrumentId, notionalMinor)
        }
        loadStore()
    }

    fun ids(): Set<String> = notionals.keys.toSet()

    fun count(): Int = notionals.size

    fun investedMinor(): Long = notionals.values.sum()

    fun snapshot(): Map<String, Long> = notionals.toMap()

    fun note(instrumentId: String, notionalMinor: Long, pendingUntil: Instant? = null) {
        if (instrumentId.isBlank() || notionalMinor <= 0) {
            return
        }
        notionals.putIfAbsent(instrumentId, notionalMinor)
        if (pendingUntil != null) {
            this.pendingUntil[instrumentId] = pendingUntil
        }
        persist()
    }

    fun drop(instrumentId: String) {
        notionals.remove(instrumentId)
        pendingUntil.remove(instrumentId)
        persist()
    }

    /** Keep bot-owned ids present on the broker; allow a short pending window after ACCEPTED opens. */
    fun syncBroker(brokerIds: Set<String>, now: Instant) {
        var changed = false
        notionals.keys.toList().forEach { id ->
            if (id in brokerIds) {
                pendingUntil.remove(id)
                return@forEach
            }
            val grace = pendingUntil[id]
            if (grace == null || !now.isBefore(grace)) {
                notionals.remove(id)
                pendingUntil.remove(id)
                changed = true
            }
        }
        if (changed) {
            persist()
        }
    }

    private fun loadStore() {
        val path = store ?: return
        if (!java.nio.file.Files.isRegularFile(path)) {
            return
        }
        runCatching {
            val raw = mapper.readTree(java.nio.file.Files.readString(path))
            raw.fields().forEachRemaining { (id, node) ->
                val minor = node.asLong(0)
                if (id.isNotBlank() && minor > 0) {
                    notionals.putIfAbsent(id, minor)
                }
            }
        }
    }

    private fun persist() {
        val path = store ?: return
        runCatching {
            java.nio.file.Files.createDirectories(path.parent)
            java.nio.file.Files.writeString(path, mapper.writerWithDefaultPrettyPrinter().writeValueAsString(notionals))
        }
    }

    companion object {
        const val OPENED_INSTRUMENT: String = "1001"
        const val OPENED_NOTIONAL_MINOR: Long = 7_500L

        /** AAPL, ordine 397030666, 75,00 EUR. Conta nel budget e non si riapre. */
        fun withOpenedBook(): ProgramPositions = ProgramPositions(mapOf(OPENED_INSTRUMENT to OPENED_NOTIONAL_MINOR))

        /**
         * Restore only positions this bot opened (journal BOT OPEN), never broker-adopted rows.
         * A later CLOSE for the same instrument clears ownership.
         */
        fun ownedByBot(
            rows: List<DemoOperation>,
            defaultNotionalMinor: Long,
            store: java.nio.file.Path? = java.nio.file.Path.of("data", "bot-owned-positions.json"),
        ): ProgramPositions {
            val seed = linkedMapOf<String, Long>()
            rows.mapNotNull { it.instrumentId }.distinct().forEach { id ->
                val forId = rows.filter { it.instrumentId == id }
                val lastOpen = forId
                    .filter {
                        it.action == OperationAction.OPEN &&
                            it.source == OperationSource.BOT &&
                            it.status == "ACCEPTED" &&
                            it.reason != "ADOTTATA"
                    }
                    .maxByOrNull { it.at }
                    ?: return@forEach
                val lastCloseAt = forId
                    .filter { it.action == OperationAction.CLOSE }
                    .maxOfOrNull { it.at }
                if (lastCloseAt != null && lastCloseAt >= lastOpen.at) {
                    return@forEach
                }
                seed[id] = notionalMinor(lastOpen.amount) ?: defaultNotionalMinor
            }
            return ProgramPositions(seed, store = store)
        }

        private fun notionalMinor(amount: String?): Long? {
            if (amount.isNullOrBlank()) {
                return null
            }
            val raw = amount.trim().substringBefore(" ").trim()
            val dollars = raw.toBigDecimalOrNull() ?: return null
            return dollars.movePointRight(2).setScale(0, java.math.RoundingMode.HALF_UP).longValueExact().takeIf { it > 0 }
        }
    }
}

fun interface DemoExitSubmit {
    fun close(positionId: String, instrumentId: String): DemoOpenResult
}
