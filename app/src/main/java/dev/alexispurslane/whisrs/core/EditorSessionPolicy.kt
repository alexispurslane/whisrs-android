package dev.alexispurslane.whisrs.core

/**
 * Identity of an Android text editor field used to decide whether an `onStartInputView` callback
 * belongs to the same active editor or a newly focused one.
 *
 * Intentionally excludes mutable `inputType` flags (such as multiline or auto-cap bits) that
 * WebView and Compose editors toggle mid-dictation while keeping the same field focused.
 */
data class EditorIdentity(
    val packageName: String?,
    val fieldId: Int,
    val fieldName: String?,
    val isPassword: Boolean = false,
    val isNoHistory: Boolean = false,
)

/** Pure policy deciding whether `VoiceImeService.onStartInputView` should keep the current session. */
object EditorSessionPolicy {
    fun shouldPreserveActiveSession(
        wasInputViewVisible: Boolean,
        restarting: Boolean,
        previous: EditorIdentity?,
        next: EditorIdentity?,
        hasRecordAudioPermission: Boolean,
        sessionState: SessionState?,
        inEditorPanel: Boolean,
    ): Boolean {
        if (!wasInputViewVisible || !hasRecordAudioPermission) return false
        if (previous == null || next == null) return false

        val hasLiveSession = sessionState != null &&
            sessionState !is SessionState.Idle &&
            sessionState !is SessionState.Failed
        if (!hasLiveSession && !inEditorPanel) return false

        if (previous.isPassword != next.isPassword || previous.isNoHistory != next.isNoHistory) {
            return false
        }
        if (previous.fieldId != next.fieldId || previous.fieldName != next.fieldName) {
            return false
        }

        val hasNamedPackage = !previous.packageName.isNullOrBlank() && previous.packageName == next.packageName
        return if (restarting) {
            previous.packageName == next.packageName
        } else {
            hasNamedPackage
        }
    }
}
