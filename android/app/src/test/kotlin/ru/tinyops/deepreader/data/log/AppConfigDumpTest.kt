package ru.tinyops.deepreader.data.log

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.encodeToString
import org.junit.Test
import ru.tinyops.deepreader.core.model.ServerInfo
import ru.tinyops.deepreader.core.serialization.DeepReaderJson
import ru.tinyops.deepreader.data.prefs.DevicePrefs

class AppConfigDumpTest {
    @Test
    fun serverUrlLosesCredentialsQueryAndFragment() {
        assertEquals(
            "https://example.com:8443/deep",
            sanitizeServerUrl("https://user:pass@example.com:8443/deep?token=abc#frag")
        )
    }

    @Test
    fun dumpOmitsServerSecretsAndTheAccountName() {
        val dump = AppConfigDump(
            generatedAt = "2026-11-30T10:00:00Z",
            app = AppBuildConfig("ru.tinyops.deepreader", "1.2.3", 10203, debug = false),
            device = AppDeviceConfig("Google", "Pixel", "husky", "husky", "16", 36, "en-US", "UTC"),
            account = AppAccountConfig("SERVER", "https://reader.example", authenticated = true, passkeyEnabled = true),
            devicePrefs = DevicePrefs(lastLoginUsername = "private-user").toConfig(),
            server = serverInfo().toConfig()
        )

        val json = DeepReaderJson.encodeToString(dump)

        assertFalse(json.contains("secret-dsn"))
        assertFalse(json.contains("frontend-dsn"))
        assertFalse(json.contains("/srv/private"))
        assertFalse(json.contains("private-user"))
        assertFalse(json.contains("auth_token"))
        assertTrue(json.contains("\"version\":\"9.9.9\""))
        assertTrue(json.contains("\"log_level\":\"info\""))
    }

    private fun serverInfo(): ServerInfo = ServerInfo(
        httpPort = 8080,
        databasePath = "/srv/private/deep-reader.db",
        trustProxy = false,
        trustedProxies = emptyList(),
        loginMaxAttempts = 5,
        loginAttemptWindow = "15m",
        loginLockoutDuration = "15m",
        llmApiBaseUrl = "https://api.example",
        llmModel = "model",
        llmMaxConcurrent = 2,
        llmRequestTimeout = "60s",
        llmMaxRetries = 3,
        llmChunkTokens = 400,
        readabilityTimeout = "30s",
        enrichmentVersion = 1,
        enrichmentPromptDefault = "prompt",
        summaryPromptDefault = "summary",
        normalizePromptDefault = "normalize",
        translatePromptDefault = "translate",
        chatPromptDefault = "chat",
        botWallSignaturesDefault = "captcha",
        markdownEnabled = true,
        markdownBaseUrl = "https://markdown.new",
        markdownTimeout = "30s",
        markdownDailyLimit = 500,
        markdownCostPerArticle = 1,
        logLevel = "info",
        logFormat = "text",
        sentryDsn = "secret-dsn",
        sentryFrontendDsn = "frontend-dsn",
        sentryEnvironment = "production",
        version = "9.9.9"
    )
}
