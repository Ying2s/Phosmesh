package com.dian.model

import kotlinx.coroutines.flow.update

enum class PresetKind(val wire: String, val label: String) {
    DIRECTED("directed", "指向"),
    BIDIRECTIONAL("bidirectional", "双向关联"),
    SUBORDINATE("subordinate", "从属"),
    OPPOSED("opposed", "对立"),
    WEAK("weak", "弱关联"),
    CUSTOM("custom", "自定义"),
}

data class RelationPreset(val kind: PresetKind, val custom: String? = null) {
    init {
        require((kind == PresetKind.CUSTOM) == (custom != null))
    }

    val label
        get() = custom ?: kind.label
}

data class AssociationDisplay(val link: NamedLink, val shared: SharedRelationInfo?) {
    val label
        get() = shared?.name ?: shared?.preset?.label
}

/** Index once per scene, never scan the entire relation catalog in a draw loop. */
fun Scene.associationDisplays(): Map<String, AssociationDisplay> {
    val byEdge = buildMap {
        for (info in sharedRelations.values) for (edge in info.displays) put(edge, info)
    }
    return relations.associate { it.id to AssociationDisplay(it, byEdge[it.id]) }
}

fun Scene.associationGroups(): List<List<AssociationDisplay>> =
    associationDisplays().values.groupBy { it.link.edge }.values.toList()

fun WorkspaceController.selectRelationPreset(
    token: String,
    preset: RelationPreset?,
    confirmUpgrade: Boolean = false,
) {
    val screen = mutable.value
    val scene = screen.scene?.takeIf { it.token == token && it.canvas != null } ?: return
    if (!screen.canSelectPreset()) return
    when {
        preset == null || scene.graphSchema == SEMANTIC_GRAPH_SCHEMA -> applyPreset(token, preset)
        !confirmUpgrade || (scene.graphSchema ?: 0) < MULTITRACK_GRAPH_SCHEMA ->
            mutable.update { it.copy(notice = "请先确认升级关系格式，原连线保持不变") }
        else -> upgradeForPreset(screen, scene, preset)
    }
}

private fun WorkspaceScreen.canSelectPreset(): Boolean {
    val connecting = activeTool == CanvasTool.LINK && interaction.lines.mode == LineMode.CONNECT
    return connecting && !viewing && canEditLines()
}

private fun WorkspaceController.upgradeForPreset(
    screen: WorkspaceScreen,
    scene: Scene,
    preset: RelationPreset,
) {
    val canvas = scene.canvas ?: return
    work {
        val current = mutable.value
        val stale =
            current.scene?.token != scene.token ||
                current.interaction != screen.interaction ||
                current.activeTool != CanvasTool.LINK
        val blocked = current.dirty || current.reconciliationBlocked || current.recycleOverlay
        if (stale || blocked || current.review != null) return@work
        val upgraded = upgradeRelations(scene, canvas, presets = true) ?: return@work
        applyPreset(upgraded.token, preset)
    }
}

private fun WorkspaceController.applyPreset(token: String, preset: RelationPreset?) {
    mutable.update {
        if (it.scene?.token != token || it.activeTool != CanvasTool.LINK) it
        else it.copy(interaction = it.interaction.copy(relationPreset = preset, feedback = null))
    }
}
