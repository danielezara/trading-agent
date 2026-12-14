package com.tradingagent.modules.brokerread

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

enum class OperationSource {
    BOT,
    MANUALE,
    SCONOSCIUTO,
}

enum class OperationAction {
    OPEN,
    CLOSE,
}

data class DemoOperation(
    val id: String,
    val at: String,
    val action: OperationAction,
    val source: OperationSource,
    val instrumentId: String?,
    val name: String?,
    val positionId: String?,
    val orderId: String?,
    val amount: String?,
    val pnl: String?,
    val status: String,
    val reason: String?,
    val engine: String? = null,
)

class DemoOperationJournal(
    private val file: Path = Path.of("data", "demo-operations.jsonl"),
    private val clock: () -> Instant = Instant::now,
) {
    private val rows = CopyOnWriteArrayList<DemoOperation>()
    private val mapper: ObjectMapper = jacksonObjectMapper()
        .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    init {
        load()
    }

    fun record(
        action: OperationAction,
        source: OperationSource,
        status: String,
        reason: String? = null,
        instrumentId: String? = null,
        name: String? = null,
        positionId: String? = null,
        orderId: String? = null,
        amount: String? = null,
        pnl: String? = null,
        engine: String? = null,
    ): DemoOperation {
        val row = DemoOperation(
            id = UUID.randomUUID().toString(),
            at = clock().toString(),
            action = action,
            source = source,
            instrumentId = instrumentId,
            name = name,
            positionId = positionId,
            orderId = orderId,
            amount = amount,
            pnl = pnl,
            status = status,
            reason = reason,
            engine = engine,
        )
        rows.add(0, row)
        while (rows.size > MAX_ROWS) {
            rows.removeAt(rows.lastIndex)
        }
        persist(row)
        return row
    }

    fun list(): List<DemoOperation> = rows.toList()

    fun withPnl(closed: List<ClosedTrade>): List<DemoOperation> {
        val byPosition = closed.associateBy { it.positionId }
        return rows.map { row ->
            if (row.action != OperationAction.CLOSE || !row.pnl.isNullOrBlank()) {
                return@map row
            }
            val profit = row.positionId?.let { byPosition[it]?.netProfit } ?: return@map row
            row.copy(pnl = formatPnl(profit))
        }
    }

    private fun formatPnl(raw: String): String {
        val value = raw.trim()
        if (value.isEmpty()) {
            return "—"
        }
        return if (value.startsWith("-") || value.startsWith("+")) {
            "$value USD"
        } else {
            "$value USD"
        }
    }

    private fun load() {
        if (!Files.isRegularFile(file)) {
            return
        }
        val loaded = mutableListOf<DemoOperation>()
        Files.readAllLines(file).asReversed().forEach { line ->
            if (line.isBlank()) {
                return@forEach
            }
            runCatching { mapper.readValue<DemoOperation>(line) }
                .onSuccess { loaded += it }
        }
        rows.clear()
        rows.addAll(loaded.take(MAX_ROWS))
    }

    private fun persist(row: DemoOperation) {
        runCatching {
            Files.createDirectories(file.parent)
            Files.writeString(
                file,
                mapper.writeValueAsString(row) + "\n",
                StandardOpenOption.CREATE,
                StandardOpenOption.WRITE,
                StandardOpenOption.APPEND,
            )
        }
    }

    companion object {
        private const val MAX_ROWS = 500
    }
}
