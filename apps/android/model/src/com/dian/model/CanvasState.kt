package com.dian.model

import kotlinx.coroutines.flow.update

enum class CanvasTool(val label: String, val glyph: String) {
    NEW("新建点", "+"),
    CHILD("添加子节点", "⊕"),
    LINK("连线", "↗"),
    DELETE("删除", "⌫"),
    RESIZE("调整大小", "↔"),
    BROWSE("浏览移动", "◎"),
    COLLAPSE("折叠展开", "⊟"),
    REFERENCE("引用已有", "⤴"),
    SUBCANVAS("子画布", "▣"),
    ARRANGE("自动整理", "✦"),
}

data class CanvasTools(
    val mindmap: List<CanvasTool> = DEFAULT_TOOLS,
    val timeline: List<CanvasTool> = DEFAULT_TOOLS.filter(::allowedOnTimeline),
    val multitrackTimeline: List<CanvasTool> = DEFAULT_TOOLS.filter {
        allowedOnTimeline(it, multitrack = true)
    },
) {
    fun list(narrative: Narrative, multitrack: Boolean = false): List<CanvasTool> =
        when {
            narrative == Narrative.MINDMAP -> mindmap
            multitrack -> multitrackTimeline
            else -> timeline
        }

    fun replace(
        narrative: Narrative,
        tools: List<CanvasTool>,
        multitrack: Boolean = false,
    ): CanvasTools {
        require(tools.distinct().size == tools.size)
        require(narrative != Narrative.TIMELINE || tools.all { allowedOnTimeline(it, multitrack) })
        return when {
            narrative == Narrative.MINDMAP -> copy(mindmap = tools.toList())
            multitrack -> copy(multitrackTimeline = tools.toList())
            else -> copy(timeline = tools.toList())
        }
    }

    companion object {
        val DEFAULT_TOOLS =
            listOf(
                CanvasTool.NEW,
                CanvasTool.LINK,
                CanvasTool.CHILD,
                CanvasTool.DELETE,
                CanvasTool.RESIZE,
            )

        fun allowedOnTimeline(tool: CanvasTool): Boolean =
            tool != CanvasTool.CHILD && tool != CanvasTool.ARRANGE

        fun allowedOnTimeline(tool: CanvasTool, multitrack: Boolean): Boolean =
            tool != CanvasTool.ARRANGE && (multitrack || tool != CanvasTool.CHILD)

        fun decode(
            mindmap: String?,
            timeline: String?,
            multitrackTimeline: String? = null,
        ): CanvasTools {
            fun parse(value: String?, defaults: List<CanvasTool>): List<CanvasTool> =
                value?.split(',')?.filter(String::isNotEmpty)?.map(CanvasTool::valueOf) ?: defaults
            return CanvasTools()
                .replace(Narrative.MINDMAP, parse(mindmap, DEFAULT_TOOLS))
                .replace(
                    Narrative.TIMELINE,
                    parse(timeline, DEFAULT_TOOLS.filter(::allowedOnTimeline)),
                )
                .replace(
                    Narrative.TIMELINE,
                    parse(
                        multitrackTimeline,
                        DEFAULT_TOOLS.filter { allowedOnTimeline(it, multitrack = true) },
                    ),
                    multitrack = true,
                )
        }
    }
}

data class CanvasHistory(
    val undo: Int = 0,
    val redo: Int = 0,
    val truncated: Boolean = false,
    val invalidated: Boolean = false,
)

data class CardInlineSpan(
    val text: String,
    val bold: Boolean = false,
    val code: Boolean = false,
    val italic: Boolean = false,
    val underline: Boolean = false,
    val strikethrough: Boolean = false,
)

sealed interface CardPreviewBlock {
    data class Heading(val level: Int, val spans: List<CardInlineSpan>) : CardPreviewBlock

    data class Paragraph(val spans: List<CardInlineSpan>) : CardPreviewBlock

    data class Quote(val spans: List<CardInlineSpan>) : CardPreviewBlock

    data class Todo(val checked: Boolean, val spans: List<CardInlineSpan>) : CardPreviewBlock

    data class ListItem(val spans: List<CardInlineSpan>) : CardPreviewBlock
}

data class CardMediaSummary(
    val imageCount: Int = 0,
    val audioCount: Int = 0,
    val videoCount: Int = 0,
    val thumbnails: List<String> = emptyList(),
    val audioLabels: List<String> = emptyList(),
    val audioTargets: List<String> = emptyList(),
    val videoLabels: List<String> = emptyList(),
    val videoTargets: List<String> = emptyList(),
    val videoStartMs: Long? = null,
)

enum class PaperExcerptKind {
    TEXT,
    IMAGE,
}

data class BodyPreview(
    val status: String,
    val text: String? = null,
    val truncated: Boolean = false,
    val blocks: List<CardPreviewBlock> = emptyList(),
    val media: CardMediaSummary = CardMediaSummary(),
    val cardTruncated: Boolean = false,
    val link: NoteLink? = null,
    val paperExcerpt: PaperExcerptKind? = null,
)

fun WorkspaceController.selectNode(id: String?) {
    mutable.update { it.copy(selectedNode = id) }
}

fun WorkspaceController.canvasDoubleTapNode(id: String, inView: (NodeInfo) -> Boolean = { true }) {
    if (mutable.value.viewing) return
    val screen = mutable.value
    val blocked =
        screen.busy ||
            screen.dirty ||
            screen.reconciliationBlocked ||
            screen.recycleOverlay ||
            screen.review != null ||
            screen.interaction.boxSelection != null
    val node = if (blocked) null else screen.scene?.nodes?.find { it.id == id }
    if (node != null) {
        val hasChildren = screen.scene?.nodes?.any { it.parent == id } == true
        if (!node.collapsed && !hasChildren) {
            mutable.update { it.copy(notice = "该模块暂无子节点可折叠") }
        } else {
            mutable.update {
                it.copy(
                    selectedNode = null,
                    interaction = it.interaction.copy(candidates = emptyList(), edge = null),
                )
            }
            toggleBranch(node, inView)
        }
    }
}

fun WorkspaceController.activateTool(tool: CanvasTool?) {
    if (mutable.value.viewing && tool != null) return
    cancelCanvasAction()
    mutable.update { it.copy(activeTool = if (it.activeTool == tool) null else tool) }
}

fun WorkspaceController.canvasHistory(redo: Boolean) = work {
    val current = mutable.value
    if (current.reconciliationBlocked) {
        throw WorkspaceFailure(FailureKind.INPUT, "检测到外部图谱变更，请先刷新画布")
    }
    if (current.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    val previousCanvas = current.scene?.canvas
    val reply =
        request(WorkspaceCommand.History(redo)) as? WorkspaceReply.HistoryResult
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "历史操作未返回结果")
    if (committed(reply.result)) {
        mutable.update {
            it.copy(
                editor = null,
                draft = null,
                occurrence = null,
                selectedNode = null,
                activeTool = null,
                interaction =
                    CanvasInteraction(
                        epoch = it.interaction.epoch + 1,
                        style = it.interaction.style,
                    ),
            )
        }
        val targetCanvas = reply.canvas
        if (targetCanvas == null) {
            load(null)
        } else {
            load(targetCanvas)
            if (
                mutable.value.scene?.canvases?.any { it.id == targetCanvas } == true &&
                    mutable.value.scene?.canvas != targetCanvas
            ) {
                load(targetCanvas)
            }
        }
        if (targetCanvas != null && targetCanvas != previousCanvas) {
            mutable.update {
                it.copy(notice = "已${if (redo) "重做" else "撤销"}并切换到目标画布")
            }
        }
    }
}

fun WorkspaceController.arrangeCanvas() = layout.arrange()

fun WorkspaceController.upgradeGeometry() = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val sizes =
        scene.legacyOccurrences.associateWith { NodeGeometry(NodeShape.CIRCLE, 160.0, 160.0) }
    if (committed(request(WorkspaceCommand.UpgradeGeometry(sizes)))) load(scene.canvas)
}

fun WorkspaceController.resizeNode(id: String, geometry: NodeGeometry) = work {
    val scene = mutable.value.scene ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val target = scene.nodes.find { it.id == id }
    if (target != null && target.geometry != geometry) {
        val narrative = scene.canvases.find { it.id == scene.canvas }?.narrative
        val edits = resolveResizeEdits(scene, id, geometry, narrative)
        if (edits != null && committed(request(WorkspaceCommand.Graph(false, edits)))) {
            load(scene.canvas)
        }
    }
}

internal fun WorkspaceController.resolveResizeEdits(
    scene: Scene,
    id: String,
    geometry: NodeGeometry,
    narrative: Narrative?,
): List<GraphAction>? {
    val direction = scene.canvases.find { it.id == scene.canvas }?.direction
    return when {
        narrative == Narrative.MINDMAP -> resolveMindmapResizeEdits(scene, id, geometry)
        narrative == Narrative.TIMELINE && direction != null ->
            resolveTimelineResizeEdits(scene, id, geometry, direction, todayProvider())
        else -> listOf(GraphAction.Resize(id, geometry))
    }
}

fun WorkspaceController.colorNode(module: String, color: String) = work {
    if (mutable.value.dirty) throw WorkspaceFailure(FailureKind.INPUT, "请先保存或处理草稿")
    if (committed(request(WorkspaceCommand.SetColor(module, color))))
        load(mutable.value.scene?.canvas)
}

fun WorkspaceController.loadPreviews(modules: List<String>) = work {
    val reply =
        request(WorkspaceCommand.Previews(modules)) as? WorkspaceReply.Previews
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回预览")
    mutable.update {
        it.copy(
            scene = it.scene?.let { scene -> scene.copy(previews = scene.previews + reply.items) }
        )
    }
}
