package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptBufferTest {

    @Test
    fun commitsDeletesAndReplacesRetroactively() {
        val buffer = TranscriptBuffer()
        assertTrue(buffer.isEmpty())
        assertEquals("", buffer.tail(8))
        assertEquals("", buffer.snapshot())

        buffer.applyCommit("I think we should meet on Tuesday.")
        assertFalse(buffer.isEmpty())
        assertEquals("Tuesday.", buffer.tail(8))

        buffer.applyReplace(deleteCharCount = "Tuesday.".length, text = "Thursday at 3.")
        assertEquals("I think we should meet on Thursday at 3.", buffer.snapshot())

        buffer.applyDelete(1)
        assertEquals("I think we should meet on Thursday at 3", buffer.snapshot())

        buffer.applyDelete(999)
        assertTrue(buffer.isEmpty())
        assertEquals("", buffer.snapshot())
    }

    @Test
    fun clampsOldestPrefixWhenExceedingMaxCharsWhilePreservingTail() {
        val buffer = TranscriptBuffer(maxChars = 16)
        buffer.applyCommit("0123456789")
        buffer.applyCommit("abcdefghij")

        assertEquals(16, buffer.length)
        assertEquals("456789abcdefghij", buffer.snapshot())
        assertEquals("fghij", buffer.tail(5))

        buffer.applyReplace(deleteCharCount = 5, text = "XYZ")
        assertEquals("456789abcdeXYZ", buffer.snapshot())
        buffer.checkInvariants()
    }

    @Test
    fun handlesZeroLengthsAndClearCleanly() {
        val buffer = TranscriptBuffer(maxChars = 32)
        buffer.applyCommit("")
        assertTrue(buffer.isEmpty())
        buffer.applyCommit("  hello world  ")
        assertEquals("", buffer.tail(0))
        assertEquals("hello world", buffer.snapshot())

        buffer.applyReplace(deleteCharCount = 0, text = "")
        assertEquals("hello world", buffer.snapshot())

        buffer.clear()
        assertTrue(buffer.isEmpty())
        assertEquals(0, buffer.length)
        buffer.checkInvariants()
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveCapacity() {
        TranscriptBuffer(maxChars = 0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNegativeDeleteCount() {
        TranscriptBuffer().applyDelete(-1)
    }
}
