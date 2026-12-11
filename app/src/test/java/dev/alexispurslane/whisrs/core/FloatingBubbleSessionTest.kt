package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FloatingBubbleSessionTest {

    private fun speechChunk(amplitude: Short = 6000, samples: Int = 1600): ByteArray {
        val buf = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(samples) { buf.putShort(amplitude) }
        return buf.array()
    }

    private fun silenceChunk(samples: Int = 1600): ByteArray = ByteArray(samples * 2)

    @Test
    fun editorFocusSnapshotGuardsStaleInputPackageAndOwnIme() {
        // Active editable field + visible keyboard shows idle bubble.
        val focused = EditorFocusSnapshot(
            whisrsImeShowing = false,
            imeInputEditable = true,
            imeInputPackage = "org.thoughtcrime.securesms",
            activeWindowPackage = "org.thoughtcrime.securesms",
            focusedNodeEditable = true,
            softKeyboardVisible = true,
        )
        assertTrue(focused.hasFocusedEditableField)
        assertTrue(focused.shouldShowIdleBubble)

        // Switching to an app without an editable field invalidates stale IME package state.
        val switchedAway = EditorFocusSnapshot(
            whisrsImeShowing = false,
            imeInputEditable = true,
            imeInputPackage = "org.thoughtcrime.securesms",
            activeWindowPackage = "org.mozilla.firefox",
            focusedNodeEditable = false,
            softKeyboardVisible = false,
        )
        assertFalse(switchedAway.hasFocusedEditableField)
        assertFalse(switchedAway.shouldShowIdleBubble)

        // Closing the soft keyboard on the same screen hides idle bubble, while still permitting
        // direct insertion if the node actually remained focused.
        val keyboardHidden = focused.copy(softKeyboardVisible = false)
        assertTrue(keyboardHidden.hasFocusedEditableField)
        assertFalse(keyboardHidden.shouldShowIdleBubble)

        // Hardware keyboard keeps idle bubble visible when editable field is focused.
        val withHwKeyboard = keyboardHidden.copy(hardwareKeyboardAttached = true)
        assertTrue(withHwKeyboard.shouldShowIdleBubble)

        // Own voice IME strip suppresses the idle floating bubble to avoid duplicate controls.
        val ownImeOpen = focused.copy(whisrsImeShowing = true)
        assertFalse(ownImeOpen.shouldShowIdleBubble)
    }

    @Test
    fun idleBubbleAppearsOnlyOnFocusedFieldsAndStaysVisibleDuringCrossAppRecording() {
        val bubble = FloatingBubbleSession()
        assertEquals(BubbleOverlayState.Hidden, bubble.state)

        bubble.onIdleVisibilityChanged(true)
        assertEquals(BubbleOverlayState.Ready, bubble.state)

        bubble.onIdleVisibilityChanged(false)
        assertEquals(BubbleOverlayState.Hidden, bubble.state)

        bubble.onIdleVisibilityChanged(true)
        val startActions = bubble.onStartTapped(ServerSettings())
        assertTrue(bubble.state is BubbleOverlayState.Recording)
        assertTrue(startActions.contains(FloatingAction.StartMic))
        assertTrue(startActions.contains(FloatingAction.OpenSocket(DEFAULT_SERVER_URL)))

        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")

        // User closes keyboard, switches apps, and scrolls around: pill must remain visible.
        bubble.onIdleVisibilityChanged(false)
        assertTrue(bubble.state is BubbleOverlayState.Recording)

        // Clauses stream into memory, including a retroactive cross-clause edit.
        val clause1Actions = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Meet on Tuesday."}""",
        )
        assertEquals(emptyList<FloatingAction>(), clause1Actions)

        val clause2Actions = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Thursday at 3.","delete_suffix":"Tuesday.","replace_text":"Thursday at 3."}""",
        )
        assertEquals(emptyList<FloatingAction>(), clause2Actions)

        val recording = bubble.state as BubbleOverlayState.Recording
        assertEquals("Meet on Thursday at 3.", recording.previewText)
        assertEquals("Meet on Thursday at 3.".length, recording.bufferedCharCount)
        assertEquals(5, recording.wordCount)

        // User speaks a trailing phrase before tapping check in an app with no focused text field.
        val trailingSpeech = speechChunk()
        bubble.onAudioChunk(trailingSpeech, trailingSpeech.size, 100L)
        val confirmActions = bubble.onConfirmTapped()
        assertTrue(confirmActions.contains(FloatingAction.StopMic))
        assertTrue(confirmActions.contains(FloatingAction.SendText(RealtimeWire.encodeCommit())))
        assertTrue(confirmActions.contains(FloatingAction.ScheduleStopTimeout))
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Stopping)

        // Trailing clause completes and delivers the full buffered transcript.
        val finalActions = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-3","transcript":"See you then."}""",
        )
        assertEquals(BubbleOverlayState.Hidden, bubble.state)
        assertTrue(finalActions.contains(FloatingAction.CloseSocket))
        assertTrue(finalActions.contains(FloatingAction.CancelStopTimeout))
        assertTrue(
            finalActions.contains(
                FloatingAction.DeliverTranscript("Meet on Thursday at 3. See you then."),
            ),
        )

        // Host copies to clipboard because no text field was focused.
        val copyActions = bubble.onDeliveryFinished(DeliveryOutcome.CopiedToClipboard)
        assertEquals(
            BubbleOverlayState.Notice(message = "Copied to clipboard", isError = false),
            bubble.state,
        )
        assertEquals(listOf(FloatingAction.ScheduleNoticeClear), copyActions)

        bubble.onNoticeTimeout()
        assertEquals(BubbleOverlayState.Hidden, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun confirmsDirectlyIntoNewlyFocusedTextFieldWithoutShowingClipboardNotice() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")

        // Unfocus original field, switch apps, then focus a different text field before tapping check.
        bubble.onIdleVisibilityChanged(false)
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Draft reply."}""",
        )
        bubble.onIdleVisibilityChanged(true)

        // With no trailing speech after item-1, confirm finishes immediately without an extra round-trip.
        val confirmActions = bubble.onConfirmTapped()
        assertTrue(confirmActions.contains(FloatingAction.DeliverTranscript("Draft reply.")))
        assertEquals(BubbleOverlayState.Ready, bubble.state)

        val commitActions = bubble.onDeliveryFinished(DeliveryOutcome.CommittedToField)
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        assertEquals(listOf(FloatingAction.CancelNoticeClear), commitActions)
        bubble.checkInvariants()
    }

    @Test
    fun cancelDiscardsBufferedTranscriptAndStopsResources() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Discard me."}""",
        )
        bubble.onIdleVisibilityChanged(false)

        val cancelActions = bubble.onCancelTapped()
        assertTrue(cancelActions.contains(FloatingAction.StopMic))
        assertTrue(cancelActions.contains(FloatingAction.CloseSocket))
        assertTrue(cancelActions.contains(FloatingAction.CancelStopTimeout))
        assertTrue(cancelActions.contains(FloatingAction.RecordDiscardedHistory("Discard me.")))
        assertTrue(cancelActions.contains(FloatingAction.ScheduleNoticeClear))
        assertFalse(cancelActions.any { it is FloatingAction.DeliverTranscript })
        assertEquals(
            BubbleOverlayState.Notice(message = "Discarded", isError = false, undoText = "Discard me."),
            bubble.state,
        )

        bubble.onNoticeTimeout()
        assertEquals(BubbleOverlayState.Hidden, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun stopTimeoutAndFailureSalvageAlreadyBufferedClauses() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"First part."}""",
        )

        // Speak a trailing chunk so confirm enters Stopping, then time out and verify salvage.
        val trailingSpeech = speechChunk()
        bubble.onAudioChunk(trailingSpeech, trailingSpeech.size, 100L)
        bubble.onConfirmTapped()
        val timeoutActions = bubble.onStopTimeout()
        assertTrue(timeoutActions.contains(FloatingAction.CloseSocket))
        assertTrue(timeoutActions.contains(FloatingAction.DeliverTranscript("First part.")))
        assertEquals(BubbleOverlayState.Ready, bubble.state)

        // Network failure mid-dictation first attempts a 1-shot transparent reconnect (keeping mic
        // running), then transitions to Failed if the reconnect also drops so the user can salvage.
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Saved before drop."}""",
        )
        val reconnectActions = bubble.onTransportFailure("VPN reset")
        assertEquals(
            listOf(FloatingAction.CloseSocket, FloatingAction.OpenSocket(DEFAULT_SERVER_URL)),
            reconnectActions,
        )
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Connecting)

        val failActions = bubble.onTransportFailure("VPN reset")
        assertTrue(failActions.contains(FloatingAction.StopMic))
        assertTrue(failActions.contains(FloatingAction.CloseSocket))
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Failed)

        val salvageActions = bubble.onConfirmTapped()
        assertTrue(
            salvageActions.contains(
                FloatingAction.DeliverTranscript("Saved before drop.", wasSalvagedFromFailure = true),
            ),
        )
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun invalidSettingsShowsErrorNoticeWithoutStartingMic() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)

        val actions = bubble.onStartTapped(ServerSettings(url = "http://invalid"))
        assertFalse(actions.contains(FloatingAction.StartMic))
        assertTrue(actions.contains(FloatingAction.ScheduleNoticeClear))
        val notice = bubble.state as BubbleOverlayState.Notice
        assertTrue(notice.isError)

        bubble.onCancelTapped()
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun invalidSettingsOnFailedRetryPreservesBufferedTranscriptForSalvage() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Keep this text."}""",
        )
        bubble.onTransportFailure("VPN dropped")
        bubble.onTransportFailure("VPN dropped")
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Failed)

        val retryActions = bubble.onStartTapped(ServerSettings(url = "http://invalid"))
        assertEquals(emptyList<FloatingAction>(), retryActions)
        val recording = bubble.state as BubbleOverlayState.Recording
        assertTrue(recording.session is SessionState.Failed)
        assertEquals("Keep this text.", recording.previewText)

        val salvageActions = bubble.onConfirmTapped()
        assertTrue(
            salvageActions.contains(
                FloatingAction.DeliverTranscript("Keep this text.", wasSalvagedFromFailure = true),
            ),
        )
        bubble.checkInvariants()
    }

    @Test
    fun floatingBubbleAppliesBidirectionalSeamOnSameFieldAndFallsBackCleanlyOnFieldSwitch() {
        val initialCtx = CursorContext(before = "I went to the store.", after = "The cat sat.")
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings(), cursorContext = initialCtx)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated","session":{"cursor_context_aware":true}}""")

        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"yesterday","delete_suffix":"store.","delete_prefix":"The","replace_text":"store yesterday, the"}""",
        )
        val confirmActions = bubble.onConfirmTapped()

        val delivery = confirmActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals("store yesterday, the", delivery.text)
        assertEquals("yesterday", delivery.fallbackText)
        assertEquals("store.", delivery.deleteBeforeText)
        assertEquals("The", delivery.deleteAfterText)
        assertTrue(delivery.serverCursorContextAware)

        // Delivering back into the same unchanged text field applies the bidirectional seam edit.
        val sameFieldPlan = planFieldInsertion(delivery, initialCtx)
        assertEquals("store.".length, sameFieldPlan.deleteBeforeCount)
        assertEquals("The".length, sameFieldPlan.deleteAfterCount)
        assertEquals("store yesterday, the", sameFieldPlan.commitText)

        // Switching to a different empty text field mid-recording drops field-A seam edits and
        // cleanly inserts only the dictated fallback transcript.
        val switchedFieldPlan = planFieldInsertion(delivery, CursorContext.EMPTY)
        assertEquals(0, switchedFieldPlan.deleteBeforeCount)
        assertEquals(0, switchedFieldPlan.deleteAfterCount)
        assertEquals("yesterday", switchedFieldPlan.commitText)

        // Switching to a different mid-sentence field applies Layer 1 splicing cleanly.
        val switchedMidPlan = planFieldInsertion(
            FloatingAction.DeliverTranscript(
                text = "Really big.",
                fallbackText = "Really big.",
                initialContext = CursorContext.EMPTY,
                serverCursorContextAware = true,
            ),
            CursorContext(before = "I saw a ", after = "dog."),
        )
        assertEquals("really big ", switchedMidPlan.commitText)

        bubble.checkInvariants()
    }

    @Test
    fun showErrorNoticeAndTeardownCleanUpActiveRecording() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")

        val errActions = bubble.showErrorNotice("Grant microphone access")
        assertTrue(errActions.contains(FloatingAction.StopMic))
        assertTrue(errActions.contains(FloatingAction.CloseSocket))
        assertTrue(errActions.contains(FloatingAction.ScheduleNoticeClear))
        assertEquals(BubbleOverlayState.Notice("Grant microphone access", isError = true), bubble.state)
        bubble.checkInvariants()

        bubble.onStartTapped(ServerSettings())
        val teardownActions = bubble.onTeardown()
        assertTrue(teardownActions.contains(FloatingAction.StopMic))
        assertTrue(teardownActions.contains(FloatingAction.CloseSocket))
        assertTrue(teardownActions.contains(FloatingAction.CancelStopTimeout))
        assertTrue(teardownActions.contains(FloatingAction.CancelNoticeClear))
        assertEquals(BubbleOverlayState.Hidden, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun emptyTranscriptDoesNotTriggerDelivery() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onConfirmTapped()

        val finalActions = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"   "}""",
        )
        assertFalse(finalActions.any { it is FloatingAction.DeliverTranscript })
        assertTrue(finalActions.contains(FloatingAction.ScheduleNoticeClear))
        assertEquals(BubbleOverlayState.Notice(message = "Nothing heard", isError = false), bubble.state)

        bubble.onNoticeTimeout()
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun retryAfterFailureReconnectsAndAppendsWithoutWipingBufferedText() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"First paragraph."}""",
        )
        bubble.onTransportFailure("VPN drop")
        bubble.onTransportFailure("VPN drop")
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Failed)

        val retryActions = bubble.onStartTapped(ServerSettings())
        assertTrue(retryActions.contains(FloatingAction.StartMic))
        assertTrue(retryActions.contains(FloatingAction.OpenSocket(DEFAULT_SERVER_URL)))
        assertEquals("First paragraph.", (bubble.state as BubbleOverlayState.Recording).previewText)

        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Second paragraph."}""",
        )

        val confirmActions = bubble.onConfirmTapped()
        val delivered = confirmActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals("First paragraph. Second paragraph.", delivered.text)
        assertFalse(delivered.wasSalvagedFromFailure)
        bubble.checkInvariants()
    }

    @Test
    fun longDictationRequiresTwoTapCancelAndNoticeSupportsUndo() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        val sixteenWords = "One two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen sixteen."
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"$sixteenWords"}""",
        )

        // First tap enters pending-confirm state without stopping capture.
        val firstTap = bubble.onCancelTapped()
        assertEquals(emptyList<FloatingAction>(), firstTap)
        val pending = bubble.state as BubbleOverlayState.Recording
        assertTrue(pending.cancelConfirmPending)
        assertEquals(16, pending.wordCount)

        // Second tap discards and exposes an Undo notice.
        val secondTap = bubble.onCancelTapped()
        assertTrue(secondTap.contains(FloatingAction.RecordDiscardedHistory(sixteenWords)))
        val notice = bubble.state as BubbleOverlayState.Notice
        assertEquals("Discarded", notice.message)
        assertEquals(sixteenWords, notice.undoText)

        // Tapping Undo delivers the discarded text instead of losing it.
        val undoActions = bubble.onUndoNoticeTapped()
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        assertTrue(undoActions.contains(FloatingAction.CancelNoticeClear))
        val restored = undoActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals(sixteenWords, restored.text)
        bubble.checkInvariants()
    }

    @Test
    fun suppressesIdleBubbleOnPasswordOwnSettingsAndSnoozeAndIgnoresImeAutoStop() {
        val base = EditorFocusSnapshot(
            imeInputEditable = true,
            imeInputPackage = "org.thoughtcrime.securesms",
            activeWindowPackage = "org.thoughtcrime.securesms",
            focusedNodeEditable = true,
            softKeyboardVisible = true,
        )
        assertTrue(base.shouldShowIdleBubble)
        assertFalse(base.copy(isPasswordField = true).shouldShowIdleBubble)
        assertFalse(base.copy(isOwnSettingsField = true).shouldShowIdleBubble)
        assertFalse(base.copy(isSnoozed = true).shouldShowIdleBubble)

        // Bubble ignores IME autoStopSilenceMs so pausing during cross-app switches stays open.
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings(autoStopSilenceMs = 1000L), pushToTalk = true)
        assertTrue((bubble.state as BubbleOverlayState.Recording).isPushToTalk)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")

        val spoken = speechChunk()
        val silent = silenceChunk()
        bubble.onAudioChunk(spoken, spoken.size, 100L)
        repeat(20) {
            bubble.onAudioChunk(silent, silent.size, 100L)
        }
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Listening)
        bubble.checkInvariants()
    }

    @Test
    fun pushToTalkStaysInHoldingUiWhileStoppingAndSupportsSlideLockAndGestureClassification() {
        // Right-docked slide gestures: up -> Lock, left (inward) -> Cancel, near start -> Send.
        assertEquals(
            PushToTalkGesture.Send,
            resolvePushToTalkGesture(dxPx = -20f, dyPx = -20f, dockedEdge = DockedEdge.RIGHT, lockThresholdPx = 100f, cancelThresholdPx = 120f),
        )
        assertEquals(
            PushToTalkGesture.Lock,
            resolvePushToTalkGesture(dxPx = -30f, dyPx = -110f, dockedEdge = DockedEdge.RIGHT, lockThresholdPx = 100f, cancelThresholdPx = 120f),
        )
        assertEquals(
            PushToTalkGesture.Cancel,
            resolvePushToTalkGesture(dxPx = -140f, dyPx = -40f, dockedEdge = DockedEdge.RIGHT, lockThresholdPx = 100f, cancelThresholdPx = 120f),
        )
        // Left-docked mirrors Cancel to slide right (positive dx).
        assertEquals(
            PushToTalkGesture.Cancel,
            resolvePushToTalkGesture(dxPx = 140f, dyPx = 10f, dockedEdge = DockedEdge.LEFT, lockThresholdPx = 100f, cancelThresholdPx = 120f),
        )
        assertEquals(
            PushToTalkGesture.Send,
            resolvePushToTalkGesture(dxPx = Float.NaN, dyPx = -200f, dockedEdge = DockedEdge.RIGHT, lockThresholdPx = 100f, cancelThresholdPx = 120f),
        )

        // Releasing push-to-talk with unfinalized speech preserves isPushToTalk through Stopping.
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings(), pushToTalk = true)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        val spoken = speechChunk()
        bubble.onAudioChunk(spoken, spoken.size, 100L)

        bubble.onConfirmTapped()
        val stopping = bubble.state as BubbleOverlayState.Recording
        assertTrue(stopping.session is SessionState.Stopping)
        assertTrue("Push-to-talk UI must remain active while Stopping", stopping.isPushToTalk)

        val finalActions = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Quick note."}""",
        )
        assertTrue(finalActions.contains(FloatingAction.DeliverTranscript("Quick note.")))
        assertEquals(BubbleOverlayState.Ready, bubble.state)

        // Sliding up to lock transitions cleanly into hands-free recording without dropping text.
        bubble.onStartTapped(ServerSettings(), pushToTalk = true)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Keep going."}""",
        )
        assertTrue((bubble.state as BubbleOverlayState.Recording).isPushToTalk)

        assertEquals(emptyList<FloatingAction>(), bubble.onLockPushToTalk())
        val locked = bubble.state as BubbleOverlayState.Recording
        assertFalse(locked.isPushToTalk)
        assertEquals("Keep going.", locked.previewText)
        assertTrue(locked.session is SessionState.Listening)
        bubble.checkInvariants()
    }

    @Test
    fun handsFreePauseAndResumePreserveBufferedTranscriptAndSupportConfirmWhilePaused() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings())
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Part one."}""",
        )

        // With no trailing speech, pause immediately stops mic & socket while preserving buffer.
        val pauseActions = bubble.onPauseTapped()
        assertTrue(pauseActions.contains(FloatingAction.StopMic))
        assertTrue(pauseActions.contains(FloatingAction.CloseSocket))
        assertFalse(pauseActions.any { it is FloatingAction.DeliverTranscript })
        val paused = bubble.state as BubbleOverlayState.Recording
        assertTrue(paused.session is SessionState.Paused)
        assertEquals("Part one.", paused.previewText)

        // Resuming reconnects mic & socket and appends subsequent clauses cleanly.
        val resumeActions = bubble.onResumeTapped()
        assertTrue(resumeActions.contains(FloatingAction.StartMic))
        assertTrue(resumeActions.contains(FloatingAction.OpenSocket(DEFAULT_SERVER_URL)))
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Connecting)

        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        val spoken = speechChunk()
        bubble.onAudioChunk(spoken, spoken.size, 100L)

        // Pausing with trailing speech flushes the trailing clause and lands in Paused.
        val flushPauseActions = bubble.onPauseTapped()
        assertTrue(flushPauseActions.contains(FloatingAction.StopMic))
        assertTrue(flushPauseActions.contains(FloatingAction.SendText(RealtimeWire.encodeCommit())))
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Stopping)

        val landedPaused = bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Part two."}""",
        )
        assertTrue(landedPaused.contains(FloatingAction.CloseSocket))
        assertFalse(landedPaused.any { it is FloatingAction.DeliverTranscript })
        val pausedAfterFlush = bubble.state as BubbleOverlayState.Recording
        assertTrue(pausedAfterFlush.session is SessionState.Paused)
        assertEquals("Part one. Part two.", pausedAfterFlush.previewText)

        // Confirming while paused delivers the entire buffered transcript immediately.
        val confirmActions = bubble.onConfirmTapped()
        val delivered = confirmActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals("Part one. Part two.", delivered.text)
        assertEquals(BubbleOverlayState.Ready, bubble.state)
        bubble.checkInvariants()
    }

    @Test
    fun seededChaoticSoakMaintainsAllInvariantsOverTenThousandTransitions() {
        val seed = 20261208L
        val rng = java.util.Random(seed)
        val bubble = FloatingBubbleSession(maxBufferedChunks = 5, maxTranscriptChars = 128)
        val settings = ServerSettings(autoStopSilenceMs = 2000L)
        val speech = speechChunk(amplitude = 5000, samples = 160)
        val silence = silenceChunk(samples = 160)
        var itemCounter = 1

        try {
            for (step in 0 until 10_000) {
                val actions = when (rng.nextInt(16)) {
                    0 -> bubble.onIdleVisibilityChanged(rng.nextBoolean())
                    1 -> bubble.onStartTapped(settings)
                    2 -> bubble.onSocketOpened()
                    3 -> bubble.onAudioChunk(speech, speech.size, 100L)
                    4 -> bubble.onAudioChunk(silence, silence.size, 100L)
                    5 -> bubble.onServerMessage("""{"type":"session.updated"}""")
                    6 -> bubble.onServerMessage(
                        """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-$itemCounter","delta":"word"}""",
                    )
                    7 -> {
                        val id = "item-${itemCounter++}"
                        bubble.onServerMessage(
                            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"$id","transcript":"word done."}""",
                        )
                    }
                    8 -> {
                        val id = "item-${itemCounter++}"
                        bubble.onServerMessage(
                            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"$id","delta":"next","delete_suffix":"done.","replace_text":"done, next"}""",
                        )
                    }
                    9 -> bubble.onTransportFailure("network drop")
                    10 -> bubble.onConfirmTapped()
                    11 -> bubble.onCancelTapped()
                    12 -> bubble.onStopTimeout()
                    13 -> bubble.onPauseTapped()
                    14 -> bubble.onResumeTapped()
                    else -> bubble.onNoticeTimeout()
                }
                for (action in actions) {
                    if (action is FloatingAction.DeliverTranscript) {
                        assertTrue("Delivered transcript must never be blank", action.text.isNotBlank())
                        val outcome = when (rng.nextInt(3)) {
                            0 -> DeliveryOutcome.CommittedToField
                            1 -> DeliveryOutcome.CopiedToClipboard
                            else -> DeliveryOutcome.Failed("clipboard unavailable")
                        }
                        bubble.onDeliveryFinished(outcome)
                    }
                }
                bubble.checkInvariants()
            }
        } catch (t: Throwable) {
            throw AssertionError("Chaotic floating bubble soak failed with seed=$seed", t)
        }
    }

    @Test
    fun seamSpanningRetroactiveEditKeepsFallbackBufferUncorruptedAndPreservesRetrySeam() {
        val bubble = FloatingBubbleSession()
        val settings = ServerSettings()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(settings, CursorContext(before = "Hello.", after = ""))
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated","cursor_context_aware":true}""")

        // Retroactive edit spans the initial field seam ("Hello." -> "Hello, world.")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":"world.","delete_suffix":"Hello.","replace_text":"Hello, world."}""",
        )
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i1","transcript":"world."}""",
        )

        // Simulate transport drop and reconnect failure — seam consumption & cursorContextAware must survive retry.
        bubble.onTransportFailure("network drop")
        bubble.onTransportFailure("network drop")
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Failed)
        bubble.onStartTapped(settings)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated","cursor_context_aware":true}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i2","delta":" More."}""",
        )
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i2","transcript":"More."}""",
        )

        val confirmActions = bubble.onConfirmTapped()
        val delivery = confirmActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals("Hello.", delivery.deleteBeforeText)
        assertEquals("Hello, world. More.", delivery.text)
        assertEquals("world. More.", delivery.fallbackText)

        // Verify matchesInitialSlot rejects mismatched non-empty side when other side is empty.
        val mismatchPlan = planFieldInsertion(delivery, CursorContext(before = "Different.", after = ""))
        assertEquals(0, mismatchPlan.deleteBeforeCount)
        assertEquals(" world. More.", mismatchPlan.commitText)

        val matchPlan = planFieldInsertion(delivery, CursorContext(before = "Hello.", after = ""))
        assertEquals(6, matchPlan.deleteBeforeCount)
        assertEquals("Hello, world. More.", matchPlan.commitText)
        bubble.checkInvariants()
    }

    @Test
    fun midSessionTransportDropReconnectsTransparentlyWithoutDroppingSpeechOrPushToTalk() {
        val bubble = FloatingBubbleSession()
        bubble.onIdleVisibilityChanged(true)
        bubble.onStartTapped(ServerSettings(), pushToTalk = true)
        bubble.onSocketOpened()
        bubble.onServerMessage("""{"type":"session.updated"}""")
        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Before blip."}""",
        )

        val dropActions = bubble.onTransportFailure("Could not reach server: Socket closed")
        assertEquals(
            listOf(FloatingAction.CloseSocket, FloatingAction.OpenSocket(DEFAULT_SERVER_URL)),
            dropActions,
        )
        val reconnecting = bubble.state as BubbleOverlayState.Recording
        assertTrue(reconnecting.session is SessionState.Connecting)
        assertTrue("Push-to-talk hold must survive transparent reconnect", reconnecting.isPushToTalk)
        assertEquals("Before blip.", reconnecting.previewText)

        // Speech captured during reconnect buffers and flushes once the server re-acks.
        val spoken = speechChunk(amplitude = 6000, samples = 320)
        assertEquals(emptyList<FloatingAction>(), bubble.onAudioChunk(spoken, spoken.size, 20L))

        val openActions = bubble.onSocketOpened()
        assertEquals(
            listOf(
                FloatingAction.SendText(
                    RealtimeWire.encodeSessionUpdate(
                        DEFAULT_MODEL,
                        CursorContext(before = "Before blip.", after = ""),
                    ),
                ),
            ),
            openActions,
        )
        val flushActions = bubble.onServerMessage("""{"type":"session.updated"}""")
        assertEquals(listOf(FloatingAction.SendText(RealtimeWire.encodeAudioAppend(spoken))), flushActions)
        assertTrue((bubble.state as BubbleOverlayState.Recording).session is SessionState.Listening)

        bubble.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"After blip."}""",
        )
        val confirmActions = bubble.onConfirmTapped()
        val delivered = confirmActions.filterIsInstance<FloatingAction.DeliverTranscript>().single()
        assertEquals("Before blip. After blip.", delivered.text)
        assertFalse(delivered.wasSalvagedFromFailure)
        bubble.checkInvariants()
    }

    @Test
    fun planAccessibilityNodeSeamEditComputesExactSelectionAndSplicedBounds() {
        val existing = "I went to the store. The cat sat."
        // Cursor right after "store. " (index 21)
        val plan = PlannedFieldInsertion(
            deleteBeforeCount = 7, // "store. "
            deleteAfterCount = 3,  // "The"
            commitText = "store yesterday, the",
        )
        val seam = planAccessibilityNodeSeamEdit(existing, 21, 21, plan)
        assertEquals(
            AccessibilitySeamEdit(
                cutStart = 14,
                cutEnd = 24,
                splicedText = "I went to the store yesterday, the cat sat.",
                newCaret = 34,
                pasteText = "store yesterday, the",
            ),
            seam,
        )

        // Handles reversed selection bounds and clamps safely to text boundaries.
        val clamped = planAccessibilityNodeSeamEdit(
            existingText = "Hi.",
            rawSelectionStart = 3,
            rawSelectionEnd = 2,
            plan = PlannedFieldInsertion(deleteBeforeCount = 10, deleteAfterCount = 10, commitText = "Hello"),
        )
        assertEquals(
            AccessibilitySeamEdit(
                cutStart = 0,
                cutEnd = 3,
                splicedText = "Hello",
                newCaret = 5,
                pasteText = "Hello",
            ),
            clamped,
        )

        // Returns null when selection is unavailable or out of bounds or plan has no seam deletion.
        assertEquals(null, planAccessibilityNodeSeamEdit(existing, -1, -1, plan))
        assertEquals(null, planAccessibilityNodeSeamEdit(existing, 0, existing.length + 1, plan))
        assertEquals(
            null,
            planAccessibilityNodeSeamEdit(
                existing,
                5,
                5,
                PlannedFieldInsertion(deleteBeforeCount = 0, deleteAfterCount = 0, commitText = "plain"),
            ),
        )
    }
}
