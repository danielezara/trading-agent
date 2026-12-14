package com.tradingagent.modules.audit

import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.PropertyNamingStrategies
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList

data class DeskEvent(
    val at: String,
    val type: String,
    val instrumentId: String? = null,
    val instrumentLabel: String? = null,
    val summary: String,
    val detail: Map<String, String> = emptyMap(),
)

/**
 * Append-only daily JSONL event tape ("nastro della giornata") stored under data/eventi/YYYY-MM-DD.jsonl.
 */
class DeskEventJournal(
    private val dir: Path? = Path.of("data", "eventi"),
    private val clock: () -> Instant = Instant::now,
    private val zoneId: ZoneId = ZoneId.systemDefault(),
) {
    private val mapper: ObjectMapper = jacksonObjectMapper()
        .setPropertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)

    private val lock = Any()
    private val todayRows = CopyOnWriteArrayList<DeskEvent>()
    private var currentDay: LocalDate = LocalDate.ofInstant(clock(), zoneId)

    init {
        loadDay(currentDay)
    }

    fun record(
        type: String,
        summary: String,
        instrumentId: String? = null,
        instrumentLabel: String? = null,
        detail: Map<String, String> = emptyMap(),
        at: Instant = clock(),
    ): DeskEvent {
        val event = DeskEvent(
            at = at.toString(),
            type = type,
            instrumentId = instrumentId,
            instrumentLabel = instrumentLabel,
            summary = summary,
            detail = detail,
        )
        val day = LocalDate.ofInstant(at, zoneId)
        synchronized(lock) {
            if (day != currentDay) {
                currentDay = day
                todayRows.clear()
                loadDay(day)
            }
            todayRows.add(0, event)
            while (todayRows.size > MAX_MEMORY_ROWS) {
                todayRows.removeAt(todayRows.lastIndex)
            }
            persist(day, event)
        }
        return event
    }

    fun list(date: LocalDate = LocalDate.ofInstant(clock(), zoneId), limit: Int = 100): List<DeskEvent> {
        val capped = limit.coerceIn(1, MAX_MEMORY_ROWS)
        synchronized(lock) {
            if (date == currentDay) {
                return todayRows.take(capped)
            }
        }
        return readFromDisk(date).asReversed().take(capped)
    }

    fun availableDays(): List<String> {
        val base = dir ?: return listOf(currentDay.toString())
        if (!Files.isDirectory(base)) {
            return listOf(currentDay.toString())
        }
        val fromDisk = runCatching {
            Files.list(base).use { stream ->
                stream.filter { Files.isRegularFile(it) && it.fileName.toString().endsWith(".jsonl") }
                    .map { it.fileName.toString().removeSuffix(".jsonl") }
                    .toList()
            }
        }.getOrDefault(emptyList())
        return (fromDisk + currentDay.toString()).distinct().sortedDescending()
    }

    private fun loadDay(day: LocalDate) {
        val loaded = readFromDisk(day)
        todayRows.clear()
        todayRows.addAll(loaded.asReversed().take(MAX_MEMORY_ROWS))
    }

    private fun readFromDisk(day: LocalDate): List<DeskEvent> {
        val file = dir?.resolve("$day.jsonl") ?: return emptyList()
        if (!Files.isRegularFile(file)) {
            return emptyList()
        }
        return runCatching {
            Files.readAllLines(file)
                .filter { it.isNotBlank() }
                .mapNotNull { line -> runCatching { mapper.readValue<DeskEvent>(line) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private fun persist(day: LocalDate, event: DeskEvent) {
        val base = dir ?: return
        runCatching {
            Files.createDirectories(base)
            val file = base.resolve("$day.jsonl")
            val line = mapper.writeValueAsString(event) + "\n"
            Files.writeString(file, line, StandardOpenOption.CREATE, StandardOpenOption.APPEND)
        }
    }

    companion object {
        const val MAX_MEMORY_ROWS: Int = 500
    }
}
