package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import ru.tinyops.deepreader.core.reader.InlineSegment

/**
 * Device checks for the token hit testing that a narrow reading column forces
 * onto more than one line.
 */
@RunWith(AndroidJUnit4::class)
class TokenTextHitTestTest {
    @get:Rule
    val compose = createComposeRule()

    private val styles = TokenTextStyles.of(ReaderPalette.LIGHT)

    @Test
    fun tappingAWrappedLineReportsAWordFromThatLine() {
        val inline = manyWords(30)
        val model = buildTokenText(inline, ReaderMarks.EMPTY, styles)
        var tapped: TokenTap? = null

        compose.setContent {
            MaterialTheme {
                TokenText(
                    model = model,
                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
                    modifier = Modifier.width(120.dp).testTag(TOKEN_TEXT_TAG),
                    env = TokenTextEnv(
                        options = TokenTextOptions(styles = styles, palette = ReaderPalette.LIGHT),
                        actions = TokenTextActions(onTokenTap = { tapped = it })
                    )
                )
            }
        }

        compose.onNodeWithTag(TOKEN_TEXT_TAG).assertIsDisplayed()
        // The column fits only a few words per line, so this tap lands on a
        // wrapped line and must still resolve to the word drawn there.
        compose.onNodeWithTag(TOKEN_TEXT_TAG).performTouchInput { click(Offset(8f, 56f)) }

        compose.runOnIdle {
            val tap = assertNotNull(tapped, "a wrapped line must resolve to a word")
            assertTrue(tap.tokenIndex > 0, "expected a word after the first line, got ${tap.tokenIndex}")
            assertTrue(tap.anchor.width > 0f && tap.anchor.height > 0f, "the screen anchor must be a real rectangle")
        }
    }

    @Test
    fun tappingALinkReportsTheLinkBeforeTheWordUnderIt() {
        val inline = listOf(
            InlineSegment.Link("post", "https://example.com/post"),
            InlineSegment.Gap(" "),
            InlineSegment.Word("here", 0)
        )
        val model = buildTokenText(inline, ReaderMarks.EMPTY, styles)
        var opened: String? = null
        var tapped: TokenTap? = null

        compose.setContent {
            MaterialTheme {
                TokenText(
                    model = model,
                    textStyle = TextStyle(fontSize = 16.sp, lineHeight = 24.sp),
                    modifier = Modifier.testTag(TOKEN_TEXT_TAG),
                    env = TokenTextEnv(
                        options = TokenTextOptions(styles = styles, palette = ReaderPalette.LIGHT),
                        actions = TokenTextActions(
                            onTokenTap = { tapped = it },
                            onLinkTap = { opened = it }
                        )
                    )
                )
            }
        }

        compose.onNodeWithTag(TOKEN_TEXT_TAG).assertIsDisplayed()
        compose.onNodeWithTag(TOKEN_TEXT_TAG).performTouchInput { click(Offset(6f, 8f)) }

        compose.runOnIdle {
            assertEquals("https://example.com/post", opened)
            assertNull(tapped)
        }
    }

    private fun manyWords(count: Int): List<InlineSegment> = buildList {
        repeat(count) { index ->
            if (index > 0) add(InlineSegment.Gap(" "))
            add(InlineSegment.Word("word$index", index))
        }
    }

    private companion object {
        const val TOKEN_TEXT_TAG = "reader-token-text"
    }
}
