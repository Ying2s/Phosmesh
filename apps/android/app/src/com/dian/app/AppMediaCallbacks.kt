package com.dian.app

import android.net.Uri
import com.dian.model.MediaKind
import com.dian.model.MediaUploadRequest
import com.dian.model.VideoDescriptor
import com.dian.model.publishMedia
import com.dian.model.publishVideoLink
import com.dian.model.readVideoDescriptor
import com.dian.model.rebindVideoLink
import java.io.File
import kotlinx.coroutines.launch

private const val VOICE_LABEL_PREFIX = "🎙 "

internal sealed interface PendingVideoAction {
    class Insert(
        val editToken: String,
        val moduleId: String?,
        val onInserted: (String) -> Unit,
    ) : PendingVideoAction

    class Rebind(val workspaceKey: String, val assetPath: String) : PendingVideoAction

    class QuickCreate(val session: QuickCreationSession) : PendingVideoAction
}

internal class PendingMediaCallbacks(
    var captureEditToken: String? = null,
    var captureModuleId: String? = null,
    var captureFile: File? = null,
    var captureInserted: ((String) -> Unit)? = null,
    var quickCaptureSession: QuickCreationSession? = null,
    var galleryEditToken: String? = null,
    var galleryModuleId: String? = null,
    var galleryInserted: ((String) -> Unit)? = null,
    var quickGallerySession: QuickCreationSession? = null,
    var voiceEditToken: String? = null,
    var voiceModuleId: String? = null,
    var voiceInserted: ((String) -> Unit)? = null,
    var quickVoiceSession: QuickCreationSession? = null,
    var videoAction: PendingVideoAction? = null,
)

internal fun AppMediaHost.publishCollectedVoice(
    editToken: String?,
    moduleId: String?,
    onInserted: ((String) -> Unit)?,
    clip: RecordedAudioClip,
) {
    val activeToken = editToken?.let { resolveActiveEditToken(it, moduleId) }
    if (activeToken == null || onInserted == null) {
        audioRecorder.setUploading(false)
        onDialogError("当前编辑会话已切换，语音未插入")
    } else {
        val label = "$VOICE_LABEL_PREFIX${formatDurationMs(clip.durationMs)}"
        controller.publishMedia(
            MediaUploadRequest(activeToken, MediaKind.AUDIO, "m4a", label, clip.bytes),
            onInserted = onInserted,
            onFinished = { audioRecorder.setUploading(false) },
        )
    }
}

internal fun AppMediaHost.onCameraResult(captured: Boolean) {
    val file = pending.captureFile
    val editToken = pending.captureEditToken
    val moduleId = pending.captureModuleId
    val onInserted = pending.captureInserted
    val quickSession = pending.quickCaptureSession
    pending.captureFile = null
    pending.captureEditToken = null
    pending.captureModuleId = null
    pending.captureInserted = null
    pending.quickCaptureSession = null
    when {
        !captured || file == null -> file?.delete()
        quickSession != null -> handleQuickImageCapture(file, quickSession)
        editToken == null || onInserted == null -> file.delete()
        else ->
            scope.launch {
                try {
                    val activeToken = resolveActiveEditToken(editToken, moduleId)
                    if (activeToken == null) {
                        onDialogError("当前编辑会话已切换，照片未插入")
                    } else {
                        MediaImagePipeline.encodeCaptureFile(file)
                            .onSuccess { encoded ->
                                val latestToken = resolveActiveEditToken(activeToken, moduleId)
                                if (latestToken == null) {
                                    onDialogError("当前编辑会话已切换，照片未插入")
                                } else {
                                    controller.publishMedia(
                                        MediaUploadRequest(
                                            latestToken,
                                            MediaKind.IMAGE,
                                            encoded.extension,
                                            encoded.label,
                                            encoded.bytes,
                                        ),
                                        onInserted,
                                    )
                                }
                            }
                            .onFailure { onDialogError(it.message ?: "拍照图片处理失败") }
                    }
                } finally {
                    file.delete()
                }
            }
    }
}

internal fun AppMediaHost.onGalleryResult(uri: Uri?) {
    val editToken = pending.galleryEditToken
    val moduleId = pending.galleryModuleId
    val onInserted = pending.galleryInserted
    val quickSession = pending.quickGallerySession
    pending.galleryEditToken = null
    pending.galleryModuleId = null
    pending.galleryInserted = null
    pending.quickGallerySession = null
    when {
        uri == null -> Unit
        quickSession != null -> handleQuickGalleryUri(uri, quickSession)
        editToken != null && onInserted != null ->
            scope.launch {
                val activeToken = resolveActiveEditToken(editToken, moduleId)
                if (activeToken == null) {
                    onDialogError("当前编辑会话已切换，图片未插入")
                } else {
                    MediaImagePipeline.encodeUri(context, uri)
                        .onSuccess { encoded ->
                            val latestToken = resolveActiveEditToken(activeToken, moduleId)
                            if (latestToken == null) {
                                onDialogError("当前编辑会话已切换，图片未插入")
                            } else {
                                controller.publishMedia(
                                    MediaUploadRequest(
                                        latestToken,
                                        MediaKind.IMAGE,
                                        encoded.extension,
                                        encoded.label,
                                        encoded.bytes,
                                    ),
                                    onInserted,
                                )
                            }
                        }
                        .onFailure { onDialogError(it.message ?: "相册图片处理失败") }
                }
            }
    }
}

internal fun AppMediaHost.onVideoResult(uri: Uri?) {
    val action = pending.videoAction
    pending.videoAction = null
    if (uri == null || action == null) return
    scope.launch {
        MediaVideoPipeline.inspectPickedVideo(context, uri)
            .onSuccess { payload ->
                when (action) {
                    is PendingVideoAction.Insert -> {
                        val activeToken = resolveActiveEditToken(action.editToken, action.moduleId)
                        if (activeToken == null) {
                            onDialogError("当前编辑会话已切换，视频未插入")
                        } else {
                            controller.publishVideoLink(
                                activeToken,
                                payload,
                                action.onInserted,
                            )
                        }
                    }
                    is PendingVideoAction.Rebind -> {
                        if (currentWorkspaceKey() != action.workspaceKey) {
                            onDialogError("工作区已切换，视频引用未更新")
                        } else {
                            videoCache.invalidate(action.assetPath)
                            controller.rebindVideoLink(action.assetPath, payload)
                        }
                    }
                    is PendingVideoAction.QuickCreate ->
                        submitQuickMediaCreation(
                            this@onVideoResult,
                            action.session,
                            quickVideoCardTitle(payload),
                            QuickMediaPayload.Video(payload),
                            quickMedia.motionCoordinator,
                        )
                }
            }
            .onFailure { onDialogError(it.message ?: "读取视频权限或元数据失败") }
    }
}

internal fun AppMediaHost.onAudioPermissionResult(granted: Boolean) {
    val quickSession = pending.quickVoiceSession
    if (quickSession != null) {
        pending.quickVoiceSession = null
        if (granted) startQuickVoice(quickSession) else onDialogError("未授予麦克风录音权限，未创建语音卡片。")
    } else if (granted) {
        scope.launch {
            audioRecorder.startRecording().onFailure { onDialogError(it.message ?: "无法启动录音") }
        }
    } else {
        pending.voiceEditToken = null
        pending.voiceModuleId = null
        pending.voiceInserted = null
        onDialogError("未授予麦克风录音权限，无法录制语音；文字与现有笔记不受影响。")
    }
}

private fun AppMediaHost.resolveActiveEditToken(
    expectedToken: String,
    expectedModule: String?,
): String? {
    val draft = controller.state.value.draft ?: return null
    return when {
        draft.token == expectedToken -> draft.token
        expectedModule != null && draft.module == expectedModule -> draft.token
        else -> null
    }
}

internal fun AppMediaHost.dismissRebindPrompt() {
    mutableRebindPrompt.value = null
}

internal fun AppMediaHost.openVideoTarget(
    assetPath: String,
    fallbackAssetPath: String? = null,
    label: String = "",
    origin: VideoOrigin = VideoOrigin(),
) {
    val workspaceKey = currentWorkspaceKey() ?: return
    val resolved = resolvePreferredAssetPath(assetPath, fallbackAssetPath)
    scope.launch {
        val loaded =
            videoCache.loadDescriptor(workspaceKey, resolved, resolveAssetFile(resolved)) { path ->
                controller.readVideoDescriptor(path)
            }
        if (currentWorkspaceKey() == workspaceKey) {
            loaded
                .onSuccess { descriptor -> openVideo(resolved, descriptor, label, origin) }
                .onFailure { onDialogError(it.message ?: "无法读取外部视频描述（$resolved）") }
        }
    }
}

internal fun AppMediaHost.showVideoRebindPrompt(
    assetPath: String,
    descriptor: VideoDescriptor,
    label: String,
) {
    val workspaceKey = currentWorkspaceKey() ?: return
    val title = descriptor.displayName.ifBlank { label }.ifBlank { "外部视频" }
    mutableRebindPrompt.value =
        VideoRebindPrompt(
            workspaceKey = workspaceKey,
            assetPath = assetPath,
            title = title,
            reason = "原视频文件已移动或读取权限已失效，请重新选择视频文件关联。",
        )
}
