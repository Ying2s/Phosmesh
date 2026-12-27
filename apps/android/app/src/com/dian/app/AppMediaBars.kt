package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale

private const val MS_PER_SECOND = 1000L
private const val SECONDS_PER_MINUTE = 60L
private const val MIN_WAVE_PROGRESS = 0.05f
private val AUDIO_ICON_SIZE = 20.dp
private val VOICE_ICON_SIZE = 16.dp
private val PLAYER_ACTION_SIZE = 24.dp
private val PLAYER_BUTTON_SIZE = 48.dp
private val PLAYER_PROGRESS_GAP = 4.dp
private val VOICE_BUTTON_GAP = 2.dp

@Composable
internal fun ActiveAudioPlayerBar(host: AppMediaHost) {
    val state by host.audioPlayer.state.collectAsStateWithLifecycle()
    val failure = state.failure
    if (state.activeAssetPath == null && failure == null) return
    val isError = failure != null
    Surface(
        modifier =
            Modifier.fillMaxWidth().padding(horizontal = AppSpace.medium, vertical = AppSpace.tiny),
        shape = MaterialTheme.shapes.large,
        color =
            if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.primaryContainer,
        contentColor =
            if (isError) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onPrimaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small)) {
            AudioPlayerHeaderRow(host, state, failure)
            if (failure == null && state.durationMs > 0) {
                val progress =
                    (state.positionMs.toFloat() / state.durationMs.toFloat()).coerceIn(0f, 1f)
                Spacer(Modifier.height(PLAYER_PROGRESS_GAP))
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
private fun AudioPlayerHeaderRow(
    host: AppMediaHost,
    state: AudioPlayerState,
    failure: AudioPlaybackFailure?,
) {
    val timingText =
        "${formatDurationMs(state.positionMs.toLong())} / " +
            formatDurationMs(state.durationMs.toLong())
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
    ) {
        Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(AUDIO_ICON_SIZE))
        Column(Modifier.weight(1f)) {
            Text(
                text = state.title.ifBlank { "语音播放" },
                style = MaterialTheme.typography.labelLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = failure?.message ?: timingText,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        val activePath = state.activeAssetPath
        if (activePath != null && failure == null) {
            IconButton(
                onClick = { host.toggleAudio(activePath, state.title) },
                modifier =
                    Modifier.size(PLAYER_BUTTON_SIZE).semantics {
                        contentDescription = if (state.isPlaying) "暂停语音" else "继续语音"
                    },
            ) {
                Icon(
                    if (state.isPlaying) AppIcons.Pause else AppIcons.Play,
                    contentDescription = null,
                    modifier = Modifier.size(PLAYER_ACTION_SIZE),
                )
            }
        }
        IconButton(
            onClick = host.audioPlayer::stopAndClear,
            modifier = Modifier.size(PLAYER_BUTTON_SIZE).semantics { contentDescription = "停止播放" },
        ) {
            Icon(
                AppIcons.Stop,
                contentDescription = null,
                modifier = Modifier.size(PLAYER_ACTION_SIZE),
            )
        }
    }
}

@Composable
internal fun VoiceRecordingBar(host: AppMediaHost, modifier: Modifier = Modifier) {
    val state by host.audioRecorder.state.collectAsStateWithLifecycle()
    val error = state.error
    if (state.phase == RecordingPhase.IDLE && error == null) return
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color =
            if (error != null) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.tertiaryContainer,
        contentColor =
            if (error != null) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onTertiaryContainer,
    ) {
        if (error != null) {
            Row(
                Modifier.padding(horizontal = AppSpace.small, vertical = AppSpace.tiny),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Text(error, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = host.audioRecorder::clearError) { Text("关闭") }
            }
        } else {
            RecordingProgressContent(host, state)
        }
    }
}

@Composable
private fun RecordingProgressContent(host: AppMediaHost, state: VoiceRecordingState) {
    Column(Modifier.padding(horizontal = AppSpace.small, vertical = AppSpace.tiny)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        ) {
            Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(VOICE_ICON_SIZE))
            Text(
                text =
                    if (state.phase == RecordingPhase.UPLOADING) "正在写入受控语音目录…"
                    else "录音中 ${formatDurationMs(state.elapsedMs)}",
                style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f),
            )
            if (state.phase == RecordingPhase.RECORDING) {
                TextButton(onClick = host::stopVoice) { Text("完成并插入") }
                Spacer(Modifier.width(VOICE_BUTTON_GAP))
                TextButton(onClick = host::cancelVoice) { Text("取消") }
            }
        }
        if (state.phase == RecordingPhase.RECORDING) {
            LinearProgressIndicator(
                progress = { state.amplitude.coerceIn(MIN_WAVE_PROGRESS, 1f) },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun MediaAttachChips(
    editToken: String,
    enabled: Boolean,
    mediaHost: AppMediaHost,
    onInserted: (String) -> Unit,
) {
    CompactToolIconButton(
        icon = AppIcons.Camera,
        label = "拍照",
        enabled = enabled,
        onClick = { mediaHost.pickCamera(editToken, onInserted) },
    )
    CompactToolIconButton(
        icon = AppIcons.Photo,
        label = "相册",
        enabled = enabled,
        onClick = { mediaHost.pickGallery(editToken, onInserted) },
    )
    CompactToolIconButton(
        icon = AppIcons.Mic,
        label = "语音",
        enabled = enabled,
        onClick = { mediaHost.startVoice(editToken, onInserted) },
    )
    CompactToolIconButton(
        icon = AppIcons.Video,
        label = "视频",
        enabled = enabled,
        onClick = { mediaHost.pickVideo(editToken, onInserted) },
    )
}

internal fun formatDurationMs(durationMs: Long): String {
    val totalSeconds = (durationMs / MS_PER_SECOND).coerceAtLeast(0L)
    val minutes = totalSeconds / SECONDS_PER_MINUTE
    val seconds = totalSeconds % SECONDS_PER_MINUTE
    return String.format(Locale.US, "%02d:%02d", minutes, seconds)
}
