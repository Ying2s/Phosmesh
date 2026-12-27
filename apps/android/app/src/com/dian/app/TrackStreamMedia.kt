package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.BodyPreview
import com.dian.model.NoteLink
import com.dian.model.NoteLinkTarget
import com.dian.model.removeMediaReference
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop

private const val STREAM_MEDIA_DECODE_PX = 720
private const val MEDIA_BADGE_BG_ALPHA = 0.58f
private const val VIDEO_SCRIM_ALPHA = 0.28f
private const val PLAY_CIRCLE_ALPHA = 0.72f
private const val DOT_INACTIVE_ALPHA = 0.34f
private val STAGE_EXPANDED_HEIGHT = 196.dp
private val STAGE_COLLAPSED_HEIGHT = 152.dp
private val STAGE_CORNER = 12.dp
private val PLAY_BUTTON_SIZE = 44.dp
private val PLAY_ICON_SIZE = 22.dp
private val DOT_ACTIVE_SIZE = 6.dp
private val DOT_INACTIVE_SIZE = 5.dp
private val COMPACT_PILL_ICON_SIZE = 14.dp
private val REMOVE_BADGE_SIZE = 28.dp
private val REMOVE_BADGE_ICON_SIZE = 15.dp

private data class PendingMediaRemoval(val assetPath: String, val kindLabel: String)

private sealed interface StreamVisualMedia {
    data class Photo(val assetPath: String, val galleryIndex: Int) : StreamVisualMedia

    data class Video(val assetPath: String, val label: String, val startMs: Long?) :
        StreamVisualMedia
}

@Composable
internal fun TrackStreamExpandedMedia(
    moduleId: String,
    title: String,
    preview: BodyPreview,
    mediaHost: AppMediaHost,
) {
    val visuals =
        remember(preview.media) {
            buildList {
                preview.media.thumbnails.forEachIndexed { idx, path ->
                    add(StreamVisualMedia.Photo(assetPath = path, galleryIndex = idx))
                }
                preview.media.videoTargets.forEachIndexed { idx, path ->
                    val label =
                        preview.media.videoLabels.getOrNull(idx).orEmpty().ifBlank {
                            "外部视频 ${idx + 1}"
                        }
                    add(
                        StreamVisualMedia.Video(
                            path,
                            label,
                            preview.media.videoStartMs.takeIf { idx == 0 },
                        )
                    )
                }
            }
        }
    var pendingRemoval by remember(moduleId) { mutableStateOf<PendingMediaRemoval?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (visuals.isNotEmpty()) {
            StreamVisualMediaPager(
                moduleId = moduleId,
                title = title,
                thumbnails = preview.media.thumbnails,
                items = visuals,
                mediaHost = mediaHost,
                onRequestRemove = { path, label ->
                    pendingRemoval = PendingMediaRemoval(path, label)
                },
            )
        }
        StreamSecondaryMediaRow(preview, mediaHost) { path ->
            pendingRemoval = PendingMediaRemoval(path, "语音")
        }
    }
    pendingRemoval?.let { pending ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text("从当前笔记移除该${pending.kindLabel}？") },
            text = { Text("将从此笔记正文移除该引用；未被引用的原文件稍后可在「媒体清理」中释放。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingRemoval = null
                        mediaHost.controller.removeMediaReference(moduleId, pending.assetPath)
                    }
                ) {
                    Text("移除")
                }
            },
            dismissButton = { TextButton(onClick = { pendingRemoval = null }) { Text("取消") } },
        )
    }
}

@Composable
internal fun TrackStreamCollapsedVisualCover(
    moduleId: String,
    title: String,
    preview: BodyPreview,
    mediaHost: AppMediaHost,
) {
    val thumbs = preview.media.thumbnails
    val videos = preview.media.videoTargets
    val totalVisuals = thumbs.size + videos.size
    if (thumbs.isNotEmpty()) {
        val coverPath =
            rememberModuleCoverImage(
                mediaHost = mediaHost,
                workspaceKey = mediaHost.currentWorkspaceKey(),
                moduleId = moduleId,
                thumbnails = thumbs,
            ) ?: return
        val gallery = thumbs.take(MAX_GALLERY_ITEMS).map { ViewingImage(it, title = title) }
        val badge =
            when {
                thumbs.size > 1 && videos.isNotEmpty() -> "${thumbs.size} 图 · ${videos.size} 视频"
                videos.isNotEmpty() -> "1 图 · ${videos.size} 视频"
                thumbs.size > 1 -> "${thumbs.size} 图"
                else -> null
            }
        StreamPhotoCard(
            assetPath = coverPath,
            badgeText = badge,
            height = STAGE_COLLAPSED_HEIGHT,
            mediaHost = mediaHost,
        ) {
            val idx = thumbs.indexOf(coverPath).coerceAtLeast(0)
            mediaHost.openImageGallery(gallery, idx, moduleId = moduleId)
        }
    } else if (videos.isNotEmpty()) {
        val firstVideo = videos.first()
        val label = preview.media.videoLabels.firstOrNull().orEmpty().ifBlank { "外部视频" }
        val badge = if (totalVisuals > 1) "$totalVisuals 视频" else null
        StreamVideoCard(
            assetPath = firstVideo,
            startMs = preview.media.videoStartMs,
            fallbackLabel = label,
            badgeText = badge,
            height = STAGE_COLLAPSED_HEIGHT,
            mediaHost = mediaHost,
        )
    }
}

@Composable
private fun StreamVisualMediaPager(
    moduleId: String,
    title: String,
    thumbnails: List<String>,
    items: List<StreamVisualMedia>,
    mediaHost: AppMediaHost,
    onRequestRemove: ((String, String) -> Unit)? = null,
) {
    val pagerState = rememberPagerState(initialPage = 0) { items.size }
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val gallery =
        remember(thumbnails, title) {
            thumbnails.take(MAX_GALLERY_ITEMS).map { ViewingImage(it, title = title) }
        }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.currentPage }
            .distinctUntilChanged()
            .drop(1)
            .collect { feedback.pulseFeedback(view, HapticStyle.MICRO_TICK) }
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalPager(
            state = pagerState,
            pageSpacing = 8.dp,
            modifier = Modifier.fillMaxWidth().height(STAGE_EXPANDED_HEIGHT),
        ) { page ->
            val counter = if (items.size > 1) "${page + 1} / ${items.size}" else null
            when (val item = items[page]) {
                is StreamVisualMedia.Photo ->
                    StreamPhotoCard(
                        assetPath = item.assetPath,
                        badgeText = counter,
                        height = STAGE_EXPANDED_HEIGHT,
                        mediaHost = mediaHost,
                        onRemove = onRequestRemove?.let { cb -> { cb(item.assetPath, "图片") } },
                    ) {
                        val idx = item.galleryIndex.coerceIn(0, (gallery.size - 1).coerceAtLeast(0))
                        mediaHost.openImageGallery(gallery, idx, moduleId = moduleId)
                    }
                is StreamVisualMedia.Video ->
                    StreamVideoCard(
                        assetPath = item.assetPath,
                        startMs = item.startMs,
                        fallbackLabel = item.label,
                        badgeText = counter,
                        height = STAGE_EXPANDED_HEIGHT,
                        mediaHost = mediaHost,
                        onRemove = onRequestRemove?.let { cb -> { cb(item.assetPath, "视频引用") } },
                    )
            }
        }
        if (items.size > 1) {
            PagerDotIndicators(count = items.size, current = pagerState.currentPage)
        }
    }
}

@Composable
private fun StreamPhotoCard(
    assetPath: String,
    badgeText: String?,
    height: androidx.compose.ui.unit.Dp,
    mediaHost: AppMediaHost,
    onRemove: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val file = mediaHost.resolveAssetFile(assetPath)
    val bitmap by
        produceState<Bitmap?>(
            initialValue = null,
            key1 = "${file?.absolutePath}|${file?.length()}|${file?.lastModified()}",
        ) {
            value = file?.let { MediaBitmapCache.load(it, STREAM_MEDIA_DECODE_PX) }
        }
    Box(
        Modifier.fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(STAGE_CORNER))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable(onClick = onClick)
            .semantics { contentDescription = "查看图片" }
    ) {
        bitmap?.let { loaded ->
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        if (onRemove != null) {
            OverlayRemoveBadge(onRemove, Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        if (badgeText != null) {
            OverlayCornerBadge(badgeText, Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
    }
}

@Composable
private fun StreamVideoCard(
    startMs: Long?,
    assetPath: String,
    fallbackLabel: String,
    badgeText: String?,
    height: androidx.compose.ui.unit.Dp,
    mediaHost: AppMediaHost,
    onRemove: (() -> Unit)? = null,
) {
    val workspace = mediaHost.currentWorkspaceKey()
    val cover = rememberVideoCover(mediaHost, workspace, assetPath, true, STREAM_MEDIA_DECODE_PX)
    val title = cover.descriptor?.displayName?.ifBlank { null } ?: fallbackLabel
    val duration = cover.descriptor?.durationMs?.let { formatDurationMs(it) }
    val footerLabel = if (duration != null) "$title · $duration" else title
    Box(
        Modifier.fillMaxWidth()
            .height(height)
            .clip(RoundedCornerShape(STAGE_CORNER))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .clickable {
                mediaHost.openVideoTarget(
                    assetPath,
                    label = title,
                    origin = VideoOrigin(startMs = startMs),
                )
            }
            .semantics { contentDescription = "播放视频 $title" }
    ) {
        cover.poster?.let { poster ->
            Image(
                bitmap = poster.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = VIDEO_SCRIM_ALPHA)))
        Surface(
            modifier = Modifier.align(Alignment.Center).size(PLAY_BUTTON_SIZE),
            shape = CircleShape,
            color = Color.Black.copy(alpha = PLAY_CIRCLE_ALPHA),
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = AppIcons.Play,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(PLAY_ICON_SIZE),
                )
            }
        }
        if (onRemove != null) {
            OverlayRemoveBadge(onRemove, Modifier.align(Alignment.TopStart).padding(8.dp))
        }
        if (badgeText != null) {
            OverlayCornerBadge(badgeText, Modifier.align(Alignment.TopEnd).padding(8.dp))
        }
        OverlayCornerBadge(
            text = footerLabel,
            modifier = Modifier.align(Alignment.BottomStart).padding(8.dp),
        )
    }
}

@Composable
private fun StreamSecondaryMediaRow(
    preview: BodyPreview,
    mediaHost: AppMediaHost,
    onRemoveAudio: (String) -> Unit,
) {
    val audioTargets = preview.media.audioTargets
    val link = preview.link?.takeIf { it.target is NoteLinkTarget.External }
    if (audioTargets.isEmpty() && link == null) return
    val audioState by mediaHost.audioPlayer.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        audioTargets.forEachIndexed { idx, path ->
            val rawLabel =
                preview.media.audioLabels.getOrNull(idx).orEmpty().ifBlank { "语音 ${idx + 1}" }
            val playing = audioState.activeAssetPath == path && audioState.isPlaying
            CompactAudioPill(
                label = rawLabel,
                playing = playing,
                onTogglePlay = { mediaHost.toggleAudio(path, rawLabel) },
                onRemove = { onRemoveAudio(path) },
            )
        }
        if (link != null) {
            CompactExternalLinkPill(link) { url -> openExternal(context, url) {} }
        }
    }
}

@Composable
private fun CompactAudioPill(
    label: String,
    playing: Boolean,
    onTogglePlay: () -> Unit,
    onRemove: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color =
            if (playing) MaterialTheme.colorScheme.primaryContainer
            else MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(start = 10.dp, end = 6.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Row(
                Modifier.clickable(onClick = onTogglePlay),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = if (playing) AppIcons.Pause else AppIcons.Play,
                    contentDescription = null,
                    tint =
                        if (playing) MaterialTheme.colorScheme.onPrimaryContainer
                        else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(COMPACT_PILL_ICON_SIZE),
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Box(
                Modifier.size(20.dp).clip(CircleShape).clickable(onClick = onRemove).semantics {
                    contentDescription = "移除语音 $label"
                },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = AppIcons.Close,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

@Composable
private fun OverlayRemoveBadge(onRemove: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        onClick = onRemove,
        modifier = modifier.size(REMOVE_BADGE_SIZE).semantics { contentDescription = "从笔记移除此媒体" },
        shape = CircleShape,
        color = Color.Black.copy(alpha = MEDIA_BADGE_BG_ALPHA),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                imageVector = AppIcons.Trash,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(REMOVE_BADGE_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun CompactExternalLinkPill(link: NoteLink, onOpenUrl: (String) -> Unit) {
    val target = link.target as? NoteLinkTarget.External ?: return
    val display = link.label.trim().ifEmpty { target.url }
    Surface(
        onClick = { onOpenUrl(target.url) },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = AppIcons.Link,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(COMPACT_PILL_ICON_SIZE),
            )
            Text(
                text = display,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun OverlayCornerBadge(text: String, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color.Black.copy(alpha = MEDIA_BADGE_BG_ALPHA),
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall,
            color = Color.White,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PagerDotIndicators(count: Int, current: Int) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val activeColor = MaterialTheme.colorScheme.primary
        val inactiveColor =
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DOT_INACTIVE_ALPHA)
        for (idx in 0 until count) {
            val active = idx == current
            Box(
                Modifier.size(if (active) DOT_ACTIVE_SIZE else DOT_INACTIVE_SIZE)
                    .background(if (active) activeColor else inactiveColor, CircleShape)
            )
        }
    }
}
