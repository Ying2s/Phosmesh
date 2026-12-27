package com.dian.app

import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dian.model.Scene
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.isFullScreenEditor
import com.dian.model.openBackup
import com.dian.model.openTagResults
import com.dian.model.openTrash
import com.dian.model.recover
import com.dian.model.reviewOrphanAssets

internal const val SCRIM_ALPHA_BLUR = 0.62f
internal const val SCRIM_ALPHA_FALLBACK = 0.88f
private const val DISABLED_ITEM_ALPHA = 0.38f
private const val FADE_EDGE_TOP = 0.08f
private const val FADE_EDGE_BOTTOM = 0.92f
private const val CHEVRON_EXPANDED_DEG = 90f
private val BLUR_MAX_RADIUS = 22.dp
internal val DRAWER_MAX_WIDTH = 420.dp
private val DRAWER_ICON_SIZE = 22.dp
private val DRAWER_CHEVRON_SIZE = 18.dp
private val DRAWER_BADGE_SIZE = 44.dp
private val DRAWER_ITEM_VERT_PAD = 14.dp
private val DRAWER_SUB_INDENT = 20.dp
private val DRAWER_SECTION_GAP = 20.dp

internal class CanvasBlurDrawerPayload(
    val workspace: String,
    val canvas: String,
    val showChains: Boolean,
    val onToggleChains: () -> Unit,
    val menuActions: CanvasMenuCallbacks,
) {
    fun belongsTo(scene: Scene?): Boolean = scene?.workspace == workspace && scene.canvas == canvas
}

@Stable
internal class WorkspaceDrawerState {
    var open by mutableStateOf(false)
    var canvasOverlay by mutableStateOf<CanvasBlurDrawerPayload?>(null)

    fun canvasOpen(scene: Scene?): Boolean = canvasOverlay?.belongsTo(scene) == true
}

internal val LocalWorkspaceDrawerState = compositionLocalOf<WorkspaceDrawerState?> { null }

@Composable
internal fun rememberWorkspaceDrawerState(): WorkspaceDrawerState = remember {
    WorkspaceDrawerState()
}

@Composable
internal fun Modifier.workspaceDrawerBackground(homeOpen: Boolean, canvasOpen: Boolean): Modifier {
    val radius: Dp by
        animateDpAsState(
            targetValue = if (homeOpen) BLUR_MAX_RADIUS else 0.dp,
            animationSpec =
                spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            label = "drawerDepthBlur",
        )
    val background =
        if (homeOpen || canvasOpen) clearAndSetSemantics { hideFromAccessibility() } else this
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && radius > 0.dp) {
        background.blur(radius)
    } else {
        background
    }
}

internal fun Modifier.drawerVerticalFadeMask(): Modifier =
    graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen).drawWithContent {
        drawContent()
        drawRect(
            brush =
                Brush.verticalGradient(
                    0f to Color.Transparent,
                    FADE_EDGE_TOP to Color.Black,
                    FADE_EDGE_BOTTOM to Color.Black,
                    1f to Color.Transparent,
                ),
            blendMode = BlendMode.DstIn,
        )
    }

@Composable
internal fun BlurDrawerOverlay(
    drawer: WorkspaceDrawerState,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    openWorkspace: (Boolean) -> Unit,
) {
    val close = { drawer.open = false }
    BackHandler(enabled = drawer.open, onBack = close)
    AnimatedVisibility(visible = drawer.open, enter = fadeIn(), exit = fadeOut()) {
        val scrimAlpha =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) SCRIM_ALPHA_BLUR
            else SCRIM_ALPHA_FALLBACK
        Box(
            Modifier.fillMaxSize()
                .background(MaterialTheme.colorScheme.surface.copy(alpha = scrimAlpha))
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
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PhosmeshLiveBadge(
                        contentDesc = "关闭菜单",
                        modifier =
                            Modifier.size(DRAWER_BADGE_SIZE)
                                .clip(CircleShape)
                                .clickable(onClick = close),
                        enableIdleSweep = false,
                    )
                    Surface(
                        onClick = close,
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Icon(
                            AppIcons.Close,
                            contentDescription = "收起菜单",
                            modifier = Modifier.padding(10.dp).size(18.dp),
                        )
                    }
                }
                DrawerMenuScrollList(screen, controller, openWorkspace, close)
            }
        }
    }
}

@Composable
private fun DrawerMenuScrollList(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    openWorkspace: (Boolean) -> Unit,
    close: () -> Unit,
) {
    Column(
        Modifier.fillMaxWidth()
            .drawerVerticalFadeMask()
            .verticalScroll(rememberScrollState())
            .padding(vertical = AppSpace.large)
    ) {
        DrawerPrimaryItems(screen, controller, close)
        Spacer(Modifier.height(DRAWER_SECTION_GAP))
        DrawerWorkspaceItems(canSwitchWorkspace(screen), openWorkspace, close)
    }
}

@Composable
private fun DrawerPrimaryItems(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    val scene = screen.scene
    val onHome =
        scene?.canvas == null &&
            !screen.backupOpen &&
            !screen.searchOpen &&
            !screen.recycleOverlay &&
            !screen.isFullScreenEditor() &&
            screen.orphanReview == null &&
            screen.review == null
    val canManage = !screen.busy && !screen.dirty
    val canManageRecycle = canManage && !screen.recyclePending
    FloatingDiaryPreference()
    ExpandableDrawerSection(title = "外观与体验", icon = AppIcons.Palette) {
        DrawerVisualPreferencesSection()
    }
    if (onHome && scene != null) {
        BlurDrawerRow("标签与正文检索", AppIcons.Search, !screen.busy) {
            close()
            controller.openTagResults()
        }
    }
    BlurDrawerRow("备份/恢复", AppIcons.Backup, canManage) {
        close()
        controller.openBackup()
    }
    if (scene != null) {
        BlurDrawerRow("恢复检查", AppIcons.Recovery, !screen.busy) {
            close()
            controller.recover()
        }
        BlurDrawerRow("回收站", AppIcons.Trash, canManageRecycle) {
            close()
            controller.openTrash()
        }
        BlurDrawerRow("媒体清理", AppIcons.Sweep, canManageRecycle) {
            close()
            controller.reviewOrphanAssets()
        }
    }
}

@Composable
private fun DrawerWorkspaceItems(
    canSwitch: Boolean,
    openWorkspace: (Boolean) -> Unit,
    close: () -> Unit,
) {
    BlurDrawerRow("新建工作区", AppIcons.Add, canSwitch) {
        close()
        openWorkspace(true)
    }
    BlurDrawerRow("打开已有工作区", AppIcons.Library, canSwitch) {
        close()
        openWorkspace(false)
    }
}

@Composable
internal fun ExpandableDrawerSection(
    title: String,
    icon: ImageVector,
    content: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val rotation by
        animateFloatAsState(
            targetValue = if (expanded) CHEVRON_EXPANDED_DEG else 0f,
            animationSpec = spring(stiffness = Spring.StiffnessMedium),
            label = "drawerSectionChevron",
        )
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier =
                Modifier.fillMaxWidth()
                    .clip(MaterialTheme.shapes.medium)
                    .clickable { expanded = !expanded }
                    .padding(vertical = DRAWER_ITEM_VERT_PAD, horizontal = AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(DRAWER_ICON_SIZE),
            )
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            Icon(
                AppIcons.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    Modifier.size(DRAWER_CHEVRON_SIZE).graphicsLayer { rotationZ = rotation },
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically() + fadeIn(),
            exit = shrinkVertically() + fadeOut(),
        ) {
            Column(
                Modifier.fillMaxWidth().padding(start = DRAWER_SUB_INDENT, bottom = AppSpace.small),
                verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            ) {
                content()
            }
        }
    }
}

@Composable
internal fun BlurDrawerRow(
    label: String,
    icon: ImageVector,
    enabled: Boolean,
    customGlyph: CustomGlyph? = null,
    onClick: () -> Unit,
) {
    val alpha = if (enabled) 1f else DISABLED_ITEM_ALPHA
    Row(
        modifier =
            Modifier.fillMaxWidth()
                .clip(MaterialTheme.shapes.medium)
                .clickable(enabled = enabled, onClick = onClick)
                .padding(vertical = DRAWER_ITEM_VERT_PAD, horizontal = AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.medium),
    ) {
        if (customGlyph == CustomGlyph.TIMELINE_DETAIL) {
            TimelineDetailIcon(Modifier.size(DRAWER_ICON_SIZE), alpha)
        } else {
            Icon(
                icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary.copy(alpha = alpha),
                modifier = Modifier.size(DRAWER_ICON_SIZE),
            )
        }
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha),
        )
    }
}
