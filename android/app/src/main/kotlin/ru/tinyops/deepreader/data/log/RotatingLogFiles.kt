package ru.tinyops.deepreader.data.log

import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStreamWriter

/**
 * Append-only rotating log files.
 *
 * The current file is `app.log`; older files take numeric suffixes with the
 * highest suffix holding the oldest records. The sink keeps at most [maxFiles]
 * files and starts a new one once [maxBytes] would be exceeded.
 */
internal class RotatingLogFiles(
    private val directory: File,
    private val maxBytes: Long,
    private val maxFiles: Int
) {
    private var writer: BufferedWriter? = null
    private var currentBytes: Long = 0

    @Synchronized
    fun append(line: String) {
        try {
            writerOrOpen()
            val byteCount = line.toByteArray(Charsets.UTF_8).size + 1L
            if (currentBytes > 0 && currentBytes + byteCount > maxBytes) rotate()
            val target = writerOrOpen()
            target.write(line)
            target.newLine()
            target.flush()
            currentBytes += byteCount
        } catch (_: IOException) {
            closeQuietly()
        }
    }

    /** Concatenates the retained files from oldest to newest. */
    @Synchronized
    fun readAll(): String {
        closeQuietly()
        val result = StringBuilder()
        for (index in maxFiles - 1 downTo 1) {
            val file = File(directory, "$CURRENT_NAME.$index")
            if (file.isFile) result.append(file.readText())
        }
        val current = File(directory, CURRENT_NAME)
        if (current.isFile) result.append(current.readText())
        return result.toString()
    }

    @Synchronized
    fun close() {
        closeQuietly()
    }

    /** Removes every retained file; tests only. */
    @Synchronized
    fun clear() {
        closeQuietly()
        currentBytes = 0
        directory.listFiles()?.forEach { it.delete() }
    }

    private fun openWriter(): BufferedWriter {
        directory.mkdirs()
        val current = File(directory, CURRENT_NAME)
        currentBytes = current.length()
        return BufferedWriter(
            OutputStreamWriter(FileOutputStream(current, true), Charsets.UTF_8)
        ).also { writer = it }
    }

    private fun writerOrOpen(): BufferedWriter = writer ?: openWriter()

    private fun rotate() {
        closeQuietly()
        val current = File(directory, CURRENT_NAME)
        if (maxFiles <= 1) {
            current.delete()
            currentBytes = 0
            return
        }
        File(directory, "$CURRENT_NAME.${maxFiles - 1}").delete()
        for (index in maxFiles - 2 downTo 1) {
            val from = File(directory, "$CURRENT_NAME.$index")
            if (from.isFile) from.renameTo(File(directory, "$CURRENT_NAME.${index + 1}"))
        }
        if (current.isFile) current.renameTo(File(directory, "$CURRENT_NAME.1"))
        currentBytes = 0
    }

    private fun closeQuietly() {
        try {
            writer?.close()
        } catch (_: IOException) {
            // The sink is best effort; a broken log file must never break the app.
        } finally {
            writer = null
        }
    }

    private companion object {
        const val CURRENT_NAME = "app.log"
    }
}
