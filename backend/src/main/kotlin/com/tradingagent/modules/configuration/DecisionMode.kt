package com.tradingagent.modules.configuration

import java.nio.file.Files
import java.nio.file.Path

enum class DecisionMode(val label: String, val description: String) {
    FULL_DETERMINISTIC(
        label = "Full Deterministico",
        description = "Solo regole matematiche (Breakout + limiti di rischio). L'AI non interviene.",
    ),
    HYBRID(
        label = "Ibrido (Regole + AI)",
        description = "Le regole Breakout generano il segnale, poi Gemini (Gestore) lo approva o lo scarta.",
    ),
    FULL_AI(
        label = "Full AI (Gemini)",
        description = "Gemini analizza candele, notizie e diario per proporre ENTER/EXIT/HOLD, sempre sotto limiti di rischio e conferma Telegram.",
    ),
    ;

    companion object {
        fun parse(raw: String?): DecisionMode? = when (raw?.trim()?.uppercase()) {
            "FULL_DETERMINISTIC", "DETERMINISTIC", "DETERMINISTICO" -> FULL_DETERMINISTIC
            "HYBRID", "IBRIDO" -> HYBRID
            "FULL_AI", "AI" -> FULL_AI
            else -> null
        }
    }
}

class DecisionModeStore(
    initial: DecisionMode = DecisionMode.HYBRID,
    private val file: Path? = Path.of("data", "decision-mode.txt"),
) {
    @Volatile
    private var currentMode: DecisionMode = load(initial)

    fun current(): DecisionMode = currentMode

    @Synchronized
    fun set(mode: DecisionMode): DecisionMode {
        currentMode = mode
        persist(mode)
        return mode
    }

    private fun load(fallback: DecisionMode): DecisionMode {
        val f = file ?: return fallback
        if (!Files.isRegularFile(f)) return fallback
        return runCatching {
            DecisionMode.parse(Files.readString(f)) ?: fallback
        }.getOrDefault(fallback)
    }

    private fun persist(mode: DecisionMode) {
        val f = file ?: return
        runCatching {
            f.parent?.let { Files.createDirectories(it) }
            Files.writeString(f, mode.name)
        }
    }
}

enum class ExecutionApprovalMode(val label: String) {
    REQUIRE_CONFIRMATION("Conferma Telegram (10 min)"),
    NOTIFY_ONLY("Solo notifica (esecuzione automatica Demo)"),
    ;

    companion object {
        fun parse(raw: String?): ExecutionApprovalMode? = when (raw?.trim()?.uppercase()) {
            "REQUIRE_CONFIRMATION", "CONFIRM", "ON", "SI", "SÌ", "MANUALE" -> REQUIRE_CONFIRMATION
            "NOTIFY_ONLY", "NOTIFY", "AUTO", "OFF", "NO" -> NOTIFY_ONLY
            else -> null
        }
    }
}

class ApprovalPolicyStore(
    initial: ExecutionApprovalMode = ExecutionApprovalMode.REQUIRE_CONFIRMATION,
    private val file: Path? = Path.of("data", "approval-mode.txt"),
) {
    @Volatile
    private var currentMode: ExecutionApprovalMode = load(initial)

    fun current(): ExecutionApprovalMode = currentMode

    fun requiresConfirmation(): Boolean = currentMode == ExecutionApprovalMode.REQUIRE_CONFIRMATION

    @Synchronized
    fun set(mode: ExecutionApprovalMode): ExecutionApprovalMode {
        currentMode = mode
        persist(mode)
        return mode
    }

    private fun load(fallback: ExecutionApprovalMode): ExecutionApprovalMode {
        val f = file ?: return fallback
        if (!Files.isRegularFile(f)) return fallback
        return runCatching {
            ExecutionApprovalMode.parse(Files.readString(f)) ?: fallback
        }.getOrDefault(fallback)
    }

    private fun persist(mode: ExecutionApprovalMode) {
        val f = file ?: return
        runCatching {
            f.parent?.let { Files.createDirectories(it) }
            Files.writeString(f, mode.name)
        }
    }
}
