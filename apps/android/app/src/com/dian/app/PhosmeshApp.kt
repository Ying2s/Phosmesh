package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.FailureKind
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceScreen
import com.dian.model.closeEditor
import com.dian.model.closeQuickEdit
import com.dian.model.currentDay
import com.dian.model.isFullScreenEditor
import com.dian.model.isQuickEditSheet
import com.dian.model.navigate
import com.dian.model.openDraftRecovery
import com.dian.model.previewCanvasDeletion
import com.dian.model.refresh
import java.io.File
import kotlinx.coroutines.delay

@Composable private fun rememberAppNavigation(): AppNavigation = remember { AppNavigation() }

@Composable
internal fun PhosmeshApp(
    captures: CaptureQueue,
    controller: WorkspaceController,
    startup: WorkspaceStartupCoordinator,
    audioPlayer: SingleAudioPlayer,
    audioRecorder: MediaAudioRecorder,
    rulerFeedback: RulerFeedbackCoordinator,
    canvasMotion: CanvasMotionCoordinator,
    resolveAssetFile: (String) -> File?,
) {
    val screen by controller.state.collectAsStateWithLifecycle()
    val navigation = rememberAppNavigation()
    LaunchedEffect(screen.editor?.token) {
        if (navigation.lastDetailSaveAttempt?.token != screen.editor?.token) {
            navigation.lastDetailSaveAttempt = null
        }
    }
    val viewportStore = rememberSaveable(saver = boardViewportStoreSaver()) { BoardViewportStore() }
    val pick =
        rememberWorkspacePicker(controller, navigation, startup::markManualWorkspaceSelection)
    val homeActions = rememberWorkspaceHomeActions(controller, startup, screen, pick.open)
    val mediaHost =
        rememberAppMediaHost(controller, audioPlayer, audioRecorder, resolveAssetFile) { message ->
            navigation.dialog = DialogRequest.Error(message)
        }
    val workspaceKey = screen.scene?.workspace ?: screen.treeUri
    LaunchedEffect(workspaceKey) { mediaHost.videoCache.syncWorkspace(workspaceKey) }
    LaunchedEffect(screen.notice) {
        if (screen.notice == "视频引用已更新为新文件") mediaHost.videoCache.invalidateAll()
    }
    SyncDraftCanvasContextEffect(screen)
    PhosmeshBackgroundLifecycle(controller, rulerFeedback, mediaHost, canvasMotion)
    val drawer = rememberWorkspaceDrawerState()
    val badgeAnchor = rememberPhosmeshBadgeAnchor()
    val accentStore = rememberCanvasAccentStore(LocalContext.current)
    SyncCanvasAccentEffect(screen.scene, accentStore)
    BackHandler(navigation.canGoBack(screen)) { navigation.back(screen, controller) }
    PhosmeshTheme {
        CompositionLocalProvider(
            LocalMediaHost provides mediaHost,
            LocalRulerFeedback provides rulerFeedback,
            LocalCanvasMotion provides canvasMotion,
            LocalViewportStore provides viewportStore,
            LocalTimelineVisit provides rememberTimelineVisit(screen.scene),
            LocalWorkspaceDrawerState provides drawer,
            LocalPhosmeshBadgeAnchor provides badgeAnchor,
            LocalCanvasAccentStore provides accentStore,
        ) {
            CaptureEntry(captures, controller, screen)
            PhosmeshWorkspaceShell(
                screen,
                controller,
                navigation,
                homeActions,
                pick,
                mediaHost,
                drawer,
            )
        }
    }
}

@Composable
private fun PhosmeshWorkspaceShell(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    navigation: AppNavigation,
    homeActions: WorkspaceHomeActions,
    pick: WorkspacePickers,
    mediaHost: AppMediaHost,
    drawer: WorkspaceDrawerState,
) {
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Box(Modifier.fillMaxSize()) {
            Box(
                Modifier.fillMaxSize()
                    .workspaceDrawerBackground(drawer.open, drawer.canvasOpen(screen.scene))
            ) {
                FoldSafeWorkspace {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                        val headerVisible = showAppHeader(screen)
                        if (headerVisible) AppHeader(screen, pick)
                        WorkspaceProgress(screen.busy)
                        AppMessages(screen, controller)
                        DraftRecoveryBanner(screen, controller)
                        ActiveAudioPlayerBar(mediaHost)
                        AppWorkspace(screen, controller, navigation, homeActions)
                    }
                }
            }
            BlurDrawerOverlay(drawer, screen, controller, pick.open)
            CanvasBlurDrawerOverlay(drawer, screen, controller)
            LocalPhosmeshBadgeAnchor.current?.let { PhosmeshLaunchOverlay(it) }
        }
        AppDialogs(screen, controller, navigation)
        DiaryChoiceDialog(screen, controller)
        DraftRecoveryPanel(screen, controller)
        MediaImageViewerOverlay(mediaHost)
        LocalVideoDialog(mediaHost, screen)
        MediaVideoRebindDialog(mediaHost)
        QuickMediaCreationDialogs(screen, mediaHost)
    }
}

private val HEADER_WIDE_BREAKPOINT = 600.dp
private val HEADER_MAX_WIDTH = 960.dp
private val HEADER_ACTION_PADDING = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
private const val DRAFT_BANNER_BORDER_ALPHA = 0.6f
private const val WORKSPACE_PROGRESS_DELAY_MS = 180L

@Composable
private fun AppHeader(screen: WorkspaceScreen, pick: WorkspacePickers) {
    val needsGrant =
        screen.scene != null &&
            (screen.reauthorizationNeeded || screen.error?.kind == FailureKind.STORAGE)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val wide = maxWidth >= HEADER_WIDE_BREAKPOINT
        val horizontalPad = if (wide) AppSpace.large else AppSpace.medium
        Row(
            Modifier.widthIn(max = HEADER_MAX_WIDTH)
                .fillMaxWidth()
                .padding(horizontal = horizontalPad, vertical = AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            WorkspaceMenu()
            if (needsGrant) ReauthorizeDirectory(screen.busy, pick.grant)
        }
    }
}

@Composable
private fun ReauthorizeDirectory(busy: Boolean, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        enabled = !busy,
        contentPadding = HEADER_ACTION_PADDING,
        colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
    ) {
        Icon(AppIcons.Warning, null, Modifier.size(16.dp))
        Spacer(Modifier.width(AppSpace.tiny))
        Text("重新授权目录")
    }
}

private data class AppMessage(
    val notice: String?,
    val error: WorkspaceFailure?,
    val useTicker: Boolean,
)

@Composable
private fun AppMessages(screen: WorkspaceScreen, controller: WorkspaceController) {
    val current =
        if (screen.notice == null && screen.error == null) null
        else
            AppMessage(screen.notice, screen.error, !screen.recycleOverlay && screen.review == null)
    var lastMessage by remember { mutableStateOf<AppMessage?>(null) }
    if (current != null) SideEffect { lastMessage = current }
    AnimatedVisibility(
        visible = current != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        val displayed = current ?: lastMessage ?: return@AnimatedVisibility
        val dismiss = {
            val state = controller.state.value
            if (state.notice == displayed.notice && state.error == displayed.error) {
                controller.dismissMessage()
            }
        }
        if (displayed.error == null && displayed.notice != null && displayed.useTicker) {
            SubwayLedNoticeBanner(displayed.notice, dismiss)
        } else {
            AppErrorBanner(displayed.notice, displayed.error, dismiss)
        }
    }
}

@Composable
private fun DraftRecoveryBanner(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (screen.draftCandidates.isEmpty()) return
    Surface(
        modifier =
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        border =
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.tertiary.copy(alpha = DRAFT_BANNER_BORDER_ALPHA),
            ),
    ) {
        FlowRow(
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Icon(AppIcons.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                Text("有未同步的本地编辑副本", style = MaterialTheme.typography.bodyMedium)
            }
            TextButton(onClick = controller::openDraftRecovery, enabled = !screen.busy) {
                Text("发现 ${screen.draftCandidates.size} 份未保存编辑 · 查看草稿")
            }
        }
    }
}

@Composable
internal fun AppContent(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    navigation: AppNavigation,
    homeActions: WorkspaceHomeActions,
) {
    val scene = screen.scene
    when {
        screen.orphanReview != null -> OrphanMediaPanel(screen, controller)
        screen.backupOpen -> BackupPanel(screen, controller, homeActions.markManualOpen)
        screen.recycleReview != null -> RecycleConflictPanel(screen, controller)
        screen.review != null -> ConflictPanel(screen, controller)
        screen.searchOpen -> TagSearchPanel(screen, controller) { navigation.dialog = it }
        screen.recycleAction != null -> RecycleActionPanel(screen, controller)
        screen.trash != null -> TrashPanel(screen, controller)
        screen.isFullScreenEditor() -> DetailPanel(screen, controller, navigation)
        scene == null -> UnattachedWorkspaceContent(screen.busy, homeActions)
        scene.canvas == null ->
            CanvasList(
                scene,
                screen.busy,
                HomeCallbacks(
                    navigate = controller::navigate,
                    delete = controller::previewCanvasDeletion,
                    create = { navigation.dialog = DialogRequest.Canvas(null) },
                    refresh = controller::refresh,
                    upgradeMultitrack = { navigation.dialog = DialogRequest.MultitrackUpgrade },
                    recordToday = { triggerTodayEntry(controller) { navigation.dialog = it } },
                    todayLabel = controller.currentDay().toString(),
                ),
            )
        else ->
            CanvasEntranceTransition(key = "${scene.workspace}|${scene.canvas}") {
                CanvasPanel(screen, controller) { navigation.dialog = it }
            }
    }
}

@Composable
private fun AppDialogs(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    navigation: AppNavigation,
) {
    screen.canvasDeletion?.let { CanvasDeletionDialog(it, screen.busy, controller) }
    navigation.dialog?.let { WorkspaceDialog(it, screen, controller) { navigation.dialog = null } }
    if (navigation.discard)
        AlertDialog(
            onDismissRequest = { navigation.discard = false },
            title = { Text("放弃未保存修改？") },
            text = { Text("已保存的 Markdown 保持原样。当前草稿将关闭。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        navigation.discard = false
                        if (screen.isQuickEditSheet()) controller.closeQuickEdit()
                        else controller.closeEditor()
                    }
                ) {
                    Text("放弃草稿")
                }
            },
            dismissButton = {
                TextButton(onClick = { navigation.discard = false }) { Text("继续编辑") }
            },
        )
}

private fun showAppHeader(screen: WorkspaceScreen): Boolean {
    if (
        screen.scene != null &&
            (screen.reauthorizationNeeded || screen.error?.kind == FailureKind.STORAGE)
    )
        return true
    val overlay =
        screen.recycleOverlay ||
            screen.backupOpen ||
            screen.searchOpen ||
            screen.orphanReview != null
    return screen.scene?.canvas == null && !screen.isFullScreenEditor() && !overlay
}

@Composable
private fun WorkspaceProgress(busy: Boolean) {
    var visible by remember { mutableStateOf(false) }
    LaunchedEffect(busy) {
        if (busy) delay(WORKSPACE_PROGRESS_DELAY_MS)
        visible = busy
    }
    Box(Modifier.fillMaxWidth().height(2.dp)) {
        if (visible && busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}
