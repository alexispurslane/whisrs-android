package dev.alexispurslane.whisrs.core

import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class RealtimeWireTest {

    @Test
    fun encodesSessionUpdateWithModelOnlyWhenNoCursorContext() {
        val json = JSONObject(RealtimeWire.encodeSessionUpdate("sov-transcribe-1"))
        assertEquals("session.update", json.getString("type"))
        val session = json.getJSONObject("session")
        assertEquals("sov-transcribe-1", session.getString("model"))
        assertFalse(session.has("cursor_context"))
    }

    @Test
    fun encodesSessionUpdateWithClampedCursorContext() {
        val longBefore = "a".repeat(400) + "tail"
        val longAfter = "head" + "b".repeat(400)
        val json = JSONObject(
            RealtimeWire.encodeSessionUpdate(
                model = "lfm3-audio-tidy",
                cursorContext = CursorContext(before = longBefore, after = longAfter),
            )
        )
        val ctx = json.getJSONObject("session").getJSONObject("cursor_context")
        assertEquals(CursorContext.MAX_WIRE_CONTEXT_CHARS, ctx.getString("before").length)
        assertTrue(ctx.getString("before").endsWith("tail"))
        assertEquals(CursorContext.MAX_WIRE_CONTEXT_CHARS, ctx.getString("after").length)
        assertTrue(ctx.getString("after").startsWith("head"))
    }

    @Test
    fun encodesAudioAppendUsingOnlyRequestedByteLength() {
        val pcm = byteArrayOf(0x01, 0x02, 0x03, 0x04, 0x7F, 0x7F)
        val json = JSONObject(RealtimeWire.encodeAudioAppend(pcm, length = 4))
        assertEquals("input_audio_buffer.append", json.getString("type"))
        val decoded = Base64.getDecoder().decode(json.getString("audio"))
        assertArrayEquals(byteArrayOf(0x01, 0x02, 0x03, 0x04), decoded)
    }

    @Test
    fun encodesCommitFrame() {
        val json = JSONObject(RealtimeWire.encodeCommit())
        assertEquals("input_audio_buffer.commit", json.getString("type"))
    }

    @Test
    fun decodesSessionUpdatedEventAndCursorContextAwareFlag() {
        assertEquals(
            ServerEvent.SessionUpdated(cursorContextAware = false),
            RealtimeWire.decodeServerEvent("""{"type":"session.updated"}"""),
        )
        assertEquals(
            ServerEvent.SessionUpdated(cursorContextAware = true),
            RealtimeWire.decodeServerEvent("""{"type":"session.updated","session":{"cursor_context_aware":true}}"""),
        )
        assertEquals(
            ServerEvent.SessionUpdated(cursorContextAware = true),
            RealtimeWire.decodeServerEvent("""{"type":"session.updated","cursor_context_aware":true}"""),
        )
    }

    @Test
    fun decodesTranscriptionDeltaEvent() {
        val event = RealtimeWire.decodeServerEvent(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-1","delta":"Hello world."}"""
        )
        assertEquals(ServerEvent.TranscriptionDelta("item-1", "Hello world."), event)
    }

    @Test
    fun decodesTranscriptionCompletedEvent() {
        val event = RealtimeWire.decodeServerEvent(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"Second clause."}"""
        )
        assertEquals(ServerEvent.TranscriptionCompleted("item-2", "Second clause."), event)
    }

    @Test
    fun decodesTranscriptionDeltaAndCompletedWithBidirectionalRetroactiveFields() {
        val delta = RealtimeWire.decodeServerEvent(
            """{"type":"conversation.item.input_audio_transcription.delta","item_id":"item-2","delta":"although that helps","delete_suffix":"them.","delete_prefix":"The","replace_text":"them, although that helps the"}"""
        )
        assertEquals(
            ServerEvent.TranscriptionDelta(
                itemId = "item-2",
                delta = "although that helps",
                deleteSuffix = "them.",
                deletePrefix = "The",
                replaceText = "them, although that helps the",
            ),
            delta,
        )

        val completed = RealtimeWire.decodeServerEvent(
            """{"type":"conversation.item.input_audio_transcription.completed","item_id":"item-2","transcript":"although that helps","delete_suffix":"them.","delete_prefix":"The","replace_text":"them, although that helps the"}"""
        )
        assertEquals(
            ServerEvent.TranscriptionCompleted(
                itemId = "item-2",
                transcript = "although that helps",
                deleteSuffix = "them.",
                deletePrefix = "The",
                replaceText = "them, although that helps the",
            ),
            completed,
        )
    }

    @Test
    fun decodesNestedServerErrorMessage() {
        val event = RealtimeWire.decodeServerEvent(
            """{"type":"error","error":{"message":"Unknown model 'bad'"}}"""
        )
        assertEquals(ServerEvent.Error("Unknown model 'bad'"), event)
    }

    @Test
    fun returnsErrorEventForMalformedJsonWithoutThrowing() {
        val event = RealtimeWire.decodeServerEvent("not-json")
        assertTrue(event is ServerEvent.Error)
    }

    @Test
    fun ignoresUnknownServerEventTypes() {
        val event = RealtimeWire.decodeServerEvent("""{"type":"input_audio_buffer.cleared"}""")
        assertEquals(ServerEvent.Ignored("input_audio_buffer.cleared"), event)
    }

    @Test
    fun decodesTopLevelErrorAndMissingErrorDetailSafely() {
        assertEquals(
            ServerEvent.Error("Top-level boom"),
            RealtimeWire.decodeServerEvent("""{"type":"error","message":"Top-level boom"}"""),
        )
        assertEquals(
            ServerEvent.Error("Server reported an unspecified error."),
            RealtimeWire.decodeServerEvent("""{"type":"error"}"""),
        )
        assertTrue(RealtimeWire.decodeServerEvent("""{"no_type":true}""") is ServerEvent.Error)
    }
}
