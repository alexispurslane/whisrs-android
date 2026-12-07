package dev.alexispurslane.whisrs.core

sealed interface SessionState {
    data object Idle : SessionState
    data class Connecting(val model: String, val audioLevel: Float = 0f) : SessionState
    data class Listening(
        val model: String,
        val audioLevel: Float,
        val clausesCommitted: Int,
        val lastClause: String,
        val canUndoLastClause: Boolean,
    ) : SessionState
    data class Stopping(
        val model: String,
        val clausesCommitted: Int,
        val lastClause: String,
    ) : SessionState
    data class Failed(val message: String, val model: String) : SessionState
}

sealed interface SessionAction {
    data class OpenSocket(val url: String) : SessionAction
    data class SendText(val json: String) : SessionAction
    data object CloseSocket : SessionAction
    data object StartMic : SessionAction
    data object StopMic : SessionAction
    data class CommitText(val text: String) : SessionAction
    data class DeleteBeforeCursor(val charCount: Int) : SessionAction
    data object ReturnToPreviousIme : SessionAction
}

/**
 * Pure state machine owning one Realtime voice dictation session.
 *
 * Invariants verified by [checkInvariants]:
 * 1. `earlyAudioQueue` is empty unless [state] is [SessionState.Connecting].
 * 2. `earlyAudioQueue.size <= maxBufferedChunks`.
 * 3. `clausesCommitted >= 0` and `lastCommittedCharCount >= 0`.
 * 4. Whenever [state] is [SessionState.Listening], `canUndoLastClause == (lastCommittedCharCount > 0)`
 *    and `audioLevel` is within `0f..1f`.
 * 5. `continuousSilenceMs >= 0` and `continuousSilenceMs == 0` while `hasHeardSpeech` is false.
 */
class DictationSession(
    private val settings: ServerSettings,
    private val maxBufferedChunks: Int = 50,
) {
    init {
        require(maxBufferedChunks > 0) { "maxBufferedChunks must be positive" }
    }

    var state: SessionState = SessionState.Idle
        private set

    private var activeSettings: ServerSettings = settings
    private val earlyAudioQueue = ArrayDeque<ByteArray>()
    private var clausesCommitted = 0
    private var lastClause = ""
    private var activeItemId: String? = null
    private var committedRawForItem = ""
    private var lastCommittedCharCount = 0
    private var hasHeardSpeech = false
    private var continuousSilenceMs = 0L

    /** Validates settings, starts mic capture immediately, and requests a WebSocket connection. */
    fun start(): List<SessionAction> {
        resetCounters()
        return when (val checked = validateSettings(settings)) {
            is ValidationResult.Invalid -> {
                state = SessionState.Failed(checked.message, settings.model.trim().ifEmpty { DEFAULT_MODEL })
                emptyList()
            }
            is ValidationResult.Valid -> {
                activeSettings = checked.normalized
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
        if (state !is SessionState.Connecting) return emptyList()
        return listOf(SessionAction.SendText(RealtimeWire.encodeSessionUpdate(activeSettings.model)))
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

        return when (val current = state) {
            is SessionState.Connecting -> {
                val copy = pcm16Le.copyOf(boundedLength)
                while (earlyAudioQueue.size >= maxBufferedChunks) {
                    earlyAudioQueue.removeFirst()
                }
                earlyAudioQueue.addLast(copy)
                state = current.copy(audioLevel = visualLevel)
                emptyList()
            }
            is SessionState.Listening -> {
                val actions = mutableListOf<SessionAction>(
                    SessionAction.SendText(RealtimeWire.encodeAudioAppend(pcm16Le, boundedLength))
                )
                state = current.copy(audioLevel = visualLevel)

                if (rms >= AudioMeter.SPEECH_RMS_THRESHOLD) {
                    hasHeardSpeech = true
                    continuousSilenceMs = 0L
                } else if (hasHeardSpeech && chunkDurationMs > 0L) {
                    continuousSilenceMs += chunkDurationMs
                }

                val limitMs = activeSettings.autoStopSilenceMs
                if (limitMs > 0L && hasHeardSpeech && continuousSilenceMs >= limitMs) {
                    actions.addAll(enterStopping())
                }
                actions
            }
            else -> emptyList()
        }
    }

    /** Handles one incoming JSON text frame from `fluidaudio-realtime-server`. */
    fun onServerMessage(rawJson: String, textBeforeCursor: CharSequence?): List<SessionAction> {
        return when (val event = RealtimeWire.decodeServerEvent(rawJson)) {
            is ServerEvent.SessionUpdated -> handleSessionUpdated()
            is ServerEvent.TranscriptionDelta -> handleDelta(event, textBeforeCursor)
            is ServerEvent.TranscriptionCompleted -> handleCompleted(event, textBeforeCursor)
            is ServerEvent.Error -> handleError(event.message)
            is ServerEvent.Ignored -> emptyList()
        }
    }

    /** Handles transport failure or unexpected socket close. Fails fast unless already stopping. */
    fun onSocketFailure(reason: String): List<SessionAction> {
        return when (state) {
            is SessionState.Idle, is SessionState.Failed -> emptyList()
            is SessionState.Stopping -> {
                finishToIdle()
                listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme)
            }
            is SessionState.Connecting, is SessionState.Listening -> {
                earlyAudioQueue.clear()
                state = SessionState.Failed(
                    message = reason.ifBlank { "Connection to Mac Studio closed unexpectedly." },
                    model = activeSettings.model,
                )
                listOf(SessionAction.StopMic, SessionAction.CloseSocket)
            }
        }
    }

    /**
     * Stops dictation. While listening, sends `input_audio_buffer.commit` and waits briefly for the
     * trailing clause; tapping stop a second time exits immediately.
     */
    fun onStopRequested(): List<SessionAction> {
        return when (state) {
            is SessionState.Connecting -> {
                finishToIdle()
                listOf(SessionAction.StopMic, SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme)
            }
            is SessionState.Listening -> enterStopping()
            is SessionState.Stopping -> {
                finishToIdle()
                listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme)
            }
            is SessionState.Failed, is SessionState.Idle -> {
                finishToIdle()
                listOf(SessionAction.ReturnToPreviousIme)
            }
        }
    }

    /** Force-completes a pending stop if the server does not answer within the stop grace period. */
    fun onStopTimeout(): List<SessionAction> {
        if (state !is SessionState.Stopping) return emptyList()
        finishToIdle()
        return listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme)
    }

    /** Deletes the exact characters inserted by the most recent clause while listening. */
    fun onUndoLastClause(): List<SessionAction> {
        val current = state as? SessionState.Listening ?: return emptyList()
        if (lastCommittedCharCount <= 0) return emptyList()
        val count = lastCommittedCharCount
        lastCommittedCharCount = 0
        state = current.copy(canUndoLastClause = false)
        return listOf(SessionAction.DeleteBeforeCursor(count))
    }

    /** Cancels everything cleanly and returns control to the previous keyboard. */
    fun onCancelAndReturn(): List<SessionAction> {
        val wasOpen = state is SessionState.Connecting || state is SessionState.Listening || state is SessionState.Stopping
        val wasRecording = state is SessionState.Connecting || state is SessionState.Listening
        finishToIdle()
        val actions = mutableListOf<SessionAction>()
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
        if (state !is SessionState.Connecting) {
            check(earlyAudioQueue.isEmpty()) {
                "earlyAudioQueue must be empty in state $state"
            }
        }
        check(clausesCommitted >= 0) { "clausesCommitted must be non-negative" }
        check(lastCommittedCharCount >= 0) { "lastCommittedCharCount must be non-negative" }
        check(continuousSilenceMs >= 0L) { "continuousSilenceMs must be non-negative" }
        if (!hasHeardSpeech) {
            check(continuousSilenceMs == 0L) { "continuousSilenceMs must stay 0 before speech" }
        }
        when (val current = state) {
            is SessionState.Connecting -> check(current.audioLevel in 0f..1f)
            is SessionState.Listening -> {
                check(current.audioLevel in 0f..1f)
                check(current.clausesCommitted == clausesCommitted)
                check(current.canUndoLastClause == (lastCommittedCharCount > 0))
            }
            is SessionState.Stopping -> check(current.clausesCommitted == clausesCommitted)
            is SessionState.Idle, is SessionState.Failed -> Unit
        }
    }

    private fun handleSessionUpdated(): List<SessionAction> {
        val current = state as? SessionState.Connecting ?: return emptyList()
        val flushed = mutableListOf<SessionAction>()
        while (earlyAudioQueue.isNotEmpty()) {
            val chunk = earlyAudioQueue.removeFirst()
            flushed.add(SessionAction.SendText(RealtimeWire.encodeAudioAppend(chunk)))
        }
        state = SessionState.Listening(
            model = activeSettings.model,
            audioLevel = current.audioLevel,
            clausesCommitted = clausesCommitted,
            lastClause = lastClause,
            canUndoLastClause = lastCommittedCharCount > 0,
        )
        return flushed
    }

    private fun handleDelta(
        event: ServerEvent.TranscriptionDelta,
        textBeforeCursor: CharSequence?,
    ): List<SessionAction> {
        if (state !is SessionState.Listening && state !is SessionState.Stopping) return emptyList()
        if (event.delta.isEmpty()) return emptyList()

        val commitText = if (activeItemId != event.itemId) {
            val formatted = TextCommitFormatter.formatClauseForCommit(textBeforeCursor, event.delta)
            if (formatted.isEmpty()) return emptyList()
            activeItemId = event.itemId
            committedRawForItem = event.delta.trim()
            lastCommittedCharCount = formatted.length
            formatted
        } else {
            committedRawForItem += event.delta
            lastCommittedCharCount += event.delta.length
            event.delta
        }

        updateActiveClauseView(committedRawForItem)
        return listOf(SessionAction.CommitText(commitText))
    }

    private fun handleCompleted(
        event: ServerEvent.TranscriptionCompleted,
        textBeforeCursor: CharSequence?,
    ): List<SessionAction> {
        if (state !is SessionState.Listening && state !is SessionState.Stopping) return emptyList()

        val normalized = event.transcript.trim()
        val actions = mutableListOf<SessionAction>()

        if (activeItemId == event.itemId) {
            val suffix = TextCommitFormatter.incrementalSuffix(committedRawForItem, normalized)
            if (suffix.isNotEmpty()) {
                actions.add(SessionAction.CommitText(suffix))
                lastCommittedCharCount += suffix.length
            }
            if (normalized.isNotEmpty() || committedRawForItem.isNotEmpty()) {
                clausesCommitted++
                lastClause = normalized.ifEmpty { committedRawForItem }
            }
        } else if (normalized.isNotEmpty()) {
            val formatted = TextCommitFormatter.formatClauseForCommit(textBeforeCursor, normalized)
            if (formatted.isNotEmpty()) {
                actions.add(SessionAction.CommitText(formatted))
                lastCommittedCharCount = formatted.length
                clausesCommitted++
                lastClause = normalized
            }
        }

        activeItemId = null
        committedRawForItem = ""

        when (val current = state) {
            is SessionState.Listening -> {
                state = current.copy(
                    clausesCommitted = clausesCommitted,
                    lastClause = lastClause,
                    canUndoLastClause = lastCommittedCharCount > 0,
                )
            }
            is SessionState.Stopping -> {
                finishToIdle()
                actions.add(SessionAction.CloseSocket)
                actions.add(SessionAction.ReturnToPreviousIme)
            }
            else -> Unit
        }

        return actions
    }

    private fun handleError(message: String): List<SessionAction> {
        val wasRecording = state is SessionState.Connecting || state is SessionState.Listening
        val wasOpen = wasRecording || state is SessionState.Stopping
        if (!wasOpen) return emptyList()
        earlyAudioQueue.clear()
        state = SessionState.Failed(message = message, model = activeSettings.model)
        val actions = mutableListOf<SessionAction>()
        if (wasRecording) actions.add(SessionAction.StopMic)
        actions.add(SessionAction.CloseSocket)
        return actions
    }

    private fun enterStopping(): List<SessionAction> {
        state = SessionState.Stopping(
            model = activeSettings.model,
            clausesCommitted = clausesCommitted,
            lastClause = lastClause,
        )
        return listOf(
            SessionAction.StopMic,
            SessionAction.SendText(RealtimeWire.encodeCommit()),
        )
    }

    private fun updateActiveClauseView(preview: String) {
        lastClause = preview
        val current = state
        if (current is SessionState.Listening) {
            state = current.copy(
                lastClause = lastClause,
                canUndoLastClause = lastCommittedCharCount > 0,
            )
        }
    }

    private fun finishToIdle() {
        resetCounters()
        state = SessionState.Idle
    }

    private fun resetCounters() {
        earlyAudioQueue.clear()
        clausesCommitted = 0
        lastClause = ""
        activeItemId = null
        committedRawForItem = ""
        lastCommittedCharCount = 0
        hasHeardSpeech = false
        continuousSilenceMs = 0L
    }
}
