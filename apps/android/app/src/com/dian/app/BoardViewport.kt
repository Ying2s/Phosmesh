package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.dian.model.CollisionBox
import com.dian.model.CollisionOutcome
import com.dian.model.LayoutPoint
import com.dian.model.LocalCollisionSolver
import com.dian.model.Narrative
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.ShapeGeometry
import com.dian.model.TimelineDirection
import com.dian.model.TimelineLayout
import com.dian.model.TrackInfo
import com.dian.model.displayGeometry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val MIN_ZOOM = 0.25f
private const val MAX_ZOOM = 3f
internal val BOARD_ZOOM_RANGE = MIN_ZOOM..MAX_ZOOM
private const val INITIAL_VERTICAL_FRACTION = 3f
private const val SAVED_VIEWPORT_FIELDS = 5
private const val SAVED_WIDTH_INDEX = 3
private const val SAVED_HEIGHT_INDEX = 4

internal class BoardViewport(val density: Float, saved: List<Float>? = null) {
    var zoom by mutableFloatStateOf(1f)
    private var pan by mutableStateOf(Offset.Zero)
    private var initialized = false
    var size by mutableStateOf(IntSize.Zero)
        private set

    private var pendingFocus: LayoutPoint? = null
    var resizing by mutableStateOf<Pair<String, NodeGeometry>?>(null)
    var linePreview by mutableStateOf<com.dian.model.CanvasLineEdit?>(null)
    var dragged by mutableStateOf<Pair<String, LayoutPoint>?>(null)
    var draggedTrack by mutableStateOf<Pair<String, Double>?>(null)
    var trackPositionsPreview by mutableStateOf<Map<String, Double>>(emptyMap())
    var reconnect by mutableStateOf<ReconnectPreview?>(null)
    var reconnectEnabled: () -> Boolean = { true }
    var alignmentEnabled: () -> Boolean = { true }
    var guides by mutableStateOf<List<com.dian.model.AlignmentGuide>>(emptyList())
    var selectionBox by mutableStateOf<Rect?>(null)
    var selectionEndAnchor by mutableStateOf<Offset?>(null)
    var collisionPreview by mutableStateOf<Map<String, LayoutPoint>>(emptyMap())
    var draggedSelection by mutableStateOf<Set<String>>(emptySet())
    var heldNodeId by mutableStateOf<String?>(null)
    var settlingNodeId by mutableStateOf<String?>(null)
    var settlePoints by mutableStateOf<Map<String, LayoutPoint>>(emptyMap())
    var pickupScale by mutableFloatStateOf(1f)
    val resizeCommitTracker = CommitTracker()
    val trackCommitTracker = CommitTracker()
    val lineCommitTracker = CommitTracker()
    private var restoredSize: Offset? = null
    private var focusJob: Job? = null

    var browsingRelations = false
    private var windowOrigin: Offset? = null

    // A transient banner above the board can disappear behind the relationship dialog.
    fun recordWindowOrigin(origin: Offset) {
        if (!origin.finite) return
        val previous = windowOrigin
        windowOrigin = origin
        if (browsingRelations && previous != null && previous != origin) {
            val adjusted = pan + (previous - origin)
            if (adjusted.finite) pan = adjusted
        }
    }

    val panOffset: Offset
        get() = pan

    val isInitialized: Boolean
        get() = initialized && size != IntSize.Zero

    init {
        if (saved != null) {
            require(saved.size == SAVED_VIEWPORT_FIELDS && saved.all { it.isFinite() })
            require(saved[0] in MIN_ZOOM..MAX_ZOOM)
            zoom = saved[0]
            pan = Offset(saved[1] * density, saved[2] * density)
            restoredSize =
                Offset(saved[SAVED_WIDTH_INDEX] * density, saved[SAVED_HEIGHT_INDEX] * density)
            initialized = true
        }
    }

    fun saved(): List<Float> =
        listOf(zoom, pan.x / density, pan.y / density, size.width / density, size.height / density)

    fun project(point: LayoutPoint): Offset =
        Offset((point.x * density * zoom).toFloat(), (point.y * density * zoom).toFloat()) + pan

    fun unproject(point: Offset): LayoutPoint =
        LayoutPoint(
            ((point.x - pan.x) / density / zoom).toDouble(),
            ((point.y - pan.y) / density / zoom).toDouble(),
        )

    fun initialize(size: IntSize, center: LayoutPoint = LayoutPoint(0.0, 0.0)): Boolean {
        val changed = this.size != size
        restoredSize?.let {
            pan += Offset((size.width - it.x) / 2, (size.height - it.y) / 2)
            restoredSize = null
        }
        this.size = size
        if (!initialized) {
            pan =
                Offset(
                    size.width / 2f - (center.x * density).toFloat(),
                    size.height / INITIAL_VERTICAL_FRACTION - (center.y * density).toFloat(),
                )
            initialized = true
        }
        pendingFocus?.let { focus(it) }
        return changed
    }

    fun cancelSmoothFocus() {
        focusJob?.cancel()
        focusJob = null
    }

    fun focus(point: LayoutPoint) {
        cancelSmoothFocus()
        if (size == IntSize.Zero) pendingFocus = point
        else {
            pan =
                Offset(
                    size.width / 2f - (point.x * density * zoom).toFloat(),
                    size.height / 2f - (point.y * density * zoom).toFloat(),
                )
            pendingFocus = null
        }
    }

    fun animateFocusTo(
        point: LayoutPoint,
        scope: CoroutineScope,
        targetScreenCenter: Offset? = null,
    ) {
        if (size == IntSize.Zero) {
            pendingFocus = point
            return
        }
        pendingFocus = null
        val center = targetScreenCenter ?: Offset(size.width / 2f, size.height / 2f)
        val targetPan =
            Offset(
                center.x - (point.x * density * zoom).toFloat(),
                center.y - (point.y * density * zoom).toFloat(),
            )
        if (!center.finite || !targetPan.finite) return
        val startPan = pan
        focusJob?.cancel()
        focusJob = scope.launch {
            val anim = Animatable(startPan, Offset.VectorConverter)
            anim.animateTo(
                targetPan,
                animationSpec =
                    spring(
                        dampingRatio = Spring.DampingRatioNoBouncy,
                        stiffness = Spring.StiffnessMediumLow,
                    ),
            ) {
                pan = value
            }
        }
    }

    fun transform(centroid: Offset, delta: Offset, factor: Float): Boolean {
        val validInput = centroid.finite && delta.finite
        val validFactor = factor.isFinite() && factor > 0f
        val next = (zoom * factor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        val nextPan = centroid - (centroid - pan) * (next / zoom) + delta
        val accepted = validInput && validFactor && nextPan.finite
        if (accepted) {
            cancelSmoothFocus()
            pan = nextPan
            zoom = next
        }
        return accepted
    }

    fun updateDragCollision(
        nodes: List<NodeInfo>,
        narrative: Narrative,
        id: String,
        tracks: List<TrackInfo> = emptyList(),
        direction: TimelineDirection? = null,
        hiddenNodes: List<NodeInfo> = emptyList(),
        today: java.time.LocalDate = java.time.LocalDate.now(),
    ) {
        val current = dragged?.takeIf { it.first == id }?.second
        val target = nodes.find { it.id == id }
        collisionPreview =
            when {
                current != null && narrative == Narrative.MINDMAP ->
                    solveCollisionDrag(LocalCollisionSolver.toBoxes(nodes), id, current)
                current != null &&
                    narrative == Narrative.TIMELINE &&
                    direction != null &&
                    target?.parent != null ->
                    TimelineLayout.previewFreeChildDrag(
                        nodes = nodes,
                        nodeId = id,
                        targetOrigin = current,
                        tracks = tracks,
                        direction = direction,
                        hiddenNodes = hiddenNodes,
                        today = today,
                    )
                else -> emptyMap()
            }
    }

    fun updateResizeCollision(
        nodes: List<NodeInfo>,
        narrative: Narrative,
        id: String,
        size: NodeGeometry,
        tracks: List<TrackInfo> = emptyList(),
        direction: TimelineDirection? = null,
        hiddenNodes: List<NodeInfo> = emptyList(),
        today: java.time.LocalDate = java.time.LocalDate.now(),
    ) {
        val target = nodes.find { it.id == id }
        collisionPreview =
            when {
                narrative == Narrative.MINDMAP ->
                    solveCollisionResize(LocalCollisionSolver.toBoxes(nodes), id, size)
                narrative == Narrative.TIMELINE && direction != null && target != null ->
                    resolveTimelineResizePreview(
                        nodes,
                        target,
                        size,
                        tracks,
                        direction,
                        hiddenNodes,
                        today,
                    )
                else -> emptyMap()
            }
    }
}

internal fun timelineCollisionBoxes(
    nodes: List<NodeInfo>,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    resizing: Pair<String, NodeGeometry>?,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): List<CollisionBox> {
    val projected =
        TimelineLayout.timelinePoints(
            nodes = nodes,
            resizing = resizing,
            tracks = tracks,
            direction = direction,
            hiddenNodes = hiddenNodes,
            today = today,
        )
    return nodes.map { node ->
        CollisionBox(
            node.id,
            projected.getValue(node.id),
            if (resizing?.first == node.id) resizing.second else node.displayGeometry,
            node.pinned || node.parent == null,
        )
    }
}

internal fun solveCollisionDrag(
    boxes: List<CollisionBox>,
    id: String,
    current: LayoutPoint,
): Map<String, LayoutPoint> =
    when (val outcome = LocalCollisionSolver.solveDrag(boxes, id, current)) {
        is CollisionOutcome.Settled -> outcome.moved.associate { it.id to it.point }
        is CollisionOutcome.Rejected -> emptyMap()
    }

internal fun solveCollisionResize(
    boxes: List<CollisionBox>,
    id: String,
    size: NodeGeometry,
): Map<String, LayoutPoint> =
    when (val outcome = LocalCollisionSolver.solveResize(boxes, id, size)) {
        is CollisionOutcome.Settled -> outcome.moved.associate { it.id to it.point }
        is CollisionOutcome.Rejected -> emptyMap()
    }

internal fun resolveTimelineResizePreview(
    nodes: List<NodeInfo>,
    target: NodeInfo,
    size: NodeGeometry,
    tracks: List<TrackInfo>,
    direction: TimelineDirection,
    hiddenNodes: List<NodeInfo>,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): Map<String, LayoutPoint> =
    if (target.parent != null) {
        solveCollisionResize(
            timelineCollisionBoxes(nodes, tracks, direction, hiddenNodes, null, today),
            target.id,
            size,
        )
    } else {
        val boxes =
            timelineCollisionBoxes(nodes, tracks, direction, hiddenNodes, target.id to size, today)
        when (val outcome = LocalCollisionSolver.solveFixedObstacle(boxes, target.id)) {
            is CollisionOutcome.Settled -> outcome.moved.associate { it.id to it.point }
            is CollisionOutcome.Rejected -> emptyMap()
        }
    }

private val Offset.finite: Boolean
    get() = x.isFinite() && y.isFinite()

internal fun BoardViewport.resetAndFocus(point: LayoutPoint) {
    cancelSmoothFocus()
    zoom = 1f
    focus(point)
}

internal fun BoardViewport.adjustZoom(factor: Float): Boolean {
    if (size == IntSize.Zero) return false
    return transform(Offset(size.width / 2f, size.height / 2f), Offset.Zero, factor)
}

internal fun BoardViewport.applyTimelineFocus(
    scene: Scene,
    points: Map<String, LayoutPoint>,
    targetId: String?,
    explicit: Boolean,
    entryConsumed: Boolean,
    scope: CoroutineScope,
) {
    val node =
        targetId
            ?.takeUnless { it in scene.unsupportedCoordinates }
            ?.let { id -> scene.nodes.find { it.id == id } }
    val point = node?.let { points[it.id] }
    if (node != null && point != null) {
        val center = ShapeGeometry(point, node.dimensions).center
        if (explicit) animateFocusTo(center, scope) else if (!entryConsumed) focus(center)
    }
}

internal fun boardViewportSaver(density: Float) =
    listSaver<BoardViewport, Float>(
        save = { it.saved() },
        restore = { BoardViewport(density, it) },
    )

internal class BoardViewportStore(savedEntries: Map<String, List<Float>> = emptyMap()) {
    private val saved = LinkedHashMap(savedEntries)
    private val viewports = LinkedHashMap<String, BoardViewport>()

    fun getOrCreate(workspaceId: String, canvasId: String, density: Float): BoardViewport {
        val key = "$workspaceId|$canvasId"
        val current = viewports[key]
        if (current != null && current.density == density) return current
        val data = current?.takeIf { it.isInitialized }?.saved() ?: saved[key]
        val viewport = BoardViewport(density, data)
        viewports[key] = viewport
        return viewport
    }

    fun exportSaved(): Map<String, List<Float>> {
        viewports.forEach { (key, viewport) ->
            if (viewport.isInitialized) saved[key] = viewport.saved()
        }
        return saved.toMap()
    }
}

internal fun boardViewportStoreSaver() =
    mapSaver<BoardViewportStore>(
        save = { store -> store.exportSaved() },
        restore = { restored ->
            val map =
                restored.entries
                    .mapNotNull { (key, value) ->
                        @Suppress("UNCHECKED_CAST") (value as? List<Float>)?.let { key to it }
                    }
                    .toMap()
            BoardViewportStore(map)
        },
    )

internal val LocalViewportStore =
    staticCompositionLocalOf<BoardViewportStore> { error("BoardViewportStore missing") }
