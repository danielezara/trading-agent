package com.tradingagent.modules.brain

import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList

fun interface AnalystBrain {
    fun summarize(request: AnalystRequest): AnalystBrief
}

fun interface ManagerBrain {
    fun evaluate(request: ManagerRequest): ManagerVerdict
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

class MorningBriefService(
    private val analyst: AnalystBrain,
    private val diaryStore: DiaryStore,
    private val tickersProvider: () -> List<String>,
    private val clock: () -> Instant = Instant::now,
) {
    @Volatile
    private var latestBrief: AnalystBrief? = null

    fun current(): AnalystBrief? = latestBrief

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
        return brief
    }
}
