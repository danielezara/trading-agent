package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.tradingagent.modules.brain.AnalystBrain
import com.tradingagent.modules.brain.AnalystBrief
import com.tradingagent.modules.brain.AnalystRequest
import com.tradingagent.modules.brain.BrainConfidence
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
) : AnalystBrain, ManagerBrain {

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
                "maxOutputTokens" to 600,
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
                "maxOutputTokens" to 200,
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

    private fun extractCandidateText(candidate: JsonNode): String? {
        val parts = candidate.path("content").path("parts")
        if (!parts.isArray || parts.isEmpty) {
            return null
        }
        val joined = parts.mapNotNull { part ->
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
