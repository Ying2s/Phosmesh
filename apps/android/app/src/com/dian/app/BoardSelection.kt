package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp

internal fun BoardViewport.clipToBoard(point: Offset): Offset =
    Offset(point.x.coerceIn(0f, size.width.toFloat()), point.y.coerceIn(0f, size.height.toFloat()))

internal fun selectionRect(first: Offset, last: Offset): Rect =
    Rect(
        minOf(first.x, last.x),
        minOf(first.y, last.y),
        maxOf(first.x, last.x),
        maxOf(first.y, last.y),
    )

@Composable
internal fun BoardSelectionBox(viewport: BoardViewport) {
    val ink = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        val box = viewport.selectionBox ?: return@Canvas
        drawRect(ink.copy(alpha = SELECTION_FILL_ALPHA), box.topLeft, box.size)
        drawRect(ink, box.topLeft, box.size, style = Stroke(2.dp.toPx()))
    }
}

private const val SELECTION_FILL_ALPHA = 0.16f
