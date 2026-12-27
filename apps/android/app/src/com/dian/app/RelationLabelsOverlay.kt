package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.SnapshotStateMap
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import com.dian.model.AssociationDisplay
import com.dian.model.AssociationRoutes
import com.dian.model.CanvasHit
import com.dian.model.CanvasLineEdit
import com.dian.model.HitKind
import com.dian.model.LayoutEdge
import com.dian.model.LayoutPoint
import com.dian.model.PresetKind
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.associationEndpoints
import com.dian.model.chooseCanvasHit
import com.dian.model.withAnchorPreview

private const val SINGLE_LABEL_SAMPLE = 0.36
private const val BIDIR_LABEL_SAMPLE = 0.50
private const val MIN_SCREEN_SPAN_PX = 76f
private const val CULL_PAD_X_PX = 80f
private const val CULL_PAD_Y_PX = 60f

internal class LabelOverlayEnv(
    val scene: Scene,
    val canvasId: String,
    val screen: WorkspaceScreen,
    val viewport: BoardViewport,
    val routes: AssociationRoutes,
    val preview: CanvasLineEdit?,
    val avoidPoints: List<Offset>,
    val branchCenters: Map<String, Offset>,
    val cache: RelationSceneCache,
    val prefs: RelationDisplayPrefs,
    val transientExpanded: SnapshotStateMap<LayoutEdge, Boolean>,
    val controller: WorkspaceController,
)

@Composable
internal fun RelationLabelsOverlay(
    scene: Scene,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    cache: RelationSceneCache,
    prefs: RelationDisplayPrefs,
    controller: WorkspaceController,
) {
    val canvasId = scene.canvas ?: return
    if (cache.groups.isEmpty()) return
    val transientExpanded =
        remember(scene.workspace, canvasId) { mutableStateMapOf<LayoutEdge, Boolean>() }
    val routes = rememberOverlayRoutes(scene, points, viewport.resizing)
    val preview = viewport.linePreviewFor(scene.token)
    val avoidPts = rememberHandleScreenOffsets(screen, points, viewport, preview)
    val env =
        LabelOverlayEnv(
            scene = scene,
            canvasId = canvasId,
            screen = screen,
            viewport = viewport,
            routes = routes,
            preview = preview,
            avoidPoints = avoidPts,
            branchCenters =
                screen.mindmapBranchNodes().associate { node ->
                    node.id to viewport.branchControlBounds(node, points.getValue(node.id)).center
                },
            cache = cache,
            prefs = prefs,
            transientExpanded = transientExpanded,
            controller = controller,
        )
    for (group in cache.groups) {
        RelationGroupOverlayItem(env, group)
    }
}

@Composable
private fun RelationGroupOverlayItem(env: LabelOverlayEnv, group: List<AssociationDisplay>) {
    val edge = group.first().link.edge
    val rev = env.prefs.revision
    val primaryId =
        remember(rev, env.scene.workspace, env.canvasId, group, env.screen.interaction.edge) {
            env.prefs.resolvePrimaryId(
                env.scene.workspace,
                env.canvasId,
                group,
                env.screen.interaction,
            )
        }
    val primary = group.firstOrNull { it.link.id == primaryId } ?: group.first()
    val pinned = env.prefs.isPinnedExpanded(env.scene.workspace, env.canvasId, edge)
    val expanded = group.size > 1 && (pinned || env.transientExpanded[edge] == true)
    val selectedInGroup = group.any {
        isRelationHighlighted(env.screen.interaction, edge, it.link.id)
    }
    val anchor = computeGroupLabelAnchor(primary, env, selectedInGroup || group.size > 1) ?: return
    if (expanded) {
        ExpandedRelationGroupCard(anchor, group, pinned, env)
    } else {
        CollapsedRelationGroupPill(anchor, primary, group.size - 1, selectedInGroup, env)
    }
}

internal fun WorkspaceController.selectRelationDisplay(item: AssociationDisplay) {
    val link = item.link
    chooseCanvasHit(CanvasHit(HitKind.RELATION, link.edge.from, link.edge.to, link.id))
}

@Composable
private fun rememberOverlayRoutes(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    resizing: Pair<String, com.dian.model.NodeGeometry>?,
): AssociationRoutes =
    remember(scene.nodes, scene.unsupportedCoordinates, points, resizing, scene.relations) {
        val shapes =
            scene.nodes
                .filter { it.id !in scene.unsupportedCoordinates }
                .mapNotNull { node ->
                    val pt = points[node.id]
                    val dims = if (resizing?.first == node.id) resizing.second else node.dimensions
                    pt?.let { node.id to ShapeGeometry(it, dims) }
                }
                .toMap()
        AssociationRoutes(shapes, scene.relations)
    }

@Composable
private fun rememberHandleScreenOffsets(
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    preview: CanvasLineEdit?,
): List<Offset> {
    val endpoints = screen.associationEndpoints(points, preview as? CanvasLineEdit.SetAnchors)
    return buildList {
        endpoints?.let {
            add(viewport.project(it.start))
            add(viewport.project(it.end))
        }
        screen.handlePositions(points, preview).values.mapTo(this, viewport::project)
    }
}

private fun computeGroupLabelAnchor(
    primary: AssociationDisplay,
    env: LabelOverlayEnv,
    forceWhenCompact: Boolean,
): Offset? {
    val link = primary.link
    val controls =
        (env.preview as? CanvasLineEdit.SetCurve)?.takeIf { it.edge == link.id }?.points
            ?: link.curvePoints
    val path = env.routes.path(link.withAnchorPreview(env.preview), controls)
    val screenSpan = ((path?.length ?: 0.0) * env.viewport.density * env.viewport.zoom).toFloat()
    val fraction =
        if (primary.shared?.preset?.kind == PresetKind.BIDIRECTIONAL) BIDIR_LABEL_SAMPLE
        else SINGLE_LABEL_SAMPLE
    val sample =
        if (path != null && (forceWhenCompact || screenSpan >= MIN_SCREEN_SPAN_PX)) {
            path.sample(fraction)
        } else null
    if (sample == null) return null
    val projected = env.viewport.project(sample.point)
    return projected.takeIf { isWithinBoardMargin(it, env.viewport.size) }
}

private fun isWithinBoardMargin(pt: Offset, boardSize: IntSize): Boolean {
    if (boardSize.width <= 0 || boardSize.height <= 0) return true
    val insideX = pt.x >= -CULL_PAD_X_PX && pt.x <= boardSize.width + CULL_PAD_X_PX
    val insideY = pt.y >= -CULL_PAD_Y_PX && pt.y <= boardSize.height + CULL_PAD_Y_PX
    return insideX && insideY
}
