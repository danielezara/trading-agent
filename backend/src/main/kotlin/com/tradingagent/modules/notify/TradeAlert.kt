package com.tradingagent.modules.notify

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

fun interface TradeAlert {
    fun send(text: String)
}

object NoOpTradeAlert : TradeAlert {
    override fun send(text: String) = Unit
}

class TelegramTradeAlert(
    private val token: String,
    private val chatId: String,
    private val client: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build(),
) : TradeAlert {
    override fun send(text: String) {
        if (token.isBlank() || chatId.isBlank() || text.isBlank()) {
            return
        }
        runCatching {
            val body = """{"chat_id":"$chatId","text":${jsonString(text)}}"""
            val request = HttpRequest.newBuilder()
                .uri(URI.create("https://api.telegram.org/bot$token/sendMessage"))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build()
            client.send(request, HttpResponse.BodyHandlers.discarding())
        }
    }

    private fun jsonString(value: String): String {
        val escaped = value
            .replace("\\", "\\\\")
            .replace("\"", "\\\"")
            .replace("\n", "\\n")
            .replace("\r", "")
        return "\"$escaped\""
    }

    companion object {
        fun fromEnvironment(env: Map<String, String> = System.getenv()): TradeAlert {
            val token = env["TELEGRAM_BOT_TOKEN"]?.trim().orEmpty()
            val chat = env["TELEGRAM_CHAT_ID"]?.trim().orEmpty()
            return if (token.isNotEmpty() && chat.isNotEmpty()) {
                TelegramTradeAlert(token, chat)
            } else {
                NoOpTradeAlert
            }
        }
    }
}
