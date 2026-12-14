package com.tradingagent.modules.brain

import java.time.Instant

enum class BrainConfidence {
    BASSA,
    MEDIA,
    ALTA,
}

enum class ManagerDecision {
    PROPONI,
    SCARTA,
}

data class AnalystRequest(
    val tickers: List<String>,
    val diaryNotes: List<String>,
    val asOf: Instant,
)

data class AnalystBrief(
    val summary: String,
    val sources: List<String>,
    val generatedAt: Instant,
    val provider: String,
    val ok: Boolean = true,
)

data class ManagerRequest(
    val action: String,
    val instrumentId: String,
    val instrumentLabel: String,
    val direction: String,
    val notionalMinor: Long?,
    val ruleReason: String,
    val morningBrief: AnalystBrief?,
    val diaryNotes: List<String>,
    val openPositionsCount: Int,
    val investedMinor: Long,
    val maxExposureMinor: Long,
    val asOf: Instant,
)

data class ManagerVerdict(
    val decision: ManagerDecision,
    val reason: String,
    val confidence: BrainConfidence,
    val provider: String,
    val evaluatedAt: Instant,
) {
    fun approves(): Boolean = decision == ManagerDecision.PROPONI
}
