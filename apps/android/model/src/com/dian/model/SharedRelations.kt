package com.dian.model

import kotlinx.coroutines.flow.update

const val SHARED_GRAPH_SCHEMA = 6
const val SEMANTIC_GRAPH_SCHEMA = 7
val Scene.supportsSharedRelations: Boolean
    get() = graphSchema in SHARED_GRAPH_SCHEMA..SEMANTIC_GRAPH_SCHEMA

data class SharedRelationInfo(
    val id: String,
    val from: String,
    val to: String,
    val source: String,
    val name: String?,
    val displays: List<String>,
    val preset: RelationPreset? = null,
)

fun Scene.sharedRelation(edge: String?) = sharedRelations.values.firstOrNull { edge in it.displays }

fun Scene.availableRelations(center: RelationEnd): List<SharedRelationInfo> =
    sharedRelations.values.filter { it.from == center.module || it.to == center.module }

fun Scene.displayTargets(center: RelationEnd, relation: SharedRelationInfo): List<NodeInfo> {
    if (
        center.canvas != canvas ||
            nodes.none { it.id == center.occurrence && it.module == center.module }
    )
        return emptyList()
    val other =
        when (center.module) {
            relation.from -> relation.to
            relation.to -> relation.from
            else -> null
        }
    val used =
        workspaceLinks
            .filter { it.relation == relation.id }
            .mapNotNull {
                when (center.occurrence) {
                    it.from.occurrence -> it.to.occurrence
                    it.to.occurrence -> it.from.occurrence
                    else -> null
                }
            }
            .toSet()
    return nodes.filter {
        it.module == other &&
            it.id != center.occurrence &&
            it.id !in used &&
            it.id !in unsupportedCoordinates &&
            it.module in modules
    }
}

fun WorkspaceController.showSharedRelation(
    token: String,
    center: RelationEnd,
    id: String,
    target: String,
) {
    if (!mutable.value.canEditLines() || mutable.value.viewing) return
    work {
        val screen = mutable.value
        val scene = screen.scene ?: return@work
        val relation = scene.sharedRelations[id] ?: return@work
        if (screen.dirty || screen.reconciliationBlocked || scene.token != token) return@work
        if (scene.displayTargets(center, relation).none { it.id == target }) return@work
        val display =
            if (relation.from == center.module)
                GraphAction.Relation(newIdentity(), center.occurrence, target)
            else GraphAction.Relation(newIdentity(), target, center.occurrence)
        val action = GraphAction.ShowRelation(id, display)
        if (committed(request(WorkspaceCommand.Graph(false, listOf(action)), token)))
            load(scene.canvas)
    }
}

fun WorkspaceController.renameAssociation(
    selection: SelectedAssociation,
    name: String,
    confirmUpgrade: Boolean,
) {
    val current = mutable.value
    if (!current.canEditLines() || !selection.matches(current)) return
    work {
        val screen = mutable.value
        val baseline = screen.scene ?: return@work
        val canvas = baseline.canvas ?: return@work
        if (!selection.matches(screen) || screen.dirty || screen.reconciliationBlocked) return@work
        val scene =
            if (baseline.supportsSharedRelations) baseline
            else {
                if (!confirmUpgrade) return@work
                upgradeRelations(baseline, canvas) ?: return@work
            }
        val edit = GraphAction.RenameRelation(selection.link.id, name)
        if (committed(request(WorkspaceCommand.Graph(false, listOf(edit)), scene.token))) {
            load(canvas)
            setLineSelection(selection.hit)
            mutable.update { it.copy(notice = if (name.isEmpty()) "已清除关联名称" else "关联名称已保存") }
        }
    }
}

internal suspend fun WorkspaceController.upgradeRelations(
    baseline: Scene,
    canvas: String,
    presets: Boolean = false,
): Scene? {
    val reply = request(WorkspaceCommand.UpgradeRelations(canvas, presets), baseline.token)
    if (reply !is WorkspaceReply.Loaded) {
        committed(reply)
        return null
    }
    val upgraded = reply.scene
    if (
        upgraded.workspace != baseline.workspace ||
            upgraded.canvas != canvas ||
            upgraded.graphSchema != (if (presets) SEMANTIC_GRAPH_SCHEMA else SHARED_GRAPH_SCHEMA)
    ) {
        throw WorkspaceFailure(FailureKind.PROTOCOL, "关系升级未返回原画布，请重新打开工作区")
    }
    applyLoadedScene(upgraded)
    return upgraded
}

fun WorkspaceController.previewRelationRemoval(token: String, id: String) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    if (screen.viewing) return
    if (scene.token == token && id in scene.sharedRelations && screen.canEditLines())
        previewActiveRemoval(RecycleAction.PreviewRelation(id))
}

/** A delete gesture retires the relation. Hiding only this display is a separate action. */
fun WorkspaceController.deleteCanvasLine(hit: CanvasHit) {
    val screen = mutable.value
    val scene = screen.scene ?: return
    if (!screen.canEditLines() || screen.viewing || hit.kind == HitKind.NODE) return
    when {
        hit.kind == HitKind.FREE -> deleteFreeLine(hit)
        hit.kind == HitKind.RELATION && scene.supportsSharedRelations -> {
            val link =
                scene.relations.singleOrNull {
                    it.id == hit.relation && it.edge == LayoutEdge(hit.from, hit.to)
                }
            link
                ?.let { scene.sharedRelation(it.id) }
                ?.let { previewRelationRemoval(scene.token, it.id) }
        }
        else -> disconnect(hit)
    }
}
