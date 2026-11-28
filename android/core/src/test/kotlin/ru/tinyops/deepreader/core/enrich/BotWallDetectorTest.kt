package ru.tinyops.deepreader.core.enrich

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import ru.tinyops.deepreader.core.pipeline.PipelineDefaults

class BotWallDetectorTest {
    @Test
    fun parsesOneSignaturePerLine() {
        val parsed = parseBotWallSignatures("Are You A Robot?\n\n  blocked by acme  \n")
        assertEquals(listOf("are you a robot?", "blocked by acme"), parsed)
    }

    @Test
    fun fallsBackToTheBuiltInSignaturesWhenTheOverrideIsBlank() {
        assertEquals(PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES, botWallSignaturesOrDefault(""))
        assertEquals(PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES, botWallSignaturesOrDefault("  \n\n"))
    }

    @Test
    fun prefersTheCustomOverride() {
        assertEquals(listOf("blocked by acme"), botWallSignaturesOrDefault("\n Blocked By Acme \n"))
    }

    @Test
    fun shipsFifteenBuiltInSignatures() {
        assertEquals(15, PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES.size)
        assertTrue(PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES.all { it == it.lowercase() })
    }

    @Test
    fun flagsAVercelSecurityCheckpoint() {
        val reason = detectBotWall(
            title = "Converted Content",
            text = "We're verifying your browser\nWebsite owner? Click here to fix\n" +
                "Vercel Security Checkpoint\nlhr1::1780563122",
            signatures = PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES
        )
        assertEquals("vercel security checkpoint", reason)
    }

    @Test
    fun flagsACloudflareChallengeInTheBody() {
        val reason = detectBotWall(
            title = "Just a moment...",
            text = "Checking your browser before accessing the site.",
            signatures = PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES
        )
        assertEquals("just a moment...", reason)
    }

    @Test
    fun flagsASignatureInTheTitleOnly() {
        val reason = detectBotWall(
            title = "Attention Required! | Cloudflare",
            text = "Please wait.",
            signatures = PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES
        )
        assertEquals("attention required! | cloudflare", reason)
    }

    @Test
    fun leavesRealContentAlone() {
        assertEquals(
            "",
            detectBotWall(
                title = "On compiler design",
                text = "This essay argues that register allocation is hard and important.",
                signatures = PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES
            )
        )
    }

    @Test
    fun doesNotFlagALongArticleMentioningASignature() {
        val text = "word ".repeat(BOT_WALL_MAX_WORDS + 10) + " ddos protection by cloudflare"
        assertEquals("", detectBotWall("How Cloudflare works", text, PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES))
    }

    @Test
    fun aCustomSignatureDoesNotMatchTheDefaults() {
        assertEquals(
            "",
            detectBotWall("Are you a robot?", "Please confirm.", PipelineDefaults.DEFAULT_BOT_WALL_SIGNATURES)
        )
        assertEquals(
            "are you a robot?",
            detectBotWall("Are you a robot?", "Please confirm.", parseBotWallSignatures("Are You A Robot?"))
        )
    }

    @Test
    fun doesNotFlagWithoutSignatures() {
        assertEquals("", detectBotWall("Just a moment...", "Checking your browser.", emptyList()))
    }
}
