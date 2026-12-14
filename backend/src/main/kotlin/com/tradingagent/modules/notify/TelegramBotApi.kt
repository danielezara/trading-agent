package com.tradingagent.modules.notify

data class InlineButton(
    val text: String,
    val callbackData: String,
)

data class TelegramIncomingMessage(
    val updateId: Long,
    val chatId: String,
    val text: String,
)

data class TelegramCallbackEvent(
    val updateId: Long,
    val callbackQueryId: String,
    val chatId: String,
    val data: String,
)

data class TelegramUpdatesBatch(
    val messages: List<TelegramIncomingMessage> = emptyList(),
    val callbacks: List<TelegramCallbackEvent> = emptyList(),
    val nextOffset: Long? = null,
)

interface TelegramClient {
    fun isConfigured(): Boolean
    fun sendMessage(text: String, buttons: List<List<InlineButton>> = emptyList()): Boolean
    fun pollUpdates(offset: Long?, timeoutSeconds: Int = 20): TelegramUpdatesBatch
    fun answerCallback(callbackQueryId: String, text: String): Boolean
}

object DisabledTelegramClient : TelegramClient {
    override fun isConfigured(): Boolean = false
    override fun sendMessage(text: String, buttons: List<List<InlineButton>>): Boolean = false
    override fun pollUpdates(offset: Long?, timeoutSeconds: Int): TelegramUpdatesBatch = TelegramUpdatesBatch()
    override fun answerCallback(callbackQueryId: String, text: String): Boolean = false
}

/** Deterministic offline test double for interactive Telegram flows. */
class MockTelegramClient(
    private val configured: Boolean = true,
) : TelegramClient {
    data class SentMessage(val text: String, val buttons: List<List<InlineButton>>)
    data class AnsweredCallback(val callbackQueryId: String, val text: String)

    val sentMessages = mutableListOf<SentMessage>()
    val answeredCallbacks = mutableListOf<AnsweredCallback>()
    private val queuedBatches = ArrayDeque<TelegramUpdatesBatch>()

    fun enqueue(batch: TelegramUpdatesBatch) {
        queuedBatches.addLast(batch)
    }

    override fun isConfigured(): Boolean = configured

    override fun sendMessage(text: String, buttons: List<List<InlineButton>>): Boolean {
        if (!configured) return false
        sentMessages += SentMessage(text, buttons)
        return true
    }

    override fun pollUpdates(offset: Long?, timeoutSeconds: Int): TelegramUpdatesBatch {
        return if (queuedBatches.isEmpty()) TelegramUpdatesBatch() else queuedBatches.removeFirst()
    }

    override fun answerCallback(callbackQueryId: String, text: String): Boolean {
        if (!configured) return false
        answeredCallbacks += AnsweredCallback(callbackQueryId, text)
        return true
    }
}
