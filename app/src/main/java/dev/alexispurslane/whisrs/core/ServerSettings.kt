package dev.alexispurslane.whisrs.core

import dev.alexispurslane.whisrs.BuildConfig
import java.net.URI

val DEFAULT_SERVER_URL: String = BuildConfig.DEFAULT_SERVER_URL
val DEFAULT_MODEL: String = BuildConfig.DEFAULT_MODEL
const val DEFAULT_AUTO_STOP_SILENCE_MS = 0L
const val MIN_NON_ZERO_AUTO_STOP_MS = 1000L

fun parseKnownModels(raw: String, fallback: String = DEFAULT_MODEL): List<String> {
    val parsed = raw
        .split(',')
        .map(String::trim)
        .filter(String::isNotEmpty)
        .distinct()
    return if (parsed.isNotEmpty()) parsed else listOf(fallback)
}

val KNOWN_MODELS: List<String> = parseKnownModels(BuildConfig.KNOWN_MODELS, DEFAULT_MODEL)

/**
 * Connection and behavior settings for a Realtime dictation session.
 *
 * @property url WebSocket endpoint using `ws://` or `wss://`.
 * @property model Model identifier sent in `session.update`.
 * @property autoStopSilenceMs Continuous silence duration after speech in milliseconds before
 *   auto-stopping, or `0` for manual stop only.
 */
data class ServerSettings(
    val url: String = DEFAULT_SERVER_URL,
    val model: String = DEFAULT_MODEL,
    val autoStopSilenceMs: Long = DEFAULT_AUTO_STOP_SILENCE_MS,
)

sealed interface ValidationResult {
    data class Valid(val normalized: ServerSettings) : ValidationResult
    data class Invalid(val message: String) : ValidationResult
}

/**
 * Validates and trims raw user settings before connecting or saving.
 */
fun validateSettings(raw: ServerSettings): ValidationResult {
    val trimmedUrl = raw.url.trim()
    val trimmedModel = raw.model.trim()

    if (trimmedUrl.isEmpty()) {
        return ValidationResult.Invalid("Server URL cannot be empty.")
    }

    val uri = try {
        URI(trimmedUrl)
    } catch (_: Exception) {
        return ValidationResult.Invalid("Server URL is not a valid WebSocket URI.")
    }

    val scheme = uri.scheme?.lowercase()
    if (scheme != "ws" && scheme != "wss") {
        return ValidationResult.Invalid("Server URL must start with ws:// or wss://.")
    }

    if (uri.host.isNullOrBlank()) {
        return ValidationResult.Invalid("Server URL must include a host name or IP address.")
    }

    if (trimmedModel.isEmpty()) {
        return ValidationResult.Invalid("Model name cannot be empty.")
    }

    if (raw.autoStopSilenceMs < 0L) {
        return ValidationResult.Invalid("Auto-stop silence timeout cannot be negative.")
    }

    if (raw.autoStopSilenceMs in 1L until MIN_NON_ZERO_AUTO_STOP_MS) {
        return ValidationResult.Invalid("Auto-stop silence timeout must be 0 (off) or at least 1000 ms.")
    }

    return ValidationResult.Valid(
        ServerSettings(
            url = trimmedUrl,
            model = trimmedModel,
            autoStopSilenceMs = raw.autoStopSilenceMs,
        )
    )
}
