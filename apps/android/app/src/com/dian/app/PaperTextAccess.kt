package com.dian.app

import android.graphics.Point
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.graphics.pdf.PdfRendererPreV
import android.graphics.pdf.models.PageMatchBounds
import android.graphics.pdf.models.selection.PageSelection
import android.graphics.pdf.models.selection.SelectionBoundary
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.ext.SdkExtensions
import androidx.annotation.RequiresApi
import androidx.annotation.RequiresExtension
import com.dian.model.NoteLinkTarget
import com.dian.model.PaperRegion
import com.dian.model.StudyCardInput
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal const val MAX_PAPER_SEARCH_QUERY = 256
internal const val MAX_PAPER_SEARCH_MATCHES = 1024
private const val MAX_PAPER_TEXT_BOXES = 4096

internal data class PaperTextPoint(val x: Int, val y: Int) {
    init {
        require(x in 0..PaperRegion.UNITS && y in 0..PaperRegion.UNITS)
    }
}

internal data class PaperTextAnchor(val point: PaperTextPoint, val index: Int? = null) {
    init {
        require(index == null || index >= 0)
    }
}

internal data class PaperTextRange(
    val page: Int,
    val text: String,
    val start: PaperTextAnchor,
    val stop: PaperTextAnchor,
    val highlights: List<PaperRegion>,
    val sourceRegion: PaperRegion,
) {
    fun excerpt(name: String, paper: NoteLinkTarget.Pdf): StudyCardInput.Excerpt =
        StudyCardInput.Excerpt(
            name,
            paper.copy(page = page, region = null),
            text,
            null,
            sourceRegion,
            null,
        )
}

internal data class PaperSearchMatch(val textIndex: Int, val highlights: List<PaperRegion>)

internal fun supportsPaperTextSelection(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
        SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >= PDF_SELECTION_EXTENSION

internal suspend fun selectPaperTextRange(
    file: File,
    page: Int,
    start: PaperTextAnchor,
    stop: PaperTextAnchor = start,
): PaperTextRange? = withPdfTextPage(file, page) { it.range(page, start, stop) }

/** Query one page so callers can prioritize the current page and cancel between page requests. */
internal suspend fun searchPaperPage(file: File, page: Int, query: String): List<PaperSearchMatch> {
    require(
        query.isNotBlank() &&
            query.length <= MAX_PAPER_SEARCH_QUERY &&
            query.none(Char::isISOControl)
    ) {
        "PDF 搜索词无效或过长"
    }
    return withPdfTextPage(file, page) { it.matches(query) }
}

internal suspend fun selectedPaperText(file: File, number: Int, selection: PaperSelection): String =
    withPdfTextPage(file, number) { it.textIn(selection) }

private interface PdfTextPage {
    suspend fun textIn(selection: PaperSelection): String

    fun range(page: Int, start: PaperTextAnchor, stop: PaperTextAnchor): PaperTextRange?

    fun matches(query: String): List<PaperSearchMatch>
}

@RequiresExtension(extension = Build.VERSION_CODES.S, version = PDF_SELECTION_EXTENSION)
private class PlatformPdfTextPage(
    private val width: Int,
    private val height: Int,
    private val select: (SelectionBoundary, SelectionBoundary) -> PageSelection?,
    private val search: (String) -> List<PageMatchBounds>,
) : PdfTextPage {
    init {
        require(width > 0 && height > 0) { "PDF 页尺寸无效" }
    }

    override suspend fun textIn(selection: PaperSelection): String {
        val left = minOf(selection.start.x, selection.end.x) * width
        val right = maxOf(selection.start.x, selection.end.x) * width
        val top = minOf(selection.start.y, selection.end.y) * height
        val bottom = maxOf(selection.start.y, selection.end.y) * height
        return selectPaperTextInRegion(select, RectF(left, top, right, bottom))
    }

    override fun range(page: Int, start: PaperTextAnchor, stop: PaperTextAnchor): PaperTextRange? {
        val result =
            select(boundary(start), boundary(stop))?.takeIf { selection ->
                selection.selectedTextContents.any { it.text.isNotBlank() }
            } ?: return null
        val text =
            checkedPaperExcerptText(result.selectedTextContents.joinToString("\n") { it.text })
        val boxes =
            regions(result.selectedTextContents.asSequence().flatMap { it.bounds.asSequence() })
        val wordPress = start == stop && start.index == null
        return if (wordPress && boxes.none { it.contains(start.point) }) null
        else buildRange(page, result, text, boxes)
    }

    private fun buildRange(
        page: Int,
        result: PageSelection,
        text: String,
        boxes: List<PaperRegion>,
    ): PaperTextRange =
        PaperTextRange(
            page,
            text,
            anchor(
                result.start,
                if (result.start.isRtl) boxes.first().right else boxes.first().left,
                boxes.first().top,
            ),
            anchor(
                result.stop,
                if (result.stop.isRtl) boxes.last().left else boxes.last().right,
                boxes.last().bottom,
            ),
            boxes,
            PaperRegion(
                boxes.minOf { it.left },
                boxes.minOf { it.top },
                boxes.maxOf { it.right },
                boxes.maxOf { it.bottom },
            ),
        )

    private fun PaperRegion.contains(point: PaperTextPoint): Boolean =
        point.x in left..right && point.y in top..bottom

    override fun matches(query: String): List<PaperSearchMatch> {
        val matches = search(query)
        require(matches.size <= MAX_PAPER_SEARCH_MATCHES) { "本页匹配过多，请缩小搜索范围" }
        var boxCount = 0
        return matches.map { match ->
            require(match.textStartIndex >= 0) { "PDF 搜索返回无效文字位置" }
            val boxes = regions(match.bounds.asSequence())
            boxCount += boxes.size
            require(boxCount <= MAX_PAPER_TEXT_BOXES) { "本页匹配范围过多，请缩小搜索范围" }
            PaperSearchMatch(match.textStartIndex, boxes)
        }
    }

    private fun regions(rectangles: Sequence<RectF>): List<PaperRegion> {
        val bounded = rectangles.take(MAX_PAPER_TEXT_BOXES + 1).toList()
        require(bounded.size <= MAX_PAPER_TEXT_BOXES) { "PDF 文字区域过多" }
        val boxes = bounded.mapNotNull(::region)
        require(boxes.isNotEmpty()) { "PDF 文字区域缺失" }
        return boxes
    }

    private fun region(rect: RectF): PaperRegion? {
        val left = floor(normalized(rect.left, width)).toInt()
        val top = floor(normalized(rect.top, height)).toInt()
        val right = ceil(normalized(rect.right, width)).toInt()
        val bottom = ceil(normalized(rect.bottom, height)).toInt()
        return if (left < right && top < bottom) PaperRegion(left, top, right, bottom) else null
    }

    private fun boundary(anchor: PaperTextAnchor): SelectionBoundary =
        anchor.index?.let(::SelectionBoundary)
            ?: SelectionBoundary(
                Point(toPagePixel(anchor.point.x, width), toPagePixel(anchor.point.y, height))
            )

    private fun anchor(
        boundary: SelectionBoundary,
        fallbackX: Int,
        fallbackY: Int,
    ): PaperTextAnchor {
        val point =
            boundary.point?.let {
                PaperTextPoint(
                    normalized(it.x.toFloat(), width).roundToInt(),
                    normalized(it.y.toFloat(), height).roundToInt(),
                )
            } ?: PaperTextPoint(fallbackX, fallbackY)
        return PaperTextAnchor(point, boundary.index.takeIf { it >= 0 })
    }

    private fun normalized(coordinate: Float, dimension: Int): Double {
        require(coordinate.isFinite()) { "PDF 文字坐标无效" }
        return (coordinate.toDouble() / dimension).coerceIn(0.0, 1.0) * PaperRegion.UNITS
    }

    private fun toPagePixel(coordinate: Int, dimension: Int): Int =
        (coordinate.toDouble() / PaperRegion.UNITS * dimension)
            .roundToInt()
            .coerceIn(0, dimension - 1)
}

private suspend fun <T> withPdfTextPage(
    file: File,
    number: Int,
    action: suspend (PdfTextPage) -> T,
): T =
    withContext(Dispatchers.IO) {
        val result =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >=
                        PDF_SELECTION_EXTENSION -> withCurrentPdfTextPage(file, number, action)
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    SdkExtensions.getExtensionVersion(Build.VERSION_CODES.S) >=
                        PDF_SELECTION_EXTENSION -> withPreVPdfTextPage(file, number, action)
                else -> throw IOException("当前系统不支持 PDF 文字操作，可以使用框选摘图")
            }
        ensureActive()
        result
    }

@RequiresApi(Build.VERSION_CODES.VANILLA_ICE_CREAM)
@RequiresExtension(extension = Build.VERSION_CODES.S, version = PDF_SELECTION_EXTENSION)
private suspend fun <T> withCurrentPdfTextPage(
    file: File,
    number: Int,
    action: suspend (PdfTextPage) -> T,
): T =
    withPaper(file) { pdf ->
        require(number in 1..pdf.pageCount) { "页码超出 PDF 范围" }
        pdf.openPage(number - 1).use { page: PdfRenderer.Page ->
            action(
                PlatformPdfTextPage(page.width, page.height, page::selectContent, page::searchText)
            )
        }
    }

@RequiresExtension(extension = Build.VERSION_CODES.S, version = PDF_SELECTION_EXTENSION)
private suspend fun <T> withPreVPdfTextPage(
    file: File,
    number: Int,
    action: suspend (PdfTextPage) -> T,
): T =
    ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
        PdfRendererPreV(fd).use { pdf ->
            require(number in 1..pdf.pageCount) { "页码超出 PDF 范围" }
            pdf.openPage(number - 1).use { page ->
                action(
                    PlatformPdfTextPage(
                        page.width,
                        page.height,
                        page::selectContent,
                        page::searchText,
                    )
                )
            }
        }
    }
