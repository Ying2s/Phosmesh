package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.previousCanvas
import com.dian.model.switchPreviousCanvas

private const val BAR_ALPHA = 0.94f
private const val CANVAS_ENTER_MS = 190
private const val CANVAS_ENTER_START_SCALE = 0.986f
private val MAX_CHIP_TITLE_WIDTH = 136.dp
private val CHIP_ICON_SIZE = 15.dp

@Composable
internal fun CanvasEntranceTransition(key: String, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val reduced = remember(context) { isReducedMotionEnabled(context) }
    val progress = remember(key) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(key, reduced) {
        if (!reduced) {
            progress.animateTo(
                targetValue = 1f,
                animationSpec =
                    tween(durationMillis = CANVAS_ENTER_MS, easing = FastOutSlowInEasing),
            )
        }
    }
    val p = progress.value
    Box(
        Modifier.fillMaxSize().graphicsLayer {
            alpha = p
            val s = CANVAS_ENTER_START_SCALE + (1f - CANVAS_ENTER_START_SCALE) * p
            scaleX = s
            scaleY = s
        }
    ) {
        content()
    }
}

@Composable
internal fun CanvasQuickSwitchBar(
    screen: WorkspaceScreen,
    currentCanvas: CanvasInfo,
    wide: Boolean,
    subToolsExpanded: Boolean,
    controller: WorkspaceController,
    onOpenTimelineDetail: (() -> Unit)?,
) {
    val scene = screen.scene ?: return
    val previous = screen.previousCanvas
    val blocked = isQuickSwitchBlocked(screen)
    val showPrevious = previous != null && !blocked
    val showTimeline = onOpenTimelineDetail != null && !blocked
    AnimatedVisibility(
        visible = !subToolsExpanded && (showPrevious || showTimeline),
        enter = fadeIn() + expandVertically(),
        exit = fadeOut() + shrinkVertically(),
    ) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (previous != null && !blocked) {
                val switchPrev = { controller.switchPreviousCanvas(scene.token) }
                if (wide) TabletDualCanvasTabs(currentCanvas.title, previous.title, switchPrev)
                else PhonePreviousCanvasChip(previous.title, switchPrev)
            }
            if (onOpenTimelineDetail != null && !blocked) {
                TimelineDetailQuickChip(onOpenTimelineDetail)
            }
        }
    }
}

private fun isQuickSwitchBlocked(screen: WorkspaceScreen): Boolean {
    val busyOrBlocked =
        screen.busy || screen.dirty || screen.reconciliationBlocked || screen.recycleOverlay
    val activeModal = screen.review != null || screen.interaction.placement != null
    val creating = screen.pendingPoints.isNotEmpty() || screen.creatingPoint != null
    return busyOrBlocked || activeModal || creating
}

@Composable
private fun PhonePreviousCanvasChip(previousTitle: String, onSwitch: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onSwitch,
        shape = CircleShape,
        color = colors.surfaceContainerLowest.copy(alpha = BAR_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
        modifier =
            Modifier.blockBoardTouch().semantics {
                contentDescription = "返回上一画布 · $previousTitle"
            },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Icon(
                imageVector = AppIcons.Back,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(CHIP_ICON_SIZE),
            )
            Text(
                text = previousTitle,
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = MAX_CHIP_TITLE_WIDTH),
            )
        }
    }
}

@Composable
private fun TabletDualCanvasTabs(
    currentTitle: String,
    previousTitle: String,
    onSwitchPrevious: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = CircleShape,
        color = colors.surfaceContainerLowest.copy(alpha = BAR_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
        modifier = Modifier.blockBoardTouch(),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 3.dp),
        ) {
            Surface(shape = CircleShape, color = colors.primaryContainer) {
                Text(
                    text = currentTitle,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.widthIn(max = MAX_CHIP_TITLE_WIDTH)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
            Surface(
                onClick = onSwitchPrevious,
                shape = CircleShape,
                color = colors.surfaceContainerLow,
                modifier = Modifier.semantics { contentDescription = "切换上一画布 · $previousTitle" },
            ) {
                Text(
                    text = previousTitle,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.widthIn(max = MAX_CHIP_TITLE_WIDTH)
                            .padding(horizontal = 10.dp, vertical = 4.dp),
                )
            }
        }
    }
}

@Composable
private fun TimelineDetailQuickChip(onOpenDetail: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(
        onClick = onOpenDetail,
        shape = CircleShape,
        color = colors.surfaceContainerLowest.copy(alpha = BAR_ALPHA),
        border = BorderStroke(1.dp, colors.outlineVariant),
        shadowElevation = 2.dp,
        modifier = Modifier.blockBoardTouch().semantics { contentDescription = "切换时间线详情" },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            TimelineDetailIcon(Modifier.size(CHIP_ICON_SIZE), 1f)
            Text(
                text = "详情阅读",
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}
