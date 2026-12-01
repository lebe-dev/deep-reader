package ru.tinyops.deepreader.core.text

import kotlin.test.Test
import kotlin.test.assertEquals

class TextUtilsTest {
    @Test
    fun lowercasesEveryCodePointOneToOne() {
        assertEquals("münchen", lowercaseCodePoints("MÜNCHEN"))
        assertEquals("straße", lowercaseCodePoints("STRAẞE"))
        assertEquals("hello", lowercaseCodePoints("HELLO"))
        assertEquals("", lowercaseCodePoints(""))
    }

    @Test
    fun trimSpaceRemovesUnicodeWhitespaceOnly() {
        assertEquals("hello", trimSpace("  \t\n hello \r\n "))
        assertEquals("hello", trimSpace("\u00A0hello\u00A0"))
        assertEquals("hello world", trimSpace("hello world"))
        assertEquals("", trimSpace("   "))
        assertEquals("", trimSpace(""))
    }

    @Test
    fun trimSpaceKeepsInteriorWhitespace() {
        assertEquals("a  b\tc", trimSpace("\u2003a  b\tc\u2003"))
    }
}
