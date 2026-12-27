package com.dian.app

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import kotlin.math.ceil
import kotlin.math.min

internal const val DOT_GLYPH_SIZE = 12
private const val GLYPH_SUPERSAMPLING = 8
private const val GLYPH_FONT_SIZE = 96f
private const val MAX_GLYPH_SCALE = 1.35f
private const val GLYPH_MARGIN = 0.15f
private const val DOT_TILE_COLS = 128
private const val DOT_MIN_RIDGE_COVERAGE = 0.30f
private const val DOT_STRONG_RIDGE_COVERAGE = 0.42f
private const val DOT_SOLID_CORE_COVERAGE = 0.90f
private const val DOT_RIDGE_CONTRAST = 0.16f
private const val DOT_RIDGE_NEIGHBOR_MIN = 0.14f
private const val DOT_SKIRT_MAX_COVERAGE = 0.48f
private const val DOT_SKIRT_STRONG_DELTA = 0.16f
private const val DOT_SKIRT_OPPOSITE_MAX = 0.22f
private const val ALPHA_CHANNEL_MAX = 255f
private const val ALPHA_SHIFT = 24
private const val SPACE_COLS_DIVISOR = 3
private const val MIN_SPACE_COLS = 3
private val MATRIX_WHITESPACE = Regex("\\s+")

internal data class DotCoord(val col: Int, val row: Int)

internal data class RasterizedLedWord(val dots: List<DotCoord>, val cols: Int)

internal fun rasterizeDotMatrixText(
    text: String,
    rows: Int = DOT_GLYPH_SIZE,
): RasterizedLedWord {
    val line = text.trim().replace(MATRIX_WHITESPACE, " ")
    return when {
        line.isEmpty() -> RasterizedLedWord(emptyList(), 1)
        DotMatrixFontBank.hasTable(rows) -> rasterizeFromBitmapBank(line, rows)
        else -> rasterizeVectorText(line, rows)
    }
}

private fun rasterizeFromBitmapBank(line: String, rows: Int): RasterizedLedWord {
    val spaceCols = (rows / SPACE_COLS_DIVISOR).coerceAtLeast(MIN_SPACE_COLS)
    val dots = ArrayList<DotCoord>()
    var cursorX = 0
    for (i in line.indices) {
        val ch = line[i]
        if (ch == ' ') {
            cursorX += spaceCols
        } else {
            val bitmapGlyph = DotMatrixFontBank.lookup(ch, rows)
            val advance =
                if (bitmapGlyph != null) {
                    bitmapGlyph.dots.forEach { dot ->
                        dots.add(DotCoord(dot.col + cursorX, dot.row))
                    }
                    bitmapGlyph.advance
                } else {
                    val fallback = rasterizeVectorText(ch.toString(), rows)
                    fallback.dots.forEach { dot -> dots.add(DotCoord(dot.col + cursorX, dot.row)) }
                    fallback.cols
                }
            cursorX += advance
            if (i + 1 < line.length && line[i + 1] != ' ') {
                cursorX += 1
            }
        }
    }
    return RasterizedLedWord(dots = dots, cols = cursorX.coerceAtLeast(1))
}

private fun rasterizeVectorText(line: String, rows: Int): RasterizedLedWord {

    val paint =
        Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG).apply {
            color = AndroidColor.WHITE
            textSize = GLYPH_FONT_SIZE
            typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
        }
    val bounds = Rect()
    paint.getTextBounds(line, 0, line.length, bounds)
    val scale =
        min(
            (rows - 2 * GLYPH_MARGIN) * GLYPH_SUPERSAMPLING / bounds.height().coerceAtLeast(1),
            MAX_GLYPH_SCALE,
        )
    val baseline = (rows * GLYPH_SUPERSAMPLING - (bounds.top + bounds.bottom) * scale) / 2f
    val left = min(0, bounds.left) * scale
    val advance = maxOf(bounds.right.toFloat(), paint.measureText(line))
    val cols =
        ceil((advance * scale - left) / GLYPH_SUPERSAMPLING + 2 * GLYPH_MARGIN)
            .toInt()
            .coerceAtLeast(1)
    val originX = GLYPH_MARGIN * GLYPH_SUPERSAMPLING - left
    val coverage = FloatArray(rows * cols)
    val layout = GlyphRenderLayout(line, paint, scale, baseline, originX, rows)
    for (startCol in 0 until cols step DOT_TILE_COLS) {
        val count = min(DOT_TILE_COLS, cols - startCol)
        val tile = drawGlyphTile(layout, startCol, count)
        fillTileCoverage(tile, coverage, rows, cols, startCol, count)
    }
    return RasterizedLedWord(dots = extractCrispDots(coverage, rows, cols), cols = cols)
}

private class GlyphRenderLayout(
    val text: String,
    val paint: Paint,
    val scale: Float,
    val baseline: Float,
    val originX: Float,
    val rows: Int,
)

private fun drawGlyphTile(layout: GlyphRenderLayout, startCol: Int, cols: Int): IntArray {
    val width = cols * GLYPH_SUPERSAMPLING
    val height = layout.rows * GLYPH_SUPERSAMPLING
    val bitmap = createBitmap(width, height)
    return try {
        AndroidCanvas(bitmap).apply {
            translate(layout.originX - startCol * GLYPH_SUPERSAMPLING, layout.baseline)
            scale(layout.scale, layout.scale)
            drawText(layout.text, 0f, 0f, layout.paint)
        }
        IntArray(width * height).also { bitmap.getPixels(it, 0, width, 0, 0, width, height) }
    } finally {
        bitmap.recycle()
    }
}

private fun fillTileCoverage(
    pixels: IntArray,
    coverage: FloatArray,
    rows: Int,
    totalCols: Int,
    startCol: Int,
    tileCols: Int,
) {
    val tileWidth = tileCols * GLYPH_SUPERSAMPLING
    val cellArea = GLYPH_SUPERSAMPLING * GLYPH_SUPERSAMPLING
    val denom = cellArea * ALPHA_CHANNEL_MAX
    for (row in 0 until rows) {
        for (col in 0 until tileCols) {
            val first = row * GLYPH_SUPERSAMPLING * tileWidth + col * GLYPH_SUPERSAMPLING
            var alphaSum = 0
            for (i in 0 until cellArea) {
                val pixel =
                    pixels[first + i / GLYPH_SUPERSAMPLING * tileWidth + i % GLYPH_SUPERSAMPLING]
                alphaSum += pixel ushr ALPHA_SHIFT
            }
            coverage[row * totalCols + startCol + col] = alphaSum / denom
        }
    }
}

private fun extractCrispDots(coverage: FloatArray, rows: Int, cols: Int): List<DotCoord> {
    val vLit = BooleanArray(rows * cols)
    val hLit = BooleanArray(rows * cols)
    val candidates =
        (0 until rows * cols)
            .filter { coverage[it] >= DOT_MIN_RIDGE_COVERAGE }
            .sortedWith(compareByDescending<Int> { coverage[it] }.thenBy { it })
    candidates.forEach { idx ->
        val row = idx / cols
        val col = idx % cols
        val cur = coverage[idx]
        val up = coverageAt(coverage, rows, cols, row - 1, col)
        val dn = coverageAt(coverage, rows, cols, row + 1, col)
        val lt = coverageAt(coverage, rows, cols, row, col - 1)
        val rt = coverageAt(coverage, rows, cols, row, col + 1)
        val hasVNeighbor =
            isLitAt(vLit, rows, cols, row - 1, col) || isLitAt(vLit, rows, cols, row + 1, col)
        if (!hasVNeighbor && isDirectionalRidge(cur, up, dn, lt, rt)) {
            vLit[idx] = true
        }
        val hasHNeighbor =
            isLitAt(hLit, rows, cols, row, col - 1) || isLitAt(hLit, rows, cols, row, col + 1)
        if (!hasHNeighbor && isDirectionalRidge(cur, lt, rt, up, dn)) {
            hLit[idx] = true
        }
    }
    return buildList {
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                val idx = row * cols + col
                if (vLit[idx] || hLit[idx] || coverage[idx] >= DOT_SOLID_CORE_COVERAGE) {
                    add(DotCoord(col, row))
                }
            }
        }
    }
}

private fun isDirectionalRidge(
    cur: Float,
    axisA: Float,
    axisB: Float,
    crossA: Float,
    crossB: Float,
): Boolean {
    val skirtOfCrossStroke =
        cur < DOT_SKIRT_MAX_COVERAGE &&
            maxOf(crossA, crossB) >= cur + DOT_SKIRT_STRONG_DELTA &&
            min(crossA, crossB) < DOT_SKIRT_OPPOSITE_MAX
    val localPeak = cur >= axisA && cur >= axisB
    val contrast = cur - min(axisA, axisB) >= DOT_RIDGE_CONTRAST
    val supported = cur >= DOT_STRONG_RIDGE_COVERAGE || axisA + axisB >= DOT_RIDGE_NEIGHBOR_MIN
    return !skirtOfCrossStroke && localPeak && contrast && supported
}

private fun isLitAt(lit: BooleanArray, rows: Int, cols: Int, row: Int, col: Int): Boolean =
    row in 0 until rows && col in 0 until cols && lit[row * cols + col]

private fun coverageAt(
    coverage: FloatArray,
    rows: Int,
    cols: Int,
    row: Int,
    col: Int,
): Float = if (row in 0 until rows && col in 0 until cols) coverage[row * cols + col] else 0f
