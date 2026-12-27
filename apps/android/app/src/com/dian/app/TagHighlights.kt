package com.dian.app

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt

/** Draw every matched color above the card; its module fill is unchanged. */
internal fun Modifier.tagHighlights(
    colors: List<String>,
    shape: com.dian.model.NodeShape = com.dian.model.NodeShape.ROUNDED_RECTANGLE,
): Modifier = drawWithContent {
    drawContent()
    if (colors.isNotEmpty()) {
        val maximum = minOf(size.width, size.height) / 3
        val step = minOf(3.dp.toPx(), maximum / colors.size)
        colors.forEachIndexed { index, color ->
            val inset = step * (index + 0.5f)
            val radius =
                when (shape) {
                    com.dian.model.NodeShape.CIRCLE,
                    com.dian.model.NodeShape.CAPSULE -> minOf(size.width, size.height) / 2
                    com.dian.model.NodeShape.ROUNDED_RECTANGLE -> 24.dp.toPx()
                }
            drawRoundRect(
                Color(color.toColorInt()),
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                cornerRadius = CornerRadius((radius - inset).coerceAtLeast(0f)),
                style = Stroke(step),
            )
        }
    }
}
