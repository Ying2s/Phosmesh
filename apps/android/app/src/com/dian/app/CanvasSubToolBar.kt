package com.dian.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasTool
import com.dian.model.HitKind
import com.dian.model.LineMode
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.deleteCurvePoint
import com.dian.model.deleteFreeLine
import com.dian.model.previewSelectedRemoval
import com.dian.model.selectLineMode
import com.dian.model.useBoxSelection

private const val SUB_SURFACE_ALPHA = 0.96f
private const val SUB_SELECTED_ALPHA = 0.20f
private const val SUB_DROP_OFFSET_PX = 34f
private const val SUB_ENTER_MIN_SCALE = 0.72f
private const val SUB_STAGGER_STEP = 0.16f
private const val SUB_ENTER_RANGE = 0.7f
private const val HANDLE_DOT_COUNT = 3
private const val HANDLE_DOT_ALPHA = 0.65f
private val SUB_BUTTON_SIZE = 34.dp
private val SUB_ICON_SIZE = 16.dp
private val HANDLE_DOT_SIZE = 3.dp
private val HANDLE_PAD_H = 10.dp
private val HANDLE_PAD_V = 6.dp
private val FOLD_DRAG_DISTANCE = 100.dp
private val FOLDED_STRIP_GAP = 2.dp
private val SUB_BUTTON_PAD = 2.dp

internal data class SubToolSpec(
    val id: String,
    val label: String,
    val icon: ImageVector? = null,
    val colorDotHex: String? = null,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val status: String? = null,
    val onClick: () -> Unit,
)

internal fun hasSubTools(tool: CanvasTool?): Boolean =
    tool == CanvasTool.NEW || tool == CanvasTool.LINK || tool == CanvasTool.DELETE

@Composable
internal fun rememberSubToolSpecs(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onOpenStyleColor: () -> Unit,
    onOpenStudyDialog: () -> Unit,
): List<SubToolSpec> {
    val mediaHost = LocalMediaHost.current
    val motion = LocalCanvasMotion.current
    return when (screen.activeTool) {
        CanvasTool.NEW -> newSubToolSpecs(screen, mediaHost, onOpenStyleColor, onOpenStudyDialog)
        CanvasTool.LINK -> linkSubToolSpecs(screen, controller)
        CanvasTool.DELETE -> deleteSubToolSpecs(screen, controller, motion)
        else -> emptyList()
    }
}

private fun newSubToolSpecs(
    screen: WorkspaceScreen,
    mediaHost: AppMediaHost,
    onOpenStyleColor: () -> Unit,
    onOpenStudyDialog: () -> Unit,
): List<SubToolSpec> {
    val style = screen.interaction.style
    val canMedia = !screen.busy && !screen.dirty && screen.scene?.canvas != null
    return listOf(
        SubToolSpec(
            id = "style_color",
            label = "新点样式",
            colorDotHex = style.color,
            enabled = !screen.busy,
            onClick = onOpenStyleColor,
        ),
        SubToolSpec(
            id = "media_point",
            label = "媒体新点",
            icon = AppIcons.Photo,
            enabled = canMedia,
            onClick = { mediaHost.quickMedia.openChooser(screen, mediaHost.onDialogError) },
        ),
        SubToolSpec(
            id = "study_link",
            label = "论文与链接",
            icon = AppIcons.Link,
            enabled = canMedia,
            onClick = onOpenStudyDialog,
        ),
    )
}

private fun linkSubToolSpecs(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
): List<SubToolSpec> {
    val lines = screen.interaction.lines
    val enabled = !screen.busy
    val modeItem = { id: String, label: String, icon: ImageVector, mode: LineMode ->
        SubToolSpec(id, label, icon, selected = lines.mode == mode, enabled = enabled) {
            controller.selectLineMode(mode)
        }
    }
    return buildList {
        add(modeItem("line_connect", "关联", CanvasIcons.LinkArrow, LineMode.CONNECT))
        add(modeItem("line_curve", "曲线", AppIcons.Mindmap, LineMode.CURVE))
        add(modeItem("line_free", "自由线", AppIcons.Edit, LineMode.FREE))
        if (lines.mode == LineMode.CURVE && lines.control != null) {
            add(
                SubToolSpec(
                    "del_curve",
                    "删除控制点",
                    AppIcons.Trash,
                    enabled = enabled,
                    onClick = controller::deleteCurvePoint,
                )
            )
        }
        if (lines.mode == LineMode.FREE) {
            screen.interaction.edge
                ?.takeIf { it.kind == HitKind.FREE }
                ?.let { hit ->
                    add(
                        SubToolSpec("del_free", "删除自由线", AppIcons.Trash, enabled = enabled) {
                            controller.deleteFreeLine(hit)
                        }
                    )
                }
        }
    }
}

private fun deleteSubToolSpecs(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    motion: CanvasMotionCoordinator,
): List<SubToolSpec> {
    val selection = screen.interaction.boxSelection
    val enabled = !screen.busy && !screen.reconciliationBlocked && !screen.recycleOverlay
    return buildList {
        add(
            SubToolSpec(
                id = "delete_tap",
                label = "点删",
                icon = AppIcons.Trash,
                selected = selection == null,
                enabled = enabled,
                onClick = { controller.useBoxSelection(false) },
            )
        )
        add(
            SubToolSpec(
                id = "delete_box",
                label = "框选",
                icon = CanvasIcons.SubcanvasLayer,
                selected = selection != null,
                enabled = enabled,
                status = selection?.let { "已选 ${it.size} 个点" },
                onClick = { controller.useBoxSelection(true) },
            )
        )
        if (!selection.isNullOrEmpty()) {
            add(
                SubToolSpec(
                    id = "delete_commit",
                    label = "删除所选",
                    icon = AppIcons.Check,
                    selected = true,
                    enabled = enabled && !screen.dirty,
                    onClick = {
                        screen.scene?.let { motion.extras.armRecycleDeletion(it) }
                        controller.previewSelectedRemoval()
                    },
                )
            )
        }
    }
}

@Composable
internal fun HangingSubToolColumn(
    specs: List<SubToolSpec>,
    signalColor: Color,
    fold: ToolbarFoldMotion,
    layout: ToolbarFoldLayout,
    activeIndex: Int,
    modifier: Modifier = Modifier,
) {
    val foldedGapPx = with(LocalDensity.current) { FOLDED_STRIP_GAP.toPx() }
    val enterAnim =
        remember(specs.firstOrNull()?.id) {
            Animatable(if (fold.progress > 0f || fold.packing > 0f) 1f else 0f)
        }
    LaunchedEffect(specs.firstOrNull()?.id) {
        if (enterAnim.value < 1f) {
            enterAnim.snapTo(0f)
            enterAnim.animateTo(
                1f,
                spring(
                    dampingRatio = Spring.DampingRatioLowBouncy,
                    stiffness = Spring.StiffnessMediumLow,
                ),
            )
        }
    }
    Column(
        modifier =
            modifier
                .onSizeChanged { layout.hangingSize = it }
                .blockBoardTouch()
                .graphicsLayer { layout.applyHangingPose(this, activeIndex, fold, foldedGapPx) },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        specs.forEachIndexed { idx, spec ->
            StaggeredSubToolSlot(
                enterAnim.value,
                idx,
                Modifier.onSizeChanged { layout.measureSubtool(idx, it) },
            ) {
                SubToolCircleButton(spec, signalColor) { TURN_DEGREES * fold.progress }
            }
        }
        StaggeredSubToolSlot(
            enterAnim.value,
            specs.size,
            Modifier.graphicsLayer { alpha = (1f - fold.packing).coerceIn(0f, 1f) },
        ) {
            SubToolFoldHandle(signalColor, fold)
        }
    }
}

@Composable
private fun StaggeredSubToolSlot(
    enterValue: Float,
    index: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val itemP = ((enterValue - index * SUB_STAGGER_STEP) / SUB_ENTER_RANGE).coerceIn(0f, 1f)
    val scale = SUB_ENTER_MIN_SCALE + (1f - SUB_ENTER_MIN_SCALE) * itemP
    Box(
        modifier.graphicsLayer {
            alpha = itemP
            translationY = -(1f - itemP) * SUB_DROP_OFFSET_PX
            scaleX = scale
            scaleY = scale
        }
    ) {
        content()
    }
}

private fun shortSubToolLabel(label: String): String =
    when (label) {
        "媒体新点" -> "媒体"
        "新点样式" -> "样式"
        "论文与链接" -> "链接"
        "自由线" -> "自由"
        "删除控制点",
        "删除自由线",
        "删除所选" -> "删除"
        else -> label
    }

@Composable
internal fun SubToolCircleButton(
    spec: SubToolSpec,
    signalColor: Color,
    iconRotation: () -> Float = { 0f },
) {
    var peekTick by remember(spec.id) { mutableIntStateOf(0) }
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val container =
        if (spec.selected) signalColor.copy(alpha = SUB_SELECTED_ALPHA)
        else MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = SUB_SURFACE_ALPHA)
    val border =
        if (spec.selected) BorderStroke(1.8.dp, signalColor)
        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    val tint = if (spec.selected) signalColor else MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = {
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            peekTick++
            spec.onClick()
        },
        enabled = spec.enabled,
        shape = CircleShape,
        color = container,
        border = border,
        modifier =
            Modifier.size(SUB_BUTTON_SIZE).semantics {
                contentDescription = spec.label
                selected = spec.selected
                spec.status?.let { stateDescription = it }
            },
    ) {
        Box(
            Modifier.padding(SUB_BUTTON_PAD).drawWithContent {
                val angle = iconRotation()
                if (angle == 0f) drawContent()
                else rotate(angle) { this@drawWithContent.drawContent() }
            },
            contentAlignment = Alignment.Center,
        ) {
            when {
                spec.colorDotHex != null -> ColorSwatchDot(spec.colorDotHex, size = SUB_ICON_SIZE)
                spec.icon != null ->
                    DotMatrixMorphContent(
                        icon = spec.icon,
                        shortLabel = shortSubToolLabel(spec.label),
                        peekTick = peekTick,
                        tint = tint,
                        iconSize = SUB_ICON_SIZE,
                    )
            }
        }
    }
}

@Composable
private fun SubToolFoldHandle(
    signalColor: Color,
    fold: ToolbarFoldMotion,
) {
    var handleCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val dragDistance = with(LocalDensity.current) { FOLD_DRAG_DISTANCE.toPx() }
    fun rootPosition(local: Offset): Offset? =
        handleCoordinates?.takeIf { it.isAttached }?.localToRoot(local)
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = SUB_SURFACE_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier.semantics { contentDescription = "拖动收起至专注工具栏" }
                .clickable { fold.settle(lock = true) }
                .onGloballyPositioned { handleCoordinates = it }
                .pointerInput(fold, dragDistance) {
                    detectDragGestures(
                        onDragStart = { rootPosition(it)?.let(fold::start) },
                        onDragEnd = { fold.release(cancelled = false) },
                        onDragCancel = { fold.release(cancelled = true) },
                        onDrag = { change, _ ->
                            change.consume()
                            rootPosition(change.position)?.let { fold.move(it, dragDistance) }
                        },
                    )
                },
    ) {
        Row(
            Modifier.padding(horizontal = HANDLE_PAD_H, vertical = HANDLE_PAD_V),
            horizontalArrangement = Arrangement.spacedBy(HANDLE_DOT_SIZE),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(HANDLE_DOT_COUNT) {
                Box(
                    Modifier.size(HANDLE_DOT_SIZE)
                        .background(signalColor.copy(alpha = HANDLE_DOT_ALPHA), CircleShape)
                )
            }
        }
    }
}

@Composable
internal fun CreationSubDialogs(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    styleOpen: Boolean,
    studyOpen: Boolean,
    onCloseStyle: () -> Unit,
    onCloseStudy: () -> Unit,
) {
    if (styleOpen) NewPointStyleDialog(screen, controller, onCloseStyle)
    StudyCardLauncherHost(screen, controller, studyOpen, onCloseStudy)
}
