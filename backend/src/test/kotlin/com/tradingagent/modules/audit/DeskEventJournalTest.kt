package com.tradingagent.modules.audit

import com.tradingagent.modules.approval.ProposalAction
import com.tradingagent.modules.approval.ProposalStore
import com.tradingagent.modules.approval.TelegramApprovalCoordinator
import com.tradingagent.modules.brain.DiaryStore
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.notify.MockTelegramClient
import com.tradingagent.modules.notify.TelegramIncomingMessage
import com.tradingagent.modules.notify.TelegramUpdatesBatch
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.oms.PortfolioStop
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.math.BigDecimal
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

class DeskEventJournalTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `persists daily jsonl events and reloads them after restart`() {
        val day1 = Instant.parse("2026-12-13T10:00:00Z")
        val day2 = Instant.parse("2026-12-14T08:30:00Z")
        var now = day1

        val journal = DeskEventJournal(dir = tempDir, clock = { now }, zoneId = ZoneOffset.UTC)
        journal.record("DECISION_SIGNAL", "Segnale ENTER su BTC", "100109", "BTC", mapOf("rule" to "breakout"))
        journal.record("AI_MANAGER_VERDICT", "Gestore AI PROPONI", "100109", "BTC")

        now = day2
        journal.record("BOT_STOPPED", "Bot fermato da Console")

        assertTrue(Files.isRegularFile(tempDir.resolve("2026-12-13.jsonl")))
        assertTrue(Files.isRegularFile(tempDir.resolve("2026-12-14.jsonl")))
        assertEquals(listOf("2026-12-14", "2026-12-13"), journal.availableDays())

        val reloaded = DeskEventJournal(dir = tempDir, clock = { day2 }, zoneId = ZoneOffset.UTC)
        assertEquals(1, reloaded.list(LocalDate.of(2026, 12, 14)).size)
        assertEquals(2, reloaded.list(LocalDate.of(2026, 12, 13)).size)
        assertEquals("AI_MANAGER_VERDICT", reloaded.list(LocalDate.of(2026, 12, 13)).first().type)
    }

    @Test
    fun `coordinator records proposal, execution, stop, and diary events in journal`() {
        val now = Instant.parse("2026-12-14T08:30:00Z")
        val journal = DeskEventJournal(dir = tempDir.resolve("eventi"), clock = { now }, zoneId = ZoneOffset.UTC)
        val store = ProposalStore()
        val telegram = MockTelegramClient()
        val killSwitch = KillSwitch()
        val portfolioStop = PortfolioStop(killSwitch)
        val coordinator = TelegramApprovalCoordinator(
            proposalStore = store,
            telegram = telegram,
            diaryStore = DiaryStore(tempDir.resolve("appunti.md")),
            killSwitch = killSwitch,
            portfolioStop = portfolioStop,
            entriesBlocked = { killSwitch.armed() || portfolioStop.tripped() },
            executeProposal = { DemoOpenResult("ACCEPTED", "OK", 200, "ORD-7") },
            statusTextProvider = { "OK" },
            eventJournal = journal,
            clock = { now },
        )

        val prop = store.propose(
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
        ).proposal

        coordinator.notifyProposal(prop)
        coordinator.approve(prop.id, source = "Console")
        telegram.enqueue(
            TelegramUpdatesBatch(
                messages = listOf(
                    TelegramIncomingMessage(1L, "5755765380", "/stop"),
                    TelegramIncomingMessage(2L, "5755765380", "/diario BTC nota test"),
                ),
                nextOffset = 3L,
            ),
        )
        coordinator.pollOnce(timeoutSeconds = 0)

        val types = journal.list(LocalDate.of(2026, 12, 14)).map { it.type }
        assertTrue(types.containsAll(listOf("PROPOSAL_CREATED", "ORDER_EXECUTED", "BOT_STOPPED", "DIARY_NOTE")))
    }
}
