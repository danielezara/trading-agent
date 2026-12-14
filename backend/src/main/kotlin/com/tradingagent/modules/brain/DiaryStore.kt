package com.tradingagent.modules.brain

import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDate

/**
 * Stores concise qualitative trading lessons in Markdown (max 10 lines).
 * Notes inform Analyst/Manager reasoning only; they never alter numeric risk limits.
 */
class DiaryStore(
    private val file: Path = Path.of("data", "diario", "appunti.md"),
) {
    @Synchronized
    fun readNotes(): List<String> {
        if (!Files.isRegularFile(file)) {
            return emptyList()
        }
        return runCatching {
            Files.readAllLines(file)
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("#") }
                .takeLast(MAX_NOTES)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun appendNote(day: LocalDate, ticker: String, lesson: String): List<String> {
        val cleanTicker = ticker.trim().uppercase().ifBlank { "GENERALE" }
        val cleanLesson = lesson.replace("\r", " ").replace("\n", " ").trim()
        require(cleanLesson.isNotEmpty()) { "l'appunto non può essere vuoto" }
        val entry = "- [$day | $cleanTicker] $cleanLesson"
        val updated = (readNotes() + entry).takeLast(MAX_NOTES)
        persist(updated)
        return updated
    }

    @Synchronized
    fun replaceNotes(notes: List<String>): List<String> {
        val cleaned = notes
            .map { it.replace("\r", " ").replace("\n", " ").trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .takeLast(MAX_NOTES)
        persist(cleaned)
        return cleaned
    }

    private fun persist(notes: List<String>) {
        runCatching {
            file.parent?.let { Files.createDirectories(it) }
            val content = buildString {
                appendLine("# Appunti del desk")
                notes.forEach { appendLine(it) }
            }
            Files.writeString(file, content)
        }
    }

    companion object {
        const val MAX_NOTES: Int = 10
    }
}
