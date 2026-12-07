package dev.alexispurslane.whisrs.core

/**
 * Formats transcribed text for insertion into an active Android `InputConnection`.
 */
object TextCommitFormatter {

    private val NO_LEADING_SPACE_AFTER = setOf('(', '[', '{', '"', '\'', '/', '-', '—')

    /**
     * Trims [clauseText] and prepends one space when [textBeforeCursor] ends with text that
     * should be separated from the next word or sentence.
     */
    fun formatClauseForCommit(textBeforeCursor: CharSequence?, clauseText: String): String {
        val trimmed = clauseText.trim()
        if (trimmed.isEmpty()) return ""
        if (textBeforeCursor.isNullOrEmpty()) return trimmed

        val lastChar = textBeforeCursor[textBeforeCursor.length - 1]
        if (lastChar.isWhitespace() || lastChar in NO_LEADING_SPACE_AFTER) {
            return trimmed
        }
        return " $trimmed"
    }

    /**
     * Returns only the suffix of [nextText] not already committed in [committedSoFar].
     */
    fun incrementalSuffix(committedSoFar: String, nextText: String): String {
        if (nextText.startsWith(committedSoFar)) {
            return nextText.substring(committedSoFar.length)
        }
        var index = 0
        val limit = minOf(committedSoFar.length, nextText.length)
        while (index < limit && committedSoFar[index] == nextText[index]) {
            index++
        }
        return nextText.substring(index)
    }
}
