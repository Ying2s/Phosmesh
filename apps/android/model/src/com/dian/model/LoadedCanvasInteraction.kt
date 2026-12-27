package com.dian.model

internal fun resolveLoadedTool(
    screen: WorkspaceScreen,
    scene: Scene,
    changed: Boolean,
    recycleContext: RecycleNavigationContext?,
): CanvasTool? =
    if (recycleContext != null) {
        val sameCanvas =
            scene.workspace == recycleContext.workspace &&
                scene.canvas != null &&
                scene.canvas == recycleContext.canvas
        if (sameCanvas) recycleContext.activeTool else null
    } else if (changed) null else screen.activeTool

internal fun loadedInteraction(
    screen: WorkspaceScreen,
    nextTool: CanvasTool?,
    changed: Boolean,
    recycleContext: RecycleNavigationContext?,
): CanvasInteraction {
    val retainedBox: Set<String>? =
        if (nextTool == CanvasTool.DELETE && screen.interaction.boxSelection != null) emptySet()
        else null
    return when {
        changed -> CanvasInteraction(epoch = screen.interaction.epoch + 1)
        recycleContext != null ->
            CanvasInteraction(
                epoch = screen.interaction.epoch + 1,
                style = screen.interaction.style,
                boxSelection = retainedBox,
                lines = LineTools(mode = screen.interaction.lines.mode),
            )
        else ->
            screen.interaction.copy(
                linkStart = null,
                candidates = emptyList(),
                edge = null,
                boxSelection = retainedBox,
                placement = null,
                branch = null,
                branchBlocked = false,
                lines = LineTools(mode = screen.interaction.lines.mode),
            )
    }
}
