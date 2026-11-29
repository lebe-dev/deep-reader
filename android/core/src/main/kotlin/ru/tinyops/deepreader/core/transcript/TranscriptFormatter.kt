package ru.tinyops.deepreader.core.transcript

import kotlinx.serialization.Serializable

/** One timed speech segment, in seconds from the start of the video. */
@Serializable
data class TranscriptSegment(
    val startSec: Double,
    val endSec: Double,
    val text: String
)

/** One creator supplied chapter, in seconds from the start of the video. */
@Serializable
data class VideoChapter(
    val startSec: Double,
    val endSec: Double,
    val title: String
)

/**
 * Turns timed speech segments into Markdown with chapter headings and clickable
 * timestamps.
 *
 * Segments are cleaned, chunk boundary overlaps are dropped, and the result is
 * grouped into chapters and readable paragraphs. Timestamps open the video at
 * the matching second, so the reader keeps the transcript navigable: every
 * paragraph starts with one, and so does every chapter heading.
 */
object TranscriptFormatter {
    /** A segment this close to a chapter start belongs to that chapter. */
    private const val CHAPTER_LEAD_SECONDS = 1.0

    /** A pause at least this long starts a new paragraph. */
    private const val PAUSE_GAP_SECONDS = 1.5

    /** A paragraph at least this long ends at the next sentence boundary. */
    private const val SOFT_LIMIT_CHARS = 380

    /** A paragraph at least this long ends unconditionally. */
    private const val HARD_LIMIT_CHARS = 650

    /**
     * Formats [segments] of [videoId] as Markdown.
     *
     * [segments] are expected in playback order with their chunk offsets already
     * applied. [chapters] may be empty, in which case the whole transcript is one
     * untitled flow. Paragraphs are prefixed with a clickable timestamp when
     * [includeTimestamps] is true.
     */
    fun format(
        videoId: String,
        segments: List<TranscriptSegment>,
        chapters: List<VideoChapter>,
        includeTimestamps: Boolean
    ): String {
        val cleaned = TranscriptText.prepare(segments)
        if (cleaned.isEmpty()) return ""

        val orderedChapters = chapters.sortedBy { it.startSec }
        val blocks = mutableListOf<String>()
        for ((chapterIndex, group) in groupByChapter(cleaned, orderedChapters)) {
            val title = orderedChapters.getOrNull(chapterIndex)?.let { chapterTitle(it.title) }
            if (title != null) {
                val link = if (includeTimestamps) timestampLink(videoId, group.first().startSec) + " " else ""
                blocks += "## $link$title"
            }
            blocks += paragraphs(group, videoId, includeTimestamps)
        }
        return blocks.joinToString("\n\n")
    }

    private fun chapterIndexOf(segment: TranscriptSegment, chapters: List<VideoChapter>): Int {
        val target = segment.startSec + CHAPTER_LEAD_SECONDS
        var found = -1
        for ((index, chapter) in chapters.withIndex()) {
            if (chapter.startSec <= target) found = index else break
        }
        return found
    }

    private fun groupByChapter(
        segments: List<TranscriptSegment>,
        chapters: List<VideoChapter>
    ): List<Pair<Int, List<TranscriptSegment>>> {
        val groups = mutableListOf<Pair<Int, MutableList<TranscriptSegment>>>()
        for (segment in segments) {
            val chapterIndex = chapterIndexOf(segment, chapters)
            val last = groups.lastOrNull()
            if (last != null && last.first == chapterIndex) {
                last.second += segment
            } else {
                groups += chapterIndex to mutableListOf(segment)
            }
        }
        return groups
    }

    private fun chapterTitle(title: String): String? = TranscriptText.normalizeText(title).ifEmpty { null }

    private fun paragraphs(
        segments: List<TranscriptSegment>,
        videoId: String,
        includeTimestamps: Boolean
    ): List<String> {
        val out = mutableListOf<String>()
        val current = mutableListOf<TranscriptSegment>()
        var length = 0
        var previous: TranscriptSegment? = null

        fun flush() {
            if (current.isEmpty()) return
            out += renderParagraph(current, videoId, includeTimestamps)
            current.clear()
            length = 0
        }

        for (segment in segments) {
            if (previous != null && shouldBreakParagraph(previous, segment, length)) flush()
            length += if (current.isEmpty()) segment.text.length else segment.text.length + 1
            current += segment
            previous = segment
        }
        flush()
        return out
    }

    private fun shouldBreakParagraph(previous: TranscriptSegment, current: TranscriptSegment, length: Int): Boolean {
        if (current.startSec - previous.endSec >= PAUSE_GAP_SECONDS) return true
        if (length >= HARD_LIMIT_CHARS) return true
        return length >= SOFT_LIMIT_CHARS && TranscriptMarkdown.endsSentence(previous.text)
    }

    private fun renderParagraph(
        segments: List<TranscriptSegment>,
        videoId: String,
        includeTimestamps: Boolean
    ): String {
        val body = segments.joinToString(" ") { it.text }
        if (!includeTimestamps) return TranscriptMarkdown.escapeLeadingMarkers(body)
        return "${timestampLink(videoId, segments.first().startSec)} $body"
    }

    private fun timestampLink(videoId: String, startSec: Double): String {
        val seconds = startSec.coerceAtLeast(0.0).toInt()
        return "[${timestampLabel(seconds)}](https://youtu.be/$videoId?t=$seconds)"
    }

    private fun timestampLabel(totalSeconds: Int): String {
        val hours = totalSeconds / 3600
        val minutes = (totalSeconds % 3600) / 60
        val seconds = totalSeconds % 60
        return if (hours > 0) {
            "$hours:${twoDigits(minutes)}:${twoDigits(seconds)}"
        } else {
            "${twoDigits(minutes)}:${twoDigits(seconds)}"
        }
    }

    private fun twoDigits(value: Int): String = if (value < 10) "0$value" else value.toString()
}
