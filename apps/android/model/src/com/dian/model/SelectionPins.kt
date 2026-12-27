package com.dian.model

class SelectionPins
internal constructor(
    internal val binding: CanvasGestureBinding,
    internal val selected: Set<String>,
    private val nodes: List<NodeInfo>,
) {
    val releaseCount = nodes.count { it.pinned }
    val pinCount = nodes.size - releaseCount

    internal fun changes(pin: Boolean): List<LayoutNode> =
        nodes.filter { it.pinned != pin }.map { LayoutNode(it.id, it.point, pin) }
}

fun WorkspaceScreen.selectionPins(): SelectionPins? {
    val current = scene ?: return null
    val selected = interaction.boxSelection.orEmpty()
    val mindmap =
        current.canvases.any { it.id == current.canvas && it.narrative == Narrative.MINDMAP }
    val editing = activeTool == null && !dirty && admitsBoxSelection()
    val available = mindmap && editing && interaction.placement == null
    return if (available && selected.isNotEmpty()) current.pinPlan(selected, interaction.epoch)
    else null
}

private fun Scene.pinPlan(selected: Set<String>, epoch: Long): SelectionPins? {
    val targets = nodes.filter { it.id in selected }
    val valid = targets.all {
        it.id !in unsupportedCoordinates &&
            LocalCollisionSolver.validPoint(it.point, it.displayGeometry)
    }
    return if (!valid || targets.size != selected.size) null
    else SelectionPins(CanvasGestureBinding(this, epoch, null), selected, targets)
}

fun WorkspaceController.setSelectedPinned(plan: SelectionPins, pin: Boolean) {
    if (mutable.value.busy) return
    work {
        val screen = mutable.value
        val scene = screen.scene ?: return@work
        if (!plan.binding.matches(screen) || plan.selected != screen.interaction.boxSelection)
            return@work
        val fresh = screen.selectionPins() ?: return@work
        val changes = fresh.changes(pin)
        if (changes.isEmpty() || changes != plan.changes(pin)) return@work
        val command = WorkspaceCommand.Graph(false, listOf(GraphAction.Layout(changes)))
        if (committed(request(command, scene.token))) load(scene.canvas)
    }
}
