package com.dian.model

data class RelationEnd(val occurrence: String, val module: String, val canvas: String)

data class WorkspaceLink(
    val id: String,
    val from: RelationEnd,
    val to: RelationEnd,
    val relation: String? = null,
    val name: String? = null,
)

enum class LinkDirection(val label: String) {
    BOTH("全部方向"),
    OUT("发出"),
    IN("收到"),
}

data class RelationNeighbor(
    val link: WorkspaceLink,
    val other: RelationEnd,
    val outgoing: Boolean,
    val here: Boolean,
    val title: String,
    val source: String,
    val canLocate: Boolean,
)

data class RelationCursor(
    val center: RelationEnd,
    val hereOnly: Boolean = false,
    val direction: LinkDirection = LinkDirection.BOTH,
)

class RelationExplorer(private val scene: Scene) {
    private val canvases = scene.canvases.associateBy { it.id }
    private val visible = scene.nodes.mapTo(hashSetOf()) { it.id }
    private val links =
        buildMap<String, MutableList<WorkspaceLink>> {
            for (edge in scene.workspaceLinks) {
                getOrPut(edge.from.module) { mutableListOf() }.add(edge)
                if (edge.from.module != edge.to.module)
                    getOrPut(edge.to.module) { mutableListOf() }.add(edge)
            }
        }

    fun title(end: RelationEnd): String =
        scene.modules[end.module]?.title?.ifBlank { "未命名点" } ?: "缺失模块"

    fun canvasTitle(end: RelationEnd): String = canvases[end.canvas]?.title ?: "画布不可用"

    fun neighbors(cursor: RelationCursor): List<RelationNeighbor> {
        val center = cursor.center
        return links[center.module]
            .orEmpty()
            .mapNotNull { edge ->
                val here = center == edge.from || center == edge.to
                val outgoing = if (here) edge.from == center else edge.from.module == center.module
                val other = if (outgoing) edge.to else edge.from
                val direction = if (outgoing) LinkDirection.OUT else LinkDirection.IN
                val matches =
                    cursor.direction == LinkDirection.BOTH || direction == cursor.direction
                if (!matches || cursor.hereOnly && !here) null
                else
                    RelationNeighbor(
                        edge,
                        other,
                        outgoing,
                        here,
                        title(other),
                        source(other, here),
                        canLocate(other),
                    )
            }
            .sortedWith(compareBy({ !it.here }, RelationNeighbor::title, { it.link.id }))
    }

    private fun source(other: RelationEnd, here: Boolean): String {
        val location =
            when {
                other.canvas != scene.canvas -> "其他画布"
                other.occurrence !in visible -> "折叠分支"
                !here -> "同画布其他位置"
                else -> "当前画布"
            }
        return "$location · ${canvasTitle(other)}"
    }

    private fun canLocate(end: RelationEnd) =
        end.module in scene.modules &&
            end.canvas in canvases &&
            end.occurrence !in scene.unsupportedCoordinates
}

private fun WorkspaceScreen.canOpenNeighbor(token: String, neighbor: RelationNeighbor): Boolean {
    val current = scene ?: return false
    val valid =
        current.token == token && neighbor.link in current.workspaceLinks && neighbor.canLocate
    val available = !reconciliationBlocked && !recycleOverlay && review == null
    val endpoint = neighbor.other == neighbor.link.from || neighbor.other == neighbor.link.to
    return valid && available && endpoint && editor == null && !dirty
}

fun WorkspaceController.locateNeighbor(token: String, neighbor: RelationNeighbor) {
    if (mutable.value.busy || !mutable.value.canOpenNeighbor(token, neighbor)) return
    work {
        val screen = mutable.value
        if (!screen.canOpenNeighbor(token, neighbor)) return@work
        val target = neighbor.other
        val request =
            WorkspaceCommand.Tags(TagAction.Locate(target.module, target.occurrence, null))
        val loaded = fetchScene(request, token)
        val valid =
            loaded.workspace == screen.scene?.workspace &&
                loaded.canvas == target.canvas &&
                loaded.nodes.any { it.id == target.occurrence && it.module == target.module }
        if (!valid || neighbor.link !in loaded.workspaceLinks)
            throw WorkspaceFailure(FailureKind.INPUT, "关联已变化，请刷新画布后重新选择")
        val focus = ++searchFocusSeq to target.occurrence
        val refresh =
            applyLoadedScene(loaded) { state, _ ->
                state.copy(
                    activeTool = null,
                    selectedNode = target.occurrence,
                    interaction =
                        CanvasInteraction(
                            epoch = state.interaction.epoch + 1,
                            style = state.interaction.style,
                        ),
                    searchFocusTarget = focus,
                )
            }
        if (refresh) refreshTagSearch()
    }
}
