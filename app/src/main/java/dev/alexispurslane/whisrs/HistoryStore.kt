package dev.alexispurslane.whisrs

import android.content.Context
import android.util.Log
import androidx.core.util.AtomicFile
import dev.alexispurslane.whisrs.core.DictationHistory
import dev.alexispurslane.whisrs.core.DictationHistoryEntry
import dev.alexispurslane.whisrs.core.DictationSurface
import dev.alexispurslane.whisrs.core.HistoryRetention
import dev.alexispurslane.whisrs.core.HistoryStatus
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

/**
 * Private app-internal JSON store for recent on-device dictation history, shared between
 * [VoiceImeService], [FloatingDictationService], and [SettingsActivity].
 *
 * Maintains an in-memory cache synchronized across instances and dispatches atomic disk writes via
 * [AtomicFile] on a dedicated single-threaded IO executor so UI and IME threads never block on
 * file writes.
 */
class HistoryStore(context: Context) {

    private val appContext = context.applicationContext
    private val file = File(appContext.filesDir, HISTORY_FILENAME)
    private val atomicFile = AtomicFile(file)

    fun load(retention: HistoryRetention, nowMs: Long = System.currentTimeMillis()): List<DictationHistoryEntry> {
        var needsPersist: List<DictationHistoryEntry>? = null
        val result = synchronized(lock) {
            if (retention == HistoryRetention.Off) {
                val hadData = cachedEntries?.isNotEmpty() == true || file.exists()
                cachedEntries = emptyList()
                if (hadData) {
                    needsPersist = emptyList()
                }
                return@synchronized emptyList()
            }
            val base = ensureLoadedLocked()
            val pruned = DictationHistory.prune(base, retention, nowMs)
            if (pruned.size != base.size) {
                cachedEntries = pruned
                needsPersist = pruned
            }
            pruned
        }
        needsPersist?.let { schedulePersist(it) }
        return result
    }

    fun record(
        text: String,
        surface: DictationSurface,
        status: HistoryStatus,
        model: String,
        retention: HistoryRetention,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DictationHistoryEntry> {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return load(retention, nowMs)
        if (retention == HistoryRetention.Off) {
            val hadExisting = synchronized(lock) {
                val existed = cachedEntries?.isNotEmpty() == true || file.exists()
                cachedEntries = emptyList()
                existed
            }
            if (hadExisting) {
                schedulePersist(emptyList())
                notifyListeners()
            }
            return emptyList()
        }
        val entry = DictationHistoryEntry(
            id = UUID.randomUUID().toString(),
            timestampMs = nowMs,
            text = trimmed,
            surface = surface,
            status = status,
            model = model,
        )
        val updated = synchronized(lock) {
            val current = ensureLoadedLocked()
            val next = DictationHistory.append(current, entry, retention, nowMs)
            cachedEntries = next
            next
        }
        schedulePersist(updated)
        notifyListeners()
        return updated
    }

    fun delete(entryId: String, retention: HistoryRetention, nowMs: Long = System.currentTimeMillis()): List<DictationHistoryEntry> {
        val updated = synchronized(lock) {
            val current = DictationHistory.prune(ensureLoadedLocked(), retention, nowMs)
            val next = current.filterNot { it.id == entryId }
            cachedEntries = next
            next
        }
        schedulePersist(updated)
        notifyListeners()
        return updated
    }

    fun restore(
        entry: DictationHistoryEntry,
        retention: HistoryRetention,
        nowMs: Long = System.currentTimeMillis(),
    ): List<DictationHistoryEntry> {
        val updated = synchronized(lock) {
            val current = ensureLoadedLocked().filterNot { it.id == entry.id }
            val next = DictationHistory.prune(
                (current + entry).sortedByDescending { it.timestampMs },
                retention,
                nowMs,
            )
            cachedEntries = next
            next
        }
        schedulePersist(updated)
        notifyListeners()
        return updated
    }

    fun clearAll() {
        synchronized(lock) {
            cachedEntries = emptyList()
        }
        schedulePersist(emptyList())
        notifyListeners()
    }

    private fun ensureLoadedLocked(): List<DictationHistoryEntry> {
        cachedEntries?.let { return it }
        val loaded = if (!file.exists()) {
            emptyList()
        } else {
            try {
                DictationHistory.decodeJson(String(atomicFile.readFully(), Charsets.UTF_8))
            } catch (e: Exception) {
                Log.w(TAG, "Failed to read dictation history", e)
                emptyList()
            }
        }
        cachedEntries = loaded
        return loaded
    }

    private fun schedulePersist(snapshot: List<DictationHistoryEntry>) {
        ioExecutor.execute {
            synchronized(diskLock) {
                try {
                    if (snapshot.isEmpty()) {
                        atomicFile.delete()
                        return@execute
                    }
                    val bytes = DictationHistory.encodeJson(snapshot).toByteArray(Charsets.UTF_8)
                    var stream: FileOutputStream? = null
                    try {
                        stream = atomicFile.startWrite()
                        stream.write(bytes)
                        atomicFile.finishWrite(stream)
                    } catch (e: Exception) {
                        if (stream != null) atomicFile.failWrite(stream)
                        Log.w(TAG, "Failed to persist dictation history", e)
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Unexpected history persistence error", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "WhisrsHistoryStore"
        private const val HISTORY_FILENAME = "dictation_history.json"
        private val lock = Any()
        private val diskLock = Any()
        private var cachedEntries: List<DictationHistoryEntry>? = null
        private val ioExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "whisrs-history-io").apply { isDaemon = true }
        }
        private val listeners = CopyOnWriteArrayList<() -> Unit>()

        fun addListener(listener: () -> Unit) {
            listeners.addIfAbsent(listener)
        }

        fun removeListener(listener: () -> Unit) {
            listeners.remove(listener)
        }

        private fun notifyListeners() {
            for (listener in listeners) {
                runCatching { listener() }
            }
        }
    }
}
