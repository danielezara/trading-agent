package com.tradingagent.modules.brain

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Duration
import java.time.Instant
import java.time.LocalDate

class BrainModuleTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `diary store persists at most 10 lines and reloads cleanly`() {
        val path = tempDir.resolve("diario/appunti.md")
        val store = DiaryStore(path)
        assertTrue(store.readNotes().isEmpty())

        (1..12).forEach { idx ->
            store.appendNote(LocalDate.of(2026, 12, 13), "btc", "Lezione numero $idx\ncon a capo")
        }

        val reloaded = DiaryStore(path).readNotes()
        assertEquals(DiaryStore.MAX_NOTES, reloaded.size)
        assertTrue(reloaded.first().contains("[2026-12-13 | BTC] Lezione numero 3"))
        assertTrue(reloaded.last().contains("[2026-12-13 | BTC] Lezione numero 12 con a capo"))
    }

    @Test
    fun `morning brief service passes diary notes and handles analyst errors gracefully`() {
        val diary = DiaryStore(tempDir.resolve("appunti.md"))
        diary.appendNote(LocalDate.of(2026, 12, 12), "ETH", "Evita ingressi prima dei dati CPI")
        val mockAnalyst = MockAnalystBrain()
        val now = Instant.parse("2026-12-13T08:00:00Z")

        val service = MorningBriefService(
            analyst = mockAnalyst,
            diaryStore = diary,
            tickersProvider = { listOf("BTC", "ETH", "BTC") },
            clock = { now },
        )

        val brief = service.refresh()
        assertTrue(brief.ok)
        assertEquals("mock", brief.provider)
        assertEquals(listOf("BTC", "ETH"), mockAnalyst.requests.single().tickers)
        assertEquals(1, mockAnalyst.requests.single().diaryNotes.size)
        assertEquals(brief, service.current())

        val failingService = MorningBriefService(
            analyst = AnalystBrain { throw IllegalStateException("network down") },
            diaryStore = diary,
            tickersProvider = { listOf("BTC") },
            clock = { now },
        )
        val failed = failingService.refresh()
        assertFalse(failed.ok)
        assertEquals("error", failed.provider)
    }

    @Test
    fun `refreshIfStale reuses fresh brief and refreshes after 30 minutes`() {
        val diary = DiaryStore(tempDir.resolve("appunti-stale.md"))
        val mockAnalyst = MockAnalystBrain()
        var now = Instant.parse("2026-12-14T07:30:00Z")
        val service = MorningBriefService(
            analyst = mockAnalyst,
            diaryStore = diary,
            tickersProvider = { listOf("HEDJ", "EWP") },
            clock = { now },
        )

        service.refreshIfStale(Duration.ofMinutes(30), now)
        assertEquals(1, mockAnalyst.requests.size)

        now = now.plusSeconds(20 * 60)
        service.refreshIfStale(Duration.ofMinutes(30), now)
        assertEquals(1, mockAnalyst.requests.size)

        now = now.plusSeconds(11 * 60)
        service.refreshIfStale(Duration.ofMinutes(30), now)
        assertEquals(2, mockAnalyst.requests.size)
    }
}
