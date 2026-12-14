package com.tradingagent.modules.decision

import com.tradingagent.modules.approval.ProposalStatus
import com.tradingagent.modules.approval.ProposalStore
import com.tradingagent.modules.approval.TelegramApprovalCoordinator
import com.tradingagent.modules.audit.AuditLog
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.DiaryStore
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
import com.tradingagent.modules.notify.MockTelegramClient
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.oms.PortfolioStop
import com.tradingagent.modules.operational.OperationalStateService
import com.tradingagent.modules.risk.PolicyGate
import com.tradingagent.modules.strategy.StrategyEngine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant

class DecisionCycleApprovalTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `when approval is required, enter creates proposal and executes only after approve`() {
        val now = Instant.parse("2026-12-14T08:00:00Z")
        val origin = now.minusSeconds(300L * 22)
        val prior = (0 until 20).map { index ->
            val start = origin.plusSeconds(300L * index)
            ObservedBar(start, start.plusSeconds(300), 10_000L, 10_050L, 9_950L)
        }
        val bars = prior + ObservedBar(origin.plusSeconds(300L * 20), origin.plusSeconds(300L * 21), 10_100L, 10_150L, 10_000L)
        val candidate = ObservedInstrumentBars("100109", "Crypto", bars, entryAllowed = true, includeLeverage = true)

        val sentOrders = mutableListOf<String>()
        val proposalStore = ProposalStore()
        val telegram = MockTelegramClient()
        val positions = ProgramPositions()
        val killSwitch = KillSwitch()
        val portfolioStop = PortfolioStop(killSwitch)
        lateinit var coordinator: TelegramApprovalCoordinator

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
            entryCandidates = EntryCandidates { _, _ -> listOf(candidate) },
            demoEntries = DemoEntrySubmit { id, amount, _, _ ->
                sentOrders += "$id:$amount"
                DemoOpenResult("ACCEPTED", "OK", 200, "ORD-99")
            },
            programPositions = positions,
            breakout = true,
            managerBrain = MockManagerBrain {
                ManagerVerdict(
                    decision = ManagerDecision.PROPONI,
                    reason = "Breakout confermato",
                    confidence = BrainConfidence.ALTA,
                    provider = "mock",
                    evaluatedAt = now,
                )
            },
            instrumentLabelProvider = { "BTC" },
            proposalStore = proposalStore,
            requireApproval = { telegram.isConfigured() },
            onProposalCreated = { coordinator.notifyProposal(it) },
        )

        coordinator = TelegramApprovalCoordinator(
            proposalStore = proposalStore,
            telegram = telegram,
            diaryStore = DiaryStore(tempDir.resolve("appunti.md")),
            killSwitch = killSwitch,
            portfolioStop = portfolioStop,
            entriesBlocked = { false },
            executeProposal = { cycle.executeApprovedProposal(it) },
            statusTextProvider = { "OK" },
            clock = { now },
        )

        val recorded = cycle.record()
        assertEquals("PENDING_APPROVAL", recorded.demoEntry.status)
        assertTrue(sentOrders.isEmpty())
        assertEquals(0, positions.count())
        assertEquals(1, telegram.sentMessages.size)

        val proposal = proposalStore.pending(now).single()
        val approval = coordinator.approve(proposal.id, source = "Telegram")
        assertTrue(approval.ok)
        assertEquals(ProposalStatus.EXECUTED, approval.proposal?.status)
        assertEquals(1, sentOrders.size)
        assertEquals(1, positions.count())
    }
}
