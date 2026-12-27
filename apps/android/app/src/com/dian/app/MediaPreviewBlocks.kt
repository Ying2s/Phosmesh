package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.VideoDescriptor
import com.dian.model.readVideoDescriptor

private const val MAX_PREVIEW_IMAGE_PX = 1280
private val MAX_IMAGE_HEIGHT = 240.dp
private val MAX_POSTER_HEIGHT = 180.dp
private val CORNER_RADIUS = 12.dp
private val MEDIA_ICON_SIZE = 18.dp
private val PLAY_ICON_SIZE = 20.dp
private val AUDIO_BUTTON_MIN_HEIGHT = 48.dp

@Composable
internal fun MediaImagePreviewBlock(
    block: MarkdownBlock.MediaImage,
    galleryItems: List<ViewingImage> = emptyList(),
    galleryIndex: Int = 0,
) {
    val mediaHost = LocalMediaHost.current
    val resolvedPath = resolvePreviewAssetPath(mediaHost, block.assetPath, block.fallbackAssetPath)
    val file = mediaHost.resolveAssetFile(resolvedPath)
    val bitmap by
        produceState<Bitmap?>(
            initialValue = null,
            key1 = "${file?.absolutePath}|${file?.length()}|${file?.lastModified()}",
        ) {
            value = file?.let { MediaBitmapCache.load(it, MAX_PREVIEW_IMAGE_PX) }
        }
    Surface(
        onClick = {
            val fallback = ViewingImage(resolvedPath, block.fallbackAssetPath, block.alt)
            mediaHost.openImageGallery(galleryItems, galleryIndex, fallback)
        },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            val loaded = bitmap
            if (loaded != null) {
                Image(
                    bitmap = loaded.asImageBitmap(),
                    contentDescription = block.alt.ifBlank { "笔记图片" },
                    contentScale = ContentScale.Fit,
                    modifier =
                        Modifier.fillMaxWidth()
                            .heightIn(max = MAX_IMAGE_HEIGHT)
                            .clip(RoundedCornerShape(CORNER_RADIUS)),
                )
            } else {
                Text(
                    if (file == null) "图片暂不可预览（${resolvedPath}）" else "正在加载图片…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            val caption =
                listOfNotNull(
                        block.alt.takeIf { it.isNotBlank() },
                        "点击查看大图".takeIf { loaded != null },
                    )
                    .joinToString(" · ")
            if (caption.isNotBlank()) {
                Text(
                    caption,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun MediaAudioPreviewBlock(block: MarkdownBlock.MediaAudio) {
    val mediaHost = LocalMediaHost.current
    val resolvedPath = resolvePreviewAssetPath(mediaHost, block.assetPath, block.fallbackAssetPath)
    val audioState by mediaHost.audioPlayer.state.collectAsStateWithLifecycle()
    val isCurrent = audioState.activeAssetPath == resolvedPath
    val isPlayingHere = isCurrent && audioState.isPlaying
    val errorHere = if (isCurrent) audioState.failure?.message else null
    val title = block.label.ifBlank { "语音片段" }
    Surface(
        onClick = { mediaHost.toggleAudio(resolvedPath, title) },
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color =
            if (isCurrent && audioState.failure == null) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            },
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(MEDIA_ICON_SIZE))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(title, style = MaterialTheme.typography.labelLarge)
                val statusText =
                    errorHere
                        ?: if (isCurrent && audioState.durationMs > 0) {
                            "${formatDurationMs(audioState.positionMs.toLong())} / ${formatDurationMs(audioState.durationMs.toLong())}"
                        } else {
                            resolvedPath
                        }
                Text(
                    statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color =
                        if (errorHere != null) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            FilledTonalButton(
                onClick = { mediaHost.toggleAudio(resolvedPath, title) },
                modifier = Modifier.heightIn(min = AUDIO_BUTTON_MIN_HEIGHT),
                contentPadding = PaddingValues(horizontal = AppSpace.medium, vertical = 10.dp),
            ) {
                Icon(
                    if (isPlayingHere) AppIcons.Pause else AppIcons.Play,
                    contentDescription = null,
                    modifier = Modifier.size(PLAY_ICON_SIZE),
                )
                Spacer(Modifier.width(AppSpace.tiny))
                Text(if (isPlayingHere) "暂停" else "播放")
            }
        }
    }
}

@Composable
internal fun MediaVideoPreviewBlock(block: MarkdownBlock.MediaVideo) {
    val mediaHost = LocalMediaHost.current
    val context = LocalContext.current
    val resolvedPath = resolvePreviewAssetPath(mediaHost, block.assetPath, block.fallbackAssetPath)
    val screen by mediaHost.controller.state.collectAsStateWithLifecycle()
    val cacheVersion by mediaHost.videoCache.version.collectAsStateWithLifecycle()
    var descriptor by remember(resolvedPath) { mutableStateOf<VideoDescriptor?>(null) }
    var loadError by remember(resolvedPath) { mutableStateOf<String?>(null) }
    LaunchedEffect(resolvedPath, cacheVersion, screen.notice, screen.treeUri) {
        mediaHost.controller
            .readVideoDescriptor(resolvedPath)
            .onSuccess {
                descriptor = it
                loadError = null
            }
            .onFailure {
                descriptor = null
                loadError = it.message ?: "无法读取外部视频描述"
            }
    }
    val activeDescriptor = descriptor
    val canOpen =
        remember(activeDescriptor?.uri, screen.notice) {
            activeDescriptor?.let { MediaVideoPipeline.canReadVideoUri(context, it.uri) } ?: false
        }
    VideoPreviewCard(
        label = block.label,
        assetPath = resolvedPath,
        uiState = VideoCardUiState(activeDescriptor, canOpen, loadError),
        mediaHost = mediaHost,
    )
}

private fun resolvePreviewAssetPath(
    mediaHost: AppMediaHost,
    primary: String,
    fallback: String?,
): String =
    if (mediaHost.resolveAssetFile(primary) != null) primary
    else fallback?.takeIf { mediaHost.resolveAssetFile(it) != null } ?: primary

private class VideoCardUiState(
    val descriptor: VideoDescriptor?,
    val canOpen: Boolean,
    val loadError: String?,
)

@Composable
private fun VideoPreviewCard(
    label: String,
    assetPath: String,
    uiState: VideoCardUiState,
    mediaHost: AppMediaHost,
) {
    val descriptor = uiState.descriptor
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.small),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Column(
                Modifier.fillMaxWidth().clickable {
                    if (descriptor != null) mediaHost.openVideo(assetPath, descriptor, label)
                    else mediaHost.openVideoTarget(assetPath, label = label)
                },
                verticalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                VideoPosterThumbnail(descriptor?.poster, label, mediaHost)
                VideoMetadataRow(label, assetPath, uiState)
            }
            VideoActionRow(assetPath, uiState, mediaHost)
        }
    }
}

@Composable
private fun VideoPosterThumbnail(posterPath: String?, label: String, mediaHost: AppMediaHost) {
    val posterFile = posterPath?.let(mediaHost::resolveAssetFile)
    val posterBitmap by
        produceState<Bitmap?>(
            initialValue = null,
            key1 = posterFile?.absolutePath,
            key2 = posterFile?.length(),
        ) {
            value = posterFile?.let { MediaBitmapCache.load(it, MAX_POSTER_LONG_EDGE_PX) }
        }
    val loadedPoster = posterBitmap ?: return
    Image(
        bitmap = loadedPoster.asImageBitmap(),
        contentDescription = label.ifBlank { "外部视频封面" },
        contentScale = ContentScale.Crop,
        modifier =
            Modifier.fillMaxWidth()
                .heightIn(max = MAX_POSTER_HEIGHT)
                .clip(RoundedCornerShape(CORNER_RADIUS)),
    )
}

@Composable
private fun VideoMetadataRow(label: String, assetPath: String, uiState: VideoCardUiState) {
    val descriptor = uiState.descriptor
    val subtitle =
        when {
            uiState.loadError != null -> uiState.loadError
            descriptor == null -> assetPath
            uiState.canOpen ->
                descriptor.durationMs?.let { "外部本地视频 · ${formatDurationMs(it)}" } ?: "外部本地视频"
            else -> "视频读取权限已丢失或原文件已移动，原视频不进入工作区备份"
        }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Icon(AppIcons.Video, contentDescription = null, modifier = Modifier.size(MEDIA_ICON_SIZE))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                descriptor?.displayName?.ifBlank { label } ?: label.ifBlank { "外部视频" },
                style = MaterialTheme.typography.labelLarge,
            )
            Text(
                subtitle,
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (!uiState.canOpen) MaterialTheme.colorScheme.error
                    else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun VideoActionRow(assetPath: String, uiState: VideoCardUiState, mediaHost: AppMediaHost) {
    val descriptor = uiState.descriptor
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        if (descriptor != null && uiState.canOpen) {
            FilledTonalButton(onClick = { mediaHost.openVideo(assetPath, descriptor) }) {
                Text("打开视频")
            }
        }
        OutlinedButton(onClick = { mediaHost.rebindVideo(assetPath) }) { Text("重新选择视频") }
        OutlinedButton(onClick = { mediaHost.rebindVideo(assetPath, fromDocuments = true) }) {
            Text("从文件持久关联")
        }
    }
}
