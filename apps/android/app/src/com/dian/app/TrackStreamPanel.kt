package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.toColorInt
import com.dian.model.CanvasInfo
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.TimelineRulerModel
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.currentDay
import com.dian.model.edit
import com.dian.model.loadPreviews
import com.dian.model.openTrackDateCreation
import com.dian.model.quickEdit
import kotlinx.coroutines.launch

private const val MAX_COLLAPSED_HEIGHT_FRACTION = 0.46f
private const val BOTTOM_BREATHING_FRACTION = 0.48f
private const val PREVIEW_LOAD_BATCH_SIZE = 24
private const val HEADER_SCROLL_THRESHOLD_PX = 36f
private const val MONTH_DAY_START_INDEX = 5
private val MIN_COLLAPSED_CARD_HEIGHT = 220.dp
private val MIN_STREAM_BOTTOM_PADDING = 180.dp
private val BUBBLE_LEFT_GAP = 6.dp

internal class TrackStreamHostActions(
    val onSelectTrack: (String) -> Unit,
    val onCloseToCanvas: () -> Unit,
    val onFocusInCanvas: (String) -> Unit,
    val onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
)

private class TrackStreamFeedState(
    val model: TrackStreamModel,
    val activeSlotIndex: Int,
    val listState: LazyListState,
    val maxCollapsedHeight: Dp,
    val bottomPadding: Dp,
    val treeCtx: TrackTreeRenderContext,
)

private class StreamHeaderScrollTracker(
    private val listState: LazyListState,
    initialDefaultToStream: Boolean,
) {
    var visible by mutableStateOf(true)
    var scrubbingRuler by mutableStateOf(false)
    var defaultToStream by mutableStateOf(initialDefaultToStream)
    var pinnedSlotIndex by mutableStateOf<Int?>(null)
    private var accumulatedDelta by mutableFloatStateOf(0f)

    fun onContentScroll(contentDeltaY: Float) {
        if (contentDeltaY != 0f && !scrubbingRuler) {
            pinnedSlotIndex = null
        }
        if (listState.firstVisibleItemIndex == 0 && listState.firstVisibleItemScrollOffset == 0) {
            accumulatedDelta = 0f
            visible = true
            return
        }
        val sameDirection =
            (accumulatedDelta >= 0f && contentDeltaY >= 0f) ||
                (accumulatedDelta <= 0f && contentDeltaY <= 0f)
        accumulatedDelta = if (sameDirection) accumulatedDelta + contentDeltaY else contentDeltaY
        if (accumulatedDelta > HEADER_SCROLL_THRESHOLD_PX) {
            visible = false
            accumulatedDelta = 0f
        } else if (accumulatedDelta < -HEADER_SCROLL_THRESHOLD_PX) {
            visible = true
            accumulatedDelta = 0f
        }
    }

    val nestedConnection =
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput) {
                    onContentScroll(-available.y)
                }
                return Offset.Zero
            }
        }
}

@Composable
internal fun TrackStreamPanel(
    screen: WorkspaceScreen,
    canvas: CanvasInfo,
    requestedTrackId: String?,
    maxHeight: Dp,
    controller: WorkspaceController,
    actions: TrackStreamHostActions,
) {
    val scene = screen.scene ?: return
    val context = LocalContext.current
    val model =
        remember(scene.token, scene.previews, scene.tracks, requestedTrackId) {
            buildTrackStreamModel(scene, requestedTrackId)
        }
    val listState = LocalTimelineVisit.current.listFor(model.activeTrack?.id)
    val ui =
        remember(scene.workspace, canvas.id, model.activeTrack?.id) {
            StreamHeaderScrollTracker(
                listState,
                TimelineViewModeStore.read(context, scene.workspace, canvas.id).defaultToStream,
            )
        }
    val scrollSlot by
        remember(model.rows, listState) {
            derivedStateOf { firstVisibleSlotIndex(listState, model.rows) }
        }
    val maxSlot = (model.slots.size - 1).coerceAtLeast(0)
    val activeSlot = (ui.pinnedSlotIndex ?: scrollSlot).coerceIn(0, maxSlot)
    BackHandler { actions.onCloseToCanvas() }
    TrackStreamEffects(model, listState, controller)
    val treeCtx = rememberTrackTreeContext(scene, model, controller, actions)
    val rulerCallbacks = rememberTrackRulerCallbacks(model, activeSlot, listState, controller, ui)
    val topCallbacks = rememberTopBarCallbacks(scene, canvas, model.activeTrack?.id, ui, actions)
    val maxH = (maxHeight * MAX_COLLAPSED_HEIGHT_FRACTION).coerceAtLeast(MIN_COLLAPSED_CARD_HEIGHT)
    val bottomPad = (maxHeight * BOTTOM_BREATHING_FRACTION).coerceAtLeast(MIN_STREAM_BOTTOM_PADDING)
    val feed = TrackStreamFeedState(model, activeSlot, listState, maxH, bottomPad, treeCtx)
    val top =
        TrackStreamTopBarState(model.tracks, model.activeTrack, canvas.title, ui.defaultToStream)
    Column(
        Modifier.fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .nestedScroll(ui.nestedConnection)
            .padding(horizontal = AppSpace.small, vertical = AppSpace.tiny),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        AnimatedVisibility(
            visible = ui.visible,
            enter = expandVertically(expandFrom = Alignment.Top) + fadeIn(),
            exit = shrinkVertically(shrinkTowards = Alignment.Top) + fadeOut(),
        ) {
            TrackStreamTopBar(top, topCallbacks)
        }
        TrackStreamViewportBox(
            feed,
            ui,
            screen.busy,
            rulerCallbacks,
            controller,
            Modifier.weight(1f).fillMaxWidth(),
        )
    }
}

@Composable
private fun TrackStreamViewportBox(
    feed: TrackStreamFeedState,
    ui: StreamHeaderScrollTracker,
    busy: Boolean,
    rulerCallbacks: TrackRulerCallbacks,
    controller: WorkspaceController,
    modifier: Modifier = Modifier,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val activeEntry = feed.model.entries.getOrNull(feed.activeSlotIndex)
    val bubbleAccent =
        resolveReadableNodeAccent(
            activeEntry?.module?.color,
            feed.treeCtx.trackAccent,
            isSystemInDarkTheme(),
        )
    Box(modifier) {
        TrackStreamContentRow(feed, rulerCallbacks, Modifier.fillMaxSize())
        TrackRulerDotDateBubble(
            dateLabel = activeEntry?.let { formatBubbleMonthDay(it.node.event?.day) },
            scrubbing = ui.scrubbingRuler,
            accentColor = bubbleAccent,
            modifier =
                Modifier.align(Alignment.CenterStart)
                    .padding(start = SLIM_RULER_WIDTH + BUBBLE_LEFT_GAP),
        )
        feed.model.activeTrack?.let { track ->
            TrackStreamCreateJoystickDock(
                listState = feed.listState,
                accentColor = feed.treeCtx.trackAccent,
                enabled = !busy,
                onCreateEntry = {
                    feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
                    controller.openTrackDateCreation(track.id)
                },
                onVerticalScrollDelta = ui::onContentScroll,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun TrackStreamEffects(
    model: TrackStreamModel,
    listState: LazyListState,
    controller: WorkspaceController,
) {
    val visit = LocalTimelineVisit.current
    LaunchedEffect(visit.pendingFocusNodeId, model.entries) {
        val targetId = visit.pendingFocusNodeId ?: return@LaunchedEffect
        if (model.entries.isEmpty()) return@LaunchedEffect
        visit.pendingFocusNodeId = null
        val matched =
            model.entries.firstOrNull { entry ->
                entry.node.id == targetId ||
                    hasDescendantNode(entry.node.id, targetId, model.childrenByParent)
            }
        val rowIdx = matched?.let { model.entryRowIndices[it.slotIndex] }
        if (rowIdx != null) listState.scrollToItem(rowIdx)
    }
    LaunchedEffect(model.moduleIdsToLoad) {
        if (model.moduleIdsToLoad.isNotEmpty()) {
            controller.loadPreviews(model.moduleIdsToLoad.take(PREVIEW_LOAD_BATCH_SIZE))
        }
    }
    var knownEntryIds by remember(model.activeTrack?.id) { mutableStateOf<Set<String>?>(null) }
    val currentIds = remember(model.entries) { model.entries.map { it.node.id }.toSet() }
    LaunchedEffect(currentIds, model.activeTrack?.id) {
        val prev = knownEntryIds
        knownEntryIds = currentIds
        if (prev != null) {
            val createdId = (currentIds - prev).firstOrNull()
            val entry = createdId?.let { id -> model.entries.firstOrNull { it.node.id == id } }
            val rowIdx = entry?.let { model.entryRowIndices[it.slotIndex] }
            if (rowIdx != null) listState.animateScrollToItem(rowIdx)
        }
    }
}

@Composable
private fun rememberTrackTreeContext(
    scene: Scene,
    model: TrackStreamModel,
    controller: WorkspaceController,
    actions: TrackStreamHostActions,
): TrackTreeRenderContext {
    var expandedBodies by remember(model.activeTrack?.id) { mutableStateOf(emptySet<String>()) }
    var expandedBranches by remember(model.activeTrack?.id) { mutableStateOf(emptySet<String>()) }
    val fallbackAccent = MaterialTheme.colorScheme.primary
    val trackAccent =
        remember(model.activeTrack?.color, fallbackAccent) {
            model.activeTrack?.color?.let { runCatching { Color(it.toColorInt()) }.getOrNull() }
                ?: fallbackAccent
        }
    val callbacks =
        TrackStreamCardCallbacks(
            onToggleBodyExpand = { id ->
                expandedBodies =
                    if (id in expandedBodies) expandedBodies - id else expandedBodies + id
            },
            onToggleChildrenExpand = { id ->
                expandedBranches =
                    if (id in expandedBranches) expandedBranches - id else expandedBranches + id
            },
            onQuickEdit = { node -> controller.quickEdit(node.module, node.id) },
            onOpenFullEditor = { node -> controller.edit(node.module, node.id) },
            onFocusInCanvas = actions.onFocusInCanvas,
            onRequestAppointmentToggle = actions.onRequestAppointmentToggle,
        )
    return TrackTreeRenderContext(
        scene = scene,
        childrenByParent = model.childrenByParent,
        expandedBodies = expandedBodies,
        expandedBranches = expandedBranches,
        trackAccent = trackAccent,
        callbacks = callbacks,
    )
}

@Composable
private fun rememberTrackRulerCallbacks(
    model: TrackStreamModel,
    activeSlotIndex: Int,
    listState: LazyListState,
    controller: WorkspaceController,
    ui: StreamHeaderScrollTracker,
): TrackRulerCallbacks {
    val scope = rememberCoroutineScope()
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val today = remember { controller.currentDay() }
    val scrollToSlot: (Int) -> Unit = { slotIdx ->
        ui.pinnedSlotIndex = slotIdx
        val rowIdx = model.entryRowIndices[slotIdx]
        if (rowIdx != null) scope.launch { listState.animateScrollToItem(rowIdx) }
    }
    return TrackRulerCallbacks(
        onSelectIndex = scrollToSlot,
        onJumpNearest = {
            TimelineRulerModel.nearestSlotIndex(model.slots, today)?.let { idx ->
                feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
                scrollToSlot(idx)
            }
        },
        onJumpNextIncomplete = {
            val activeOcc = model.slots.getOrNull(activeSlotIndex)?.occurrenceId
            TimelineRulerModel.nextIncompleteTarget(model.incompleteTargets, activeOcc)?.let {
                feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
                scrollToSlot(it.slotIndex)
            }
        },
        onScrubStateChange = { ui.scrubbingRuler = it },
    )
}

@Composable
private fun rememberTopBarCallbacks(
    scene: Scene,
    canvas: CanvasInfo,
    activeTrackId: String?,
    ui: StreamHeaderScrollTracker,
    actions: TrackStreamHostActions,
): TrackStreamTopBarCallbacks {
    val context = LocalContext.current
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    return TrackStreamTopBarCallbacks(
        onBackToCanvas = {
            feedback.pulseFeedback(view, HapticStyle.LIGHT_TICK)
            actions.onCloseToCanvas()
        },
        onSelectTrack = { trackId ->
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            TimelineViewModeStore.rememberTrack(context, scene.workspace, canvas.id, trackId)
            actions.onSelectTrack(trackId)
        },
        onToggleDefault = {
            val next = !ui.defaultToStream
            ui.defaultToStream = next
            TimelineViewModeStore.setDefaultStream(context, scene.workspace, canvas.id, next)
            TimelineViewModeStore.rememberTrack(context, scene.workspace, canvas.id, activeTrackId)
            feedback.pulseFeedback(view, HapticStyle.CRISP_CLICK)
        },
    )
}

@Composable
private fun TrackStreamContentRow(
    feed: TrackStreamFeedState,
    rulerCallbacks: TrackRulerCallbacks,
    modifier: Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        TrackStreamRulerRail(
            model = feed.model,
            activeIndex = feed.activeSlotIndex,
            callbacks = rulerCallbacks,
            modifier = Modifier.fillMaxHeight(),
        )
        if (feed.model.rows.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                Text(
                    text = "该时间轴暂无日期内容，点下方「+」开始记录",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            LazyColumn(
                state = feed.listState,
                modifier = Modifier.weight(1f).fillMaxHeight(),
                contentPadding = PaddingValues(bottom = feed.bottomPadding),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                itemsIndexed(
                    items = feed.model.rows,
                    key = { _, row ->
                        when (row) {
                            is TrackStreamRow.MonthHeader -> "m_${row.yearMonth}"
                            is TrackStreamRow.EntryItem -> "e_${row.entry.node.id}"
                        }
                    },
                ) { _, row ->
                    when (row) {
                        is TrackStreamRow.MonthHeader ->
                            StreamMonthHeaderRow(row.label, row.count, feed.treeCtx.trackAccent)
                        is TrackStreamRow.EntryItem ->
                            TrackStreamEntryCard(
                                entry = row.entry,
                                highlighted = row.entry.slotIndex == feed.activeSlotIndex,
                                maxCollapsedHeight = feed.maxCollapsedHeight,
                                ctx = feed.treeCtx,
                            )
                    }
                }
            }
        }
    }
}

@Composable
private fun StreamMonthHeaderRow(label: String, count: Int, accent: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp, start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.Bold,
            color = accent,
        )
        Text(
            text = "· $count 篇",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private fun hasDescendantNode(
    parentId: String,
    targetId: String,
    childrenByParent: Map<String, List<NodeInfo>>,
): Boolean {
    val queue = ArrayDeque<String>()
    queue.add(parentId)
    while (queue.isNotEmpty()) {
        val current = queue.removeFirst()
        for (child in childrenByParent[current].orEmpty()) {
            if (child.id == targetId) return true
            queue.add(child.id)
        }
    }
    return false
}

private fun firstVisibleSlotIndex(listState: LazyListState, rows: List<TrackStreamRow>): Int {
    if (rows.isEmpty()) return 0
    val entry =
        if (!listState.canScrollForward && listState.canScrollBackward) {
            val lastVisible =
                (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: rows.lastIndex)
                    .coerceIn(0, rows.lastIndex)
            (lastVisible downTo 0).firstNotNullOfOrNull { rows[it] as? TrackStreamRow.EntryItem }
        } else {
            val first = listState.firstVisibleItemIndex.coerceIn(0, rows.lastIndex)
            (first until rows.size).firstNotNullOfOrNull { rows[it] as? TrackStreamRow.EntryItem }
        }
    return entry?.entry?.slotIndex ?: 0
}

private fun formatBubbleMonthDay(rawDay: String?): String? {
    val day = rawDay?.trim().orEmpty()
    if (day.isEmpty()) return null
    return if (day.length > MONTH_DAY_START_INDEX) day.substring(MONTH_DAY_START_INDEX) else day
}
