package ru.tinyops.deepreader.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownDetectorTest {
    @Test
    fun treatsPlainProseAsPlainText() {
        val cases = listOf(
            "This is an ordinary paragraph of prose. It has sentences, commas, " +
                "and even a 3.14 number, but no Markdown structure at all.",
            "The result was good * but not perfect, he said.",
            "We met at 5 - it was late already and everyone had gone home.",
            "Only one **emphasised** word in an otherwise plain paragraph here.",
            ""
        )

        for (text in cases) {
            assertFalse(isMarkdown(text), text)
        }
    }

    @Test
    fun treatsAnyBlockConstructAsMarkdown() {
        val cases = listOf(
            "atx heading" to "# Introduction\n\nSome body text follows the heading here.",
            "heading deeper than h1" to "Intro line.\n\n### Details\n\nMore prose under the subheading.",
            "fenced code block" to "Run this:\n\n```go\nfmt.Println(\"hi\")\n```\n\nDone.",
            "blockquote" to "As they said:\n\n> To be or not to be.\n\nThat is the question.",
            "bullet list with multiple items" to "Shopping list:\n\n- milk\n- eggs\n- bread",
            "ordered list with multiple items" to "Steps:\n\n1. First do this.\n2. Then do that.",
            "table" to "| Name | Age |\n| --- | --- |\n| Ann | 30 |\n| Bob | 25 |",
            "thematic break" to "Above the line.\n\n---\n\nBelow the line."
        )

        for ((name, text) in cases) {
            assertTrue(isMarkdown(text), name)
        }
    }

    @Test
    fun needsSeveralInlineMarkersWithoutBlockStructure() {
        assertTrue(isMarkdown("Use **bold**, some *italic*, and `code` to make the point clearly."))
        assertFalse(isMarkdown("A lone [link](https://example.com) is not enough."))
    }

    @Test
    fun classifiesTheContentFormat() {
        assertEquals("markdown", detectFormat("# Heading\n\nbody"))
        assertEquals("plain", detectFormat("just plain prose without any structure here"))
    }
}
