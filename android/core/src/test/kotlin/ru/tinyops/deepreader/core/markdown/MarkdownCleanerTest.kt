package ru.tinyops.deepreader.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MarkdownCleanerTest {
    @Test
    fun stripsBlockMarkersFromProse() {
        val cases = listOf(
            TextCase(
                "heading markers stripped",
                "# Title\n\n## Subtitle\n\nBody text.",
                "Title\n\nSubtitle\n\nBody text."
            ),
            TextCase("list markers stripped", "- first\n- second\n1. third", "first\nsecond\nthird"),
            TextCase("blockquote markers stripped", "> quoted line\n> > nested", "quoted line\nnested"),
            TextCase("horizontal rule dropped", "Above\n\n---\n\nBelow", "Above\n\nBelow"),
            TextCase(
                "fenced code block dropped",
                "Before.\n\n```go\nfmt.Println(\"x\")\n```\n\nAfter.",
                "Before.\n\nAfter."
            ),
            TextCase(
                "yaml frontmatter stripped",
                "---\ntitle: Hello\nauthor: Jane\n---\nActual content.",
                "Actual content."
            ),
            TextCase(
                "table delimiter row dropped and pipes spaced",
                "| A | B |\n| --- | --- |\n| 1 | 2 |",
                "A   B\n1   2"
            )
        )

        for (case in cases) {
            assertEquals(case.expected, markdownToText(case.input), case.name)
        }
    }

    @Test
    fun stripsInlineMarkersFromProse() {
        val cases = listOf(
            TextCase(
                "inline link keeps text drops url",
                "See [the docs](https://example.com/docs) for more.",
                "See the docs for more."
            ),
            TextCase(
                "image removed entirely",
                "Intro ![alt text](https://example.com/img.png) outro.",
                "Intro  outro."
            ),
            TextCase(
                "emphasis markers removed",
                "This is **bold** and `code` and ~~strike~~.",
                "This is bold and code and strike."
            ),
            TextCase("snake_case preserved", "Call the_function now.", "Call the_function now."),
            TextCase("escaped emphasis and brackets cleaned", "\\_Hello\\_ and \\[note\\]", "Hello and [note]"),
            TextCase(
                "adjacent inline links are spaced",
                "[Books](/book)[Movies](/movies)[Series](/series)",
                "Books Movies Series"
            ),
            TextCase(
                "adjacent tagged inline links are spaced",
                "[#Tag One](/tag/one)[#Tag Two](/tag/two)",
                "#Tag One #Tag Two"
            ),
            TextCase("link before comma keeps no extra space", "[Word](/word),", "Word,"),
            TextCase("link before period keeps no extra space", "[Word](/word).", "Word."),
            TextCase(
                "empty link before titled link adds no leading space",
                "[](https://example.com)[Title](/title)",
                "Title"
            ),
            TextCase("adjacent reference links are spaced", "[One][1][Two][2]", "One Two")
        )

        for (case in cases) {
            assertEquals(case.expected, markdownToText(case.input), case.name)
        }
    }

    @Test
    fun stripsEscapedBlockAndLinkMarkers() {
        val cases = listOf(
            TextCase(
                "escaped heading unescaped then stripped",
                "\\# Hello world\n\nBody text.",
                "Hello world\n\nBody text."
            ),
            TextCase(
                "escaped inline link drops url keeps text",
                "See \\[the docs\\](https://example.com) here.",
                "See the docs here."
            ),
            TextCase(
                "flattened escaped list bullets cleaned",
                "\\# Title \\* By author \\* 33 points",
                "Title  By author  33 points"
            )
        )

        for (case in cases) {
            assertEquals(case.expected, markdownToText(case.input), case.name)
        }
    }

    @Test
    fun unescapesCommonMarkPunctuationOnly() {
        val cases = listOf(
            TextCase("no backslash is unchanged", "plain text", "plain text"),
            TextCase("escaped punctuation unescaped", "\\#\\*\\[\\]\\_", "#*[]_"),
            TextCase("backslash before letter kept", "\\nope", "\\nope"),
            TextCase("double backslash collapses to one", "a\\\\b", "a\\b"),
            TextCase("backslash before unicode kept", "\\\u201Cquote", "\\\u201Cquote"),
            TextCase("unicode content passes through", "caf\u00E9 na\u00EFve", "caf\u00E9 na\u00EFve")
        )

        for (case in cases) {
            assertEquals(case.expected, unescapeMarkdown(case.input), case.name)
        }
    }

    @Test
    fun derivesTheTitleFromTheFirstHeading() {
        val cases = listOf(
            TextCase("plain heading", "# Real Title\n\nBody.", "Real Title"),
            TextCase(
                "escaped heading with flattened metadata",
                "\\# Hell Must Be Destroyed \\* By \\[algekalipso\\](/users/algekalipso) \\* 33 points",
                "Hell Must Be Destroyed"
            ),
            TextCase("no heading returns empty", "Just a paragraph with no heading.", ""),
            TextCase("first heading wins", "# First\n\n## Second", "First")
        )

        for (case in cases) {
            assertEquals(case.expected, titleFromMarkdown(case.input), case.name)
        }
    }

    @Test
    fun recognisesPlaceholderTitles() {
        assertTrue(isPlaceholderTitle(""))
        assertTrue(isPlaceholderTitle("Converted Content"))
        assertTrue(isPlaceholderTitle("converted content"))
        assertFalse(isPlaceholderTitle("Real Title"))
    }

    @Test
    fun stripsFrontmatterWithoutATrailingNewline() {
        assertEquals("Body.", stripFrontmatter("---\ntitle: Hello\n---\nBody."))
        assertEquals("Body.", stripFrontmatter("---\ntitle: Hello\n---Body."))
        assertEquals("# Heading\n\nBody.", stripFrontmatter("# Heading\n\nBody."))
    }

    @Test
    fun collapsesRunsOfBlankLines() {
        assertEquals("one\n\ntwo", collapseBlankLines("\n\none\n\n\n\ntwo\n\n"))
        assertEquals("", collapseBlankLines("   \n\n"))
    }

    @Test
    fun keepsIntrawordUnderscoresAndDropsEmphasisOnes() {
        assertEquals("the_function", stripEmphasisUnderscores("the_function"))
        assertEquals("italic", stripEmphasisUnderscores("_italic_"))
        assertEquals("a_b", stripEmphasisUnderscores("__a_b__"))
        assertEquals("plain", stripEmphasisUnderscores("plain"))
    }
}

private data class TextCase(val name: String, val input: String, val expected: String)
