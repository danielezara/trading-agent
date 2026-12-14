package com.tradingagent.modules.decision

import com.tradingagent.modules.audit.AuditLog
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.FullAiVerdict
import com.tradingagent.modules.brain.ManagerDecision
import com.tradingagent.modules.brain.ManagerVerdict
import com.tradingagent.modules.brain.MockFullAiBrain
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
import com.tradingagent.modules.configuration.DecisionMode
import com.tradingagent.modules.configuration.DecisionModeStore
import com.tradingagent.modules.configuration.EvidenceGate
import com.tradingagent.modules.ingestion.IngestionPipeline
import com.tradingagent.modules.operational.OperationalStateService
import com.tradingagent.modules.risk.PolicyGate
import com.tradingagent.modules.strategy.StrategyEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

class DecisionModeCycleTest {
    @TempDir
    lateinit var tempDir: Path

    private val now = Instant.parse("2026-12-14T09:00:00Z")

    private fun breakoutBars(): List<ObservedBar> {
        val origin = now.minusSeconds(300L * 22)
        val prior = (0 until 20).map { index ->
            val start = origin.plusSeconds(300L * index)
            ObservedBar(start, start.plusSeconds(300), 10_000L, 10_050L, 9_950L)
        }
        return prior + ObservedBar(origin.plusSeconds(300L * 20), origin.plusSeconds(300L * 21), 10_100L, 10_150L, 10_000L)
    }

    private fun flatBars(): List<ObservedBar> {
        val origin = now.minusSeconds(300L * 22)
        return (0 until 21).map { index ->
            val start = origin.plusSeconds(300L * index)
            ObservedBar(start, start.plusSeconds(300), 10_000L, 10_050L, 9_950L)
        }
    }

    @Test
    fun `full deterministic mode skips manager brain even when manager would reject`() {
        val sent = mutableListOf<String>()
        val manager = MockManagerBrain {
            ManagerVerdict(ManagerDecision.SCARTA, "Veto", BrainConfidence.ALTA, "mock", now)
        }
        val modeStore = DecisionModeStore(DecisionMode.FULL_DETERMINISTIC, tempDir.resolve("mode.txt"))
        val cycle = DecisionCycle(
            strategyEngine = StrategyEngine(),
            ingestionPipeline = IngestionPipeline.fromClasspath(),
            evidenceGate = EvidenceGate(),
            operationalStateService = OperationalStateService(clock = { now }),
            configurationService = ConfigurationService(),
            auditLog = AuditLog(),
            policyGate = PolicyGate(),
            clock = { now },
            closedBars = ClosedBarSource { ObservedBars(0, emptyList()) },
            reportedRates = ReportedRateSource { listOf(ReportedRate("EUR", "USD", "1.08")) },
            entryCandidates = EntryCandidates { _, _ ->
                listOf(ObservedInstrumentBars("100109", "Crypto", breakoutBars(), entryAllowed = true))
            },
            demoEntries = DemoEntrySubmit { id, amount, _, _ ->
                sent += "$id:$amount"
                DemoOpenResult("ACCEPTED", "OK", 200, "ORD-1")
            },
            programPositions = ProgramPositions(),
            breakout = true,
            managerBrain = manager,
            decisionModeProvider = { modeStore.current() },
        )

        val recorded = cycle.record()
        assertEquals(DecisionMode.FULL_DETERMINISTIC, recorded.decisionMode)
        assertNull(recorded.managerVerdict)
        assertEquals(0, manager.requests.size)
        assertEquals("ACCEPTED", recorded.demoEntry.status)
        assertEquals(1, sent.size)
    }

    @Test
    fun `full ai mode proposes enter on valid candidate and ignores non-whitelisted target`() {
        val sent = mutableListOf<String>()
        val modeStore = DecisionModeStore(DecisionMode.FULL_AI, tempDir.resolve("mode2.txt"))
        var targetId = "999999" // invalid instrument not in whitelist
        val fullAi = MockFullAiBrain { req ->
            FullAiVerdict("ENTER", targetId, "Momentum forte", BrainConfidence.ALTA, "mock", req.asOf)
        }
        val cycle = DecisionCycle(
            strategyEngine = StrategyEngine(),
            ingestionPipeline = IngestionPipeline.fromClasspath(),
            evidenceGate = EvidenceGate(),
            operationalStateService = OperationalStateService(clock = { now }),
            configurationService = ConfigurationService(),
            auditLog = AuditLog(),
            policyGate = PolicyGate(),
            clock = { now },
            closedBars = ClosedBarSource { ObservedBars(0, emptyList()) },
            reportedRates = ReportedRateSource { listOf(ReportedRate("EUR", "USD", "1.08")) },
            entryCandidates = EntryCandidates { _, _ ->
                listOf(ObservedInstrumentBars("100109", "Crypto", flatBars(), entryAllowed = true))
            },
            demoEntries = DemoEntrySubmit { id, amount, _, _ ->
                sent += "$id:$amount"
                DemoOpenResult("ACCEPTED", "OK", 200, "ORD-2")
            },
            programPositions = ProgramPositions(),
            breakout = true,
            decisionModeProvider = { modeStore.current() },
            fullAiBrain = fullAi,
            fullAiMinInterval = Duration.ZERO,
        )

        val blocked = cycle.record()
        assertEquals("NO-TRADE", blocked.rule.action)
        assertEquals("full_ai_blocked", blocked.rule.reason)
        assertTrue(sent.isEmpty())

        targetId = "100109"
        val allowed = cycle.record()
        assertEquals("ENTER", allowed.rule.action)
        assertEquals("ACCEPTED", allowed.demoEntry.status)
        assertEquals(1, sent.size)
    }

    @Test
    fun `decision mode store persists across reload`() {
        val file = tempDir.resolve("decision-mode.txt")
        val store1 = DecisionModeStore(DecisionMode.HYBRID, file)
        store1.set(DecisionMode.FULL_AI)

        val store2 = DecisionModeStore(DecisionMode.HYBRID, file)
        assertEquals(DecisionMode.FULL_AI, store2.current())
    }
}
