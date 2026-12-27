package com.dian.app

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.Narrative
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.arrangeCanvas
import com.dian.model.cancelCanvasAction
import com.dian.model.navigate
import com.dian.model.openBackup
import com.dian.model.openTagCloud
import com.dian.model.openTrash
import com.dian.model.recover
import com.dian.model.refresh

private const val CANVAS_LEGACY_SCHEMA = 2
private const val CANVAS_MULTITRACK_SCHEMA = 3
private val CANVAS_DRAWER_BTN_PAD = 10.dp
private val CANVAS_DRAWER_BTN_ICON = 18.dp

@Composable
internal fun CanvasBlurDrawerOverlay(
    drawer: WorkspaceDrawerState,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
) {
    val payload = drawer.canvasOverlay
    val scene = screen.scene
    val canvas = scene?.canvases?.find { it.id == scene.canvas }
    val visible = payload?.belongsTo(scene) == true && canvas != null
    val close = { drawer.canvasOverlay = null }
    LaunchedEffect(payload, visible) {
        if (payload != null && !visible && drawer.canvasOverlay === payload) close()
    }
    BackHandler(enabled = visible, onBack = close)
    AnimatedVisibility(visible = visible, enter = fadeIn(), exit = fadeOut()) {
        if (!visible) return@AnimatedVisibility
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = SCRIM_ALPHA_FALLBACK))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = close,
                )
                .safeDrawingPadding()
                .padding(horizontal = AppSpace.large, vertical = AppSpace.medium)
        ) {
            Column(
                Modifier.widthIn(max = DRAWER_MAX_WIDTH).fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                CanvasDrawerHeader(
                    canvas.title,
                    !screen.busy,
                    {
                        close()
                        controller.navigate(null)
                    },
                    close,
                )
                if (screen.viewing) ViewingDrawer(screen, controller, payload, close)
                else CanvasDrawerScrollBody(scene, canvas, screen.busy, controller, payload, close)
            }
        }
    }
}

@Composable
private fun CanvasDrawerHeader(
    title: String,
    canNavigateBack: Boolean,
    onBackToAll: () -> Unit,
    onClose: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            modifier = Modifier.weight(1f),
        ) {
            Surface(
                onClick = onBackToAll,
                enabled = canNavigateBack,
                shape = CircleShape,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                modifier = Modifier.semantics { contentDescription = "返回全部画布" },
            ) {
                Icon(
                    AppIcons.Back,
                    contentDescription = null,
                    modifier = Modifier.padding(CANVAS_DRAWER_BTN_PAD).size(CANVAS_DRAWER_BTN_ICON),
                )
            }
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Surface(
            onClick = onClose,
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Icon(
                AppIcons.Close,
                contentDescription = "收起菜单",
                modifier = Modifier.padding(CANVAS_DRAWER_BTN_PAD).size(CANVAS_DRAWER_BTN_ICON),
            )
        }
    }
}

@Composable
private fun CanvasDrawerScrollBody(
    scene: Scene,
    canvas: CanvasInfo,
    busy: Boolean,
    controller: WorkspaceController,
    payload: CanvasBlurDrawerPayload,
    close: () -> Unit,
) {
    val motion = LocalCanvasMotion.current
    val runAction: (() -> Unit) -> Unit = { action ->
        close()
        controller.cancelCanvasAction()
        motion.disarmIntents()
        action()
    }
    Column(
        Modifier.fillMaxWidth()
            .drawerVerticalFadeMask()
            .verticalScroll(rememberScrollState())
            .padding(vertical = AppSpace.medium)
    ) {
        val context = androidx.compose.ui.platform.LocalContext.current
        BlurDrawerRow("查看模式", CanvasIcons.Browse, !busy) {
            close()
            controller.switchViewing(context)
        }
        CanvasDrawerPinnedItems(scene, canvas, busy, controller, payload, runAction)
        Spacer(Modifier.height(AppSpace.small))
        CanvasDrawerGroups(scene, canvas, busy, controller, payload, motion, runAction)
    }
}

@Composable
private fun CanvasDrawerPinnedItems(
    scene: Scene,
    canvas: CanvasInfo,
    busy: Boolean,
    controller: WorkspaceController,
    payload: CanvasBlurDrawerPayload,
    runAction: (() -> Unit) -> Unit,
) {
    BlurDrawerRow("画布改名", AppIcons.Edit, !busy) {
        runAction { payload.menuActions.dialog(DialogRequest.Rename(canvas)) }
    }
    BlurDrawerRow("回收站", AppIcons.Trash, !busy) { runAction(controller::openTrash) }
    if (canvas.narrative == Narrative.TIMELINE) {
        payload.menuActions.onOpenTimelineDetail?.let { openDetail ->
            BlurDrawerRow(
                label = "时间线详情页",
                icon = AppIcons.Timeline,
                enabled = !busy,
                customGlyph = CustomGlyph.TIMELINE_DETAIL,
            ) {
                runAction(openDetail)
            }
        }
        if ((scene.graphSchema ?: 1) >= CANVAS_MULTITRACK_SCHEMA) {
            BlurDrawerRow("轨道与方向", AppIcons.Timeline, !busy) {
                runAction { payload.menuActions.dialog(DialogRequest.MultitrackSettings) }
            }
        }
        if (canvas.direction == null) {
            val label = if (payload.showChains) "收起时间链" else "时间链"
            BlurDrawerRow(label, AppIcons.Timeline, !busy) { runAction(payload.onToggleChains) }
        }
        if (scene.graphSchema == CANVAS_LEGACY_SCHEMA) {
            BlurDrawerRow("升级多轨时间线", AppIcons.Timeline, !busy) {
                runAction { payload.menuActions.dialog(DialogRequest.MultitrackUpgrade) }
            }
        }
    }
}

@Composable
private fun CanvasDrawerGroups(
    scene: Scene,
    canvas: CanvasInfo,
    busy: Boolean,
    controller: WorkspaceController,
    payload: CanvasBlurDrawerPayload,
    motion: CanvasMotionCoordinator,
    runAction: (() -> Unit) -> Unit,
) {
    ExpandableDrawerSection("画布操作", AppIcons.Mindmap) {
        BlurDrawerRow("标签云", AppIcons.Tag, !busy) { runAction(controller::openTagCloud) }
        if (canvas.narrative == Narrative.MINDMAP) {
            BlurDrawerRow("自动整理", CanvasIcons.Arrange, !busy) {
                runAction {
                    motion.extras.armArrange(scene)
                    controller.arrangeCanvas()
                }
            }
        }
        BlurDrawerRow("引用已有", CanvasIcons.ReferenceNode, !busy) {
            runAction { payload.menuActions.dialog(DialogRequest.Module(null, true)) }
        }
    }
    ExpandableDrawerSection("数据维护", AppIcons.Backup) {
        BlurDrawerRow("刷新", AppIcons.Refresh, !busy) { runAction(controller::refresh) }
        BlurDrawerRow("备份/恢复", AppIcons.Backup, !busy) { runAction(controller::openBackup) }
        BlurDrawerRow("恢复检查", AppIcons.Recovery, !busy) { runAction { controller.recover() } }
    }
    FloatingDiaryPreference()
    ExpandableDrawerSection("外观与体验", AppIcons.Palette) {
        DrawerVisualPreferencesSection()
        val feedbackLabel = if (canvas.narrative == Narrative.TIMELINE) "触感与标尺音效" else "触感反馈"
        BlurDrawerRow(feedbackLabel, AppIcons.Check, !busy) {
            runAction { payload.menuActions.dialog(DialogRequest.RulerFeedbackSettings) }
        }
    }
}
