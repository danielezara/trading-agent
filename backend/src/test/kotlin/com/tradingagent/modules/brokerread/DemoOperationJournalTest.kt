package com.tradingagent.modules.brokerread

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.time.Instant

class DemoOperationJournalTest {
    @TempDir
    lateinit var temp: Path

    @Test
    fun `records manual and bot sources and reloads from disk`() {
        val file = temp.resolve("ops.jsonl")
        val journal = DemoOperationJournal(file = file, clock = { Instant.parse("2026-11-28T19:00:00Z") })
        journal.record(
            action = OperationAction.OPEN,
            source = OperationSource.MANUALE,
            status = "ACCEPTED",
            instrumentId = "100109",
            amount = "15 USD",
        )
        journal.record(
            action = OperationAction.CLOSE,
            source = OperationSource.BOT,
            status = "ACCEPTED",
            instrumentId = "100109",
            positionId = "1",
            pnl = "-0.10 USD",
        )
        assertEquals(2, journal.list().size)
        assertEquals(OperationSource.BOT, journal.list().first().source)
        assertEquals(OperationSource.MANUALE, journal.list().last().source)

        val reloaded = DemoOperationJournal(file = file)
        assertEquals(2, reloaded.list().size)
        assertEquals("bot".uppercase(), reloaded.list().first().source.name)
    }
}
