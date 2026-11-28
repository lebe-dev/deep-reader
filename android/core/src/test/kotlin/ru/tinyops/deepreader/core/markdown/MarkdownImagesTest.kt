package ru.tinyops.deepreader.core.markdown

import kotlin.test.Test
import kotlin.test.assertEquals

class MarkdownImagesTest {
    @Test
    fun collectsImageUrlsInReadingOrder() {
        val text = """
            # Post

            Intro ![first](https://example.com/first.png) and
            ![second](https://cdn.example.com/second.jpg "A title").
        """.trimIndent()

        assertEquals(
            listOf("https://example.com/first.png", "https://cdn.example.com/second.jpg"),
            extractMarkdownImageUrls(text)
        )
    }

    @Test
    fun keepsOnlyTheFirstOccurrenceOfARepeatedUrl() {
        val text = "![a](https://example.com/a.png) ![b](https://example.com/b.png) " +
            "![again](https://example.com/a.png)"

        assertEquals(listOf("https://example.com/a.png", "https://example.com/b.png"), extractMarkdownImageUrls(text))
    }

    @Test
    fun ignoresImagesThatCannotBeFetched() {
        val text = """
            ![relative](/images/local.png)
            ![data](data:image/png;base64,AAAA)
            ![script](javascript:alert(1))
            ![ftp](ftp://example.com/archive.png)
            ![secure](HTTPS://example.com/secure.png)
        """.trimIndent()

        assertEquals(listOf("HTTPS://example.com/secure.png"), extractMarkdownImageUrls(text))
    }

    @Test
    fun ignoresImagesInsideFencedCodeBlocks() {
        val text = """
            ```
            ![sample](https://example.com/in-backticks.png)
            ```

            ~~~
            ![sample](https://example.com/in-tildes.png)
            ~~~

            ![real](https://example.com/real.png)
        """.trimIndent()

        assertEquals(listOf("https://example.com/real.png"), extractMarkdownImageUrls(text))
    }

    @Test
    fun ignoresPlainLinks() {
        val text = "Read [the docs](https://example.com/docs) and see ![real](https://example.com/pic.png)."

        assertEquals(listOf("https://example.com/pic.png"), extractMarkdownImageUrls(text))
    }

    @Test
    fun returnsNothingForTextWithoutImages() {
        assertEquals(emptyList(), extractMarkdownImageUrls("Just prose, no images at all."))
        assertEquals(emptyList(), extractMarkdownImageUrls(""))
    }
}
