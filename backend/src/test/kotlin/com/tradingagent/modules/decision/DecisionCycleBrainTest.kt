package com.tradingagent.modules.decision

import com.tradingagent.modules.audit.AuditLog
import com.tradingagent.modules.brain.AnalystBrief
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.ManagerBrain
import com.tradingagent.modules.brain.ManagerDecision
import com.tradingagent.modules.brain.ManagerVerdict
import com.tradingagent.modules.brain.MockManagerBrain
import com.tradingagent.modules.brokerread.ClosedBarSource
import com.tradingagent.modules.brokerread.DemoEntrySubmit
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.brokerread.EntryCandidates
import com.tradingagent.modules.brokerread.ObservedBar
import com.tradingagent.modules.brokerread.ObservedBars
import com.tradingagent.modules.brokerread.ObservedInstrumentBars
import com.tradingagent.modules.brokerread.ReportedRate
import com.tradingagent.modules.brokerread.ReportedRateSource
import com.tradingagent.modules.configuration.ConfigurationService
import com.tradingagent.modules.configuration.EvidenceGate
import com.tradingagent.modules.ingestion.IngestionPipeline
import com.tradingagent.modules.operational.OperationalStateService
import com.tradingagent.modules.risk.PolicyGate
import com.tradingagent.modules.strategy.StrategyEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.time.Instant

class DecisionCycleBrainTest {
    private val at = Instant.parse("2026-12-13T10:00:00Z")

    @Test
    fun `manager veto SCARTA prevents demo order submission and records audit reason`() {
        val sender = RecordingEntry()
        val positions = ProgramPositions()
        val mockManager = MockManagerBrain { req ->
            ManagerVerdict(
                decision = ManagerDecision.SCARTA,
                reason = "Notizia macro negativa su ${req.instrumentLabel}",
                confidence = BrainConfidence.ALTA,
                provider = "mock",
                evaluatedAt = req.asOf,
            )
        }
        val brief = AnalystBrief("Attesa decisione tassi FED", listOf("https://example.test"), at, "mock", ok = true)
        val cycle = buildBreakoutCycle(
            sender = sender,
            positions = positions,
            manager = mockManager,
            brief = brief,
            notes = listOf("- [2026-12-12 | BTC] Prudenza su eventi macro"),
        )

        val recorded = cycle.record()
        assertEquals("ENTER", recorded.rule.action)
        assertEquals("NOT_SENT", recorded.demoEntry.status)
        assertTrue(recorded.demoEntry.reason.startsWith("AI_REJECTED:"))
        assertEquals(0, sender.calls.size)
        assertEquals(0, positions.count())
        assertEquals(ManagerDecision.SCARTA, recorded.managerVerdict?.decision)
        assertEquals("Attesa decisione tassi FED", mockManager.requests.single().morningBrief?.summary)
        assertEquals(1, mockManager.requests.single().diaryNotes.size)
        assertEquals(64, recorded.auditEvent.payloadSha256.length)
        val renderedPayload = DecisionCycle.decisionPayload(
            recorded.outcome,
            managerDecision = recorded.managerVerdict?.decision?.name.orEmpty(),
            managerReason = recorded.managerVerdict?.reason.orEmpty(),
            managerConfidence = recorded.managerVerdict?.confidence?.name.orEmpty(),
            managerProvider = recorded.managerVerdict?.provider.orEmpty(),
        )
        assertTrue(renderedPayload.contains("manager_decision=SCARTA"))
    }

    @Test
    fun `manager exception fails closed and never submits demo order`() {
        val sender = RecordingEntry()
        val cycle = buildBreakoutCycle(
            sender = sender,
            positions = ProgramPositions(),
            manager = ManagerBrain { throw RuntimeException("unexpected crash") },
        )

        val recorded = cycle.record()
        assertEquals("ENTER", recorded.rule.action)
        assertEquals("NOT_SENT", recorded.demoEntry.status)
        assertTrue(recorded.demoEntry.reason.startsWith("AI_REJECTED:"))
        assertEquals(0, sender.calls.size)
    }

    @Test
    fun `manager PROPONI allows demo entry submission`() {
        val sender = RecordingEntry()
        val positions = ProgramPositions()
        val mockManager = MockManagerBrain()
        val cycle = buildBreakoutCycle(
            sender = sender,
            positions = positions,
            manager = mockManager,
        )

        val recorded = cycle.record()
        assertEquals("ENTER", recorded.rule.action)
        assertEquals("ACCEPTED", recorded.demoEntry.status)
        assertEquals(1, sender.calls.size)
        assertEquals(1, positions.count())
        assertEquals(ManagerDecision.PROPONI, recorded.managerVerdict?.decision)
        assertEquals(64, recorded.auditEvent.payloadSha256.length)
    }

    private fun buildBreakoutCycle(
        sender: RecordingEntry,
        positions: ProgramPositions,
        manager: ManagerBrain,
        brief: AnalystBrief? = null,
        notes: List<String> = emptyList(),
    ): DecisionCycle {
        val bars = breakoutBars(at.minusSeconds(300L * 22))
        val candidate = ObservedInstrumentBars("100000", "Crypto", bars, entryAllowed = true)
        return DecisionCycle(
            strategyEngine = StrategyEngine(),
            ingestionPipeline = IngestionPipeline.fromClasspath(),
            evidenceGate = EvidenceGate(),
            operationalStateService = OperationalStateService(clock = { at }),
            configurationService = ConfigurationService(),
            auditLog = AuditLog(),
            policyGate = PolicyGate(),
            clock = { at },
            closedBars = ClosedBarSource { ObservedBars(0, emptyList()) },
            reportedRates = ReportedRateSource { listOf(ReportedRate("EUR", "USD", "1.08")) },
            entryCandidates = EntryCandidates { _, _ -> listOf(candidate) },
            demoEntries = sender,
            programPositions = positions,
            breakout = true,
            managerBrain = manager,
            analystBriefProvider = { brief },
            diaryNotesProvider = { notes },
            instrumentLabelProvider = { "BTC" },
        )
    }

    private fun breakoutBars(origin: Instant): List<ObservedBar> {
        val prior = (0 until 20).map { index ->
            val start = origin.plusSeconds(300L * index)
            ObservedBar(start, start.plusSeconds(300), 10_000L, 10_050L, 9_950L)
        }
        val start = origin.plusSeconds(300L * 20)
        return prior + ObservedBar(start, start.plusSeconds(300), 10_100L, 10_150L, 10_000L)
    }

    private class RecordingEntry : DemoEntrySubmit {
        val calls = mutableListOf<Triple<String, BigDecimal, Set<String>>>()

        override fun submit(
            instrumentId: String,
            amount: BigDecimal,
            heldInstrumentIds: Set<String>,
            leverage: Int?,
        ): DemoOpenResult {
            calls += Triple(instrumentId, amount, heldInstrumentIds)
            return DemoOpenResult("ACCEPTED", "OK", 200, "9001")
        }
    }
}
