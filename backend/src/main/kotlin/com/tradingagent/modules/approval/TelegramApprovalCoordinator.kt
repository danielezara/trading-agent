package com.tradingagent.modules.approval

import com.tradingagent.modules.audit.DeskEventJournal
import com.tradingagent.modules.brain.DiaryStore
import com.tradingagent.modules.brokerread.DemoOpenResult
import com.tradingagent.modules.configuration.ApprovalPolicyStore
import com.tradingagent.modules.configuration.DecisionMode
import com.tradingagent.modules.configuration.DecisionModeStore
import com.tradingagent.modules.configuration.ExecutionApprovalMode
import com.tradingagent.modules.notify.InlineButton
import com.tradingagent.modules.notify.TelegramCallbackEvent
import com.tradingagent.modules.notify.TelegramClient
import com.tradingagent.modules.notify.TelegramIncomingMessage
import com.tradingagent.modules.oms.KillSwitch
import com.tradingagent.modules.oms.PortfolioStop
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

data class ApprovalActionResult(
    val ok: Boolean,
    val message: String,
    val proposal: TradeProposal? = null,
)

class TelegramApprovalCoordinator(
    private val proposalStore: ProposalStore,
    private val telegram: TelegramClient,
    private val diaryStore: DiaryStore,
    private val killSwitch: KillSwitch,
    private val portfolioStop: PortfolioStop,
    private val entriesBlocked: () -> Boolean,
    private val executeProposal: (TradeProposal) -> DemoOpenResult,
    private val statusTextProvider: () -> String,
    private val eventJournal: DeskEventJournal? = null,
    private val decisionModeStore: DecisionModeStore? = null,
    private val approvalPolicyStore: ApprovalPolicyStore? = null,
    private val clock: () -> Instant = Instant::now,
) {
    private val running = AtomicBoolean(false)
    private var offset: Long? = null
    private var thread: Thread? = null

    fun isInteractive(): Boolean = telegram.isConfigured()

    fun notifyProposal(proposal: TradeProposal): Boolean {
        if (!telegram.isConfigured()) return false
        val actionLabel = if (proposal.action == ProposalAction.OPEN) "APRIRE LONG" else "CHIUDERE POSIZIONE"
        val amountLine = proposal.amountUsd?.let {
            val lev = proposal.leverage?.let { l -> " · leva ${l}x" } ?: ""
            "Importo: ${it.stripTrailingZeros().toPlainString()} USD$lev"
        }
        val expiresLocal = TIME_FORMAT.format(proposal.expiresAt.atZone(ZoneId.systemDefault()))
        val text = buildString {
            appendLine("SIMULAZIONE (Demo eToro) · Proposta #${proposal.id}")
            appendLine("Azione: $actionLabel")
            appendLine("Strumento: ${proposal.instrumentLabel} (#${proposal.instrumentId})")
            if (amountLine != null) appendLine(amountLine)
            appendLine("Regola: ${proposal.ruleReason}")
            appendLine("Gestore AI: ${proposal.managerDecision} (${proposal.managerConfidence})")
            if (proposal.managerReason.isNotBlank()) {
                appendLine("Motivo AI: ${proposal.managerReason}")
            }
            append("Scade alle $expiresLocal (10 min). Confermi?")
        }
        val buttons = listOf(
            listOf(
                InlineButton("✅ Procedi", "$PREFIX_APPROVE${proposal.id}"),
                InlineButton("❌ Lascia stare", "$PREFIX_REJECT${proposal.id}"),
            ),
        )
        val sent = telegram.sendMessage(text, buttons)
        eventJournal?.record(
            type = "PROPOSAL_CREATED",
            instrumentId = proposal.instrumentId,
            instrumentLabel = proposal.instrumentLabel,
            summary = "Proposta #${proposal.id} ($actionLabel) inviata su Telegram · AI=${proposal.managerDecision}",
            detail = mapOf(
                "proposal_id" to proposal.id,
                "action" to proposal.action.name,
                "ai_decision" to proposal.managerDecision,
                "sent" to sent.toString(),
            ),
            at = clock(),
        )
        return sent
    }

    fun approve(id: String, source: String = "Telegram"): ApprovalActionResult {
        val now = clock()
        return when (val claim = proposalStore.claimForApproval(id, now)) {
            is ApprovalClaim.NotFound ->
                ApprovalActionResult(false, "Proposta $id non trovata.")
            is ApprovalClaim.Expired ->
                ApprovalActionResult(false, "Proposta $id scaduta (oltre 10 minuti).", claim.proposal)
            is ApprovalClaim.AlreadyHandled ->
                ApprovalActionResult(false, "Proposta $id già gestita (${claim.proposal.status}).", claim.proposal)
            is ApprovalClaim.Claimed -> {
                val proposal = claim.proposal
                if (entriesBlocked()) {
                    val cancelled = proposalStore.markCancelled(id, "Bot fermo ($source)", now)
                    telegram.sendMessage("SIMULAZIONE · 🛑 Proposta #${proposal.id} annullata: bot fermo.")
                    eventJournal?.record(
                        type = "PROPOSAL_CANCELLED",
                        instrumentId = proposal.instrumentId,
                        instrumentLabel = proposal.instrumentLabel,
                        summary = "Proposta #${proposal.id} annullata ($source): bot fermo",
                        detail = mapOf("proposal_id" to proposal.id, "source" to source),
                        at = now,
                    )
                    return ApprovalActionResult(false, "Bot fermo: ordine non inviato.", cancelled)
                }
                val result = runCatching { executeProposal(proposal) }.getOrElse {
                    DemoOpenResult("REJECTED", "TRANSPORT")
                }
                return if (result.status == "ACCEPTED") {
                    val executed = proposalStore.markExecuted(
                        id,
                        "Eseguito ($source) · ${result.orderId ?: result.reason}",
                        now,
                    )
                    telegram.sendMessage(
                        "SIMULAZIONE · ✅ Eseguito ${proposal.action} ${proposal.instrumentLabel} (#${proposal.id}) · ${result.reason}",
                    )
                    eventJournal?.record(
                        type = "ORDER_EXECUTED",
                        instrumentId = proposal.instrumentId,
                        instrumentLabel = proposal.instrumentLabel,
                        summary = "Ordine eseguito ($source): ${proposal.action} ${proposal.instrumentLabel} (#${proposal.id})",
                        detail = mapOf(
                            "proposal_id" to proposal.id,
                            "source" to source,
                            "order_id" to result.orderId.orEmpty(),
                        ),
                        at = now,
                    )
                    ApprovalActionResult(true, "Ordine eseguito (${result.status}).", executed)
                } else {
                    val failed = proposalStore.markFailed(id, "${result.status}: ${result.reason}", now)
                    telegram.sendMessage(
                        "SIMULAZIONE · ⚠️ Non eseguito ${proposal.action} ${proposal.instrumentLabel} (#${proposal.id}): ${result.reason}",
                    )
                    eventJournal?.record(
                        type = "ORDER_FAILED",
                        instrumentId = proposal.instrumentId,
                        instrumentLabel = proposal.instrumentLabel,
                        summary = "Ordine fallito ($source): ${proposal.action} ${proposal.instrumentLabel} · ${result.reason}",
                        detail = mapOf(
                            "proposal_id" to proposal.id,
                            "source" to source,
                            "status" to result.status,
                            "reason" to result.reason,
                        ),
                        at = now,
                    )
                    ApprovalActionResult(false, "Ordine non eseguito: ${result.reason}", failed)
                }
            }
        }
    }

    fun reject(id: String, source: String = "Telegram"): ApprovalActionResult {
        val now = clock()
        return when (val claim = proposalStore.reject(id, now, "Rifiutata da $source")) {
            is ApprovalClaim.NotFound ->
                ApprovalActionResult(false, "Proposta $id non trovata.")
            is ApprovalClaim.Expired ->
                ApprovalActionResult(false, "Proposta $id già scaduta.", claim.proposal)
            is ApprovalClaim.AlreadyHandled ->
                ApprovalActionResult(false, "Proposta $id già gestita (${claim.proposal.status}).", claim.proposal)
            is ApprovalClaim.Claimed -> {
                telegram.sendMessage(
                    "SIMULAZIONE · ❌ Proposta #${claim.proposal.id} (${claim.proposal.instrumentLabel}) scartata ($source).",
                )
                eventJournal?.record(
                    type = "PROPOSAL_REJECTED",
                    instrumentId = claim.proposal.instrumentId,
                    instrumentLabel = claim.proposal.instrumentLabel,
                    summary = "Proposta #${claim.proposal.id} scartata ($source)",
                    detail = mapOf("proposal_id" to claim.proposal.id, "source" to source),
                    at = now,
                )
                ApprovalActionResult(true, "Proposta scartata.", claim.proposal)
            }
        }
    }

    fun pollOnce(timeoutSeconds: Int = 20) {
        if (!telegram.isConfigured()) return
        val now = clock()
        proposalStore.expireOverdue(now).forEach { expired ->
            eventJournal?.record(
                type = "PROPOSAL_EXPIRED",
                instrumentId = expired.instrumentId,
                instrumentLabel = expired.instrumentLabel,
                summary = "Proposta #${expired.id} scaduta dopo 10 minuti senza risposta",
                detail = mapOf("proposal_id" to expired.id, "action" to expired.action.name),
                at = now,
            )
        }
        val batch = telegram.pollUpdates(offset, timeoutSeconds)
        batch.nextOffset?.let { offset = it }
        batch.callbacks.forEach { handleCallback(it) }
        batch.messages.forEach { handleMessage(it) }
    }

    fun startPolling() {
        if (!telegram.isConfigured() || running.getAndSet(true)) return
        thread = Thread({
            while (running.get()) {
                try {
                    pollOnce(timeoutSeconds = 20)
                } catch (_: InterruptedException) {
                    break
                } catch (_: Exception) {
                    try {
                        Thread.sleep(2000)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            }
        }, "telegram-approval-loop").apply {
            isDaemon = true
            start()
        }
    }

    fun stopPolling() {
        running.set(false)
        thread?.interrupt()
    }

    private fun handleCallback(cb: TelegramCallbackEvent) {
        val data = cb.data.trim()
        val result = when {
            data.startsWith(PREFIX_APPROVE) -> approve(data.removePrefix(PREFIX_APPROVE), "Telegram")
            data.startsWith(PREFIX_REJECT) -> reject(data.removePrefix(PREFIX_REJECT), "Telegram")
            else -> ApprovalActionResult(false, "Azione non riconosciuta.")
        }
        telegram.answerCallback(cb.callbackQueryId, result.message)
    }

    private fun handleMessage(msg: TelegramIncomingMessage) {
        val trimmed = msg.text.trim()
        if (!trimmed.startsWith("/")) return
        val parts = trimmed.split(Regex("\\s+"), limit = 2)
        val cmd = parts[0].substringBefore("@").lowercase()
        val arg = parts.getOrNull(1)?.trim().orEmpty()
        when (cmd) {
            "/stato" -> telegram.sendMessage(statusTextProvider())
            "/stop" -> {
                killSwitch.engage()
                telegram.sendMessage("SIMULAZIONE · 🛑 Bot fermato (kill switch inserito). Usa /riprendi per riattivarlo.")
                eventJournal?.record(
                    type = "BOT_STOPPED",
                    summary = "Bot fermato via Telegram (/stop)",
                    detail = mapOf("source" to "Telegram"),
                    at = clock(),
                )
            }
            "/riprendi" -> {
                killSwitch.reset()
                portfolioStop.resetTrip()
                telegram.sendMessage("SIMULAZIONE · ▶️ Bot riattivato e pronto.")
                eventJournal?.record(
                    type = "BOT_RESUMED",
                    summary = "Bot riattivato via Telegram (/riprendi)",
                    detail = mapOf("source" to "Telegram"),
                    at = clock(),
                )
            }
            "/riproponi" -> {
                val pending = proposalStore.latestPending(clock())
                if (pending == null) {
                    telegram.sendMessage("SIMULAZIONE · Nessuna proposta in attesa al momento.")
                } else {
                    notifyProposal(pending)
                }
            }
            "/diario" -> handleDiaryCommand(arg)
            "/modo" -> handleModeCommand(arg)
            "/conferma" -> handleApprovalModeCommand(arg)
            "/start", "/aiuto" -> telegram.sendMessage(
                "SIMULAZIONE · Comandi disponibili:\n" +
                    "/stato — stato bot e posizioni\n" +
                    "/modo [deterministico|ibrido|ai] — cambia approccio\n" +
                    "/conferma [on|off] — conferma Telegram oppure solo notifica\n" +
                    "/stop — ferma subito il bot\n" +
                    "/riprendi — riattiva il bot\n" +
                    "/riproponi — reinvia l'ultima proposta in attesa\n" +
                    "/diario [TICKER] [nota] — leggi o aggiungi appunti",
            )
        }
    }

    private fun handleApprovalModeCommand(arg: String) {
        val store = approvalPolicyStore
        if (store == null) {
            telegram.sendMessage("SIMULAZIONE · Cambio modalità conferma non disponibile.")
            return
        }
        if (arg.isBlank()) {
            val cur = store.current()
            telegram.sendMessage(
                "SIMULAZIONE · Esecuzione attuale: ${cur.label}.\n" +
                    "Usa /conferma on (chiedi sì) oppure /conferma off (solo notifica).",
            )
            return
        }
        val parsed = ExecutionApprovalMode.parse(arg)
        if (parsed == null) {
            telegram.sendMessage("SIMULAZIONE · Valore non riconosciuto. Usa: /conferma on oppure /conferma off.")
            return
        }
        store.set(parsed)
        telegram.sendMessage("SIMULAZIONE · Esecuzione impostata su: ${parsed.label}.")
        eventJournal?.record(
            type = "APPROVAL_MODE_CHANGED",
            summary = "Conferma esecuzione cambiata via Telegram in ${parsed.label}",
            detail = mapOf("source" to "Telegram", "mode" to parsed.name),
            at = clock(),
        )
    }

    private fun handleModeCommand(arg: String) {
        val store = decisionModeStore
        if (store == null) {
            telegram.sendMessage("SIMULAZIONE · Cambio modalità non disponibile.")
            return
        }
        if (arg.isBlank()) {
            val cur = store.current()
            telegram.sendMessage(
                "SIMULAZIONE · Modalità attuale: ${cur.label} (${cur.name}).\n" +
                    "Usa /modo deterministico | ibrido | ai",
            )
            return
        }
        val parsed = DecisionMode.parse(arg)
        if (parsed == null) {
            telegram.sendMessage("SIMULAZIONE · Modalità non riconosciuta. Usa: deterministico, ibrido, oppure ai.")
            return
        }
        store.set(parsed)
        telegram.sendMessage("SIMULAZIONE · Modalità cambiata in: ${parsed.label}.")
        eventJournal?.record(
            type = "MODE_CHANGED",
            summary = "Modalità cambiata via Telegram in ${parsed.label}",
            detail = mapOf("source" to "Telegram", "mode" to parsed.name),
            at = clock(),
        )
    }

    private fun handleDiaryCommand(arg: String) {
        if (arg.isBlank()) {
            val notes = diaryStore.readNotes()
            val body = if (notes.isEmpty()) {
                "SIMULAZIONE · Diario vuoto (0 appunti)."
            } else {
                "SIMULAZIONE · Diario del desk (${notes.size}/${DiaryStore.MAX_NOTES}):\n" + notes.joinToString("\n")
            }
            telegram.sendMessage(body)
            return
        }
        val tokens = arg.split(Regex("\\s+"), limit = 2)
        val firstLooksLikeTicker = tokens.size == 2 &&
            tokens[0].length <= 12 &&
            tokens[0].all { it.isLetterOrDigit() || it == '.' || it == '-' }
        val ticker = if (firstLooksLikeTicker) tokens[0].uppercase() else "GENERALE"
        val lesson = if (firstLooksLikeTicker) tokens[1] else arg
        val notes = diaryStore.appendNote(LocalDate.now(), ticker, lesson)
        telegram.sendMessage("SIMULAZIONE · 📝 Appunto salvato [$ticker]. Totale: ${notes.size}/${DiaryStore.MAX_NOTES}.")
        eventJournal?.record(
            type = "DIARY_NOTE",
            instrumentLabel = ticker,
            summary = "Appunto salvato via Telegram [$ticker]: $lesson",
            detail = mapOf("source" to "Telegram", "ticker" to ticker),
            at = clock(),
        )
    }

    companion object {
        const val PREFIX_APPROVE = "APPROVE:"
        const val PREFIX_REJECT = "REJECT:"
        private val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
