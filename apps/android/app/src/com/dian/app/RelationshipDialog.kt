package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.graphics.toColorInt
import com.dian.model.LinkDirection
import com.dian.model.RelationCursor
import com.dian.model.RelationEnd
import com.dian.model.RelationExplorer
import com.dian.model.RelationNeighbor
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay
import com.dian.model.edit
import com.dian.model.locateNeighbor
import com.dian.model.showSharedRelation

private val TRAY_MAX_HEIGHT = 172.dp
private val FILTER_DOT_SIZE = 7.dp
private const val DIVIDER_ALPHA = 0.35f
private const val BORDER_ALPHA = 0.5f

private class RelationActions(
    val back: (() -> Unit)?,
    val close: () -> Unit,
    val focus: (() -> Unit)?,
    val change: (RelationCursor) -> Unit,
    val visit: (RelationNeighbor) -> Unit,
    val locate: ((RelationNeighbor) -> Unit)?,
)

private class RelationDialogSession(
    val scene: Scene,
    val screen: WorkspaceScreen,
    val controller: WorkspaceController,
    val cursor: RelationCursor,
    val explorer: RelationExplorer,
    val rows: List<RelationNeighbor>,
    val actions: RelationActions,
)

@Composable
internal fun RelationshipDialog(
    request: DialogRequest.Relations,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene?.takeIf { it.token == request.token && !screen.reconciliationBlocked }
    val node = scene?.nodes?.firstOrNull { it.id == request.occurrence }
    val canvas = scene?.canvas
    if (scene == null || canvas == null || node == null) {
        StaleRelationshipDialog(close)
        return
    }
    PreserveEditingViewport(scene.workspace, canvas)
    val explorer = remember(scene) { RelationExplorer(scene) }
    var trail by
        remember(request) {
            mutableStateOf(listOf(RelationCursor(RelationEnd(node.id, node.module, canvas))))
        }
    val cursor = trail.last()
    val rows = remember(explorer, cursor) { explorer.neighbors(cursor) }
    var focusing by remember(cursor) { mutableStateOf(false) }
    val canFocus =
        cursor.center.canvas == canvas &&
            cursor.center.occurrence !in scene.unsupportedCoordinates &&
            scene.nodes.any { it.id == cursor.center.occurrence }
    if (focusing && canFocus) {
        RelationFocusBoard(
            screen,
            cursor.center,
            rows,
            controller.currentDay(),
            { focusing = false },
            close,
        )
    } else {
        val actions =
            RelationActions(
                back = if (trail.size > 1) ({ trail = trail.dropLast(1) }) else null,
                close = close,
                focus = if (canFocus) ({ focusing = true }) else null,
                change = { trail = trail.dropLast(1) + it },
                visit = { row -> trail = advanceTrail(trail, row) },
                locate =
                    if (screen.busy) null
                    else
                        ({ row ->
                            controller.locateNeighbor(request.token, row)
                            close()
                        }),
            )
        RelationFullScreenMap(
            RelationDialogSession(scene, screen, controller, cursor, explorer, rows, actions)
        )
    }
}

private fun advanceTrail(
    trail: List<RelationCursor>,
    row: RelationNeighbor,
): List<RelationCursor> {
    val index = trail.indexOfFirst { it.center == row.other }
    return if (index < 0) trail + RelationCursor(row.other) else trail.take(index + 1)
}

@Composable
private fun StaleRelationshipDialog(close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("画布已变化") },
        text = { Text("请重新选择模块查看关联。") },
        confirmButton = { TextButton(onClick = close) { Text("关闭") } },
    )
}

@Composable
private fun PreserveEditingViewport(workspace: String, canvas: String) {
    val editing =
        LocalViewportStore.current.getOrCreate(workspace, canvas, LocalDensity.current.density)
    DisposableEffect(editing) {
        editing.cancelSmoothFocus()
        editing.browsingRelations = true
        onDispose { editing.browsingRelations = false }
    }
}

@Composable
private fun RelationFullScreenMap(session: RelationDialogSession) {
    val cursor = session.cursor
    val actions = session.actions
    var categoryFilter by remember(cursor.center) { mutableStateOf<SemanticCategory?>(null) }
    var expandedSectors by remember(cursor.center) { mutableStateOf(emptySet<SemanticCategory>()) }
    var listOnly by remember { mutableStateOf(false) }
    val allItems =
        remember(session.scene, cursor, session.rows) {
            buildRadialRelationItems(session.scene, cursor, session.rows)
        }
    val categoryCounts = remember(allItems) { countRadialCategories(allItems) }
    val filteredItems =
        remember(allItems, categoryFilter) {
            categoryFilter?.let { cat -> allItems.filter { it.category == cat } } ?: allItems
        }
    val layout =
        remember(filteredItems, expandedSectors) {
            computeRadialMapLayout(filteredItems, expandedSectors)
        }
    val mapActions =
        rememberRadialActions(session) { cat ->
            expandedSectors =
                if (cat in expandedSectors) expandedSectors - cat else expandedSectors + cat
        }
    Dialog(
        onDismissRequest = actions.back ?: actions.close,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerLowest) {
            Column(Modifier.fillMaxSize()) {
                val centerTitle = session.explorer.title(cursor.center)
                RelationHeader(
                    centerTitle,
                    filteredItems.size,
                    listOnly,
                    { listOnly = !listOnly },
                    actions,
                )
                RelationFiltersStrip(
                    cursor,
                    categoryCounts,
                    categoryFilter,
                    { cat -> categoryFilter = if (categoryFilter == cat) null else cat },
                    actions.change,
                ) {
                    SharedRelationButton(
                        session.screen,
                        cursor.center,
                        session.controller,
                        actions.close,
                    )
                }
                RelationMapBodyContent(session, filteredItems, layout, listOnly, mapActions)
            }
        }
    }
}

@Composable
private fun RelationMapBodyContent(
    session: RelationDialogSession,
    filteredItems: List<RadialRelationItem>,
    layout: RadialMapLayout,
    listOnly: Boolean,
    mapActions: RadialMapActions,
) {
    val cursor = session.cursor
    val centerTitle = session.explorer.title(cursor.center)
    val centerCanvasTitle = session.explorer.canvasTitle(cursor.center)
    val centerColor =
        remember(session.scene.modules, cursor.center.module) {
            session.scene.modules[cursor.center.module]?.color?.let {
                runCatching { Color(it.toColorInt()) }.getOrNull()
            }
        }
    val canAct = session.actions.locate != null
    Column(Modifier.fillMaxSize()) {
        if (listOnly) {
            Box(Modifier.semantics { contentDescription = "中心模块 · $centerTitle" })
            key(cursor) { MinimalRelationTray(filteredItems, canAct, true, mapActions) }
        } else {
            RelationshipRadialMap(
                center = cursor.center,
                centerTitle = centerTitle,
                centerCanvasTitle = centerCanvasTitle,
                centerColor = centerColor,
                layout = layout,
                actions = mapActions,
                modifier = Modifier.weight(1f).fillMaxWidth(),
            )
            key(cursor) { MinimalRelationTray(filteredItems, canAct, false, mapActions) }
        }
    }
}

@Composable
private fun rememberRadialActions(
    session: RelationDialogSession,
    onToggleSector: (SemanticCategory) -> Unit,
): RadialMapActions {
    val screen = session.screen
    val actions = session.actions
    val canMutate =
        !screen.busy &&
            !screen.dirty &&
            !screen.reconciliationBlocked &&
            !screen.viewing &&
            screen.editor == null
    return RadialMapActions(
        onToggleSector = onToggleSector,
        onSwitchCenter = { item -> item.neighbor?.let(actions.visit) },
        onLocate =
            if (actions.locate == null) null else ({ item -> item.neighbor?.let(actions.locate) }),
        onShowImplicit =
            if (!canMutate) null
            else
                ({ item ->
                    val rel = item.shared
                    val target = item.showTargetId
                    if (rel != null && target != null) {
                        actions.close()
                        session.controller.showSharedRelation(
                            session.scene.token,
                            session.cursor.center,
                            rel.id,
                            target,
                        )
                    }
                }),
        onOpenDocument =
            if (screen.busy) null
            else
                ({ item ->
                    actions.close()
                    session.controller.edit(item.targetModuleId, item.targetOccurrenceId)
                }),
    )
}

@Composable
private fun RelationHeader(
    centerTitle: String,
    totalCount: Int,
    listOnly: Boolean,
    onToggleList: () -> Unit,
    actions: RelationActions,
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = AppSpace.small, vertical = AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (actions.back != null) {
            IconButton(onClick = actions.back) { Icon(AppIcons.Back, "上一个中心") }
        }
        Column(Modifier.weight(1f).padding(start = AppSpace.small)) {
            Text(
                text = "关系图谱",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "$centerTitle · $totalCount 条关联",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        actions.focus?.let { open -> TextButton(onClick = open) { Text("画布聚焦") } }
        TextButton(onClick = onToggleList) { Text(if (listOnly) "星图" else "列表") }
        IconButton(onClick = actions.close) { Icon(AppIcons.Close, "关闭图谱") }
    }
}

@Composable
private fun RelationFiltersStrip(
    cursor: RelationCursor,
    categoryCounts: List<RadialSectorCount>,
    selectedCategory: SemanticCategory?,
    onSelectCategory: (SemanticCategory) -> Unit,
    change: (RelationCursor) -> Unit,
    content: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.horizontalScroll(rememberScrollState())
            .padding(horizontal = AppSpace.medium, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        FilterChip(
            selected = !cursor.hereOnly,
            onClick = { change(cursor.copy(hereOnly = false)) },
            label = { Text("全部关联") },
        )
        FilterChip(
            selected = cursor.hereOnly,
            onClick = { change(cursor.copy(hereOnly = true)) },
            label = { Text("当前位置") },
        )
        for (direction in listOf(LinkDirection.OUT, LinkDirection.IN)) {
            val selected = cursor.direction == direction
            FilterChip(
                selected = selected,
                onClick = {
                    change(cursor.copy(direction = if (selected) LinkDirection.BOTH else direction))
                },
                label = { Text(direction.label) },
            )
        }
        for (entry in categoryCounts) {
            val accent =
                resolveRadialCategoryColor(
                    entry.category,
                    null,
                    colors.primary,
                    colors.tertiary,
                    colors.error,
                    colors.outline,
                )
            FilterChip(
                selected = selectedCategory == entry.category,
                onClick = { onSelectCategory(entry.category) },
                leadingIcon = {
                    Box(Modifier.size(FILTER_DOT_SIZE).background(accent, CircleShape))
                },
                label = { Text("${entry.category.label} ${entry.count}") },
            )
        }
        content()
    }
}

@Composable
private fun MinimalRelationTray(
    items: List<RadialRelationItem>,
    canAct: Boolean,
    fullHeight: Boolean,
    actions: RadialMapActions,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier =
            if (fullHeight) Modifier.fillMaxSize()
            else Modifier.fillMaxWidth().heightIn(max = TRAY_MAX_HEIGHT),
        color = colors.surface,
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = BORDER_ALPHA)),
    ) {
        if (items.isEmpty()) {
            Box(
                Modifier.fillMaxWidth().padding(vertical = 20.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "当前范围内没有普通关联",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth()) {
                items(items, key = { it.key }) { item ->
                    MinimalNeighborRow(item, canAct, actions)
                }
            }
        }
    }
}

@Composable
private fun MinimalNeighborRow(
    item: RadialRelationItem,
    canAct: Boolean,
    actions: RadialMapActions,
) {
    val colors = MaterialTheme.colorScheme
    val neighbor = item.neighbor
    val accent =
        resolveRadialCategoryColor(
            item.category,
            item,
            colors.primary,
            colors.tertiary,
            colors.error,
            colors.outline,
        )
    HorizontalDivider(color = colors.outlineVariant.copy(alpha = DIVIDER_ALPHA))
    Row(
        Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(Modifier.size(FILTER_DOT_SIZE).background(accent, CircleShape))
        Column(
            modifier =
                Modifier.weight(1f)
                    .then(
                        if (neighbor != null) {
                            Modifier.semantics {
                                    contentDescription =
                                        "切换中心 · ${neighbor.title} · ${neighbor.source}"
                                }
                                .clickable { actions.onSwitchCenter(item) }
                        } else Modifier
                    )
        ) {
            Text(
                text = (if (item.outgoing) "指向 · " else "来自 · ") + item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${item.relationLabel} · ${item.sourceLabel}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val showImplicit = actions.onShowImplicit
        when {
            item.implicit && item.showTargetId != null && showImplicit != null ->
                TextButton(onClick = { showImplicit(item) }) { Text("显示") }
            neighbor?.canLocate == true ->
                TextButton(onClick = { actions.onLocate?.invoke(item) }, enabled = canAct) {
                    Text("定位")
                }
        }
    }
}
