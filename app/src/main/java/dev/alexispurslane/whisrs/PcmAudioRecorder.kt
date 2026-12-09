package dev.alexispurslane.whisrs

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.NoiseSuppressor
import android.os.Process
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Captures 16 kHz mono signed 16-bit LE PCM audio in 80 ms chunks on a high-priority audio thread
 * with transient exclusive audio focus (pausing background media cleanly) and hardware
 * [NoiseSuppressor] when supported by the device DSP.
 */
class PcmAudioRecorder(
    context: Context? = null,
    private val onChunk: (pcm16Le: ByteArray, length: Int, durationMs: Long) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val audioManager: AudioManager? =
        context?.applicationContext?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val lifecycleLock = Any()

    private class CaptureRun {
        val active = AtomicBoolean(true)
        val recordLock = Any()
        var record: AudioRecord? = null
        var thread: Thread? = null
        val focusRequest = AtomicReference<AudioFocusRequest?>(null)

        fun signalStop() {
            active.set(false)
            synchronized(recordLock) {
                try {
                    record?.stop()
                } catch (_: Exception) {
                }
            }
            thread?.interrupt()
        }

        fun joinWorker(timeoutMs: Long) {
            val worker = thread
            if (worker != null && worker !== Thread.currentThread()) {
                try {
                    worker.join(timeoutMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                }
            }
        }
    }

    private var activeRun: CaptureRun? = null
    private var previousRun: CaptureRun? = null

    @SuppressLint("MissingPermission")
    fun start() {
        val run: CaptureRun
        synchronized(lifecycleLock) {
            if (activeRun != null) return
            // Ensure any previous worker has finished releasing AudioRecord before opening a new one.
            previousRun?.let { prev ->
                prev.joinWorker(STOP_JOIN_TIMEOUT_MS)
                if (prev.thread?.isAlive != true) {
                    previousRun = null
                }
            }
            run = CaptureRun()
            activeRun = run
        }

        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE_HZ,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        )
        if (minBuf <= 0) {
            clearIfCurrent(run)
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
        } catch (_: SecurityException) {
            clearIfCurrent(run)
            onError("Microphone permission is not granted.")
            return
        } catch (e: Exception) {
            clearIfCurrent(run)
            onError("Microphone setup failed: ${e.message ?: "unknown error"}")
            return
        }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            clearIfCurrent(run)
            onError("Microphone hardware failed to initialize.")
            return
        }

        val noiseSuppressor = attachNoiseSuppressor(recorder.audioSessionId)
        val focusReq = requestTransientAudioFocus()
        run.focusRequest.set(focusReq)

        val worker = Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            val chunk = ByteArray(CHUNK_BYTES)
            var zeroReads = 0
            try {
                val started = synchronized(run.recordLock) {
                    if (!run.active.get() || run.record !== recorder) {
                        false
                    } else {
                        recorder.startRecording()
                        recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING
                    }
                }
                if (!started) {
                    if (run.active.get()) {
                        onError("Microphone capture could not start.")
                    }
                    return@Thread
                }

                while (run.active.get()) {
                    val read = recorder.read(chunk, 0, chunk.size, AudioRecord.READ_BLOCKING)
                    when {
                        read > 0 -> {
                            zeroReads = 0
                            if (!run.active.get()) break
                            val durationMs = (read.toLong() * 1000L) / BYTES_PER_SECOND
                            onChunk(chunk.copyOf(read), read, durationMs)
                        }
                        read == 0 -> {
                            if (!run.active.get()) break
                            zeroReads++
                            val stopped = recorder.recordingState != AudioRecord.RECORDSTATE_RECORDING
                            if (stopped || zeroReads >= MAX_CONSECUTIVE_ZERO_READS) {
                                onError("Microphone capture was interrupted.")
                                break
                            }
                            try {
                                Thread.sleep(ZERO_READ_BACKOFF_MS)
                            } catch (_: InterruptedException) {
                                break
                            }
                        }
                        else -> {
                            if (run.active.get()) {
                                onError("Microphone read failed (code $read).")
                            }
                            break
                        }
                    }
                }
            } catch (e: Exception) {
                if (run.active.get()) {
                    onError("Microphone stream interrupted: ${e.message ?: "unknown error"}")
                }
            } finally {
                run.active.set(false)
                synchronized(run.recordLock) {
                    run.record = null
                    try {
                        if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                            recorder.stop()
                        }
                    } catch (_: Exception) {
                    }
                    abandonAudioFocus(run.focusRequest.getAndSet(null))
                    releaseNoiseSuppressor(noiseSuppressor)
                    try {
                        recorder.release()
                    } catch (_: Exception) {
                    }
                }
                clearIfCurrent(run)
            }
        }, "whisrs-pcm-recorder")

        val shouldStart = synchronized(lifecycleLock) {
            if (!run.active.get() || activeRun !== run) {
                false
            } else {
                synchronized(run.recordLock) {
                    run.record = recorder
                }
                run.thread = worker
                true
            }
        }

        if (!shouldStart) {
            abandonAudioFocus(run.focusRequest.getAndSet(null))
            releaseNoiseSuppressor(noiseSuppressor)
            recorder.release()
            clearIfCurrent(run)
            return
        }
        worker.start()
    }

    fun stop() {
        val run = synchronized(lifecycleLock) {
            val current = activeRun ?: return
            activeRun = null
            previousRun = current
            current.signalStop()
            current
        }
        run.joinWorker(STOP_JOIN_TIMEOUT_MS)
        abandonAudioFocus(run.focusRequest.getAndSet(null))
    }

    private fun clearIfCurrent(run: CaptureRun) {
        synchronized(lifecycleLock) {
            if (activeRun === run) activeRun = null
            if (previousRun === run) previousRun = null
        }
    }

    private fun requestTransientAudioFocus(): AudioFocusRequest? {
        val am = audioManager ?: return null
        return try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setWillPauseWhenDucked(true)
                .setOnAudioFocusChangeListener { }
                .build()
            val result = am.requestAudioFocus(req)
            if (result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED ||
                result == AudioManager.AUDIOFOCUS_REQUEST_DELAYED
            ) {
                req
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun abandonAudioFocus(req: AudioFocusRequest?) {
        val am = audioManager ?: return
        if (req == null) return
        try {
            am.abandonAudioFocusRequest(req)
        } catch (_: Exception) {
        }
    }

    private fun attachNoiseSuppressor(audioSessionId: Int): NoiseSuppressor? {
        if (!NoiseSuppressor.isAvailable()) return null
        return try {
            NoiseSuppressor.create(audioSessionId)?.apply {
                enabled = true
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun releaseNoiseSuppressor(suppressor: NoiseSuppressor?) {
        if (suppressor == null) return
        try {
            suppressor.release()
        } catch (_: Exception) {
        }
    }

    companion object {
        const val SAMPLE_RATE_HZ = 16_000
        const val BYTES_PER_SAMPLE = 2
        const val BYTES_PER_SECOND = SAMPLE_RATE_HZ * BYTES_PER_SAMPLE
        // 80 ms aligns cleanly at half of Parakeet EOU's 160 ms streaming hop.
        const val CHUNK_DURATION_MS = 80
        const val CHUNK_BYTES = (BYTES_PER_SECOND * CHUNK_DURATION_MS) / 1000
        private const val STOP_JOIN_TIMEOUT_MS = 500L
        private const val MAX_CONSECUTIVE_ZERO_READS = 3
        private const val ZERO_READ_BACKOFF_MS = 10L
    }
}
