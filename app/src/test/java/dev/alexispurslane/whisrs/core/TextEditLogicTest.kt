package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TextEditLogicTest {

    @Test
    fun deleteReplacesSelectedTextInsteadOfDeletingBeforeSelectionStart() {
        assertEquals(
            EditAction.ReplaceSelection(""),
            TextEditLogic.planDelete(selectedText = "selected phrase"),
        )
    }

    @Test
    fun deleteSendsBackspaceKeyWhenNothingIsSelected() {
        assertEquals(EditAction.SendBackspaceKey, TextEditLogic.planDelete(selectedText = null))
        assertEquals(EditAction.SendBackspaceKey, TextEditLogic.planDelete(selectedText = ""))
    }

    @Test
    fun copyPlacesSelectedTextOnClipboardDirectly() {
        assertEquals(
            EditAction.CopyToClipboard("hello world"),
            TextEditLogic.planCopy(selectedText = "hello world"),
        )
    }

    @Test
    fun copyFallsBackToPlatformCopyWhenSelectionUnavailable() {
        assertEquals(EditAction.RequestPlatformCopy, TextEditLogic.planCopy(selectedText = null))
        assertEquals(EditAction.RequestPlatformCopy, TextEditLogic.planCopy(selectedText = ""))
    }

    @Test
    fun pasteCommitsClipboardTextToInsertOrReplaceSelection() {
        assertEquals(
            EditAction.ReplaceSelection("pasted text"),
            TextEditLogic.planPaste(clipboardText = "pasted text"),
        )
    }

    @Test
    fun pasteFallsBackToPlatformPasteWhenClipboardTextIsEmpty() {
        assertEquals(EditAction.RequestPlatformPaste, TextEditLogic.planPaste(clipboardText = null))
        assertEquals(EditAction.RequestPlatformPaste, TextEditLogic.planPaste(clipboardText = ""))
    }

    @Test
    fun attachingPunctuationRemovesSingleTrailingSpaceBeforeInserting() {
        for (mark in listOf(",", ".", "?", "!", ":", ";")) {
            assertEquals(
                "Expected space trim before $mark",
                EditAction.DeleteSurroundingAndCommit(deleteBefore = 1, text = mark),
                TextEditLogic.planPunctuation(mark, selectedText = null, textBeforeCursor = "Hello "),
            )
        }
    }

    @Test
    fun attachingPunctuationDoesNotDeleteNewlineOrNonSpace() {
        assertEquals(
            EditAction.ReplaceSelection("."),
            TextEditLogic.planPunctuation(".", selectedText = null, textBeforeCursor = "Hello"),
        )
        assertEquals(
            EditAction.ReplaceSelection("."),
            TextEditLogic.planPunctuation(".", selectedText = null, textBeforeCursor = "Hello\n"),
        )
        assertEquals(
            EditAction.ReplaceSelection("."),
            TextEditLogic.planPunctuation(".", selectedText = null, textBeforeCursor = " "),
        )
    }

    @Test
    fun punctuationReplacesActiveSelectionDirectly() {
        assertEquals(
            EditAction.ReplaceSelection("?"),
            TextEditLogic.planPunctuation("?", selectedText = ".", textBeforeCursor = "Hello "),
        )
    }

    @Test
    fun nonAttachingPunctuationDoesNotStripPrecedingSpace() {
        assertEquals(
            EditAction.ReplaceSelection("-"),
            TextEditLogic.planPunctuation("-", selectedText = null, textBeforeCursor = "Hello "),
        )
    }

    @Test
    fun newlineKeyInsertsLineBreakInMultilineAndTriggersActionInSingleLine() {
        assertEquals(
            EditAction.ReplaceSelection("\n"),
            TextEditLogic.planNewlineOrAction(isMultiline = true, hasExplicitAction = true),
        )
        assertEquals(
            EditAction.TriggerEditorAction,
            TextEditLogic.planNewlineOrAction(isMultiline = false, hasExplicitAction = true),
        )
        assertEquals(
            EditAction.ReplaceSelection("\n"),
            TextEditLogic.planNewlineOrAction(isMultiline = false, hasExplicitAction = false),
        )
    }

    @Test
    fun cutPlacesSelectedTextOnClipboardOrFallsBackToPlatformCut() {
        assertEquals(
            EditAction.CutToClipboard("remove me"),
            TextEditLogic.planCut(selectedText = "remove me"),
        )
        assertEquals(EditAction.RequestPlatformCut, TextEditLogic.planCut(selectedText = null))
        assertEquals(EditAction.RequestPlatformCut, TextEditLogic.planCut(selectedText = ""))
    }

    @Test
    fun plansCursorMovementSelectionSelectAllUndoAndRedo() {
        for (dir in CursorDirection.values()) {
            assertEquals(
                EditAction.MoveCursor(dir, extendSelection = false),
                TextEditLogic.planCursorMove(dir, selectMode = false),
            )
            assertEquals(
                EditAction.MoveCursor(dir, extendSelection = true),
                TextEditLogic.planCursorMove(dir, selectMode = true),
            )
        }
        assertEquals(EditAction.RequestPlatformSelectAll, TextEditLogic.planSelectAll())
        assertEquals(EditAction.RequestPlatformUndo, TextEditLogic.planPlatformUndo())
        assertEquals(EditAction.RequestPlatformRedo, TextEditLogic.planRedo())
    }
}
