package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.WorkspaceScreen

private val QUICK_ACTION_MIN_HEIGHT = 48.dp

@Composable
internal fun QuickMediaCreationDialogs(screen: WorkspaceScreen, host: AppMediaHost) {
    val ui by host.quickMedia.uiState.collectAsStateWithLifecycle()
    val canvasMotion = LocalCanvasMotion.current
    LaunchedEffect(canvasMotion) { host.quickMedia.motionCoordinator = canvasMotion }
    ui.chooserSession?.let { session -> QuickMediaChooserDialog(session, host) }
    ui.voiceSession?.let { session -> QuickVoiceCaptureDialog(session, host) }
    ui.partialFailure?.let { failure -> QuickPartialFailureDialog(failure, screen, host) }
    ui.runningLabel?.let { label ->
        AlertDialog(
            onDismissRequest = {},
            title = { Text("正在处理媒体卡片") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                    Text(label, style = MaterialTheme.typography.bodyMedium)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                }
            },
            confirmButton = {},
        )
    }
}

@Composable
private fun QuickMediaChooserDialog(session: QuickCreationSession, host: AppMediaHost) {
    @Composable
    fun actionButton(label: String, icon: ImageVector, onClick: () -> Unit) {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier.fillMaxWidth().heightIn(min = QUICK_ACTION_MIN_HEIGHT),
        ) {
            Row(
                Modifier.fillMaxWidth().padding(vertical = AppSpace.tiny),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Start,
            ) {
                Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(AppSpace.small))
                Text(label)
            }
        }
    }
    AlertDialog(
        onDismissRequest = host.quickMedia::dismissChooser,
        title = { Text("快速创建媒体卡片") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                Text(
                    "先选择或采集媒体，确认成功后再生成新点；取消不会留下空白节点。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                actionButton("拍照", AppIcons.Camera) { host.pickCameraForQuickCreation(session) }
                actionButton("选图", AppIcons.Photo) { host.pickGalleryForQuickCreation(session) }
                actionButton("选视频", AppIcons.Video) { host.pickVideoForQuickCreation(session) }
                actionButton("录语音", AppIcons.Mic) { host.startQuickVoice(session) }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = host.quickMedia::dismissChooser) { Text("取消") } },
    )
}

@Composable
private fun QuickVoiceCaptureDialog(session: QuickCreationSession, host: AppMediaHost) {
    val rec by host.audioRecorder.state.collectAsStateWithLifecycle()
    val recording = rec.phase == RecordingPhase.RECORDING
    AlertDialog(
        onDismissRequest = host::cancelQuickVoice,
        title = { Text("录制语音卡片") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                Text(
                    if (recording) "正在录音：${formatDurationMs(rec.elapsedMs)}" else "正在准备麦克风…",
                    style = MaterialTheme.typography.bodyMedium,
                )
                rec.error?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { host.finishQuickVoice(session) },
                enabled = recording,
                modifier = Modifier.heightIn(min = QUICK_ACTION_MIN_HEIGHT),
            ) {
                Text("完成并创建")
            }
        },
        dismissButton = {
            TextButton(
                onClick = host::cancelQuickVoice,
                modifier = Modifier.heightIn(min = QUICK_ACTION_MIN_HEIGHT),
            ) {
                Text("取消")
            }
        },
    )
}

@Composable
private fun QuickPartialFailureDialog(
    failure: QuickMediaPartialFailure,
    screen: WorkspaceScreen,
    host: AppMediaHost,
) {
    AlertDialog(
        onDismissRequest = { host.quickMedia.recordPartialFailure(null) },
        title = { Text("媒体附加未完成") },
        text = {
            Text(
                "已创建节点「${failure.title}」（节点 ID：${failure.nodeId}），但媒体保存未完成：${failure.message}。节点和模块均已保留。",
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        confirmButton = {
            Button(
                onClick = { retryQuickMediaAttachment(host, failure) },
                enabled = !screen.busy,
            ) {
                Text("重试附加媒体")
            }
        },
        dismissButton = {
            TextButton(onClick = { host.quickMedia.recordPartialFailure(null) }) { Text("保留已创建节点") }
        },
    )
}
