package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DictationHistoryTest {

    private fun entry(
        id: String,
        ts: Long,
        text: String,
        surface: DictationSurface = DictationSurface.FloatingBubble,
        status: HistoryStatus = HistoryStatus.Delivered,
    ) = DictationHistoryEntry(
        id = id,
        timestampMs = ts,
        text = text,
        surface = surface,
        status = status,
        model = "lfm3-audio-tidy",
    )

    @Test
    fun pruneRespectsRetentionWindowsAndSortsNewestFirst() {
        val dayMs = 24L * 60L * 60L * 1000L
        val now = 100L * dayMs
        val items = listOf(
            entry("old", now - 10 * dayMs, "Ten days old"),
            entry("recent", now - 2 * dayMs, "Two days old"),
            entry("today", now - 1_000L, "Just now"),
        )

        assertTrue(DictationHistory.prune(items, HistoryRetention.Off, now).isEmpty())
        assertEquals(listOf("today"), DictationHistory.prune(items, HistoryRetention.OneDay, now).map { it.id })
        assertEquals(
            listOf("today", "recent"),
            DictationHistory.prune(items, HistoryRetention.SevenDays, now).map { it.id },
        )
        assertEquals(
            listOf("today", "recent", "old"),
            DictationHistory.prune(items, HistoryRetention.Forever, now).map { it.id },
        )
    }

    @Test
    fun appendTrimsIgnoresBlankAndCapsMaxEntries() {
        val now = 1_000_000L
        var list = emptyList<DictationHistoryEntry>()
        list = DictationHistory.append(list, entry("blank", now, "   "), HistoryRetention.SevenDays, now)
        assertTrue(list.isEmpty())

        for (i in 1..75) {
            list = DictationHistory.append(
                list,
                entry("e$i", now + i, "  Sentence $i  "),
                HistoryRetention.Forever,
                now + i,
            )
        }
        assertEquals(DictationHistory.MAX_ENTRIES, list.size)
        assertEquals("Sentence 75", list.first().text)
    }

    @Test
    fun jsonRoundTripPreservesFieldsAndIgnoresCorruptItems() {
        val original = listOf(
            entry("a", 2000L, "Hello world.", DictationSurface.FloatingBubble, HistoryStatus.Salvaged),
            entry("b", 1000L, "Second note.", DictationSurface.VoiceIme, HistoryStatus.Delivered),
        )
        val encoded = DictationHistory.encodeJson(original)
        val decoded = DictationHistory.decodeJson(encoded)
        assertEquals(original, decoded)

        assertTrue(DictationHistory.decodeJson("not json").isEmpty())
        assertTrue(DictationHistory.decodeJson("[{\"id\":\"\",\"text\":\"x\",\"timestampMs\":1}]").isEmpty())
    }

    @Test
    fun decodeJsonGuardsExplicitNullsAndDeduplicatesIds() {
        val raw = """
            [
              {"id":"dup","timestampMs":3000,"text":"First copy","surface":"FloatingBubble","status":"Delivered","model":null},
              {"id":"dup","timestampMs":2000,"text":"Duplicate ignored","surface":"FloatingBubble","status":"Delivered","model":"m"},
              {"id":null,"timestampMs":1000,"text":"Missing id","surface":"FloatingBubble","status":"Delivered","model":"m"},
              {"id":"nulltext","timestampMs":1000,"text":null,"surface":"FloatingBubble","status":"Delivered","model":"m"}
            ]
        """.trimIndent()
        val decoded = DictationHistory.decodeJson(raw)
        assertEquals(1, decoded.size)
        assertEquals("dup", decoded.single().id)
        assertEquals("First copy", decoded.single().text)
        assertEquals("", decoded.single().model)
    }
}
