package ru.tinyops.deepreader.data.prefs

import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Audio transcription provider settings held in the encrypted config store.
 *
 * The API key stays on the device and leaves it only in requests to [baseUrl].
 * [language] accepts "auto" or an ISO-639-1 code; [baseUrl] points at any
 * OpenAI-compatible endpoint. [outlineModel] optionally names a chat model on
 * the same endpoint that splits a transcript without creator chapters into
 * topical sections.
 */
@Serializable
data class AudioTranscriptionConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val model: String = DEFAULT_MODEL,
    val outlineModel: String = "",
    val apiKey: String = "",
    val language: String = DEFAULT_LANGUAGE,
    val includeTimestamps: Boolean = true,
    val wifiOnly: Boolean = false
) {
    /**
     * Whether this config is ready to transcribe without guaranteed auth failure.
     *
     * Built-in cloud hosts always require an API key; custom self-hosted
     * endpoints only need a valid base URL and a model name.
     */
    val isConfigured: Boolean
        get() {
            if (baseUrl.isBlank() || model.isBlank()) return false
            return hasKey || !requiresApiKey(baseUrl)
        }

    val hasKey: Boolean get() = apiKey.isNotBlank()

    /** Display-safe preview that never reveals more than the key suffix. */
    val keyPreview: String get() = maskSecret(apiKey)

    /** Keeps the key material out of logs and crash reports. */
    override fun toString(): String {
        return "AudioTranscriptionConfig(baseUrl=$baseUrl, model=$model, outlineModel=$outlineModel, " +
            "language=$language, includeTimestamps=$includeTimestamps, wifiOnly=$wifiOnly, hasKey=$hasKey)"
    }

    companion object {
        const val DEFAULT_BASE_URL: String = "https://openrouter.ai/api/v1"
        const val DEFAULT_MODEL: String = "openai/whisper-large-v3"
        const val DEFAULT_LANGUAGE: String = "en"

        /** Requests leave the language unset, letting the provider detect it. */
        const val LANGUAGE_AUTO: String = "auto"

        private val KEY_REQUIRED_HOSTS: Set<String> = setOf(
            "openrouter.ai",
            "api.openai.com",
            "api.groq.com"
        )

        /** Whether [baseUrl] targets a hosted preset that always requires an API key. */
        fun requiresApiKey(baseUrl: String): Boolean {
            val host = baseUrl.trim().toHttpUrlOrNull()?.host?.lowercase() ?: return false
            return KEY_REQUIRED_HOSTS.any { required -> host == required || host.endsWith(".$required") }
        }
    }
}

/** Whether two audio base URLs share the same scheme, host, and port. */
fun sameAudioOrigin(firstBaseUrl: String, secondBaseUrl: String): Boolean {
    val first = firstBaseUrl.trim().toHttpUrlOrNull() ?: return false
    val second = secondBaseUrl.trim().toHttpUrlOrNull() ?: return false
    return first.scheme == second.scheme && first.host == second.host && first.port == second.port
}

/** Ready-made audio provider presets offered by the settings screen. */
enum class AudioProviderPreset(val baseUrl: String, val model: String, val outlineModel: String) {
    OPENROUTER("https://openrouter.ai/api/v1", "openai/whisper-large-v3", "openai/gpt-4o-mini"),
    OPENAI("https://api.openai.com/v1", "whisper-1", "gpt-4o-mini"),
    GROQ("https://api.groq.com/openai/v1", "whisper-large-v3", "llama-3.3-70b-versatile")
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
