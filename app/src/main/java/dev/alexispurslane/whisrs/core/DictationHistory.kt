package dev.alexispurslane.whisrs.core

import org.json.JSONArray
import org.json.JSONObject

/** How long local dictation history entries are kept on device. */
enum class HistoryRetention(
    val storageKey: String,
    val label: String,
    val durationMs: Long?,
) {
    Off("off", "Off", 0L),
    OneDay("24h", "24 hours", 24L * 60L * 60L * 1000L),
    SevenDays("7d", "7 days", 7L * 24L * 60L * 60L * 1000L),
    ThirtyDays("30d", "30 days", 30L * 24L * 60L * 60L * 1000L),
    Forever("forever", "Forever", null);

    companion object {
        val DEFAULT: HistoryRetention = SevenDays

        fun fromStorageKey(key: String?): HistoryRetention =
            entries.firstOrNull { it.storageKey == key } ?: DEFAULT
    }
}

/** How a recorded dictation ended. */
enum class HistoryStatus(val storageKey: String, val label: String) {
    Delivered("delivered", "Inserted"),
    Copied("copied", "Copied"),
    Salvaged("salvaged", "Recovered"),
    Discarded("discarded", "Discarded");

    companion object {
        fun fromStorageKey(key: String?): HistoryStatus =
            entries.firstOrNull { it.storageKey == key } ?: Delivered
    }
}

/** One persisted on-device dictation history record for zero-loss recovery and quick copy. */
data class DictationHistoryEntry(
    val id: String,
    val timestampMs: Long,
    val text: String,
    val surface: DictationSurface,
    val status: HistoryStatus,
    val model: String,
)

/**
 * Pure helpers for bounded on-device dictation history pruning and JSON serialization.
 */
object DictationHistory {
    const val MAX_ENTRIES: Int = 60
    const val MAX_ENTRY_CHARS: Int = 8_192

    /** Drops expired entries and caps total count at [MAX_ENTRIES], newest first. */
    fun prune(
        entries: List<DictationHistoryEntry>,
        retention: HistoryRetention,
        nowMs: Long,
    ): List<DictationHistoryEntry> {
        if (retention == HistoryRetention.Off) return emptyList()
        val maxAge = retention.durationMs
        return entries
            .asSequence()
            .filter { it.text.isNotBlank() }
            .filter { maxAge == null || nowMs - it.timestampMs <= maxAge }
            .sortedByDescending { it.timestampMs }
            .take(MAX_ENTRIES)
            .toList()
    }

    /** Prepends a new trimmed entry (if non-blank and retention is enabled) and prunes. */
    fun append(
        existing: List<DictationHistoryEntry>,
        entry: DictationHistoryEntry,
        retention: HistoryRetention,
        nowMs: Long,
    ): List<DictationHistoryEntry> {
        if (retention == HistoryRetention.Off) return emptyList()
        val trimmed = entry.text.trim().take(MAX_ENTRY_CHARS)
        if (trimmed.isEmpty()) return prune(existing, retention, nowMs)
        val normalized = entry.copy(text = trimmed)
        val combined = buildList(existing.size + 1) {
            add(normalized)
            for (item in existing) {
                if (item.id != normalized.id) add(item)
            }
        }
        return prune(combined, retention, nowMs)
    }

    /** Encodes [entries] to a compact JSON array string. */
    fun encodeJson(entries: List<DictationHistoryEntry>): String {
        val arr = JSONArray()
        for (entry in entries.take(MAX_ENTRIES)) {
            arr.put(
                JSONObject()
                    .put("id", entry.id)
                    .put("timestampMs", entry.timestampMs)
                    .put("text", entry.text.take(MAX_ENTRY_CHARS))
                    .put("surface", entry.surface.name)
                    .put("status", entry.status.storageKey)
                    .put("model", entry.model),
            )
        }
        return arr.toString()
    }

    /** Decodes JSON produced by [encodeJson], ignoring malformed individual elements safely. */
    fun decodeJson(raw: String): List<DictationHistoryEntry> {
        if (raw.isBlank()) return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<DictationHistoryEntry>(minOf(arr.length(), MAX_ENTRIES))
        val seenIds = HashSet<String>()
        for (i in 0 until minOf(arr.length(), MAX_ENTRIES * 2)) {
            val obj = arr.optJSONObject(i) ?: continue
            val id = obj.optNonNullString("id").trim()
            val text = obj.optNonNullString("text").trim().take(MAX_ENTRY_CHARS)
            val timestampMs = obj.optLong("timestampMs", 0L)
            if (id.isEmpty() || text.isEmpty() || timestampMs <= 0L || !seenIds.add(id)) continue
            val surface = when (obj.optNonNullString("surface")) {
                DictationSurface.FloatingBubble.name -> DictationSurface.FloatingBubble
                else -> DictationSurface.VoiceIme
            }
            val status = HistoryStatus.fromStorageKey(obj.optNonNullString("status"))
            val model = obj.optNonNullString("model")
            out.add(
                DictationHistoryEntry(
                    id = id,
                    timestampMs = timestampMs,
                    text = text,
                    surface = surface,
                    status = status,
                    model = model,
                ),
            )
        }
        return out.sortedByDescending { it.timestampMs }.take(MAX_ENTRIES)
    }

    // Android's AOSP org.json.JSONObject.optString coerces JSONObject.NULL to the literal string
    // "null", unlike the JVM test dependency. Guard with isNull() explicitly.
    private fun JSONObject.optNonNullString(key: String): String =
        if (isNull(key)) "" else optString(key, "")
}
