package ru.tinyops.deepreader.ui.reader

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.text.TextLayoutResult
import ru.tinyops.deepreader.core.model.ArticlePayload
import ru.tinyops.deepreader.core.model.Progress
import ru.tinyops.deepreader.core.model.Token
import ru.tinyops.deepreader.core.reader.Utf8OffsetMapper

internal val LocalReaderReadBackground = staticCompositionLocalOf<ReaderReadBackground?> { null }

internal data class ReaderReadLine(val offset: Int, val endOffset: Int, val top: Float, val bottom: Float)
internal data class ReaderSourceRun(val start: Int, val end: Int, val offset: Int)

/** Text geometry for currently composed reader rows, in root coordinates. */
internal class ReaderReadBackground(payload: ArticlePayload?) {
    private val tokens = payload?.tokens.orEmpty()
    private val byteToChar by lazy { Utf8OffsetMapper.buildByteToCharIndexMap(payload?.originalText.orEmpty()) }
    private val blocks = mutableStateMapOf<ReaderReadPlacement, ReaderReadBlock>()
    private var viewport by mutableStateOf(0f to 0f)

    fun placeViewport(coordinates: LayoutCoordinates) {
        viewport = coordinates.positionInRoot().y to coordinates.size.height.toFloat()
    }

    fun sourceRuns(model: TokenTextModel): List<ReaderSourceRun> {
        val words = model.tokens.mapNotNull { range ->
            tokens.getOrNull(range.tokenIndex)?.let { ReaderSourceRun(range.start, range.end, it.start) }
        }
        if (model.links.isEmpty()) return words
        val links = model.links.mapNotNull { link ->
            link.sourceStart?.let { ReaderSourceRun(link.start, link.end, byteIndex(it)) }
        }
        return (words + links).sortedBy(ReaderSourceRun::start)
    }

    fun sourceRuns(item: CodeBlockItem): List<ReaderSourceRun> {
        var start = 0
        return item.text.lineSequence().mapIndexedNotNull { index, line ->
            val end = start + line.length
            val run = item.sourceLineStarts.getOrNull(index)?.let { ReaderSourceRun(start, end, byteIndex(it)) }
            start = end + 1
            run
        }.toList()
    }

    fun updateBlock(key: ReaderReadPlacement, layout: TextLayoutResult, top: Float, runs: List<ReaderSourceRun>) {
        if (runs.isNotEmpty()) blocks[key] = ReaderReadBlock(layout, top, runs)
    }

    fun removeBlock(key: ReaderReadPlacement) {
        blocks.remove(key)
    }

    fun firstFullyVisibleLine(): Int? {
        val (top, height) = viewport
        if (height <= 0f) return null
        return visibleLines()
            .filter { it.top >= top && it.bottom <= top + height }
            .minWithOrNull(compareBy(ReaderReadLine::top, ReaderReadLine::offset))
            ?.offset
    }

    fun shadeRange(
        state: LazyListState,
        items: List<ReaderListItem>,
        body: IntRange,
        offset: Int?,
        isRead: Boolean
    ): Pair<Float, Float>? {
        if (body.isEmpty() || (!isRead && offset == null)) return null
        val list = state.layoutInfo
        val bodyRows = list.visibleItemsInfo.filter { it.index in body }
        val first = bodyRows.firstOrNull() ?: return null
        val from = first.offset + list.beforeContentPadding
        val to = bodyRows.last().let { it.offset + it.size + list.beforeContentPadding }
        if (isRead) return from.toFloat() to to.toFloat()

        val boundary = offset ?: return null
        val end = measuredCutoff(items[first.index], items[bodyRows.last().index], boundary, to.toFloat())
        return end?.let { from.toFloat() to it }
    }

    private fun measuredCutoff(first: ReaderListItem, last: ReaderListItem, boundary: Int, bottom: Float): Float? {
        val (top, _) = viewport
        val lines = visibleLines()
        val containing = lines.filter { boundary in it.offset..it.endOffset }.maxByOrNull(ReaderReadLine::offset)
        if (containing != null) return minOf(containing.top - top, bottom)
        val after = lines.filter { it.offset > boundary }.minByOrNull(ReaderReadLine::offset)
        if (after != null) {
            val firstSource = tokens.getOrNull(first.firstTokenIndex)?.start
            if (firstSource != null && firstSource > boundary) return null
            return minOf(after.top - top, bottom)
        }
        val lastSource = tokens.getOrNull(last.lastTokenIndex)?.end
        if (lines.isEmpty() && (lastSource == null || boundary < lastSource)) return null
        return bottom
    }

    private fun visibleLines(): List<ReaderReadLine> {
        val (top, height) = viewport
        return blocks.values.flatMap { it.lines(top, top + height) }
    }

    private fun byteIndex(charIndex: Int): Int {
        val match = byteToChar.binarySearch(charIndex)
        if (match < 0) return (-match - 1).coerceAtMost(byteToChar.lastIndex)
        var start = match
        while (start > 0 && byteToChar[start - 1] == charIndex) start--
        return start
    }
}

@Composable
internal fun rememberReadPlacement(
    background: ReaderReadBackground?,
    runs: List<ReaderSourceRun>
): ReaderReadPlacement? {
    val placement = remember(background, runs) {
        background?.let { ReaderReadPlacement(it, runs) }
    }
    DisposableEffect(placement) {
        onDispose { placement?.dispose() }
    }
    return placement
}

internal class ReaderReadPlacement(
    private val background: ReaderReadBackground,
    private val runs: List<ReaderSourceRun>
) {
    private var top: Float? = null
    private var layout: TextLayoutResult? = null

    fun place(coordinates: LayoutCoordinates) {
        top = coordinates.positionInRoot().y
        updateBlock()
    }

    fun layout(result: TextLayoutResult) {
        layout = result
        updateBlock()
    }

    fun dispose() = background.removeBlock(this)

    private fun updateBlock() {
        val result = layout ?: return
        val y = top ?: return
        background.updateBlock(this, result, y, runs)
    }
}

private data class ReaderReadBlock(
    val layout: TextLayoutResult,
    val top: Float,
    val runs: List<ReaderSourceRun>
) {
    fun lines(viewportTop: Float, viewportBottom: Float): List<ReaderReadLine> {
        if (layout.lineCount == 0 || top > viewportBottom || top + layout.size.height < viewportTop) {
            return emptyList()
        }
        val first = layout.getLineForVerticalPosition(viewportTop - top)
        val last = (layout.getLineForVerticalPosition(viewportBottom - top) + 1).coerceAtMost(layout.lineCount - 1)
        return (first..last).mapNotNull(::line)
    }

    private fun line(index: Int): ReaderReadLine? {
        val start = layout.getLineStart(index)
        val end = layout.getLineEnd(index, visibleEnd = true)
        val first = runs.indexOfRunEndingAtOrAfter(start + 1)
        val last = runs.indexOfRunEndingAtOrAfter(end).coerceAtMost(runs.lastIndex)
        val startRun = runs.getOrNull(first)?.takeIf { it.start < end } ?: return null
        val endRun = runs[last].takeIf { it.start < end } ?: runs[last - 1]
        val text = layout.layoutInput.text.text
        return ReaderReadLine(
            offset = lineSourceOffset(text, start.coerceAtLeast(startRun.start), startRun),
            endOffset = lineSourceOffset(text, end.coerceAtMost(endRun.end), endRun),
            top = top + layout.getLineTop(index),
            bottom = top + layout.getLineBottom(index)
        )
    }
}

private fun List<ReaderSourceRun>.indexOfRunEndingAtOrAfter(offset: Int): Int {
    val match = binarySearchBy(offset, selector = ReaderSourceRun::end)
    return if (match >= 0) match else -match - 1
}

internal fun lineSourceOffset(text: String, charOffset: Int, run: ReaderSourceRun): Int {
    val end = if (charOffset in (run.start + 1) until run.end && text[charOffset].isLowSurrogate()) {
        charOffset - 1
    } else {
        charOffset
    }
    return run.offset + Utf8OffsetMapper.utf8ByteLength(text.substring(run.start, end))
}

internal fun readerSavedBoundary(progress: Progress?, tokens: List<Token>): Int? {
    val boundary = progress?.readBoundary
    if (boundary != null) return boundary.takeIf { it >= 0 }
    val position = progress?.position?.takeIf { it > 0 } ?: return null
    return tokens.getOrNull(position)?.start
}
