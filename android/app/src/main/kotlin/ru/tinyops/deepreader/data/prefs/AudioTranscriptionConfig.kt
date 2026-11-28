package ru.tinyops.deepreader.data.prefs

import kotlinx.serialization.Serializable

/**
 * Audio transcription provider settings held in the encrypted config store.
 *
 * The API key stays on the device and leaves it only in requests to [baseUrl].
 * [language] accepts "auto" or an ISO-639-1 code; [baseUrl] points at any
 * OpenAI-compatible endpoint.
 */
@Serializable
data class AudioTranscriptionConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL,
    val apiKey: String = "",
    val language: String = DEFAULT_LANGUAGE,
    val includeTimestamps: Boolean = true,
    val wifiOnly: Boolean = false
) {
    val isConfigured: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()

    val hasKey: Boolean get() = apiKey.isNotBlank()

    /** Display-safe preview that never reveals more than the key suffix. */
    val keyPreview: String get() = maskSecret(apiKey)

    /** Keeps the key material out of logs and crash reports. */
    override fun toString(): String {
        return "AudioTranscriptionConfig(baseUrl=$baseUrl, model=$model, language=$language, " +
            "includeTimestamps=$includeTimestamps, wifiOnly=$wifiOnly, hasKey=$hasKey)"
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://openrouter.ai/api/v1"
        const val DEFAULT_MODEL: String = "openai/whisper-large-v3"
        const val DEFAULT_LANGUAGE: String = "en"

        /** Requests leave the language unset, letting the provider detect it. */
        const val LANGUAGE_AUTO: String = "auto"
    }
}

/** Ready-made audio provider presets offered by the settings screen. */
enum class AudioProviderPreset(val baseUrl: String, val model: String) {
    OPENROUTER("https://openrouter.ai/api/v1", "openai/whisper-large-v3"),
    OPENAI("https://api.openai.com/v1", "whisper-1"),
    GROQ("https://api.groq.com/openai/v1", "whisper-large-v3")
}

/**
 * Display-safe preview of a secret: four mask bullets followed by the last four
 * characters. Shorter secrets stay fully masked; an empty one renders empty.
 */
fun maskSecret(raw: String): String {
    if (raw.isBlank()) return ""
    if (raw.length <= PREVIEW_SUFFIX_LENGTH) return MASK_PREFIX
    return MASK_PREFIX + raw.takeLast(PREVIEW_SUFFIX_LENGTH)
}

/** Number of trailing secret characters the preview may reveal. */
private const val PREVIEW_SUFFIX_LENGTH = 4

/** Four U+2022 bullet characters. */
private val MASK_PREFIX: String = "\u2022".repeat(PREVIEW_SUFFIX_LENGTH)
