package com.dian.app

import android.graphics.Bitmap
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.CanvasGestureBinding
import com.dian.model.CanvasTool
import com.dian.model.CardMediaSummary
import com.dian.model.GesturePhase
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

private const val COVER_IMAGE_PX = 360
private const val COVER_BORDER_ALPHA = 0.24f
private const val COVER_SCRIM_ALPHA = 0.56f
private const val COVER_PLACEHOLDER_ALPHA = 0.14f
private val COVER_CORNER = 12.dp
private val MEDIUM_COVER_MAX_HEIGHT = 68.dp
private val LARGE_COVER_MAX_HEIGHT = 124.dp
private val PLAY_BADGE_SIZE = 34.dp
private val PLAY_ICON_SIZE = 18.dp
private val PLACEHOLDER_ICON_SIZE = 20.dp

internal class CardPrimaryCoverSpec(
    val title: String,
    val media: CardMediaSummary,
    val expanded: Boolean,
    val inViewport: Boolean,
    val interaction: CardMediaInteraction,
    val fullBleed: Boolean = false,
    val directTapOpensMedia: Boolean = true,
)

@Composable
internal fun Modifier.canvasMediaTap(
    enabled: Boolean,
    controller: WorkspaceController,
    screen: WorkspaceScreen,
    onTap: () -> Unit,
): Modifier {
    if (!enabled) return this
    val latestOnTap by rememberUpdatedState(onTap)
    val latestScreen by rememberUpdatedState(screen)
    val scene = screen.scene
    return pointerInput(
        scene?.workspace,
        scene?.canvas,
        scene?.token,
        screen.activeTool,
        screen.interaction.epoch,
    ) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val current = latestScreen
            val activeScene = current.scene
            val canHandleTap =
                !down.isConsumed &&
                    !current.busy &&
                    current.activeTool in listOf(null, CanvasTool.BROWSE)
            if (activeScene != null && canHandleTap) {
                val binding =
                    CanvasGestureBinding(activeScene, current.interaction.epoch, current.activeTool)
                if (awaitValidMediaTap(down, controller, binding, viewConfiguration.touchSlop)) {
                    latestOnTap()
                }
            }
        }
    }
}

private suspend fun AwaitPointerEventScope.awaitValidMediaTap(
    down: PointerInputChange,
    controller: WorkspaceController,
    binding: CanvasGestureBinding,
    touchSlop: Float,
): Boolean {
    var valid = true
    var completed = false
    do {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id }
        val multiPointer = event.changes.count { it.pressed || it.previousPressed } > 1
        val movedPastSlop =
            change != null && (change.position - down.position).getDistance() > touchSlop
        val cancelled = change == null || multiPointer || movedPastSlop
        if (cancelled || event.changes.any { it.isConsumed }) {
            valid = false
        } else if (!change.pressed) {
            val latest = controller.state.value
            val browsing = !latest.busy && latest.activeTool in listOf(null, CanvasTool.BROWSE)
            if (valid && browsing && binding.accepts(latest, GesturePhase.TAP)) {
                change.consume()
                completed = true
            }
            valid = false
        }
    } while (event.changes.any { it.pressed })
    return completed
}

@Composable
internal fun CardPrimaryMediaCover(spec: CardPrimaryCoverSpec, modifier: Modifier = Modifier) {
    val maxHeight = if (spec.expanded) LARGE_COVER_MAX_HEIGHT else MEDIUM_COVER_MAX_HEIGHT
    val sizedModifier =
        if (spec.fullBleed) modifier.fillMaxSize()
        else modifier.fillMaxWidth().heightIn(max = maxHeight)
    val host = LocalMediaHost.current
    val workspaceKey = spec.interaction.screen.scene?.workspace ?: spec.interaction.screen.treeUri
    val primaryImage =
        rememberModuleCoverImage(
            host,
            workspaceKey,
            spec.interaction.moduleId,
            spec.media.thumbnails,
        )
    val firstVideo = spec.media.videoTargets.firstOrNull()
    when {
        primaryImage != null -> PrimaryImageCover(primaryImage, spec, sizedModifier)
        firstVideo != null -> PrimaryVideoCover(firstVideo, spec, sizedModifier)
    }
}

@Composable
private fun PrimaryImageCover(
    assetPath: String,
    spec: CardPrimaryCoverSpec,
    modifier: Modifier,
) {
    val host = LocalMediaHost.current
    val file = host.resolveAssetFile(assetPath)
    val loadedState by
        produceState<Pair<Boolean, Bitmap?>>(
            initialValue = false to null,
            key1 = spec.inViewport,
            key2 = "${file?.absolutePath}|${file?.length()}|${file?.lastModified()}",
        ) {
            value =
                if (!spec.inViewport) false to null
                else true to file?.let { MediaBitmapCache.load(it, COVER_IMAGE_PX) }
        }
    val boxMod =
        modifier.coverContainerModifier(
            description = "查看图片",
            actionLabel = "查看大图",
            interaction = spec.interaction,
            fullBleed = spec.fullBleed,
            directTapOpensMedia = spec.directTapOpensMedia,
        ) {
            spec.interaction.onImageTap(assetPath)
        }
    val bitmap = loadedState.second
    if (bitmap != null) {
        Image(
            bitmap = bitmap.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = boxMod.fillMaxSize(),
        )
    } else {
        CoverPlaceholder(
            icon = AppIcons.Photo,
            label = if (loadedState.first) "图片不可读" else spec.title.ifBlank { "图片" },
            modifier = boxMod,
            fullBleed = spec.fullBleed,
        )
    }
}

@Composable
private fun PrimaryVideoCover(
    assetPath: String,
    spec: CardPrimaryCoverSpec,
    modifier: Modifier,
) {
    val host = LocalMediaHost.current
    val workspaceKey = spec.interaction.screen.scene?.workspace ?: spec.interaction.screen.treeUri
    val cover = rememberVideoCover(host, workspaceKey, assetPath, spec.inViewport, COVER_IMAGE_PX)
    val boxMod =
        modifier.coverContainerModifier(
            description = "打开视频",
            actionLabel = "打开视频",
            interaction = spec.interaction,
            fullBleed = spec.fullBleed,
            directTapOpensMedia = spec.directTapOpensMedia,
            onTap = spec.interaction.onVideoTap,
        )
    val poster = cover.poster
    if (poster != null) {
        VideoPosterBox(poster, boxMod)
    } else {
        val label =
            cover.descriptor?.displayName?.ifBlank { null }
                ?: spec.media.videoLabels.firstOrNull()?.ifBlank { null }
                ?: if (cover.error != null) "视频不可读" else "打开视频"
        CoverPlaceholder(
            icon = AppIcons.Video,
            label = label,
            modifier = boxMod,
            showPlay = true,
            fullBleed = spec.fullBleed,
        )
    }
}

@Composable
private fun Modifier.coverContainerModifier(
    description: String,
    actionLabel: String,
    interaction: CardMediaInteraction,
    fullBleed: Boolean,
    directTapOpensMedia: Boolean,
    onTap: () -> Unit,
): Modifier {
    val base =
        if (fullBleed) {
            this
        } else {
            val shape = RoundedCornerShape(COVER_CORNER)
            clip(shape).border(1.dp, Color.Black.copy(alpha = COVER_BORDER_ALPHA), shape)
        }
    return base
        .semantics {
            contentDescription = description
            if (interaction.enabled) {
                onClick(actionLabel) {
                    onTap()
                    true
                }
            }
        }
        .canvasMediaTap(
            interaction.enabled && directTapOpensMedia,
            interaction.controller,
            interaction.screen,
            onTap,
        )
}

@Composable
internal fun VideoPosterBox(poster: Bitmap, modifier: Modifier) {
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Image(
            bitmap = poster.asImageBitmap(),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            Modifier.size(PLAY_BADGE_SIZE)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = COVER_SCRIM_ALPHA)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                AppIcons.Play,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(PLAY_ICON_SIZE),
            )
        }
    }
}

@Composable
private fun CoverPlaceholder(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    showPlay: Boolean = false,
    fullBleed: Boolean = false,
) {
    Box(
        modifier
            .then(if (fullBleed) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
            .background(Color.Black.copy(alpha = COVER_PLACEHOLDER_ALPHA))
            .padding(horizontal = AppSpace.small, vertical = AppSpace.tiny),
        contentAlignment = Alignment.Center,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(PLACEHOLDER_ICON_SIZE))
            if (showPlay) {
                Icon(
                    AppIcons.Play,
                    contentDescription = null,
                    modifier = Modifier.size(PLACEHOLDER_ICON_SIZE),
                )
            }
            Text(
                label,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
internal fun MediaVideoRebindDialog(host: AppMediaHost) {
    val prompt by host.rebindPrompt.collectAsStateWithLifecycle()
    val current = prompt ?: return
    AlertDialog(
        onDismissRequest = host::dismissRebindPrompt,
        title = { Text(current.title) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                Text(current.reason)
                Row(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    Surface(
                        onClick = { host.rebindVideo(current.assetPath) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            "重新选择视频",
                            Modifier.padding(
                                horizontal = AppSpace.medium,
                                vertical = AppSpace.small,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    Surface(
                        onClick = { host.rebindVideo(current.assetPath, fromDocuments = true) },
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    ) {
                        Text(
                            "从文件持久关联",
                            Modifier.padding(
                                horizontal = AppSpace.medium,
                                vertical = AppSpace.small,
                            ),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = host::dismissRebindPrompt) { Text("取消") } },
    )
}
