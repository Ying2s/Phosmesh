package com.dian.model

import java.time.LocalDate
import kotlinx.coroutines.flow.update

enum class HitKind {
    NODE,
    RELATION,
    FREE,
    PARENT,
    TIME,
}

data class CanvasHit(
    val kind: HitKind,
    val from: String,
    val to: String,
    val relation: String? = null,
)

data class CreationStyle(
    val color: String = "#8BB8A8",
    val geometry: NodeGeometry = NodeGeometry(NodeShape.CIRCLE, STANDARD_SIZE, STANDARD_SIZE),
    val event: EventFields? = null,
    val track: String? = null,
    val newTrack: TrackSpec? = null,
    val schedule: ScheduleStatus? = null,
)

data class CanvasInteraction(
    val epoch: Long = 0,
    val branch: BranchPreview? = null,
    val branchBlocked: Boolean = false,
    val linkStart: String? = null,
    val relationPreset: RelationPreset? = null,
    val edge: CanvasHit? = null,
    val candidates: List<CanvasHit> = emptyList(),
    val deleting: String? = null,
    val boxSelection: Set<String>? = null,
    val placement: GroupPlacement? = null,
    val datePoint: LayoutPoint? = null,
    val extra: CanvasTool? = null,
    val feedback: String? = null,
    val style: CreationStyle = CreationStyle(),
    val dateTrack: String? = null,
    val dateNewTrack: Boolean = false,
    val dateTrackPosition: Double? = null,
    val lines: LineTools = LineTools(),
)

fun WorkspaceController.cancelCanvasAction() {
    creation.cancelQueued()
    mutable.update {
        it.copy(
            interaction =
                CanvasInteraction(epoch = it.interaction.epoch + 1, style = it.interaction.style),
            recycleAction =
                if (
                    it.interaction.boxSelection != null &&
                        it.recycleAction?.impact?.batch == true &&
                        !it.recyclePending
                )
                    null
                else it.recycleAction,
        )
    }
}

fun WorkspaceController.creationStyle(style: CreationStyle) {
    mutable.update { it.copy(interaction = it.interaction.copy(style = style)) }
}

fun WorkspaceController.canvasTap(hits: List<CanvasHit>, point: LayoutPoint) {
    val screen = mutable.value
    when {
        screen.reconciliationBlocked -> mutable.update { it.copy(notice = "检测到外部图谱变化，请先刷新同步画布") }
        screen.recycleOverlay || screen.review != null -> Unit
        screen.busy && !creation.accepting -> Unit
        screen.interaction.boxSelection != null -> handleSelectionTap(hits, screen, point)
        hits.isEmpty() && screen.interaction.branch != null -> cancelCanvasAction()
        hits.size > 1 ->
            mutable.update { it.copy(interaction = it.interaction.copy(candidates = hits)) }
        hits.size == 1 -> chooseCanvasHit(hits.single())
        screen.activeTool == CanvasTool.NEW -> newToolTap(point, screen)
        else ->
            mutable.update {
                it.copy(selectedNode = null, interaction = it.interaction.copy(edge = null))
            }
    }
}

fun WorkspaceController.chooseCanvasHit(hit: CanvasHit) {
    val screen = mutable.value
    val canQueueChild = creation.accepting && screen.activeTool == CanvasTool.CHILD
    when {
        screen.reconciliationBlocked -> mutable.update { it.copy(notice = "检测到外部图谱变化，请先刷新同步画布") }
        screen.busy && !canQueueChild -> Unit
        screen.interaction.boxSelection != null && hit.kind == HitKind.NODE -> toggleBoxNode(hit)
        screen.interaction.boxSelection != null && screen.activeTool != CanvasTool.DELETE -> Unit
        screen.interaction.lines.choice != null -> chooseLineCandidate(hit)
        hit.kind != HitKind.NODE -> {
            mutable.update {
                it.copy(
                    selectedNode = null,
                    interaction = it.interaction.copy(candidates = emptyList(), edge = hit),
                )
            }
            if (screen.activeTool == CanvasTool.DELETE) {
                deleteCanvasLine(hit)
            }
        }
        else -> {
            val id = hit.from
            mutable.update {
                it.copy(
                    selectedNode = id,
                    interaction = it.interaction.copy(candidates = emptyList(), edge = null),
                )
            }
            nodeTool(id, screen)
        }
    }
}

private fun WorkspaceController.nodeTool(id: String, screen: WorkspaceScreen) {
    when (screen.activeTool) {
        CanvasTool.CHILD -> handleChildTool(id, screen)
        CanvasTool.LINK -> if (screen.interaction.lines.mode == LineMode.CONNECT) linkTap(id)
        CanvasTool.DELETE -> handleDeleteTool(id, screen)
        CanvasTool.REFERENCE ->
            mutable.update {
                it.copy(interaction = it.interaction.copy(extra = CanvasTool.REFERENCE))
            }
        CanvasTool.SUBCANVAS -> handleSubcanvasTool(id, screen)
        CanvasTool.COLLAPSE -> screen.scene?.nodes?.find { it.id == id }?.let { toggleBranch(it) }
        else -> Unit
    }
}

private fun WorkspaceController.linkTap(id: String) {
    val baseline = mutable.value
    val start = baseline.interaction.linkStart
    mutable.update {
        it.copy(
            interaction =
                it.interaction.copy(linkStart = if (start == null) id else null, feedback = null)
        )
    }
    if (start == null || start == id) return
    work {
        val scene = baseline.scene ?: return@work
        val current = mutable.value
        val stale =
            current.scene?.token != scene.token ||
                current.interaction.epoch != baseline.interaction.epoch
        if (stale || current.dirty || current.reconciliationBlocked) return@work
        val reply =
            request(
                WorkspaceCommand.Points(
                    PointAction.Link(start, id, baseline.interaction.relationPreset)
                ),
                scene.token,
            )
        val linked =
            reply as? WorkspaceReply.Linked
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "连线没有返回受检结果")
        if (linked.result == null || committed(linked.result)) {
            if (linked.result != null) load(mutable.value.scene?.canvas)
            mutable.update {
                it.copy(
                    interaction =
                        it.interaction.copy(
                            edge = CanvasHit(HitKind.RELATION, start, id, linked.edge),
                            feedback = if (linked.result == null) "已有同向连线，已选中" else "连线已保存",
                        )
                )
            }
        }
    }
}

fun WorkspaceController.disconnect(hit: CanvasHit) = work {
    if (committed(request(WorkspaceCommand.Points(PointAction.Disconnect(hit))))) {
        load(mutable.value.scene?.canvas)
        mutable.update {
            it.copy(interaction = it.interaction.copy(edge = null), notice = "连线已断开，节点保留")
        }
    }
}

fun WorkspaceController.confirmCreationDate(event: EventFields) {
    confirmCreationEvent(TimelineCreationChoice(event = event))
}

fun WorkspaceController.confirmCreationEvent(choice: TimelineCreationChoice) {
    val point = mutable.value.interaction.datePoint ?: return
    val nextTrackId = choice.newTrack?.id ?: choice.track
    val firstStyle =
        mutable.value.interaction.style.copy(
            event = choice.event,
            track = if (choice.newTrack != null) null else choice.track,
            newTrack = choice.newTrack,
            schedule = choice.schedule,
        )
    mutable.update {
        it.copy(
            interaction =
                it.interaction.copy(
                    datePoint = null,
                    dateTrack = null,
                    dateNewTrack = false,
                    dateTrackPosition = null,
                    style = firstStyle.copy(track = nextTrackId, newTrack = null),
                )
        )
    }
    creation.enqueue(point, null, firstStyle)
}

/** Only finds an initial vacant slot; the P6 collision solver remains separate. */
internal fun childCenter(
    screen: WorkspaceScreen,
    id: String,
    today: LocalDate = LocalDate.now(),
): LayoutPoint? {
    val scene = requireNotNull(screen.scene)
    val projected = TimelineLayout.projectedBoardPoints(scene, today)
    val parent = scene.nodes.single { it.id == id }
    val origin = projected[id] ?: parent.point
    val pending = screen.pendingPoints + listOfNotNull(screen.creatingPoint)
    val candidates =
        childCenterCandidates(origin, parent.displayGeometry, CHILD_GAP, CHILD_STEP, CHILD_SLOTS)
    return candidates.firstOrNull { point ->
        val clearPending = pending.none {
            kotlin.math.hypot(it.center.x - point.x, it.center.y - point.y) < CHILD_STEP
        }
        val clearNodes =
            scene.nodes.none { node ->
                val shape = ShapeGeometry(projected[node.id] ?: node.point, node.displayGeometry)
                shape.contains(point, CHILD_CLEARANCE)
            }
        clearPending && clearNodes
    }
}

val NodeInfo.displayGeometry: NodeGeometry
    get() = geometry ?: NodeGeometry(NodeShape.ROUNDED_RECTANGLE, 140.0, 76.0)

private const val CHILD_SLOTS = 64
private const val CHILD_GAP = 40.0
private const val CHILD_STEP = 200.0
private const val CHILD_CLEARANCE = 120.0

private const val STANDARD_SIZE = 160.0
