package ru.tinyops.deepreader.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FrontmatterTest {
    @Test
    fun parsesObsidianWebClipperFrontmatter() {
        val input = """
            ---
            title: "Why tech bros are obsessed with \"taste\""
            source: "https://kylechayka.substack.com/p/why-tech-bros-are-obsessed-with-taste"
            author:
              - "[[Kyle Chayka]]"
            published: 2026-03-26
            tags:
              - "clippings"
            ---
            *This is the work newsletter of **Kyle Chayka**.*

            Body paragraph.
        """.trimIndent()

        val result = parseFrontmatter(input)

        assertTrue(result.found)
        assertEquals("""Why tech bros are obsessed with "taste"""", result.title)
        assertEquals("https://kylechayka.substack.com/p/why-tech-bros-are-obsessed-with-taste", result.sourceUrl)
        assertEquals("Kyle Chayka", result.author)
        assertEquals("*This is the work newsletter of **Kyle Chayka**.*\n\nBody paragraph.", result.body)
    }

    @Test
    fun parsesInlineListAndSingleQuotes() {
        val input = """
            ---
            title: 'It''s here'
            author: ["[[Alice Smith|Alice]]", 'Bob']
            url: https://example.com
            ---
            Hello.
        """.trimIndent()
        val result = parseFrontmatter(input)

        assertTrue(result.found)
        assertEquals("It's here", result.title)
        assertEquals("Alice, Bob", result.author)
        assertEquals("https://example.com", result.sourceUrl)
        assertEquals("Hello.", result.body)
    }

    @Test
    fun handlesCrlfLineEndings() {
        val input = "---\r\ntitle: CRLF Title\r\n---\r\n\r\nBody text."
        val result = parseFrontmatter(input)

        assertTrue(result.found)
        assertEquals("CRLF Title", result.title)
        assertEquals("Body text.", result.body)
    }

    @Test
    fun ignoresHorizontalRulesWithProse() {
        val input = "---\n\nJust prose.\n\n---\n\nMore."
        val result = parseFrontmatter(input)

        assertFalse(result.found)
        assertEquals(input, result.body)
    }

    @Test
    fun ignoresNonHttpSourceUrl() {
        val input = "---\ntitle: T\nsource: javascript:alert(1)\n---\nBody."
        val result = parseFrontmatter(input)

        assertTrue(result.found)
        assertEquals("", result.sourceUrl)
    }

    @Test
    fun fallsBackToUrlWhenSourceHasNoHostOrWhitespace() {
        val input = "---\ntitle: T\nsource: https:///path\nurl: https://example.com/post\n---\nBody."
        val result = parseFrontmatter(input)

        assertTrue(result.found)
        assertEquals("https://example.com/post", result.sourceUrl)
    }
}
