package dev.alexispurslane.whisrs.core

/**
 * Bounded in-memory text accumulator for floating-bubble dictation sessions.
 *
 * Applies the same incremental commits, deletions, and retroactive suffix replacements that
 * [DictationSession] emits for a live `InputConnection`, keeping the latest [maxChars] UTF-16
 * code units so cross-clause retroactive edits continue to match the tail reliably.
 */
class TranscriptBuffer(
    val maxChars: Int = MAX_TRANSCRIPT_CHARS,
) {
    init {
        require(maxChars > 0) { "maxChars must be positive" }
    }

    private val content = StringBuilder()

    /** Current buffered UTF-16 character count. */
    val length: Int
        get() = content.length

    /** Returns `true` when no characters are currently buffered. */
    fun isEmpty(): Boolean = content.isEmpty()

    /** Returns up to [maxLen] trailing UTF-16 code units for cursor-context lookback. */
    fun tail(maxLen: Int): String {
        require(maxLen >= 0) { "maxLen must be non-negative" }
        if (maxLen == 0 || content.isEmpty()) return ""
        val start = (content.length - maxLen).coerceAtLeast(0)
        return content.substring(start)
    }

    /** Appends [text] to the buffer and trims any oldest prefix exceeding [maxChars]. */
    fun applyCommit(text: String) {
        if (text.isEmpty()) return
        content.append(text)
        clampToLimit()
        checkInvariants()
    }

    /** Removes up to [charCount] trailing UTF-16 code units from the buffer. */
    fun applyDelete(charCount: Int) {
        require(charCount >= 0) { "charCount must be non-negative" }
        val toRemove = minOf(charCount, content.length)
        if (toRemove > 0) {
            content.delete(content.length - toRemove, content.length)
        }
        checkInvariants()
    }

    /** Atomically removes up to [deleteCharCount] trailing code units and appends [text]. */
    fun applyReplace(deleteCharCount: Int, text: String) {
        require(deleteCharCount >= 0) { "deleteCharCount must be non-negative" }
        val toRemove = minOf(deleteCharCount, content.length)
        if (toRemove > 0) {
            content.delete(content.length - toRemove, content.length)
        }
        if (text.isNotEmpty()) {
            content.append(text)
            clampToLimit()
        }
        checkInvariants()
    }

    /** Returns the raw untrimmed buffer content (preserving intentional seam whitespace). */
    fun rawContent(): String = content.toString()

    /** Returns the trimmed transcript ready for field insertion or clipboard delivery. */
    fun snapshot(): String = content.toString().trim()

    /** Clears all buffered text. */
    fun clear() {
        content.setLength(0)
        checkInvariants()
    }

    /** Verifies buffer capacity invariants. */
    fun checkInvariants() {
        check(content.length >= 0) { "buffer length cannot be negative" }
        check(content.length <= maxChars) {
            "buffer exceeded capacity: ${content.length} > $maxChars"
        }
    }

    private fun clampToLimit() {
        if (content.length > maxChars) {
            content.delete(0, content.length - maxChars)
        }
    }

    companion object {
        const val MAX_TRANSCRIPT_CHARS: Int = 65_536
    }
}
