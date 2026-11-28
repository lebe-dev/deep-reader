package ru.tinyops.deepreader.core.transcript

/**
 * Cleans and de-duplicates timed speech before formatting.
 *
 * Whisper repeats words across chunk boundaries and emits filler phrases over
 * music or silence; both would otherwise survive into the transcript.
 */
internal object TranscriptText {
    /** The longest run of repeated words dropped between two segments. */
    private const val MAX_OVERLAP_WORDS = 12

    /** Speech-like phrases Whisper emits over silence. */
    private val SILENCE_ARTIFACTS = setOf(
        "music",
        "applause",
        "laughter",
        "silence",
        "no audio",
        "thank you for watching",
        "thanks for watching",
        "please subscribe",
        "subscribe to my channel",
        "subtitles by the amara.org community"
    )

    /** Single words that are hallucinations when they merely echo an edge. */
    private val FILLER_WORDS = setOf("you", "bye", "thank", "thanks", "okay", "yeah", "uh", "um", "hmm")

    /** Strips silence artifacts and chunk boundary repeats from [segments]. */
    fun prepare(segments: List<TranscriptSegment>): List<TranscriptSegment> =
        dropBoundaryOverlaps(dropEdgeFillers(clean(segments)))

    /** Collapses whitespace runs and trims [text]. */
    fun normalizeText(text: String): String {
        val out = StringBuilder(text.length)
        var pendingSpace = false
        for (character in text) {
            if (character.isWhitespace()) {
                pendingSpace = out.isNotEmpty()
                continue
            }
            if (pendingSpace) {
                out.append(' ')
                pendingSpace = false
            }
            out.append(character)
        }
        return out.toString()
    }

    private fun clean(segments: List<TranscriptSegment>): List<TranscriptSegment> = segments.mapNotNull { segment ->
        val text = normalizeText(segment.text)
        if (text.isEmpty() || isSilenceArtifact(text)) return@mapNotNull null
        TranscriptSegment(
            startSec = segment.startSec.coerceAtLeast(0.0),
            endSec = segment.endSec.coerceAtLeast(segment.startSec.coerceAtLeast(0.0)),
            text = text
        )
    }

    private fun isSilenceArtifact(text: String): Boolean = artifactKey(text) in SILENCE_ARTIFACTS

    private fun artifactKey(text: String): String {
        val stripped = text.trim().trim('[', '(', '{').trim(']', ')', '}')
        return stripped.lowercase().trimEnd('.', '!', '?', ',', ';', ':').trim()
    }

    private fun dropEdgeFillers(segments: List<TranscriptSegment>): List<TranscriptSegment> {
        val kept = mutableListOf<TranscriptSegment>()
        for ((index, segment) in segments.withIndex()) {
            val word = artifactKey(segment.text).takeIf { it in FILLER_WORDS }
            val echoesPrevious = word != null && touchesWord(segments.getOrNull(index - 1)?.text, word)
            val echoesNext = word != null && touchesWord(segments.getOrNull(index + 1)?.text, word)
            if (!echoesPrevious && !echoesNext) kept += segment
        }
        return kept
    }

    private fun touchesWord(text: String?, word: String): Boolean {
        if (text == null) return false
        val words = text.lowercase().split(' ', '\n', '\t').map { it.trim('.', '!', '?', ',', ';', ':') }
        return words.any { it == word }
    }

    private fun dropBoundaryOverlaps(segments: List<TranscriptSegment>): List<TranscriptSegment> {
        val kept = mutableListOf<TranscriptSegment>()
        for (segment in segments) {
            val previous = kept.lastOrNull()
            val text = if (previous == null) segment.text else trimOverlap(previous.text, segment.text)
            if (text.isNotEmpty()) kept += segment.copy(text = text)
        }
        return kept
    }

    /**
     * Drops the words [current] repeats from the end of [previous].
     *
     * A two word match is trimmable, while a single word must be long enough to
     * be an unambiguous repeat rather than an ordinary short word.
     */
    private fun trimOverlap(previous: String, current: String): String {
        val previousKeys = previous.split(' ').map(::wordKey)
        val currentWords = current.split(' ')
        val maxOverlap = minOf(MAX_OVERLAP_WORDS, previousKeys.size, currentWords.size)
        var overlap = 0
        for (count in 1..maxOverlap) {
            if (previousKeys.takeLast(count) == currentWords.take(count).map(::wordKey)) overlap = count
        }
        val singleWordMatch = overlap == 1 && previousKeys.last().length >= 6
        if (overlap < 2 && !singleWordMatch) return current
        return currentWords.drop(overlap).joinToString(" ")
    }

    private fun wordKey(word: String): String = word.lowercase().filter { it.isLetterOrDigit() }
}
