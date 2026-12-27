package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.CanvasTool
import com.dian.model.CardDisplayTier
import com.dian.model.CardTierLayout
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.NodeShape
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.chooseCanvasHit
import com.dian.model.edit
import com.dian.model.selectNode

private const val LUMINANCE_THRESHOLD = 0.179f
private const val DARK_INK = 0xFF111814
private const val BADGE_ALPHA = 0.14f
private const val UNSELECTED_BORDER_ALPHA = 0.18f
private const val LARGE_TITLE_SIZE = 200.0
private const val COMPACT_RECT_HEIGHT = 100.0
private const val CIRCLE_TEXT_INSET = 0.15
private const val CAPSULE_H_INSET = 0.18
private const val CAPSULE_V_INSET = 0.14
private val SELECTED_ELEVATION = 10.dp
private val DEFAULT_ELEVATION = 2.dp
private const val COMPACT_SCHEDULE_FONT_SCALE = 1.3f

@Composable
internal fun GraphNode(
    presentation: NodePresentation,
    viewport: BoardViewport,
    controller: WorkspaceController,
    screen: WorkspaceScreen,
    interactionHooks: BoardInteractionHooks = BoardInteractionHooks(),
) {
    val node = presentation.node
    val dimensions = node.dimensions
    val (tint, shape) =
        resolveNodeAppearance(
            presentation.module?.color,
            MaterialTheme.colorScheme.errorContainer,
            dimensions.shape,
        )
    val ink = if (tint.luminance() > LUMINANCE_THRESHOLD) Color(DARK_INK) else Color.White
    val isSelected = screen.selectedNode == node.id
    val zOrder = viewport.nodeZOrder(node.id, screen.selectedNode)
    val isElevated = zOrder == DRAG_Z_INDEX
    val restingElevation = if (isSelected) SELECTED_ELEVATION else DEFAULT_ELEVATION
    val motion = LocalCanvasMotion.current
    val nodeMotion = remember(motion, node.id) { NodeMotionState(motion, node.id) }
    Box(
        Modifier.zIndex(zOrder)
            .projectNode(viewport, presentation.point, nodeMotion)
            // Keep world dimensions even when the board is narrower than the card.
            .wrapContentSize(Alignment.TopStart, unbounded = true)
            .size(dimensions.width.dp, dimensions.height.dp)
    ) {
        Surface(
            shape = shape,
            color = tint,
            contentColor = ink,
            tonalElevation = 0.dp,
            shadowElevation = if (isElevated) 0.dp else restingElevation,
            modifier =
                Modifier.fillMaxSize()
                    .animateNode(viewport, shape, nodeMotion, isElevated, restingElevation)
                    .jumpPulseEffect(MaterialTheme.colorScheme.primary, nodeMotion)
                    .candidateBorder(screen, node.id, shape, ink)
                    .tagHighlights(presentation.highlights, dimensions.shape)
                    .nodeInput(
                        presentation,
                        controller,
                        screen,
                        interactionHooks.gestureHooks.onNodeSelected,
                    ) {
                        armNodeToolMotion(motion, screen, node.id, snapFirst = true)
                    },
        ) {
            NodeLabels(
                presentation,
                screen,
                controller,
                viewport,
                NodeCardStyle(tint, ink, interactionHooks.onRequestAppointmentToggle),
            )
        }
        val resizeSelected = screen.activeTool == CanvasTool.RESIZE && isSelected
        if (!screen.busy && resizeSelected && node.geometry != null) ResizeHandles()
    }
}

private class NodeCardStyle(
    val tint: Color,
    val ink: Color,
    val onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
)

private fun cardHasBodyContent(
    tier: CardDisplayTier,
    preview: com.dian.model.BodyPreview?,
): Boolean {
    if (tier == CardDisplayTier.SMALL || preview?.status != "ready") return false
    val hasVisual = preview.media.thumbnails.isNotEmpty() || preview.media.videoTargets.isNotEmpty()
    return hasVisual || preview.blocks.isNotEmpty() || !preview.text.isNullOrBlank()
}

@Composable
private fun NodeLabels(
    presentation: NodePresentation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    style: NodeCardStyle,
) {
    val node = presentation.node
    val preview = screen.scene?.previews?.get(node.module)
    val hasVisualMedia =
        preview?.status == "ready" &&
            (preview.media.thumbnails.isNotEmpty() || preview.media.videoTargets.isNotEmpty())
    val cardLink = preview?.link
    if (cardLink != null) {
        val pdf = cardLink.target as? com.dian.model.NoteLinkTarget.Pdf
        if (pdf != null && preview.paperExcerpt != null) {
            PaperExcerptCard(
                preview,
                cardLink.label,
                pdf,
                textInset(node.dimensions),
                PaperExcerptCardActions(
                    screen.canOpenPaperExcerpt(),
                    cardLinkClick(cardLink, screen, controller, excerpt = true),
                    { controller.selectNode(node.id) },
                    { controller.edit(node.module, node.id) },
                ),
            )
        } else {
            LinkedNodeContent(presentation, screen, controller, cardLink, viewport, style)
        }
        return
    }
    if (hasVisualMedia) {
        FullBleedMediaNodeContent(
            presentation = presentation,
            screen = screen,
            controller = controller,
            viewport = viewport,
            onRequestAppointmentToggle = style.onRequestAppointmentToggle,
            preview = preview,
        )
        return
    }
    StandardTextNodeContent(presentation, screen, controller, viewport, style)
}

@Composable
private fun StandardTextNodeContent(
    presentation: NodePresentation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    style: NodeCardStyle,
) {
    val node = presentation.node
    val dimensions = node.dimensions
    val compact = dimensions.height < COMPACT_RECT_HEIGHT
    val density = LocalDensity.current
    val tier = CardTierLayout.classify(dimensions, density.fontScale)
    val preview = screen.scene?.previews?.get(node.module)
    val hasBody = cardHasBodyContent(tier, preview)
    val title = presentation.module?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    val motion = LocalCanvasMotion.current
    val schedule = node.schedule?.takeIf { it != ScheduleStatus.NORMAL }
    val scheduleAction =
        scheduleBadgeAction(
            node,
            title,
            screen,
            controller,
            style.onRequestAppointmentToggle,
        ) { targetId, targetStatus ->
            screen.scene?.let { motion.armScheduleCompletion(it, targetId, targetStatus) }
        }
    val celebration = motion.activeCelebrations[node.id]
    val compactSchedule =
        tier == CardDisplayTier.SMALL || density.fontScale >= COMPACT_SCHEDULE_FONT_SCALE
    val inlineHeader =
        schedule != null &&
            dimensions.width >= LARGE_TITLE_SIZE &&
            dimensions.shape != NodeShape.CIRCLE &&
            !compactSchedule
    Column(
        Modifier.fillMaxSize().padding(textInset(dimensions)),
        verticalArrangement =
            Arrangement.spacedBy(
                if (compact) 2.dp else AppSpace.tiny,
                if (hasBody) Alignment.Top else Alignment.CenterVertically,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        NodeHeaderWithSchedule(
            title = title,
            dimensions = dimensions,
            spec =
                ScheduleHeaderSpec(
                    schedule,
                    scheduleAction,
                    compactSchedule,
                    inlineHeader,
                    celebration,
                ),
        )
        node.event?.let { NodeBadge("${it.day} ${it.time ?: ""}".trim(), style.ink) }
        NodeBodyByTier(screen, controller, presentation, viewport, style)
        NodeStatusRow(node, style.ink)
    }
}

@Composable
private fun ColumnScope.NodeBodyByTier(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    presentation: NodePresentation,
    viewport: BoardViewport,
    style: NodeCardStyle,
) {
    val node = presentation.node
    val preview = screen.scene?.previews?.get(node.module)
    if (preview?.status != "ready") return
    val tier = CardTierLayout.classify(node.dimensions, LocalDensity.current.fontScale)
    val title = presentation.module?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    val mediaHost = LocalMediaHost.current
    val audioState by mediaHost.audioPlayer.state.collectAsStateWithLifecycle()
    val firstAudio = preview.media.audioTargets.firstOrNull()
    val audioPlaying =
        firstAudio != null && audioState.activeAssetPath == firstAudio && audioState.isPlaying
    val browsing =
        !screen.busy && (screen.activeTool == null || screen.activeTool == CanvasTool.BROWSE)
    val interaction =
        buildCardMediaInteraction(
            browsing,
            controller,
            screen,
            mediaHost,
            CardMediaTarget(node, title, preview.media),
        )
    NodeBodyContent(
        node = node,
        title = title,
        preview = preview,
        tier = tier,
        inViewport = rememberNodeInViewport(viewport, presentation.point, node.dimensions),
        tint = style.tint,
        ink = style.ink,
        interaction = interaction,
    )
    CardMediaSummaryRow(
        media = preview.media,
        expanded = tier == CardDisplayTier.LARGE,
        ink = style.ink,
        audioPlaying = audioPlaying,
        interaction = interaction,
    )
}

@Composable
private fun NodeStatusRow(node: NodeInfo, ink: Color) {
    val hasEntrance = node.subcanvas != null && !node.hiddenEntrance
    val hasStructural = node.pinned || node.collapsed || hasEntrance
    if (!hasStructural) return
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        if (node.pinned) {
            Surface(
                shape = CircleShape,
                color = ink.copy(alpha = BADGE_ALPHA),
                contentColor = ink,
            ) {
                Row(
                    Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(AppIcons.Pin, contentDescription = null, modifier = Modifier.size(10.dp))
                }
            }
        }
        if (hasEntrance) NodeBadge("进入子画布 ›", ink)
        if (node.showHiddenCount) NodeBadge("隐藏 ${node.hiddenDescendants} 个后代", ink)
    }
}

@Composable
internal fun NodeBadge(text: String, ink: Color) {
    Surface(shape = CircleShape, color = ink.copy(alpha = BADGE_ALPHA), contentColor = ink) {
        Text(
            text,
            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
        )
    }
}

private fun Modifier.nodeInput(
    presentation: NodePresentation,
    controller: WorkspaceController,
    screen: WorkspaceScreen,
    onNodeSelected: (String) -> Unit,
    onBeforeHit: () -> Unit,
): Modifier = semantics {
    contentDescription = presentation.module?.title?.ifBlank { "未命名点" } ?: "缺失模块"
    selected =
        screen.selectedNode == presentation.node.id ||
            screen.interaction.boxSelection?.contains(presentation.node.id) == true
    if (presentation.busy) disabled()
    onClick("操作节点") {
        if (presentation.busy) false
        else {
            val id = presentation.node.id
            onBeforeHit()
            controller.chooseCanvasHit(
                com.dian.model.CanvasHit(com.dian.model.HitKind.NODE, id, id)
            )
            if (canTriggerSelectionFocus(screen)) onNodeSelected(id)
            true
        }
    }
}

private fun textInset(dimensions: NodeGeometry): PaddingValues =
    when (dimensions.shape) {
        NodeShape.CIRCLE -> PaddingValues((dimensions.width * CIRCLE_TEXT_INSET).dp)
        NodeShape.CAPSULE -> {
            val minDim = minOf(dimensions.width, dimensions.height)
            when {
                dimensions.height < COMPACT_RECT_HEIGHT ->
                    PaddingValues(horizontal = (minDim * CAPSULE_H_INSET).dp, vertical = 4.dp)
                dimensions.width > dimensions.height ->
                    PaddingValues(horizontal = (minDim * CAPSULE_H_INSET).dp, vertical = 10.dp)
                else -> PaddingValues(horizontal = 14.dp, vertical = (minDim * CAPSULE_V_INSET).dp)
            }
        }
        NodeShape.ROUNDED_RECTANGLE ->
            if (dimensions.height < COMPACT_RECT_HEIGHT)
                PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            else PaddingValues(12.dp)
    }

@Composable
private fun Modifier.candidateBorder(
    screen: WorkspaceScreen,
    id: String,
    shape: Shape,
    ink: Color,
): Modifier {
    val relation = screen.interaction.edge?.takeIf { it.kind == com.dian.model.HitKind.RELATION }
    val candidate =
        screen.interaction.candidates.any {
            it.kind == com.dian.model.HitKind.NODE && it.from == id
        }
    return when {
        screen.interaction.linkStart == id ||
            candidate ||
            relation?.from == id ||
            relation?.to == id -> border(3.dp, MaterialTheme.colorScheme.error, shape)
        screen.selectedNode == id || screen.interaction.boxSelection?.contains(id) == true ->
            border(3.dp, MaterialTheme.colorScheme.primary, shape)
        else -> border(BorderStroke(1.dp, ink.copy(alpha = UNSELECTED_BORDER_ALPHA)), shape)
    }
}

@Composable
private fun LinkedNodeContent(
    presentation: NodePresentation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    link: com.dian.model.NoteLink,
    viewport: BoardViewport,
    style: NodeCardStyle,
) {
    val canOpen =
        !screen.busy &&
            !screen.dirty &&
            (screen.activeTool == null || screen.activeTool == CanvasTool.BROWSE)
    val open = cardLinkClick(link, screen, controller)
    Column(
        Modifier.fillMaxSize().padding(textInset(presentation.node.dimensions)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            presentation.module?.title.orEmpty(),
            modifier =
                Modifier.clickable(
                    enabled = canOpen,
                    onClickLabel = "打开卡片链接",
                    role = Role.Button,
                    onClick = open,
                ),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        NodeBodyByTier(screen, controller, presentation, viewport, style)
    }
}

internal val NodeInfo.showHiddenCount: Boolean
    get() = collapsed && hiddenDescendants > 0
