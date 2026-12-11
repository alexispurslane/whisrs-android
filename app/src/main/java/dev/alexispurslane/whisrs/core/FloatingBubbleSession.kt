package dev.alexispurslane.whisrs.core

/**
 * Snapshot of Android editor and keyboard signals used to decide idle bubble visibility
 * and whether a completed transcript should commit into a focused field or copy to clipboard.
 */
data class EditorFocusSnapshot(
    val whisrsImeShowing: Boolean = false,
    val imeInputEditable: Boolean = false,
    val imeInputPackage: String? = null,
    val activeWindowPackage: String? = null,
    val focusedNodeEditable: Boolean = false,
    val softKeyboardVisible: Boolean = false,
    val hardwareKeyboardAttached: Boolean = false,
    val isPasswordField: Boolean = false,
    val isOwnSettingsField: Boolean = false,
    val isSnoozed: Boolean = false,
) {
    /**
     * Returns `true` when an editable text field in the active window currently accepts input.
     *
     * Guards against stale `InputMethod` callbacks from a previously active app by requiring
     * either an editable focused accessibility node or a package match against the active window.
     */
    val hasFocusedEditableField: Boolean
        get() {
            if (focusedNodeEditable) return true
            if (!imeInputEditable) return false
            val activePkg = activeWindowPackage?.takeIf { it.isNotBlank() }
            val imePkg = imeInputPackage?.takeIf { it.isNotBlank() }
            return activePkg == null || imePkg == null || activePkg == imePkg
        }

    /**
     * Returns `true` when the idle floating bubble should be displayed.
     *
     * Stays hidden when Whisrs's own voice IME strip is open, when snoozed, when a password or
     * Whisrs server-settings field is focused, or when no keyboard input context is active.
     */
    val shouldShowIdleBubble: Boolean
        get() = !whisrsImeShowing &&
            !isSnoozed &&
            !isPasswordField &&
            !isOwnSettingsField &&
            hasFocusedEditableField &&
            (softKeyboardVisible || hardwareKeyboardAttached)
}

/** Action chosen by the user's thumb displacement while holding push-to-talk. */
enum class PushToTalkGesture {
    /** Lift near the start point to finalize and insert/copy the transcript. */
    Send,

    /** Slide upward and lift to lock into hands-free recording mode. */
    Lock,

    /** Slide inward away from the docked edge and lift to discard cleanly. */
    Cancel,
}

/**
 * Classifies raw screen-coordinate displacement `(dxPx, dyPx)` from the hold origin into a
 * [PushToTalkGesture] mirrored by [dockedEdge].
 */
fun resolvePushToTalkGesture(
    dxPx: Float,
    dyPx: Float,
    dockedEdge: DockedEdge,
    lockThresholdPx: Float,
    cancelThresholdPx: Float,
): PushToTalkGesture {
    if (!dxPx.isFinite() || !dyPx.isFinite()) return PushToTalkGesture.Send
    val inwardDx = if (dockedEdge == DockedEdge.RIGHT) -dxPx else dxPx
    val upwardDy = -dyPx
    return when {
        upwardDy >= lockThresholdPx && upwardDy >= inwardDx -> PushToTalkGesture.Lock
        inwardDx >= cancelThresholdPx && inwardDx > upwardDy -> PushToTalkGesture.Cancel
        else -> PushToTalkGesture.Send
    }
}

/** Visual and operational state rendered by the floating overlay window. */
sealed interface BubbleOverlayState {
    /** Overlay is hidden because no editable text field is active and no session is running. */
    data object Hidden : BubbleOverlayState

    /** Compact floating bubble shown while an editable text field is focused. */
    data object Ready : BubbleOverlayState

    /** Expanded floating pill actively connecting, recording, finalizing, or holding an error. */
    data class Recording(
        val session: SessionState,
        val bufferedCharCount: Int,
        val previewText: String,
        val wordCount: Int = 0,
        val isPushToTalk: Boolean = false,
        val cancelConfirmPending: Boolean = false,
    ) : BubbleOverlayState

    /**
     * Transient confirmation, undo, or error banner shown after clipboard copy, cancel, or errors.
     *
     * When [undoText] is non-empty, tapping the Undo action delivers/copies [undoText].
     */
    data class Notice(
        val message: String,
        val isError: Boolean,
        val undoText: String = "",
    ) : BubbleOverlayState
}

/** Result reported by the Android host after executing [FloatingAction.DeliverTranscript]. */
sealed interface DeliveryOutcome {
    /** Transcript was inserted directly into the currently focused editable field. */
    data object CommittedToField : DeliveryOutcome

    /** No editable field was focused, so the transcript was copied to the system clipboard. */
    data object CopiedToClipboard : DeliveryOutcome

    /** Delivery failed due to an unexpected OS or clipboard error. */
    data class Failed(val message: String) : DeliveryOutcome
}

/** Side effects executed by the Android AccessibilityService host. */
sealed interface FloatingAction {
    data class OpenSocket(val url: String) : FloatingAction
    data class SendText(val json: String) : FloatingAction
    data object CloseSocket : FloatingAction
    data object StartMic : FloatingAction
    data object StopMic : FloatingAction

    /**
     * Insert finalized non-empty transcript into the currently focused field or copy to clipboard.
     */
    data class DeliverTranscript(
        val text: String,
        val fallbackText: String = text,
        val deleteBeforeText: String = "",
        val deleteAfterText: String = "",
        val initialContext: CursorContext = CursorContext.EMPTY,
        val serverCursorContextAware: Boolean = false,
        val wasSalvagedFromFailure: Boolean = false,
    ) : FloatingAction

    /** Record a discarded transcript in on-device history for zero-loss safety. */
    data class RecordDiscardedHistory(val text: String) : FloatingAction

    /** Schedule the stop-grace timeout while waiting for the final trailing clause. */
    data object ScheduleStopTimeout : FloatingAction

    /** Cancel any pending stop-grace timeout. */
    data object CancelStopTimeout : FloatingAction

    /** Schedule automatic dismissal of a transient [BubbleOverlayState.Notice]. */
    data object ScheduleNoticeClear : FloatingAction

    /** Cancel any pending transient notice timeout. */
    data object CancelNoticeClear : FloatingAction
}

/** Planned atomic editor edit produced by [planFieldInsertion] for a focused destination field. */
data class PlannedFieldInsertion(
    val deleteBeforeCount: Int,
    val deleteAfterCount: Int,
    val commitText: String,
) {
    val isNoOp: Boolean
        get() = deleteBeforeCount == 0 && deleteAfterCount == 0 && commitText.isEmpty()
}

/** Exact splice and selection bounds for applying a seam edit through an AccessibilityNodeInfo. */
data class AccessibilitySeamEdit(
    val cutStart: Int,
    val cutEnd: Int,
    val splicedText: String,
    val newCaret: Int,
    val pasteText: String,
)

/**
 * Computes exact selection bounds and spliced text for applying a retroactive [PlannedFieldInsertion]
 * on an accessibility node whose current text is [existingText] with selection
 * `[rawSelectionStart, rawSelectionEnd]`.
 *
 * Returns `null` when [plan] has no seam deletion or the node's selection bounds are unavailable.
 */
fun planAccessibilityNodeSeamEdit(
    existingText: String,
    rawSelectionStart: Int,
    rawSelectionEnd: Int,
    plan: PlannedFieldInsertion,
): AccessibilitySeamEdit? {
    if (plan.deleteBeforeCount <= 0 && plan.deleteAfterCount <= 0) return null
    if (rawSelectionStart !in 0..existingText.length || rawSelectionEnd !in 0..existingText.length) {
        return null
    }
    val selStart = minOf(rawSelectionStart, rawSelectionEnd)
    val selEnd = maxOf(rawSelectionStart, rawSelectionEnd)
    val cutStart = (selStart - plan.deleteBeforeCount).coerceAtLeast(0)
    val cutEnd = (selEnd + plan.deleteAfterCount).coerceAtMost(existingText.length)
    val spliced = existingText.substring(0, cutStart) + plan.commitText + existingText.substring(cutEnd)
    val newCaret = (cutStart + plan.commitText.length).coerceIn(0, spliced.length)
    return AccessibilitySeamEdit(
        cutStart = cutStart,
        cutEnd = cutEnd,
        splicedText = spliced,
        newCaret = newCaret,
        pasteText = plan.commitText,
    )
}

/**
 * Reconciles a buffered [FloatingAction.DeliverTranscript] against the live destination
 * [liveContext] right at confirm time.
 */
fun planFieldInsertion(
    delivery: FloatingAction.DeliverTranscript,
    liveContext: CursorContext,
): PlannedFieldInsertion {
    val hasSeamEdit = delivery.deleteBeforeText.isNotEmpty() || delivery.deleteAfterText.isNotEmpty()
    val sameSlot = matchesInitialSlot(liveContext, delivery.initialContext)
    val seamMatches =
        (delivery.deleteBeforeText.isEmpty() || liveContext.before.endsWith(delivery.deleteBeforeText)) &&
            (delivery.deleteAfterText.isEmpty() || liveContext.after.startsWith(delivery.deleteAfterText))

    if (hasSeamEdit && sameSlot && seamMatches) {
        return PlannedFieldInsertion(
            deleteBeforeCount = delivery.deleteBeforeText.length,
            deleteAfterCount = delivery.deleteAfterText.length,
            commitText = delivery.text,
        )
    }

    val rawText = if (hasSeamEdit) delivery.fallbackText else delivery.text
    val formatted = TextCommitFormatter.formatClauseForCommit(
        textBeforeCursor = liveContext.before,
        clauseText = rawText,
        textAfterCursor = liveContext.after,
        trustServerCasing = sameSlot && delivery.serverCursorContextAware,
    )
    return PlannedFieldInsertion(
        deleteBeforeCount = 0,
        deleteAfterCount = 0,
        commitText = formatted,
    )
}

private fun matchesInitialSlot(liveContext: CursorContext, initialContext: CursorContext): Boolean {
    if (initialContext.isEmpty) {
        return liveContext.isEmpty
    }
    val beforeAnchor = initialContext.before.takeLast(64)
    val afterAnchor = initialContext.after.take(64)
    val beforeOk = if (beforeAnchor.isEmpty()) {
        liveContext.before.isEmpty()
    } else {
        liveContext.before.endsWith(beforeAnchor)
    }
    val afterOk = if (afterAnchor.isEmpty()) {
        liveContext.after.isEmpty()
    } else {
        liveContext.after.startsWith(afterAnchor)
    }
    return beforeOk && afterOk
}

/** Counts whitespace-delimited words without allocating regex objects or substring lists. */
fun countWords(text: String): Int {
    var words = 0
    var inWord = false
    for (ch in text) {
        if (ch.isWhitespace()) {
            inWord = false
        } else if (!inWord) {
            inWord = true
            words++
        }
    }
    return words
}

/**
 * Pure state machine owning the floating dictation bubble lifecycle, cross-app in-memory
 * buffering, cursor-seam tracking, hold-to-talk, reconnect-and-append retry, undoable cancel,
 * and confirm-vs-cancel transcript delivery.
 */
class FloatingBubbleSession(
    private val maxBufferedChunks: Int = DEFAULT_MAX_BUFFERED_CHUNKS,
    private val maxTranscriptChars: Int = TranscriptBuffer.MAX_TRANSCRIPT_CHARS,
) {
    init {
        require(maxBufferedChunks > 0) { "maxBufferedChunks must be positive" }
        require(maxTranscriptChars > 0) { "maxTranscriptChars must be positive" }
    }

    private enum class FinishDisposition {
        Deliver,
        Discard,
    }

    var state: BubbleOverlayState = BubbleOverlayState.Hidden
        private set

    /** Latest perceptual audio meter level in `0f..1f` from the active [DictationSession]. */
    val audioLevel: Float
        get() = activeSession?.audioLevel ?: 0f

    private var idleBubbleVisible: Boolean = false
    private var activeSession: DictationSession? = null
    private val buffer = TranscriptBuffer(maxTranscriptChars)
    private val fallbackBuffer = TranscriptBuffer(maxTranscriptChars)
    private var fallbackSyncedWithBuffer: Boolean = true
    private var initialContext: CursorContext = CursorContext.EMPTY
    private var remainingInitialBefore: String = ""
    private var remainingInitialAfter: String = ""
    private var consumedInitialBeforeCount: Int = 0
    private var consumedInitialAfterCount: Int = 0
    private var everServerCursorContextAware: Boolean = false
    private var finishDisposition = FinishDisposition.Deliver
    private var isPushToTalk = false
    private var cancelConfirmPending = false
    private var salvagedOnConfirm = false

    /**
     * Updates whether the idle floating bubble should be shown when not recording.
     *
     * Never hides an active [BubbleOverlayState.Recording] pill so dictation continues smoothly
     * across app switches, keyboard dismissal, and scrolling.
     */
    fun onIdleVisibilityChanged(shouldShowIdle: Boolean): List<FloatingAction> {
        idleBubbleVisible = shouldShowIdle
        when (state) {
            is BubbleOverlayState.Hidden -> {
                if (idleBubbleVisible) {
                    state = BubbleOverlayState.Ready
                }
            }
            is BubbleOverlayState.Ready -> {
                if (!idleBubbleVisible) {
                    state = BubbleOverlayState.Hidden
                }
            }
            is BubbleOverlayState.Recording,
            is BubbleOverlayState.Notice,
            -> Unit
        }
        return emptyList()
    }

    /**
     * Starts a buffered dictation session or reconnects-and-appends after a failed recording
     * without ever wiping already-transcribed text.
     */
    fun onStartTapped(
        settings: ServerSettings,
        cursorContext: CursorContext = CursorContext.EMPTY,
        pushToTalk: Boolean = false,
    ): List<FloatingAction> {
        val current = state
        if (current is BubbleOverlayState.Recording && current.session !is SessionState.Failed) {
            return emptyList()
        }

        val hasPendingEdits = !buffer.isEmpty() || consumedInitialBeforeCount > 0 || consumedInitialAfterCount > 0
        val preservingBufferOnRetry =
            current is BubbleOverlayState.Recording &&
                current.session is SessionState.Failed &&
                hasPendingEdits

        when (val checked = validateSettings(settings)) {
            is ValidationResult.Invalid -> {
                if (preservingBufferOnRetry) {
                    return emptyList()
                }
                val actions = mutableListOf<FloatingAction>(FloatingAction.CancelStopTimeout)
                if (current is BubbleOverlayState.Notice) {
                    actions.add(FloatingAction.CancelNoticeClear)
                }
                clearBuffersAndSeam()
                activeSession = null
                state = BubbleOverlayState.Notice(
                    message = checked.message.ifBlank { "Invalid server settings." },
                    isError = true,
                )
                actions.add(FloatingAction.ScheduleNoticeClear)
                return actions
            }
            is ValidationResult.Valid -> {
                val actions = mutableListOf<FloatingAction>()
                if (current is BubbleOverlayState.Notice) {
                    actions.add(FloatingAction.CancelNoticeClear)
                }
                actions.add(FloatingAction.CancelStopTimeout)

                // Decouple floating bubble from IME auto-stop so pausing during cross-app switches
                // never prematurely dumps a half-finished transcript.
                val bubbleSettings = checked.normalized.copy(autoStopSilenceMs = 0L)
                val sessionCursorContext: CursorContext

                if (preservingBufferOnRetry) {
                    // Keep buffered clauses and seam edits intact; pass live tail lookback so
                    // the reconnected server maintains cursor context awareness seamlessly.
                    sessionCursorContext = CursorContext(
                        before = buildBeforeLookback(),
                        after = remainingInitialAfter,
                    ).clampedForWire()
                    isPushToTalk = false
                } else {
                    clearBuffersAndSeam()
                    val clamped = cursorContext.clampedForWire()
                    initialContext = clamped
                    remainingInitialBefore = clamped.before
                    remainingInitialAfter = clamped.after
                    sessionCursorContext = clamped
                    isPushToTalk = pushToTalk
                }

                cancelConfirmPending = false
                salvagedOnConfirm = false
                finishDisposition = FinishDisposition.Deliver

                val next = DictationSession(
                    settings = bubbleSettings,
                    maxBufferedChunks = maxBufferedChunks,
                    initialCursorContext = sessionCursorContext,
                )
                val startActions = next.start()
                activeSession = next
                translateSessionActions(startActions, actions)
                syncRecordingState()
                return actions
            }
        }
    }

    /** Handles WebSocket handshake completion. */
    fun onSocketOpened(): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onSocketOpened(), out)
        syncRecordingState()
        return out
    }

    /** Streams one 16 kHz mono PCM16 chunk into the active [DictationSession]. */
    fun onAudioChunk(pcm16Le: ByteArray, length: Int, chunkDurationMs: Long): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onAudioChunk(pcm16Le, length, chunkDurationMs), out)
        syncRecordingState()
        return out
    }

    /**
     * Processes one incoming Realtime WebSocket JSON frame, applying clauses and bidirectional
     * cross-clause edits into the in-memory [TranscriptBuffer].
     */
    fun onServerMessage(rawJson: String): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        val beforeLookback = buildBeforeLookback()
        val afterLookback = remainingInitialAfter.take(BEFORE_CURSOR_LOOKBACK_CHARS)
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onServerMessage(rawJson, beforeLookback, afterLookback), out)
        if (active.serverCursorContextAware) {
            everServerCursorContextAware = true
        }
        syncRecordingState()
        return out
    }

    /** Handles transport failure or socket interruption. */
    fun onTransportFailure(reason: String): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        val reconnectContext = CursorContext(
            before = buildBeforeLookback(),
            after = remainingInitialAfter,
        ).clampedForWire()
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onSocketFailure(reason, reconnectContext), out)
        if (active.state is SessionState.Failed) {
            isPushToTalk = false
            cancelConfirmPending = false
        }
        syncRecordingState()
        return out
    }

    /** Handles microphone capture failure with [FailureKind.MicError]. */
    fun onMicFailure(reason: String): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        isPushToTalk = false
        cancelConfirmPending = false
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onMicFailure(reason), out)
        syncRecordingState()
        return out
    }

    /**
     * Pauses an active hands-free recording without delivering or discarding the buffered
     * transcript. If trailing speech is still in flight, flushes it and lands in
     * [SessionState.Paused]; otherwise stops the mic and closes the socket immediately.
     */
    fun onPauseTapped(): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        if (isPushToTalk) return emptyList()
        if (active.state !is SessionState.Listening && active.state !is SessionState.Connecting) {
            return emptyList()
        }
        cancelConfirmPending = false
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onPauseRequested(), out)
        syncRecordingState()
        return out
    }

    /**
     * Resumes a [SessionState.Paused] hands-free recording, reconnecting the mic and WebSocket
     * while preserving all previously buffered clauses and cursor seam edits.
     */
    fun onResumeTapped(): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        if (active.state !is SessionState.Paused) return emptyList()
        cancelConfirmPending = false
        finishDisposition = FinishDisposition.Deliver
        val resumeContext = CursorContext(
            before = buildBeforeLookback(),
            after = remainingInitialAfter,
        ).clampedForWire()
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onResumeRequested(resumeContext), out)
        syncRecordingState()
        return out
    }

    /**
     * Confirms dictation when the user taps check (`✓`) or releases hold-to-talk.
     *
     * Preserves `isPushToTalk` across [SessionState.Stopping] so releasing hold-to-talk stays
     * in the single-pill holding UI until finalization completes instead of flashing the
     * hands-free `[✕ | pill | ✓]` bar.
     */
    fun onConfirmTapped(): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        finishDisposition = FinishDisposition.Deliver
        cancelConfirmPending = false
        val out = mutableListOf<FloatingAction>()

        if (active.state is SessionState.Failed) {
            isPushToTalk = false
            salvagedOnConfirm = true
            finishActiveSession(out)
            return out
        }

        translateSessionActions(active.onStopRequested(), out)
        syncRecordingState()
        return out
    }

    /**
     * Transitions an active push-to-talk recording into locked hands-free recording mode
     * without interrupting the microphone, WebSocket, or transcript buffer.
     */
    fun onLockPushToTalk(): List<FloatingAction> {
        val current = state as? BubbleOverlayState.Recording ?: return emptyList()
        if (!current.isPushToTalk ||
            current.session is SessionState.Stopping ||
            current.session is SessionState.Failed
        ) {
            return emptyList()
        }
        isPushToTalk = false
        syncRecordingState()
        return emptyList()
    }

    /**
     * Cancels dictation (`✕`) or dismisses an active notice.
     *
     * Protects long dictations (`>= LONG_CANCEL_CONFIRM_WORDS`) with a two-tap confirmation and
     * shows an Undo-able notice whenever non-empty text is discarded.
     */
    fun onCancelTapped(forceImmediate: Boolean = false): List<FloatingAction> {
        if (state is BubbleOverlayState.Notice) {
            state = idleState()
            return listOf(FloatingAction.CancelNoticeClear)
        }

        val active = activeSession ?: return emptyList()
        val bufferedSnapshot = fallbackBuffer.snapshot().ifEmpty { buffer.snapshot() }
        val wordCount = countWords(bufferedSnapshot)

        if (!forceImmediate && wordCount >= LONG_CANCEL_CONFIRM_WORDS && !cancelConfirmPending) {
            cancelConfirmPending = true
            syncRecordingState()
            return emptyList()
        }

        finishDisposition = FinishDisposition.Discard
        cancelConfirmPending = false
        isPushToTalk = false
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onCancelAndReturn(), out)
        if (activeSession != null) {
            finishActiveSession(out)
        }

        if (bufferedSnapshot.isNotEmpty()) {
            out.add(FloatingAction.RecordDiscardedHistory(bufferedSnapshot))
            state = BubbleOverlayState.Notice(
                message = "Discarded",
                isError = false,
                undoText = bufferedSnapshot,
            )
            out.add(FloatingAction.ScheduleNoticeClear)
        }
        return out
    }

    /** Restores text from an undoable `"Discarded"` notice by delivering/copying it. */
    fun onUndoNoticeTapped(): List<FloatingAction> {
        val notice = state as? BubbleOverlayState.Notice ?: return emptyList()
        val restore = notice.undoText.trim()
        state = idleState()
        if (restore.isEmpty()) {
            return listOf(FloatingAction.CancelNoticeClear)
        }
        return listOf(
            FloatingAction.CancelNoticeClear,
            FloatingAction.DeliverTranscript(
                text = restore,
                fallbackText = restore,
            ),
        )
    }

    /** Completes finalization if the server does not respond within the stop grace period. */
    fun onStopTimeout(): List<FloatingAction> {
        val active = activeSession ?: return emptyList()
        if (active.state !is SessionState.Stopping) return emptyList()
        val out = mutableListOf<FloatingAction>()
        translateSessionActions(active.onStopTimeout(), out)
        syncRecordingState()
        return out
    }

    /** Reports the outcome of executing [FloatingAction.DeliverTranscript]. */
    fun onDeliveryFinished(outcome: DeliveryOutcome): List<FloatingAction> {
        if (state is BubbleOverlayState.Recording) {
            return emptyList()
        }
        return when (outcome) {
            is DeliveryOutcome.CommittedToField -> {
                state = idleState()
                listOf(FloatingAction.CancelNoticeClear)
            }
            is DeliveryOutcome.CopiedToClipboard -> {
                state = BubbleOverlayState.Notice(
                    message = "Copied to clipboard",
                    isError = false,
                )
                listOf(FloatingAction.ScheduleNoticeClear)
            }
            is DeliveryOutcome.Failed -> {
                state = BubbleOverlayState.Notice(
                    message = outcome.message.ifBlank { "Could not deliver transcript." },
                    isError = true,
                )
                listOf(FloatingAction.ScheduleNoticeClear)
            }
        }
    }

    /** Dismisses an active transient notice once its display duration expires. */
    fun onNoticeTimeout(): List<FloatingAction> {
        if (state !is BubbleOverlayState.Notice) return emptyList()
        state = idleState()
        return emptyList()
    }

    /**
     * Cancels any active session and surfaces a transient error banner (for example when the
     * user taps the floating bubble without `RECORD_AUDIO` permission granted).
     */
    fun showErrorNotice(message: String): List<FloatingAction> {
        val out = mutableListOf<FloatingAction>(FloatingAction.CancelStopTimeout)
        val active = activeSession
        if (active != null) {
            finishDisposition = FinishDisposition.Discard
            translateSessionActions(active.onCancelAndReturn(), out)
            activeSession = null
        }
        clearBuffersAndSeam()
        isPushToTalk = false
        cancelConfirmPending = false
        state = BubbleOverlayState.Notice(
            message = message.ifBlank { "Action unavailable." },
            isError = true,
        )
        out.add(FloatingAction.ScheduleNoticeClear)
        return out
    }

    /** Releases all active resources when the AccessibilityService disconnects or shuts down. */
    fun onTeardown(): List<FloatingAction> {
        idleBubbleVisible = false
        isPushToTalk = false
        cancelConfirmPending = false
        val out = mutableListOf<FloatingAction>(
            FloatingAction.CancelStopTimeout,
            FloatingAction.CancelNoticeClear,
        )
        val active = activeSession
        if (active != null) {
            finishDisposition = FinishDisposition.Discard
            translateSessionActions(active.onCancelAndReturn(), out)
            activeSession = null
        }
        clearBuffersAndSeam()
        state = BubbleOverlayState.Hidden
        return out
    }

    /** Verifies all documented state invariants on demand. */
    fun checkInvariants() {
        buffer.checkInvariants()
        fallbackBuffer.checkInvariants()
        activeSession?.checkInvariants()
        check(consumedInitialBeforeCount in 0..initialContext.before.length) {
            "consumedInitialBeforeCount out of bounds"
        }
        check(consumedInitialAfterCount in 0..initialContext.after.length) {
            "consumedInitialAfterCount out of bounds"
        }

        when (val current = state) {
            is BubbleOverlayState.Hidden -> {
                check(activeSession == null) { "activeSession must be null while Hidden" }
                check(buffer.isEmpty()) { "buffer must be empty while Hidden" }
                check(!idleBubbleVisible) { "cannot be Hidden while idleBubbleVisible is true" }
            }
            is BubbleOverlayState.Ready -> {
                check(activeSession == null) { "activeSession must be null while Ready" }
                check(buffer.isEmpty()) { "buffer must be empty while Ready" }
                check(idleBubbleVisible) { "cannot be Ready while idleBubbleVisible is false" }
            }
            is BubbleOverlayState.Notice -> {
                check(activeSession == null) { "activeSession must be null while showing Notice" }
                check(buffer.isEmpty()) { "buffer must be empty while showing Notice" }
                check(current.message.isNotBlank()) { "Notice message must be non-blank" }
            }
            is BubbleOverlayState.Recording -> {
                val active = checkNotNull(activeSession) {
                    "activeSession must be non-null while Recording"
                }
                check(current.session == active.state) {
                    "Recording state drifted from activeSession: ${current.session} != ${active.state}"
                }
                check(current.bufferedCharCount == buffer.length) {
                    "bufferedCharCount drifted: ${current.bufferedCharCount} != ${buffer.length}"
                }
            }
        }
    }

    private fun buildBeforeLookback(): String {
        val bufTail = buffer.tail(BEFORE_CURSOR_LOOKBACK_CHARS)
        val neededFromInitial = BEFORE_CURSOR_LOOKBACK_CHARS - bufTail.length
        if (neededFromInitial <= 0 || remainingInitialBefore.isEmpty()) {
            return bufTail
        }
        return remainingInitialBefore.takeLast(neededFromInitial) + bufTail
    }

    private fun translateSessionActions(
        sessionActions: List<SessionAction>,
        out: MutableList<FloatingAction>,
    ) {
        for (action in sessionActions) {
            when (action) {
                is SessionAction.OpenSocket -> out.add(FloatingAction.OpenSocket(action.url))
                is SessionAction.SendText -> out.add(FloatingAction.SendText(action.json))
                is SessionAction.CloseSocket -> out.add(FloatingAction.CloseSocket)
                is SessionAction.StartMic -> out.add(FloatingAction.StartMic)
                is SessionAction.StopMic -> out.add(FloatingAction.StopMic)
                is SessionAction.CommitText -> {
                    buffer.applyCommit(action.text)
                    fallbackBuffer.applyCommit(action.text)
                }
                is SessionAction.DeleteBeforeCursor -> {
                    applyDeleteBefore(action.charCount)
                    fallbackBuffer.applyDelete(action.charCount)
                }
                is SessionAction.ReplaceAroundCursor -> {
                    val deleteFromBuffer = minOf(action.deleteBeforeCount, buffer.length)
                    val deleteFromInitialBefore = action.deleteBeforeCount - deleteFromBuffer
                    val touchedInitialSeam = deleteFromInitialBefore > 0 || action.deleteAfterCount > 0

                    applyDeleteBefore(action.deleteBeforeCount)
                    applyDeleteAfter(action.deleteAfterCount)
                    buffer.applyCommit(action.text)

                    if (touchedInitialSeam) {
                        if (fallbackSyncedWithBuffer && deleteFromBuffer > 0) {
                            fallbackBuffer.applyDelete(minOf(deleteFromBuffer, fallbackBuffer.length))
                        }
                        fallbackSyncedWithBuffer = false
                        val pure = action.fallbackText.trim()
                        if (pure.isNotEmpty()) {
                            val formattedPure = TextCommitFormatter.formatClauseForCommit(
                                fallbackBuffer.tail(BEFORE_CURSOR_LOOKBACK_CHARS),
                                pure,
                            )
                            fallbackBuffer.applyCommit(formattedPure)
                        }
                    } else if (fallbackSyncedWithBuffer) {
                        fallbackBuffer.applyReplace(action.deleteBeforeCount, action.text)
                    } else {
                        // Once a prior seam edit diverged buffer and fallbackBuffer, never slice
                        // fallbackBuffer using buffer-relative delete counts.
                        val pure = action.fallbackText.trim()
                        if (pure.isNotEmpty()) {
                            val formattedPure = TextCommitFormatter.formatClauseForCommit(
                                fallbackBuffer.tail(BEFORE_CURSOR_LOOKBACK_CHARS),
                                pure,
                            )
                            fallbackBuffer.applyCommit(formattedPure)
                        }
                    }
                }
                is SessionAction.ScheduleStopTimeout -> out.add(FloatingAction.ScheduleStopTimeout)
                is SessionAction.CancelStopTimeout -> out.add(FloatingAction.CancelStopTimeout)
                is SessionAction.ReturnToPreviousIme -> {
                    finishActiveSession(out)
                }
            }
        }
    }

    private fun applyDeleteBefore(count: Int) {
        val fromBuffer = minOf(count, buffer.length)
        if (fromBuffer > 0) {
            buffer.applyDelete(fromBuffer)
        }
        val fromInitial = minOf(count - fromBuffer, remainingInitialBefore.length)
        if (fromInitial > 0) {
            remainingInitialBefore = remainingInitialBefore.dropLast(fromInitial)
            consumedInitialBeforeCount += fromInitial
        }
    }

    private fun applyDeleteAfter(count: Int) {
        val fromInitial = minOf(count, remainingInitialAfter.length)
        if (fromInitial > 0) {
            remainingInitialAfter = remainingInitialAfter.drop(fromInitial)
            consumedInitialAfterCount += fromInitial
        }
    }

    private fun finishActiveSession(out: MutableList<FloatingAction>) {
        out.add(FloatingAction.CancelStopTimeout)
        val serverAware = everServerCursorContextAware || activeSession?.serverCursorContextAware == true
        val rawBuffer = buffer.rawContent()
        val trimmedBuffer = buffer.snapshot()
        val deleteBeforeText = if (consumedInitialBeforeCount > 0) {
            initialContext.before.takeLast(consumedInitialBeforeCount)
        } else {
            ""
        }
        val deleteAfterText = if (consumedInitialAfterCount > 0) {
            initialContext.after.take(consumedInitialAfterCount)
        } else {
            ""
        }
        val touchedSeam = deleteBeforeText.isNotEmpty() || deleteAfterText.isNotEmpty()
        val deliveryText = if (finishDisposition == FinishDisposition.Deliver) {
            if (touchedSeam) rawBuffer else trimmedBuffer
        } else {
            ""
        }
        val fallbackText = if (finishDisposition == FinishDisposition.Deliver) {
            fallbackBuffer.snapshot().ifEmpty { trimmedBuffer }
        } else {
            ""
        }
        val capturedInitial = initialContext
        val wasSalvaged = salvagedOnConfirm

        clearBuffersAndSeam()
        activeSession = null
        isPushToTalk = false
        cancelConfirmPending = false
        salvagedOnConfirm = false

        if (finishDisposition == FinishDisposition.Deliver) {
            if (deliveryText.isNotEmpty() || deleteBeforeText.isNotEmpty() || deleteAfterText.isNotEmpty()) {
                state = idleState()
                out.add(
                    FloatingAction.DeliverTranscript(
                        text = deliveryText,
                        fallbackText = fallbackText,
                        deleteBeforeText = deleteBeforeText,
                        deleteAfterText = deleteAfterText,
                        initialContext = capturedInitial,
                        serverCursorContextAware = serverAware,
                        wasSalvagedFromFailure = wasSalvaged,
                    ),
                )
            } else {
                state = BubbleOverlayState.Notice(
                    message = "Nothing heard",
                    isError = false,
                )
                out.add(FloatingAction.ScheduleNoticeClear)
            }
        } else {
            state = idleState()
        }
    }

    private fun clearBuffersAndSeam() {
        buffer.clear()
        fallbackBuffer.clear()
        fallbackSyncedWithBuffer = true
        initialContext = CursorContext.EMPTY
        remainingInitialBefore = ""
        remainingInitialAfter = ""
        consumedInitialBeforeCount = 0
        consumedInitialAfterCount = 0
        everServerCursorContextAware = false
    }

    private fun syncRecordingState() {
        val active = activeSession ?: return
        val sessionState = active.state
        if (sessionState is SessionState.Idle) {
            activeSession = null
            clearBuffersAndSeam()
            isPushToTalk = false
            cancelConfirmPending = false
            state = idleState()
            return
        }
        val snapshot = buffer.snapshot()
        state = BubbleOverlayState.Recording(
            session = sessionState,
            bufferedCharCount = buffer.length,
            previewText = buffer.tail(PREVIEW_MAX_CHARS).trim(),
            wordCount = countWords(snapshot),
            isPushToTalk = isPushToTalk,
            cancelConfirmPending = cancelConfirmPending,
        )
    }

    private fun idleState(): BubbleOverlayState =
        if (idleBubbleVisible) BubbleOverlayState.Ready else BubbleOverlayState.Hidden

    companion object {
        const val DEFAULT_MAX_BUFFERED_CHUNKS: Int = 50
        const val BEFORE_CURSOR_LOOKBACK_CHARS: Int = 512
        const val PREVIEW_MAX_CHARS: Int = 240
        const val LONG_CANCEL_CONFIRM_WORDS: Int = 15
    }
}
