package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.tradingagent.modules.notify.InlineButton
import com.tradingagent.modules.notify.TelegramCallbackEvent
import com.tradingagent.modules.notify.TelegramClient
import com.tradingagent.modules.notify.TelegramIncomingMessage
import com.tradingagent.modules.notify.TelegramUpdatesBatch
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/**
 * Telegram Bot API HTTP adapter isolated in modules.brokerread to satisfy ArchitectureBoundaryTest.
 * Only accepts messages and callback queries from the configured authorized chatId.
 */
class TelegramHttpClient(
    private val tokenProvider: () -> String,
    private val chatIdProvider: () -> String,
    private val baseUrl: String = "https://api.telegram.org",
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build(),
) : TelegramClient {
    private val mapper = jacksonObjectMapper()

    override fun isConfigured(): Boolean =
        tokenProvider().isNotBlank() && chatIdProvider().isNotBlank()

    override fun sendMessage(text: String, buttons: List<List<InlineButton>>): Boolean {
        val token = tokenProvider().trim()
        val chatId = chatIdProvider().trim()
        if (token.isBlank() || chatId.isBlank() || text.isBlank()) {
            return false
        }
        val payload = linkedMapOf<String, Any>(
            "chat_id" to chatId,
            "text" to text,
        )
        if (buttons.isNotEmpty()) {
            payload["reply_markup"] = mapOf(
                "inline_keyboard" to buttons.map { row ->
                    row.map { btn ->
                        mapOf(
                            "text" to btn.text,
                            "callback_data" to btn.callbackData,
                        )
                    }
                },
            )
        }
        val response = postJson("$baseUrl/bot$token/sendMessage", mapper.writeValueAsString(payload), Duration.ofSeconds(10))
        return response != null && response.path("ok").asBoolean(false)
    }

    override fun pollUpdates(offset: Long?, timeoutSeconds: Int): TelegramUpdatesBatch {
        val token = tokenProvider().trim()
        val authorizedChatId = chatIdProvider().trim()
        if (token.isBlank() || authorizedChatId.isBlank()) {
            return TelegramUpdatesBatch()
        }
        val clampedTimeout = timeoutSeconds.coerceIn(0, 30)
        val payload = linkedMapOf<String, Any>(
            "timeout" to clampedTimeout,
            "allowed_updates" to listOf("message", "callback_query"),
        )
        if (offset != null) {
            payload["offset"] = offset
        }
        val response = postJson(
            "$baseUrl/bot$token/getUpdates",
            mapper.writeValueAsString(payload),
            Duration.ofSeconds((clampedTimeout + 8).toLong()),
        ) ?: return TelegramUpdatesBatch()
        if (!response.path("ok").asBoolean(false)) {
            return TelegramUpdatesBatch()
        }
        val results = response.path("result")
        if (!results.isArray) {
            return TelegramUpdatesBatch()
        }
        val messages = mutableListOf<TelegramIncomingMessage>()
        val callbacks = mutableListOf<TelegramCallbackEvent>()
        var maxUpdateId: Long? = null
        for (item in results) {
            val updateId = item.path("update_id").asLong(-1L)
            if (updateId < 0) continue
            maxUpdateId = if (maxUpdateId == null) updateId else maxOf(maxUpdateId, updateId)

            val msg = item.path("message")
            if (msg.isObject) {
                val fromChatId = msg.path("chat").path("id").asText("")
                val text = msg.path("text").asText("")
                if (fromChatId == authorizedChatId && text.isNotBlank()) {
                    messages += TelegramIncomingMessage(updateId = updateId, chatId = fromChatId, text = text)
                }
            }

            val cb = item.path("callback_query")
            if (cb.isObject) {
                val cbId = cb.path("id").asText("")
                val fromChatId = cb.path("message").path("chat").path("id").asText("")
                val data = cb.path("data").asText("")
                if (cbId.isNotBlank() && fromChatId == authorizedChatId && data.isNotBlank()) {
                    callbacks += TelegramCallbackEvent(
                        updateId = updateId,
                        callbackQueryId = cbId,
                        chatId = fromChatId,
                        data = data,
                    )
                }
            }
        }
        return TelegramUpdatesBatch(
            messages = messages,
            callbacks = callbacks,
            nextOffset = maxUpdateId?.plus(1),
        )
    }

    override fun answerCallback(callbackQueryId: String, text: String): Boolean {
        val token = tokenProvider().trim()
        if (token.isBlank() || callbackQueryId.isBlank()) {
            return false
        }
        val payload = mapOf(
            "callback_query_id" to callbackQueryId,
            "text" to text.take(180),
        )
        val response = postJson(
            "$baseUrl/bot$token/answerCallbackQuery",
            mapper.writeValueAsString(payload),
            Duration.ofSeconds(8),
        )
        return response != null && response.path("ok").asBoolean(false)
    }

    private fun postJson(url: String, body: String, timeout: Duration): JsonNode? = runCatching {
        val request = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(timeout)
            .header("Content-Type", "application/json; charset=utf-8")
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build()
        val response = client.send(request, HttpResponse.BodyHandlers.ofString())
        if (response.statusCode() !in 200..299) {
            null
        } else {
            mapper.readTree(response.body())
        }
    }.getOrNull()

    companion object {
        fun fromEnvironment(env: Map<String, String> = System.getenv()): TelegramHttpClient =
            TelegramHttpClient(
                tokenProvider = { env["TELEGRAM_BOT_TOKEN"]?.trim().orEmpty() },
                chatIdProvider = { env["TELEGRAM_CHAT_ID"]?.trim().orEmpty() },
            )
    }
}
