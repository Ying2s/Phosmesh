package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.Scene
import com.dian.model.SearchRestoreAnchor
import com.dian.model.TagSearchPage
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeTagResults
import com.dian.model.consumeSearchScroll
import com.dian.model.groupTagHitsByModule
import com.dian.model.locateTagHit
import com.dian.model.moreTagResults
import com.dian.model.openTagCloud
import com.dian.model.openTagHitEditor
import com.dian.model.openTagResults
import com.dian.model.previewRemoval
import com.dian.model.recycleBlankUnplacedModules

private val SEARCH_TWO_PANE_WIDTH = 760.dp
private const val FILTER_PANE_WEIGHT = 0.9f
private const val HITS_PANE_WEIGHT = 1.2f
private const val NARROW_FILTER_MAX_FRACTION = 0.44f
private val MIN_FILTER_HEIGHT = 170.dp

@Composable
internal fun TagCloudDock(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (!screen.cloudOpen) return
    Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("标签词云", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            TextButton(onClick = controller::openTagCloud, enabled = !screen.busy) {
                Text("收起词云")
            }
        }
        TagSearchControls(screen, controller)
        FilledTonalButton(onClick = controller::openTagResults, enabled = !screen.busy) {
            Text("查看命中 ${screen.search?.total ?: 0}")
        }
    }
}

@Composable
internal fun TagSearchPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val scene = screen.scene ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            PageHeaderBar("标签与正文检索", "返回检索前页面", controller::closeTagResults, !screen.busy) {
                OutlinedButton(
                    onClick = { dialog(DialogRequest.Tag(null)) },
                    enabled = !screen.busy,
                ) {
                    Icon(AppIcons.Add, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(AppSpace.tiny))
                    Text("新建标签…")
                }
            }
            TagSearchBody(scene, screen, controller, Modifier.weight(1f).fillMaxWidth())
        }
    }
}

@Composable
private fun TagSearchBody(
    scene: Scene,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
) {
    val result = screen.search
    BoxWithConstraints(modifier) {
        if (maxWidth >= SEARCH_TWO_PANE_WIDTH) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.large),
            ) {
                Column(
                    Modifier.weight(FILTER_PANE_WEIGHT)
                        .fillMaxHeight()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.small),
                ) {
                    SectionCard("筛选条件与词云") { TagSearchControls(screen, controller) }
                }
                Column(
                    Modifier.weight(HITS_PANE_WEIGHT).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(AppSpace.small),
                ) {
                    SearchHitsList(scene, screen, result, controller)
                }
            }
        } else {
            val maxFilterHeight =
                (maxHeight * NARROW_FILTER_MAX_FRACTION).coerceAtLeast(MIN_FILTER_HEIGHT)
            NarrowTagSearchBody(scene, screen, result, maxFilterHeight, controller)
        }
    }
}

@Composable
private fun NarrowTagSearchBody(
    scene: Scene,
    screen: WorkspaceScreen,
    result: TagSearchPage?,
    maxFilterHeight: androidx.compose.ui.unit.Dp,
    controller: WorkspaceController,
) {
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        Surface(
            modifier = Modifier.heightIn(max = maxFilterHeight).fillMaxWidth(),
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(AppSpace.medium),
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                TagSearchControls(screen, controller)
            }
        }
        Column(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            SearchHitsList(scene, screen, result, controller)
        }
    }
}

@Composable
private fun SearchHitsList(
    scene: Scene,
    screen: WorkspaceScreen,
    result: TagSearchPage?,
    controller: WorkspaceController,
) {
    val grouped = remember(result?.hits) { groupTagHitsByModule(result?.hits.orEmpty()) }
    val blankScan =
        remember(grouped, scene.modules, scene.sharedRelations) {
            scanBlankUnplacedModules(grouped, scene)
        }
    val unplacedBlankIds = blankScan.cleanableIds
    val listState = rememberLazyListState()
    var activeRestoreAnchor by
        remember(result?.token) { mutableStateOf<SearchRestoreAnchor?>(null) }
    LaunchedEffect(screen.searchRestoreScroll, screen.searchRestoreAnchor, grouped) {
        screen.searchRestoreAnchor?.let { activeRestoreAnchor = it }
        resolveRestoreScrollTarget(grouped, screen.searchRestoreScroll, screen.searchRestoreAnchor)
            ?.let { listState.scrollToItem(it) }
        val hasRestore = screen.searchRestoreScroll != null || screen.searchRestoreAnchor != null
        if (grouped.isNotEmpty() && hasRestore) controller.consumeSearchScroll()
    }
    SearchResultsSummaryBar(
        moduleCount = grouped.size,
        totalHits = result?.total ?: 0,
        blankUnplacedCount = unplacedBlankIds.size,
        protectedBlankCount = blankScan.protectedByRelationsCount,
        enabled = !screen.busy && !screen.dirty,
    ) {
        controller.recycleBlankUnplacedModules(unplacedBlankIds)
    }
    if (result?.missingModules?.isNotEmpty() == true) {
        MissingModulesNotice(result.missingModules.size)
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        itemsIndexed(grouped, key = { _, group -> group.module }) { _, group ->
            GroupedSearchResultCard(
                scene = scene,
                group = group,
                busy = screen.busy,
                restoreAnchor = activeRestoreAnchor?.takeIf { it.module == group.module },
                onLocate = { controller.locateTagHit(it, listState.firstVisibleItemIndex) },
                onEdit = { controller.openTagHitEditor(it, listState.firstVisibleItemIndex) },
                onRecycle = { moduleId -> controller.previewRemoval(moduleId, global = true) },
            )
        }
        if (result?.next != null) {
            item {
                ExpressiveButton(onClick = controller::moreTagResults, enabled = !screen.busy) {
                    Text("加载更多命中")
                }
            }
        }
    }
}

private data class BlankUnplacedScan(
    val cleanableIds: List<String>,
    val protectedByRelationsCount: Int,
)

private fun scanBlankUnplacedModules(
    grouped: List<com.dian.model.GroupedTagResult>,
    scene: Scene,
): BlankUnplacedScan {
    val relationModules = buildSet {
        for (rel in scene.sharedRelations.values) {
            add(rel.from)
            add(rel.to)
        }
    }
    val allBlanks = grouped.filter { group ->
        group.locations.isEmpty() &&
            group.primaryExcerpt.isNullOrBlank() &&
            group.matchedTags.isEmpty() &&
            scene.modules[group.module]?.title.isNullOrBlank()
    }
    val cleanable = allBlanks.filterNot { it.module in relationModules }.map { it.module }
    return BlankUnplacedScan(cleanable, allBlanks.size - cleanable.size)
}

@Composable
private fun SearchResultsSummaryBar(
    moduleCount: Int,
    totalHits: Int,
    blankUnplacedCount: Int,
    protectedBlankCount: Int,
    enabled: Boolean,
    onConfirmCleanupBlanks: () -> Unit,
) {
    var confirmOpen by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                "$moduleCount 个模块 · $totalHits 条命中",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (blankUnplacedCount > 0) {
                OutlinedButton(onClick = { confirmOpen = true }, enabled = enabled) {
                    Icon(AppIcons.Sweep, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(AppSpace.tiny))
                    Text("清理空白 ($blankUnplacedCount)")
                }
            }
        }
        if (protectedBlankCount > 0) {
            Text(
                "另有 $protectedBlankCount 个空白模块关联着共享关系，已自动保护保留",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (confirmOpen) {
        BlankUnplacedCleanupDialog(
            count = blankUnplacedCount,
            protectedCount = protectedBlankCount,
            onDismiss = { confirmOpen = false },
            onConfirm = {
                confirmOpen = false
                onConfirmCleanupBlanks()
            },
        )
    }
}

@Composable
private fun BlankUnplacedCleanupDialog(
    count: Int,
    protectedCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清理 $count 个空白未放置模块？") },
        text = {
            val extra = if (protectedCount > 0) "（另有 $protectedCount 个关联共享关系的空白模块将安全保留）" else ""
            Text("仅将既未放置在任何画布、标题/正文/标签又完全为空的模块移入回收站$extra。" + "移入后可在回收站恢复，或点击清空回收站彻底释放。")
        },
        confirmButton = { TextButton(onClick = onConfirm) { Text("移入回收站") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
private fun MissingModulesNotice(missingCount: Int) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            "$missingCount 个引用模块文件缺失，未用空内容代替。",
            Modifier.fillMaxWidth().padding(AppSpace.small),
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun resolveRestoreScrollTarget(
    grouped: List<com.dian.model.GroupedTagResult>,
    restoreScroll: Int?,
    restoreAnchor: SearchRestoreAnchor?,
): Int? {
    val active = grouped.isNotEmpty() && (restoreScroll != null || restoreAnchor != null)
    val anchorIndex =
        restoreAnchor
            ?.let { anchor -> grouped.indexOfFirst { it.module == anchor.module } }
            ?.takeIf { it >= 0 }
    return if (!active) null else anchorIndex ?: restoreScroll?.coerceIn(0, grouped.lastIndex)
}
