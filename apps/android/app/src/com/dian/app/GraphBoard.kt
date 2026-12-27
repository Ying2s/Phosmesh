package com.dian.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PointMode
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.dian.model.LayoutPoint
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.ShapeGeometry
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineRulerModel
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay
import java.time.LocalDate
import kotlin.math.ceil
import kotlin.math.floor

private const val BASE_GRID_STEP = 32.0
private const val MIN_GRID_PIXEL_GAP = 18f
private const val MAX_GRID_DOTS = 2400
private const val GRID_DOT_ALPHA = 0.45f
private const val GRID_DOT_SIZE = 2f
private const val PENDING_RADIUS = 20f
private const val PENDING_STROKE = 2f
private const val MULTITRACK_GRAPH_SCHEMA = 3

internal class BoardInteractionHooks(
    val gestureHooks: BoardGestureHooks = BoardGestureHooks(),
    val onRequestAppointmentToggle: (NodeInfo, String) -> Unit = { _, _ -> },
    val onBoardSizeMeasured: (IntSize) -> Unit = {},
    val selectionFocusRequest: SelectionFocusRequest? = null,
    val chromeBounds: CanvasChromeBounds? = null,
    val onClearSelectionFocus: () -> Unit = {},
)

@Composable
internal fun GraphBoard(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
    viewportState: BoardViewport? = null,
    interactionHooks: BoardInteractionHooks = BoardInteractionHooks(),
    today: LocalDate = controller.currentDay(),
    axisProjection: TimelineCanvasProjection? = null,
) {
    val scene = screen.scene ?: return
    val (viewport, motion) = rememberBoardMotion(scene.canvas, viewportState)
    val direction = scene.canvases.find { it.id == scene.canvas }?.direction
    val resolvedProjection =
        axisProjection
            ?: rememberMultitrackProjection(
                scene.takeIf { (it.graphSchema ?: 1) >= MULTITRACK_GRAPH_SCHEMA },
                narrative,
                direction,
                viewport,
                today,
            )
    val points = rememberBoardPoints(screen, narrative, viewport, today, resolvedProjection)
    val reader = LocalStudyReader.current
    val latestScreen by rememberUpdatedState(screen)
    val latestPoints by rememberUpdatedState(points)
    val latestHooks by
        rememberUpdatedState(
            interactionHooks.gestureHooks.copy(onOpenPaperExcerpt = reader::openPaperExcerpt)
        )
    val latestToday by rememberUpdatedState(today)
    GraphBoardEffects(scene, screen, points, viewport, motion, controller, interactionHooks)
    Box(
        modifier
            .semantics { contentDescription = "画布操作区" }
            .clipToBounds()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .studyDropBoard(reader, viewport) { point ->
                excerptParentAt(latestScreen, latestPoints, viewport, point)
            }
            .onGloballyPositioned { viewport.recordWindowOrigin(it.positionInWindow()) }
            .onSizeChanged { size ->
                interactionHooks.onBoardSizeMeasured(size)
                viewport.initializeBoard(size, screen, points, resolvedProjection)
            }
            .pointerInput(scene.canvas, screen.activeTool, screen.interaction.epoch) {
                boardGestures(
                    { latestScreen },
                    { latestPoints },
                    viewport,
                    motion,
                    controller,
                    { latestHooks },
                    { latestToday },
                    { point -> reader.pasteAt = point },
                )
            }
    ) {
        GraphBoardContent(
            scene,
            screen,
            controller,
            viewport,
            points,
            resolvedProjection,
            interactionHooks,
        )
    }
}

@Composable
private fun rememberBoardMotion(
    canvasId: String?,
    viewportState: BoardViewport?,
): Pair<BoardViewport, BoardDragMotion> {
    val density = LocalDensity.current.density
    val viewport =
        viewportState
            ?: rememberSaveable(canvasId, density, saver = boardViewportSaver(density)) {
                BoardViewport(density)
            }
    val scope = rememberCoroutineScope()
    val view = LocalView.current
    val feedback = LocalRulerFeedback.current
    androidx.compose.runtime.SideEffect {
        viewport.reconnectEnabled = { feedback.reconnectEnabled }
        viewport.alignmentEnabled = { feedback.settings.value.alignmentEnabled }
    }
    val latestFeedback by rememberUpdatedState(feedback)
    val motion =
        remember(viewport, scope, view) {
            BoardDragMotion(viewport, scope) { latestFeedback.pulseFeedback(view, it) }
        }
    return viewport to motion
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.GraphBoardContent(
    scene: com.dian.model.Scene,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    projection: TimelineCanvasProjection?,
    interactionHooks: BoardInteractionHooks,
) {
    val relationCache = rememberRelationSceneCache(scene)
    val relationPrefs = rememberRelationDisplayPrefs()
    BoardDotGrid(viewport)
    TimelineTrackRails(scene, projection, viewport)
    TimelineTrackAxisCanvas(scene, projection, viewport)
    GraphEdges(
        scene = scene,
        points = points,
        viewport = viewport,
        resizing = viewport.resizing,
        interaction = screen.interaction,
        relationCache = relationCache,
        relationPrefs = relationPrefs,
    )
    RelationLabelsOverlay(
        scene = scene,
        screen = screen,
        points = points,
        viewport = viewport,
        cache = relationCache,
        prefs = relationPrefs,
        controller = controller,
    )
    TimelineTrackHeaders(
        scene,
        viewport,
        screen.busy,
        interactionHooks.gestureHooks.onOpenTrackDetail,
    )
    TimelineTrackAxisSemantics(scene, projection, viewport)
    PendingPoints(screen, viewport)
    BranchGhosts(screen, viewport)
    GraphNodes(screen, controller, viewport, points, interactionHooks)
    MindmapBranchControls(screen, viewport, points, controller)
    LineBoardHandles(screen, viewport, points, controller)
    AssociationHandles(screen, viewport, points)
    BoardAlignmentGuides(viewport)
    GroupPlacementGhost(screen, viewport)
    CanvasDebrisOverlay(viewport)
    if (screen.interaction.boxSelection != null) {
        BoardSelectionBox(viewport)
    }
    if (scene.nodes.isEmpty() && scene.tracks.isEmpty() && scene.freeLines.isEmpty()) {
        EmptyBoardOverlay(Modifier.align(Alignment.Center))
    }
}

@Composable
private fun GraphBoardEffects(
    scene: com.dian.model.Scene,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    motion: BoardDragMotion,
    controller: WorkspaceController,
    interactionHooks: BoardInteractionHooks,
) {
    CanvasMotionEffect(screen, viewport, points, viewport.heldNodeId)
    BoardViewportEffects(scene, screen, points, viewport, motion, controller)
    interactionHooks.chromeBounds?.let { bounds ->
        SelectionFocusEffect(
            interactionHooks.selectionFocusRequest,
            screen,
            points,
            SelectionFocusHost(viewport, bounds, interactionHooks.onClearSelectionFocus),
        )
    }
}

@Composable
private fun BoardViewportEffects(
    scene: com.dian.model.Scene,
    screen: WorkspaceScreen,
    points: Map<String, LayoutPoint>,
    viewport: BoardViewport,
    motion: BoardDragMotion,
    controller: WorkspaceController,
) {
    LaunchedEffect(screen.interaction.boxSelection) {
        if (screen.interaction.boxSelection == null) {
            viewport.selectionEndAnchor = null
        }
    }
    LaunchedEffect(scene.workspace, scene.canvas) {
        viewport.selectionEndAnchor = null
        viewport.dragged = null
        viewport.draggedTrack = null
        viewport.trackPositionsPreview = emptyMap()
        viewport.resizing = null
        viewport.collisionPreview = emptyMap()
        viewport.resizeCommitTracker.clear()
        viewport.trackCommitTracker.clear()
        viewport.linePreview = null
        viewport.lineCommitTracker.clear()
        motion.finishImmediately()
    }
    LaunchedEffect(
        scene.token,
        screen.busy,
        motion.commitTracker.resolved,
        viewport.resizeCommitTracker.active,
        viewport.resizeCommitTracker.resolved,
        viewport.trackCommitTracker.active,
        viewport.trackCommitTracker.resolved,
        viewport.lineCommitTracker.active,
        viewport.lineCommitTracker.resolved,
    ) {
        motion.onSceneObserved(scene.token, screen.busy)
        clearResolvedCommit(viewport.resizeCommitTracker, scene.token, screen.busy) {
            viewport.resizing = null
            viewport.collisionPreview = emptyMap()
        }
        clearResolvedCommit(viewport.trackCommitTracker, scene.token, screen.busy) {
            viewport.draggedTrack = null
            viewport.trackPositionsPreview = emptyMap()
        }
        clearResolvedCommit(viewport.lineCommitTracker, scene.token, screen.busy) {
            viewport.linePreview = null
        }
    }
    SearchFocusViewportEffect(scene, screen, points, viewport)
    TimelineFocusEffect(scene, screen, points, viewport, controller)
}

@Composable
internal fun BoardDotGrid(viewport: BoardViewport) {
    val dotColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = GRID_DOT_ALPHA)
    Canvas(Modifier.fillMaxSize()) {
        val currentZoom = viewport.zoom
        val currentPan = viewport.panOffset
        val scale = viewport.density * currentZoom
        var step = BASE_GRID_STEP
        while (step * scale < MIN_GRID_PIXEL_GAP) step *= 2.0
        val topLeft = viewport.unproject(Offset.Zero)
        val bottomRight = viewport.unproject(Offset(size.width, size.height))
        val startX = ceil(topLeft.x / step) * step
        val startY = ceil(topLeft.y / step) * step
        val cols = floor((bottomRight.x - startX) / step).toInt() + 1
        val rows = floor((bottomRight.y - startY) / step).toInt() + 1
        if (cols <= 0 || rows <= 0 || cols * rows > MAX_GRID_DOTS) return@Canvas
        val dots = ArrayList<Offset>(cols * rows)
        for (ix in 0 until cols) {
            val wx = startX + ix * step
            val sx = (wx * scale).toFloat() + currentPan.x
            for (iy in 0 until rows) {
                val wy = startY + iy * step
                val sy = (wy * scale).toFloat() + currentPan.y
                dots.add(Offset(sx, sy))
            }
        }
        drawPoints(
            points = dots,
            pointMode = PointMode.Points,
            color = dotColor,
            strokeWidth = GRID_DOT_SIZE * viewport.density.coerceAtMost(2f),
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun EmptyBoardOverlay(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.padding(AppSpace.large),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        MatrixMorphLoader(
            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
            size = 44.dp,
            pullProgress = 1f,
            active = false,
        )
    }
}

@Composable
private fun GraphNodes(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    points: Map<String, LayoutPoint>,
    interactionHooks: BoardInteractionHooks,
) {
    val scene = screen.scene ?: return
    val childCreation =
        screen.activeTool == com.dian.model.CanvasTool.CHILD && screen.creatingPoint != null
    val shown = visibleBoardNodes(scene, points, viewport, screen.selectedNode)
    shown.forEach { original ->
        val node =
            if (viewport.resizing?.first == original.id)
                original.copy(geometry = viewport.resizing?.second)
            else original
        key(node.id) {
            GraphNode(
                NodePresentation(
                    node,
                    scene.modules[node.module],
                    scene.token,
                    screen.busy && !childCreation,
                    points.getValue(node.id),
                    screen.search?.highlights?.get(node.id).orEmpty().mapNotNull { id ->
                        scene.tags.singleOrNull { it.id == id }?.color
                    },
                ),
                viewport,
                controller,
                screen,
                interactionHooks,
            )
        }
    }
}

@Composable
private fun PendingPoints(screen: WorkspaceScreen, viewport: BoardViewport) {
    Canvas(Modifier.fillMaxSize()) {
        (screen.pendingPoints + listOfNotNull(screen.creatingPoint)).forEach { pending ->
            drawCircle(
                androidx.compose.ui.graphics.Color.Gray,
                PENDING_RADIUS * viewport.density,
                viewport.project(pending.center),
                style =
                    androidx.compose.ui.graphics.drawscope.Stroke(
                        PENDING_STROKE * viewport.density
                    ),
            )
        }
    }
}

internal fun boardAnchorPoint(
    scene: com.dian.model.Scene,
    points: Map<String, LayoutPoint>,
    selectedId: String? = null,
    axisProjection: TimelineCanvasProjection? = null,
): LayoutPoint {
    val fallbackId =
        selectedId
            ?: scene.canvases
                .find { it.id == scene.canvas && it.narrative == Narrative.TIMELINE }
                ?.let { TimelineRulerModel.buildSlots(scene).firstOrNull()?.occurrenceId }
    val target =
        fallbackId
            ?.takeUnless { it in scene.unsupportedCoordinates }
            ?.let { id -> scene.nodes.find { it.id == id } }
            ?: scene.nodes.firstOrNull { it.id !in scene.unsupportedCoordinates }
    return target?.let { node ->
        points[node.id]?.let { ShapeGeometry(it, node.dimensions).center }
    } ?: axisProjection?.tracks?.values?.firstOrNull()?.todayCenter ?: LayoutPoint(0.0, 0.0)
}
