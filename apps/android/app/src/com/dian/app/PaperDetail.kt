package com.dian.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.core.graphics.createBitmap
import java.io.File
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

private const val DETAIL_SETTLE_MS = 180L
private const val DETAIL_MIN_ZOOM = 1.35f
private const val DETAIL_MAX_EDGE = 2048
private const val DETAIL_MAX_PIXELS = 2_097_152

internal data class PaperDetailSource(
    val file: File,
    val page: Int,
    val viewport: PaperViewportState,
)

private data class PaperDetailWindow(val pageSize: IntSize, val visible: IntRect)

internal class PaperDetailPatch(val bitmap: ImageBitmap, val pageSize: IntSize, val area: IntRect)

/** Keep unclipped dimensions for translation to the original page coordinate system. */
internal fun LayoutCoordinates.paperBoundsInRoot(): IntRect {
    val origin = positionInRoot()
    val left = origin.x.roundToInt()
    val top = origin.y.roundToInt()
    return IntRect(left, top, left + size.width, top + size.height)
}

@Composable
internal fun rememberPaperDetailPatch(
    source: PaperDetailSource,
    preview: Bitmap,
    pageBounds: () -> IntRect,
): PaperDetailPatch? {
    var patch by remember(source, preview) { mutableStateOf<PaperDetailPatch?>(null) }
    LaunchedEffect(source, preview) {
        snapshotFlow { detailWindow(source, pageBounds(), preview) }
            .collectLatest { window ->
                patch = null
                if (window != null) {
                    delay(DETAIL_SETTLE_MS)
                    // The preview remains available if an optional display render fails.
                    paperOperation(onError = {}) {
                        patch = renderDetail(source, window)
                    }
                }
            }
    }
    return patch
}

private fun detailWindow(
    source: PaperDetailSource,
    page: IntRect,
    preview: Bitmap,
): PaperDetailWindow? {
    val viewport = source.viewport
    val needsDetail = page.width > preview.width || page.height > preview.height
    if (!needsDetail || viewport.scale < DETAIL_MIN_ZOOM || viewport.list.isScrollInProgress)
        return null
    val layout = viewport.list.layoutInfo
    val mainPage =
        layout.visibleItemsInfo.maxByOrNull { item ->
            minOf(item.offset + item.size, layout.viewportEndOffset) -
                maxOf(item.offset, layout.viewportStartOffset)
        }
    return if (mainPage?.index == source.page - 1 && page.overlaps(viewport.bounds)) {
        val visible = page.intersect(viewport.bounds)
        PaperDetailWindow(
            page.size,
            IntRect(
                visible.left - page.left,
                visible.top - page.top,
                visible.right - page.left,
                visible.bottom - page.top,
            ),
        )
    } else null
}

@Composable
internal fun PaperDetailOverlay(patch: PaperDetailPatch, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        if (
            size.width.roundToInt() == patch.pageSize.width &&
                size.height.roundToInt() == patch.pageSize.height
        ) {
            drawImage(patch.bitmap, dstOffset = patch.area.topLeft, dstSize = patch.area.size)
        }
    }
}

private suspend fun renderDetail(
    source: PaperDetailSource,
    window: PaperDetailWindow,
): PaperDetailPatch {
    var pending: Bitmap? = null
    var handedOff = false
    try {
        val result =
            withContext(paperRendering) {
                withPaper(source.file) { pdf ->
                    pdf.openPage(source.page - 1).use { page ->
                        ensureActive()
                        val size = detailBitmapSize(window.visible)
                        val bitmap = createBitmap(size.width, size.height)
                        pending = bitmap
                        bitmap.eraseColor(Color.WHITE)
                        page.render(
                            bitmap,
                            null,
                            detailMatrix(window, size, page),
                            PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY,
                        )
                        ensureActive()
                        PaperDetailPatch(bitmap.asImageBitmap(), window.pageSize, window.visible)
                    }
                }
            }
        handedOff = true
        return result
    } finally {
        if (!handedOff) pending?.recycle()
    }
}

private fun detailBitmapSize(area: IntRect): IntSize {
    val width = area.width.toDouble()
    val height = area.height.toDouble()
    val edgeScale = DETAIL_MAX_EDGE / maxOf(width, height)
    val pixelScale = sqrt(DETAIL_MAX_PIXELS / (width * height))
    val scale = minOf(1.0, edgeScale, pixelScale)
    return IntSize(
        (width * scale).toInt().coerceAtLeast(1),
        (height * scale).toInt().coerceAtLeast(1),
    )
}

private fun detailMatrix(
    window: PaperDetailWindow,
    output: IntSize,
    page: PdfRenderer.Page,
): Matrix {
    require(page.width > 0 && page.height > 0) { "PDF 页尺寸无效" }
    val sx = output.width.toFloat() / window.visible.width
    val sy = output.height.toFloat() / window.visible.height
    return Matrix().apply {
        setScale(sx * window.pageSize.width / page.width, sy * window.pageSize.height / page.height)
        postTranslate(-window.visible.left * sx, -window.visible.top * sy)
    }
}
