package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import com.dian.model.DragAlignment
import com.dian.model.LayoutPoint
import com.dian.model.Scene

internal class BoardAlignment(private val viewport: BoardViewport) {
    private var alignment: DragAlignment? = null
    private var initialized = false
    private var raw: LayoutPoint? = null

    fun move(scene: Scene, id: String, delta: Offset, speed: Float) {
        viewport.cancelSmoothFocus()
        val origin = scene.nodes.first { it.id == id }.point
        val current = raw ?: viewport.dragged?.second ?: origin
        val scale = viewport.density * viewport.zoom
        val next = LayoutPoint(current.x + delta.x / scale, current.y + delta.y / scale)
        raw = next
        val shift = LayoutPoint(next.x - origin.x, next.y - origin.y)
        val adjusted = align(scene, setOf(id), shift, speed)
        viewport.dragged = id to LayoutPoint(origin.x + adjusted.x, origin.y + adjusted.y)
    }

    fun align(scene: Scene, ids: Set<String>, shift: LayoutPoint, speed: Float): LayoutPoint {
        if (!initialized) {
            initialized = true
            if (viewport.alignmentEnabled()) alignment = DragAlignment.begin(scene, ids)
        }
        val result =
            alignment?.resolve(
                shift,
                viewport.zoom.toDouble(),
                (speed / viewport.density).toDouble(),
            ) ?: return shift
        viewport.guides = result.guides
        return result.delta
    }
}

@Composable
internal fun BoardAlignmentGuides(viewport: BoardViewport) {
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.fillMaxSize()) {
        for (guide in viewport.guides) {
            drawLine(color, viewport.project(guide.from), viewport.project(guide.to), 1.dp.toPx())
        }
    }
}
