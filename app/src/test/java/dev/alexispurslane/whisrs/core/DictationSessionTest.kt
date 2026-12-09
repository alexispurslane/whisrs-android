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
        assertEquals(listOf(SessionAction.SendText(RealtimeWire.encodeSessionUpdate(DEFAULT_MODEL))), openActions)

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
                SessionAction.ScheduleStopTimeout,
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
                SessionAction.CancelStopTimeout,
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
            listOf(
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
            timeoutActions,
        )
        session.checkInvariants()
    }

    @Test
    fun socketFailureWhileConnectingOrListeningFailsFastAndStopsMic() {
        val session = DictationSession(ServerSettings())
        session.start()

        val actions = session.onSocketFailure("")
        assertEquals(
            SessionState.Failed(
                message = "Connection to transcription server dropped.",
                model = DEFAULT_MODEL,
                kind = FailureKind.Offline,
            ),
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
        assertTrue(triggerActions.contains(SessionAction.ScheduleStopTimeout))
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
            listOf(
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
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
        assertEquals(
            SessionState.Failed("Model failed", DEFAULT_MODEL, kind = FailureKind.ServerError),
            session.state,
        )
        assertEquals(emptyList<SessionAction>(), session.onSocketFailure("duplicate"))

        // Socket failure while already stopping returns cleanly without showing Failed.
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onStopRequested()
        assertEquals(
            listOf(
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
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
            listOf(
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
            stoppingSession.onCancelAndReturn(),
        )
        assertEquals(SessionState.Idle, stoppingSession.state)
    }

    @Test
    fun clearUndoInvalidatesPendingClauseUndo() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Hello."}""",
            textBeforeCursor = "",
        )
        assertTrue((session.state as SessionState.Listening).canUndoLastClause)

        session.clearUndo()
        assertFalse((session.state as SessionState.Listening).canUndoLastClause)
        assertEquals(emptyList<SessionAction>(), session.onUndoLastClause())
        session.checkInvariants()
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
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = "them.".length,
                    deleteAfterCount = 0,
                    text = "them, although that doesn't include",
                    fallbackText = "although that doesn't include",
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
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = "them, although that doesn't include".length,
                    deleteAfterCount = 0,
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
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = 3,
                    deleteAfterCount = 0,
                    text = "But that's why",
                    fallbackText = "But that's why",
                )
            ),
            completedOnly,
        )

        // Pure retroactive deletion (empty fallback delta, non-empty delete_suffix)
        val pureDelete = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-3","delta":"","delete_suffix":"why","replace_text":""}""",
            textBeforeCursor = "too long. But that's why",
        )
        assertEquals(
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = 3,
                    deleteAfterCount = 0,
                    text = "",
                    fallbackText = "",
                )
            ),
            pureDelete,
        )
        session.checkInvariants()
    }

    @Test
    fun sendsCursorContextAppliesBidirectionalEditAndUndoesBothSides() {
        val ctx = CursorContext(before = "I went to the store.", after = "The cat sat.")
        val session = DictationSession(ServerSettings(), initialCursorContext = ctx)
        session.start()

        val openActions = session.onSocketOpened()
        assertEquals(
            listOf(
                SessionAction.SendText(
                    RealtimeWire.encodeSessionUpdate(DEFAULT_MODEL, ctx),
                )
            ),
            openActions,
        )

        session.onServerMessage("""{"type":"session.updated","session":{"cursor_context_aware":true}}""", ctx.before, ctx.after)
        assertTrue(session.serverCursorContextAware)

        // Bidirectional seam edit touching both before ("store.") and after ("The").
        val editActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"yesterday","delete_suffix":"store.","delete_prefix":"The","replace_text":"store yesterday, the"}""",
            textBeforeCursor = "I went to the store.",
            textAfterCursor = "The cat sat.",
        )
        assertEquals(
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = "store.".length,
                    deleteAfterCount = "The".length,
                    text = "store yesterday, the",
                    fallbackText = "yesterday",
                )
            ),
            editActions,
        )

        // Undo removes the inserted span and restores both original sides verbatim.
        assertEquals(
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = "store yesterday, the".length,
                    deleteAfterCount = 0,
                    text = "store.The",
                )
            ),
            session.onUndoLastClause(),
        )
        session.checkInvariants()
    }

    @Test
    fun adaptsLegacyRetroactiveSuffixWhenLayerOneModifiedRightSeam() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "I went to the ", "store.")

        // Clause 1: legacy server emits "Big." -> Layer 1 commits "big " before "store."
        val c1 = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Big."}""",
            textBeforeCursor = "I went to the ",
            textAfterCursor = "store.",
        )
        assertEquals(listOf(SessionAction.CommitText("big ")), c1)

        // Clause 2: legacy server sends delete_suffix="Big." (or "big.") -> matches adapted "big "
        val c2 = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"clean","delete_suffix":"big.","replace_text":"big, clean."}""",
            textBeforeCursor = "I went to the big ",
            textAfterCursor = "store.",
        )
        assertEquals(
            listOf(
                SessionAction.ReplaceAroundCursor(
                    deleteBeforeCount = "big ".length,
                    deleteAfterCount = 0,
                    text = "big, clean ",
                    fallbackText = "clean",
                )
            ),
            c2,
        )
        session.checkInvariants()
    }

    @Test
    fun stopFinishesImmediatelyWhenNoSpeechArrivedAfterLastFinalizedClause() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Already done."}""",
            textBeforeCursor = "",
        )

        val stopActions = session.onStopRequested()
        assertEquals(SessionState.Idle, session.state)
        assertEquals(
            listOf(
                SessionAction.StopMic,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
            stopActions,
        )
        session.checkInvariants()
    }

    @Test
    fun stopDuringConnectingFlushesEarlySpeechBeforeCommittingInsteadOfDroppingWords() {
        val session = DictationSession(ServerSettings())
        session.start()

        val spoken = speechChunk(amplitude = 6000, samples = 320)
        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(spoken, spoken.size, 20L))

        val stopActions = session.onStopRequested()
        assertTrue(session.state is SessionState.Stopping)
        assertEquals(
            listOf(SessionAction.StopMic, SessionAction.ScheduleStopTimeout),
            stopActions,
        )

        val openActions = session.onSocketOpened()
        assertEquals(
            listOf(SessionAction.SendText(RealtimeWire.encodeSessionUpdate(DEFAULT_MODEL))),
            openActions,
        )

        val flushActions = session.onServerMessage("""{"type":"session.updated"}""", "")
        assertTrue(session.state is SessionState.Stopping)
        assertEquals(
            listOf(
                SessionAction.SendText(RealtimeWire.encodeAudioAppend(spoken)),
                SessionAction.SendText(RealtimeWire.encodeCommit()),
            ),
            flushActions,
        )

        val finalActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Quick utterance."}""",
            textBeforeCursor = "",
        )
        assertEquals(SessionState.Idle, session.state)
        assertEquals(
            listOf(
                SessionAction.CommitText("Quick utterance."),
                SessionAction.CancelStopTimeout,
                SessionAction.CloseSocket,
                SessionAction.ReturnToPreviousIme,
            ),
            finalActions,
        )
        session.checkInvariants()
    }

    @Test
    fun pauseAndResumePreserveClauseHistoryAndSupportTrailingSpeechFlush() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"First line."}""",
            textBeforeCursor = "",
        )

        // With no unfinalized speech, pause settles immediately into Paused without returning IME.
        val quickPause = session.onPauseRequested()
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), quickPause)
        val paused = session.state as SessionState.Paused
        assertEquals(1, paused.clausesCommitted)
        assertEquals("First line.", paused.lastClause)
        assertTrue(paused.canUndoLastClause)

        // Undo & redo work while paused.
        val undoActions = session.onUndoLastClause()
        assertEquals(listOf(SessionAction.DeleteBeforeCursor("First line.".length)), undoActions)
        assertTrue((session.state as SessionState.Paused).canRedoLastClause)
        val redoActions = session.onRedoLastClause()
        assertEquals(listOf(SessionAction.CommitText("First line.")), redoActions)
        assertTrue((session.state as SessionState.Paused).canUndoLastClause)

        // Resume reconnects with fresh cursor context while preserving clause count.
        val resumeCtx = CursorContext(before = "First line.", after = "")
        val resumeActions = session.onResumeRequested(resumeCtx)
        assertTrue(session.state is SessionState.Connecting)
        assertEquals(listOf(SessionAction.StartMic, SessionAction.OpenSocket(DEFAULT_SERVER_URL)), resumeActions)
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", resumeCtx.before)

        // Speaking then pausing commits trailing audio and lands in Paused instead of Idle.
        val spoken = speechChunk(amplitude = 6000, samples = 320)
        session.onAudioChunk(spoken, spoken.size, 20L)
        val pauseWithSpeech = session.onPauseRequested()
        assertTrue(session.state is SessionState.Stopping)
        assertTrue(pauseWithSpeech.contains(SessionAction.SendText(RealtimeWire.encodeCommit())))

        val flushed = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Second line."}""",
            textBeforeCursor = "First line.",
        )
        assertTrue(session.state is SessionState.Paused)
        assertEquals(2, (session.state as SessionState.Paused).clausesCommitted)
        assertFalse(flushed.contains(SessionAction.ReturnToPreviousIme))
        session.checkInvariants()
    }

    @Test
    fun classifiesTransportAndMicFailuresIntoTypedKinds() {
        val (cleartextKind, cleartextMsg) = classifyTransportFailure("CLEARTEXT communication to 10.0.0.2 not permitted by network security policy")
        assertEquals(FailureKind.CleartextBlocked, cleartextKind)
        assertTrue(cleartextMsg.contains("wss://"))

        val (dnsKind, _) = classifyTransportFailure("java.net.UnknownHostException: mac.local")
        assertEquals(FailureKind.Offline, dnsKind)

        val (micKind, _) = classifyTransportFailure("AudioRecord failed to initialize")
        assertEquals(FailureKind.MicError, micKind)

        val session = DictationSession(ServerSettings())
        session.start()
        val micFailActions = session.onMicFailure("Microphone in use")
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), micFailActions)
        assertEquals(
            SessionState.Failed("Microphone in use", DEFAULT_MODEL, FailureKind.MicError),
            session.state,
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
                        is SessionAction.ReplaceAroundCursor -> {
                            cursorText = (cursorText.dropLast(minOf(action.deleteBeforeCount, cursorText.length)) + action.text).takeLast(64)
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

    @Test
    fun undoRedoUndoRoundTripsRetroactiveReplacementAndPureDeletionExactly() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated","cursor_context_aware":true}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":"Hello."}""",
            "",
        )
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i1","transcript":"Hello."}""",
            "Hello.",
        )
        // Retroactive edit replacing "Hello." with "Hello, world."
        val retroActions = session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"i2","delta":"world.","delete_suffix":"Hello.","replace_text":"Hello, world."}""",
            "Hello.",
        )
        assertEquals(
            listOf(SessionAction.ReplaceAroundCursor(6, 0, "Hello, world.", fallbackText = "world.")),
            retroActions,
        )
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"i2","transcript":"world."}""",
            "Hello, world.",
        )

        // Undo restores "Hello." by replacing "Hello, world."
        val undo1 = session.onUndoLastClause()
        assertEquals(listOf(SessionAction.ReplaceAroundCursor(13, 0, "Hello.")), undo1)
        assertFalse((session.state as SessionState.Listening).canUndoLastClause)
        assertTrue((session.state as SessionState.Listening).canRedoLastClause)
        session.checkInvariants()

        // Redo re-applies "Hello, world." by replacing "Hello."
        val redo1 = session.onRedoLastClause()
        assertEquals(listOf(SessionAction.ReplaceAroundCursor(6, 0, "Hello, world.")), redo1)
        assertTrue((session.state as SessionState.Listening).canUndoLastClause)
        assertFalse((session.state as SessionState.Listening).canRedoLastClause)
        session.checkInvariants()

        // Second Undo restores "Hello." identically (lossless round-trip!)
        val undo2 = session.onUndoLastClause()
        assertEquals(listOf(SessionAction.ReplaceAroundCursor(13, 0, "Hello.")), undo2)
        session.checkInvariants()
    }

    @Test
    fun stopDuringPauseFlushPromotesToReturnAndPauseDuringConnectingFlushesEarlySpeech() {
        // Case 1: Stop requested while flushing for pause promotes to ReturnToPreviousIme.
        val s1 = DictationSession(ServerSettings())
        s1.start()
        s1.onSocketOpened()
        s1.onServerMessage("""{"type":"session.updated"}""", "")
        s1.onAudioChunk(speechChunk(), 3200, 100L)
        s1.onPauseRequested()
        assertTrue(s1.state is SessionState.Stopping)

        // User taps Stop while pause flush is still awaiting server finalization.
        val promoted = s1.onStopRequested()
        assertTrue(promoted.isEmpty())
        assertTrue(s1.state is SessionState.Stopping)

        val finishActions = s1.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"f1","transcript":"Done."}""",
            "",
        )
        assertTrue(finishActions.any { it is SessionAction.ReturnToPreviousIme })
        assertEquals(SessionState.Idle, s1.state)
        s1.checkInvariants()

        // Case 2: Pause requested while Connecting with buffered early speech flushes on connect.
        val s2 = DictationSession(ServerSettings())
        s2.start()
        s2.onAudioChunk(speechChunk(), 3200, 100L)
        val pauseActions = s2.onPauseRequested()
        assertTrue(pauseActions.contains(SessionAction.StopMic))
        assertTrue(s2.state is SessionState.Stopping)
        s2.onSocketOpened()
        val afterUpdated = s2.onServerMessage("""{"type":"session.updated"}""", "")
        assertTrue(afterUpdated.any { it is SessionAction.SendText && it.json.contains("input_audio_buffer.commit") })
        val settled = s2.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"e1","transcript":"Early."}""",
            "",
        )
        assertTrue(settled.contains(SessionAction.CommitText("Early.")))
        assertTrue(s2.state is SessionState.Paused)
        s2.checkInvariants()
    }

    @Test
    fun audioChunksUpdateSessionAudioLevelWithoutMutatingSessionState() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        val beforeState = session.state
        assertEquals(0f, session.audioLevel, 0.0001f)

        session.onAudioChunk(speechChunk(amplitude = 10_000), 3200, 100L)
        assertTrue(session.audioLevel > 0.1f)
        assertEquals(beforeState, session.state)
        session.checkInvariants()
    }

    @Test
    fun socketDropWhileListeningReconnectsOnceWithoutStoppingMicAndBuffersSpeech() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"First sentence."}""",
            textBeforeCursor = "",
        )

        val reconnectCtx = CursorContext(before = "First sentence.", after = "")
        val dropActions = session.onSocketFailure("Could not reach server: Socket closed", reconnectCtx)
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.OpenSocket(DEFAULT_SERVER_URL)),
            dropActions,
        )
        assertEquals(SessionState.Connecting(DEFAULT_MODEL), session.state)
        session.checkInvariants()

        // Speech spoken while reconnecting stays buffered instead of getting dropped.
        val spoken = speechChunk(amplitude = 6000, samples = 320)
        assertEquals(emptyList<SessionAction>(), session.onAudioChunk(spoken, spoken.size, 20L))

        val openActions = session.onSocketOpened()
        assertEquals(
            listOf(SessionAction.SendText(RealtimeWire.encodeSessionUpdate(DEFAULT_MODEL, reconnectCtx))),
            openActions,
        )

        val flushActions = session.onServerMessage("""{"type":"session.updated","session":{"cursor_context_aware":true}}""", "First sentence.")
        assertEquals(listOf(SessionAction.SendText(RealtimeWire.encodeAudioAppend(spoken))), flushActions)
        val listening = session.state as SessionState.Listening
        assertEquals(1, listening.clausesCommitted)
        assertEquals("First sentence.", listening.lastClause)
        assertTrue(listening.canUndoLastClause)
        assertTrue(session.serverCursorContextAware)
        session.checkInvariants()
    }

    @Test
    fun secondImmediateSocketDropAfterReconnectFailsFastWithoutLooping() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // First mid-session drop triggers the 1-shot transparent reconnect.
        val firstDrop = session.onSocketFailure("Could not reach server: Socket closed")
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.OpenSocket(DEFAULT_SERVER_URL)),
            firstDrop,
        )
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // Immediate second drop before any clause completes must fail fast rather than looping.
        val secondDrop = session.onSocketFailure("Could not reach server: Socket closed")
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), secondDrop)
        assertTrue(session.state is SessionState.Failed)
        session.checkInvariants()
    }

    @Test
    fun reconnectBudgetRefillsAfterHealthyClauseCompletes() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        // First hiccup recovers and delivers a completed clause.
        session.onSocketFailure("Could not reach server: Socket closed")
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")
        session.onServerMessage(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-1","transcript":"Recovered."}""",
            textBeforeCursor = "",
        )

        // Later hiccup in the same healthy session can recover once more.
        val laterDrop = session.onSocketFailure("Could not reach server: Socket closed")
        assertEquals(
            listOf(SessionAction.CloseSocket, SessionAction.OpenSocket(DEFAULT_SERVER_URL)),
            laterDrop,
        )
        assertEquals(SessionState.Connecting(DEFAULT_MODEL), session.state)
        session.checkInvariants()
    }

    @Test
    fun cleartextFailureWhileListeningFailsFastWithoutReconnecting() {
        val session = DictationSession(ServerSettings())
        session.start()
        session.onSocketOpened()
        session.onServerMessage("""{"type":"session.updated"}""", "")

        val actions = session.onSocketFailure("CLEARTEXT communication to 10.0.0.2 not permitted by network security policy")
        assertEquals(listOf(SessionAction.StopMic, SessionAction.CloseSocket), actions)
        val failed = session.state as SessionState.Failed
        assertEquals(FailureKind.CleartextBlocked, failed.kind)
        session.checkInvariants()
    }
}
