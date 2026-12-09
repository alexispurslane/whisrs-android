package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorSessionPolicyTest {

    private val webViewEditor = EditorIdentity(
        packageName = "com.t3code.mobile",
        fieldId = 0,
        fieldName = null,
        isPassword = false,
        isNoHistory = false,
    )

    private val listeningState = SessionState.Listening(
        model = DEFAULT_MODEL,
        clausesCommitted = 1,
        lastClause = "Hello.",
        canUndoLastClause = true,
    )

    @Test
    fun preservesLiveSessionWhenWebViewRebindsSameEditorWithRestartingFalse() {
        assertTrue(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = false,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun preservesLiveSessionWhenSameFieldRestartsInConnectingListeningPausedOrStopping() {
        val activeStates = listOf(
            SessionState.Connecting(DEFAULT_MODEL),
            listeningState,
            SessionState.Paused(DEFAULT_MODEL, clausesCommitted = 1, lastClause = "Hello.", canUndoLastClause = true),
            SessionState.Stopping(DEFAULT_MODEL, clausesCommitted = 1, lastClause = "Hello."),
        )
        for (state in activeStates) {
            assertTrue(
                "Expected preservation for state $state",
                EditorSessionPolicy.shouldPreserveActiveSession(
                    wasInputViewVisible = true,
                    restarting = true,
                    previous = webViewEditor,
                    next = webViewEditor,
                    hasRecordAudioPermission = true,
                    sessionState = state,
                    inEditorPanel = false,
                ),
            )
        }
    }

    @Test
    fun preservesEditorPanelWhenSameEditorRebindsWhileSessionIsIdle() {
        assertTrue(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = false,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = SessionState.Idle,
                inEditorPanel = true,
            ),
        )
    }

    @Test
    fun startsFreshWhenInputViewWasNotAlreadyVisible() {
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = false,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun startsFreshWhenPackageNameChanges() {
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = false,
                previous = webViewEditor,
                next = webViewEditor.copy(packageName = "org.thoughtcrime.securesms"),
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor.copy(packageName = "org.thoughtcrime.securesms"),
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun startsFreshWhenExplicitFieldIdOrFieldNameChanges() {
        val subjectField = webViewEditor.copy(fieldId = 101, fieldName = "subject")
        val bodyField = webViewEditor.copy(fieldId = 102, fieldName = "subject")
        val renamedField = webViewEditor.copy(fieldId = 101, fieldName = "body")

        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = subjectField,
                next = bodyField,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = subjectField,
                next = renamedField,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun startsFreshWhenPasswordOrNoHistoryFlagChanges() {
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor.copy(isPassword = true, isNoHistory = true),
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor.copy(isNoHistory = true),
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun startsFreshWhenSessionIsIdleFailedNullOrPermissionRevoked() {
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = SessionState.Idle,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = SessionState.Failed("offline", DEFAULT_MODEL),
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = null,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = webViewEditor,
                hasRecordAudioPermission = false,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }

    @Test
    fun requiresRestartingTrueWhenPackageNameIsNullOrBlank() {
        val anonymous = EditorIdentity(packageName = null, fieldId = 0, fieldName = null)
        val blankPackage = EditorIdentity(packageName = "   ", fieldId = 0, fieldName = null)
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = false,
                previous = anonymous,
                next = anonymous,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = false,
                previous = blankPackage,
                next = blankPackage,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertTrue(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = anonymous,
                next = anonymous,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = null,
                next = webViewEditor,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
        assertFalse(
            EditorSessionPolicy.shouldPreserveActiveSession(
                wasInputViewVisible = true,
                restarting = true,
                previous = webViewEditor,
                next = null,
                hasRecordAudioPermission = true,
                sessionState = listeningState,
                inEditorPanel = false,
            ),
        )
    }
}
