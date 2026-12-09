package dev.alexispurslane.whisrs.core

/**
 * Formats transcribed text for insertion into an active text slot bounded by surrounding cursor
 * context.
 */
object TextCommitFormatter {

    private val NO_LEADING_SPACE_AFTER = setOf('(', '[', '{', '"', '\'', '“', '‘', '/', '-', '—')
    private val NO_LEADING_SPACE_BEFORE = setOf(',', '.', '!', '?', ';', ':', '…', ')', ']', '}')
    private val NO_TRAILING_SPACE_BEFORE = setOf(
        '.', ',', '!', '?', ';', ':', '…', ')', ']', '}', '"', '\'', '”', '’', '/', '-', '—',
    )
    private val TRAILING_CLOSERS = setOf('"', '\'', '”', '’', ')', ']', '}')
    private val SENTENCE_TERMINATORS = setOf('.', '!', '?', '…')
    private val RIGHT_SEAM_PUNCTUATION = setOf('.', '!', '?', ',', ';', ':', '…')
    private val LINE_START_BULLETS = setOf("-", "*", "•")

    private val CALENDAR_PROPER_NOUNS = setOf(
        "Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday",
        "January", "February", "March", "April", "May", "June",
        "July", "August", "September", "October", "November", "December",
    )

    /**
     * Trims [clauseText] and normalizes leading/trailing spacing, doubled right-seam punctuation,
     * and mid-sentence capitalization against [textBeforeCursor] and [textAfterCursor].
     *
     * When [trustServerCasing] is `true` (the server already ran cursor-context-aware tagging for
     * this exact slot), leading capitalization is preserved verbatim and only spacing and right-seam
     * punctuation collisions are normalized.
     */
    fun formatClauseForCommit(
        textBeforeCursor: CharSequence?,
        clauseText: String,
        textAfterCursor: CharSequence? = null,
        trustServerCasing: Boolean = false,
    ): String {
        var body = clauseText.trim()
        if (body.isEmpty()) return ""

        val beforeStr = textBeforeCursor?.toString().orEmpty()
        val afterStr = textAfterCursor?.toString().orEmpty()

        if (!trustServerCasing && isMidSentenceBefore(beforeStr) && shouldLowercaseLeadingWord(body)) {
            body = body.replaceFirstChar { it.lowercaseChar() }
        }

        body = trimConflictingTrailingPunctuation(body, afterStr)
        if (body.isEmpty()) return ""

        val needsLeadingSpace = beforeStr.isNotEmpty() &&
            !beforeStr.last().isWhitespace() &&
            beforeStr.last() !in NO_LEADING_SPACE_AFTER &&
            body.first() !in NO_LEADING_SPACE_BEFORE

        val needsTrailingSpace = afterStr.isNotEmpty() &&
            !afterStr.first().isWhitespace() &&
            afterStr.first() !in NO_TRAILING_SPACE_BEFORE &&
            !body.last().isWhitespace() &&
            body.last() !in NO_LEADING_SPACE_AFTER

        val prefix = if (needsLeadingSpace) " " else ""
        val suffix = if (needsTrailingSpace) " " else ""
        return "$prefix$body$suffix"
    }

    /**
     * Formats a retroactive replacement for the right seam when a legacy server (not cursor-context
     * aware) rewrites a clause whose trailing period or space was adapted locally for [textAfterCursor].
     */
    fun adaptReplacementForRightSeam(
        replaceText: String,
        textAfterCursor: CharSequence?,
    ): String {
        val afterStr = textAfterCursor?.toString().orEmpty()
        if (afterStr.isEmpty() || replaceText.isEmpty()) return replaceText

        val leadingWs = replaceText.takeWhile { it.isWhitespace() }
        var body = replaceText.trim()
        if (body.isEmpty()) return replaceText

        body = trimConflictingTrailingPunctuation(body, afterStr)
        if (body.isEmpty()) return ""

        val needsTrailingSpace = !afterStr.first().isWhitespace() &&
            afterStr.first() !in NO_TRAILING_SPACE_BEFORE &&
            !body.last().isWhitespace() &&
            body.last() !in NO_LEADING_SPACE_AFTER

        val suffix = if (needsTrailingSpace) " " else ""
        return "$leadingWs$body$suffix"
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

    /**
     * Returns `true` when [beforeStr] places the cursor inside an unfinished sentence on the
     * current line (not at the start of the field, a new line, a list bullet, or after `.`/`!`/`?`).
     */
    internal fun isMidSentenceBefore(beforeStr: String): Boolean {
        val currentLine = beforeStr.substringAfterLast('\n')
        val trimmed = currentLine.trimEnd()
        if (trimmed.isEmpty()) return false
        if (trimmed in LINE_START_BULLETS) return false

        var idx = trimmed.length - 1
        while (idx >= 0 && trimmed[idx] in TRAILING_CLOSERS) {
            idx--
        }
        if (idx < 0) return false
        return trimmed[idx] !in SENTENCE_TERMINATORS
    }

    /**
     * Returns `true` when the leading word of [text] looks like a regular sentence-initial word
     * that is safe to lowercase mid-sentence (preserving `"I"`/`"I'..."`, acronyms like `API`,
     * camelCase like `GitHub`/`NixOS`, alphanumeric names like `A100`, and calendar days/months).
     */
    internal fun shouldLowercaseLeadingWord(text: String): Boolean {
        if (text.isEmpty() || !text[0].isUpperCase()) return false
        val word = extractLeadingWord(text)
        if (word.isEmpty()) return false
        if (word == "I" || word.startsWith("I'") || word.startsWith("I’")) return false
        if (word.drop(1).any { it.isUpperCase() }) return false
        if (word.any { it.isDigit() }) return false
        if (word in CALENDAR_PROPER_NOUNS) return false
        return true
    }

    private fun extractLeadingWord(text: String): String {
        var end = 0
        while (end < text.length) {
            val ch = text[end]
            if (ch.isLetterOrDigit() || ch == '\'' || ch == '’') {
                end++
            } else {
                break
            }
        }
        return text.substring(0, end)
    }

    private fun trimConflictingTrailingPunctuation(body: String, afterStr: String): String {
        if (body.isEmpty() || afterStr.isEmpty()) return body
        val afterFirst = afterStr.firstOrNull()
        val afterTrimmedFirst = afterStr.trimStart().firstOrNull()

        // Never double an identical punctuation mark immediately after the cursor (e.g. "store|." or "Really|?").
        if (afterFirst != null && afterFirst in RIGHT_SEAM_PUNCTUATION && body.last() == afterFirst) {
            if (!(afterFirst == '.' && body.endsWith(".."))) {
                return body.dropLast(1).trimEnd()
            }
        }

        // Strip a redundant trailing sentence period when right-seam punctuation or a lowercase
        // continuation word follows immediately after the cursor.
        if (body.endsWith('.') && !body.endsWith("..")) {
            val followedByRightPunct = afterTrimmedFirst != null && afterTrimmedFirst in RIGHT_SEAM_PUNCTUATION
            val followedByLowercaseContinuation = afterTrimmedFirst != null && afterTrimmedFirst.isLowerCase()
            if (followedByRightPunct || followedByLowercaseContinuation) {
                return body.dropLast(1).trimEnd()
            }
        }

        return body
    }
}
