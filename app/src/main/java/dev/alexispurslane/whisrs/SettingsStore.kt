package dev.alexispurslane.whisrs

import android.content.Context
import dev.alexispurslane.whisrs.core.DEFAULT_AUTO_STOP_SILENCE_MS
import dev.alexispurslane.whisrs.core.DEFAULT_MODEL
import dev.alexispurslane.whisrs.core.DEFAULT_SERVER_URL
import dev.alexispurslane.whisrs.core.ServerSettings

/**
 * Single authoritative local store for [ServerSettings], shared by [SettingsActivity] and [VoiceImeService].
 */
class SettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): ServerSettings = ServerSettings(
        url = prefs.getString(KEY_URL, DEFAULT_SERVER_URL) ?: DEFAULT_SERVER_URL,
        model = prefs.getString(KEY_MODEL, DEFAULT_MODEL) ?: DEFAULT_MODEL,
        autoStopSilenceMs = prefs.getLong(KEY_AUTO_STOP_MS, DEFAULT_AUTO_STOP_SILENCE_MS),
    )

    fun save(settings: ServerSettings) {
        prefs.edit()
            .putString(KEY_URL, settings.url)
            .putString(KEY_MODEL, settings.model)
            .putLong(KEY_AUTO_STOP_MS, settings.autoStopSilenceMs)
            .apply()
    }

    private companion object {
        const val PREFS_NAME = "whisrs_voice_settings"
        const val KEY_URL = "server_url"
        const val KEY_MODEL = "model"
        const val KEY_AUTO_STOP_MS = "auto_stop_silence_ms"
    }
}
