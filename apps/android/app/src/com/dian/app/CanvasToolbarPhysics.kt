package com.dian.app

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dian.model.CanvasTool
import com.dian.model.LayoutStatus
import com.dian.model.Narrative
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.activateTool
import com.dian.model.arrangeCanvas
import com.dian.model.canvasHistory
import kotlin.math.PI
import kotlin.math.sin

private const val UNIFIED_BAR_ALPHA = 0.96f
private const val KNOCK_ACCEL_PX = 260f
private const val KNOCK_LINEAR_PX = 64f
private const val KNOCK_HOP_PX = 26f
private const val KNOCK_SPIN_DEG = 28f
private const val KNOCK_FADE_START = 0.45f
private const val KNOCK_FADE_SPAN = 0.55f
private const val LEFT_PUSH_PX = 20f
private const val LEFT_SCALE_DROP = 0.45f
private const val CLICK_DISABLE_FOLD = 0.25f
private const val SELECTED_TINT_ALPHA = 0.16f
private const val SUB_COL_BASE_DP = 52
private const val SUB_COL_STEP_DP = 42
private const val MULTITRACK_SCHEMA = 3
private val UNIFIED_BAR_HEIGHT = 48.dp
private val BIG_TOOL_SIZE = 38.dp
private val HISTORY_BTN_SIZE = 34.dp
private val ICON_SIZE_SM = 18.dp
private val DIVIDER_HEIGHT_MAIN = 24.dp
private val DIVIDER_HEIGHT_SUB = 20.dp
private val SIGNAL_PINE_LIGHT = Color(0xFF1F6A50)
private val SIGNAL_PINE_DARK = Color(0xFF8BB8A8)
private val SIGNAL_BLUE_LIGHT = Color(0xFF5F7F96)
private val SIGNAL_BLUE_DARK = Color(0xFF8EB4CC)
private val SIGNAL_OCHRE_LIGHT = Color(0xFFC89D3C)
private val SIGNAL_OCHRE_DARK = Color(0xFFD4B46A)
private val SIGNAL_RED_LIGHT = Color(0xFFB85A52)
private val SIGNAL_RED_DARK = Color(0xFFDF7B72)

internal fun toolSignalColor(tool: CanvasTool?, dark: Boolean, fallback: Color): Color =
    when (tool) {
        CanvasTool.NEW,
        CanvasTool.CHILD,
        CanvasTool.REFERENCE -> if (dark) SIGNAL_PINE_DARK else SIGNAL_PINE_LIGHT
        CanvasTool.LINK -> if (dark) SIGNAL_BLUE_DARK else SIGNAL_BLUE_LIGHT
        CanvasTool.RESIZE,
        CanvasTool.COLLAPSE,
        CanvasTool.SUBCANVAS -> if (dark) SIGNAL_OCHRE_DARK else SIGNAL_OCHRE_LIGHT
        CanvasTool.DELETE -> if (dark) SIGNAL_RED_DARK else SIGNAL_RED_LIGHT
        CanvasTool.BROWSE,
        CanvasTool.ARRANGE,
        null -> fallback
    }

private fun shortDotLabel(tool: CanvasTool): String =
    when (tool) {
        CanvasTool.NEW -> "新建"
        CanvasTool.CHILD -> "子点"
        CanvasTool.LINK -> "连线"
        CanvasTool.DELETE -> "删除"
        CanvasTool.RESIZE -> "调整"
        CanvasTool.BROWSE -> "浏览"
        CanvasTool.COLLAPSE -> "折叠"
        CanvasTool.REFERENCE -> "引用"
        CanvasTool.SUBCANVAS -> "画布"
        CanvasTool.ARRANGE -> "整理"
    }

private class ToolbarStripContext(
    val shelf: ToolShelf,
    val activeIndex: Int,
    val fold: ToolbarFoldMotion,
    val layout: ToolbarFoldLayout,
    val screen: WorkspaceScreen,
    val narrative: Narrative,
    val controller: WorkspaceController,
    val signalColor: Color,
    val peekTicks: MutableMap<CanvasTool, Int>,
    val subSpecs: List<SubToolSpec>,
    val contactStart: Map<Int, Float>,
) {
    fun isSelected(tool: CanvasTool): Boolean =
        if (tool == CanvasTool.ARRANGE) screen.layoutStatus == LayoutStatus.RUNNING
        else screen.activeTool == tool

    fun isReady(tool: CanvasTool): Boolean =
        if (tool == CanvasTool.ARRANGE) !screen.busy && narrative == Narrative.MINDMAP
        else !screen.busy || screen.creatingPoint != null || screen.pendingPoints.isNotEmpty()

    fun handleToolClick(
        tool: CanvasTool,
        isActive: Boolean,
        motion: CanvasMotionCoordinator,
        feedback: RulerFeedbackCoordinator,
        view: android.view.View,
    ) {
        val style =
            if (tool == CanvasTool.DELETE) HapticStyle.LIGHT_TICK else HapticStyle.MICRO_TICK
        feedback.pulseFeedback(view, style)
        when {
            isActive && fold.folded -> fold.settle(lock = false)
            tool == CanvasTool.ARRANGE -> {
                screen.scene?.let { motion.extras.armArrange(it) }
                controller.arrangeCanvas()
            }
            else -> {
                peekTicks[tool] = (peekTicks[tool] ?: 0) + 1
                controller.activateTool(tool)
            }
        }
    }
}

private class ToolMotionState(
    val widthMod: Modifier,
    val tx: Float,
    val ty: Float,
    val rotation: Float,
    val scale: Float,
    val alpha: Float,
    val selected: Boolean,
    val clickable: Boolean,
)

@Composable
internal fun UnifiedCanvasTopBar(
    screen: WorkspaceScreen,
    narrative: Narrative,
    controller: WorkspaceController,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    val context = LocalContext.current
    val multitrack = (screen.scene?.graphSchema ?: 1) >= MULTITRACK_SCHEMA
    val shelf = remember(narrative, multitrack) { ToolShelf(context, narrative, multitrack) }
    val active = screen.activeTool
    val targetBorder =
        toolSignalColor(active, isSystemInDarkTheme(), MaterialTheme.colorScheme.outlineVariant)
    val scope = rememberCoroutineScope()
    val fold = remember(active, screen.scene?.canvas) { ToolbarFoldMotion(scope) }
    val layout = remember(fold) { ToolbarFoldLayout() }
    DisposableEffect(fold) { onDispose(fold::dispose) }
    val peekTicks = remember { mutableStateMapOf<CanvasTool, Int>() }
    var styleColorOpen by remember { mutableStateOf(false) }
    var studyDialogOpen by remember { mutableStateOf(false) }
    val subSpecs =
        rememberSubToolSpecs(screen, controller, { styleColorOpen = true }) {
            studyDialogOpen = true
        }
    val activeIndex = shelf.tools.indexOf(active)
    val gap = with(LocalDensity.current) { AppSpace.tiny.toPx() }
    val contactStart = layout.contacts(activeIndex, shelf.tools.size + 1, subSpecs.size, gap)
    val stripCtx =
        ToolbarStripContext(
            shelf,
            activeIndex,
            fold,
            layout,
            screen,
            narrative,
            controller,
            targetBorder,
            peekTicks,
            subSpecs,
            contactStart,
        )
    UnifiedToolbarColumn(stripCtx, showChains, onToggleChains, menuActions)
    ToolbarFoldHapticEffect(fold, contactStart)
    if (shelf.library) ToolLibrary(shelf)
    CreationSubDialogs(
        screen,
        controller,
        styleColorOpen,
        studyDialogOpen,
        { styleColorOpen = false },
    ) {
        studyDialogOpen = false
    }
}

@Composable
private fun UnifiedToolbarColumn(
    ctx: ToolbarStripContext,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    val active = ctx.screen.activeTool
    Column(
        modifier = Modifier.onGloballyPositioned { ctx.layout.columnOrigin = it.positionInRoot() },
        horizontalAlignment = Alignment.Start,
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        UnifiedToolbarSurface(ctx, showChains, onToggleChains, menuActions)
        if (hasSubTools(active) && ctx.subSpecs.isNotEmpty() && !ctx.fold.folded) {
            val start =
                with(LocalDensity.current) {
                    val fallback =
                        (SUB_COL_BASE_DP + ctx.activeIndex.coerceAtLeast(0) * SUB_COL_STEP_DP).dp
                    ctx.layout.hangingStart(ctx.activeIndex, fallback.toPx()).toDp()
                }
            Box(Modifier.padding(start = start)) {
                Box(
                    Modifier.onGloballyPositioned {
                        ctx.layout.hangingOrigin = it.positionInRoot()
                    }
                ) {
                    HangingSubToolColumn(
                        ctx.subSpecs,
                        ctx.signalColor,
                        ctx.fold,
                        ctx.layout,
                        ctx.activeIndex,
                    )
                }
            }
        }
        ToolbarStatusHints(ctx.screen, ctx.shelf)
    }
}

@Composable
private fun UnifiedToolbarSurface(
    ctx: ToolbarStripContext,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    val active = ctx.screen.activeTool
    val borderColor by
        animateColorAsState(
            targetValue = ctx.signalColor,
            animationSpec = spring(stiffness = Spring.StiffnessMedium),
            label = "toolbarSignalBorder",
        )
    val borderWidth by
        animateDpAsState(
            targetValue = if (active != null && active != CanvasTool.BROWSE) 2.dp else 1.dp,
            animationSpec = spring(stiffness = Spring.StiffnessMedium),
            label = "toolbarBorderWidth",
        )
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = UNIFIED_BAR_ALPHA),
        border = BorderStroke(borderWidth, borderColor),
    ) {
        Row(
            Modifier.heightIn(min = UNIFIED_BAR_HEIGHT).padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CanvasLeftAnchorMenu(ctx.screen, showChains, onToggleChains, menuActions)
            VerticalDivider(Modifier.heightIn(max = DIVIDER_HEIGHT_MAIN).padding(horizontal = 2.dp))
            val node = ctx.screen.toolbarNode(ctx.narrative)
            val scroll = key(node?.id) { rememberScrollState() }
            Row(
                Modifier.weight(1f, fill = false).horizontalScroll(scroll),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                if (node != null)
                    NodeToolbarActions(node, ctx.screen, ctx.controller, menuActions.dialog)
                ToolbarPhysicsStrip(ctx)
            }
        }
    }
}

@Composable
private fun ToolbarPhysicsStrip(ctx: ToolbarStripContext) {
    val tools = ctx.shelf.tools
    val primary = ctx.screen.activeTool == null && ctx.screen.selectedNode == null
    val inlineActions = primary && tools.take(2) == listOf(CanvasTool.NEW, CanvasTool.LINK)
    tools.forEachIndexed { index, tool ->
        val isActive = index == ctx.activeIndex
        if (isActive || !ctx.fold.folded) {
            key(tool) { ToolbarToolButton(ctx, index, tool, isActive) }
            if (inlineActions && tool == CanvasTool.LINK) {
                SelectionEntry(ctx.screen, ctx.controller)
                ToolbarHistoryIcons(ctx.screen, ctx.controller)
            }
        }
    }
    if (ctx.fold.folded && ctx.subSpecs.isNotEmpty()) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ctx.subSpecs.forEach { spec -> SubToolCircleButton(spec, ctx.signalColor) }
        }
    }
    if (!inlineActions) SelectionEntry(ctx.screen, ctx.controller)
    if (!ctx.fold.folded) {
        val trailingIndex = ctx.shelf.tools.size
        Box(Modifier.onGloballyPositioned { ctx.layout.measureTool(trailingIndex, it) }) {
            val p = rightKnockProgress(ctx, trailingIndex)
            Row(
                Modifier.graphicsLayer {
                    alpha = 1f - p
                    translationX = p * KNOCK_LINEAR_PX
                    translationY = -sin(p * PI).toFloat() * KNOCK_HOP_PX
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!inlineActions) ToolbarHistoryIcons(ctx.screen, ctx.controller)
                HistoryIconChip(CanvasIcons.Customize, "添加工具") {
                    ctx.shelf.library = true
                }
            }
        }
    }
}

private fun rightKnockProgress(ctx: ToolbarStripContext, index: Int): Float {
    if (ctx.fold.packing > 0f) return 1f
    return ctx.contactStart[index]?.let { contact ->
        ((ctx.fold.progress - contact) / (1f - contact)).coerceIn(0f, 1f)
    } ?: 0f
}

private fun computeToolMotion(
    ctx: ToolbarStripContext,
    index: Int,
    tool: CanvasTool,
): ToolMotionState {
    val p = ctx.fold.progress
    val isLeft = ctx.activeIndex >= 0 && index < ctx.activeIndex
    val isRight = ctx.activeIndex >= 0 && index > ctx.activeIndex
    val clickable = ctx.isReady(tool) && ((!isLeft && !isRight) || p < CLICK_DISABLE_FOLD)
    return when {
        isLeft -> {
            val wMod = Modifier.width(BIG_TOOL_SIZE * (1f - ctx.fold.packing))
            ToolMotionState(
                widthMod = wMod,
                tx = -p * LEFT_PUSH_PX,
                ty = 0f,
                rotation = 0f,
                scale = 1f - p * LEFT_SCALE_DROP,
                alpha = (1f - p).coerceIn(0f, 1f),
                selected = ctx.isSelected(tool),
                clickable = clickable,
            )
        }
        isRight -> {
            val lp = rightKnockProgress(ctx, index)
            val wMod = Modifier.width(BIG_TOOL_SIZE * (1f - ctx.fold.packing))
            val fade = ((lp - KNOCK_FADE_START) / KNOCK_FADE_SPAN).coerceIn(0f, 1f)
            ToolMotionState(
                widthMod = wMod,
                tx = lp * lp * KNOCK_ACCEL_PX + lp * KNOCK_LINEAR_PX,
                ty = -sin(lp * PI).toFloat() * KNOCK_HOP_PX,
                rotation = lp * KNOCK_SPIN_DEG,
                scale = 1f,
                alpha = (1f - fade).coerceIn(0f, 1f),
                selected = ctx.isSelected(tool),
                clickable = clickable,
            )
        }
        else ->
            ToolMotionState(
                Modifier.width(BIG_TOOL_SIZE),
                0f,
                0f,
                0f,
                1f,
                1f,
                ctx.isSelected(tool),
                clickable,
            )
    }
}

@Composable
private fun ToolbarToolButton(
    ctx: ToolbarStripContext,
    index: Int,
    tool: CanvasTool,
    isActive: Boolean,
) {
    val motion = LocalCanvasMotion.current
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val state = computeToolMotion(ctx, index, tool)
    val tint = if (state.selected) ctx.signalColor else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        state.widthMod.heightIn(min = BIG_TOOL_SIZE).onGloballyPositioned {
            ctx.layout.measureTool(index, it)
        },
        propagateMinConstraints = true,
    ) {
        Surface(
            onClick = { ctx.handleToolClick(tool, isActive, motion, feedback, view) },
            enabled = state.clickable,
            shape = CircleShape,
            color =
                if (state.selected) ctx.signalColor.copy(alpha = SELECTED_TINT_ALPHA)
                else Color.Transparent,
            border = if (state.selected) BorderStroke(1.2.dp, ctx.signalColor) else null,
            modifier =
                Modifier.graphicsLayer {
                        translationX = state.tx
                        translationY = state.ty
                        rotationZ = state.rotation
                        scaleX = state.scale
                        scaleY = state.scale
                        alpha = state.alpha
                        clip = false
                    }
                    .semantics {
                        contentDescription = tool.label
                        selected = state.selected
                    }
                    .reorderToolOnDrag(ctx.shelf, tool),
        ) {
            Box(Modifier.padding(horizontal = 3.dp, vertical = 4.dp), Alignment.Center) {
                DotMatrixMorphContent(
                    icon = toolIcon(tool),
                    shortLabel = shortDotLabel(tool),
                    peekTick = ctx.peekTicks[tool] ?: 0,
                    tint = tint,
                )
            }
        }
    }
}

@Composable
private fun ToolbarHistoryIcons(screen: WorkspaceScreen, controller: WorkspaceController) {
    val history = screen.scene?.history
    val motion = LocalCanvasMotion.current
    val enabled = !screen.busy && !screen.dirty && !screen.reconciliationBlocked
    val canUndo = enabled && (history?.undo ?: 0) > 0
    val canRedo = enabled && (history?.redo ?: 0) > 0
    if (!canUndo && !canRedo) return
    VerticalDivider(Modifier.heightIn(max = DIVIDER_HEIGHT_SUB).padding(horizontal = 2.dp))
    if (canUndo) {
        HistoryIconChip(CanvasIcons.Undo, "撤销") {
            motion.disarmIntents()
            motion.armHistoryFeedback()
            controller.canvasHistory(redo = false)
        }
    }
    if (canRedo) {
        HistoryIconChip(CanvasIcons.Redo, "重做") {
            motion.disarmIntents()
            motion.armHistoryFeedback()
            controller.canvasHistory(redo = true)
        }
    }
}

@Composable
private fun HistoryIconChip(icon: ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = Color.Transparent,
        modifier = Modifier.size(HISTORY_BTN_SIZE).semantics { contentDescription = label },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(ICON_SIZE_SM))
        }
    }
}
