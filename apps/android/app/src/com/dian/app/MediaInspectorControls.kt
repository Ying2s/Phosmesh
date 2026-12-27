package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.BodyPreview
import com.dian.model.CardDisplayTier
import com.dian.model.CardMediaSummary
import com.dian.model.CardTierLayout
import com.dian.model.LayoutPoint
import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.ScheduleStatus
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

private const val INSPECTOR_COVER_PX = 360
private val INSPECTOR_VIDEO_THUMB_SIZE = 52.dp
private val INSPECTOR_VIDEO_CORNER = 10.dp
private val INSPECTOR_VIDEO_ICON_SIZE = 20.dp
private val INSPECTOR_PLAY_ICON_SIZE = 18.dp
private val INSPECTOR_AUDIO_MIN_HEIGHT = 44.dp

@Composable
internal fun rememberVideoCover(
    host: AppMediaHost,
    workspaceKey: String?,
    assetPath: String,
    active: Boolean,
    maxEdgePx: Int,
): VideoCoverState {
    val cacheVersion by host.videoCache.version.collectAsStateWithLifecycle()
    val state by
        produceState(
            initialValue = VideoCoverState(false, null, null, null),
            key1 = active,
            key2 = workspaceKey,
            key3 = "$assetPath|$cacheVersion",
        ) {
            value =
                if (!active) VideoCoverState(false, null, null, null)
                else host.videoCache.loadCover(workspaceKey, assetPath, maxEdgePx, host)
        }
    return state
}

internal class CardMediaTarget(
    val node: NodeInfo,
    val title: String,
    val media: CardMediaSummary,
)

internal fun buildCardMediaInteraction(
    enabled: Boolean,
    controller: WorkspaceController,
    screen: WorkspaceScreen,
    mediaHost: AppMediaHost,
    target: CardMediaTarget,
): CardMediaInteraction {
    val media = target.media
    val title = target.title
    val moduleId = target.node.module
    val firstAudio = media.audioTargets.firstOrNull()
    val firstLabel = media.audioLabels.firstOrNull().orEmpty().ifBlank { "语音笔记" }
    val firstVideo = media.videoTargets.firstOrNull()
    val firstVideoLabel = media.videoLabels.firstOrNull().orEmpty().ifBlank { "外部视频" }
    val galleryItems =
        media.thumbnails.take(MAX_GALLERY_ITEMS).map { ViewingImage(it, title = title) }
    return CardMediaInteraction(
        enabled = enabled,
        controller = controller,
        screen = screen,
        onImageTap = { path ->
            val idx = media.thumbnails.indexOf(path)
            if (idx in galleryItems.indices) {
                mediaHost.openImageGallery(galleryItems, idx, moduleId = moduleId)
            } else {
                mediaHost.openImage(path, title = title, moduleId = moduleId)
            }
        },
        onVoiceTap = { if (firstAudio != null) mediaHost.toggleAudio(firstAudio, firstLabel) },
        onVideoTap = {
            if (firstVideo != null) {
                mediaHost.openVideoTarget(
                    firstVideo,
                    label = firstVideoLabel,
                    origin = VideoOrigin(target.node, media.videoStartMs),
                )
            }
        },
        moduleId = moduleId,
    )
}

@Composable
internal fun InspectorMediaSection(
    media: CardMediaSummary,
    title: String,
    mediaHost: AppMediaHost,
    node: NodeInfo,
) {
    val moduleId = node.module
    if (media.thumbnails.isNotEmpty()) {
        val galleryItems =
            media.thumbnails.take(MAX_GALLERY_ITEMS).map { ViewingImage(it, title = title) }
        CardThumbnailStrip(media.thumbnails, expanded = true) { path ->
            val idx = media.thumbnails.indexOf(path)
            if (idx in galleryItems.indices) {
                mediaHost.openImageGallery(galleryItems, idx, moduleId = moduleId)
            } else {
                mediaHost.openImage(path, title = title, moduleId = moduleId)
            }
        }
    }
    media.videoTargets.firstOrNull()?.let { firstVideo ->
        InspectorVideoRow(
            firstVideo,
            media.videoLabels.firstOrNull(),
            mediaHost,
            VideoOrigin(node, media.videoStartMs),
        )
    }
    media.audioTargets.firstOrNull()?.let { firstAudio ->
        val label = media.audioLabels.firstOrNull().orEmpty().ifBlank { "语音片段" }
        InspectorAudioButton(firstAudio, label, mediaHost)
    }
}

@Composable
private fun InspectorAudioButton(assetPath: String, label: String, mediaHost: AppMediaHost) {
    val audioState by mediaHost.audioPlayer.state.collectAsStateWithLifecycle()
    val playing = audioState.activeAssetPath == assetPath && audioState.isPlaying
    FilledTonalButton(
        onClick = { mediaHost.toggleAudio(assetPath, label) },
        modifier = Modifier.heightIn(min = INSPECTOR_AUDIO_MIN_HEIGHT),
    ) {
        Icon(
            if (playing) AppIcons.Pause else AppIcons.Play,
            null,
            Modifier.size(INSPECTOR_PLAY_ICON_SIZE),
        )
        Spacer(Modifier.width(AppSpace.tiny))
        Text(if (playing) "暂停 · $label" else "播放 · $label")
    }
}

@Composable
internal fun rememberNodeInViewport(
    viewport: BoardViewport,
    point: LayoutPoint,
    dimensions: NodeGeometry,
): Boolean {
    val visible by
        remember(viewport, point, dimensions) {
            derivedStateOf(structuralEqualityPolicy()) {
                nodeInViewport(viewport, point, dimensions)
            }
        }
    return visible
}

private fun nodeInViewport(
    viewport: BoardViewport,
    point: LayoutPoint,
    dimensions: NodeGeometry,
): Boolean {
    if (viewport.size.width <= 0 || viewport.size.height <= 0) return false
    val topLeft = viewport.project(point)
    val bottomRight =
        viewport.project(LayoutPoint(point.x + dimensions.width, point.y + dimensions.height))
    val width = viewport.size.width.toFloat()
    val height = viewport.size.height.toFloat()
    return bottomRight.x >= 0f && topLeft.x <= width && bottomRight.y >= 0f && topLeft.y <= height
}

@Composable
internal fun ColumnScope.NodeBodyContent(
    node: NodeInfo,
    title: String,
    preview: BodyPreview,
    tier: CardDisplayTier,
    inViewport: Boolean,
    tint: Color,
    ink: Color,
    interaction: CardMediaInteraction,
) {
    val hasVisualMedia =
        preview.media.thumbnails.isNotEmpty() || preview.media.videoTargets.isNotEmpty()
    if (tier != CardDisplayTier.SMALL && hasVisualMedia) {
        CardPrimaryMediaCover(
            CardPrimaryCoverSpec(
                title = title,
                media = preview.media,
                expanded = tier == CardDisplayTier.LARGE,
                inViewport = inViewport,
                interaction = interaction,
            ),
            Modifier.weight(1f, fill = false).fillMaxWidth(),
        )
    } else if (tier != CardDisplayTier.SMALL) {
        val hasMedia =
            preview.media.imageCount + preview.media.audioCount + preview.media.videoCount > 0
        val hasStatus =
            node.pinned ||
                node.collapsed ||
                (node.subcanvas != null && !node.hiddenEntrance) ||
                (node.schedule != null && node.schedule != ScheduleStatus.NORMAL)
        CardStructuredPreview(
            preview = preview,
            tint = tint,
            ink = ink,
            modifier = Modifier.weight(1f, fill = false).fillMaxWidth(),
            maxLinesBudget =
                CardTierLayout.estimateBodyLines(
                    node.dimensions,
                    node.event != null,
                    hasMedia,
                    hasStatus,
                ),
        )
    }
}

@Composable
private fun InspectorVideoRow(
    assetPath: String,
    fallbackLabel: String?,
    mediaHost: AppMediaHost,
    origin: VideoOrigin,
) {
    val cover =
        rememberVideoCover(
            host = mediaHost,
            workspaceKey = mediaHost.currentWorkspaceKey(),
            assetPath = assetPath,
            active = true,
            maxEdgePx = INSPECTOR_COVER_PX,
        )
    val title =
        cover.descriptor?.displayName?.ifBlank { null } ?: fallbackLabel?.ifBlank { null } ?: "外部视频"
    val subtitle = cover.error ?: origin.startMs?.let { "从 ${formatDurationMs(it)} 播放" } ?: "播放视频"
    Surface(
        onClick = { mediaHost.openVideoTarget(assetPath, label = title, origin = origin) },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            InspectorVideoLeadingIcon(cover.poster)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    title,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    subtitle,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                AppIcons.Play,
                contentDescription = "打开视频",
                modifier = Modifier.size(INSPECTOR_PLAY_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun InspectorVideoLeadingIcon(poster: Bitmap?) {
    if (poster != null) {
        VideoPosterBox(
            poster,
            Modifier.size(INSPECTOR_VIDEO_THUMB_SIZE)
                .clip(RoundedCornerShape(INSPECTOR_VIDEO_CORNER)),
        )
    } else {
        Icon(
            AppIcons.Video,
            contentDescription = null,
            modifier = Modifier.size(INSPECTOR_VIDEO_ICON_SIZE),
        )
    }
}
