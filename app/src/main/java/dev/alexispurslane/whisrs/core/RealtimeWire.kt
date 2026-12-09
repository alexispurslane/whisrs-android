package dev.alexispurslane.whisrs.core

import org.json.JSONObject
import java.util.Base64

/**
 * Bounded slice of editor text immediately surrounding the active cursor or selection.
 */
data class CursorContext(
    val before: String = "",
    val after: String = "",
) {
    val isEmpty: Boolean
        get() = before.isEmpty() && after.isEmpty()

    /** Clamps both sides to the [maxCharsPerSide] code units closest to the cursor. */
    fun clampedForWire(maxCharsPerSide: Int = MAX_WIRE_CONTEXT_CHARS): CursorContext {
        require(maxCharsPerSide > 0) { "maxCharsPerSide must be positive" }
        val boundedBefore = if (before.length > maxCharsPerSide) before.takeLast(maxCharsPerSide) else before
        val boundedAfter = if (after.length > maxCharsPerSide) after.take(maxCharsPerSide) else after
        return CursorContext(before = boundedBefore, after = boundedAfter)
    }

    companion object {
        const val MAX_WIRE_CONTEXT_CHARS: Int = 256
        val EMPTY: CursorContext = CursorContext()
    }
}

/**
 * Typed server frames emitted by the OpenAI-compatible Realtime transcription WebSocket.
 */
sealed interface ServerEvent {
    data class SessionUpdated(val cursorContextAware: Boolean = false) : ServerEvent
    data class TranscriptionDelta(
        val itemId: String,
        val delta: String,
        val deleteSuffix: String = "",
        val deletePrefix: String = "",
        val replaceText: String = "",
    ) : ServerEvent {
        val hasRetroactiveEdit: Boolean
            get() = deleteSuffix.isNotEmpty() || deletePrefix.isNotEmpty()
    }
    data class TranscriptionCompleted(
        val itemId: String,
        val transcript: String,
        val deleteSuffix: String = "",
        val deletePrefix: String = "",
        val replaceText: String = "",
    ) : ServerEvent {
        val hasRetroactiveEdit: Boolean
            get() = deleteSuffix.isNotEmpty() || deletePrefix.isNotEmpty()
    }
    data class Error(val message: String) : ServerEvent
    data class Ignored(val type: String) : ServerEvent
}

/**
 * Encodes outgoing client frames and decodes incoming server frames for OpenAI-compatible
 * Realtime transcription WebSocket servers.
 */
object RealtimeWire {

    /**
     * Builds a `session.update` frame selecting [model], optionally carrying surrounding
     * [cursorContext] for servers that support bidirectional cursor-aware cleanup.
     */
    fun encodeSessionUpdate(
        model: String,
        cursorContext: CursorContext? = null,
    ): String {
        val session = JSONObject().put("model", model)
        if (cursorContext != null && !cursorContext.isEmpty) {
            val clamped = cursorContext.clampedForWire()
            session.put(
                "cursor_context",
                JSONObject()
                    .put("before", clamped.before)
                    .put("after", clamped.after),
            )
        }
        return JSONObject()
            .put("type", "session.update")
            .put("session", session)
            .toString()
    }

    /** Encodes the first [length] bytes of 16 kHz mono signed 16-bit LE PCM into an append frame. */
    fun encodeAudioAppend(pcm16Le: ByteArray, length: Int = pcm16Le.size): String {
        val boundedLength = length.coerceIn(0, pcm16Le.size)
        val slice = if (boundedLength == pcm16Le.size) pcm16Le else pcm16Le.copyOf(boundedLength)
        val encoded = Base64.getEncoder().encodeToString(slice)
        return JSONObject()
            .put("type", "input_audio_buffer.append")
            .put("audio", encoded)
            .toString()
    }

    /** Builds an `input_audio_buffer.commit` frame to flush the final pending clause. */
    fun encodeCommit(): String =
        JSONObject().put("type", "input_audio_buffer.commit").toString()

    /**
     * Parses one server JSON text frame. Malformed JSON returns [ServerEvent.Error] instead of throwing.
     */
    fun decodeServerEvent(rawJson: String): ServerEvent {
        val obj = try {
            JSONObject(rawJson)
        } catch (e: Exception) {
            return ServerEvent.Error("Malformed server JSON: ${e.message ?: "parse error"}")
        }

        val type = obj.optString("type", "")
        if (type.isEmpty()) {
            return ServerEvent.Error("Server frame missing 'type' field.")
        }

        return when (type) {
            "session.updated" -> {
                val aware = obj.optJSONObject("session")?.optBoolean("cursor_context_aware", false) == true ||
                    obj.optBoolean("cursor_context_aware", false)
                ServerEvent.SessionUpdated(cursorContextAware = aware)
            }
            "conversation.item.input_audio_transcription.delta" -> ServerEvent.TranscriptionDelta(
                itemId = obj.optString("item_id", ""),
                delta = obj.optString("delta", ""),
                deleteSuffix = obj.optString("delete_suffix", ""),
                deletePrefix = obj.optString("delete_prefix", ""),
                replaceText = obj.optString("replace_text", ""),
            )
            "conversation.item.input_audio_transcription.completed" -> ServerEvent.TranscriptionCompleted(
                itemId = obj.optString("item_id", ""),
                transcript = obj.optString("transcript", ""),
                deleteSuffix = obj.optString("delete_suffix", ""),
                deletePrefix = obj.optString("delete_prefix", ""),
                replaceText = obj.optString("replace_text", ""),
            )
            "error" -> {
                val nested = obj.optJSONObject("error")?.optString("message", "").orEmpty()
                val topLevel = obj.optString("message", "")
                val message = nested.ifBlank { topLevel.ifBlank { "Server reported an unspecified error." } }
                ServerEvent.Error(message)
            }
            else -> ServerEvent.Ignored(type)
        }
    }
}
