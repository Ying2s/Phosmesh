package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dian.model.BodyPreview
import com.dian.model.CardInlineSpan
import com.dian.model.CardMediaSummary
import com.dian.model.CardPreviewBlock
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

private const val DEFAULT_CARD_BODY_LINES = 8
private const val QUOTE_BAR_ALPHA = 0.45f
private const val BODY_ALPHA = 0.88f
private const val MEDIA_PILL_ALPHA = 0.16f
private const val INTERACTIVE_PILL_ALPHA = 0.24f
private const val INTERACTIVE_BORDER_ALPHA = 0.36f
private const val CODE_BG_ALPHA = 0.14f
private const val SINGLE_HEADING_MAX_LINES = 4
private const val MAX_ITEM_BLOCK_LINES = 3
private val FADE_HEIGHT = 16.dp
private val EXPANDED_VOICE_MIN_HEIGHT = 40.dp
private val EXPANDED_PILL_MIN_HEIGHT = 36.dp
private val COMPACT_PILL_MIN_HEIGHT = 24.dp
private val EXPANDED_PILL_ICON = 18.dp
private val COMPACT_PILL_ICON = 12.dp

internal class CardMediaInteraction(
    val enabled: Boolean,
    val controller: WorkspaceController,
    val screen: WorkspaceScreen,
    val onImageTap: (String) -> Unit,
    val onVoiceTap: () -> Unit,
    val onVideoTap: () -> Unit,
    val moduleId: String? = null,
)

private class CardPillSpec(
    val label: String,
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val actionLabel: String,
    val minHeight: androidx.compose.ui.unit.Dp,
)

@Composable
internal fun CardStructuredPreview(
    preview: BodyPreview?,
    tint: Color,
    ink: Color,
    modifier: Modifier = Modifier,
    maxLinesBudget: Int = DEFAULT_CARD_BODY_LINES,
) {
    if (preview == null || preview.status != "ready") return
    val hasBlocks = preview.blocks.isNotEmpty()
    val fallback = preview.text?.takeIf { it.isNotBlank() }
    if (!hasBlocks && fallback == null) return
    val visibleBlocks = preview.blocks.take(maxLinesBudget)
    val blockCount = visibleBlocks.size
    val showsFade = preview.cardTruncated || blockCount < preview.blocks.size
    Box(modifier = modifier.fillMaxWidth().clipToBounds()) {
        Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
            if (hasBlocks) {
                val baseLines = maxLinesBudget / blockCount
                val extraLines = maxLinesBudget % blockCount
                visibleBlocks.forEachIndexed { index, block ->
                    val lines = baseLines + if (index < extraLines) 1 else 0
                    StructuredCardBlockRow(block, ink, lines)
                }
            } else if (fallback != null) {
                Text(
                    if (preview.truncated) "$fallback…" else fallback,
                    maxLines = maxLinesBudget,
                    overflow = TextOverflow.Ellipsis,
                    color = ink.copy(alpha = BODY_ALPHA),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        if (showsFade) {
            Box(
                Modifier.align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(FADE_HEIGHT)
                    .background(Brush.verticalGradient(listOf(Color.Transparent, tint)))
            )
        }
    }
}

@Composable
private fun StructuredCardBlockRow(
    block: CardPreviewBlock,
    ink: Color,
    perBlockLines: Int,
) {
    val bodyInk = ink.copy(alpha = BODY_ALPHA)
    when (block) {
        is CardPreviewBlock.Heading ->
            Text(
                buildCardSpans(block.spans, ink),
                maxLines = perBlockLines.coerceAtMost(SINGLE_HEADING_MAX_LINES),
                overflow = TextOverflow.Ellipsis,
                color = ink,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Bold,
            )
        is CardPreviewBlock.Paragraph ->
            Text(
                buildCardSpans(block.spans, bodyInk),
                maxLines = perBlockLines,
                overflow = TextOverflow.Ellipsis,
                color = bodyInk,
                style = MaterialTheme.typography.bodySmall,
            )
        is CardPreviewBlock.Quote -> QuoteCardBlockRow(block, bodyInk, ink, perBlockLines)
        is CardPreviewBlock.Todo -> TodoCardBlockRow(block, bodyInk, perBlockLines)
        is CardPreviewBlock.ListItem ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text("•", color = bodyInk, style = MaterialTheme.typography.bodySmall)
                Text(
                    buildCardSpans(block.spans, bodyInk),
                    maxLines = perBlockLines.coerceAtMost(MAX_ITEM_BLOCK_LINES),
                    overflow = TextOverflow.Ellipsis,
                    color = bodyInk,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
    }
}

@Composable
private fun QuoteCardBlockRow(
    block: CardPreviewBlock.Quote,
    bodyInk: Color,
    ink: Color,
    maxLines: Int,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.width(2.5.dp)
                .height(14.dp)
                .clip(CircleShape)
                .background(ink.copy(alpha = QUOTE_BAR_ALPHA))
        )
        Spacer(Modifier.width(5.dp))
        Text(
            buildCardSpans(block.spans, bodyInk),
            maxLines = maxLines.coerceAtMost(MAX_ITEM_BLOCK_LINES),
            overflow = TextOverflow.Ellipsis,
            color = bodyInk,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun TodoCardBlockRow(block: CardPreviewBlock.Todo, bodyInk: Color, maxLines: Int) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            if (block.checked) AppIcons.TodoDone else AppIcons.TodoOpen,
            contentDescription = null,
            tint = bodyInk,
            modifier = Modifier.padding(top = 2.dp).size(12.dp),
        )
        Text(
            buildCardSpans(block.spans, bodyInk, strikethrough = block.checked),
            maxLines = maxLines.coerceAtMost(MAX_ITEM_BLOCK_LINES),
            overflow = TextOverflow.Ellipsis,
            color = bodyInk,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private fun buildCardSpans(
    spans: List<CardInlineSpan>,
    ink: Color,
    strikethrough: Boolean = false,
): AnnotatedString = buildAnnotatedString {
    spans.forEach { span ->
        val decorations = buildList {
            if (span.underline) add(TextDecoration.Underline)
            if (span.strikethrough || strikethrough) add(TextDecoration.LineThrough)
        }
        val style =
            SpanStyle(
                fontWeight = if (span.bold) FontWeight.Bold else null,
                fontStyle = if (span.italic) FontStyle.Italic else null,
                fontFamily = if (span.code) FontFamily.Monospace else null,
                textDecoration =
                    if (decorations.isEmpty()) null else TextDecoration.combine(decorations),
                background = if (span.code) ink.copy(alpha = CODE_BG_ALPHA) else Color.Unspecified,
            )
        pushStyle(style)
        append(span.text)
        pop()
    }
}

@Composable
internal fun CardMediaSummaryRow(
    media: CardMediaSummary,
    expanded: Boolean,
    ink: Color,
    audioPlaying: Boolean = false,
    interaction: CardMediaInteraction,
) {
    val total = media.imageCount + media.audioCount + media.videoCount
    if (total == 0) return
    FlowRow(
        horizontalArrangement =
            Arrangement.spacedBy(if (expanded) 6.dp else 4.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (media.imageCount > 0) {
            CardImagePill(media, expanded, ink, interaction)
        }
        if (media.audioCount > 0) {
            CardVoicePill(media, expanded, ink, audioPlaying, interaction)
        }
        if (media.videoCount > 0) {
            CardVideoPill(media, expanded, ink, interaction)
        }
    }
}

@Composable
internal fun CardVoicePill(
    media: CardMediaSummary,
    expanded: Boolean,
    ink: Color,
    playing: Boolean,
    interaction: CardMediaInteraction,
) {
    val voiceName = media.audioLabels.firstOrNull()
    val label =
        when {
            expanded && !voiceName.isNullOrBlank() -> {
                val action = if (playing) "播放中" else "语音"
                "$action · $voiceName"
            }
            playing -> "播放中 ${media.audioCount}"
            else -> "音 ${media.audioCount}"
        }
    InteractiveCardPill(
        spec =
            CardPillSpec(
                label = label,
                icon = if (playing) AppIcons.Pause else AppIcons.Play,
                actionLabel = "播放或暂停语音",
                minHeight = if (expanded) EXPANDED_VOICE_MIN_HEIGHT else COMPACT_PILL_MIN_HEIGHT,
            ),
        ink = ink,
        expanded = expanded,
        interaction = interaction,
        onTap = interaction.onVoiceTap,
    )
}

@Composable
private fun CardImagePill(
    media: CardMediaSummary,
    expanded: Boolean,
    ink: Color,
    interaction: CardMediaInteraction,
) {
    val host = LocalMediaHost.current
    val workspaceKey = interaction.screen.scene?.workspace ?: interaction.screen.treeUri
    val coverImage =
        rememberModuleCoverImage(host, workspaceKey, interaction.moduleId, media.thumbnails)
    val label = if (expanded) "图片 ${media.imageCount}" else "图 ${media.imageCount}"
    if (coverImage == null) {
        MediaCountPill(label, ink, expanded)
    } else {
        InteractiveCardPill(
            spec =
                CardPillSpec(
                    label = label,
                    icon = AppIcons.Photo,
                    actionLabel = "查看大图",
                    minHeight = if (expanded) EXPANDED_PILL_MIN_HEIGHT else COMPACT_PILL_MIN_HEIGHT,
                ),
            ink = ink,
            expanded = expanded,
            interaction = interaction,
            onTap = { interaction.onImageTap(coverImage) },
        )
    }
}

@Composable
private fun CardVideoPill(
    media: CardMediaSummary,
    expanded: Boolean,
    ink: Color,
    interaction: CardMediaInteraction,
) {
    val firstVideo = media.videoTargets.firstOrNull()
    val videoName = media.videoLabels.firstOrNull()
    val label =
        if (expanded && !videoName.isNullOrBlank()) "视频 · $videoName"
        else if (expanded) "视频 ${media.videoCount}" else "影 ${media.videoCount}"
    if (firstVideo == null) {
        MediaCountPill(label, ink, expanded)
    } else {
        InteractiveCardPill(
            spec =
                CardPillSpec(
                    label = label,
                    icon = AppIcons.Video,
                    actionLabel = "打开视频",
                    minHeight = if (expanded) EXPANDED_PILL_MIN_HEIGHT else COMPACT_PILL_MIN_HEIGHT,
                ),
            ink = ink,
            expanded = expanded,
            interaction = interaction,
            onTap = interaction.onVideoTap,
        )
    }
}

@Composable
private fun MediaCountPill(label: String, ink: Color, expanded: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = ink.copy(alpha = MEDIA_PILL_ALPHA),
        contentColor = ink,
    ) {
        Text(
            label,
            Modifier.padding(horizontal = if (expanded) 8.dp else 5.dp, vertical = 3.dp),
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun InteractiveCardPill(
    spec: CardPillSpec,
    ink: Color,
    expanded: Boolean,
    interaction: CardMediaInteraction,
    onTap: () -> Unit,
) {
    val iconSize = if (expanded) EXPANDED_PILL_ICON else COMPACT_PILL_ICON
    val hPad = if (expanded) 12.dp else 5.dp
    val vPad = if (expanded) 6.dp else 3.dp
    Surface(
        shape = CircleShape,
        color = ink.copy(alpha = INTERACTIVE_PILL_ALPHA),
        contentColor = ink,
        border = BorderStroke(1.dp, ink.copy(alpha = INTERACTIVE_BORDER_ALPHA)),
        modifier =
            Modifier.heightIn(min = spec.minHeight)
                .semantics {
                    contentDescription = spec.label
                    if (interaction.enabled) {
                        onClick(spec.actionLabel) {
                            onTap()
                            true
                        }
                    }
                }
                .canvasMediaTap(
                    interaction.enabled,
                    interaction.controller,
                    interaction.screen,
                    onTap,
                ),
    ) {
        Row(
            Modifier.padding(horizontal = hPad, vertical = vPad),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(spec.icon, contentDescription = null, modifier = Modifier.size(iconSize))
            Text(
                spec.label,
                style =
                    if (expanded) MaterialTheme.typography.labelMedium
                    else MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
