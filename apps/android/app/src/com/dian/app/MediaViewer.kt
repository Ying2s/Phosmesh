package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private const val CARD_THUMB_PX = 360
private const val STRIP_VIDEO_SCRIM_ALPHA = 0.6f
private const val MAX_CARD_THUMBS = 2
private val EXPANDED_THUMB_HEIGHT = 72.dp
private val MEDIUM_THUMB_HEIGHT = 44.dp
private val STRIP_THUMB_SIZE = 72.dp
private val STRIP_AUDIO_MIN_HEIGHT = 44.dp
private val THUMB_CORNER = 10.dp
private val STRIP_ICON_SIZE = 22.dp
private val STRIP_BADGE_PAD = 4.dp
private val STRIP_VIDEO_BADGE_SIZE = 22.dp
private val STRIP_VIDEO_PLAY_ICON = 13.dp

@Composable
internal fun CardThumbnailStrip(
    thumbnails: List<String>,
    expanded: Boolean,
    onImageTap: (String) -> Unit,
) {
    val visible = thumbnails.take(if (expanded) MAX_CARD_THUMBS else 1)
    if (visible.isEmpty()) return
    val height = if (expanded) EXPANDED_THUMB_HEIGHT else MEDIUM_THUMB_HEIGHT
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        visible.forEach { path ->
            CardThumbnailItem(path, Modifier.weight(1f).height(height), onImageTap)
        }
    }
}

@Composable
private fun CardThumbnailItem(
    assetPath: String,
    modifier: Modifier,
    onImageTap: (String) -> Unit,
) {
    val host = LocalMediaHost.current
    val file = host.resolveAssetFile(assetPath)
    val bitmap by
        produceState<Bitmap?>(
            initialValue = null,
            key1 = "${file?.absolutePath}|${file?.length()}|${file?.lastModified()}",
        ) {
            value = file?.let { MediaBitmapCache.load(it, CARD_THUMB_PX) }
        }
    val shape = RoundedCornerShape(THUMB_CORNER)
    Surface(
        onClick = { onImageTap(assetPath) },
        modifier = modifier.semantics { contentDescription = "查看图片" },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = "查看图片",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    AppIcons.Photo,
                    contentDescription = "查看图片",
                    modifier = Modifier.size(STRIP_ICON_SIZE),
                )
            }
        }
    }
}

@Composable
internal fun AttachedMediaPreviewStrip(
    markdown: String,
    notePath: String?,
    modifier: Modifier = Modifier,
) {
    val host = LocalMediaHost.current
    val blocks = remember(markdown, notePath) { parseMarkdownBlocks(markdown, notePath) }
    val mediaBlocks =
        remember(blocks) {
            blocks.filter {
                it is MarkdownBlock.MediaImage ||
                    it is MarkdownBlock.MediaVideo ||
                    it is MarkdownBlock.MediaAudio
            }
        }
    if (mediaBlocks.isEmpty()) return
    val galleryItems = remember(mediaBlocks) { markdownImageGallery(mediaBlocks) }
    var imageIdx = 0
    val audioState by host.audioPlayer.state.collectAsStateWithLifecycle()
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        mediaBlocks.forEach { block ->
            when (block) {
                is MarkdownBlock.MediaImage -> {
                    val currentIndex = imageIdx++
                    StripImageThumb(block, galleryItems, currentIndex, host)
                }
                is MarkdownBlock.MediaVideo -> StripVideoThumb(block, host)
                is MarkdownBlock.MediaAudio -> {
                    val resolved =
                        host.resolvePreferredAssetPath(block.assetPath, block.fallbackAssetPath)
                    val playing = audioState.activeAssetPath == resolved && audioState.isPlaying
                    val title = block.label.ifBlank { "语音片段" }
                    FilledTonalButton(
                        onClick = { host.toggleAudio(resolved, title) },
                        modifier = Modifier.heightIn(min = STRIP_AUDIO_MIN_HEIGHT),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                    ) {
                        Icon(
                            if (playing) AppIcons.Pause else AppIcons.Play,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(AppSpace.tiny))
                        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                else -> Unit
            }
        }
    }
}

@Composable
private fun StripVideoThumb(block: MarkdownBlock.MediaVideo, host: AppMediaHost) {
    val resolved = host.resolvePreferredAssetPath(block.assetPath, block.fallbackAssetPath)
    val cover = rememberVideoCover(host, host.currentWorkspaceKey(), resolved, true, CARD_THUMB_PX)
    val shape = RoundedCornerShape(THUMB_CORNER)
    val description =
        cover.descriptor?.displayName?.ifBlank { null } ?: block.label.ifBlank { null } ?: "打开视频"
    Surface(
        onClick = { host.openVideoTarget(block.assetPath, block.fallbackAssetPath, block.label) },
        modifier = Modifier.size(STRIP_THUMB_SIZE),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val poster = cover.poster
            if (poster != null) {
                Image(
                    bitmap = poster.asImageBitmap(),
                    contentDescription = description,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    AppIcons.Video,
                    contentDescription = description,
                    modifier = Modifier.size(STRIP_ICON_SIZE),
                )
            }
            Box(
                Modifier.align(Alignment.BottomEnd)
                    .padding(STRIP_BADGE_PAD)
                    .size(STRIP_VIDEO_BADGE_SIZE)
                    .clip(CircleShape)
                    .background(Color.Black.copy(alpha = STRIP_VIDEO_SCRIM_ALPHA)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    AppIcons.Play,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(STRIP_VIDEO_PLAY_ICON),
                )
            }
        }
    }
}

@Composable
private fun StripImageThumb(
    block: MarkdownBlock.MediaImage,
    galleryItems: List<ViewingImage>,
    galleryIndex: Int,
    host: AppMediaHost,
) {
    val resolved =
        if (host.resolveAssetFile(block.assetPath) != null) block.assetPath
        else block.fallbackAssetPath ?: block.assetPath
    val file = host.resolveAssetFile(resolved)
    val bitmap by
        produceState<Bitmap?>(
            initialValue = null,
            key1 = file?.absolutePath,
            key2 = file?.length(),
            key3 = file?.lastModified(),
        ) {
            value = file?.let { MediaBitmapCache.load(it, CARD_THUMB_PX) }
        }
    val shape = RoundedCornerShape(THUMB_CORNER)
    Surface(
        onClick = {
            if (galleryIndex in galleryItems.indices) {
                host.openImageGallery(galleryItems, galleryIndex)
            } else {
                host.openImage(resolved, block.fallbackAssetPath, block.alt)
            }
        },
        modifier = Modifier.size(STRIP_THUMB_SIZE),
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded.asImageBitmap(),
                contentDescription = block.alt.ifBlank { "查看图片" },
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(AppIcons.Photo, contentDescription = "查看图片", modifier = Modifier.size(22.dp))
            }
        }
    }
}
