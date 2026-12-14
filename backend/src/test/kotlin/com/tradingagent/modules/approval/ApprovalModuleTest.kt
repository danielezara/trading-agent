package com.tradingagent.modules.approval

import com.tradingagent.modules.brain.DiaryStore
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.configuration.ApprovalPolicyStore
import com.tradingagent.modules.configuration.ExecutionApprovalMode
import com.tradingagent.modules.notify.MockTelegramClient
import com.tradingagent.modules.notify.TelegramCallbackEvent
import com.tradingagent.modules.notify.TelegramIncomingMessage
import com.tradingagent.modules.notify.TelegramUpdatesBatch
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.oms.PortfolioStop
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigDecimal
import java.nio.file.Path
import java.time.Duration
import java.time.Instant

class ApprovalModuleTest {
    @TempDir
    lateinit var tempDir: Path

    private fun newCoordinator(
        nowRef: () -> Instant,
        executeResult: DemoOpenResult = DemoOpenResult("ACCEPTED", "OK", 200, "ORD-1"),
        executedProposals: MutableList<TradeProposal> = mutableListOf(),
    ): Triple<ProposalStore, MockTelegramClient, TelegramApprovalCoordinator> {
        val store = ProposalStore(ttl = Duration.ofMinutes(10))
        val telegram = MockTelegramClient()
        val diary = DiaryStore(tempDir.resolve("appunti.md"))
        val killSwitch = KillSwitch()
        val portfolioStop = PortfolioStop(killSwitch)
        val coordinator = TelegramApprovalCoordinator(
            proposalStore = store,
            telegram = telegram,
            diaryStore = diary,
            killSwitch = killSwitch,
            portfolioStop = portfolioStop,
            entriesBlocked = { killSwitch.armed() || portfolioStop.tripped() },
            executeProposal = { prop ->
                executedProposals += prop
                executeResult
            },
            statusTextProvider = { "SIMULAZIONE · Stato bot: ATTIVO" },
            clock = nowRef,
        )
        return Triple(store, telegram, coordinator)
    }

    @Test
    fun `propose deduplicates active pending proposal for same action and instrument`() {
        val now = Instant.parse("2026-12-14T08:00:00Z")
        val store = ProposalStore()
        val first = store.propose(
            action = ProposalAction.OPEN,
            instrumentId = "100109",
            instrumentLabel = "BTC",
            amountUsd = BigDecimal("75"),
            leverage = 1,
            ruleReason = "breakout",
            managerDecision = "PROPONI",
            managerReason = "Trend solido",
            managerConfidence = "ALTA",
            now = now,
        )
        val second = store.propose(
            action = ProposalAction.OPEN,
            instrumentId = "100109",
            instrumentLabel = "BTC",
            amountUsd = BigDecimal("75"),
            leverage = 1,
            ruleReason = "breakout",
            managerDecision = "PROPONI",
            managerReason = "Trend solido",
            managerConfidence = "ALTA",
            now = now.plusSeconds(20),
        )
        assertTrue(first.created)
        assertFalse(second.created)
        assertEquals(first.proposal.id, second.proposal.id)
    }

    @Test
    fun `telegram approve executes once and rejects double tap`() {
        val now = Instant.parse("2026-12-14T08:00:00Z")
        val executed = mutableListOf<TradeProposal>()
        val (store, telegram, coordinator) = newCoordinator({ now }, executedProposals = executed)

        val prop = store.propose(
            action = ProposalAction.OPEN,
            instrumentId = "100109",
            instrumentLabel = "BTC",
            amountUsd = BigDecimal("75"),
            leverage = 1,
            ruleReason = "breakout",
            managerDecision = "PROPONI",
            managerReason = "Ok",
            managerConfidence = "MEDIA",
            now = now,
        ).proposal

        assertTrue(coordinator.notifyProposal(prop))
        assertEquals(1, telegram.sentMessages.size)
        assertEquals(2, telegram.sentMessages[0].buttons[0].size)

        telegram.enqueue(
            TelegramUpdatesBatch(
                callbacks = listOf(
                    TelegramCallbackEvent(1L, "cb-1", "5755765380", "APPROVE:${prop.id}"),
                    TelegramCallbackEvent(2L, "cb-2", "5755765380", "APPROVE:${prop.id}"),
                ),
                nextOffset = 3L,
            ),
        )
        coordinator.pollOnce(timeoutSeconds = 0)

        assertEquals(1, executed.size)
        assertEquals(ProposalStatus.EXECUTED, store.recent(1).single().status)
        assertEquals(2, telegram.answeredCallbacks.size)
        assertTrue(telegram.answeredCallbacks[0].text.contains("eseguito"))
        assertTrue(telegram.answeredCallbacks[1].text.contains("già gestita"))
    }

    @Test
    fun `expired proposal after 10 minutes cannot be executed`() {
        var now = Instant.parse("2026-12-14T08:00:00Z")
        val executed = mutableListOf<TradeProposal>()
        val (store, telegram, coordinator) = newCoordinator({ now }, executedProposals = executed)

        val prop = store.propose(
            action = ProposalAction.OPEN,
            instrumentId = "100110",
            instrumentLabel = "ETH",
            amountUsd = BigDecimal("75"),
            leverage = 1,
            ruleReason = "breakout",
            managerDecision = "PROPONI",
            managerReason = "Ok",
            managerConfidence = "MEDIA",
            now = now,
        ).proposal

        now = now.plusSeconds(601)
        telegram.enqueue(
            TelegramUpdatesBatch(
                callbacks = listOf(TelegramCallbackEvent(10L, "cb-exp", "5755765380", "APPROVE:${prop.id}")),
                nextOffset = 11L,
            ),
        )
        coordinator.pollOnce(timeoutSeconds = 0)

        assertTrue(executed.isEmpty())
        assertEquals(ProposalStatus.EXPIRED, store.recent(1).single().status)
        assertTrue(telegram.answeredCallbacks.single().text.contains("scaduta"))
    }

    @Test
    fun `commands stop, riprendi, stato, riproponi, and diario work via telegram`() {
        val now = Instant.parse("2026-12-14T08:00:00Z")
        val store = ProposalStore()
        val telegram = MockTelegramClient()
        val diary = DiaryStore(tempDir.resolve("appunti.md"))
        val killSwitch = KillSwitch()
        val portfolioStop = PortfolioStop(killSwitch)
        val coordinator = TelegramApprovalCoordinator(
            proposalStore = store,
            telegram = telegram,
            diaryStore = diary,
            killSwitch = killSwitch,
            portfolioStop = portfolioStop,
            entriesBlocked = { killSwitch.armed() || portfolioStop.tripped() },
            executeProposal = { DemoOpenResult("ACCEPTED", "OK") },
            statusTextProvider = { "SIMULAZIONE · Stato bot: OK" },
            clock = { now },
        )

        store.propose(
            action = ProposalAction.OPEN,
            instrumentId = "100109",
            instrumentLabel = "BTC",
            amountUsd = BigDecimal("75"),
            leverage = 1,
            ruleReason = "breakout",
            managerDecision = "PROPONI",
            managerReason = "Ok",
            managerConfidence = "ALTA",
            now = now,
        )

        telegram.enqueue(
            TelegramUpdatesBatch(
                messages = listOf(
                    TelegramIncomingMessage(1L, "5755765380", "/stop"),
                    TelegramIncomingMessage(2L, "5755765380", "/stato"),
                    TelegramIncomingMessage(3L, "5755765380", "/diario BTC evitare ingressi su news FOMC"),
                    TelegramIncomingMessage(4L, "5755765380", "/riproponi"),
                    TelegramIncomingMessage(5L, "5755765380", "/riprendi"),
                ),
                nextOffset = 6L,
            ),
        )
        coordinator.pollOnce(timeoutSeconds = 0)

        assertFalse(killSwitch.armed())
        assertEquals(1, diary.readNotes().size)
        assertTrue(diary.readNotes().single().contains("["))
        assertTrue(diary.readNotes().single().contains("BTC"))
        assertEquals(5, telegram.sentMessages.size)
        assertTrue(telegram.sentMessages[0].text.contains("fermato"))
        assertTrue(telegram.sentMessages[1].text.contains("Stato bot: OK"))
        assertTrue(telegram.sentMessages[2].text.contains("Appunto salvato [BTC]"))
        assertTrue(telegram.sentMessages[3].text.contains("Proposta #"))
        assertTrue(telegram.sentMessages[4].text.contains("riattivato"))
    }

    @Test
    fun `approval policy store persists and telegram conferma command toggles it`() {
        val now = Instant.parse("2026-12-14T15:00:00Z")
        val file = tempDir.resolve("approval-mode.txt")
        val approvalStore = ApprovalPolicyStore(ExecutionApprovalMode.REQUIRE_CONFIRMATION, file)
        assertTrue(approvalStore.requiresConfirmation())

        val store = ProposalStore()
        val telegram = MockTelegramClient()
        val killSwitch = KillSwitch()
        val portfolioStop = PortfolioStop(killSwitch)
        val coordinator = TelegramApprovalCoordinator(
            proposalStore = store,
            telegram = telegram,
            diaryStore = DiaryStore(tempDir.resolve("appunti2.md")),
            killSwitch = killSwitch,
            portfolioStop = portfolioStop,
            entriesBlocked = { false },
            executeProposal = { DemoOpenResult("ACCEPTED", "OK") },
            statusTextProvider = { "OK" },
            approvalPolicyStore = approvalStore,
            clock = { now },
        )

        telegram.enqueue(
            TelegramUpdatesBatch(
                messages = listOf(TelegramIncomingMessage(1L, "5755765380", "/conferma off")),
                nextOffset = 2L,
            ),
        )
        coordinator.pollOnce(timeoutSeconds = 0)

        assertFalse(approvalStore.requiresConfirmation())
        assertEquals(ExecutionApprovalMode.NOTIFY_ONLY, ApprovalPolicyStore(file = file).current())
        assertTrue(telegram.sentMessages.single().text.contains("Solo notifica"))
    }
}
