package com.tradingagent.modules.brokerread

import com.tradingagent.modules.brain.AnalystRequest
import com.tradingagent.modules.brain.BrainConfidence
import com.tradingagent.modules.brain.ManagerDecision
import com.tradingagent.modules.brain.ManagerRequest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Instant

class GeminiBrainClientTest {
    private val now = Instant.parse("2026-12-13T09:15:00Z")

    @Test
    fun `key slot never leaks api key and passes it only in header`() {
        val secret = "AIzaSyTestSecretValue12345"
        val slot = GeminiKeySlot.fromEnvironment(
            mapOf(
                GeminiKeySlot.API_KEY_ENV to secret,
                GeminiKeySlot.MODEL_ENV to "gemini-2.5-flash",
            ),
        )
        assertTrue(slot.configured)
        assertEquals("gemini-2.5-flash", slot.model)
        assertFalse(slot.toString().contains(secret))
        assertEquals(secret, slot.headers()["x-goog-api-key"])
        assertFalse(GeminiBrainClient.endpointFor(slot.model).toString().contains(secret))
    }

    @Test
    fun `manager sends structured json schema without tools and parses PROPONI`() {
        var seenUri: URI? = null
        var seenHeaders: Map<String, String> = emptyMap()
        var seenBody = ""
        val client = GeminiBrainClient(
            transport = HttpPost { uri, headers, body ->
                seenUri = uri
                seenHeaders = headers
                seenBody = body
                InboundHttp(
                    status = 200,
                    retryAfterSeconds = null,
                    body = """
                        {
                          "candidates": [{
                            "content": {
                              "parts": [{
                                "text": "{\"decisione\":\"PROPONI\",\"perche\":\"Breakout pulito senza news ostili.\",\"fiducia\":\"ALTA\"}"
                              }]
                            }
                          }]
                        }
                    """.trimIndent(),
                )
            },
            keys = { GeminiKeySlot(configured = true, model = "gemini-2.5-flash", apiKey = "secret-key") },
            clock = { now },
        )

        val verdict = client.evaluate(sampleManagerRequest())
        assertEquals(ManagerDecision.PROPONI, verdict.decision)
        assertEquals(BrainConfidence.ALTA, verdict.confidence)
        assertEquals("Breakout pulito senza news ostili.", verdict.reason)
        assertTrue(seenUri.toString().endsWith("/models/gemini-2.5-flash:generateContent"))
        assertEquals("secret-key", seenHeaders["x-goog-api-key"])
        assertTrue(seenBody.contains("responseSchema"))
        assertTrue(seenBody.contains("application/json"))
        assertFalse(seenBody.contains("google_search"))
    }

    @Test
    fun `manager fails closed on timeout, http error, or malformed json without leaking key`() {
        val secret = "AIzaSecretNeverLeak"
        val slot = GeminiKeySlot(configured = true, model = "gemini-2.5-flash", apiKey = secret)

        val timeoutClient = GeminiBrainClient(
            transport = HttpPost { _, _, _ -> throw java.net.http.HttpTimeoutException("timed out") },
            keys = { slot },
            clock = { now },
        )
        val timeoutVerdict = timeoutClient.evaluate(sampleManagerRequest())
        assertEquals(ManagerDecision.SCARTA, timeoutVerdict.decision)
        assertFalse(timeoutVerdict.approves())
        assertFalse(timeoutVerdict.reason.contains(secret))

        val errorClient = GeminiBrainClient(
            transport = HttpPost { _, _, _ -> InboundHttp(429, 10, """{"error":"rate limit"}""") },
            keys = { slot },
            clock = { now },
        )
        val httpVerdict = errorClient.evaluate(sampleManagerRequest())
        assertEquals(ManagerDecision.SCARTA, httpVerdict.decision)
        assertTrue(httpVerdict.reason.contains("429"))

        val badJsonClient = GeminiBrainClient(
            transport = HttpPost { _, _, _ ->
                InboundHttp(
                    status = 200,
                    retryAfterSeconds = null,
                    body = """{"candidates":[{"content":{"parts":[{"text":"{\"decisione\":\"PROPONI\"}"}]}}]}""",
                )
            },
            keys = { slot },
            clock = { now },
        )
        val missingFieldsVerdict = badJsonClient.evaluate(sampleManagerRequest())
        assertEquals(ManagerDecision.SCARTA, missingFieldsVerdict.decision)
        assertEquals(BrainConfidence.BASSA, missingFieldsVerdict.confidence)
    }

    @Test
    fun `analyst uses google search grounding and extracts sources`() {
        var seenBody = ""
        val client = GeminiBrainClient(
            transport = HttpPost { _, _, body ->
                seenBody = body
                InboundHttp(
                    status = 200,
                    retryAfterSeconds = null,
                    body = """
                        {
                          "candidates": [{
                            "content": {
                              "parts": [{"text": "BTC stabile sopra i massimi settimanali."}]
                            },
                            "groundingMetadata": {
                              "groundingChunks": [
                                {"web": {"uri": "https://news.example/btc", "title": "Market News"}}
                              ]
                            }
                          }]
                        }
                    """.trimIndent(),
                )
            },
            keys = { GeminiKeySlot(configured = true, model = "gemini-2.5-flash", apiKey = "secret-key") },
            clock = { now },
        )

        val brief = client.summarize(AnalystRequest(tickers = listOf("BTC"), diaryNotes = emptyList(), asOf = now))
        assertTrue(brief.ok)
        assertTrue(seenBody.contains("google_search"))
        assertEquals("BTC stabile sopra i massimi settimanali.", brief.summary)
        assertEquals(listOf("Market News (https://news.example/btc)"), brief.sources)
    }

    private fun sampleManagerRequest() = ManagerRequest(
        action = "ENTER",
        instrumentId = "100000",
        instrumentLabel = "BTC",
        direction = "LONG",
        notionalMinor = 5_000L,
        ruleReason = "BREAKOUT",
        morningBrief = null,
        diaryNotes = listOf("- [2026-12-12 | BTC] Cautela su volumi bassi"),
        openPositionsCount = 0,
        investedMinor = 0L,
        maxExposureMinor = 25_000L,
        asOf = now,
    )
}
