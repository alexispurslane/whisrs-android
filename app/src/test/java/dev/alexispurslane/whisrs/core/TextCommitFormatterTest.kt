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
    fun prependsSingleSpaceAfterSentenceAndLowercasesMidSentence() {
        assertEquals(" Second clause.", TextCommitFormatter.formatClauseForCommit("First clause.", "Second clause."))
        assertEquals(" world", TextCommitFormatter.formatClauseForCommit("Hello", "world"))
        assertEquals(" really big", TextCommitFormatter.formatClauseForCommit("I went to the", "Really big"))
    }

    @Test
    fun doesNotDoubleSpaceAfterTrailingWhitespaceOrNewline() {
        assertEquals("Second clause.", TextCommitFormatter.formatClauseForCommit("First clause. ", "Second clause."))
        assertEquals("Second line.", TextCommitFormatter.formatClauseForCommit("First line.\n", "Second line."))
        assertEquals("Buy milk.", TextCommitFormatter.formatClauseForCommit("- ", "Buy milk."))
    }

    @Test
    fun doesNotPrependSpaceAfterOpeningDelimiters() {
        assertEquals("hello", TextCommitFormatter.formatClauseForCommit("(", "hello"))
        assertEquals("quoted", TextCommitFormatter.formatClauseForCommit("\"", "quoted"))
        assertEquals("path", TextCommitFormatter.formatClauseForCommit("/", "path"))
    }

    @Test
    fun splicesCleanlyBeforeExistingPunctuationWithoutDoubling() {
        assertEquals(
            " yesterday",
            TextCommitFormatter.formatClauseForCommit("I went to the store", "Yesterday.", "."),
        )
        assertEquals(
            "Thursday",
            TextCommitFormatter.formatClauseForCommit("Meet on ", "Thursday.", "."),
        )
        assertEquals(
            " really",
            TextCommitFormatter.formatClauseForCommit("Really", "Really?", "?"),
        )
    }

    @Test
    fun splicesCleanlyMidSentenceBeforeLowercaseWord() {
        assertEquals(
            "really big ",
            TextCommitFormatter.formatClauseForCommit("I went to the ", "Really big.", "store yesterday."),
        )
        assertEquals(
            " really big",
            TextCommitFormatter.formatClauseForCommit("I went to the", "Really big.", " store yesterday."),
        )
        assertEquals(
            "Hello. ",
            TextCommitFormatter.formatClauseForCommit("", "Hello.", "World."),
        )
    }

    @Test
    fun preservesAcronymsCamelCaseDigitsPronounIAndCalendarWordsMidSentence() {
        assertEquals("I'm ready ", TextCommitFormatter.formatClauseForCommit("Because ", "I'm ready.", "now."))
        assertEquals("I think ", TextCommitFormatter.formatClauseForCommit("When ", "I think.", "about it."))
        assertEquals("API keys ", TextCommitFormatter.formatClauseForCommit("Rotate the ", "API keys.", "today."))
        assertEquals("GitHub repo ", TextCommitFormatter.formatClauseForCommit("Check the ", "GitHub repo.", "first."))
        assertEquals("NixOS config ", TextCommitFormatter.formatClauseForCommit("Edit the ", "NixOS config.", "later."))
        assertEquals("A100 GPU ", TextCommitFormatter.formatClauseForCommit("Rent an ", "A100 GPU.", "tonight."))
        assertEquals("Monday morning ", TextCommitFormatter.formatClauseForCommit("Meet on ", "Monday morning.", "early."))
    }

    @Test
    fun trustsServerCasingWhenCursorContextAwareIsActive() {
        assertEquals(
            "Sarah ",
            TextCommitFormatter.formatClauseForCommit(
                textBeforeCursor = "I met ",
                clauseText = "Sarah.",
                textAfterCursor = "at noon.",
                trustServerCasing = true,
            ),
        )
    }

    @Test
    fun computesIncrementalSuffixWithoutRepeatingCommittedPrefix() {
        assertEquals("", TextCommitFormatter.incrementalSuffix("Hello world.", "Hello world."))
        assertEquals(" world", TextCommitFormatter.incrementalSuffix("Hello", "Hello world"))
        assertEquals("there", TextCommitFormatter.incrementalSuffix("Hello world", "Hello there"))
    }
}
