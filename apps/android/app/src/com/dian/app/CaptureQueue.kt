package com.dian.app

import android.content.Intent
import android.net.Uri
import android.os.BadParcelableException
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.IntentCompat
import com.dian.model.CaptureImage
import com.dian.model.DiaryCapture
import com.dian.model.DiaryTarget
import com.dian.model.Scene
import com.dian.model.TrackInfo
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.canCapture
import com.dian.model.captureDiary
import com.dian.model.diaryChoices
import java.time.LocalDateTime

internal class PendingCapture(val text: String, source: Uri?) {
    var uri by mutableStateOf(source)
    var confirmingDiscard by mutableStateOf(false)
    var awaitingTrack by mutableStateOf(false)

    fun selectImage(value: Uri?) {
        image = null
        error = null
        uri = value
    }

    val started: LocalDateTime = LocalDateTime.now()
    var thought by mutableStateOf("")
    var track by mutableStateOf<TrackInfo?>(null)
    var parent by mutableStateOf<String?>(null)
    var image by mutableStateOf<CaptureImage?>(null)
    var error by mutableStateOf<String?>(null)
}

private const val MAX_PENDING_CAPTURES = 16
private const val MAX_SHARED_TEXT_UNITS = 65536
private const val WRITE_NOW_DEBOUNCE_MS = 500L

internal class CaptureQueue {
    val pending = mutableStateListOf<PendingCapture>()
    private var lastWriteNowMs = -WRITE_NOW_DEBOUNCE_MS

    fun receive(intent: Intent, reject: (String) -> Unit) {
        val action = intent.action
        if (
            action != WRITE_NOW &&
                action != Intent.ACTION_PROCESS_TEXT &&
                action != Intent.ACTION_SEND
        )
            return
        if (pending.size >= MAX_PENDING_CAPTURES) {
            reject("快记队列已满，请先处理已有内容后重试")
            return
        }
        if (action == WRITE_NOW) enqueueWriteNow()
        else
            try {
                receiveShare(intent, reject)
            } catch (_: BadParcelableException) {
                reject("无法读取分享内容，请重新分享")
            }
    }

    private fun receiveShare(intent: Intent, reject: (String) -> Unit) {
        val process = intent.action == Intent.ACTION_PROCESS_TEXT
        val extra = if (process) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT
        val text = intent.getCharSequenceExtra(extra)
        val image = !process && intent.type?.startsWith("image/") == true
        val uri =
            if (image) IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
            else null
        when {
            (text?.length ?: 0) > MAX_SHARED_TEXT_UNITS -> reject("分享文字过长，请分段分享")
            image && (uri?.scheme != "content" || uri.authority.isNullOrBlank()) ->
                reject("无法读取分享图片，请重新选择")
            !image && text.isNullOrBlank() -> reject("未收到可用的分享文字")
            else -> pending.add(PendingCapture(text?.toString().orEmpty(), uri))
        }
    }

    private fun enqueueWriteNow() {
        val now = SystemClock.elapsedRealtime()
        val hasBlankQueued = pending.any { it.isEmpty() && !it.awaitingTrack }
        if (hasBlankQueued || now - lastWriteNowMs < WRITE_NOW_DEBOUNCE_MS) return
        lastWriteNowMs = now
        pending.add(PendingCapture("", null))
    }
}

@Composable
private fun LoadCaptureImage(capture: PendingCapture) {
    val context = LocalContext.current
    LaunchedEffect(capture, capture.uri) {
        val uri = capture.uri ?: return@LaunchedEffect
        if (capture.image == null) {
            MediaImagePipeline.encodeUri(context, uri, "分享图片")
                .onSuccess { capture.image = CaptureImage(it.extension, it.label, it.bytes) }
                .onFailure { capture.error = it.message ?: "无法读取分享图片" }
        }
    }
}

@Composable
internal fun CaptureEntry(
    queue: CaptureQueue,
    controller: WorkspaceController,
    screen: WorkspaceScreen,
) {
    val capture = queue.pending.firstOrNull() ?: return
    LoadCaptureImage(capture)
    val scene = screen.scene ?: return
    val waiting = capture.awaitingTrack && scene.allTracks.isEmpty() && scene.tracks.isEmpty()
    val blocked =
        screen.editor != null ||
            screen.recycleOverlay ||
            screen.review != null ||
            screen.reconciliationBlocked ||
            screen.reauthorizationNeeded
    if (!waiting && !blocked && !screen.draftRecoveryOpen)
        key(capture, scene.workspace) {
            CaptureForm(capture, screen, controller, scene) { queue.pending.remove(capture) }
        }
}

@Composable
private fun CaptureForm(
    capture: PendingCapture,
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    scene: Scene,
    close: () -> Unit,
) {
    val tracks = (scene.allTracks + scene.tracks).distinctBy { it.id }
    val selected =
        tracks.find { it.id == capture.track?.id }
            ?: tracks.singleOrNull()?.takeIf { capture.track == null }
    val day = capture.started.toLocalDate().toString()
    val target = selected?.let { DiaryTarget(scene.workspace, it.canvas, it.id, day) }
    val choices = target?.let { controller.diaryChoices(it) }.orEmpty()
    val cancel = {
        if (capture.isEmpty()) close() else capture.confirmingDiscard = true
    }
    if (capture.confirmingDiscard) {
        CaptureDiscardDialog(capture, close)
        return
    }
    AlertDialog(
        onDismissRequest = { if (!screen.busy) cancel() },
        title = { Text("写下此刻 · $day", style = MaterialTheme.typography.titleMedium) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CaptureText(capture, screen.busy)
                CaptureTracks(scene, tracks, selected, capture)
                CaptureParents(choices, scene, capture)
                (capture.error ?: screen.error?.message)?.let {
                    Text(it, color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = capture.canSubmit(screen, target, choices),
                onClick = {
                    if (target != null)
                        controller.captureDiary(
                            DiaryCapture(
                                target,
                                capture.started,
                                capture.text,
                                capture.thought,
                                capture.image,
                                capture.parent,
                            ),
                            close,
                        )
                },
            ) {
                Text("记入日记")
            }
        },
        dismissButton = { TextButton(enabled = !screen.busy, onClick = cancel) { Text("取消") } },
    )
}

@Composable
private fun CaptureText(capture: PendingCapture, busy: Boolean) {
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) capture.selectImage(uri)
        }
    TextButton(
        enabled = !busy,
        onClick = {
            if (capture.uri == null) pick.launch("image/*") else capture.selectImage(null)
        },
    ) {
        Text(if (capture.uri == null) "添加照片" else "移除图片")
    }
    if (capture.text.isNotEmpty()) Text(capture.text, style = MaterialTheme.typography.bodyMedium)
    CaptureImageStatus(capture)
    OutlinedTextField(
        enabled = !busy,
        value = capture.thought,
        onValueChange = { capture.thought = it },
        modifier = Modifier.fillMaxWidth(),
        minLines = 3,
        maxLines = 6,
        label = { Text("我的想法") },
    )
}

@Composable
private fun CaptureTracks(
    scene: Scene,
    tracks: List<TrackInfo>,
    selected: TrackInfo?,
    capture: PendingCapture,
) {
    if (tracks.isEmpty()) {
        Text("还没有日记轨道。创建后将继续本次记录，退出应用前请保存。")
        TextButton(onClick = { capture.awaitingTrack = true }) { Text("暂存并返回画布") }
    }
    FlowRow {
        tracks.forEach { track ->
            val canvas = scene.canvases.find { it.id == track.canvas }
            FilterChip(
                selected = track == selected,
                onClick = {
                    capture.track = track
                    capture.parent = null
                },
                label = {
                    Text("${canvas?.title.orEmpty()} · ${track.name}")
                },
            )
        }
    }
}

private fun PendingCapture.canSubmit(
    screen: WorkspaceScreen,
    target: DiaryTarget?,
    choices: List<com.dian.model.NodeInfo>,
): Boolean {
    if (screen.busy || target == null || !screen.canCapture(target)) return false
    val ready = !isEmpty() && (uri == null || image != null)
    val parentValid = parent?.let { id -> choices.any { it.id == id } } ?: (choices.size <= 1)
    return ready && parentValid
}

@Composable
private fun CaptureParents(
    choices: List<com.dian.model.NodeInfo>,
    scene: Scene,
    capture: PendingCapture,
) {
    if (capture.parent != null && choices.isEmpty()) {
        Text("原日记已变化，请重新选择记录位置。")
        TextButton(onClick = { capture.parent = null }) { Text("重新选择") }
    } else if (choices.size > 1 || capture.parent != null) {
        Text("挂到哪篇日记？")
        choices.forEachIndexed { index, node ->
            val title = scene.modules[node.module]?.title.orEmpty().ifBlank { "未命名日记" }
            FilterChip(
                selected = capture.parent == node.id,
                onClick = { capture.parent = node.id },
                label = { Text("${index+1} · $title") },
            )
        }
    }
}
