package ru.tinyops.deepreader.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ExtractionQualityTest {
    @Test
    fun healthyProseIsNotSuspect() {
        val markdown = """
            # Compiler Basics

            A compiler turns source code into machine instructions. The front end parses
            the input and checks its grammar carefully.

            See [the specification](https://example.com/spec) for the exact language rules.
            The back end then optimizes the intermediate form and emits the final binary.
        """.trimIndent()
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertFalse(quality.isSuspect)
        assertEquals("", quality.reason)
        assertEquals(1, quality.linkCount)
        assertEquals(0, quality.gluedLinkCount)
        assertFalse(quality.trailingTruncated)
    }

    @Test
    fun megaMenuLinkDumpFlagsHighLinkDensity() {
        val markdown = "[Books](/books)[Movies](/movies)[Series](/series)[Games](/games)" +
            "[Comics](/comics)[Music](/music)[Podcasts](/podcasts)[Reviews](/reviews)"
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertTrue(quality.isSuspect)
        assertEquals("high_link_density", quality.reason)
        assertEquals(8, quality.linkCount)
        assertTrue(quality.linkDensity > MAX_LINK_DENSITY)
        assertTrue(quality.gluedLinkCount >= GLUED_LINK_THRESHOLD)
    }

    @Test
    fun longTextWithoutSentencesFlagsLowSentenceDensity() {
        val markdown = List(45) { "item$it" }.joinToString(" ")
        val quality = evaluateExtractionQuality(markdown, markdown)

        assertTrue(quality.isSuspect)
        assertEquals("low_sentence_density", quality.reason)
    }

    @Test
    fun gluedLinksInShortProseFlagsGluedLinks() {
        val markdown = "Intro paragraph with real content. Second sentence adds prose context here. " +
            "[One](/1)[Two](/2)[Three](/3)[Four](/4)[Five](/5) " +
            "Closing sentence wraps everything up nicely."
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertTrue(quality.isSuspect)
        assertEquals("glued_links", quality.reason)
        assertEquals(4, quality.gluedLinkCount)
    }

    @Test
    fun truncatedFragmentFlagsTruncatedEnding() {
        val markdown = "This is a real sentence about compilers. " +
            "This second sentence begins explaining optimization passes and then suddenly cuts off mid"
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertTrue(quality.isSuspect)
        assertEquals("truncated_ending", quality.reason)
        assertTrue(quality.trailingTruncated)
    }

    @Test
    fun shortTrailingFooterAfterSentenceDoesNotFlagTruncatedEnding() {
        val markdown = """
            People will never not worry about it. There will always be a reason it's all about to collapse.

            Toast this post

            ```json
            {"@type":"Article"}
            ```
        """.trimIndent()
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertFalse(quality.isSuspect)
        assertFalse(quality.trailingTruncated)
    }

    @Test
    fun longTrailingLineAfterSentenceFlagsTruncatedEnding() {
        val markdown = """
            This article starts with a complete first paragraph and ends cleanly.

            This second paragraph begins explaining another idea in detail and cuts off mid
        """.trimIndent()
        val text = markdownToText(markdown)

        val quality = evaluateExtractionQuality(markdown, text)

        assertTrue(quality.isSuspect)
        assertEquals("truncated_ending", quality.reason)
    }

    @Test
    fun shortFragmentDoesNotFlagTruncatedEnding() {
        val markdown = "Short heading without period"
        val quality = evaluateExtractionQuality(markdown, markdown)

        assertFalse(quality.trailingTruncated)
        assertFalse(quality.isSuspect)
    }

    @Test
    fun shouldChooseFallbackPrefersHealthyOrMuchLongerFallback() {
        val suspectShort = ExtractionQuality(
            wordCount = 40,
            sentenceCount = 0,
            linkCount = 10,
            linkDensity = 0.8,
            gluedLinkCount = 5,
            trailingTruncated = false,
            reason = "high_link_density"
        )
        val healthyLonger = ExtractionQuality(
            wordCount = 50,
            sentenceCount = 4,
            linkCount = 0,
            linkDensity = 0.0,
            gluedLinkCount = 0,
            trailingTruncated = false,
            reason = ""
        )
        val healthySlightlyShorter = healthyLonger.copy(wordCount = 36)
        val healthyShorter = healthyLonger.copy(wordCount = 30)
        val suspectMuchLonger = suspectShort.copy(wordCount = 60, reason = "truncated_ending")
        val suspectSlightlyLonger = suspectShort.copy(wordCount = 50, reason = "truncated_ending")
        val emptyFallback = healthyLonger.copy(wordCount = 0)

        assertTrue(shouldChooseFallback(suspectShort, healthyLonger))
        assertTrue(shouldChooseFallback(suspectShort, healthySlightlyShorter))
        assertFalse(shouldChooseFallback(suspectShort, healthyShorter))
        assertTrue(shouldChooseFallback(suspectShort, suspectMuchLonger))
        assertFalse(shouldChooseFallback(suspectShort, suspectSlightlyLonger))
        assertFalse(shouldChooseFallback(suspectShort, emptyFallback))
    }
}
