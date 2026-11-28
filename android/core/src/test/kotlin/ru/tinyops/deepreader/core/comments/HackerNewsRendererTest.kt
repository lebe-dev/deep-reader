package ru.tinyops.deepreader.core.comments

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

class HackerNewsRendererTest {
    @Test
    fun matchesOnlyItemPermalinks() {
        val cases = listOf(
            "https://news.ycombinator.com/item?id=49505014" to true,
            "https://www.news.ycombinator.com/item?id=1" to true,
            "http://news.ycombinator.com/item?id=1" to true,
            "https://news.ycombinator.com/item?id=1&p=2" to true,
            "https://news.ycombinator.com/" to false,
            "https://news.ycombinator.com/user?id=pg" to false,
            "https://news.ycombinator.com/item?id=pg" to false,
            "https://news.ycombinator.com/item" to false,
            "https://example.com/item?id=1" to false,
            "https://news.ycombinator.com.evil.test/item?id=1" to false,
            "not a url" to false
        )

        for ((url, expected) in cases) {
            assertEquals(expected, matchHackerNewsUrl(url), url)
        }
    }

    @Test
    fun extractsTheNumericItemId() {
        assertEquals("49505014", extractItemId("https://news.ycombinator.com/item?id=49505014"))
        assertEquals("1", extractItemId("https://www.news.ycombinator.com/item?id=1"))
        assertNull(extractItemId("https://news.ycombinator.com/item?id=pg"))
        assertNull(extractItemId("https://news.ycombinator.com/user?id=1"))
        assertNull(extractItemId("https://example.com/item?id=1"))
    }

    @Test
    fun convertsTheCommentHtmlSubsetToMarkdown() {
        val cases = listOf(
            CommentCase("deleted comment renders nothing", "", ""),
            CommentCase(
                "paragraphs are split on the opening p tag",
                "First thought.<p>Second thought.",
                "First thought.\n\nSecond thought."
            ),
            CommentCase(
                "emphasis becomes markdown emphasis",
                "an <i>emphatic</i> and <b>bold</b> claim",
                "an *emphatic* and **bold** claim"
            ),
            CommentCase(
                "quoted parent stays a blockquote",
                "&gt; <i>the parent said this</i><p>No.",
                "> *the parent said this*\n\nNo."
            ),
            CommentCase(
                "links keep their label",
                "see <a href=\"https://example.org/paper\" rel=\"nofollow\">this paper</a>",
                "see [this paper](https://example.org/paper)"
            ),
            CommentCase(
                "a link without a label falls back to the host",
                "<a href=\"https://www.example.org/paper?utm=1\"></a>",
                "[example.org](https://www.example.org/paper?utm=1)"
            ),
            CommentCase(
                "a bare link is labelled with its host",
                "<a href=\"https://en.wikipedia.org/wiki/Flow_(psychology)\" rel=\"nofollow\">" +
                    "https://en.wikipedia.org/wiki/Flow_(psycho...</a>",
                "[en.wikipedia.org](https://en.wikipedia.org/wiki/Flow_(psychology))"
            ),
            CommentCase(
                "code blocks become fences with their source decoded",
                "look:<pre><code>if x &lt; 3 {\n  return x\n}\n</code></pre>",
                "look:\n\n```\nif x < 3 {\n  return x\n}\n```"
            ),
            CommentCase(
                "escaped markup typed by a commenter is not treated as markup",
                "write &lt;p&gt; to break a paragraph",
                "write <p> to break a paragraph"
            ),
            CommentCase("entities are decoded", "I don&#x27;t agree &amp; here is why", "I don't agree & here is why")
        )

        for (case in cases) {
            assertEquals(case.expected, commentToMarkdown(case.text), case.name)
        }
    }

    @Test
    fun rendersTheThreadFixtureAsNestedMarkdown() {
        val rendered = renderThread(loadThreadFixture())

        assertEquals(11, rendered.commentCount, "the deleted node is not counted")

        val expectedFragments = listOf(
            "Link: [example.com/passion](https://example.com/passion)",
            "When AI makes results readily available, why do I lose my passion?\n\n---",
            "#### alice\n",
            "> #### bob\n",
            "*emphasis*",
            "[paper](https://example.org/paper)",
            "> > *First thought.*",
            "> ```\n>   if x < 3 {\n>     return x\n>   }\n> ```",
            "> > #### carol"
        )
        for (fragment in expectedFragments) {
            assertTrue(rendered.text.contains(fragment), "missing $fragment in:\n${rendered.text}")
        }

        assertFalse(rendered.text.contains("unknown"), "the deleted comment must not get a heading:\n${rendered.text}")
        assertFalse(
            rendered.text.contains("> #### bob\n\n"),
            "an unquoted blank line breaks the nesting:\n${rendered.text}"
        )
    }

    @Test
    fun capsTheQuoteDepthAndMarksDeeperRepliesWithChevrons() {
        val text = renderThread(loadThreadFixture()).text

        assertTrue(text.contains("> > > > > > #### d6\n"), "the last reply within the cap carries no chevron:\n$text")
        assertTrue(text.contains("> > > > > > #### d7 \u203A\n"), "a reply past the cap is marked:\n$text")
        assertFalse(text.contains("> > > > > > > "), "nesting deeper than the cap emitted:\n$text")
    }

    @Test
    fun namesTheThread() {
        val cases = listOf(
            TitleCase(
                "story title is used verbatim",
                HnItem(type = "story", title = "Why do I lose my passion?"),
                "Why do I lose my passion?"
            ),
            TitleCase("story title entities are decoded", HnItem(type = "story", title = "Rust &amp; Go"), "Rust & Go"),
            TitleCase(
                "a comment permalink names its author",
                HnItem(type = "comment", author = "alice"),
                "Comment by alice on Hacker News"
            ),
            TitleCase(
                "an unattributed item falls back to a generic title",
                HnItem(type = "comment"),
                "Hacker News discussion"
            )
        )

        for (case in cases) {
            assertEquals(case.expected, threadTitle(case.item), case.name)
        }
    }

    @Test
    fun rendersACommentPermalinkWithoutAStoryHeader() {
        val item = HnItem(
            type = "comment",
            author = "alice",
            text = "The shared comment.",
            children = listOf(HnItem(type = "comment", author = "bob", text = "A reply to it."))
        )

        val rendered = renderThread(item)

        assertEquals(2, rendered.commentCount)
        assertTrue(rendered.text.startsWith("#### alice"), "the linked comment opens the text:\n${rendered.text}")
        assertTrue(rendered.text.contains("> #### bob"), "its replies are nested under it:\n${rendered.text}")
        assertFalse(rendered.text.contains("---"), "a comment permalink has no story header:\n${rendered.text}")
    }

    @Test
    fun rendersAnAskHnSelfPostAboveTheStoryRule() {
        val item = HnItem(
            type = "story",
            author = "pg",
            title = "Ask HN: What are you working on?",
            text = "Tell us about your project.<p>Any language counts.",
            children = listOf(HnItem(type = "comment", author = "alice", text = "A local reader."))
        )

        val rendered = renderThread(item)

        assertTrue(rendered.text.startsWith("Tell us about your project.\n\nAny language counts.\n\n---\n\n"))
        assertEquals(1, rendered.commentCount)
    }

    @Test
    fun decodesTheAlgoliaItemShape() {
        val story = loadThreadFixture()
        assertEquals(49505014L, story.id)
        assertEquals(101, story.points)
        assertEquals("Why do I lose my passion?", story.title)
        assertEquals(2, story.children.size)

        // Comments arrive without a score, and a deleted one without text.
        val deleted = FIXTURE_JSON.decodeFromString<HnItem>(
            """{"id":7,"type":"comment","author":null,"text":null,"points":null,"children":[]}"""
        )
        assertEquals(7L, deleted.id)
        assertNull(deleted.author)
        assertNull(deleted.text)
        assertNull(deleted.points)
        assertTrue(deleted.children.isEmpty())
    }

    @Test
    fun buildsTheCanonicalItemUrl() {
        assertEquals(
            "https://news.ycombinator.com/item?id=49505014",
            hackerNewsItemUrl("49505014")
        )
    }
}

private data class CommentCase(val name: String, val text: String, val expected: String)

private data class TitleCase(val name: String, val item: HnItem, val expected: String)

private val FIXTURE_JSON = Json { ignoreUnknownKeys = true }

private fun loadThreadFixture(): HnItem {
    val raw = checkNotNull(HackerNewsRendererTest::class.java.getResourceAsStream("/comments/thread.json")) {
        "missing thread fixture"
    }.bufferedReader().use { it.readText() }
    return FIXTURE_JSON.decodeFromString<HnItem>(raw)
}
