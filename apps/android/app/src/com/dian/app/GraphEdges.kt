package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.dian.model.AssociationPath
import com.dian.model.AssociationRoutes
import com.dian.model.CanvasLineEdit
import com.dian.model.LayoutEdge
import com.dian.model.LayoutPoint
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.isMindmap
import com.dian.model.mindmapBranchPath
import com.dian.model.withAnchorPreview

private const val PARENT_WIDTH = 2.2f
private const val PARENT_ALPHA = 0.78f
private const val TIMECHAIN_WIDTH = 3f
private const val RELATION_WIDTH = 2f
private const val ARROW_POSITION = 0.58f
private const val ARROW_LENGTH = 10f
private const val ARROW_HALF_WIDTH = 4.5f

@Composable
internal fun GraphEdges(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    resizing: Pair<String, com.dian.model.NodeGeometry>? = null,
    interaction: com.dian.model.CanvasInteraction = com.dian.model.CanvasInteraction(),
    extras: CanvasMotionExtrasHost = LocalCanvasMotion.current.extras,
    relationCache: RelationSceneCache = rememberRelationSceneCache(scene),
    relationPrefs: RelationDisplayPrefs = rememberRelationDisplayPrefs(),
) {
    val colors = MaterialTheme.colorScheme
    val mindmap = scene.isMindmap
    val geometryNodes =
        remember(
            scene.nodes,
            scene.relations,
            scene.unsupportedCoordinates,
            points,
            resizing,
            extras,
        ) {
            EdgeNodes(points, scene, resizing, extras)
        }
    val canvasId = scene.canvas.orEmpty()
    val rev = relationPrefs.revision
    val primaryByPair =
        remember(rev, scene.workspace, canvasId, relationCache.groups, interaction.edge) {
            relationCache.groups.associate { group ->
                group.first().link.edge to
                    relationPrefs.resolvePrimaryId(scene.workspace, canvasId, group, interaction)
            }
        }
    val groupSizes =
        remember(relationCache.groups) {
            relationCache.groups.associate { it.first().link.edge to it.size }
        }
    Canvas(Modifier.fillMaxSize()) {
        val linePreview = viewport.linePreviewFor(scene.token)
        val geometry = EdgeGeometry(viewport, geometryNodes, size)
        val parentColor = colors.outline.copy(alpha = PARENT_ALPHA)
        drawParentEdges(scene, geometry, interaction, mindmap, parentColor, colors.error)
        if (mindmap) drawCollapsingBranches(geometry, extras.collapseGhosts, parentColor)
        drawTimechainEdges(scene, geometry, interaction, colors.primary, colors.error)
        drawRelationEdges(
            scene,
            geometry,
            interaction,
            extras,
            colors.error,
            colors.tertiary,
            linePreview,
            relationCache,
            primaryByPair,
            groupSizes,
        )
        drawFreeLines(
            scene,
            viewport,
            interaction,
            linePreview,
            colors.error,
            colors.tertiary,
            RELATION_WIDTH * geometry.scale,
        )
    }
}

private fun DrawScope.drawTimechainEdges(
    scene: Scene,
    geometry: EdgeGeometry,
    interaction: com.dian.model.CanvasInteraction,
    normalColor: Color,
    selectedColor: Color,
) {
    val margin = (ARROW_LENGTH + ARROW_HALF_WIDTH + TIMECHAIN_WIDTH) * geometry.scale
    for (edge in scene.timechain) {
        val (from, to) = geometry.visibleShapes(edge) ?: continue
        val line = geometry.line(from, to)
        if (lineIntersectsBoard(line, margin)) {
            val edgeColor =
                if (interaction.matches(com.dian.model.HitKind.TIME, edge)) selectedColor
                else normalColor
            val width = TIMECHAIN_WIDTH * geometry.scale
            drawEdge(line, edgeColor, width, null)
            arrow(line, edgeColor, width, geometry.scale)
        }
    }
}

private fun DrawScope.drawParentEdges(
    scene: Scene,
    geometry: EdgeGeometry,
    interaction: com.dian.model.CanvasInteraction,
    mindmap: Boolean,
    normalColor: Color,
    selectedColor: Color,
) {
    val width = PARENT_WIDTH * geometry.scale
    for (edge in scene.parents) {
        val (from, to) = geometry.visibleShapes(edge, scaleMotion = mindmap) ?: continue
        val color =
            if (interaction.matches(com.dian.model.HitKind.PARENT, edge)) selectedColor
            else normalColor
        if (mindmap) {
            drawPolyline(
                mindmapBranchPath(from, to),
                geometry,
                color.copy(alpha = color.alpha * geometry.opacity(edge)),
                width,
            )
        } else {
            drawEdge(geometry.line(from, to), color, width, null)
        }
    }
}

private fun DrawScope.drawCollapsingBranches(
    geometry: EdgeGeometry,
    ghosts: List<CollapseGhost>,
    color: Color,
) {
    if (ghosts.isEmpty()) return
    val shapes = ghosts.associate { it.snap.id to it.shape }
    for (ghost in ghosts) {
        val from =
            ghost.snap.parentId?.let { shapes[it] ?: geometry.nodeShape(it, scaleMotion = true) }
                ?: continue
        drawPolyline(
            mindmapBranchPath(from, shapes.getValue(ghost.snap.id)),
            geometry,
            color.copy(alpha = color.alpha * (1f - ghost.progress)),
            PARENT_WIDTH * geometry.scale,
        )
    }
}

private fun DrawScope.drawPolyline(
    points: List<LayoutPoint>,
    geometry: EdgeGeometry,
    color: Color,
    width: Float,
    dash: PathEffect? = null,
) {
    if (color.alpha <= 0f || points.size < 2) return
    val start = geometry.project(points.first())
    if (points.size == 2) {
        drawEdge(start to geometry.project(points.last()), color, width, dash)
    } else {
        val path =
            Path().apply {
                moveTo(start.x, start.y)
                for (i in 1..points.lastIndex) {
                    val point = geometry.project(points[i])
                    lineTo(point.x, point.y)
                }
            }
        drawPath(
            path,
            color,
            style = Stroke(width = width, cap = StrokeCap.Round, pathEffect = dash),
        )
    }
}

private fun DrawScope.drawRelationEdges(
    scene: Scene,
    geometry: EdgeGeometry,
    interaction: com.dian.model.CanvasInteraction,
    extras: CanvasMotionExtrasHost?,
    errorColor: Color,
    normalColor: Color,
    preview: CanvasLineEdit?,
    relationCache: RelationSceneCache,
    primaryByPair: Map<LayoutEdge, String>,
    groupSizes: Map<LayoutEdge, Int>,
) {
    val foreground = ArrayList<com.dian.model.NamedLink>(scene.relations.size)
    for (link in scene.relations) {
        val primary = primaryByPair[link.edge] == link.id
        val highlighted = isRelationHighlighted(interaction, link.edge, link.id)
        if (primary || highlighted) {
            foreground.add(link)
        } else {
            val collapsedMulti = (groupSizes[link.edge] ?: 1) > 1 && link.curvePoints.isEmpty()
            drawSingleRelationEdge(
                link,
                geometry,
                extras,
                errorColor,
                normalColor,
                preview,
                relationCache,
                selected = false,
                secondaryCollapsed = collapsedMulti,
            )
        }
    }
    for (link in foreground) {
        val highlighted = isRelationHighlighted(interaction, link.edge, link.id)
        drawSingleRelationEdge(
            link,
            geometry,
            extras,
            errorColor,
            normalColor,
            preview,
            relationCache,
            selected = highlighted,
            secondaryCollapsed = false,
        )
    }
}

private fun DrawScope.drawSingleRelationEdge(
    link: com.dian.model.NamedLink,
    geometry: EdgeGeometry,
    extras: CanvasMotionExtrasHost?,
    errorColor: Color,
    normalColor: Color,
    preview: CanvasLineEdit?,
    relationCache: RelationSceneCache,
    selected: Boolean,
    secondaryCollapsed: Boolean,
) {
    val controls =
        (preview as? CanvasLineEdit.SetCurve)?.takeIf { it.edge == link.id }?.points
            ?: link.curvePoints
    val path = geometry.relationPath(link.withAnchorPreview(preview), controls) ?: return
    val progress = (extras?.edgeTrims?.get(link.id) ?: 1f).coerceIn(0f, 1f).toDouble()
    val spec =
        resolveRelationVisualSpec(
            display = relationCache.displays[link.id],
            edge = link.edge,
            selected = selected,
            secondaryCollapsed = secondaryCollapsed,
            scale = geometry.scale,
            baseColor = normalColor,
            errorColor = errorColor,
            occurrenceColors = relationCache.occurrenceColors,
        )
    val width = RELATION_WIDTH * geometry.scale * spec.widthMultiplier
    drawPolyline(path.prefix(progress), geometry, spec.color, width, spec.dash)
    drawSemanticMarkers(
        path = path,
        progress = progress,
        scale = geometry.scale,
        width = width,
        spec = spec,
        project = geometry::project,
    ) { tip, dir, c, w, s ->
        drawArrow(tip, dir, c, w, s)
    }
}

private class EdgeNodes(
    private val points: Map<String, LayoutPoint>,
    scene: Scene,
    private val resizing: Pair<String, com.dian.model.NodeGeometry>?,
    private val extras: CanvasMotionExtrasHost,
) {
    private val nodes = scene.nodes.associateBy { it.id }
    private val unsupported = scene.unsupportedCoordinates
    private val links = scene.relations
    val routes = derivedStateOf {
        AssociationRoutes(
            buildMap {
                for (id in nodes.keys) nodeShape(id)?.let { put(id, it) }
            },
            links,
        )
    }

    fun opacity(edge: LayoutEdge): Float =
        minOf(
            extras.activeNodeMotions.get(edge.from)?.alpha ?: 1f,
            extras.activeNodeMotions.get(edge.to)?.alpha ?: 1f,
        )

    fun nodeShape(id: String, scaleMotion: Boolean = false): ShapeGeometry? {
        val node = nodes[id]?.takeUnless { id in unsupported } ?: return null
        val dimensions = if (resizing?.first == id) resizing.second else node.dimensions
        val base = points.getValue(id)
        val motion = extras.activeNodeMotions.get(id)
        val shifted =
            LayoutPoint(
                base.x + (motion?.offsetWorldX ?: 0f),
                base.y + (motion?.offsetWorldY ?: 0f),
            )
        val shape = ShapeGeometry(shifted, dimensions)
        return if (scaleMotion && motion != null) {
            centeredNodeShape(
                shape.center,
                dimensions,
                minOf(motion.scaleX, motion.scaleY).toDouble(),
            )
        } else shape
    }
}

private class EdgeGeometry(
    private val viewport: BoardViewport,
    private val geometryNodes: EdgeNodes,
    size: Size,
) {
    val scale = viewport.density * viewport.zoom
    private val margin = (ARROW_LENGTH + ARROW_HALF_WIDTH + TIMECHAIN_WIDTH) * scale + 1f
    private val topLeft = viewport.unproject(Offset(-margin, -margin))
    private val bottomRight = viewport.unproject(Offset(size.width + margin, size.height + margin))

    fun visibleShapes(
        edge: LayoutEdge,
        scaleMotion: Boolean = false,
        cull: Boolean = true,
    ): Pair<ShapeGeometry, ShapeGeometry>? {
        val from = nodeShape(edge.from, scaleMotion)
        val to = nodeShape(edge.to, scaleMotion)
        if (from == null || to == null) return null
        return if (!cull || mayBeVisible(from, to)) from to to else null
    }

    fun relationPath(
        link: com.dian.model.NamedLink,
        controls: List<com.dian.model.AssociationCurvePoint>,
    ): AssociationPath? {
        val (from, to) = visibleShapes(link.edge, cull = false) ?: return null
        return if (controls.isEmpty() && !mayBeVisible(from, to, AssociationRoutes.MARGIN)) null
        else geometryNodes.routes.value.path(link, controls)
    }

    private fun mayBeVisible(from: ShapeGeometry, to: ShapeGeometry, pad: Double = 0.0): Boolean =
        maxOf(from.maxX, to.maxX) + pad >= topLeft.x &&
            minOf(from.minX, to.minX) - pad <= bottomRight.x &&
            maxOf(from.maxY, to.maxY) + pad >= topLeft.y &&
            minOf(from.minY, to.minY) - pad <= bottomRight.y

    fun project(point: LayoutPoint): Offset = viewport.project(point)

    fun opacity(edge: LayoutEdge) = geometryNodes.opacity(edge)

    fun nodeShape(id: String, scaleMotion: Boolean = false) =
        geometryNodes.nodeShape(id, scaleMotion)

    fun line(a: ShapeGeometry, b: ShapeGeometry): Pair<Offset, Offset> {
        val first = a.boundaryToward(b.center) ?: a.center
        val second = b.boundaryToward(a.center) ?: b.center
        return viewport.project(first) to viewport.project(second)
    }
}

private fun DrawScope.drawEdge(
    line: Pair<Offset, Offset>,
    color: Color,
    width: Float,
    dash: PathEffect?,
) {
    drawLine(color, line.first, line.second, width, cap = StrokeCap.Round, pathEffect = dash)
}

private fun DrawScope.arrow(line: Pair<Offset, Offset>, color: Color, width: Float, scale: Float) {
    val delta = line.second - line.first
    val length = delta.getDistance()
    if (length > 1f) {
        drawArrow(line.first + delta * ARROW_POSITION, delta / length, color, width, scale)
    }
}

private fun DrawScope.drawArrow(
    tip: Offset,
    direction: Offset,
    color: Color,
    width: Float,
    scale: Float,
) {
    val tail = tip - direction * (ARROW_LENGTH * scale)
    val side = Offset(-direction.y, direction.x) * (ARROW_HALF_WIDTH * scale)
    drawLine(color, tip, tail + side, width, cap = StrokeCap.Round)
    drawLine(color, tip, tail - side, width, cap = StrokeCap.Round)
}

private fun com.dian.model.CanvasInteraction.matches(
    kind: com.dian.model.HitKind,
    line: LayoutEdge,
    id: String? = null,
): Boolean {
    val selected = edge
    return (selected?.kind == kind &&
        selected.from == line.from &&
        selected.to == line.to &&
        selected.relation == id) ||
        candidates.any {
            it.kind == kind && it.from == line.from && it.to == line.to && it.relation == id
        }
}
