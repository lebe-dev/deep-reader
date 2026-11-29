package ru.tinyops.deepreader.ui.library

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CardBackgroundTest {
    @Test
    fun anUnpinnedCardKeepsTheContainerFill() {
        val base = Color(0xFFFAF9F6)

        assertEquals(base, cardBackground(base, pinned = false))
    }

    @Test
    fun aPinnedCardIsDarkerInLightPalettes() {
        val base = Color(0xFFFAF9F6)

        val pinned = cardBackground(base, pinned = true)

        assertTrue(pinned.luminance() < base.luminance())
    }

    @Test
    fun aPinnedCardIsDarkerInDarkPalettes() {
        val base = Color(0xFF171717)

        val pinned = cardBackground(base, pinned = true)

        assertTrue(pinned.luminance() < base.luminance())
    }
}
