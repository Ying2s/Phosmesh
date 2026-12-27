package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.CanvasTool
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.TimelineCanvasProjection
import com.dian.model.TimelineDirection
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeQuickEdit
import com.dian.model.currentDay
import com.dian.model.isQuickEditSheet
import com.dian.model.selectNode
import com.dian.model.selectedAssociation
import java.time.LocalDate

private val TABLET_INSPECTOR_BREAKPOINT = 600.dp
private val COMPACT_HEADER_BREAKPOINT = 520.dp
private val WIDE_TOP_ROW_BREAKPOINT = 900.dp
private val SHORT_LANDSCAPE_HEIGHT = 560.dp
private val TABLET_INSPECTOR_MAX_WIDTH = 380.dp
private val MIN_INSPECTOR_HEIGHT = 180.dp
private val TOP_CHROME_RESERVE = 148.dp
private const val PORTRAIT_INSPECTOR_FRACTION = 0.43f
private const val QUICK_SHEET_MAX_HEIGHT_FRACTION = 0.78f
private const val DOCK_MAX_HEIGHT_FRACTION = 0.5f
private val MIN_DOCK_HEIGHT = 140.dp

private class CanvasChromeMetrics(
    val wide: Boolean,
    val compactHeader: Boolean,
    val shortLandscape: Boolean,
    val splitTopRow: Boolean,
    val maxHeight: Dp,
)

private class BottomOverlayHost(
    val viewport: BoardViewport,
    val showQuickDetails: Boolean,
    val quickSheetOpen: Boolean,
    val currentDay: LocalDate,
    val axisProjection: TimelineCanvasProjection?,
    val chromeBounds: CanvasChromeBounds,
    val onBottomMeasured: (LayoutCoordinates) -> Unit,
    val onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
    val onOpenTimelineDetail: (() -> Unit)? = null,
)

private class CanvasPanelState(
    val viewport: BoardViewport,
    val chromeBounds: CanvasChromeBounds,
    initialHeaderCollapsed: Boolean = false,
    initialRulerCollapsed: Boolean = false,
    val visit: TimelineVisit,
) {
    var showChains by mutableStateOf(false)
    var headerCollapsed by mutableStateOf(initialHeaderCollapsed)
    var rulerCollapsed by mutableStateOf(initialRulerCollapsed)
    var headerDragPx by mutableFloatStateOf(0f)
    var focusSeq by mutableLongStateOf(0L)
    var pendingFocusRequest by mutableStateOf<SelectionFocusRequest?>(null)
    var pendingAppointment by mutableStateOf<ScheduleConfirmation?>(null)
    var activeStreamTrackId by visit.track

    fun requestFocus(workspaceId: String, canvasId: String, nodeId: String) {
        pendingFocusRequest = SelectionFocusRequest(++focusSeq, workspaceId, canvasId, nodeId)
    }

    fun openTrackStream(
        appContext: android.content.Context,
        workspaceId: String,
        canvasId: String,
        trackId: String,
    ) {
        TimelineViewModeStore.rememberTrack(appContext, workspaceId, canvasId, trackId)
        activeStreamTrackId = trackId
    }

    fun openTimelineDetailFromBoard(
        appContext: android.content.Context,
        context: CanvasPanelContext,
        axisProjection: TimelineCanvasProjection?,
    ) {
        visit.pendingFocusNodeId = context.screen.selectedNode
        val id =
            resolveViewportTimelineTrackId(
                context.screen,
                context.canvas,
                viewport,
                axisProjection,
                appContext,
            )
        openTrackStream(appContext, context.workspaceId, context.canvas.id, id)
    }

    fun recordRulerBounds(horizontal: Boolean, coords: LayoutCoordinates) {
        chromeBounds.measureLocalBounds(coords)?.let { rect ->
            if (horizontal) chromeBounds.horizontalRulerTopPx = rect.top
            else chromeBounds.verticalRulerRightPx = rect.right
        }
    }

    fun buildInteractionHooks(
        context: CanvasPanelContext,
        appContext: android.content.Context,
        canvasMotion: CanvasMotionCoordinator,
    ): BoardInteractionHooks =
        BoardInteractionHooks(
            gestureHooks =
                boardMotionGestureHooks(
                        canvasMotion,
                        { context.screen },
                        { id -> requestFocus(context.workspaceId, context.canvas.id, id) },
                    ) {
                        pendingFocusRequest = null
                    }
                    .copy(
                        onOpenTrackDetail = { trackId ->
                            openTrackStream(
                                appContext,
                                context.workspaceId,
                                context.canvas.id,
                                trackId,
                            )
                        }
                    ),
            onRequestAppointmentToggle = { node, title ->
                requestAppointment(
                    context.screen,
                    context.workspaceId,
                    context.canvas.id,
                    node,
                    title,
                )
            },
            onBoardSizeMeasured = { chromeBounds.boardSize = it },
            selectionFocusRequest = pendingFocusRequest,
            chromeBounds = chromeBounds,
            onClearSelectionFocus = { pendingFocusRequest = null },
        )

    fun requestAppointment(
        screen: WorkspaceScreen,
        workspaceId: String,
        canvasId: String,
        node: NodeInfo,
        title: String,
    ) {
        val target = appointmentToggleTarget(node.schedule)
        if (target != null && canMutateSchedule(screen, requireBrowsingTool = false)) {
            pendingAppointment =
                ScheduleConfirmation(
                    workspaceId = workspaceId,
                    canvasId = canvasId,
                    occurrenceId = node.id,
                    title = title,
                    expectedSchedule = checkNotNull(node.schedule),
                    targetSchedule = target,
                )
        }
    }

    fun syncChrome(
        metrics: CanvasChromeMetrics,
        canvas: CanvasInfo,
        showQuickDetails: Boolean,
        quickSheetOpen: Boolean,
        pullTabReservePx: Float,
    ) {
        val isLegacyTimeline = canvas.narrative == Narrative.TIMELINE && canvas.direction == null
        val isHorizontalTimeline =
            isLegacyTimeline && canvas.direction == TimelineDirection.HORIZONTAL
        val rulerVisible =
            isLegacyTimeline && (!isHorizontalTimeline || (!showQuickDetails && !quickSheetOpen))
        chromeBounds.wideInspector = metrics.wide
        chromeBounds.showQuickDetails = showQuickDetails
        chromeBounds.rulerCollapsed = rulerCollapsed
        chromeBounds.horizontalRulerVisible = rulerVisible && isHorizontalTimeline
        chromeBounds.verticalRulerVisible = rulerVisible && !isHorizontalTimeline
        chromeBounds.rightEdgeReservePx =
            if (headerCollapsed || (rulerVisible && rulerCollapsed)) pullTabReservePx else 0f
    }
}

private class CanvasPanelContext(
    val screen: WorkspaceScreen,
    val workspaceId: String,
    val canvas: CanvasInfo,
    val controller: WorkspaceController,
    val metrics: CanvasChromeMetrics,
    val menuActions: CanvasMenuCallbacks,
) {
    fun withTimelineDetail(openDetail: (() -> Unit)?): CanvasPanelContext =
        if (openDetail == null) this
        else
            CanvasPanelContext(
                screen,
                workspaceId,
                canvas,
                controller,
                metrics,
                CanvasMenuCallbacks(
                    menuActions.dialog,
                    menuActions.compactHeader,
                    menuActions.shortLandscape,
                    openDetail,
                ),
            )
}

@Composable
private fun rememberCanvasPanelState(
    workspaceId: String,
    canvasId: String,
    density: Float,
): CanvasPanelState {
    val visit = LocalTimelineVisit.current
    val viewport = LocalViewportStore.current.getOrCreate(workspaceId, canvasId, density)
    var savedHeader by rememberSaveable(workspaceId, canvasId, "header") { mutableStateOf(false) }
    var savedRuler by rememberSaveable(workspaceId, canvasId, "ruler") { mutableStateOf(false) }
    val state =
        remember(workspaceId, canvasId, viewport, visit) {
            CanvasPanelState(
                viewport = viewport,
                chromeBounds = CanvasChromeBounds(),
                initialHeaderCollapsed = savedHeader,
                initialRulerCollapsed = savedRuler,
                visit = visit,
            )
        }
    LaunchedEffect(state.headerCollapsed) { savedHeader = state.headerCollapsed }
    LaunchedEffect(state.rulerCollapsed) { savedRuler = state.rulerCollapsed }
    return state
}

@Composable
fun CanvasPanel(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.single { it.id == scene.canvas }
    val density = LocalDensity.current.density
    val state = rememberCanvasPanelState(scene.workspace, canvas.id, density)
    val pullTabReservePx = with(LocalDensity.current) { COLLAPSED_PULL_TAB_WIDTH.toPx() }
    BoxWithConstraints(
        Modifier.fillMaxSize().onGloballyPositioned { state.chromeBounds.rootCoords = it }
    ) {
        val wide = maxWidth >= TABLET_INSPECTOR_BREAKPOINT
        val metrics =
            CanvasChromeMetrics(
                wide = wide,
                compactHeader = maxWidth < COMPACT_HEADER_BREAKPOINT,
                shortLandscape = wide && maxHeight < SHORT_LANDSCAPE_HEIGHT,
                splitTopRow = maxWidth >= WIDE_TOP_ROW_BREAKPOINT,
                maxHeight = maxHeight,
            )
        val callbacks = CanvasMenuCallbacks(dialog, metrics.compactHeader, metrics.shortLandscape)
        CanvasPanelBody(
            CanvasPanelContext(screen, scene.workspace, canvas, controller, metrics, callbacks),
            state,
            pullTabReservePx,
        )
    }
}

@Composable
private fun BoxScope.CanvasPanelBody(
    context: CanvasPanelContext,
    state: CanvasPanelState,
    pullTabReservePx: Float,
) {
    val screen = context.screen
    val quickSheetOpen = screen.isQuickEditSheet()
    val showQuickDetails =
        !quickSheetOpen &&
            screen.selectedNode != null &&
            screen.activeTool in listOf(null, CanvasTool.RESIZE, CanvasTool.BROWSE)
    state.syncChrome(
        context.metrics,
        context.canvas,
        showQuickDetails,
        quickSheetOpen,
        pullTabReservePx,
    )
    val controller = context.controller
    val direction = context.canvas.direction
    var currentDay by remember(controller) { mutableStateOf(controller.currentDay()) }
    MidnightDayObserver(controller, context.canvas, screen, state.viewport, currentDay) {
        currentDay = it
    }
    val axisProjection =
        rememberMultitrackProjection(
            screen.scene,
            context.canvas.narrative,
            direction,
            state.viewport,
            currentDay,
        )
    LaunchedEffect(quickSheetOpen) {
        if (quickSheetOpen) {
            state.chromeBounds.bottomOverlayTopPx = 0f
            state.chromeBounds.bottomOverlayLeftPx = 0f
        }
    }
    val streamTrackId = state.activeStreamTrackId
    if (context.canvas.narrative == Narrative.TIMELINE && streamTrackId != null) {
        CanvasTrackStreamHost(context, state, streamTrackId, quickSheetOpen)
        return
    }
    CanvasBoardAndRuler(
        context,
        state,
        showQuickDetails,
        quickSheetOpen,
        currentDay,
        axisProjection,
    )
    CanvasOverlayChrome(
        context,
        state,
        showQuickDetails,
        quickSheetOpen,
        currentDay,
        axisProjection,
    )
}

@Composable
private fun BoxScope.CanvasTrackStreamHost(
    context: CanvasPanelContext,
    state: CanvasPanelState,
    streamTrackId: String,
    quickSheetOpen: Boolean,
) {
    val screen = context.screen
    val controller = context.controller
    TrackStreamPanel(
        screen = screen,
        canvas = context.canvas,
        requestedTrackId = streamTrackId.ifEmpty { null },
        maxHeight = context.metrics.maxHeight,
        controller = controller,
        actions =
            TrackStreamHostActions(
                onSelectTrack = { nextTrack -> state.activeStreamTrackId = nextTrack },
                onCloseToCanvas = { state.activeStreamTrackId = null },
                onFocusInCanvas = { nodeId ->
                    state.activeStreamTrackId = null
                    controller.selectNode(nodeId)
                    state.requestFocus(context.workspaceId, context.canvas.id, nodeId)
                },
                onRequestAppointmentToggle = { node, title ->
                    state.requestAppointment(
                        screen,
                        context.workspaceId,
                        context.canvas.id,
                        node,
                        title,
                    )
                },
            ),
    )
    if (screen.interaction.datePoint != null) {
        CreationDateDialog(screen.scene, screen.interaction, controller)
    }
    if (screen.creationFailure != null) {
        Box(
            Modifier.align(Alignment.TopCenter)
                .padding(horizontal = AppSpace.medium, vertical = AppSpace.small)
        ) {
            CreationFailureCard(screen, controller)
        }
    }
    if (quickSheetOpen) {
        QuickEditSheetOverlay(
            screen = screen,
            controller = controller,
            maxSheetHeight = context.metrics.maxHeight * QUICK_SHEET_MAX_HEIGHT_FRACTION,
            onDiscardConfirmed = controller::closeQuickEdit,
        )
    }
    AppointmentToggleDialog(state.pendingAppointment, screen, controller) {
        state.pendingAppointment = null
    }
}

@Composable
private fun BoxScope.CanvasBoardAndRuler(
    context: CanvasPanelContext,
    state: CanvasPanelState,
    showQuickDetails: Boolean,
    quickSheetOpen: Boolean,
    currentDay: LocalDate,
    axisProjection: TimelineCanvasProjection?,
) {
    val hooks =
        state.buildInteractionHooks(context, LocalContext.current, LocalCanvasMotion.current)
    GraphBoard(
        context.screen,
        context.canvas.narrative,
        context.controller,
        Modifier.fillMaxSize(),
        state.viewport,
        hooks,
        currentDay,
        axisProjection,
    )
    if (context.canvas.direction == null) {
        TimelineRulerOverlay(
            context.screen,
            context.canvas.direction,
            state.viewport,
            context.controller,
            showQuickDetails || quickSheetOpen,
            RulerCollapseHost(
                collapsed = state.rulerCollapsed,
                boardWidthPx = state.chromeBounds.boardSize.width,
                onCollapse = { state.rulerCollapsed = true },
                onExpand = { state.rulerCollapsed = false },
                onMeasureBounds = state::recordRulerBounds,
            ),
        )
    }
}

@Composable
private fun BoxScope.CanvasOverlayChrome(
    context: CanvasPanelContext,
    state: CanvasPanelState,
    showQuickDetails: Boolean,
    quickSheetOpen: Boolean,
    currentDay: LocalDate,
    axisProjection: TimelineCanvasProjection?,
) {
    val appContext = LocalContext.current
    val openDetail: (() -> Unit)? =
        if (context.canvas.narrative == Narrative.TIMELINE) {
            { state.openTimelineDetailFromBoard(appContext, context, axisProjection) }
        } else null
    CanvasTopChrome(context.withTimelineDetail(openDetail), state)
    ContextualFloatingCapsuleHost(context.screen, context.controller, state.viewport)
    CanvasBottomOverlay(
        context.metrics,
        context.screen,
        context.controller,
        context.menuActions.dialog,
        BottomOverlayHost(
            viewport = state.viewport,
            showQuickDetails = showQuickDetails,
            quickSheetOpen = quickSheetOpen,
            currentDay = currentDay,
            axisProjection = axisProjection,
            chromeBounds = state.chromeBounds,
            onBottomMeasured = { coords ->
                state.chromeBounds.measureLocalBounds(coords)?.let { rect ->
                    state.chromeBounds.bottomOverlayTopPx = rect.top
                    state.chromeBounds.bottomOverlayLeftPx = rect.left
                }
            },
            onRequestAppointmentToggle = { node, title ->
                state.requestAppointment(
                    context.screen,
                    context.workspaceId,
                    context.canvas.id,
                    node,
                    title,
                )
            },
            onOpenTimelineDetail = openDetail,
        ),
    )
    if (quickSheetOpen) {
        QuickEditSheetOverlay(
            screen = context.screen,
            controller = context.controller,
            maxSheetHeight = context.metrics.maxHeight * QUICK_SHEET_MAX_HEIGHT_FRACTION,
            onDiscardConfirmed = context.controller::closeQuickEdit,
        )
    }
    AppointmentToggleDialog(state.pendingAppointment, context.screen, context.controller) {
        state.pendingAppointment = null
    }
}

@Composable
private fun BoxScope.CanvasTopChrome(context: CanvasPanelContext, state: CanvasPanelState) {
    CanvasTopOverlay(
        screen = context.screen,
        narrative = context.canvas.narrative,
        controller = context.controller,
        showChains = state.showChains,
        onToggleChains = { state.showChains = !state.showChains },
        menuActions = context.menuActions,
        metrics = context.metrics,
        host =
            TopOverlayHost(
                headerCollapsed = false,
                headerDragPx = 0f,
                onHeaderDrag = {},
                onCollapseHeader = {},
                onChromeMeasured = { coords ->
                    state.chromeBounds.measureLocalBounds(coords)?.let {
                        state.chromeBounds.topChromeBottomPx = it.bottom
                    }
                },
                onNodeSelected = { id ->
                    state.requestFocus(context.workspaceId, context.canvas.id, id)
                },
            ),
    )
}

@Composable
private fun BoxScope.CanvasTopOverlay(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
    metrics: CanvasChromeMetrics,
    host: TopOverlayHost,
) {
    val scene = screen.scene ?: return
    val showBreadcrumbs = scene.breadcrumbs.size > 1 || metrics.shortLandscape
    val dockMaxHeight =
        (metrics.maxHeight * DOCK_MAX_HEIGHT_FRACTION).coerceAtLeast(MIN_DOCK_HEIGHT)
    Column(
        Modifier.align(Alignment.TopCenter)
            .fillMaxWidth()
            .onGloballyPositioned(host.onChromeMeasured)
            .padding(horizontal = AppSpace.small, vertical = AppSpace.tiny),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        CanvasTopHeaderAndToolbar(
            screen = screen,
            narrative = narrative,
            controller = controller,
            showChains = showChains,
            onToggleChains = onToggleChains,
            menuActions = menuActions,
            showBreadcrumbs = showBreadcrumbs,
        )
        CanvasStatusBanners(screen, controller)
        CanvasToolActions(screen, controller, menuActions.dialog, host.onNodeSelected)
        if (showChains && !screen.viewing) {
            TimelineChainOverlay(scene, screen.busy, controller, dockMaxHeight) { onToggleChains() }
        }
        FloatingTagCloudDock(screen, controller, dockMaxHeight)
    }
}

@Composable
private fun CanvasTopHeaderAndToolbar(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
    showBreadcrumbs: Boolean,
) {
    val scene = screen.scene ?: return
    val placementMode =
        LocalThemePaletteController.current?.contextPlacement
            ?: ContextToolbarPlacement.NEAR_SELECTION
    val useTopContextBar = placementMode == ContextToolbarPlacement.TOP
    val association = screen.selectedAssociation()
    if (useTopContextBar && association != null && screen.activeTool == null)
        AssociationToolbar(association, screen, controller)
    else if (
        useTopContextBar && screen.activeTool == null && screen.interaction.boxSelection != null
    )
        DeleteToolControls(screen, controller)
    else if (screen.viewing)
        CanvasViewingBar(screen, controller, showChains, onToggleChains, menuActions)
    else
        UnifiedCanvasTopBar(
            screen = screen,
            narrative = narrative,
            controller = controller,
            showChains = showChains,
            onToggleChains = onToggleChains,
            menuActions = menuActions,
        )
    val subToolsExpanded = hasSubTools(screen.activeTool) && !screen.viewing
    val currentCanvas = scene.canvases.firstOrNull { it.id == scene.canvas }
    if (currentCanvas != null) {
        CanvasQuickSwitchBar(
            screen = screen,
            currentCanvas = currentCanvas,
            wide = !menuActions.compactHeader,
            subToolsExpanded = subToolsExpanded,
            controller = controller,
            onOpenTimelineDetail = menuActions.onOpenTimelineDetail,
        )
    }
    AnimatedVisibility(
        visible = showBreadcrumbs && !subToolsExpanded,
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        CanvasBreadcrumbsBar(scene, screen.busy, controller)
    }
}

@Composable
private fun BoxScope.CanvasBottomOverlay(
    metrics: CanvasChromeMetrics,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    dialog: (DialogRequest) -> Unit,
    host: BottomOverlayHost,
) {
    val maxQuickHeight =
        if (metrics.wide)
            (metrics.maxHeight - TOP_CHROME_RESERVE).coerceAtLeast(MIN_INSPECTOR_HEIGHT)
        else (metrics.maxHeight * PORTRAIT_INSPECTOR_FRACTION).coerceAtLeast(MIN_INSPECTOR_HEIGHT)
    CanvasQuickDetailsOverlay(
        host.showQuickDetails,
        metrics.wide,
        metrics.shortLandscape,
        maxQuickHeight,
        TABLET_INSPECTOR_MAX_WIDTH,
        screen,
        controller,
        dialog,
        host.onBottomMeasured,
        host.onRequestAppointmentToggle,
    )
    if (!host.showQuickDetails && !host.quickSheetOpen) {
        Column(
            Modifier.align(Alignment.BottomCenter)
                .padding(
                    bottom = RADAR_SIZE + RADAR_DOCK_PAD + AppSpace.medium * 2,
                    start = AppSpace.small,
                    end = AppSpace.small,
                ),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            if (screen.activeTool == CanvasTool.LINK) {
                screen.selectedAssociation()?.let { AssociationToolbar(it, screen, controller) }
            }
            RelationPresetStrip(screen, controller)
        }
        ViewportRadarDock(
            viewport = host.viewport,
            screen = screen,
            axisProjection = host.axisProjection,
            chromeBounds = host.chromeBounds,
            controller = controller,
            dialog = dialog,
            modifier = Modifier.onGloballyPositioned(host.onBottomMeasured),
            onOpenTimelineDetail = host.onOpenTimelineDetail,
        )
    }
}
