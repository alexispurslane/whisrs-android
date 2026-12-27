package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** A 2400 px tall screen with a 128 px status bar and a 53 px navigation bar. Numbers for FUTO Keyboard come from a Pixel 6. */
class KeyboardHeightTest {

    private fun height(insetPx: Int?, topPx: Int?, previousPx: Int = 0) =
        keyboardHeightPx(insetPx, topPx, previousPx, screenHeightPx = 2400, topSafePx = 128, bottomSafePx = 53)

    @Test
    fun dockedKeyboardIsAsTallAsItsInset() {
        assertEquals(931, height(insetPx = 931, topPx = 1469))
    }

    @Test
    fun keyPopupDoesNotChangeTheHeight() {
        // FUTO takes touches on the whole screen while a popup is open.
        assertEquals("with insets", 931, height(insetPx = 931, topPx = 0, previousPx = 931))
        assertEquals("without insets", 931, height(insetPx = null, topPx = 0, previousPx = 931))
        assertEquals("stops at the status bar", 931, height(insetPx = null, topPx = 128, previousPx = 931))
        assertEquals("while floating", 700, height(insetPx = 0, topPx = 0, previousPx = 700))
    }

    @Test
    fun hiddenKeyboardHasNoHeight() {
        assertEquals(0, height(insetPx = 0, topPx = null, previousPx = 931))
        assertEquals(0, height(insetPx = null, topPx = null, previousPx = 931))
    }

    @Test
    fun fallsBackToWhereTheKeyboardStarts() {
        assertEquals("no insets before Android 11", 931, height(insetPx = null, topPx = 1469))
        assertEquals("floating keyboards have no inset", 700, height(insetPx = 0, topPx = 1700))
        assertEquals("or only the navigation bar's", 700, height(insetPx = 53, topPx = 1700))
        assertEquals("below the screen", 0, height(insetPx = null, topPx = 2500))
    }
}
