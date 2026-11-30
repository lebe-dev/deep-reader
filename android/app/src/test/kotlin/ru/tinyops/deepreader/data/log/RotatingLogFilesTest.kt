package ru.tinyops.deepreader.data.log

import java.io.File
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class RotatingLogFilesTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun rotationKeepsTheNewestFilesAndReadsThemOldestFirst() {
        val sink = RotatingLogFiles(tempFolder.root, maxBytes = 10, maxFiles = 3)

        sink.append("one")
        sink.append("two")
        sink.append("three")
        sink.append("four")

        assertEquals("one\ntwo\nthree\nfour\n", sink.readAll())
        assertTrue(File(tempFolder.root, "app.log.2").isFile)
        assertFalse(File(tempFolder.root, "app.log.3").exists())
    }

    @Test
    fun clearRemovesRetainedFiles() {
        val sink = RotatingLogFiles(tempFolder.root, maxBytes = 1024, maxFiles = 3)
        sink.append("entry")

        sink.clear()

        assertEquals("", sink.readAll())
        assertFalse(File(tempFolder.root, "app.log").exists())
    }
}
