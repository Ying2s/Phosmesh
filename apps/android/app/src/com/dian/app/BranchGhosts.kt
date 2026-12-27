package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import com.dian.model.LayoutPoint
import com.dian.model.NodeInfo
import com.dian.model.NodeShape
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceScreen
import com.dian.model.displayGeometry
import com.dian.model.mindmapBranchPath

private const val OUTLINE_ALPHA = 0.65f
private const val FILL_ALPHA = 0.16f
private const val ROUNDING = 16f

internal fun BoardViewport.revealedInView(node: NodeInfo): Boolean {
    val start = project(node.point)
    val dimensions = node.displayGeometry
    val end =
        project(LayoutPoint(node.point.x + dimensions.width, node.point.y + dimensions.height))
    val visibleStart = start.x >= 0f && start.y >= 0f
    return visibleStart && end.x <= size.width && end.y <= size.height
}

@Composable
internal fun BranchGhosts(screen: WorkspaceScreen, viewport: BoardViewport) {
    val scene = screen.scene ?: return
    val preview = screen.interaction.branch?.takeIf { it.token == scene.token } ?: return
    val color = MaterialTheme.colorScheme.primary
    val paths =
        remember(preview) {
            val nodes = (scene.nodes + preview.revealed).associateBy { it.id }
            preview.revealed.mapNotNull { node ->
                val parent = nodes[node.parent] ?: return@mapNotNull null
                mindmapBranchPath(
                    ShapeGeometry(parent.point, parent.displayGeometry),
                    ShapeGeometry(node.point, node.displayGeometry),
                )
            }
        }
    Canvas(Modifier.fillMaxSize()) {
        val scale = viewport.zoom * viewport.density
        val outline = Stroke(2.dp.toPx())
        for (path in paths) {
            drawPoints(
                path.map(viewport::project),
                PointMode.Polygon,
                color.copy(alpha = OUTLINE_ALPHA),
                outline.width,
            )
        }
        for (node in preview.revealed) {
            val origin = viewport.project(node.point)
            val geometry = node.displayGeometry
            val extent = Size(geometry.width.toFloat() * scale, geometry.height.toFloat() * scale)
            val radius =
                if (geometry.shape == NodeShape.ROUNDED_RECTANGLE) ROUNDING * scale
                else extent.minDimension / 2
            drawRoundRect(color, origin, extent, CornerRadius(radius), alpha = FILL_ALPHA)
            drawRoundRect(
                color,
                origin,
                extent,
                CornerRadius(radius),
                alpha = OUTLINE_ALPHA,
                style = outline,
            )
        }
    }
}
