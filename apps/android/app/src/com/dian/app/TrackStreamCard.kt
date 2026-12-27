package com.dian.app

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dian.model.BodyPreview
import com.dian.model.NodeInfo
import com.dian.model.NoteLinkTarget
import com.dian.model.ScheduleStatus

private const val ENTRY_COLLAPSED_LINES = 8
private const val ENTRY_EXPANDED_LINES = 48
private const val EXPANDABLE_TEXT_CHARS = 120
private const val ACTIVE_BORDER_ALPHA = 0.86f
private const val IDLE_BORDER_ALPHA = 0.48f
private val HIGHLIGHT_BORDER_WIDTH = 1.8.dp
private val IDLE_BORDER_WIDTH = 1.2.dp
private val DATE_COL_WIDTH = 44.dp

internal class TrackEntryBodySpec(
    val node: NodeInfo,
    val title: String,
    val preview: BodyPreview?,
    val expanded: Boolean,
    val surfaceColor: Color,
    val collapsedLines: Int,
    val expandedLines: Int,
)

@Composable
internal fun TrackStreamEntryCard(
    entry: TrackStreamEntry,
    highlighted: Boolean,
    maxCollapsedHeight: Dp,
    ctx: TrackTreeRenderContext,
) {
    val bodyExpanded = entry.node.id in ctx.expandedBodies
    val childrenExpanded = entry.node.id in ctx.expandedBranches
    val dark = isSystemInDarkTheme()
    val nodeAccent = resolveReadableNodeAccent(entry.module?.color, ctx.trackAccent, dark)
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLowest
    val border =
        BorderStroke(
            if (highlighted) HIGHLIGHT_BORDER_WIDTH else IDLE_BORDER_WIDTH,
            nodeAccent.copy(alpha = if (highlighted) ACTIVE_BORDER_ALPHA else IDLE_BORDER_ALPHA),
        )
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val bodySpec =
        TrackEntryBodySpec(
            entry.node,
            entry.title,
            entry.preview,
            bodyExpanded,
            surfaceColor,
            ENTRY_COLLAPSED_LINES,
            ENTRY_EXPANDED_LINES,
        )
    Column(modifier = Modifier.fillMaxWidth().animateContentSize()) {
        Surface(
            modifier =
                Modifier.fillMaxWidth().clickable {
                    feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                    ctx.callbacks.onToggleBodyExpand(entry.node.id)
                },
            shape = MaterialTheme.shapes.large,
            color = surfaceColor,
            border = border,
            tonalElevation = if (highlighted) 2.dp else 0.dp,
        ) {
            Column(
                Modifier.fillMaxWidth()
                    .then(
                        if (bodyExpanded) Modifier else Modifier.heightIn(max = maxCollapsedHeight)
                    )
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                EntryCardHeader(entry, nodeAccent, ctx.callbacks)
                TrackEntryBodySection(bodySpec) { ctx.callbacks.onOpenFullEditor(entry.node) }
                EntryCardFooter(entry, bodyExpanded, childrenExpanded, nodeAccent, ctx.callbacks)
            }
        }
        if (childrenExpanded && entry.directChildren.isNotEmpty()) {
            TrackChildTreeBranch(entry.directChildren, depth = 1, ctx = ctx, dark = dark)
        }
    }
}

@Composable
private fun EntryCardHeader(
    entry: TrackStreamEntry,
    trackAccent: Color,
    callbacks: TrackStreamCardCallbacks,
) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(
            modifier = Modifier.width(DATE_COL_WIDTH),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = entry.dayText,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                color = trackAccent,
                maxLines = 1,
            )
            Text(
                text = entry.weekdayText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            EntryMetaRow(entry, callbacks)
        }
        Surface(
            onClick = {
                feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                callbacks.onQuickEdit(entry.node)
            },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
        ) {
            Text(
                text = "编辑",
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun EntryMetaRow(entry: TrackStreamEntry, callbacks: TrackStreamCardCallbacks) {
    val schedule = entry.node.schedule?.takeIf { it != ScheduleStatus.NORMAL }
    val time = entry.timeText
    if (schedule == null && time == null) return
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (time != null) {
            Text(
                text = time,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (schedule != null) {
            Surface(
                onClick = { callbacks.onRequestAppointmentToggle(entry.node, entry.title) },
                shape = CircleShape,
                color = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    text = scheduleShortLabel(schedule),
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
        }
    }
}

@Composable
internal fun TrackEntryBodySection(spec: TrackEntryBodySpec, onOpenFullEditor: () -> Unit) {
    val preview = spec.preview
    val placeholder =
        when {
            preview == null || preview.status != "ready" -> "正在加载内容…"
            !preview.hasAnyContent() -> "暂无正文内容，点击右上角「编辑」写点什么…"
            else -> null
        }
    if (placeholder != null) {
        Text(
            text = placeholder,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    val readyPreview = checkNotNull(preview)
    val ink = MaterialTheme.colorScheme.onSurface
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TrackEntryTextBlock(spec, readyPreview, ink)
        TrackEntryMediaBlock(spec, readyPreview)
        if (spec.expanded && readyPreview.truncated) {
            TextButton(onClick = onOpenFullEditor) { Text("正文较长，在完整编辑器中阅读全文 ↗") }
        }
    }
}

@Composable
private fun TrackEntryTextBlock(spec: TrackEntryBodySpec, preview: BodyPreview, ink: Color) {
    val hasText = !preview.text.isNullOrBlank()
    if (spec.expanded && preview.cardTruncated && hasText) {
        Text(
            text = preview.text.orEmpty().trim(),
            style = MaterialTheme.typography.bodyMedium,
            color = ink,
        )
    } else if (preview.blocks.isNotEmpty() || hasText) {
        CardStructuredPreview(
            preview = preview,
            tint = spec.surfaceColor,
            ink = ink,
            modifier = Modifier.fillMaxWidth(),
            maxLinesBudget = if (spec.expanded) spec.expandedLines else spec.collapsedLines,
        )
    }
}

@Composable
private fun TrackEntryMediaBlock(spec: TrackEntryBodySpec, preview: BodyPreview) {
    val mediaHost = LocalMediaHost.current
    if (spec.expanded && preview.hasDisplayableMedia()) {
        TrackStreamExpandedMedia(spec.node.module, spec.title, preview, mediaHost)
    } else if (preview.media.thumbnails.isNotEmpty() || preview.media.videoTargets.isNotEmpty()) {
        TrackStreamCollapsedVisualCover(spec.node.module, spec.title, preview, mediaHost)
    }
}

private fun BodyPreview.hasDisplayableMedia(): Boolean =
    media.thumbnails.isNotEmpty() ||
        media.videoTargets.isNotEmpty() ||
        media.audioTargets.isNotEmpty() ||
        link?.target is NoteLinkTarget.External

private fun BodyPreview.hasAnyContent(): Boolean =
    blocks.isNotEmpty() || !text.isNullOrBlank() || hasDisplayableMedia()

@Composable
private fun EntryCardFooter(
    entry: TrackStreamEntry,
    bodyExpanded: Boolean,
    childrenExpanded: Boolean,
    trackAccent: Color,
    callbacks: TrackStreamCardCallbacks,
) {
    val expandable = isPreviewExpandable(entry.preview)
    if (!bodyExpanded && !expandable && entry.directChildren.isEmpty()) return
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (entry.directChildren.isNotEmpty()) {
            TrackChildBranchTogglePill(
                childCount = entry.directChildren.size,
                expanded = childrenExpanded,
                accent = trackAccent,
                onClick = { callbacks.onToggleChildrenExpand(entry.node.id) },
            )
        } else {
            Box(Modifier.width(1.dp))
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (bodyExpanded) {
                Text(
                    text = "画布定位",
                    modifier =
                        Modifier.clickable { callbacks.onFocusInCanvas(entry.node.id) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = trackAccent,
                )
                Text(
                    text = "完整详情 ↗",
                    modifier =
                        Modifier.clickable { callbacks.onOpenFullEditor(entry.node) }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (expandable || bodyExpanded) {
                Text(
                    text = if (bodyExpanded) "收起预览 ▴" else "展开预览 ▾",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

private fun isPreviewExpandable(preview: BodyPreview?): Boolean {
    if (preview == null) return false
    val hasRichMedia =
        preview.media.thumbnails.size + preview.media.videoTargets.size > 1 ||
            preview.media.audioCount > 0 ||
            preview.media.videoCount > 0 ||
            preview.link?.target is NoteLinkTarget.External
    return preview.truncated ||
        preview.cardTruncated ||
        (preview.text?.length ?: 0) > EXPANDABLE_TEXT_CHARS ||
        hasRichMedia
}
