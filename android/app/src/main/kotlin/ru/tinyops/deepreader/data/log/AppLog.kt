package ru.tinyops.deepreader.data.log

import android.content.Context
import android.util.Log
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Severity of one application log entry. */
enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR
}

/** One recorded line, kept in memory for the in-app viewer and written to disk. */
data class LogEntry(
    val timestampMillis: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val throwable: String? = null
) {
    /** One or more lines in the on-device log format. */
    fun formatted(): String {
        val stamp = TIMESTAMP.format(Instant.ofEpochMilli(timestampMillis).atZone(ZoneId.systemDefault()))
        val line = "$stamp ${level.name.padEnd(LEVEL_WIDTH)} $tag: $message"
        return if (throwable.isNullOrBlank()) line else "$line\n$throwable"
    }

    private companion object {
        const val LEVEL_WIDTH = 5
        val TIMESTAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    }
}

/**
 * Application log that always records at debug level.
 *
 * Entries go to a bounded in-memory buffer for the settings viewer and to
 * rotating files under `files/logs`, independent of the display preference.
 * The in-app switch only reveals the viewer and the share action.
 */
@Suppress("TooManyFunctions")
object AppLog {
    private const val MAX_BUFFER_ENTRIES = 2000
    private const val MAX_FILE_BYTES = 1_048_576L
    private const val MAX_FILES = 3
    private const val MAX_TAG_LENGTH = 40

    private val state = MutableStateFlow<List<LogEntry>>(emptyList())
    private val fileLock = Any()

    @Volatile
    private var initialized = false

    @Volatile
    private var files: RotatingLogFiles? = null

    /** Buffered entries, oldest first. */
    val entries: StateFlow<List<LogEntry>> = state.asStateFlow()

    /** Opens the rotating file sink; safe to call more than once. */
    fun initialize(context: Context) {
        if (initialized) return
        synchronized(fileLock) {
            if (!initialized) {
                files = RotatingLogFiles(
                    directory = File(context.filesDir, LOG_DIRECTORY),
                    maxBytes = MAX_FILE_BYTES,
                    maxFiles = MAX_FILES
                )
                initialized = true
            }
        }
    }

    fun debug(tag: String, message: String) = record(LogLevel.DEBUG, tag, message, null)

    fun info(tag: String, message: String) = record(LogLevel.INFO, tag, message, null)

    fun warn(tag: String, message: String, error: Throwable? = null) = record(LogLevel.WARN, tag, message, error)

    fun error(tag: String, message: String, error: Throwable? = null) = record(LogLevel.ERROR, tag, message, error)

    /** Entries at [minLevel] or above, oldest first. */
    fun filtered(minLevel: LogLevel): List<LogEntry> = state.value.filter { it.level.ordinal >= minLevel.ordinal }

    /** The retained file log filtered to [minLevel], for the share archive. */
    fun exportText(minLevel: LogLevel): String {
        val stored = synchronized(fileLock) { files?.readAll().orEmpty() }
        val source = stored.ifBlank { state.value.joinToString("\n") { it.formatted() } }
        return filterText(source, minLevel).ifBlank { NO_ENTRIES }
    }

    /** Closes the file sink and drops the buffer; tests only. */
    internal fun resetForTests() {
        synchronized(fileLock) {
            files?.clear()
            files?.close()
            files = null
            initialized = false
        }
        state.value = emptyList()
    }

    private fun record(level: LogLevel, rawTag: String, message: String, error: Throwable?) {
        if (!initialized) return
        val entry = LogEntry(
            timestampMillis = System.currentTimeMillis(),
            level = level,
            tag = rawTag.replace('\n', ' ').take(MAX_TAG_LENGTH),
            message = message.replace('\n', ' '),
            throwable = error?.let(::stackTraceOf)
        )
        runCatching { Log.println(level.toAndroidPriority(), entry.tag, entry.formatted()) }
        synchronized(state) {
            val current = state.value
            state.value = if (current.size >= MAX_BUFFER_ENTRIES) {
                current.drop(current.size - MAX_BUFFER_ENTRIES + 1) + entry
            } else {
                current + entry
            }
        }
        synchronized(fileLock) {
            files?.append(entry.formatted())
        }
    }

    private fun stackTraceOf(error: Throwable): String {
        val writer = StringWriter()
        error.printStackTrace(PrintWriter(writer))
        return writer.toString().trimEnd()
    }

    private fun LogLevel.toAndroidPriority(): Int = when (this) {
        LogLevel.DEBUG -> Log.DEBUG
        LogLevel.INFO -> Log.INFO
        LogLevel.WARN -> Log.WARN
        LogLevel.ERROR -> Log.ERROR
    }

    private fun filterText(text: String, minLevel: LogLevel): String {
        val result = StringBuilder()
        var keep = true
        for (line in text.lineSequence()) {
            val match = LEVEL_LINE.find(line)
            if (match != null) {
                keep = LogLevel.valueOf(match.groupValues[1].trim()).ordinal >= minLevel.ordinal
            }
            if (keep) result.append(line).append('\n')
        }
        return result.toString().trimEnd()
    }

    private const val LOG_DIRECTORY = "logs"
    private const val NO_ENTRIES = "No log entries."
    private val LEVEL_LINE = Regex("""^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}\.\d{3} (DEBUG|INFO |WARN |ERROR) """)
}
