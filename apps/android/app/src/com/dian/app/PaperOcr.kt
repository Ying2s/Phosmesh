package com.dian.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.core.graphics.createBitmap
import com.dian.model.PaperRegion
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutionException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class RecognizedLine(val value: String, val region: PaperRegion)

internal fun PaperRegion.asSelection(): PaperSelection {
    val scale = PaperRegion.UNITS.toFloat()
    return PaperSelection(
        androidx.compose.ui.geometry.Offset(left / scale, top / scale),
        androidx.compose.ui.geometry.Offset(right / scale, bottom / scale),
    )
}

internal fun Rect.normalized(bitmap: Bitmap): PaperRegion {
    val scale = PaperRegion.UNITS
    fun unit(value: Int, extent: Int) = (value * scale / extent).coerceIn(0, scale)
    return PaperRegion(
        unit(left, bitmap.width),
        unit(top, bitmap.height),
        unit(right, bitmap.width),
        unit(bottom, bitmap.height),
    )
}

private const val MIN_OCR_EDGE = 64

internal fun Bitmap.selectedArea(area: PaperRegion): Bitmap {
    val scale = PaperRegion.UNITS
    val x = area.left * width / scale
    val y = area.top * height / scale
    val right = (area.right * width + scale - 1) / scale
    val bottom = (area.bottom * height + scale - 1) / scale
    val crop = Rect(x, y, right, bottom)
    val w = crop.width().coerceAtLeast(MIN_OCR_EDGE)
    val h = crop.height().coerceAtLeast(MIN_OCR_EDGE)
    val output = createBitmap(w, h)
    output.eraseColor(Color.WHITE)
    val dest = Rect(crop)
    dest.offsetTo((w - crop.width()) / 2, (h - crop.height()) / 2)
    Canvas(output).drawBitmap(this, crop, dest, null)
    return output
}

// Await on a worker so a cancelled composition cannot recycle an in-flight native image.
internal class PaperRecognizer : AutoCloseable {
    private val recognizer =
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    override fun close() = recognizer.close()

    suspend fun read(file: File, page: Int, area: PaperRegion? = null): List<RecognizedLine> =
        withContext(paperRendering) {
            val bitmap = renderPaperPage(file, page).bitmap
            try {
                val input = if (area != null) bitmap.selectedArea(area) else bitmap
                try {
                    recognize(input)
                } finally {
                    if (input !== bitmap) input.recycle()
                }
            } finally {
                bitmap.recycle()
            }
        }

    private fun recognize(bitmap: Bitmap): List<RecognizedLine> {
        val image = InputImage.fromBitmap(bitmap, 0)
        val result =
            try {
                Tasks.await(recognizer.process(image))
            } catch (failure: ExecutionException) {
                throw IOException("离线识别失败，请重试或缩小选区", failure)
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("离线识别中断", failure)
            }
        return result.textBlocks.flatMap { block ->
            block.lines.map { line ->
                val box = requireNotNull(line.boundingBox) { "文字位置缺失" }
                RecognizedLine(line.text, box.normalized(bitmap))
            }
        }
    }
}

internal suspend fun recognizeSelection(file: File, selection: PaperDraftSelection): String =
    withContext(Dispatchers.Default) {
        val area = requireNotNull(selection.area.region()) { "请重新框选文字" }
        PaperRecognizer().use { reader ->
            val lines = reader.read(file, selection.page, area)
            checkedPaperExcerptText(lines.joinToString("\n") { it.value })
        }
    }

@Composable
internal fun PaperRecognitionEffects(file: File, state: PaperReaderState, total: Int) {
    val search = state.search
    val cache = LocalContext.current.cacheDir
    LaunchedEffect(file, search.indexing) {
        if (search.indexing) {
            search.indexedPages = 0
            try {
                paperOperation({ state.error = it }) {
                    search.index =
                        PaperOcrIndex.build(cache, file, total) { search.indexedPages = it }
                    search.closeAndClear()
                    search.open = true
                }
            } finally {
                search.indexing = false
            }
        } else if (search.index == null) {
            paperOperation({ state.error = it }) {
                search.index = PaperOcrIndex.load(cache, file, total)
            }
        }
    }
    val selection = state.selection
    val forced = state.forceOcr
    LaunchedEffect(file, selection, state.tool, forced) {
        if (state.tool == PaperTool.TEXT && selection != null) {
            paperOperation({ state.error = it }) {
                extractBoxText(file, state, selection, forced > 0)
            }
        }
    }
}

private suspend fun extractBoxText(
    file: File,
    state: PaperReaderState,
    selection: PaperDraftSelection,
    forced: Boolean,
) {
    val native =
        if (!forced && supportsPaperTextSelection()) {
            selectedPaperText(file, selection.page, selection.area)
        } else ""
    if (native.isNotBlank() && native.none { it == '\uFFFD' || it == '\u0000' }) {
        state.text = native
        return
    }
    state.recognizing = true
    try {
        val recognized = recognizeSelection(file, selection)
        if (state.selection == selection) {
            state.text = recognized
            if (recognized.isBlank()) state.error = "选区没有文字，可以切换到框选摘图"
        }
    } finally {
        state.recognizing = false
    }
}

@Composable
internal fun PaperOcrMenu(state: PaperReaderState, onDismiss: () -> Unit) {
    val range = state.textRange
    val selected = state.selection
    val hasSelection = selected != null || range != null
    if (hasSelection && !state.recognizing && !state.submitting) {
        PaperMoreMenuRow(AppIcons.Edit, "重新识别文字") {
            onDismiss()
            val box =
                selected
                    ?: range?.let { PaperDraftSelection(it.page, it.sourceRegion.asSelection()) }
            if (box != null) {
                state.changeTool(PaperTool.TEXT)
                state.select(box.page, box.area)
                state.forceOcr++
            }
        }
    }
    val search = state.search
    val label =
        when {
            search.indexing -> "停止全文识别"
            search.index != null -> "重新识别全文"
            else -> "离线识别全文"
        }
    PaperMoreMenuRow(AppIcons.Search, label) {
        onDismiss()
        state.error = null
        search.indexing = !search.indexing
    }
}
