package com.tradingagent.modules.brain

import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.CopyOnWriteArrayList

fun interface AnalystBrain {
    fun summarize(request: AnalystRequest): AnalystBrief
}

fun interface ManagerBrain {
    fun evaluate(request: ManagerRequest): ManagerVerdict
}

fun interface FullAiBrain {
    fun decide(request: FullAiRequest): FullAiVerdict
}

object DisabledAnalystBrain : AnalystBrain {
    override fun summarize(request: AnalystRequest): AnalystBrief = AnalystBrief(
        summary = "Analista AI disattivato: imposta GEMINI_API_KEY per abilitare il riassunto notizie.",
        sources = emptyList(),
        generatedAt = request.asOf,
        provider = "disabled",
        ok = false,
    )
}

object DisabledManagerBrain : ManagerBrain {
    override fun evaluate(request: ManagerRequest): ManagerVerdict = ManagerVerdict(
        decision = ManagerDecision.PROPONI,
        reason = "Gestore AI non configurato (GEMINI_API_KEY assente): segnale lasciato alle regole.",
        confidence = BrainConfidence.BASSA,
        provider = "disabled",
        evaluatedAt = request.asOf,
    )
}

object DisabledFullAiBrain : FullAiBrain {
    override fun decide(request: FullAiRequest): FullAiVerdict = FullAiVerdict(
        action = "HOLD",
        instrumentId = null,
        reason = "Full AI disattivato: imposta GEMINI_API_KEY per abilitare.",
        confidence = BrainConfidence.BASSA,
        provider = "disabled",
        evaluatedAt = request.asOf,
    )
}

/** Deterministic offline test double ("gemello finto") for AnalystBrain. */
class MockAnalystBrain(
    private val responder: (AnalystRequest) -> AnalystBrief = { req ->
        AnalystBrief(
            summary = "Sintesi simulata per ${req.tickers.joinToString(", ").ifEmpty { "nessun titolo" }}.",
            sources = listOf("https://example.test/news"),
            generatedAt = req.asOf,
            provider = "mock",
            ok = true,
        )
    },
) : AnalystBrain {
    val requests = CopyOnWriteArrayList<AnalystRequest>()

    override fun summarize(request: AnalystRequest): AnalystBrief {
        requests += request
        return responder(request)
    }
}

/** Deterministic offline test double ("gemello finto") for ManagerBrain. */
class MockManagerBrain(
    private val responder: (ManagerRequest) -> ManagerVerdict = { req ->
        ManagerVerdict(
            decision = ManagerDecision.PROPONI,
            reason = "Segnale ${req.action} coerente con il trend di ${req.instrumentLabel}.",
            confidence = BrainConfidence.MEDIA,
            provider = "mock",
            evaluatedAt = req.asOf,
        )
    },
) : ManagerBrain {
    val requests = CopyOnWriteArrayList<ManagerRequest>()

    override fun evaluate(request: ManagerRequest): ManagerVerdict {
        requests += request
        return responder(request)
    }
}

/** Deterministic offline test double for FullAiBrain. */
class MockFullAiBrain(
    private val responder: (FullAiRequest) -> FullAiVerdict = { req ->
        FullAiVerdict(
            action = "HOLD",
            instrumentId = null,
            reason = "Nessuna opportunità simulata in modalità Full AI.",
            confidence = BrainConfidence.MEDIA,
            provider = "mock",
            evaluatedAt = req.asOf,
        )
    },
) : FullAiBrain {
    val requests = CopyOnWriteArrayList<FullAiRequest>()

    override fun decide(request: FullAiRequest): FullAiVerdict {
        requests += request
        return responder(request)
    }
}

class MorningBriefService(
    private val analyst: AnalystBrain,
    private val diaryStore: DiaryStore,
    private val tickersProvider: () -> List<String>,
    private val clock: () -> Instant = Instant::now,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
    private val onRefreshed: (AnalystBrief) -> Unit = {},
) {
    @Volatile
    private var latestBrief: AnalystBrief? = null

    fun current(): AnalystBrief? = latestBrief

    @Synchronized
    fun refresh(): AnalystBrief {
        val request = AnalystRequest(
            tickers = tickersProvider().distinct(),
            diaryNotes = diaryStore.readNotes(),
            asOf = clock(),
        )
        val brief = try {
            analyst.summarize(request)
        } catch (_: Exception) {
            AnalystBrief(
                summary = "Aggiornamento notizie non riuscito.",
                sources = emptyList(),
                generatedAt = request.asOf,
                provider = "error",
                ok = false,
            )
        }
        latestBrief = brief
        runCatching { onRefreshed(brief) }
        return brief
    }

    @Synchronized
    fun refreshIfStale(maxAge: Duration = Duration.ofMinutes(30), now: Instant = clock()): AnalystBrief {
        val existing = latestBrief
        if (existing != null && existing.ok && Duration.between(existing.generatedAt, now) < maxAge) {
            return existing
        }
        return refresh()
    }

    fun startDailySchedule(hour: Int = 8, minute: Int = 30) {
        val targetTime = LocalTime.of(hour, minute)
        Thread({
            while (!Thread.currentThread().isInterrupted) {
                val nowZoned = ZonedDateTime.ofInstant(clock(), zoneId)
                var nextRun = ZonedDateTime.of(nowZoned.toLocalDate(), targetTime, zoneId)
                if (!nextRun.isAfter(nowZoned)) {
                    nextRun = nextRun.plusDays(1)
                }
                val waitMillis = Duration.between(nowZoned, nextRun).toMillis().coerceAtLeast(1_000L)
                try {
                    Thread.sleep(waitMillis)
                    refresh()
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    // keep schedule alive
                }
            }
        }, "morning-brief-${hour}h${minute}").apply {
            isDaemon = true
            start()
        }
    }
}
