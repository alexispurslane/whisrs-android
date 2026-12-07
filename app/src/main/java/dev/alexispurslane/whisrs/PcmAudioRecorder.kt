package dev.alexispurslane.whisrs

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Captures 16 kHz mono signed 16-bit LE PCM audio in 100 ms chunks on a high-priority audio thread.
 */
class PcmAudioRecorder(
    private val onChunk: (pcm16Le: ByteArray, length: Int, durationMs: Long) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val running = AtomicBoolean(false)
    private var workerThread: Thread? = null
    private var activeRecord: AudioRecord? = null

    @SuppressLint("MissingPermission")
    fun start() {
        if (!running.compareAndSet(false, true)) return

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            running.set(false)
            onError("Android could not initialize 16 kHz microphone capture.")
            return
        }

        val bufferSizeBytes = maxOf(minBuf * 2, CHUNK_BYTES * 4)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE_HZ,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufferSizeBytes,
            )
        } catch (e: SecurityException) {
            running.set(false)
            onError("Microphone permission is not granted.")
            return
        } catch (e: Exception) {
            running.set(false)
            onError("Microphone setup failed: ${e.message ?: "unknown error"}")
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            running.set(false)
            onError("Microphone hardware failed to initialize.")
            return
        }

        activeRecord = recorder
        val thread = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val chunk = ByteArray(CHUNK_BYTES)
            try {
                recorder.startRecording()
                while (running.get()) {
                    val read = recorder.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    if (read > 0) {
                        val durationMs = (read.toLong() * 1000L) / BYTES_PER_SECOND
                        onChunk(chunk.copyOf(read), read, durationMs)
                    } else if (read < 0 && running.get()) {
                        onError("Microphone read failed (code $read).")
                        break
                    }
                }
            } catch (e: Exception) {
                if (running.get()) {
                    onError("Microphone stream interrupted: ${e.message ?: "unknown error"}")
                }
            } finally {
                try {
                    if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                        recorder.stop()
                    }
                } catch (_: Exception) {
                }
                recorder.release()
                if (activeRecord === recorder) {
                    activeRecord = null
                }
                running.set(false)
            }
        }, "whisrs-pcm-recorder")
        workerThread = thread
        thread.start()
    }

    fun stop() {
        running.set(false)
        try {
            activeRecord?.stop()
        } catch (_: Exception) {
        }
        workerThread?.interrupt()
        workerThread = null
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val BYTES_PER_SAMPLE = 2
        const val BYTES_PER_SECOND = SAMPLE_RATE_HZ * BYTES_PER_SAMPLE
        const val CHUNK_DURATION_MS = 100
        const val CHUNK_BYTES = (BYTES_PER_SECOND * CHUNK_DURATION_MS) / 1000
    }
}
