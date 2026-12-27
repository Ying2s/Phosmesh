package com.dian.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import kotlin.math.abs

internal val COLLAPSE_HANDLE_MIN_TARGET = 48.dp
internal val COLLAPSED_PULL_TAB_WIDTH = 28.dp
private val COLLAPSED_PULL_TAB_HEIGHT = 48.dp
private val COLLAPSE_COMMIT_THRESHOLD = 56.dp
private val EXPAND_COMMIT_THRESHOLD = 44.dp
private val HANDLE_PILL_WIDTH = 4.dp
private val HANDLE_PILL_HEIGHT = 20.dp
private val HANDLE_ICON_SIZE = 14.dp
private val PULL_TAB_ICON_SIZE = 16.dp
private const val HANDLE_PILL_ALPHA = 0.42f
private const val PULL_TAB_ALPHA = 0.94f
private const val DRAG_LOCKED = 1
private const val DRAG_ABORTED = -1
private const val DRAG_PENDING = 0

internal class TopOverlayHost(
    val headerCollapsed: Boolean,
    val headerDragPx: Float,
    val onHeaderDrag: (Float) -> Unit,
    val onCollapseHeader: () -> Unit,
    val onChromeMeasured: (LayoutCoordinates) -> Unit,
    val onNodeSelected: (String) -> Unit,
)

@Composable
internal fun CollapsibleCanvasHeader(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
    host: TopOverlayHost,
) {
    AnimatedVisibility(
        visible = !host.headerCollapsed,
        enter =
            slideInHorizontally(initialOffsetX = { it }) +
                expandVertically(expandFrom = Alignment.Top) +
                fadeIn(),
        exit =
            slideOutHorizontally(targetOffsetX = { it }) +
                shrinkVertically(shrinkTowards = Alignment.Top) +
                fadeOut(),
    ) {
        Box(Modifier.graphicsLayer { translationX = host.headerDragPx }) {
            CanvasHeaderBar(screen, controller, showChains, onToggleChains, menuActions) {
                CollapseDragHandle("收起顶部栏", host.onHeaderDrag, host.onCollapseHeader)
            }
        }
    }
}

@Composable
internal fun CollapseDragHandle(
    contentDesc: String,
    onDragOffset: (Float) -> Unit,
    onCollapse: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thresholdPx = with(LocalDensity.current) { COLLAPSE_COMMIT_THRESHOLD.toPx() }
    val latestCollapse by rememberUpdatedState(onCollapse)
    val latestDrag by rememberUpdatedState(onDragOffset)
    Box(
        modifier =
            modifier
                .sizeIn(
                    minWidth = COLLAPSE_HANDLE_MIN_TARGET,
                    minHeight = COLLAPSE_HANDLE_MIN_TARGET,
                )
                .clip(CircleShape)
                .blockBoardTouch()
                .semantics {
                    contentDescription = contentDesc
                    role = Role.Button
                    onClick(contentDesc) {
                        latestCollapse()
                        true
                    }
                }
                .pointerInput(contentDesc, thresholdPx) {
                    awaitEachGesture {
                        awaitHorizontalSlideOrTap(
                            rightward = true,
                            thresholdPx = thresholdPx,
                            onDragOffset = latestDrag,
                            onTrigger = latestCollapse,
                        )
                    }
                },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.padding(horizontal = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Box(
                Modifier.width(HANDLE_PILL_WIDTH)
                    .height(HANDLE_PILL_HEIGHT)
                    .clip(CircleShape)
                    .background(
                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HANDLE_PILL_ALPHA)
                    )
            )
            Icon(
                AppIcons.ChevronRight,
                contentDescription = null,
                modifier = Modifier.size(HANDLE_ICON_SIZE),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun CollapsedEdgePullTab(
    contentDesc: String,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thresholdPx = with(LocalDensity.current) { EXPAND_COMMIT_THRESHOLD.toPx() }
    val latestExpand by rememberUpdatedState(onExpand)
    val tabShape =
        RoundedCornerShape(
            topStart = COLLAPSED_PULL_TAB_HEIGHT / 2,
            bottomStart = COLLAPSED_PULL_TAB_HEIGHT / 2,
        )
    Box(
        modifier =
            modifier
                .sizeIn(
                    minWidth = COLLAPSE_HANDLE_MIN_TARGET,
                    minHeight = COLLAPSE_HANDLE_MIN_TARGET,
                )
                .blockBoardTouch()
                .semantics {
                    contentDescription = contentDesc
                    stateDescription = "已收起"
                    role = Role.Button
                    onClick(contentDesc) {
                        latestExpand()
                        true
                    }
                }
                .pointerInput(contentDesc, thresholdPx) {
                    awaitEachGesture {
                        awaitHorizontalSlideOrTap(
                            rightward = false,
                            thresholdPx = thresholdPx,
                            onDragOffset = {},
                            onTrigger = latestExpand,
                        )
                    }
                },
        contentAlignment = Alignment.CenterEnd,
    ) {
        Surface(
            modifier = Modifier.width(COLLAPSED_PULL_TAB_WIDTH).height(COLLAPSED_PULL_TAB_HEIGHT),
            shape = tabShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = PULL_TAB_ALPHA),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            shadowElevation = 6.dp,
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.Back,
                    contentDescription = null,
                    modifier = Modifier.size(PULL_TAB_ICON_SIZE),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun TrailingHandlePill(alpha: Float, content: (@Composable () -> Unit)?) {
    if (content == null) return
    Surface(
        modifier = Modifier.padding(start = 2.dp),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = alpha),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 4.dp,
    ) {
        content()
    }
}

private suspend fun AwaitPointerEventScope.awaitHorizontalSlideOrTap(
    rightward: Boolean,
    thresholdPx: Float,
    onDragOffset: (Float) -> Unit,
    onTrigger: () -> Unit,
) {
    val down = awaitFirstDown(requireUnconsumed = false)
    if (down.isConsumed) return
    val slop = viewConfiguration.touchSlop
    var lockState = DRAG_PENDING
    var lastOffset = 0f
    var lastChange: PointerInputChange? = null
    while (lastChange?.pressed != false && lockState != DRAG_ABORTED) {
        val event = awaitPointerEvent()
        val change = validSlideChange(event, down.id)
        if (change == null) {
            lockState = DRAG_ABORTED
        } else {
            val delta = change.position - down.position
            val directed = if (rightward) delta.x else -delta.x
            if (lockState == DRAG_PENDING) {
                lockState = evaluateHorizontalLock(delta, directed, slop)
            }
            if (lockState == DRAG_LOCKED) {
                lastOffset = directed.coerceAtLeast(0f)
                onDragOffset(if (rightward) lastOffset else -lastOffset)
                change.consume()
            }
            lastChange = change
        }
    }
    onDragOffset(0f)
    val releasedCleanly = lockState != DRAG_ABORTED && lastChange?.pressed == false
    if (releasedCleanly && (lockState == DRAG_PENDING || lastOffset >= thresholdPx)) {
        lastChange.consume()
        onTrigger()
    }
}

private fun validSlideChange(event: PointerEvent, pointerId: PointerId): PointerInputChange? {
    val singleActive = event.changes.count { it.pressed || it.previousPressed } <= 1
    val unconsumed = event.changes.none { it.isConsumed }
    return if (singleActive && unconsumed) event.changes.firstOrNull { it.id == pointerId }
    else null
}

private fun evaluateHorizontalLock(delta: Offset, directed: Float, slop: Float): Int =
    when {
        delta.getDistance() <= slop -> DRAG_PENDING
        abs(delta.x) > abs(delta.y) && directed > 0f -> DRAG_LOCKED
        else -> DRAG_ABORTED
    }
