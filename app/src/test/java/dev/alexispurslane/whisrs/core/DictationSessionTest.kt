package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class DictationSessionTest {

    private fun speechChunk(amplitude: Short = 6000, samples: Int = 1600): ByteArray {
        val buf = ByteBuffer.allocate(samples * 2).order(ByteOrder.LITTLE_ENDIAN)
        repeat(samples) { buf.putShort(amplitude) }
        return buf.array()
    }

    private fun silenceChunk(samples: Int = 1600): ByteArray = ByteArray(samples * 2)

    @Test
    fun startOpensSocketAndStartsMicImmediately() {
        val session = DictationSession(ServerSettings())
        val actions = session.start()

        assertTrue(session.state is SessionState.Connecting)
        assertEquals(
            listOf(
                SessionAction.StartMic,
                SessionAction.OpenSocket(DEFAULT_SERVER_URL),
            ),
            actions,
        )
        session.checkInvariants()
    }

    @Test
    fun startWithInvalidSettingsFailsWithoutOpeningSocket() {
        val session = DictationSession(ServerSettings(url = "http://invalid"))
        val actions = session.start()

        assertTrue(session.state is SessionState.Failed)
        assertEquals(emptyList<SessionAction>(), actions)
        session.checkInvariants()
    }

    @Test
    fun buffersEarlyAudioUntilSessionUpdatedThenFlushesInOrder() {
        val session = DictationSession(ServerSettings(), maxBufferedChunks = 2)
        session.start()

        val c1 = byteArrayOf(1, 0, 1, 0)
        val c2 = byteArrayOf(2, 0, 2, 0)
        val c3 = byteArrayOf(3, 0, 3, 0)

        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(c1, c1.size, 100))
        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(c2, c2.size, 100))
        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(c3, c3.size, 100))

        val openActions = session.onSocketOpened()
        assertEquals(listOf(SessionAction.SendText(RealtimeWire.encodeSessionUpdate("sov-transcribe-1"))), openActions)

        val flushActions = session.onServerMessage("""{"type":"session.updated"}""", "")
        assertTrue(session.state is SessionState.Listening)
        assertEquals(
            listOf(
                SessionAction.SendText(RealtimeWire.encodeAudioAppend(c2)),
                SessionAction.SendText(RealtimeWire.encodeAudioAppend(c3)),
            ),
            flushActions,
        )
        session.checkInvariants()
    }

    @Test
    fun commitsClauseOnceWhenServerSendsDeltaFollowedByIdenticalCompleted() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        val deltaActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":"Hello from Pixel."}""",
            textBeforeCursor = "",
        )
        assertEquals(listOf(SessionAction.CommitText("Hello from Pixel.")), deltaActions)

        val completedActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Hello from Pixel."}""",
            textBeforeCursor = "Hello from Pixel.",
        )
        assertEquals(emptyList<SessionAction>(), completedActions)

        val listening = session.state as SessionState.Listening
        assertEquals(1, listening.clausesCommitted)
        assertEquals("Hello from Pixel.", listening.lastClause)
        assertTrue(listening.canUndoLastClause)
        session.checkInvariants()
    }

    @Test
    fun insertsSpaceBetweenConsecutiveClausesAndSupportsUndoOfLastClause() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"First clause."}""",
            textBeforeCursor = "",
        )
        val secondActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Second clause."}""",
            textBeforeCursor = "First clause.",
        )
        assertEquals(listOf(SessionAction.CommitText(" Second clause.")), secondActions)

        val undoActions = session.onUndoLastClause()
        assertEquals(listOf(SessionAction.DeleteBeforeCursor(" Second clause.".length)), undoActions)
        assertFalse((session.state as SessionState.Listening).canUndoLastClause)
        assertEquals(emptyList<SessionAction>(), session.onUndoLastClause())
        session.checkInvariants()
    }

    @Test
    fun streamsIncrementalDeltasForNemotronWithoutExtraSpaces() {
        val session = DictationSession(ServerSettings(model = "nemotron-en"))
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        val d1 = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":"Hello"}""",
            textBeforeCursor = "Intro.",
        )
        assertEquals(listOf(SessionAction.CommitText(" Hello")), d1)

        val d2 = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":" world"}""",
            textBeforeCursor = "Intro. Hello",
        )
        assertEquals(listOf(SessionAction.CommitText(" world")), d2)

        val done = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Hello world."}""",
            textBeforeCursor = "Intro. Hello world",
        )
        assertEquals(listOf(SessionAction.CommitText(".")), done)
        session.checkInvariants()
    }

    @Test
    fun stopSendsCommitWaitsForFinalClauseThenClosesAndReturnsToFuto() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        val stopActions = session.onStopRequested()
        assertTrue(session.state is SessionState.Stopping)
        assertEquals(
            listOf(
                SessionAction.StopMic,
                SessionAction.SendText(RealtimeWire.encodeCommit()),
            ),
            stopActions,
        )

        val finalActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Last words."}""",
            textBeforeCursor = "",
        )
        assertEquals(SessionState.Idle, session.state)
        assertEquals(
            listOf(
                SessionAction.CommitText("Last words."),
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
            finalActions,
        )
        session.checkInvariants()
    }

    @Test
    fun stopTimeoutClosesAndReturnsEvenIfServerNeverResponds() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onStopRequested()

        val timeoutActions = session.onStopTimeout()
        assertEquals(SessionState.Idle, session.state)
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            timeoutActions,
        )
        session.checkInvariants()
    }

    @Test
    fun socketFailureWhileConnectingOrListeningFailsFastAndStopsMic() {
        val session = DictationSession(ServerSettings())
        session.start()

        val actions = session.onSocketFailure("Failed to connect to Mac Studio")
        assertEquals(
            SessionState.Failed("Failed to connect to Mac Studio", "sov-transcribe-1"),
            session.state,
        )
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), actions)
        session.checkInvariants()
    }

    @Test
    fun autoStopTriggersOnlyAfterSpeechFollowedByConfiguredSilence() {
        val session = DictationSession(ServerSettings(autoStopSilenceMs = 1000L))
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // Leading silence before the user starts talking must not auto-stop.
        repeat(15) {
            val actions = session.onAudioChunk(silenceChunk(), 3200, 100L)
            assertTrue(session.state is SessionState.Listening)
            assertEquals(1, actions.size)
        }

        // User speaks, then pauses for 1000 ms.
        session.onAudioChunk(speechChunk(), 3200, 100L)
        repeat(9) {
            session.onAudioChunk(silenceChunk(), 3200, 100L)
            assertTrue(session.state is SessionState.Listening)
        }
        val triggerActions = session.onAudioChunk(silenceChunk(), 3200, 100L)
        assertTrue(session.state is SessionState.Stopping)
        assertTrue(triggerActions.contains(SessionAction.StopMic))
        assertTrue(triggerActions.contains(SessionAction.SendText(RealtimeWire.encodeCommit())))
        session.checkInvariants()
    }

    @Test
    fun stopWhileConnectingCancelsImmediatelyAndSecondStopInStoppingForceExits() {
        val connectingSession = DictationSession(ServerSettings())
        connectingSession.start()
        assertEquals(
            listOf(SessionAction.StopMic, SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            connectingSession.onStopRequested(),
        )
        assertEquals(SessionState.Idle, connectingSession.state)

        val stoppingSession = DictationSession(ServerSettings())
        stoppingSession.start()
        stoppingSession.onSocketOpened()
        stoppingSession.onServerMessage("""{"type":"session.updated"}""", "")
        stoppingSession.onStopRequested()
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            stoppingSession.onStopRequested(),
        )
        assertEquals(SessionState.Idle, stoppingSession.state)
        assertEquals(listOf(SessionAction.ReturnToPreviousIme), stoppingSession.onStopRequested())
    }

    @Test
    fun serverErrorAndSocketFailureTransitionsRespectActiveState() {
        val session = DictationSession(ServerSettings())
        assertEquals(emptyList<SessionAction>(), session.onSocketFailure("ignored in idle"))
        assertEquals(emptyList<SessionAction>(), session.onServerMessage("""{"type":"error","error":{"message":"ignored"}}""", ""))
        assertEquals(emptyList<SessionAction>(), session.onStopTimeout())
        assertEquals(emptyList<SessionAction>(), session.onUndoLastClause())
        assertEquals(emptyList<SessionAction>(), session.onSocketOpened())

        session.start()
        val errActions = session.onServerMessage("""{"type":"error","error":{"message":"Model failed"}}""", "")
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), errActions)
        assertEquals(SessionState.Failed("Model failed", "sov-transcribe-1"), session.state)
        assertEquals(emptyList<SessionAction>(), session.onSocketFailure("duplicate"))

        // Socket failure while already stopping returns cleanly without showing Failed.
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onStopRequested()
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            session.onSocketFailure("EOF during stop"),
        )
        assertEquals(SessionState.Idle, session.state)
        session.checkInvariants()
    }

    @Test
    fun cancelAndReturnCleansUpResourcesFromEveryState() {
        val idleSession = DictationSession(ServerSettings())
        assertEquals(listOf(SessionAction.ReturnToPreviousIme), idleSession.onCancelAndReturn())

        val listeningSession = DictationSession(ServerSettings())
        listeningSession.start()
        listeningSession.onSocketOpened()
        listeningSession.onServerMessage("""{"type":"session.updated"}""", "")
        assertEquals(
            listOf(SessionAction.StopMic, SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            listeningSession.onCancelAndReturn(),
        )
        assertEquals(SessionState.Idle, listeningSession.state)

        val stoppingSession = DictationSession(ServerSettings())
        stoppingSession.start()
        stoppingSession.onSocketOpened()
        stoppingSession.onServerMessage("""{"type":"session.updated"}""", "")
        stoppingSession.onStopRequested()
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.ReturnToPreviousIme),
            stoppingSession.onCancelAndReturn(),
        )
        assertEquals(SessionState.Idle, stoppingSession.state)
    }

    @Test
    fun ignoresEmptyAudioChunksAndBlankTranscripts() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(ByteArray(4), 0, 100L))
        assertEquals(
            emptyList<SessionAction>(),
            session.onServerMessage("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":"   "}""", ""),
        )
        assertEquals(
            emptyList<SessionAction>(),
            session.onServerMessage("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"   "}""", ""),
        )
        assertEquals(
            emptyList<SessionAction>(),
            session.onServerMessage("""{"type":"input_audio_buffer.cleared"}""", ""),
        )
        assertEquals(0, (session.state as SessionState.Listening).clausesCommitted)
        session.checkInvariants()
    }

    @Test
    fun appliesRetroactiveSuffixEditWhenCursorMatchesAndRestoresItOnUndo() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // Clause 1
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":"when you can afford to train them."}""",
            textBeforeCursor = "",
        )
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"when you can afford to train them."}""",
            textBeforeCursor = "when you can afford to train them.",
        )

        // Clause 2 retroactively replaces "them." with "them, although that doesn't include"
        val deltaActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-2","delta":"although that doesn't include","delete_suffix":"them.","replace_text":"them, although that doesn't include"}""",
            textBeforeCursor = "when you can afford to train them.",
        )
        assertEquals(
            listOf(
                SessionAction.ReplaceBeforeCursor(
                    deleteCharCount = "them.".length,
                    text = "them, although that doesn't include",
                )
            ),
            deltaActions,
        )

        // Matching completed for item-2 must NOT re-apply or duplicate anything.
        val completedActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"although that doesn't include","delete_suffix":"them.","replace_text":"them, although that doesn't include"}""",
            textBeforeCursor = "when you can afford to train them, although that doesn't include",
        )
        assertEquals(emptyList<SessionAction>(), completedActions)

        val listening = session.state as SessionState.Listening
        assertEquals(2, listening.clausesCommitted)
        assertTrue(listening.canUndoLastClause)

        // Undo removes the inserted replacement AND restores the deleted "them." suffix!
        val undoActions = session.onUndoLastClause()
        assertEquals(
            listOf(
                SessionAction.ReplaceBeforeCursor(
                    deleteCharCount = "them, although that doesn't include".length,
                    text = "them.",
                )
            ),
            undoActions,
        )
        assertFalse((session.state as SessionState.Listening).canUndoLastClause)
        session.checkInvariants()
    }

    @Test
    fun fallsBackToCleanAppendWhenCursorMovedAwayFromDeleteSuffix() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // User tapped into a different paragraph so textBeforeCursor does NOT end with "them."
        val deltaActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-2","delta":"although that doesn't include","delete_suffix":"them.","replace_text":"them, although that doesn't include"}""",
            textBeforeCursor = "Different line here.",
        )
        assertEquals(
            listOf(SessionAction.CommitText(" although that doesn't include")),
            deltaActions,
        )
        val completedActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"although that doesn't include","delete_suffix":"them.","replace_text":"them, although that doesn't include"}""",
            textBeforeCursor = "Different line here. although that doesn't include",
        )
        assertEquals(emptyList<SessionAction>(), completedActions)
        session.checkInvariants()
    }

    @Test
    fun handlesRetroactiveCompletedWithoutPriorDeltaAndPureDeletion() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        val completedOnly = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"But that's why","delete_suffix":"but","replace_text":"But that's why"}""",
            textBeforeCursor = "too long. but",
        )
        assertEquals(
            listOf(SessionAction.ReplaceBeforeCursor(deleteCharCount = 3, text = "But that's why")),
            completedOnly,
        )

        // Pure retroactive deletion (empty fallback delta, non-empty delete_suffix)
        val pureDelete = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-3","delta":"","delete_suffix":"why","replace_text":""}""",
            textBeforeCursor = "too long. But that's why",
        )
        assertEquals(
            listOf(SessionAction.ReplaceBeforeCursor(deleteCharCount = 3, text = "")),
            pureDelete,
        )
        session.checkInvariants()
    }

    @Test
    fun seededChaoticSoakMaintainsAllInvariantsOverTenThousandTransitions() {
        val seed = 20261207L
        val rng = java.util.Random(seed)
        val session = DictationSession(
            ServerSettings(autoStopSilenceMs = 2000L),
            maxBufferedChunks = 5,
        )
        val speech = speechChunk(amplitude = 5000, samples = 160)
        val silence = silenceChunk(samples = 160)
        var itemCounter = 1
        var cursorText = ""

        try {
            for (step in 0 until 10_000) {
                val actions = when (rng.nextInt(13)) {
                    0 -> session.start()
                    1 -> session.onSocketOpened()
                    2 -> session.onAudioChunk(speech, speech.size, 100L)
                    3 -> session.onAudioChunk(silence, silence.size, 100L)
                    4 -> session.onServerMessage("""{"type":"session.updated"}""", cursorText)
                    5 -> session.onServerMessage(
                        """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-$itemCounter","delta":"word"}""",
                        cursorText,
                    )
                    6 -> {
                        val id = "item-${itemCounter++}"
                        session.onServerMessage(
                            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"$id","transcript":"word done."}""",
                            cursorText,
                        )
                    }
                    7 -> session.onServerMessage("""{"type":"error","error":{"message":"fault"}}""", cursorText)
                    8 -> session.onSocketFailure("network drop")
                    9 -> session.onStopRequested()
                    10 -> session.onStopTimeout()
                    11 -> {
                        val id = "item-${itemCounter++}"
                        session.onServerMessage(
                            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"$id","delta":"next","delete_suffix":"done.","replace_text":"done, next"}""",
                            cursorText,
                        )
                    }
                    else -> if (rng.nextBoolean()) session.onUndoLastClause() else session.onCancelAndReturn()
                }
                for (action in actions) {
                    when (action) {
                        is SessionAction.CommitText -> cursorText = (cursorText + action.text).takeLast(64)
                        is SessionAction.DeleteBeforeCursor -> {
                            cursorText = cursorText.dropLast(minOf(action.charCount, cursorText.length))
                        }
                        is SessionAction.ReplaceBeforeCursor -> {
                            cursorText = (cursorText.dropLast(minOf(action.deleteCharCount, cursorText.length)) + action.text).takeLast(64)
                        }
                        else -> Unit
                    }
                }
                session.checkInvariants()
            }
        } catch (t: Throwable) {
            throw AssertionError("Chaotic soak failed with seed=$seed", t)
        }
    }
}
