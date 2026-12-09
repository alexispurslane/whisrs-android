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
 *   auto-stopping in the Voice IME, or `0` for manual stop only.
 */
data class ServerSettings(
    val url: String = DEFAULT_SERVER_URL,
    val model: String = DEFAULT_MODEL,
    val autoStopSilenceMs: Long = DEFAULT_AUTO_STOP_SILENCE_MS,
)

/** Which field caused a [ValidationResult.Invalid] failure. */
enum class ValidationField {
    Url,
    Model,
    AutoStop,
}

sealed interface ValidationResult {
    data class Valid(val normalized: ServerSettings) : ValidationResult
    data class Invalid(
        val message: String,
        val field: ValidationField = ValidationField.Url,
    ) : ValidationResult
}

/**
 * Validates and trims raw user settings before connecting or saving.
 */
fun validateSettings(raw: ServerSettings): ValidationResult {
    val trimmedUrl = raw.url.trim()
    val trimmedModel = raw.model.trim()

    if (trimmedUrl.isEmpty()) {
        return ValidationResult.Invalid("Server URL cannot be empty.", ValidationField.Url)
    }

    if (trimmedUrl.any { it == '\n' || it == '\r' || it.isWhitespace() }) {
        return ValidationResult.Invalid("Server URL cannot contain spaces or line breaks.", ValidationField.Url)
    }

    val uri = try {
        URI(trimmedUrl)
    } catch (_: Exception) {
        return ValidationResult.Invalid("Server URL is not a valid WebSocket URI.", ValidationField.Url)
    }

    val scheme = uri.scheme?.lowercase()
    if (scheme != "ws" && scheme != "wss") {
        return ValidationResult.Invalid("Server URL must start with ws:// or wss://.", ValidationField.Url)
    }

    if (uri.host.isNullOrBlank()) {
        return ValidationResult.Invalid("Server URL must include a host name or IP address.", ValidationField.Url)
    }

    if (uri.port != -1 && uri.port !in 1..65535) {
        return ValidationResult.Invalid("Server URL port must be between 1 and 65535.", ValidationField.Url)
    }

    if (trimmedModel.isEmpty()) {
        return ValidationResult.Invalid("Model name cannot be empty.", ValidationField.Model)
    }

    if (raw.autoStopSilenceMs < 0L) {
        return ValidationResult.Invalid("Auto-stop silence timeout cannot be negative.", ValidationField.AutoStop)
    }

    if (raw.autoStopSilenceMs in 1L until MIN_NON_ZERO_AUTO_STOP_MS) {
        return ValidationResult.Invalid(
            "Auto-stop silence timeout must be 0 (off) or at least 1000 ms.",
            ValidationField.AutoStop,
        )
    }

    return ValidationResult.Valid(
        ServerSettings(
            url = trimmedUrl,
            model = trimmedModel,
            autoStopSilenceMs = raw.autoStopSilenceMs,
        ),
    )
}

/**
 * Returns `true` when [url] is the default Android emulator loopback address (`10.0.2.2`), which
 * will not resolve on a physical phone unless replaced by the user or build configuration.
 */
fun isEmulatorDefaultUrl(url: String): Boolean {
    val host = extractUriHost(url) ?: return false
    return host == "10.0.2.2"
}

/**
 * Returns `true` when [url] uses unencrypted `ws://` against a host outside the app's generated
 * cleartext allowlist (loopback, `*.ts.net`, and the build-time [defaultServerUrl] host).
 *
 * Used by Settings to warn users before Android's `network_security_config.xml` rejects the
 * connection at runtime.
 */
fun isCleartextPotentiallyBlocked(
    url: String,
    defaultServerUrl: String = DEFAULT_SERVER_URL,
): Boolean {
    val uri = try {
        URI(url.trim())
    } catch (_: Exception) {
        return false
    }
    if (!uri.scheme.equals("ws", ignoreCase = true)) return false
    val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return false
    if (host == "localhost" || host == "127.0.0.1" || host == "::1" || host == "10.0.2.2") return false
    if (host == "ts.net" || host.endsWith(".ts.net")) return false

    val defaultUri = try {
        URI(defaultServerUrl.trim())
    } catch (_: Exception) {
        null
    }
    if (defaultUri != null && defaultUri.scheme.equals("ws", ignoreCase = true)) {
        val defaultHost = defaultUri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")
        if (!defaultHost.isNullOrEmpty()) {
            val defaultIsIp = ':' in defaultHost || defaultHost.all { it.isDigit() || it == '.' }
            if (host == defaultHost || (!defaultIsIp && host.endsWith(".$defaultHost"))) {
                return false
            }
        }
    }
    return true
}

private fun extractUriHost(url: String): String? =
    try {
        URI(url.trim()).host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]")
    } catch (_: Exception) {
        null
    }
