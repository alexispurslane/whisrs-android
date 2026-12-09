package dev.alexispurslane.whisrs.core

/** Directional movement for the text-editor cursor D-pad. */
enum class CursorDirection {
    LEFT,
    RIGHT,
    UP,
    DOWN,
}

/**
 * Pure editing operations produced by [TextEditLogic] and executed against Android's `InputConnection`
 * and `ClipboardManager`.
 */
sealed interface EditAction {
    data class ReplaceSelection(val text: String) : EditAction
    data class DeleteSurroundingAndCommit(val deleteBefore: Int, val text: String) : EditAction
    data object SendBackspaceKey : EditAction
    data class CopyToClipboard(val text: String) : EditAction
    data object RequestPlatformCopy : EditAction
    data class CutToClipboard(val text: String) : EditAction
    data object RequestPlatformCut : EditAction
    data object RequestPlatformPaste : EditAction
    data object RequestPlatformSelectAll : EditAction
    data object RequestPlatformUndo : EditAction
    data object RequestPlatformRedo : EditAction
    data class MoveCursor(val direction: CursorDirection, val extendSelection: Boolean) : EditAction
    data object TriggerEditorAction : EditAction
}

/**
 * Pure text-editing rules for the voice keyboard's delete, cut, copy, paste, cursor navigation,
 * selection, undo/redo, punctuation, and enter keys.
 */
object TextEditLogic {

    private val ATTACHING_PUNCTUATION = setOf(",", ".", "?", "!", ":", ";")

    /**
     * Deletes the active selection when text is highlighted; otherwise dispatches a standard
     * backspace key event so graphemes and emoji delete cleanly.
     */
    fun planDelete(selectedText: CharSequence?): EditAction {
        if (!selectedText.isNullOrEmpty()) {
            return EditAction.ReplaceSelection("")
        }
        return EditAction.SendBackspaceKey
    }

    /**
     * Copies highlighted text directly to the system clipboard, or falls back to the focused
     * editor's platform copy command when selection cannot be read.
     */
    fun planCopy(selectedText: CharSequence?): EditAction {
        if (!selectedText.isNullOrEmpty()) {
            return EditAction.CopyToClipboard(selectedText.toString())
        }
        return EditAction.RequestPlatformCopy
    }

    /**
     * Cuts highlighted text directly to the system clipboard and deletes the selection, or falls
     * back to the focused editor's platform cut command when selection cannot be read.
     */
    fun planCut(selectedText: CharSequence?): EditAction {
        if (!selectedText.isNullOrEmpty()) {
            return EditAction.CutToClipboard(selectedText.toString())
        }
        return EditAction.RequestPlatformCut
    }

    /**
     * Commits plain text from the clipboard (inserting at the caret or replacing any active
     * selection), or falls back to the editor's platform paste command when clipboard text is empty.
     */
    fun planPaste(clipboardText: CharSequence?): EditAction {
        if (!clipboardText.isNullOrEmpty()) {
            return EditAction.ReplaceSelection(clipboardText.toString())
        }
        return EditAction.RequestPlatformPaste
    }

    /** Moves the cursor or extends the active selection in [direction]. */
    fun planCursorMove(direction: CursorDirection, selectMode: Boolean): EditAction =
        EditAction.MoveCursor(direction = direction, extendSelection = selectMode)

    /** Selects all text in the focused editor. */
    fun planSelectAll(): EditAction = EditAction.RequestPlatformSelectAll

    /** Requests a platform-level undo when no dictated clause undo is pending. */
    fun planPlatformUndo(): EditAction = EditAction.RequestPlatformUndo

    /** Requests a platform-level redo in the focused editor. */
    fun planRedo(): EditAction = EditAction.RequestPlatformRedo

    /**
     * Inserts [punctuation]. Replaces any active selection directly; when appending attaching
     * punctuation after a word followed by a single horizontal space, trims that space first so
     * `"Hello "` + `"."` becomes `"Hello."`.
     */
    fun planPunctuation(
        punctuation: String,
        selectedText: CharSequence?,
        textBeforeCursor: CharSequence?,
    ): EditAction {
        if (!selectedText.isNullOrEmpty()) {
            return EditAction.ReplaceSelection(punctuation)
        }
        if (punctuation in ATTACHING_PUNCTUATION && hasTrimmableTrailingSpace(textBeforeCursor)) {
            return EditAction.DeleteSurroundingAndCommit(deleteBefore = 1, text = punctuation)
        }
        return EditAction.ReplaceSelection(punctuation)
    }

    /**
     * Inserts a newline in multiline fields, or runs the editor's default action (Send, Search, Go)
     * in single-line fields that declare an explicit action.
     */
    fun planNewlineOrAction(isMultiline: Boolean, hasExplicitAction: Boolean): EditAction {
        return if (!isMultiline && hasExplicitAction) {
            EditAction.TriggerEditorAction
        } else {
            EditAction.ReplaceSelection("\n")
        }
    }

    private fun hasTrimmableTrailingSpace(textBeforeCursor: CharSequence?): Boolean {
        if (textBeforeCursor == null || textBeforeCursor.length < 2) return false
        val last = textBeforeCursor[textBeforeCursor.length - 1]
        val beforeLast = textBeforeCursor[textBeforeCursor.length - 2]
        return last == ' ' && !beforeLast.isWhitespace()
    }
}
