package com.tradingagent.modules.approval

import java.math.BigDecimal
import java.time.Duration
import java.time.Instant
import java.util.UUID

enum class ProposalAction {
    OPEN,
    CLOSE,
}

enum class ProposalStatus {
    PENDING,
    APPROVED,
    EXECUTED,
    REJECTED,
    EXPIRED,
    FAILED,
    CANCELLED,
}

data class TradeProposal(
    val id: String,
    val action: ProposalAction,
    val instrumentId: String,
    val instrumentLabel: String,
    val amountUsd: BigDecimal? = null,
    val leverage: Int? = null,
    val ruleReason: String,
    val managerDecision: String,
    val managerReason: String,
    val managerConfidence: String,
    val createdAt: Instant,
    val expiresAt: Instant,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val resolvedAt: Instant? = null,
    val resolutionNote: String? = null,
)

data class ProposalCreateResult(
    val proposal: TradeProposal,
    val created: Boolean,
)

sealed interface ApprovalClaim {
    data class Claimed(val proposal: TradeProposal) : ApprovalClaim
    data class Expired(val proposal: TradeProposal) : ApprovalClaim
    data class AlreadyHandled(val proposal: TradeProposal) : ApprovalClaim
    data object NotFound : ApprovalClaim
}

class ProposalStore(
    private val ttl: Duration = DEFAULT_TTL,
) {
    private val proposals = linkedMapOf<String, TradeProposal>()

    @Synchronized
    fun propose(
        action: ProposalAction,
        instrumentId: String,
        instrumentLabel: String,
        amountUsd: BigDecimal? = null,
        leverage: Int? = null,
        ruleReason: String,
        managerDecision: String,
        managerReason: String,
        managerConfidence: String,
        now: Instant = Instant.now(),
    ): ProposalCreateResult {
        expireOverdueLocked(now)
        val existing = proposals.values.firstOrNull {
            it.status == ProposalStatus.PENDING &&
                it.action == action &&
                it.instrumentId == instrumentId
        }
        if (existing != null) {
            return ProposalCreateResult(existing, created = false)
        }
        val id = UUID.randomUUID().toString().replace("-", "").take(8).uppercase()
        val created = TradeProposal(
            id = id,
            action = action,
            instrumentId = instrumentId,
            instrumentLabel = instrumentLabel,
            amountUsd = amountUsd,
            leverage = leverage,
            ruleReason = ruleReason,
            managerDecision = managerDecision,
            managerReason = managerReason,
            managerConfidence = managerConfidence,
            createdAt = now,
            expiresAt = now.plus(ttl),
        )
        proposals[id] = created
        trimLocked()
        return ProposalCreateResult(created, created = true)
    }

    @Synchronized
    fun claimForApproval(id: String, now: Instant = Instant.now()): ApprovalClaim {
        expireOverdueLocked(now)
        val current = proposals[id] ?: return ApprovalClaim.NotFound
        return when (current.status) {
            ProposalStatus.PENDING -> {
                val approved = current.copy(status = ProposalStatus.APPROVED, resolvedAt = now)
                proposals[id] = approved
                ApprovalClaim.Claimed(approved)
            }
            ProposalStatus.EXPIRED -> ApprovalClaim.Expired(current)
            else -> ApprovalClaim.AlreadyHandled(current)
        }
    }

    @Synchronized
    fun reject(id: String, now: Instant = Instant.now(), note: String = "Rifiutata dall'utente"): ApprovalClaim {
        expireOverdueLocked(now)
        val current = proposals[id] ?: return ApprovalClaim.NotFound
        return when (current.status) {
            ProposalStatus.PENDING -> {
                val rejected = current.copy(
                    status = ProposalStatus.REJECTED,
                    resolvedAt = now,
                    resolutionNote = note,
                )
                proposals[id] = rejected
                ApprovalClaim.Claimed(rejected)
            }
            ProposalStatus.EXPIRED -> ApprovalClaim.Expired(current)
            else -> ApprovalClaim.AlreadyHandled(current)
        }
    }

    @Synchronized
    fun markExecuted(id: String, note: String, now: Instant = Instant.now()): TradeProposal? {
        val current = proposals[id] ?: return null
        val updated = current.copy(status = ProposalStatus.EXECUTED, resolvedAt = now, resolutionNote = note)
        proposals[id] = updated
        return updated
    }

    @Synchronized
    fun markFailed(id: String, note: String, now: Instant = Instant.now()): TradeProposal? {
        val current = proposals[id] ?: return null
        val updated = current.copy(status = ProposalStatus.FAILED, resolvedAt = now, resolutionNote = note)
        proposals[id] = updated
        return updated
    }

    @Synchronized
    fun markCancelled(id: String, note: String, now: Instant = Instant.now()): TradeProposal? {
        val current = proposals[id] ?: return null
        val updated = current.copy(status = ProposalStatus.CANCELLED, resolvedAt = now, resolutionNote = note)
        proposals[id] = updated
        return updated
    }

    @Synchronized
    fun expireOverdue(now: Instant = Instant.now()): List<TradeProposal> = expireOverdueLocked(now)

    @Synchronized
    fun pending(now: Instant = Instant.now()): List<TradeProposal> {
        expireOverdueLocked(now)
        return proposals.values
            .filter { it.status == ProposalStatus.PENDING }
            .sortedByDescending { it.createdAt }
    }

    @Synchronized
    fun latestPending(now: Instant = Instant.now()): TradeProposal? = pending(now).firstOrNull()

    @Synchronized
    fun recent(limit: Int = 20, now: Instant = Instant.now()): List<TradeProposal> {
        expireOverdueLocked(now)
        return proposals.values.toList().asReversed().take(limit.coerceAtLeast(1))
    }

    private fun expireOverdueLocked(now: Instant): List<TradeProposal> {
        val expiredNow = mutableListOf<TradeProposal>()
        proposals.entries.forEach { (id, prop) ->
            if (prop.status == ProposalStatus.PENDING && !now.isBefore(prop.expiresAt)) {
                val updated = prop.copy(
                    status = ProposalStatus.EXPIRED,
                    resolvedAt = now,
                    resolutionNote = "Scaduta dopo ${ttl.toMinutes()} minuti senza risposta",
                )
                proposals[id] = updated
                expiredNow += updated
            }
        }
        return expiredNow
    }

    private fun trimLocked() {
        while (proposals.size > MAX_HISTORY) {
            val oldestKey = proposals.keys.firstOrNull() ?: break
            proposals.remove(oldestKey)
        }
    }

    companion object {
        val DEFAULT_TTL: Duration = Duration.ofMinutes(10)
        private const val MAX_HISTORY: Int = 100
    }
}
