package com.dian.app

import android.graphics.RectF
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import androidx.annotation.RequiresExtension
import java.io.IOException
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MAX_EXCERPT_BYTES = 65536
private const val MAX_SELECTION_QUERIES = 4096

@RequiresExtension(extension = Build.VERSION_CODES.S, version = PDF_SELECTION_EXTENSION)
internal suspend fun selectPaperTextInRegion(
    selectContent: (SelectionBoundary, SelectionBoundary) -> PageSelection?,
    region: RectF,
): String {
    if (region.isEmpty) return ""
    return RectangularPaperText(selectContent, region, currentCoroutineContext()).read()
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = PDF_SELECTION_EXTENSION)
private class RectangularPaperText(
    private val selectContent: (SelectionBoundary, SelectionBoundary) -> PageSelection?,
    private val region: RectF,
    private val context: CoroutineContext,
) {
    private val text = StringBuilder()
    private var previousStop: Int? = null
    private var indexedPageText: String? = null
    private var queries = 0

    fun read(): String {
        val whole = select(0, Int.MAX_VALUE) ?: return ""
        val pageText = whole.text()
        if (pageText.isNotBlank()) collect(0, findTextEnd(pageText), whole)
        return checkedPaperExcerptText(text.toString())
    }

    private fun findTextEnd(pageText: String): Int {
        // Some Android PDF builds return point-only boundaries even for index requests.
        // Verify the extent, since the indexes can also include non-printing characters.
        val codePoints = pageText.codePointCount(0, pageText.length)
        var stop = codePoints
        while (stop < Int.MAX_VALUE && select(0, stop)?.text() != pageText) {
            stop = (stop.toLong() * 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        }
        if (stop == codePoints) indexedPageText = pageText
        return stop
    }

    private fun select(start: Int, stop: Int): PageSelection? {
        context.ensureActive()
        if (++queries > MAX_SELECTION_QUERIES) throw IOException("选区文字位置过于复杂，请缩小选区")
        return selectContent(SelectionBoundary(start), SelectionBoundary(stop))
    }

    private fun collect(start: Int, stop: Int, selection: PageSelection) {
        val parts = selection.selectedTextContents
        val bounds = parts.flatMap { it.bounds }.filterNot { it.isEmpty }
        if (bounds.none { RectF.intersects(region, it) }) return
        val singleCharacter = stop - start == 1
        val fits =
            if (singleCharacter) bounds.all { region.contains(it.centerX(), it.centerY()) }
            else bounds.all { region.contains(it) }
        if (fits) {
            append(start, stop, selection.text())
        } else if (!singleCharacter) {
            // Split ranges that straddle the box. A single PDF text run can span both columns.
            val middle = start + (stop - start) / 2
            select(start, middle)?.let { collect(start, middle, it) }
            select(middle, stop)?.let { collect(middle, stop, it) }
        }
    }

    private fun PageSelection.text(): String = selectedTextContents.joinToString("\n") { it.text }

    private fun append(start: Int, stop: Int, value: String) {
        var next = value
        val previous = previousStop
        if (previous != null && previous < start) {
            val whitespace = whitespaceBetween(previous, start)
            if (whitespace != null) {
                text.append(whitespace)
            } else {
                while (text.lastOrNull()?.isWhitespace() == true) text.setLength(text.length - 1)
                text.append('\n')
                next = value.trimStart()
            }
        }
        text.append(next)
        previousStop = stop
        require(text.length <= MAX_EXCERPT_BYTES) { "请缩小文字选区" }
    }

    private fun whitespaceBetween(start: Int, stop: Int): String? {
        // Index selections of whitespace alone can return null. Restore spacing from the
        // verified page text, provided the gap contains no excluded glyphs.
        val source = indexedPageText ?: return null
        val from = source.offsetByCodePoints(0, start)
        val to = source.offsetByCodePoints(from, stop - start)
        return source.substring(from, to).takeIf { gap -> gap.all { it.isWhitespace() } }
    }
}

internal fun checkedPaperExcerptText(text: String): String {
    val excerpt = text.trim()
    require(
        excerpt.length <= MAX_EXCERPT_BYTES && excerpt.toByteArray().size <= MAX_EXCERPT_BYTES
    ) {
        "请缩小文字选区"
    }
    return excerpt
}
