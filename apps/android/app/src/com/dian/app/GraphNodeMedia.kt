package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.BodyPreview
import com.dian.model.CanvasTool
import com.dian.model.CardDisplayTier
import com.dian.model.CardMediaSummary
import com.dian.model.CardTierLayout
import com.dian.model.NodeInfo
import com.dian.model.NodeShape
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

private const val CIRCLE_BADGE_EDGE_INSET = 0.08
private const val OVERLAY_BADGE_SCRIM_ALPHA = 0.48f
private val OVERLAY_TITLE_MAX_WIDTH = 104.dp

@Composable
internal fun FullBleedMediaNodeContent(
    presentation: NodePresentation,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    viewport: BoardViewport,
    onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
    preview: BodyPreview,
) {
    val node = presentation.node
    val dimensions = node.dimensions
    val density = LocalDensity.current
    val tier = CardTierLayout.classify(dimensions, density.fontScale)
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
    val edgePad =
        if (dimensions.shape == NodeShape.CIRCLE) (dimensions.height * CIRCLE_BADGE_EDGE_INSET).dp
        else 6.dp
    Box(Modifier.fillMaxSize()) {
        CardPrimaryMediaCover(
            spec =
                CardPrimaryCoverSpec(
                    title = title,
                    media = preview.media,
                    expanded = tier == CardDisplayTier.LARGE,
                    inViewport = rememberNodeInViewport(viewport, presentation.point, dimensions),
                    interaction = interaction,
                    fullBleed = true,
                    directTapOpensMedia = true,
                ),
            modifier = Modifier.fillMaxSize(),
        )
        FullBleedScheduleCornerBadge(
            node = node,
            title = title,
            edgePad = edgePad,
            screen = screen,
            controller = controller,
            onRequestAppointmentToggle = onRequestAppointmentToggle,
        )
        FullBleedBottomOverlay(
            node = node,
            explicitTitle = presentation.module?.title?.trim().orEmpty(),
            media = preview.media,
            audioPlaying = audioPlaying,
            interaction = interaction,
            modifier =
                Modifier.align(Alignment.BottomCenter)
                    .padding(bottom = edgePad, start = 6.dp, end = 6.dp),
        )
    }
}

@Composable
private fun BoxScope.FullBleedScheduleCornerBadge(
    node: NodeInfo,
    title: String,
    edgePad: Dp,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    onRequestAppointmentToggle: (NodeInfo, String) -> Unit,
) {
    val schedule = node.schedule?.takeIf { it != ScheduleStatus.NORMAL } ?: return
    val motion = LocalCanvasMotion.current
    val celebration = motion.activeCelebrations[node.id]
    val scheduleAction =
        scheduleBadgeAction(node, title, screen, controller, onRequestAppointmentToggle) {
            targetId,
            targetStatus ->
            screen.scene?.let { motion.armScheduleCompletion(it, targetId, targetStatus) }
        }
    val circle = node.dimensions.shape == NodeShape.CIRCLE
    Box(
        Modifier.align(if (circle) Alignment.TopCenter else Alignment.TopEnd)
            .padding(top = edgePad, end = if (circle) 0.dp else edgePad)
    ) {
        ScheduleCardBadge(
            schedule,
            scheduleAction,
            compactIconOnly = true,
            celebration = celebration,
        )
    }
}

@Composable
private fun FullBleedBottomOverlay(
    node: NodeInfo,
    explicitTitle: String,
    media: CardMediaSummary,
    audioPlaying: Boolean,
    interaction: CardMediaInteraction,
    modifier: Modifier = Modifier,
) {
    val hasTitle = explicitTitle.isNotEmpty()
    val hasEntrance = node.subcanvas != null && !node.hiddenEntrance
    val hasMediaBadge = media.audioCount > 0 || media.imageCount > 1
    val hasStatus = node.pinned || node.collapsed || hasEntrance
    if (!hasTitle && !hasMediaBadge && !hasStatus) return
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color.Black.copy(alpha = OVERLAY_BADGE_SCRIM_ALPHA),
        contentColor = Color.White,
    ) {
        FlowRow(
            Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            horizontalArrangement =
                Arrangement.spacedBy(AppSpace.tiny, Alignment.CenterHorizontally),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            if (hasTitle) {
                Text(
                    text = explicitTitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier =
                        Modifier.widthIn(max = OVERLAY_TITLE_MAX_WIDTH).clearAndSetSemantics {},
                )
            }
            if (media.imageCount > 1) NodeBadge("${media.imageCount} 图", Color.White)
            if (media.audioCount > 0) {
                CardVoicePill(media, expanded = false, ink = Color.White, audioPlaying, interaction)
            }
            if (node.pinned) {
                Icon(
                    AppIcons.Pin,
                    contentDescription = null,
                    modifier = Modifier.size(11.dp).padding(vertical = 2.dp),
                )
            }
            if (hasEntrance) NodeBadge("进入子画布 ›", Color.White)
            if (node.showHiddenCount) NodeBadge("隐藏 ${node.hiddenDescendants} 个后代", Color.White)
        }
    }
}
