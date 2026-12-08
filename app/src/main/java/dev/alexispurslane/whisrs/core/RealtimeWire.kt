package dev.alexispurslane.whisrs.core

import org.json.JSONObject
import java.util.Base64

/**
 * Typed server frames emitted by the OpenAI-compatible Realtime transcription WebSocket.
 */
sealed interface ServerEvent {
    data object SessionUpdated : ServerEvent
    data class TranscriptionDelta(
        val itemId: String,
        val delta: String,
        val deleteSuffix: String = "",
        val replaceText: String = "",
    ) : ServerEvent
    data class TranscriptionCompleted(
        val itemId: String,
        val transcript: String,
        val deleteSuffix: String = "",
        val replaceText: String = "",
    ) : ServerEvent
    data class Error(val message: String) : ServerEvent
    data class Ignored(val type: String) : ServerEvent
}

/**
 * Encodes outgoing client frames and decodes incoming server frames for `fluidaudio-realtime-server`.
 */
object RealtimeWire {

    /** Builds a `session.update` frame selecting [model]. */
    fun encodeSessionUpdate(model: String): String {
        val session = JSONObject().put("model", model)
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
            "session.updated" -> ServerEvent.SessionUpdated
            "conversation.item.input_audio_transcription.delta" -> ServerEvent.TranscriptionDelta(
                itemId = obj.optString("item_id", ""),
                delta = obj.optString("delta", ""),
                deleteSuffix = obj.optString("delete_suffix", ""),
                replaceText = obj.optString("replace_text", ""),
            )
            "conversation.item.input_audio_transcription.completed" -> ServerEvent.TranscriptionCompleted(
                itemId = obj.optString("item_id", ""),
                transcript = obj.optString("transcript", ""),
                deleteSuffix = obj.optString("delete_suffix", ""),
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
