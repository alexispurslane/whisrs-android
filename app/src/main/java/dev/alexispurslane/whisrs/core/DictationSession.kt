package dev.alexispurslane.whisrs.core

/** Typed failure classification so UI surfaces give accurate, plain-language recovery copy. */
enum class FailureKind {
    Offline,
    CleartextBlocked,
    ServerError,
    MicError,
    InvalidConfig,
}

/** Maps a raw transport/runtime failure string into a [FailureKind] and calm user-facing copy. */
fun classifyTransportFailure(rawReason: String): Pair<FailureKind, String> {
    val trimmed = rawReason.trim()
    val lower = trimmed.lowercase()
    return when {
        "cleartext" in lower || "network security policy" in lower ->
            FailureKind.CleartextBlocked to
                "Plain ws:// is blocked for this host. Use wss:// or a *.ts.net address."
        "microphone" in lower || "permission" in lower || "audiorecord" in lower ->
            FailureKind.MicError to trimmed.ifEmpty { "Microphone capture unavailable." }
        "unknownhost" in lower || "unable to resolve" in lower ->
            FailureKind.Offline to "Server host not found. Check URL or VPN."
        "failed to connect" in lower || "connectexception" in lower || "noroutetohost" in lower ||
            "refused" in lower || "unreachable" in lower ->
            FailureKind.Offline to "Can't reach server. Check VPN or server status."
        "timeout" in lower || "timed out" in lower ->
            FailureKind.Offline to "Server timed out. Check VPN or server load."
        else ->
            FailureKind.Offline to trimmed.ifEmpty { "Connection to transcription server dropped." }
    }
}

sealed interface SessionState {
    data object Idle : SessionState
    data class Connecting(val model: String) : SessionState
    data class Listening(
        val model: String,
        val clausesCommitted: Int,
        val lastClause: String,
        val canUndoLastClause: Boolean,
        val canRedoLastClause: Boolean = false,
    ) : SessionState
    data class Paused(
        val model: String,
        val clausesCommitted: Int,
        val lastClause: String,
        val canUndoLastClause: Boolean,
        val canRedoLastClause: Boolean = false,
    ) : SessionState
    data class Stopping(
        val model: String,
        val clausesCommitted: Int,
        val lastClause: String,
    ) : SessionState
    data class Failed(
        val message: String,
        val model: String,
        val kind: FailureKind = FailureKind.Offline,
    ) : SessionState
}

sealed interface SessionAction {
    data class OpenSocket(val url: String) : SessionAction
    data class SendText(val json: String) : SessionAction
    data object CloseSocket : SessionAction
    data object StartMic : SessionAction
    data object StopMic : SessionAction
    data class CommitText(val text: String) : SessionAction
    data class DeleteBeforeCursor(val charCount: Int) : SessionAction
    data class ReplaceAroundCursor(
        val deleteBeforeCount: Int,
        val deleteAfterCount: Int = 0,
        val text: String,
        val fallbackText: String = "",
    ) : SessionAction
    data object ScheduleStopTimeout : SessionAction
    data object CancelStopTimeout : SessionAction
    data object ReturnToPreviousIme : SessionAction
}

/**
 * Pure state machine owning one Realtime voice dictation session.
 *
 * Invariants verified by [checkInvariants]:
 * 1. `earlyAudioQueue` is empty unless [state] is [SessionState.Connecting] or `commitAfterConnect` is true.
 * 2. `earlyAudioQueue.size <= maxBufferedChunks`.
 * 3. `clausesCommitted >= 0` and `audioLevel in 0f..1f`.
 * 4. Undo and Redo are mutually exclusive (`!(hasUndoableClause && hasRedoableClause)`), and
 *    [SessionState.Listening] / [SessionState.Paused] flags stay strictly synced.
 * 5. `continuousSilenceMs >= 0` and `continuousSilenceMs == 0` while `hasHeardSpeech` is false.
 * 6. `reconnectAttemptsRemaining in 0..maxMidSessionReconnects`, and is `0` while [state] is
 *    [SessionState.Idle], [SessionState.Failed], or [SessionState.Paused].
 */
class DictationSession(
    private val settings: ServerSettings,
    private val maxBufferedChunks: Int = 50,
    private var initialCursorContext: CursorContext = CursorContext.EMPTY,
    private val maxMidSessionReconnects: Int = 1,
) {
    init {
        require(maxBufferedChunks > 0) { "maxBufferedChunks must be positive" }
        require(maxMidSessionReconnects >= 0) { "maxMidSessionReconnects must be non-negative" }
    }

    /** Represents one reversible clause commit or retroactive replacement around the cursor. */
    private data class ClauseEdit(
        val committed: String,
        val replaced: String = "",
    ) {
        val isNonEmpty: Boolean
            get() = committed.isNotEmpty() || replaced.isNotEmpty()
    }

    var state: SessionState = SessionState.Idle
        private set

    /**
     * Latest perceptual audio meter level in `0f..1f`, stored separately from [state] so 12.5 Hz
     * mic updates never allocate new [SessionState] instances or trigger full-tree recompositions.
     */
    var audioLevel: Float = 0f
        private set

    /** True once the server confirmed `cursor_context_aware` for a non-empty `cursor_context`. */
    var serverCursorContextAware: Boolean = false
        private set

    private var activeSettings: ServerSettings = settings
    private val earlyAudioQueue = ArrayDeque<ByteArray>()
    private var clausesCommitted = 0
    private var lastClause = ""
    private var activeItemId: String? = null
    private var committedRawForItem = ""
    private var retroactiveAppliedForItem = false
    private var pendingUndo: ClauseEdit? = null
    private var pendingRedo: ClauseEdit? = null
    private var hasHeardSpeech = false
    private var hasUnfinalizedSpeech = false
    private var continuousSilenceMs = 0L
    private var commitAfterConnect = false
    private var pauseAfterStopping = false
    private var hasConnectedOnce = false
    private var reconnectAttemptsRemaining = 0

    private val hasUndoableClause: Boolean
        get() = pendingUndo?.isNonEmpty == true

    private val hasRedoableClause: Boolean
        get() = pendingRedo?.isNonEmpty == true

    /** Validates settings, starts mic capture immediately, and requests a WebSocket connection. */
    fun start(): List<SessionAction> {
        resetCounters()
        serverCursorContextAware = false
        return beginConnection()
    }

    /**
     * Resumes a [SessionState.Paused] session (or starts from Idle/Failed) while preserving
     * prior `clausesCommitted`, `lastClause`, and reversible undo/redo state.
     */
    fun onResumeRequested(cursorContext: CursorContext = CursorContext.EMPTY): List<SessionAction> {
        if (state is SessionState.Connecting || state is SessionState.Listening || state is SessionState.Stopping) {
            return emptyList()
        }
        val keepHistory = state is SessionState.Paused
        val prevClauses = if (keepHistory) clausesCommitted else 0
        val prevLast = if (keepHistory) lastClause else ""
        val prevUndo = if (keepHistory) pendingUndo else null
        val prevRedo = if (keepHistory) pendingRedo else null

        resetCounters()
        clausesCommitted = prevClauses
        lastClause = prevLast
        pendingUndo = prevUndo
        pendingRedo = prevRedo
        initialCursorContext = cursorContext.clampedForWire()
        serverCursorContextAware = false
        return beginConnection()
    }

    private fun beginConnection(): List<SessionAction> {
        return when (val checked = validateSettings(settings)) {
            is ValidationResult.Invalid -> {
                audioLevel = 0f
                state = SessionState.Failed(
                    message = checked.message,
                    model = settings.model.trim().ifEmpty { DEFAULT_MODEL },
                    kind = FailureKind.InvalidConfig,
                )
                emptyList()
            }
            is ValidationResult.Valid -> {
                activeSettings = checked.normalized
                audioLevel = 0f
                state = SessionState.Connecting(model = activeSettings.model)
                listOf(
                    SessionAction.StartMic,
                    SessionAction.OpenSocket(activeSettings.url),
                )
            }
        }
    }

    /** Sends `session.update` once the WebSocket handshake completes. */
    fun onSocketOpened(): List<SessionAction> {
        if (state !is SessionState.Connecting && !commitAfterConnect) return emptyList()
        return listOf(
            SessionAction.SendText(
                RealtimeWire.encodeSessionUpdate(
                    model = activeSettings.model,
                    cursorContext = initialCursorContext.takeUnless { it.isEmpty },
                ),
            ),
        )
    }

    /**
     * Processes one captured 16 kHz mono PCM16 chunk. Buffers early audio while connecting,
     * streams immediately while listening, and triggers auto-stop after speech + configured silence.
     */
    fun onAudioChunk(pcm16Le: ByteArray, length: Int, chunkDurationMs: Long): List<SessionAction> {
        val boundedLength = length.coerceIn(0, pcm16Le.size)
        if (boundedLength == 0) return emptyList()

        val rms = AudioMeter.computeRms(pcm16Le, boundedLength)
        val visualLevel = AudioMeter.normalizeVisualLevel(rms)

        return when (state) {
            is SessionState.Connecting -> {
                val copy = pcm16Le.copyOf(boundedLength)
                while (earlyAudioQueue.size >= maxBufferedChunks) {
                    earlyAudioQueue.removeFirst()
                }
                earlyAudioQueue.addLast(copy)
                if (rms >= AudioMeter.SPEECH_RMS_THRESHOLD) {
                    hasHeardSpeech = true
                    hasUnfinalizedSpeech = true
                }
                audioLevel = visualLevel
                emptyList()
            }
            is SessionState.Listening -> {
                val actions = mutableListOf<SessionAction>(
                    SessionAction.SendText(RealtimeWire.encodeAudioAppend(pcm16Le, boundedLength)),
                )
                audioLevel = visualLevel

                if (rms >= AudioMeter.SPEECH_RMS_THRESHOLD) {
                    hasHeardSpeech = true
                    hasUnfinalizedSpeech = true
                    continuousSilenceMs = 0L
                } else if (hasHeardSpeech && chunkDurationMs > 0L) {
                    continuousSilenceMs += chunkDurationMs
                }

                val limitMs = activeSettings.autoStopSilenceMs
                if (limitMs > 0L && hasHeardSpeech && continuousSilenceMs >= limitMs) {
                    actions.addAll(enterStoppingOrFinishImmediately())
                }
                actions
            }
            else -> emptyList()
        }
    }

    /** Handles one incoming JSON text frame from the Realtime transcription server. */
    fun onServerMessage(
        rawJson: String,
        textBeforeCursor: CharSequence?,
        textAfterCursor: CharSequence? = null,
    ): List<SessionAction> {
        return when (val event = RealtimeWire.decodeServerEvent(rawJson)) {
            is ServerEvent.SessionUpdated -> handleSessionUpdated(event.cursorContextAware)
            is ServerEvent.TranscriptionDelta -> handleDelta(event, textBeforeCursor, textAfterCursor)
            is ServerEvent.TranscriptionCompleted -> handleCompleted(event, textBeforeCursor, textAfterCursor)
            is ServerEvent.Error -> handleError(event.message)
            is ServerEvent.Ignored -> emptyList()
        }
    }

    /** Handles microphone capture failure with [FailureKind.MicError]. */
    fun onMicFailure(reason: String): List<SessionAction> {
        val wasStopping = state is SessionState.Stopping
        val wasOpen = state is SessionState.Connecting || state is SessionState.Listening || wasStopping
        if (!wasOpen) return emptyList()
        earlyAudioQueue.clear()
        commitAfterConnect = false
        pauseAfterStopping = false
        hasConnectedOnce = false
        reconnectAttemptsRemaining = 0
        audioLevel = 0f
        state = SessionState.Failed(
            message = reason.ifBlank { "Microphone capture unavailable." },
            model = activeSettings.model,
            kind = FailureKind.MicError,
        )
        val actions = mutableListOf<SessionAction>()
        if (wasStopping) actions.add(SessionAction.CancelStopTimeout)
        actions.add(SessionAction.StopMic)
        actions.add(SessionAction.CloseSocket)
        return actions
    }

    /**
     * Handles transport failure or unexpected socket close.
     *
     * Initial connection failures and permanent errors (such as cleartext policy blocks) fail fast.
     * Once a session is actively [SessionState.Listening], one transparent mid-session reconnect is
     * attempted for transient offline drops while keeping the microphone open and buffering audio.
     */
    fun onSocketFailure(reason: String, reconnectCursorContext: CursorContext? = null): List<SessionAction> {
        return when (state) {
            is SessionState.Idle, is SessionState.Paused, is SessionState.Failed -> emptyList()
            is SessionState.Stopping -> {
                if (commitAfterConnect) {
                    val (kind, message) = classifyTransportFailure(reason)
                    earlyAudioQueue.clear()
                    commitAfterConnect = false
                    pauseAfterStopping = false
                    hasConnectedOnce = false
                    reconnectAttemptsRemaining = 0
                    audioLevel = 0f
                    state = SessionState.Failed(
                        message = message,
                        model = activeSettings.model,
                        kind = kind,
                    )
                    listOf(SessionAction.CancelStopTimeout, SessionAction.CloseSocket)
                } else {
                    completeStopTransition()
                }
            }
            is SessionState.Listening -> {
                val (kind, message) = classifyTransportFailure(reason)
                if (reconnectAttemptsRemaining > 0 && kind == FailureKind.Offline) {
                    reconnectAttemptsRemaining--
                    activeItemId = null
                    committedRawForItem = ""
                    retroactiveAppliedForItem = false
                    if (reconnectCursorContext != null) {
                        initialCursorContext = reconnectCursorContext.clampedForWire()
                    }
                    serverCursorContextAware = false
                    state = SessionState.Connecting(model = activeSettings.model)
                    listOf(SessionAction.CloseSocket, SessionAction.OpenSocket(activeSettings.url))
                } else {
                    failTransport(kind, message)
                }
            }
            is SessionState.Connecting -> {
                val (kind, message) = classifyTransportFailure(reason)
                failTransport(kind, message)
            }
        }
    }

    private fun failTransport(kind: FailureKind, message: String): List<SessionAction> {
        earlyAudioQueue.clear()
        commitAfterConnect = false
        pauseAfterStopping = false
        hasConnectedOnce = false
        reconnectAttemptsRemaining = 0
        audioLevel = 0f
        state = SessionState.Failed(
            message = message,
            model = activeSettings.model,
            kind = kind,
        )
        return listOf(SessionAction.StopMic, SessionAction.CloseSocket)
    }

    /**
     * Pauses active capture in place without exiting to the previous keyboard.
     *
     * Preserves any buffered early speech while [SessionState.Connecting] or unfinalized speech
     * while [SessionState.Listening], flushing it into the text field/buffer before settling into
     * [SessionState.Paused].
     */
    fun onPauseRequested(): List<SessionAction> {
        return when (state) {
            is SessionState.Connecting -> {
                if (earlyAudioQueue.isNotEmpty() && hasUnfinalizedSpeech) {
                    commitAfterConnect = true
                    pauseAfterStopping = true
                    audioLevel = 0f
                    state = SessionState.Stopping(
                        model = activeSettings.model,
                        clausesCommitted = clausesCommitted,
                        lastClause = lastClause,
                    )
                    listOf(SessionAction.StopMic, SessionAction.ScheduleStopTimeout)
                } else {
                    earlyAudioQueue.clear()
                    commitAfterConnect = false
                    pauseAfterStopping = false
                    transitionToPaused()
                    listOf(SessionAction.StopMic, SessionAction.CloseSocket)
                }
            }
            is SessionState.Listening -> {
                if (hasUnfinalizedSpeech || activeItemId != null) {
                    pauseAfterStopping = true
                    enterStopping()
                } else {
                    transitionToPaused()
                    listOf(SessionAction.StopMic, SessionAction.CloseSocket)
                }
            }
            is SessionState.Stopping -> {
                pauseAfterStopping = true
                emptyList()
            }
            is SessionState.Paused, is SessionState.Idle, is SessionState.Failed -> emptyList()
        }
    }

    /**
     * Stops dictation.
     *
     * - While listening, commits unfinalized speech or finishes immediately if everything is done.
     * - While connecting with buffered speech, flushes and commits it once the handshake completes.
     * - While stopping on behalf of a pending pause, promotes the in-flight flush to finish/deliver
     *   without dropping trailing speech; a second stop force-exits immediately.
     */
    fun onStopRequested(): List<SessionAction> {
        val wasPausing = pauseAfterStopping
        pauseAfterStopping = false
        return when (state) {
            is SessionState.Connecting -> {
                if (earlyAudioQueue.isNotEmpty() && hasUnfinalizedSpeech) {
                    commitAfterConnect = true
                    audioLevel = 0f
                    state = SessionState.Stopping(
                        model = activeSettings.model,
                        clausesCommitted = clausesCommitted,
                        lastClause = lastClause,
                    )
                    listOf(SessionAction.StopMic, SessionAction.ScheduleStopTimeout)
                } else {
                    finishToIdle()
                    listOf(SessionAction.StopMic, SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme)
                }
            }
            is SessionState.Listening -> enterStoppingOrFinishImmediately()
            is SessionState.Stopping -> {
                if (wasPausing) {
                    // Promote in-flight pause flush into a normal finalizing stop without dropping speech.
                    emptyList()
                } else {
                    finishToIdle()
                    listOf(
                        SessionAction.CancelStopTimeout,
                        SessionAction.CloseSocket,
                        SessionAction.ReturnToPreviousIme,
                    )
                }
            }
            is SessionState.Paused, is SessionState.Failed, is SessionState.Idle -> {
                finishToIdle()
                listOf(SessionAction.ReturnToPreviousIme)
            }
        }
    }

    /** Force-completes a pending stop if the server does not answer within the stop grace period. */
    fun onStopTimeout(): List<SessionAction> {
        if (state !is SessionState.Stopping) return emptyList()
        return completeStopTransition()
    }

    /** Invalidates clause-level undo/redo after manual cursor movement or text editing. */
    fun clearUndo() {
        if (pendingUndo == null && pendingRedo == null) return
        pendingUndo = null
        pendingRedo = null
        syncUndoFlags()
    }

    /** Undoes the most recent clause while listening or paused, preserving exact redo capability. */
    fun onUndoLastClause(): List<SessionAction> {
        if (state !is SessionState.Listening && state !is SessionState.Paused) return emptyList()
        val edit = pendingUndo?.takeIf { it.isNonEmpty } ?: return emptyList()

        pendingUndo = null
        pendingRedo = edit
        syncUndoFlags()

        return if (edit.replaced.isNotEmpty()) {
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = edit.committed.length,
                    deleteAfterCount = 0,
                    text = edit.replaced,
                ),
            )
        } else {
            listOf(SessionAction.DeleteBeforeCursor(edit.committed.length))
        }
    }

    /** Redoes a clause previously undone via [onUndoLastClause], preserving exact undo capability. */
    fun onRedoLastClause(): List<SessionAction> {
        if (state !is SessionState.Listening && state !is SessionState.Paused) return emptyList()
        val edit = pendingRedo?.takeIf { it.isNonEmpty } ?: return emptyList()

        pendingRedo = null
        pendingUndo = edit
        syncUndoFlags()

        return if (edit.replaced.isNotEmpty()) {
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = edit.replaced.length,
                    deleteAfterCount = 0,
                    text = edit.committed,
                ),
            )
        } else {
            listOf(SessionAction.CommitText(edit.committed))
        }
    }

    /** Cancels everything cleanly and returns control to the previous keyboard. */
    fun onCancelAndReturn(): List<SessionAction> {
        val wasStopping = state is SessionState.Stopping
        val wasRecording = state is SessionState.Connecting || state is SessionState.Listening
        val wasOpen = wasRecording || wasStopping
        finishToIdle()
        val actions = mutableListOf<SessionAction>()
        if (wasStopping) actions.add(SessionAction.CancelStopTimeout)
        if (wasRecording) actions.add(SessionAction.StopMic)
        if (wasOpen) actions.add(SessionAction.CloseSocket)
        actions.add(SessionAction.ReturnToPreviousIme)
        return actions
    }

    /** Verifies all documented state invariants on demand. */
    fun checkInvariants() {
        check(earlyAudioQueue.size <= maxBufferedChunks) {
            "earlyAudioQueue exceeded capacity: ${earlyAudioQueue.size} > $maxBufferedChunks"
        }
        if (state !is SessionState.Connecting && !commitAfterConnect) {
            check(earlyAudioQueue.isEmpty()) {
                "earlyAudioQueue must be empty in state $state"
            }
        }
        check(audioLevel in 0f..1f) { "audioLevel out of bounds: $audioLevel" }
        check(clausesCommitted >= 0) { "clausesCommitted must be non-negative" }
        check(!(hasUndoableClause && hasRedoableClause)) {
            "Undo and redo must never be simultaneously active"
        }
        check(continuousSilenceMs >= 0L) { "continuousSilenceMs must be non-negative" }
        if (!hasHeardSpeech) {
            check(continuousSilenceMs == 0L) { "continuousSilenceMs must stay 0 before speech" }
        }
        check(reconnectAttemptsRemaining in 0..maxMidSessionReconnects) {
            "reconnectAttemptsRemaining out of bounds: $reconnectAttemptsRemaining"
        }
        when (val current = state) {
            is SessionState.Listening -> {
                check(current.clausesCommitted == clausesCommitted)
                check(current.canUndoLastClause == hasUndoableClause)
                check(current.canRedoLastClause == hasRedoableClause)
            }
            is SessionState.Paused -> {
                check(current.clausesCommitted == clausesCommitted)
                check(current.canUndoLastClause == hasUndoableClause)
                check(current.canRedoLastClause == hasRedoableClause)
                check(reconnectAttemptsRemaining == 0) {
                    "reconnectAttemptsRemaining must be 0 while Paused"
                }
            }
            is SessionState.Stopping -> check(current.clausesCommitted == clausesCommitted)
            is SessionState.Idle, is SessionState.Failed -> {
                check(reconnectAttemptsRemaining == 0) {
                    "reconnectAttemptsRemaining must be 0 in state $current"
                }
            }
            is SessionState.Connecting -> Unit
        }
    }

    private fun handleSessionUpdated(cursorContextAware: Boolean): List<SessionAction> {
        if (state !is SessionState.Connecting && !commitAfterConnect) return emptyList()
        if (!hasConnectedOnce) {
            hasConnectedOnce = true
            reconnectAttemptsRemaining = maxMidSessionReconnects
        }
        serverCursorContextAware = cursorContextAware && !initialCursorContext.isEmpty
        val flushed = mutableListOf<SessionAction>()
        while (earlyAudioQueue.isNotEmpty()) {
            val chunk = earlyAudioQueue.removeFirst()
            flushed.add(SessionAction.SendText(RealtimeWire.encodeAudioAppend(chunk)))
        }
        if (commitAfterConnect) {
            commitAfterConnect = false
            flushed.add(SessionAction.SendText(RealtimeWire.encodeCommit()))
            return flushed
        }
        state = SessionState.Listening(
            model = activeSettings.model,
            clausesCommitted = clausesCommitted,
            lastClause = lastClause,
            canUndoLastClause = hasUndoableClause,
            canRedoLastClause = hasRedoableClause,
        )
        return flushed
    }

    private fun handleDelta(
        event: ServerEvent.TranscriptionDelta,
        textBeforeCursor: CharSequence?,
        textAfterCursor: CharSequence?,
    ): List<SessionAction> {
        if (commitAfterConnect) return emptyList()
        if (state !is SessionState.Listening && state !is SessionState.Stopping) return emptyList()
        if (event.delta.isEmpty() && !event.hasRetroactiveEdit) return emptyList()

        if (event.hasRetroactiveEdit && activeItemId != event.itemId) {
            val fallbackRaw = event.delta.trim()
            val action = planRetroactiveOrFallback(
                deleteSuffix = event.deleteSuffix,
                deletePrefix = event.deletePrefix,
                replaceText = event.replaceText,
                fallbackText = fallbackRaw,
                textBeforeCursor = textBeforeCursor,
                textAfterCursor = textAfterCursor,
            ) ?: return emptyList()
            activeItemId = event.itemId
            committedRawForItem = fallbackRaw
            retroactiveAppliedForItem = true
            updateActiveClauseView(fallbackRaw.ifEmpty { event.replaceText.trim() })
            return listOf(action)
        }

        val commitText = if (activeItemId != event.itemId) {
            val formatted = TextCommitFormatter.formatClauseForCommit(
                textBeforeCursor = textBeforeCursor,
                clauseText = event.delta,
                textAfterCursor = textAfterCursor,
                trustServerCasing = serverCursorContextAware,
            )
            if (formatted.isEmpty()) return emptyList()
            activeItemId = event.itemId
            committedRawForItem = event.delta.trim()
            retroactiveAppliedForItem = false
            recordUndoForCommit(formatted)
            formatted
        } else {
            committedRawForItem += event.delta
            appendToUndoCommit(event.delta)
            event.delta
        }

        updateActiveClauseView(committedRawForItem)
        return listOf(SessionAction.CommitText(commitText))
    }

    private fun handleCompleted(
        event: ServerEvent.TranscriptionCompleted,
        textBeforeCursor: CharSequence?,
        textAfterCursor: CharSequence?,
    ): List<SessionAction> {
        if (commitAfterConnect) return emptyList()
        if (state !is SessionState.Listening && state !is SessionState.Stopping) return emptyList()

        val normalized = event.transcript.trim()
        val actions = mutableListOf<SessionAction>()
        val clausesBefore = clausesCommitted

        if (activeItemId == event.itemId) {
            if (!retroactiveAppliedForItem) {
                val suffix = TextCommitFormatter.incrementalSuffix(committedRawForItem, normalized)
                if (suffix.isNotEmpty()) {
                    actions.add(SessionAction.CommitText(suffix))
                    appendToUndoCommit(suffix)
                }
            }
            if (normalized.isNotEmpty() || committedRawForItem.isNotEmpty() || event.hasRetroactiveEdit) {
                clausesCommitted++
                lastClause = normalized.ifEmpty { committedRawForItem.ifEmpty { event.replaceText.trim() } }
            }
        } else if (event.hasRetroactiveEdit) {
            val action = planRetroactiveOrFallback(
                deleteSuffix = event.deleteSuffix,
                deletePrefix = event.deletePrefix,
                replaceText = event.replaceText,
                fallbackText = normalized,
                textBeforeCursor = textBeforeCursor,
                textAfterCursor = textAfterCursor,
            )
            if (action != null) {
                actions.add(action)
                clausesCommitted++
                lastClause = normalized.ifEmpty { event.replaceText.trim() }
            }
        } else if (normalized.isNotEmpty()) {
            val formatted = TextCommitFormatter.formatClauseForCommit(
                textBeforeCursor = textBeforeCursor,
                clauseText = normalized,
                textAfterCursor = textAfterCursor,
                trustServerCasing = serverCursorContextAware,
            )
            if (formatted.isNotEmpty()) {
                actions.add(SessionAction.CommitText(formatted))
                recordUndoForCommit(formatted)
                clausesCommitted++
                lastClause = normalized
            }
        }

        activeItemId = null
        committedRawForItem = ""
        retroactiveAppliedForItem = false
        hasUnfinalizedSpeech = false
        if (clausesCommitted > clausesBefore) {
            reconnectAttemptsRemaining = maxMidSessionReconnects
        }

        when (val current = state) {
            is SessionState.Listening -> {
                state = current.copy(
                    clausesCommitted = clausesCommitted,
                    lastClause = lastClause,
                    canUndoLastClause = hasUndoableClause,
                    canRedoLastClause = hasRedoableClause,
                )
            }
            is SessionState.Stopping -> {
                actions.addAll(completeStopTransition())
            }
            else -> Unit
        }

        return actions
    }

    private fun planRetroactiveOrFallback(
        deleteSuffix: String,
        deletePrefix: String,
        replaceText: String,
        fallbackText: String,
        textBeforeCursor: CharSequence?,
        textAfterCursor: CharSequence?,
    ): SessionAction? {
        val beforeStr = textBeforeCursor?.toString().orEmpty()
        val afterStr = textAfterCursor?.toString().orEmpty()
        val afterMatches = deletePrefix.isEmpty() || afterStr.startsWith(deletePrefix)

        if (afterMatches) {
            if (deleteSuffix.isEmpty() || beforeStr.endsWith(deleteSuffix)) {
                val effectiveText = if (!serverCursorContextAware && deletePrefix.isEmpty()) {
                    TextCommitFormatter.adaptReplacementForRightSeam(replaceText, afterStr)
                } else {
                    replaceText
                }
                recordUndoForReplace(effectiveText, deleteSuffix + deletePrefix)
                return SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = deleteSuffix.length,
                    deleteAfterCount = deletePrefix.length,
                    text = effectiveText,
                    fallbackText = fallbackText,
                )
            }

            if (!serverCursorContextAware && deletePrefix.isEmpty() && deleteSuffix.endsWith('.')) {
                val withoutDot = deleteSuffix.dropLast(1)
                val adaptedSuffix = when {
                    withoutDot.isNotEmpty() && beforeStr.endsWith("$withoutDot ") -> "$withoutDot "
                    withoutDot.isNotEmpty() && beforeStr.endsWith(withoutDot) -> withoutDot
                    else -> null
                }
                if (adaptedSuffix != null) {
                    val effectiveText = TextCommitFormatter.adaptReplacementForRightSeam(replaceText, afterStr)
                    recordUndoForReplace(effectiveText, adaptedSuffix)
                    return SessionAction.ReplaceAroundCursor(
                        deleteBeforeCount = adaptedSuffix.length,
                        deleteAfterCount = 0,
                        text = effectiveText,
                        fallbackText = fallbackText,
                    )
                }
            }
        }

        val formatted = TextCommitFormatter.formatClauseForCommit(
            textBeforeCursor = textBeforeCursor,
            clauseText = fallbackText,
            textAfterCursor = textAfterCursor,
            trustServerCasing = serverCursorContextAware,
        )
        if (formatted.isEmpty()) return null
        recordUndoForCommit(formatted)
        return SessionAction.CommitText(formatted)
    }

    private fun recordUndoForCommit(committed: String) {
        pendingUndo = if (committed.isNotEmpty()) ClauseEdit(committed = committed) else null
        pendingRedo = null
    }

    private fun appendToUndoCommit(extra: String) {
        if (extra.isEmpty()) return
        pendingRedo = null
        pendingUndo = pendingUndo?.let { it.copy(committed = it.committed + extra) }
            ?: ClauseEdit(committed = extra)
    }

    private fun recordUndoForReplace(effectiveText: String, restoredText: String) {
        val edit = ClauseEdit(committed = effectiveText, replaced = restoredText)
        pendingUndo = if (edit.isNonEmpty) edit else null
        pendingRedo = null
    }

    private fun handleError(message: String): List<SessionAction> {
        val wasStopping = state is SessionState.Stopping
        val wasRecording = state is SessionState.Connecting || state is SessionState.Listening
        val wasOpen = wasRecording || wasStopping
        if (!wasOpen) return emptyList()
        earlyAudioQueue.clear()
        commitAfterConnect = false
        pauseAfterStopping = false
        hasConnectedOnce = false
        reconnectAttemptsRemaining = 0
        audioLevel = 0f
        state = SessionState.Failed(
            message = message.ifBlank { "Server reported a transcription error." },
            model = activeSettings.model,
            kind = FailureKind.ServerError,
        )
        val actions = mutableListOf<SessionAction>()
        if (wasStopping) actions.add(SessionAction.CancelStopTimeout)
        if (wasRecording) actions.add(SessionAction.StopMic)
        actions.add(SessionAction.CloseSocket)
        return actions
    }

    private fun enterStoppingOrFinishImmediately(): List<SessionAction> {
        if (!hasUnfinalizedSpeech && activeItemId == null && clausesCommitted > 0) {
            finishToIdle()
            return listOf(
                SessionAction.StopMic,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            )
        }
        return enterStopping()
    }

    private fun enterStopping(): List<SessionAction> {
        audioLevel = 0f
        state = SessionState.Stopping(
            model = activeSettings.model,
            clausesCommitted = clausesCommitted,
            lastClause = lastClause,
        )
        return listOf(
            SessionAction.StopMic,
            SessionAction.SendText(RealtimeWire.encodeCommit()),
            SessionAction.ScheduleStopTimeout,
        )
    }

    private fun completeStopTransition(): List<SessionAction> {
        val shouldPause = pauseAfterStopping
        pauseAfterStopping = false
        commitAfterConnect = false
        earlyAudioQueue.clear()
        return if (shouldPause) {
            transitionToPaused()
            listOf(SessionAction.CancelStopTimeout, SessionAction.CloseSocket)
        } else {
            finishToIdle()
            listOf(
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            )
        }
    }

    private fun transitionToPaused() {
        earlyAudioQueue.clear()
        commitAfterConnect = false
        pauseAfterStopping = false
        hasConnectedOnce = false
        reconnectAttemptsRemaining = 0
        audioLevel = 0f
        hasHeardSpeech = false
        hasUnfinalizedSpeech = false
        continuousSilenceMs = 0L
        activeItemId = null
        committedRawForItem = ""
        retroactiveAppliedForItem = false
        state = SessionState.Paused(
            model = activeSettings.model,
            clausesCommitted = clausesCommitted,
            lastClause = lastClause,
            canUndoLastClause = hasUndoableClause,
            canRedoLastClause = hasRedoableClause,
        )
    }

    private fun syncUndoFlags() {
        when (val current = state) {
            is SessionState.Listening -> {
                state = current.copy(
                    canUndoLastClause = hasUndoableClause,
                    canRedoLastClause = hasRedoableClause,
                )
            }
            is SessionState.Paused -> {
                state = current.copy(
                    canUndoLastClause = hasUndoableClause,
                    canRedoLastClause = hasRedoableClause,
                )
            }
            else -> Unit
        }
    }

    private fun updateActiveClauseView(preview: String) {
        lastClause = preview
        val current = state
        if (current is SessionState.Listening) {
            state = current.copy(
                lastClause = lastClause,
                canUndoLastClause = hasUndoableClause,
                canRedoLastClause = hasRedoableClause,
            )
        }
    }

    private fun finishToIdle() {
        resetCounters()
        state = SessionState.Idle
    }

    private fun resetCounters() {
        earlyAudioQueue.clear()
        audioLevel = 0f
        clausesCommitted = 0
        lastClause = ""
        activeItemId = null
        committedRawForItem = ""
        retroactiveAppliedForItem = false
        pendingUndo = null
        pendingRedo = null
        hasHeardSpeech = false
        hasUnfinalizedSpeech = false
        continuousSilenceMs = 0L
        commitAfterConnect = false
        pauseAfterStopping = false
        hasConnectedOnce = false
        reconnectAttemptsRemaining = 0
    }
}
