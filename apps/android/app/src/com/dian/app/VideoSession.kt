package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.dian.model.StudyCardPlacement
import com.dian.model.VideoDescriptor
import com.dian.model.WorkspaceCommand
import com.dian.model.WorkspaceScreen
import com.dian.model.addVideoNote

private const val VIDEO_RATIO = 16f / 9f

internal data class VideoSession(
    val workspace: String,
    val assetPath: String,
    val descriptor: VideoDescriptor,
    val label: String,
    val origin: VideoOrigin,
)

@Composable
internal fun LocalVideoDialog(host: AppMediaHost, screen: WorkspaceScreen) {
    val workspace = screen.scene?.workspace ?: screen.treeUri
    val current by host.playingVideo.collectAsStateWithLifecycle()
    val video = current ?: return
    val close: () -> Unit = { host.playingVideo.compareAndSet(video, null) }
    if (workspace != video.workspace) {
        LaunchedEffect(video) { close() }
        return
    }
    Dialog(onDismissRequest = close) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(AppSpace.medium)) {
                Text(
                    video.descriptor.displayName.ifBlank { video.label },
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val scene = screen.scene
                val target =
                    remember(video) {
                        scene?.canvas?.let { canvas ->
                            val placement = buildQuickNodePlacement(host.controller, screen, scene)
                            StudyCardPlacement(
                                scene.workspace,
                                canvas,
                                placement.event,
                                placement.track,
                                placement.schedule,
                                null,
                            )
                        }
                    }
                VideoPlayback(video) { marker ->
                    if (target != null) VideoNoteForm(marker, host, screen, target)
                }
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = {
                            close()
                            host.openExternalVideo(video)
                        }
                    ) {
                        Text("外部打开")
                    }
                    TextButton(onClick = close) { Text("关闭") }
                }
            }
        }
    }
}

@Composable
private fun VideoPlayback(video: VideoSession, notes: @Composable (VideoMarker) -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val player = remember(video, lifecycle) { ExoPlayer.Builder(context).build() }
    var failed by remember(player) { mutableStateOf(false) }
    val original = remember(video) { MediaItem.fromUri(video.descriptor.uri) }
    DisposableEffect(player) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) player.pause()
        }
        lifecycle.addObserver(observer)
        player.addListener(
            object : Player.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    failed = true
                }
            }
        )
        player.setMediaItem(original, video.origin.startMs ?: 0L)
        player.prepare()
        player.playWhenReady = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        onDispose {
            lifecycle.removeObserver(observer)
            player.release()
        }
    }
    if (failed) {
        Text("无法播放此视频，请检查原文件或使用外部播放器", color = MaterialTheme.colorScheme.error)
    } else {
        AndroidView(
            factory = { PlayerView(it) },
            update = { it.player = player },
            onRelease = { it.player = null },
            modifier =
                Modifier.fillMaxWidth().padding(vertical = AppSpace.small).aspectRatio(VIDEO_RATIO),
        )
        LoopControls(player, original) { start, end ->
            notes(VideoMarker(video, player, start, end))
        }
    }
}

private val speeds = listOf(1f, 1.25f, 1.5f, 2f, 0.75f)

@Composable
private fun LoopControls(
    player: ExoPlayer,
    original: MediaItem,
    notes: @Composable (Long, Long) -> Unit,
) {
    var start by remember(player) { mutableLongStateOf(-1L) }
    var end by remember(player) { mutableLongStateOf(-1L) }
    var error by remember(player) { mutableStateOf<String?>(null) }
    FlowRow {
        SpeedButton(player)
        if (start < 0) {
            TextButton(
                onClick = {
                    if (player.isCurrentMediaItemSeekable) {
                        start = player.currentPosition
                        error = null
                    } else error = "当前视频暂不支持定位"
                }
            ) {
                Text("标记起点")
            }
        } else {
            if (end < 0) {
                TextButton(
                    onClick = {
                        val position = player.currentPosition
                        if (position <= start) error = "终点需晚于起点"
                        else {
                            end = position
                            error = null
                            startLoop(player, original, start, end)
                        }
                    }
                ) {
                    Text("到此循环")
                }
            }
            TextButton(
                onClick = {
                    if (end >= 0) {
                        val position = start + player.currentPosition
                        player.repeatMode = Player.REPEAT_MODE_OFF
                        player.setMediaItem(original, position)
                        player.prepare()
                    }
                    start = -1L
                    end = -1L
                    error = null
                }
            ) {
                Text(if (end < 0) "取消标记" else "退出循环")
            }
        }
    }
    if (start >= 0) {
        val stop = if (end >= 0) formatDurationMs(end) else "…"
        Text("${formatDurationMs(start)} – $stop", style = MaterialTheme.typography.labelMedium)
    }
    error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    notes(start, end)
}

@Composable
private fun SpeedButton(player: ExoPlayer) {
    var speed by remember(player) { mutableFloatStateOf(1f) }
    TextButton(
        onClick = {
            speed = speeds[(speeds.indexOf(speed) + 1) % speeds.size]
            player.setPlaybackSpeed(speed)
        }
    ) {
        Text("${speed}×")
    }
}

private fun startLoop(player: ExoPlayer, original: MediaItem, start: Long, end: Long) {
    val clip =
        MediaItem.ClippingConfiguration.Builder()
            .setStartPositionMs(start)
            .setEndPositionMs(end)
            .build()
    player.setMediaItem(original.buildUpon().setClippingConfiguration(clip).build())
    player.repeatMode = Player.REPEAT_MODE_ONE
    player.prepare()
    player.play()
}

private data class VideoMarker(
    val video: VideoSession,
    val player: ExoPlayer,
    val start: Long,
    val end: Long,
)

@Composable
private fun VideoNoteForm(
    marker: VideoMarker,
    host: AppMediaHost,
    screen: WorkspaceScreen,
    target: StudyCardPlacement,
) {
    var draft by remember(marker.video) { mutableStateOf<WorkspaceCommand.PrepareVideoNote?>(null) }
    val current = draft
    if (current == null) {
        TextButton(
            enabled = !screen.busy && screen.editor == null,
            onClick = {
                marker.player.pause()
                val time = if (marker.start < 0) marker.player.currentPosition else marker.start
                draft =
                    WorkspaceCommand.PrepareVideoNote(
                        marker.video.assetPath,
                        marker.video.descriptor.uri,
                        time,
                        marker.end.takeIf { it >= 0 },
                        "",
                    )
            },
        ) {
            Text(if (marker.end < 0) "记下时间点" else "摘录此片段")
        }
    } else {
        val end = current.endMs?.let { " – " + formatDurationMs(it) }.orEmpty()
        Text(formatDurationMs(current.startMs) + end, style = MaterialTheme.typography.labelMedium)
        val destination = videoNoteDestination(screen, target, marker.video.origin)
        OutlinedTextField(
            current.thought,
            { draft = current.copy(thought = it) },
            enabled = !screen.busy,
            maxLines = 4,
            label = { Text("我的想法（可选）") },
        )
        screen.error?.let { Text(it.message.orEmpty(), color = MaterialTheme.colorScheme.error) }
        FlowRow {
            TextButton(enabled = !screen.busy, onClick = { draft = null }) { Text("取消笔记") }
            TextButton(
                enabled = !screen.busy && destination != null,
                onClick = {
                    destination?.let { host.controller.addVideoNote(current, it) { draft = null } }
                },
            ) {
                Text("加入当前画布")
            }
        }
    }
}
