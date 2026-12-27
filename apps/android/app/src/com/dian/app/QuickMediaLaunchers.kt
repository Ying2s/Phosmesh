package com.dian.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.util.UUID
import kotlinx.coroutines.launch

private const val QUICK_PROVIDER_AUTHORITY = "com.dian.app.capture"
private const val QUICK_IMAGE_TITLE = "图片卡片"
private const val QUICK_VIDEO_DEFAULT_TITLE = "视频卡片"
private const val QUICK_AUDIO_TITLE = "语音卡片"

internal fun AppMediaHost.pickCameraForQuickCreation(session: QuickCreationSession) {
    quickMedia.dismissChooser()
    val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
    val file = File(dir, "${UUID.randomUUID()}.jpg")
    val uri =
        runCatching { FileProvider.getUriForFile(context, QUICK_PROVIDER_AUTHORITY, file) }
            .onFailure {
                file.delete()
                onDialogError("无法创建拍照临时文件：${it.message ?: "存储不可用"}")
            }
            .getOrNull() ?: return
    pending.captureFile?.delete()
    pending.captureEditToken = null
    pending.captureInserted = null
    pending.quickCaptureSession = session
    pending.captureFile = file
    launchCamera?.invoke(uri)
}

internal fun AppMediaHost.pickGalleryForQuickCreation(session: QuickCreationSession) {
    quickMedia.dismissChooser()
    pending.galleryEditToken = null
    pending.galleryInserted = null
    pending.quickGallerySession = session
    try {
        launchGallery?.invoke(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
        )
    } catch (_: ActivityNotFoundException) {
        pending.quickGallerySession = null
        onDialogError("设备上没有可用的系统相册选择器")
    }
}

internal fun AppMediaHost.pickVideoForQuickCreation(session: QuickCreationSession) {
    quickMedia.dismissChooser()
    pending.videoAction = PendingVideoAction.QuickCreate(session)
    try {
        launchVideoPicker?.invoke(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
        )
    } catch (_: ActivityNotFoundException) {
        launchVideoFilePicker?.invoke(arrayOf("video/*"))
    }
}

internal fun AppMediaHost.startQuickVoice(session: QuickCreationSession) {
    quickMedia.dismissChooser()
    val granted =
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    if (granted) {
        quickMedia.updateVoiceAndRunning(voiceSession = session)
        scope.launch {
            audioRecorder.startRecording().onFailure { failure ->
                quickMedia.updateVoiceAndRunning(voiceSession = null)
                onDialogError(failure.message ?: "无法启动录音")
            }
        }
    } else {
        pending.voiceEditToken = null
        pending.voiceInserted = null
        pending.quickVoiceSession = session
        launchAudioPermission?.invoke(Manifest.permission.RECORD_AUDIO)
    }
}

internal fun AppMediaHost.finishQuickVoice(session: QuickCreationSession) {
    quickMedia.updateVoiceAndRunning(voiceSession = null)
    scope.launch {
        audioRecorder
            .stopAndCollect()
            .onSuccess { clip ->
                submitQuickMediaCreation(
                    this@finishQuickVoice,
                    session,
                    QUICK_AUDIO_TITLE,
                    QuickMediaPayload.Audio(clip.durationMs, clip.bytes),
                    quickMedia.motionCoordinator,
                )
            }
            .onFailure { failure ->
                audioRecorder.setUploading(false)
                onDialogError(failure.message ?: "录音失败，未创建卡片")
            }
    }
}

internal fun AppMediaHost.cancelQuickVoice() {
    pending.quickVoiceSession = null
    quickMedia.updateVoiceAndRunning(voiceSession = null)
    audioRecorder.cancelRecording()
}

internal fun AppMediaHost.handleQuickImageCapture(file: File, session: QuickCreationSession) {
    scope.launch {
        try {
            MediaImagePipeline.encodeCaptureFile(file)
                .onSuccess { encoded ->
                    submitQuickMediaCreation(
                        this@handleQuickImageCapture,
                        session,
                        QUICK_IMAGE_TITLE,
                        QuickMediaPayload.Image(encoded.extension, encoded.label, encoded.bytes),
                        quickMedia.motionCoordinator,
                    )
                }
                .onFailure { onDialogError(it.message ?: "拍照图片处理失败，未创建卡片") }
        } finally {
            file.delete()
        }
    }
}

internal fun AppMediaHost.handleQuickGalleryUri(uri: Uri, session: QuickCreationSession) {
    scope.launch {
        MediaImagePipeline.encodeUri(context, uri)
            .onSuccess { encoded ->
                submitQuickMediaCreation(
                    this@handleQuickGalleryUri,
                    session,
                    QUICK_IMAGE_TITLE,
                    QuickMediaPayload.Image(encoded.extension, encoded.label, encoded.bytes),
                    quickMedia.motionCoordinator,
                )
            }
            .onFailure { onDialogError(it.message ?: "相册图片处理失败，未创建卡片") }
    }
}

internal fun quickVideoCardTitle(payload: com.dian.model.VideoLinkPayload): String =
    payload.displayName.substringBeforeLast('.').ifBlank { QUICK_VIDEO_DEFAULT_TITLE }
