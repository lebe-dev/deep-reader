package ru.tinyops.deepreader.data.prefs

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AudioTranscriptionConfigTest {
    @Test
    fun cloudPresetsAlwaysRequireAnApiKey() {
        assertTrue(AudioTranscriptionConfig.requiresApiKey("https://openrouter.ai/api/v1"))
        assertTrue(AudioTranscriptionConfig.requiresApiKey("https://api.openrouter.ai/api/v1"))
        assertTrue(AudioTranscriptionConfig.requiresApiKey("https://api.openai.com/v1"))
        assertTrue(AudioTranscriptionConfig.requiresApiKey("HTTPS://API.OPENAI.COM/v1"))
        assertTrue(AudioTranscriptionConfig.requiresApiKey(AudioProviderPreset.OPENROUTER.baseUrl))
        assertTrue(AudioTranscriptionConfig.requiresApiKey(AudioProviderPreset.OPENAI.baseUrl))
    }

    @Test
    fun selfHostedEndpointsDoNotRequireAnApiKey() {
        assertFalse(AudioTranscriptionConfig.requiresApiKey("http://192.168.1.10:8080/v1"))
        assertFalse(AudioTranscriptionConfig.requiresApiKey("https://api.my-openai.example/v1"))
        assertFalse(AudioTranscriptionConfig.requiresApiKey("not a url"))
        assertFalse(AudioTranscriptionConfig.requiresApiKey(""))
    }

    @Test
    fun isConfiguredChecksTheEndpointModelAndKey() {
        val openRouter = AudioTranscriptionConfig(apiKey = "")
        val custom = AudioTranscriptionConfig(baseUrl = "http://localhost:8080/v1", apiKey = "")

        assertFalse(openRouter.isConfigured)
        assertTrue(openRouter.copy(apiKey = "key").isConfigured)
        assertTrue(custom.isConfigured)
        assertFalse(custom.copy(model = "").isConfigured)
        assertFalse(custom.copy(baseUrl = "").isConfigured)
    }

    @Test
    fun keyPreviewRevealsAtMostTheLastFourCharacters() {
        assertEquals("", maskSecret(""))
        assertEquals("", maskSecret("   "))
        assertEquals("••••", maskSecret("abc"))
        assertEquals("••••", maskSecret("abcd"))
        assertEquals("••••wxyz", maskSecret("0123456789wxyz"))
        assertEquals("••••", AudioTranscriptionConfig(apiKey = "abc").keyPreview)
        assertEquals("••••cret", AudioTranscriptionConfig(apiKey = "secret").keyPreview)
    }

    @Test
    fun toStringNeverLeaksTheApiKey() {
        val rendered = AudioTranscriptionConfig(apiKey = "super-secret-key").toString()

        assertFalse(rendered.contains("super-secret-key"))
        assertTrue(rendered.contains("hasKey=true"))
    }

    @Test
    fun sameAudioOriginComparesSchemeHostAndPort() {
        assertTrue(sameAudioOrigin("https://example.com/v1", "https://example.com/other"))
        assertTrue(sameAudioOrigin(" https://example.com:443/v1 ", "https://example.com/v2"))
        assertFalse(sameAudioOrigin("https://example.com/v1", "http://example.com/v1"))
        assertFalse(sameAudioOrigin("https://example.com/v1", "https://example.com:8443/v1"))
        assertFalse(sameAudioOrigin("https://example.com/v1", "https://other.example/v1"))
        assertFalse(sameAudioOrigin("not a url", "https://example.com/v1"))
    }
}
