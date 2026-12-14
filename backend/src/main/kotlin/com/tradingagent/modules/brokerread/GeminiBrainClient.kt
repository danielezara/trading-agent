package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.tradingagent.modules.brain.AnalystBrain
import com.tradingagent.modules.brain.AnalystBrief
import com.tradingagent.modules.brain.AnalystRequest
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.FullAiBrain
import com.tradingagent.modules.brain.FullAiRequest
import com.tradingagent.modules.brain.FullAiVerdict
import com.tradingagent.modules.brain.ManagerBrain
import com.tradingagent.modules.brain.ManagerDecision
import com.tradingagent.modules.brain.ManagerRequest
import com.tradingagent.modules.brain.ManagerVerdict
import java.math.BigDecimal
import java.net.URI
import java.time.Instant

data class GeminiKeySlot(
    val configured: Boolean,
    val model: String,
    private val apiKey: String?,
) {
    fun headers(): Map<String, String> =
        if (apiKey.isNullOrBlank()) emptyMap() else mapOf("x-goog-api-key" to apiKey)

    override fun toString(): String = "GeminiKeySlot(configured=$configured, model=$model)"

    companion object {
        const val API_KEY_ENV: String = "GEMINI_API_KEY"
        const val MODEL_ENV: String = "GEMINI_MODEL"
        const val DEFAULT_MODEL: String = "gemini-2.5-flash"
        private val safeModel = Regex("[A-Za-z0-9._-]{1,80}")

        fun fromEnvironment(env: Map<String, String> = System.getenv()): GeminiKeySlot {
            val rawKey = env[API_KEY_ENV]?.trim()?.takeIf { it.isNotEmpty() }
            val rawModel = env[MODEL_ENV]?.trim()?.takeIf { safeModel.matches(it) } ?: DEFAULT_MODEL
            return GeminiKeySlot(
                configured = rawKey != null,
                model = rawModel,
                apiKey = rawKey,
            )
        }
    }
}

/**
 * Gemini REST adapter using HttpPost in modules.brokerread to satisfy ArchUnit HTTP boundaries.
 * Fail-closed on Manager evaluations: timeouts, HTTP errors, or malformed JSON yield SCARTA.
 */
class GeminiBrainClient(
    private val transport: HttpPost = JdkHttpPost(java.time.Duration.ofSeconds(20)),
    private val keys: () -> GeminiKeySlot = { GeminiKeySlot.fromEnvironment() },
    private val clock: () -> Instant = Instant::now,
    private val mapper: ObjectMapper = jacksonObjectMapper(),
) : AnalystBrain, ManagerBrain, FullAiBrain {

    override fun summarize(request: AnalystRequest): AnalystBrief {
        val slot = keys()
        if (!slot.configured) {
            return AnalystBrief(
                summary = "Analista Gemini non attivo: chiave GEMINI_API_KEY mancante.",
                sources = emptyList(),
                generatedAt = request.asOf,
                provider = "disabled",
                ok = false,
            )
        }
        if (request.tickers.isEmpty()) {
            return AnalystBrief(
                summary = "Nessun titolo in watchlist da analizzare.",
                sources = emptyList(),
                generatedAt = request.asOf,
                provider = "gemini:${slot.model}",
                ok = true,
            )
        }
        val payload = buildAnalystPayload(request)
        val response = try {
            transport.post(endpointFor(slot.model), slot.headers(), payload)
        } catch (_: Exception) {
            return AnalystBrief(
                summary = "Analista Gemini non raggiungibile o in timeout.",
                sources = emptyList(),
                generatedAt = clock(),
                provider = "gemini:${slot.model}",
                ok = false,
            )
        }
        if (response.status != 200) {
            return AnalystBrief(
                summary = "Analista Gemini ha risposto HTTP ${response.status}.",
                sources = emptyList(),
                generatedAt = clock(),
                provider = "gemini:${slot.model}",
                ok = false,
            )
        }
        return parseAnalystResponse(response.body, slot.model)
    }

    override fun evaluate(request: ManagerRequest): ManagerVerdict {
        val slot = keys()
        if (!slot.configured) {
            return failClosed(
                reason = "Chiave GEMINI_API_KEY assente durante la valutazione: segnale scartato.",
                provider = "gemini:${slot.model}",
                at = request.asOf,
            )
        }
        val payload = buildManagerPayload(request)
        val response = try {
            transport.post(endpointFor(slot.model), slot.headers(), payload)
        } catch (_: Exception) {
            return failClosed(
                reason = "Gestore Gemini in timeout o non raggiungibile: segnale scartato.",
                provider = "gemini:${slot.model}",
                at = clock(),
            )
        }
        if (response.status != 200) {
            return failClosed(
                reason = "Gestore Gemini ha restituito HTTP ${response.status}: segnale scartato.",
                provider = "gemini:${slot.model}",
                at = clock(),
            )
        }
        return parseManagerResponse(response.body, "gemini:${slot.model}")
    }

    override fun decide(request: FullAiRequest): FullAiVerdict {
        val slot = keys()
        if (!slot.configured) {
            return FullAiVerdict(
                action = "HOLD",
                instrumentId = null,
                reason = "Chiave GEMINI_API_KEY assente: Full AI fermo.",
                confidence = BrainConfidence.BASSA,
                provider = "gemini:${slot.model}",
                evaluatedAt = request.asOf,
            )
        }
        if (request.candidates.isEmpty()) {
            return FullAiVerdict(
                action = "HOLD",
                instrumentId = null,
                reason = "Nessun candidato disponibile per la valutazione Full AI.",
                confidence = BrainConfidence.BASSA,
                provider = "gemini:${slot.model}",
                evaluatedAt = request.asOf,
            )
        }
        val payload = buildFullAiPayload(request)
        val response = try {
            transport.post(endpointFor(slot.model), slot.headers(), payload)
        } catch (_: Exception) {
            return FullAiVerdict(
                action = "HOLD",
                instrumentId = null,
                reason = "Full AI Gemini in timeout o non raggiungibile: attende.",
                confidence = BrainConfidence.BASSA,
                provider = "gemini:${slot.model}",
                evaluatedAt = clock(),
            )
        }
        if (response.status != 200) {
            return FullAiVerdict(
                action = "HOLD",
                instrumentId = null,
                reason = "Full AI Gemini ha restituito HTTP ${response.status}: attende.",
                confidence = BrainConfidence.BASSA,
                provider = "gemini:${slot.model}",
                evaluatedAt = clock(),
            )
        }
        return parseFullAiResponse(response.body, "gemini:${slot.model}")
    }

    internal fun buildAnalystPayload(request: AnalystRequest): String {
        val notesBlock = if (request.diaryNotes.isEmpty()) {
            "Nessun appunto precedente."
        } else {
            request.diaryNotes.joinToString("\n")
        }
        val prompt = buildString {
            appendLine("Sei l'analista pre-apertura di un desk di trading simulato.")
            appendLine("Riassumi in italiano (massimo 8 righe concise) le notizie più recenti e rilevanti per questi titoli: ${request.tickers.joinToString(", ")}.")
            appendLine("Evidenzia solo fatti concreti (trimestrali, news regolatorie, macro, volatilità anomala) e cita le fonti.")
            appendLine("Non dare consigli operativi né numeri di acquisto/vendita.")
            appendLine("Appunti passati del desk:")
            appendLine(notesBlock)
        }
        val root = mapOf(
            "contents" to listOf(
                mapOf("parts" to listOf(mapOf("text" to prompt))),
            ),
            "tools" to listOf(
                mapOf("google_search" to emptyMap<String, Any>()),
            ),
            "generationConfig" to mapOf(
                "temperature" to 0.2,
                "maxOutputTokens" to 1500,
            ),
        )
        return mapper.writeValueAsString(root)
    }

    internal fun buildManagerPayload(request: ManagerRequest): String {
        val briefText = request.morningBrief?.summary?.takeIf { it.isNotBlank() } ?: "Nessuna nota del mattino disponibile."
        val notesText = if (request.diaryNotes.isEmpty()) "Nessuno." else request.diaryNotes.joinToString(" | ")
        val notionalLabel = request.notionalMinor?.let {
            "${BigDecimal.valueOf(it).movePointLeft(2).stripTrailingZeros().toPlainString()} USD"
        } ?: "chiusura posizione"
        val investedLabel = "${BigDecimal.valueOf(request.investedMinor).movePointLeft(2).stripTrailingZeros().toPlainString()} USD"
        val maxExposureLabel = "${BigDecimal.valueOf(request.maxExposureMinor).movePointLeft(2).stripTrailingZeros().toPlainString()} USD"
        val prompt = buildString {
            appendLine("Sei il gestore di un desk di trading simulato. Non hai strumenti esterni.")
            appendLine("Valuta questo segnale tecnico e rispondi ESCLUSIVAMENTE nel formato JSON richiesto:")
            appendLine("- Azione regola: ${request.action} (${request.direction})")
            appendLine("- Titolo: ${request.instrumentLabel} (id ${request.instrumentId})")
            appendLine("- Importo indicativo: $notionalLabel")
            appendLine("- Motivo tecnico: ${request.ruleReason}")
            appendLine("- Posizioni aperte del bot: ${request.openPositionsCount} | Investito: $investedLabel / tetto $maxExposureLabel")
            appendLine("- Note del mattino: $briefText")
            appendLine("- Appunti del desk: $notesText")
            appendLine("Regole: rispondi PROPONI solo se non emergono motivi evidenti di cautela dalle note/appunti; altrimenti rispondi SCARTA. In 'perche' scrivi una sola frase chiara in italiano.")
        }
        val schema = mapOf(
            "type" to "OBJECT",
            "properties" to mapOf(
                "decisione" to mapOf("type" to "STRING", "enum" to listOf("PROPONI", "SCARTA")),
                "perche" to mapOf("type" to "STRING"),
                "fiducia" to mapOf("type" to "STRING", "enum" to listOf("BASSA", "MEDIA", "ALTA")),
            ),
            "required" to listOf("decisione", "perche", "fiducia"),
        )
        val root = mapOf(
            "contents" to listOf(
                mapOf("parts" to listOf(mapOf("text" to prompt))),
            ),
            "generationConfig" to mapOf(
                "temperature" to 0.1,
                "maxOutputTokens" to 1500,
                "responseMimeType" to "application/json",
                "responseSchema" to schema,
            ),
        )
        return mapper.writeValueAsString(root)
    }

    internal fun buildFullAiPayload(request: FullAiRequest): String {
        val briefText = request.morningBrief?.summary?.takeIf { it.isNotBlank() } ?: "Nessuna nota del mattino."
        val notesText = if (request.diaryNotes.isEmpty()) "Nessuno." else request.diaryNotes.joinToString(" | ")
        val investedLabel = "${BigDecimal.valueOf(request.investedMinor).movePointLeft(2).stripTrailingZeros().toPlainString()} USD"
        val maxExposureLabel = "${BigDecimal.valueOf(request.maxExposureMinor).movePointLeft(2).stripTrailingZeros().toPlainString()} USD"
        val candidatesBlock = request.candidates.take(18).joinToString("\n") { c ->
            val state = when {
                c.heldByBot -> "APERTO_DAL_BOT"
                c.entryAllowed -> "APRIBILE"
                else -> "BLOCCATO"
            }
            "- id=${c.instrumentId} (${c.label}) [$state] close=${c.lastClose} high=${c.lastHigh} low=${c.lastLow} ultime_chiusure=[${c.recentCloses.joinToString(",")}]"
        }
        val prompt = buildString {
            appendLine("Sei il decisore autonomo (Full AI) di un desk di trading simulato su Demo eToro.")
            appendLine("Puoi proporre al massimo UNA azione tra: ENTER (solo su un titolo [APRIBILE]), EXIT (solo su un titolo [APERTO_DAL_BOT]), oppure HOLD.")
            appendLine("Posizioni aperte: ${request.openPositionsCount}/${request.maxPositions} | Investito: $investedLabel / tetto $maxExposureLabel")
            appendLine("Note del mattino: $briefText")
            appendLine("Appunti del desk: $notesText")
            appendLine("Titoli e ultime candele:")
            appendLine(candidatesBlock)
            appendLine("Rispondi ESCLUSIVAMENTE in JSON: azione ('ENTER'|'EXIT'|'HOLD'), instrument_id (stringa id o vuota se HOLD), perche (una frase chiara in italiano), fiducia ('BASSA'|'MEDIA'|'ALTA').")
        }
        val schema = mapOf(
            "type" to "OBJECT",
            "properties" to mapOf(
                "azione" to mapOf("type" to "STRING", "enum" to listOf("ENTER", "EXIT", "HOLD")),
                "instrument_id" to mapOf("type" to "STRING"),
                "perche" to mapOf("type" to "STRING"),
                "fiducia" to mapOf("type" to "STRING", "enum" to listOf("BASSA", "MEDIA", "ALTA")),
            ),
            "required" to listOf("azione", "instrument_id", "perche", "fiducia"),
        )
        val root = mapOf(
            "contents" to listOf(
                mapOf("parts" to listOf(mapOf("text" to prompt))),
            ),
            "generationConfig" to mapOf(
                "temperature" to 0.15,
                "maxOutputTokens" to 1500,
                "responseMimeType" to "application/json",
                "responseSchema" to schema,
            ),
        )
        return mapper.writeValueAsString(root)
    }

    private fun parseAnalystResponse(body: String, model: String): AnalystBrief {
        val root = runCatching { mapper.readTree(body) }.getOrNull()
            ?: return AnalystBrief("Risposta analista Gemini non valida.", emptyList(), clock(), "gemini:$model", ok = false)
        val candidate = root.path("candidates").firstOrNull()
            ?: return AnalystBrief("Nessuna sintesi restituita da Gemini.", emptyList(), clock(), "gemini:$model", ok = false)
        val text = extractCandidateText(candidate)
            ?: return AnalystBrief("Testo analista vuoto da Gemini.", emptyList(), clock(), "gemini:$model", ok = false)
        val sources = extractGroundingSources(candidate)
        return AnalystBrief(
            summary = text.trim(),
            sources = sources,
            generatedAt = clock(),
            provider = "gemini:$model",
            ok = true,
        )
    }

    private fun parseManagerResponse(body: String, provider: String): ManagerVerdict {
        val root = runCatching { mapper.readTree(body) }.getOrNull()
            ?: return failClosed("Risposta Gemini non leggibile: segnale scartato.", provider, clock())
        val candidate = root.path("candidates").firstOrNull()
            ?: return failClosed("Nessuna risposta dal gestore Gemini: segnale scartato.", provider, clock())
        val rawJson = extractCandidateText(candidate)
            ?: return failClosed("Risposta vuota dal gestore Gemini: segnale scartato.", provider, clock())
        val parsed = runCatching { mapper.readTree(stripJsonFence(rawJson)) }.getOrNull()
            ?: return failClosed("JSON del gestore Gemini non valido: segnale scartato.", provider, clock())
        val decisionRaw = parsed.get("decisione")?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()
        val reason = parsed.get("perche")?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.isNotEmpty() }
        val confidenceRaw = parsed.get("fiducia")?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()
        val decision = when (decisionRaw) {
            "PROPONI" -> ManagerDecision.PROPONI
            "SCARTA" -> ManagerDecision.SCARTA
            else -> null
        }
        val confidence = when (confidenceRaw) {
            "BASSA" -> BrainConfidence.BASSA
            "MEDIA" -> BrainConfidence.MEDIA
            "ALTA" -> BrainConfidence.ALTA
            else -> null
        }
        if (decision == null || reason == null || confidence == null) {
            return failClosed("Campi mancanti nel parere JSON di Gemini: segnale scartato.", provider, clock())
        }
        return ManagerVerdict(
            decision = decision,
            reason = reason.take(280),
            confidence = confidence,
            provider = provider,
            evaluatedAt = clock(),
        )
    }

    private fun parseFullAiResponse(body: String, provider: String): FullAiVerdict {
        fun hold(msg: String) = FullAiVerdict("HOLD", null, msg, BrainConfidence.BASSA, provider, clock())
        val root = runCatching { mapper.readTree(body) }.getOrNull() ?: return hold("Risposta Full AI non leggibile.")
        val candidate = root.path("candidates").firstOrNull() ?: return hold("Nessuna risposta Full AI.")
        val rawJson = extractCandidateText(candidate) ?: return hold("Risposta vuota Full AI.")
        val parsed = runCatching { mapper.readTree(stripJsonFence(rawJson)) }.getOrNull() ?: return hold("JSON Full AI non valido.")
        val actionRaw = parsed.get("azione")?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()
        val instId = parsed.get("instrument_id")?.takeIf { it.isTextual }?.asText()?.trim()?.ifBlank { null }
        val reason = parsed.get("perche")?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.isNotEmpty() }
        val confRaw = parsed.get("fiducia")?.takeIf { it.isTextual }?.asText()?.trim()?.uppercase()
        val action = when (actionRaw) {
            "ENTER", "EXIT", "HOLD" -> actionRaw
            else -> null
        }
        val confidence = when (confRaw) {
            "BASSA" -> BrainConfidence.BASSA
            "MEDIA" -> BrainConfidence.MEDIA
            "ALTA" -> BrainConfidence.ALTA
            else -> null
        }
        if (action == null || reason == null || confidence == null) {
            return hold("Campi mancanti nel JSON Full AI.")
        }
        if ((action == "ENTER" || action == "EXIT") && instId == null) {
            return hold("Full AI non ha indicato instrument_id valido.")
        }
        return FullAiVerdict(
            action = action,
            instrumentId = if (action == "HOLD") null else instId,
            reason = reason.take(280),
            confidence = confidence,
            provider = provider,
            evaluatedAt = clock(),
        )
    }

    private fun extractCandidateText(candidate: JsonNode): String? {
        val parts = candidate.path("content").path("parts")
        if (!parts.isArray || parts.isEmpty) {
            return null
        }
        val joined = parts.mapNotNull { part ->
            if (part.path("thought").asBoolean(false)) return@mapNotNull null
            part.get("text")?.takeIf { it.isTextual }?.asText()
        }.joinToString("\n").trim()
        return joined.ifEmpty { null }
    }

    private fun extractGroundingSources(candidate: JsonNode): List<String> {
        val chunks = candidate.path("groundingMetadata").path("groundingChunks")
        if (!chunks.isArray) {
            return emptyList()
        }
        return chunks.mapNotNull { chunk ->
            val web = chunk.path("web")
            val uri = web.get("uri")?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.isNotEmpty() }
            val title = web.get("title")?.takeIf { it.isTextual }?.asText()?.trim()?.takeIf { it.isNotEmpty() }
            when {
                title != null && uri != null -> "$title ($uri)"
                uri != null -> uri
                title != null -> title
                else -> null
            }
        }.distinct().take(6)
    }

    private fun stripJsonFence(raw: String): String {
        val trimmed = raw.trim()
        if (!trimmed.startsWith("```")) {
            return trimmed
        }
        return trimmed
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
    }

    private fun failClosed(reason: String, provider: String, at: Instant): ManagerVerdict = ManagerVerdict(
        decision = ManagerDecision.SCARTA,
        reason = reason,
        confidence = BrainConfidence.BASSA,
        provider = provider,
        evaluatedAt = at,
    )

    companion object {
        private const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"

        fun endpointFor(model: String): URI = URI.create("$BASE_URL/$model:generateContent")
    }
}
