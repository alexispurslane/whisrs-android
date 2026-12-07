package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextCommitFormatterTest {

    @Test
    fun insertsClauseDirectlyIntoEmptyField() {
        assertEquals("Hello world.", TextCommitFormatter.formatClauseForCommit("", "  Hello world.  "))
    }

    @Test
    fun insertsClauseDirectlyWhenTextBeforeCursorIsNull() {
        assertEquals("Hello world.", TextCommitFormatter.formatClauseForCommit(null, "Hello world."))
    }

    @Test
    fun returnsEmptyStringForBlankClause() {
        assertEquals("", TextCommitFormatter.formatClauseForCommit("Existing", "   "))
    }

    @Test
    fun prependsSingleSpaceAfterWordOrPunctuation() {
        assertEquals(" Second clause.", TextCommitFormatter.formatClauseForCommit("First clause.", "Second clause."))
        assertEquals(" world", TextCommitFormatter.formatClauseForCommit("Hello", "world"))
    }

    @Test
    fun doesNotDoubleSpaceAfterTrailingWhitespaceOrNewline() {
        assertEquals("Second clause.", TextCommitFormatter.formatClauseForCommit("First clause. ", "Second clause."))
        assertEquals("Second line.", TextCommitFormatter.formatClauseForCommit("First line.\n", "Second line."))
    }

    @Test
    fun doesNotPrependSpaceAfterOpeningDelimiters() {
        assertEquals("hello", TextCommitFormatter.formatClauseForCommit("(", "hello"))
        assertEquals("quoted", TextCommitFormatter.formatClauseForCommit("\"", "quoted"))
        assertEquals("path", TextCommitFormatter.formatClauseForCommit("/", "path"))
    }

    @Test
    fun computesIncrementalSuffixWithoutRepeatingCommittedPrefix() {
        assertEquals("", TextCommitFormatter.incrementalSuffix("Hello world.", "Hello world."))
        assertEquals(" world", TextCommitFormatter.incrementalSuffix("Hello", "Hello world"))
        assertEquals("there", TextCommitFormatter.incrementalSuffix("Hello world", "Hello there"))
    }
}
