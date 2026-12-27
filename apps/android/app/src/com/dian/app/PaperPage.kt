package com.dian.app

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.compose.ui.geometry.Offset
import androidx.core.graphics.createBitmap
import com.dian.model.PaperRegion
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val PNG_QUALITY = 100
private const val MAX_PAPER_BYTES = 16 * 1024 * 1024
private const val MAX_PAGE_EDGE = 1600
internal const val PDF_SELECTION_EXTENSION = 13

internal class PaperImport(val name: String, val bytes: ByteArray)

internal val paperRendering = Dispatchers.IO.limitedParallelism(1)

internal class RenderedPaperPage(val bitmap: Bitmap) {
    val ratio: Float
        get() = bitmap.width.toFloat() / bitmap.height
}

internal class PaperDocument(
    val pages: Int,
    val openingNumber: Int,
    val openingPage: RenderedPaperPage,
    val lastPageRatio: Float,
)

internal data class PaperSelection(val start: Offset, val end: Offset)

internal fun PaperSelection.region(): PaperRegion? {
    val left = min(start.x, end.x)
    val top = min(start.y, end.y)
    val right = max(start.x, end.x)
    val bottom = max(start.y, end.y)
    if (left >= right || top >= bottom) return null
    return PaperRegion(
        kotlin.math.floor(left * PaperRegion.UNITS).toInt(),
        kotlin.math.floor(top * PaperRegion.UNITS).toInt(),
        kotlin.math.ceil(right * PaperRegion.UNITS).toInt(),
        kotlin.math.ceil(bottom * PaperRegion.UNITS).toInt(),
    )
}

internal suspend fun importPaper(context: Context, uri: Uri): PaperImport =
    withContext(Dispatchers.IO) {
        val resolver = context.contentResolver
        val name =
            resolver
                .query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use {
                    if (it.moveToFirst()) it.getString(0) else null
                }
                ?.trim()
                ?.take(120)
                ?.ifBlank { null } ?: "PDF 原文"
        val file = File.createTempFile("paper-", ".pdf", context.cacheDir)
        try {
            val input = resolver.openInputStream(uri) ?: throw IOException("无法读取 PDF")
            input.use { source ->
                file.outputStream().use { dest ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var count = 0
                    while (true) {
                        val read = source.read(buffer)
                        if (read < 0) break
                        if (read == 0 || read > MAX_PAPER_BYTES - count)
                            throw IOException("PDF 读取失败或超过 16 MB")
                        dest.write(buffer, 0, read)
                        count += read
                    }
                }
            }
            withPaper(file) { require(it.pageCount > 0) { "PDF 没有可读页面" } }
            PaperImport(name, file.readBytes())
        } finally {
            file.delete()
        }
    }

internal inline fun <T> withPaper(file: File, action: (PdfRenderer) -> T): T {
    val fd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
    return fd.use { PdfRenderer(it).use(action) }
}

internal suspend fun openPaperDocument(
    file: File,
    number: Int,
    resumePage: Int? = null,
): PaperDocument =
    withContext(paperRendering) {
        withPaper(file) { pdf ->
            require(number in 1..pdf.pageCount) { "来源页码超过 PDF 总页数" }
            val openingNumber = resumePage?.takeIf { it in 1..pdf.pageCount } ?: number
            val opening = pdf.render(openingNumber)
            val lastRatio =
                if (openingNumber == pdf.pageCount) opening.ratio
                else pdf.openPage(pdf.pageCount - 1).use { it.paperRatio() }
            PaperDocument(pdf.pageCount, openingNumber, opening, lastRatio)
        }
    }

internal suspend fun renderPaperPage(file: File, number: Int): RenderedPaperPage =
    withContext(paperRendering) { withPaper(file) { it.render(number) } }

private fun PdfRenderer.Page.paperRatio(): Float {
    require(width > 0 && height > 0) { "PDF 页尺寸无效" }
    return width.toFloat() / height
}

private fun PdfRenderer.render(number: Int): RenderedPaperPage {
    require(number in 1..pageCount) { "来源页码超过 PDF 总页数" }
    return openPage(number - 1).use { page ->
        page.paperRatio()
        val scale = MAX_PAGE_EDGE.toDouble() / max(page.width, page.height)
        val bitmap =
            createBitmap(
                max(1, (page.width * scale).roundToInt()),
                max(1, (page.height * scale).roundToInt()),
            )
        bitmap.eraseColor(Color.WHITE)
        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
        RenderedPaperPage(bitmap)
    }
}

internal suspend fun cropPaperPage(page: Bitmap, area: PaperSelection): ByteArray =
    withContext(Dispatchers.Default) {
        val left = (min(area.start.x, area.end.x) * page.width).toInt().coerceIn(0, page.width - 1)
        val top = (min(area.start.y, area.end.y) * page.height).toInt().coerceIn(0, page.height - 1)
        val right =
            (max(area.start.x, area.end.x) * page.width).roundToInt().coerceIn(left + 1, page.width)
        val bottom =
            (max(area.start.y, area.end.y) * page.height)
                .roundToInt()
                .coerceIn(top + 1, page.height)
        val crop = Bitmap.createBitmap(page, left, top, right - left, bottom - top)
        try {
            ByteArrayOutputStream().use { out ->
                check(crop.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, out)) { "无法生成摘图" }
                out.toByteArray()
            }
        } finally {
            if (crop !== page) crop.recycle()
        }
    }
