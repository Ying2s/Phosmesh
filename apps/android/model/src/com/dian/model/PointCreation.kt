package com.dian.model

import java.time.LocalDate
import kotlinx.coroutines.flow.update

sealed interface PointAction {
    data class Prepare(
        val canvas: String,
        val parent: String?,
        val center: LayoutPoint,
        val style: CreationStyle,
    ) : PointAction

    data class Place(val prepared: String, val layout: List<LayoutNode> = emptyList()) : PointAction

    data class Link(val from: String, val to: String, val preset: RelationPreset? = null) :
        PointAction

    data class Disconnect(val hit: CanvasHit) : PointAction
}

data class PreparedPoint(
    val token: String,
    val module: String,
    val occurrence: String,
    val color: String,
    val track: String? = null,
)

data class TimelineCreationChoice(
    val event: EventFields?,
    val track: String? = null,
    val newTrack: TrackSpec? = null,
    val schedule: ScheduleStatus? = null,
)

data class PendingPoint(val key: String, val center: LayoutPoint, val parent: String?)

internal data class PointIntent(
    val pending: PendingPoint,
    val workspace: String,
    val canvas: String,
    val style: CreationStyle,
)

internal data class PointAttempt(
    val intent: PointIntent,
    val prepared: PreparedPoint,
    val documentOperation: String = newIdentity(),
    val graphOperation: String = newIdentity(),
)

/** All queued taps keep their canvas binding; only the active request can enter transactions. */
internal class CanvasCreation(private val owner: WorkspaceController) {
    private val queue = ArrayDeque<PointIntent>()
    private var running = false
    private var failed: PointAttempt? = null
    private var active: PointAttempt? = null
    val accepting: Boolean
        get() = running && failed == null

    fun enqueue(point: LayoutPoint, parent: String?, styleOverride: CreationStyle? = null) {
        val screen = owner.mutable.value
        val scene = screen.scene ?: return
        val canvas = scene.canvas
        val blocked = screen.dirty || failed != null || queue.size >= MAX_PENDING
        if (canvas == null || blocked || screen.viewing) {
            owner.mutable.update { it.copy(notice = "请先处理草稿、失败创建或等待队列完成") }
            return
        }
        queue.addLast(
            PointIntent(
                PendingPoint(newIdentity(), point, parent),
                scene.workspace,
                canvas,
                (styleOverride ?: screen.interaction.style).forParent(parent),
            )
        )
        publish()
        if (!running) runQueue()
    }

    fun cancelQueued() {
        val count = queue.size
        queue.clear()
        publish()
        if (count > 0) owner.mutable.update { it.copy(notice = "已取消 $count 个尚未执行的创建") }
    }

    fun abandon() {
        failed = null
        owner.mutable.update {
            it.copy(creationFailure = null, notice = "已保留创建文件，可在画布「引用已有」或检索页重新引用")
        }
    }

    fun retry() {
        val attempt = failed ?: return
        if (!matches(attempt.intent) || running || owner.mutable.value.viewing) {
            owner.mutable.update { it.copy(notice = "请回到原画布重试，或保留文件并取消") }
            return
        }
        running = true
        val epoch = owner.mutable.value.interaction.epoch
        owner.work {
            try {
                if (failed != attempt || owner.mutable.value.interaction.epoch != epoch) return@work
                if (!recoverPending()) return@work
                finish(attempt)
                failed = null
                owner.mutable.update { it.copy(creationFailure = null) }
            } finally {
                running = false
            }
        }
    }

    private fun runQueue() {
        running = true
        owner.work {
            try {
                var activeQueue = true
                while (activeQueue && queue.isNotEmpty()) {
                    val intent = queue.removeFirst()
                    val settledCenter = resolveCreateCenter(intent)
                    if (settledCenter == null || !matches(intent)) {
                        queue.clear()
                        publish()
                        activeQueue = false
                    } else {
                        val settledIntent =
                            intent.copy(pending = intent.pending.copy(center = settledCenter))
                        owner.mutable.update { it.copy(creatingPoint = settledIntent.pending) }
                        publish()
                        val prepareCenter =
                            preparePointCenter(
                                owner.mutable.value.scene,
                                settledIntent,
                                settledCenter,
                                owner.todayProvider(),
                            )
                        val reply =
                            owner.request(
                                WorkspaceCommand.Points(
                                    PointAction.Prepare(
                                        settledIntent.canvas,
                                        settledIntent.pending.parent,
                                        prepareCenter,
                                        settledIntent.style,
                                    )
                                )
                            )
                        val prepared =
                            (reply as? WorkspaceReply.PointPrepared)?.point
                                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "创建未返回有效的节点标识")
                        val attempt = PointAttempt(settledIntent, prepared)
                        active = attempt
                        owner.mutable.update { it.copy(creatingPoint = settledIntent.pending) }
                        finish(attempt)
                        active = null
                        owner.mutable.update { it.copy(creatingPoint = null) }
                    }
                }
            } finally {
                running = false
                val attempt = active
                failed = attempt
                active = null
                cancelQueued()
                owner.mutable.update {
                    it.copy(creatingPoint = null, creationFailure = attempt?.prepared?.module)
                }
            }
        }
    }

    private suspend fun finish(attempt: PointAttempt) {
        val point = attempt.prepared
        val document =
            owner.repository.execute(
                attempt.documentOperation,
                owner.mutable.value.scene?.token,
                WorkspaceCommand.CreateModule(point.module, "", point.color, ""),
            )
        if (!owner.committed(document))
            throw WorkspaceFailure(FailureKind.PENDING, "模块创建待恢复；未执行的创建已取消")
        owner.load(attempt.intent.canvas, rebind = true)
        val companionLayout = computeCompanionLayout(attempt.intent)
        val graph =
            owner.repository.execute(
                attempt.graphOperation,
                owner.mutable.value.scene?.token,
                WorkspaceCommand.Points(PointAction.Place(point.token, companionLayout)),
            )
        if (!owner.committed(graph)) throw WorkspaceFailure(FailureKind.PENDING, "文件已保存，画布关联待恢复")
        owner.load(attempt.intent.canvas)
        owner.mutable.update { it.copy(selectedNode = point.occurrence) }
    }

    private fun resolveCreateCenter(intent: PointIntent): LayoutPoint? {
        val scene = owner.mutable.value.scene
        val narrative = scene?.canvases?.find { it.id == intent.canvas }?.narrative
        val freeChild = narrative == Narrative.TIMELINE && intent.pending.parent != null
        return if (scene != null && (narrative == Narrative.MINDMAP || freeChild)) {
            val geom = intent.style.geometry
            val origin =
                LayoutPoint(
                    intent.pending.center.x - geom.width / 2.0,
                    intent.pending.center.y - geom.height / 2.0,
                )
            val boxes =
                if (freeChild) timelineProjectedBoxes(scene, owner.todayProvider())
                else LocalCollisionSolver.toBoxes(scene.nodes)
            when (val outcome = LocalCollisionSolver.solveInsert(boxes, origin, geom)) {
                is InsertOutcome.Settled ->
                    LayoutPoint(
                        outcome.origin.x + geom.width / 2.0,
                        outcome.origin.y + geom.height / 2.0,
                    )
                is InsertOutcome.Rejected -> {
                    owner.mutable.update { it.copy(notice = outcome.reason) }
                    null
                }
            }
        } else {
            intent.pending.center
        }
    }

    private fun computeCompanionLayout(intent: PointIntent): List<LayoutNode> {
        val scene = owner.mutable.value.scene
        val narrative = scene?.canvases?.find { it.id == intent.canvas }?.narrative
        val freeChild = narrative == Narrative.TIMELINE && intent.pending.parent != null
        return if (scene != null && (narrative == Narrative.MINDMAP || freeChild)) {
            settleCompanionLayout(scene, intent, freeChild, owner.todayProvider())
        } else {
            emptyList()
        }
    }

    private suspend fun recoverPending(): Boolean =
        when (val reply = owner.request(WorkspaceCommand.Recover)) {
            WorkspaceReply.NoPending -> true
            else -> owner.committed(reply)
        }

    private fun matches(intent: PointIntent): Boolean =
        owner.mutable.value.scene?.let {
            it.workspace == intent.workspace && it.canvas == intent.canvas
        } == true

    private fun publish() {
        owner.mutable.update { it.copy(pendingPoints = queue.map { item -> item.pending }) }
    }

    private companion object {
        const val MAX_PENDING = 64
    }
}

internal fun preparePointCenter(
    scene: Scene?,
    intent: PointIntent,
    worldCenter: LayoutPoint,
    today: LocalDate = LocalDate.now(),
): LayoutPoint {
    val parentId = intent.pending.parent
    val narrative = scene?.canvases?.find { it.id == intent.canvas }?.narrative
    if (scene == null || parentId == null || narrative != Narrative.TIMELINE) return worldCenter
    val root =
        TimelineLayout.clusterRootId(parentId, scene.nodes, scene.hiddenNodes)
            ?: throw WorkspaceFailure(FailureKind.INPUT, "无法定位自由子事件的日期节点")
    val projection = timelineCreationProjection(scene, today)
    val size = intent.style.geometry
    val origin = LayoutPoint(worldCenter.x - size.width / 2.0, worldCenter.y - size.height / 2.0)
    val relative =
        projection.relativePoint(root, origin)
            ?: throw WorkspaceFailure(FailureKind.INPUT, "无法定位自由子事件的日期节点")
    return LayoutPoint(relative.x + size.width / 2.0, relative.y + size.height / 2.0)
}

private fun timelineCreationProjection(scene: Scene, today: LocalDate): TimelineCanvasProjection {
    val direction =
        scene.canvases.find { it.id == scene.canvas }?.direction
            ?: throw WorkspaceFailure(FailureKind.INPUT, "多轨时间线需要版本 3 图谱，请先升级")
    return TimelineTrackAxis.project(
        scene.nodes,
        scene.tracks,
        direction,
        scene.hiddenNodes,
        today = today,
    )
}

internal fun timelineProjectedBoxes(
    scene: Scene,
    today: LocalDate = LocalDate.now(),
): List<CollisionBox> {
    val projection = timelineCreationProjection(scene, today)
    return buildFreeChildCollisionBoxes(scene.nodes, projection.points)
}

internal fun settleCompanionLayout(
    scene: Scene,
    intent: PointIntent,
    freeChild: Boolean,
    today: LocalDate = LocalDate.now(),
): List<LayoutNode> {
    val geom = intent.style.geometry
    val origin =
        LayoutPoint(
            intent.pending.center.x - geom.width / 2.0,
            intent.pending.center.y - geom.height / 2.0,
        )
    val projection = if (freeChild) timelineCreationProjection(scene, today) else null
    val boxes =
        if (projection != null) {
            buildFreeChildCollisionBoxes(scene.nodes, projection.points)
        } else {
            LocalCollisionSolver.toBoxes(scene.nodes)
        }
    return when (val outcome = LocalCollisionSolver.solveAnchoredInsert(boxes, origin, geom)) {
        is CollisionOutcome.Rejected -> throw WorkspaceFailure(FailureKind.INPUT, outcome.reason)
        is CollisionOutcome.Settled ->
            if (projection == null) outcome.moved
            else
                TimelineLayout.worldToRelativeLayout(
                    scene.nodes,
                    scene.hiddenNodes,
                    projection,
                    outcome.moved,
                ) ?: throw WorkspaceFailure(FailureKind.INPUT, "子节点相对位置超出允许范围")
    }
}

fun WorkspaceController.retryPointCreation() = creation.retry()

fun WorkspaceController.keepUnreferencedPoint() = creation.abandon()

internal fun CreationStyle.forParent(parent: String?): CreationStyle =
    if (parent == null) this else copy(track = null, newTrack = null, event = null)
