package dev.alexispurslane.whisrs.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ServerSettingsTest {

    @Test
    fun acceptsDefaultSettings() {
        val result = validateSettings(ServerSettings())
        assertTrue(result is ValidationResult.Valid)
        val normalized = (result as ValidationResult.Valid).normalized
        assertEquals(DEFAULT_SERVER_URL, normalized.url)
        assertEquals(DEFAULT_MODEL, normalized.model)
        assertEquals(0L, normalized.autoStopSilenceMs)
    }

    @Test
    fun trimsWhitespaceAndAcceptsWssUrl() {
        val result = validateSettings(
            ServerSettings(
                url = "  wss://mac.example.ts.net/realtime  ",
                model = "  nemotron-en ",
                autoStopSilenceMs = 4000L,
            )
        )
        assertTrue(result is ValidationResult.Valid)
        val normalized = (result as ValidationResult.Valid).normalized
        assertEquals("wss://mac.example.ts.net/realtime", normalized.url)
        assertEquals("nemotron-en", normalized.model)
        assertEquals(4000L, normalized.autoStopSilenceMs)
    }

    @Test
    fun rejectsHttpScheme() {
        val result = validateSettings(ServerSettings(url = "http://mac.example.ts.net:8772/realtime"))
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun rejectsMissingHost() {
        val result = validateSettings(ServerSettings(url = "ws:///realtime"))
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun rejectsBlankModel() {
        val result = validateSettings(ServerSettings(model = "   "))
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun rejectsSubSecondNonZeroAutoStopTimeout() {
        val result = validateSettings(ServerSettings(autoStopSilenceMs = 500L))
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun rejectsNegativeAutoStopTimeout() {
        val result = validateSettings(ServerSettings(autoStopSilenceMs = -1000L))
        assertTrue(result is ValidationResult.Invalid)
    }

    @Test
    fun rejectsEmptyAndMalformedUrls() {
        assertTrue(validateSettings(ServerSettings(url = "   ")) is ValidationResult.Invalid)
        assertTrue(validateSettings(ServerSettings(url = "ws://bad host/realtime")) is ValidationResult.Invalid)
        assertTrue(validateSettings(ServerSettings(url = "mac.example.ts.net:8772")) is ValidationResult.Invalid)
    }

    @Test
    fun acceptsExactMinimumNonZeroAutoStopBoundary() {
        val result = validateSettings(ServerSettings(autoStopSilenceMs = MIN_NON_ZERO_AUTO_STOP_MS))
        assertTrue(result is ValidationResult.Valid)
        assertEquals(1000L, (result as ValidationResult.Valid).normalized.autoStopSilenceMs)
    }

    @Test
    fun parsesKnownModelsAndFallsBackWhenEmpty() {
        assertEquals(
            listOf("lfm3-audio-tidy", "lfm3-audio", "parakeet-eou"),
            parseKnownModels(" lfm3-audio-tidy, , lfm3-audio , lfm3-audio-tidy , parakeet-eou ")
        )
        assertEquals(
            listOf("lfm3-audio-tidy"),
            parseKnownModels(" ,  ", fallback = "lfm3-audio-tidy")
        )
    }
}
