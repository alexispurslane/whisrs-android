package dev.alexispurslane.whisrs

import android.content.Context
import dev.alexispurslane.whisrs.core.DEFAULT_AUTO_STOP_SILENCE_MS
import dev.alexispurslane.whisrs.core.DEFAULT_MODEL
import dev.alexispurslane.whisrs.core.DEFAULT_SERVER_URL
import dev.alexispurslane.whisrs.core.DictationCoordinator
import dev.alexispurslane.whisrs.core.DockedEdge
import dev.alexispurslane.whisrs.core.HistoryRetention
import dev.alexispurslane.whisrs.core.KNOWN_MODELS
import dev.alexispurslane.whisrs.core.MIN_NON_ZERO_AUTO_STOP_MS
import dev.alexispurslane.whisrs.core.ServerSettings
import dev.alexispurslane.whisrs.core.SnoozeDuration
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.abs

/** Discrete floating idle bubble visual sizes (touch hit target always remains >= 48 dp). */
enum class BubbleSize(
    val label: String,
    val scale: Float,
    val visualDp: Int,
    val iconDp: Int,
) {
    Compact("Compact", 0.85f, visualDp = 42, iconDp = 19),
    Default("Default", 1.0f, visualDp = 48, iconDp = 22),
    Large("Large", 1.15f, visualDp = 56, iconDp = 25),
    ;

    companion object {
        fun fromScale(raw: Float): BubbleSize {
            if (!raw.isFinite()) return Default
            return entries.minByOrNull { abs(it.scale - raw) } ?: Default
        }
    }
}

/** User-tunable preferences for the floating accessibility dictation bubble. */
data class BubbleAppearancePrefs(
    val dockedEdge: DockedEdge = DockedEdge.RIGHT,
    val portraitYFraction: Float? = null,
    val landscapeYFraction: Float? = null,
    val idleOpacity: Float = DEFAULT_IDLE_OPACITY,
    val size: BubbleSize = BubbleSize.Default,
    val showLivePreview: Boolean = true,
    val snoozeSlots: List<SnoozeDuration> = SnoozeDuration.DEFAULT_SLOTS,
) {
    val sizeScale: Float
        get() = size.scale

    companion object {
        const val DEFAULT_IDLE_OPACITY: Float = 0.72f
        const val MIN_IDLE_OPACITY: Float = 0.35f
        const val MAX_IDLE_OPACITY: Float = 1.0f
    }
}

/**
 * Single authoritative local store for [ServerSettings], floating bubble placement/appearance,
 * onboarding progress, snooze persistence, and history retention preferences.
 */
class SettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ServerSettings = ServerSettings(
        url = prefs.getString(KEY_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL,
        model = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL,
        autoStopSilenceMs = normalizeAutoStopMs(
            prefs.getLong(KEY_AUTO_STOP_MS, DEFAULT_AUTO_STOP_SILENCE_MS),
        ),
    )

    fun save(settings: ServerSettings) {
        val normalizedAutoStop = normalizeAutoStopMs(settings.autoStopSilenceMs)
        prefs.edit()
            .putString(KEY_URL, settings.url)
            .putString(KEY_MODEL, settings.model)
            .putLong(KEY_AUTO_STOP_MS, normalizedAutoStop)
            .apply()
        rememberCustomModelIfNeeded(settings.model)
        notifyListeners()
    }

    fun saveAutoStopSilenceMs(timeoutMs: Long) {
        prefs.edit().putLong(KEY_AUTO_STOP_MS, normalizeAutoStopMs(timeoutMs)).apply()
        notifyListeners()
    }

    fun loadRecentCustomModels(): List<String> {
        val raw = prefs.getString(KEY_RECENT_MODELS, "").orEmpty()
        return raw.split(',')
            .map(String::trim)
            .filter { it.isNotEmpty() && it !in KNOWN_MODELS }
            .distinct()
            .take(MAX_RECENT_CUSTOM_MODELS)
    }

    fun rememberCustomModelIfNeeded(model: String) {
        val trimmed = model.trim()
        if (trimmed.isEmpty() || trimmed in KNOWN_MODELS) return
        val updated = (listOf(trimmed) + loadRecentCustomModels())
            .distinct()
            .take(MAX_RECENT_CUSTOM_MODELS)
        prefs.edit().putString(KEY_RECENT_MODELS, updated.joinToString(",")).apply()
    }

    fun loadBubbleAppearance(): BubbleAppearancePrefs {
        val edge = if (prefs.getString(KEY_BUBBLE_EDGE, null) == DockedEdge.LEFT.name) {
            DockedEdge.LEFT
        } else {
            DockedEdge.RIGHT
        }
        val portraitY = if (prefs.contains(KEY_BUBBLE_Y_PORTRAIT)) {
            prefs.getFloat(KEY_BUBBLE_Y_PORTRAIT, Float.NaN).finiteOrNull()?.coerceIn(0f, 1f)
        } else {
            null
        }
        val landscapeY = if (prefs.contains(KEY_BUBBLE_Y_LANDSCAPE)) {
            prefs.getFloat(KEY_BUBBLE_Y_LANDSCAPE, Float.NaN).finiteOrNull()?.coerceIn(0f, 1f)
        } else {
            null
        }
        val opacity = prefs.getFloat(KEY_BUBBLE_OPACITY, BubbleAppearancePrefs.DEFAULT_IDLE_OPACITY)
            .finiteOrDefault(BubbleAppearancePrefs.DEFAULT_IDLE_OPACITY)
            .coerceIn(BubbleAppearancePrefs.MIN_IDLE_OPACITY, BubbleAppearancePrefs.MAX_IDLE_OPACITY)
        val size = BubbleSize.fromScale(
            prefs.getFloat(KEY_BUBBLE_SCALE, BubbleSize.Default.scale),
        )
        val showPreview = prefs.getBoolean(KEY_BUBBLE_LIVE_PREVIEW, true)
        val snoozeSlots = SnoozeDuration.parseSlots(prefs.getString(KEY_BUBBLE_SNOOZE_SLOTS, null))
        return BubbleAppearancePrefs(
            dockedEdge = edge,
            portraitYFraction = portraitY,
            landscapeYFraction = landscapeY,
            idleOpacity = opacity,
            size = size,
            showLivePreview = showPreview,
            snoozeSlots = snoozeSlots,
        )
    }

    fun loadSnoozeSlots(): List<SnoozeDuration> =
        SnoozeDuration.parseSlots(prefs.getString(KEY_BUBBLE_SNOOZE_SLOTS, null))

    fun saveSnoozeSlots(slots: List<SnoozeDuration>) {
        prefs.edit()
            .putString(KEY_BUBBLE_SNOOZE_SLOTS, SnoozeDuration.encodeSlots(slots))
            .apply()
        notifyListeners()
    }

    fun loadBubbleSnoozeUntilMs(): Long = prefs.getLong(KEY_BUBBLE_SNOOZE_UNTIL, 0L).coerceAtLeast(0L)

    /** Syncs persisted snooze expiry into [DictationCoordinator] (safe on cold start / ON_RESUME). */
    fun syncSnoozeToCoordinator() {
        DictationCoordinator.restoreBubbleSnoozeUntil(loadBubbleSnoozeUntilMs())
    }

    /**
     * Persists a new floating-bubble snooze deadline BEFORE updating [DictationCoordinator] so
     * listeners reading SharedPreferences never see a stale pre-save timestamp.
     */
    fun snoozeBubble(duration: SnoozeDuration? = null): Long {
        val chosen = duration ?: loadSnoozeSlots().firstOrNull() ?: SnoozeDuration.ThirtyMinutes
        val until = System.currentTimeMillis() + chosen.durationMs
        prefs.edit().putLong(KEY_BUBBLE_SNOOZE_UNTIL, until).apply()
        DictationCoordinator.restoreBubbleSnoozeUntil(until)
        return until
    }

    /** Clears persisted snooze BEFORE waking [DictationCoordinator]. */
    fun clearBubbleSnooze() {
        prefs.edit().putLong(KEY_BUBBLE_SNOOZE_UNTIL, 0L).apply()
        DictationCoordinator.clearBubbleSnooze()
    }

    /** Changes sides without touching the saved heights. */
    fun saveBubbleEdge(edge: DockedEdge) {
        prefs.edit().putString(KEY_BUBBLE_EDGE, edge.name).apply()
    }

    fun saveBubblePlacement(edge: DockedEdge, isLandscape: Boolean, yFraction: Float) {
        val safeFraction = yFraction.finiteOrDefault(0.5f).coerceIn(0f, 1f)
        val key = if (isLandscape) KEY_BUBBLE_Y_LANDSCAPE else KEY_BUBBLE_Y_PORTRAIT
        prefs.edit()
            .putString(KEY_BUBBLE_EDGE, edge.name)
            .putFloat(key, safeFraction)
            .apply()
    }

    fun saveBubbleAppearance(idleOpacity: Float, size: BubbleSize, showLivePreview: Boolean) {
        val safeOpacity = idleOpacity
            .finiteOrDefault(BubbleAppearancePrefs.DEFAULT_IDLE_OPACITY)
            .coerceIn(BubbleAppearancePrefs.MIN_IDLE_OPACITY, BubbleAppearancePrefs.MAX_IDLE_OPACITY)
        prefs.edit()
            .putFloat(KEY_BUBBLE_OPACITY, safeOpacity)
            .putFloat(KEY_BUBBLE_SCALE, size.scale)
            .putBoolean(KEY_BUBBLE_LIVE_PREVIEW, showLivePreview)
            .apply()
        notifyListeners()
    }

    fun loadHistoryRetention(): HistoryRetention =
        HistoryRetention.fromStorageKey(prefs.getString(KEY_HISTORY_RETENTION, null))

    fun saveHistoryRetention(retention: HistoryRetention) {
        prefs.edit().putString(KEY_HISTORY_RETENTION, retention.storageKey).apply()
        notifyListeners()
    }

    fun isFutoConfirmedDone(): Boolean = prefs.getBoolean(KEY_FUTO_DONE, false)

    fun setFutoConfirmedDone(done: Boolean) {
        prefs.edit().putBoolean(KEY_FUTO_DONE, done).apply()
        notifyListeners()
    }

    fun wasMicPermissionRequested(): Boolean = prefs.getBoolean(KEY_MIC_REQUESTED, false)

    fun markMicPermissionRequested() {
        prefs.edit().putBoolean(KEY_MIC_REQUESTED, true).apply()
    }

    fun isServerVerifiedOnce(): Boolean = prefs.getBoolean(KEY_SERVER_VERIFIED, false)

    fun markServerVerifiedOnce() {
        prefs.edit().putBoolean(KEY_SERVER_VERIFIED, true).apply()
    }

    private fun normalizeAutoStopMs(raw: Long): Long =
        if (raw <= 0L) 0L else raw.coerceAtLeast(MIN_NON_ZERO_AUTO_STOP_MS)

    private fun Float.finiteOrDefault(fallback: Float): Float = if (isFinite()) this else fallback

    private fun Float.finiteOrNull(): Float? = if (isFinite()) this else null

    companion object {
        private const val PREFS_NAME = "whisrs_voice_settings"
        private const val KEY_URL = "server_url"
        private const val KEY_MODEL = "model"
        private const val KEY_AUTO_STOP_MS = "auto_stop_silence_ms"
        private const val KEY_RECENT_MODELS = "recent_custom_models"
        private const val KEY_BUBBLE_EDGE = "bubble_docked_edge"
        private const val KEY_BUBBLE_Y_PORTRAIT = "bubble_y_fraction_portrait"
        private const val KEY_BUBBLE_Y_LANDSCAPE = "bubble_y_fraction_landscape"
        private const val KEY_BUBBLE_OPACITY = "bubble_idle_opacity"
        private const val KEY_BUBBLE_SCALE = "bubble_size_scale"
        private const val KEY_BUBBLE_LIVE_PREVIEW = "bubble_show_live_preview"
        private const val KEY_BUBBLE_SNOOZE_SLOTS = "bubble_snooze_slots"
        private const val KEY_BUBBLE_SNOOZE_UNTIL = "bubble_snooze_until_ms"
        private const val KEY_HISTORY_RETENTION = "history_retention"
        private const val KEY_FUTO_DONE = "futo_confirmed_done"
        private const val KEY_MIC_REQUESTED = "mic_permission_requested"
        private const val KEY_SERVER_VERIFIED = "server_verified_once"
        private const val MAX_RECENT_CUSTOM_MODELS = 3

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
