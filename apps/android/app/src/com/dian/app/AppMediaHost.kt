package com.dian.app

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.dian.model.VideoDescriptor
import com.dian.model.WorkspaceController
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val CAMERA_PROVIDER_AUTHORITY = "com.dian.app.capture"
internal const val MAX_GALLERY_ITEMS = 64

internal data class ViewingImage(
    val assetPath: String,
    val fallbackAssetPath: String? = null,
    val title: String = "",
)

internal data class ViewingImageGallery(
    val items: List<ViewingImage>,
    val initialIndex: Int,
    val moduleId: String? = null,
)

internal data class VideoRebindPrompt(
    val workspaceKey: String,
    val assetPath: String,
    val title: String,
    val reason: String,
)

internal class AppMediaHost(
    internal val context: Context,
    internal val scope: CoroutineScope,
    val controller: WorkspaceController,
    val audioPlayer: SingleAudioPlayer,
    val audioRecorder: MediaAudioRecorder,
    private val assetResolver: (String) -> File?,
    internal val onDialogError: (String) -> Unit,
) {
    internal val pending = PendingMediaCallbacks()
    val playingVideo = MutableStateFlow<VideoSession?>(null)
    val videoCache = MediaVideoCache()
    val quickMedia = QuickMediaCoordinator()
    val coverImages = ModuleCoverImageStore(context)
    internal val mutableViewingGallery = MutableStateFlow<ViewingImageGallery?>(null)
    val viewingGallery: StateFlow<ViewingImageGallery?> = mutableViewingGallery.asStateFlow()
    internal val mutableRebindPrompt = MutableStateFlow<VideoRebindPrompt?>(null)
    val rebindPrompt: StateFlow<VideoRebindPrompt?> = mutableRebindPrompt.asStateFlow()
    internal var launchCamera: ((Uri) -> Unit)? = null
    internal var launchGallery: ((PickVisualMediaRequest) -> Unit)? = null
    internal var launchVideoPicker: ((PickVisualMediaRequest) -> Unit)? = null
    internal var launchVideoFilePicker: ((Array<String>) -> Unit)? = null
    internal var launchAudioPermission: ((String) -> Unit)? = null

    fun resolveAssetFile(assetPath: String): File? = assetResolver(assetPath)

    fun hasActivePicker(): Boolean =
        pending.captureFile != null ||
            pending.captureEditToken != null ||
            pending.galleryEditToken != null ||
            pending.quickCaptureSession != null ||
            pending.quickGallerySession != null ||
            pending.videoAction != null

    fun pickCamera(editToken: String, onInserted: (String) -> Unit) {
        val dir = File(context.cacheDir, "camera_captures").apply { mkdirs() }
        val file = File(dir, "${UUID.randomUUID()}.jpg")
        val uri =
            runCatching { FileProvider.getUriForFile(context, CAMERA_PROVIDER_AUTHORITY, file) }
                .onFailure {
                    file.delete()
                    onDialogError("无法创建拍照临时文件：${it.message ?: "存储不可用"}")
                }
                .getOrNull() ?: return
        pending.captureFile?.delete()
        pending.captureEditToken = editToken
        pending.captureModuleId = controller.state.value.draft?.module
        pending.captureFile = file
        pending.captureInserted = onInserted
        launchCamera?.invoke(uri)
    }

    fun pickGallery(editToken: String, onInserted: (String) -> Unit) {
        pending.galleryEditToken = editToken
        pending.galleryModuleId = controller.state.value.draft?.module
        pending.galleryInserted = onInserted
        try {
            launchGallery?.invoke(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
            )
        } catch (_: ActivityNotFoundException) {
            onDialogError("设备上没有可用的系统相册选择器")
        }
    }

    fun pickVideo(editToken: String, onInserted: (String) -> Unit) {
        pending.videoAction =
            PendingVideoAction.Insert(editToken, controller.state.value.draft?.module, onInserted)
        try {
            launchVideoPicker?.invoke(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
            )
        } catch (_: ActivityNotFoundException) {
            launchVideoFilePicker?.invoke(arrayOf("video/*"))
        }
    }

    fun rebindVideo(assetPath: String, fromDocuments: Boolean = false) {
        val workspaceKey = currentWorkspaceKey()
        if (workspaceKey != null) {
            dismissRebindPrompt()
            pending.videoAction = PendingVideoAction.Rebind(workspaceKey, assetPath)
            if (fromDocuments) {
                launchVideoFilePicker?.invoke(arrayOf("video/*"))
            } else {
                try {
                    launchVideoPicker?.invoke(
                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly)
                    )
                } catch (_: ActivityNotFoundException) {
                    launchVideoFilePicker?.invoke(arrayOf("video/*"))
                }
            }
        }
    }

    fun startVoice(editToken: String, onInserted: (String) -> Unit) {
        pending.voiceEditToken = editToken
        pending.voiceModuleId = controller.state.value.draft?.module
        pending.voiceInserted = onInserted
        val granted =
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        if (granted) scope.launch { audioRecorder.startRecording() }
        else launchAudioPermission?.invoke(Manifest.permission.RECORD_AUDIO)
    }

    fun stopVoice() {
        val editToken = pending.voiceEditToken
        val moduleId = pending.voiceModuleId
        val onInserted = pending.voiceInserted
        scope.launch {
            audioRecorder
                .stopAndCollect()
                .onSuccess { clip -> publishCollectedVoice(editToken, moduleId, onInserted, clip) }
                .onFailure { failure ->
                    audioRecorder.setUploading(false)
                    onDialogError(failure.message ?: "录音失败")
                }
        }
    }

    fun cancelVoice() {
        pending.voiceEditToken = null
        pending.voiceModuleId = null
        pending.voiceInserted = null
        audioRecorder.cancelRecording()
    }

    fun toggleAudio(assetPath: String, title: String) {
        audioPlayer.toggle(assetPath, title, assetResolver)
    }

    fun openVideo(
        assetPath: String,
        descriptor: VideoDescriptor,
        label: String = "",
        origin: VideoOrigin = VideoOrigin(),
    ) {
        if (!MediaVideoPipeline.canReadVideoUri(context, descriptor.uri)) {
            showVideoRebindPrompt(assetPath, descriptor, label)
        } else {
            val workspace = currentWorkspaceKey() ?: return
            audioPlayer.pauseForBackground()
            playingVideo.value = VideoSession(workspace, assetPath, descriptor, label, origin)
        }
    }
}

internal fun AppMediaHost.openExternalVideo(video: VideoSession) {
    if (video.workspace != currentWorkspaceKey()) return
    val descriptor = video.descriptor
    MediaVideoPipeline.launchExternalVideo(context, descriptor.uri, descriptor.mimeType)
        .onFailure { failure ->
            if (failure.cause is SecurityException) {
                showVideoRebindPrompt(video.assetPath, descriptor, video.label)
            } else {
                onDialogError(failure.message ?: "无法打开外部视频")
            }
        }
}

internal val LocalMediaHost = staticCompositionLocalOf<AppMediaHost> { error("MediaHost missing") }

@Composable
internal fun rememberAppMediaHost(
    controller: WorkspaceController,
    audioPlayer: SingleAudioPlayer,
    audioRecorder: MediaAudioRecorder,
    assetResolver: (String) -> File?,
    onDialogError: (String) -> Unit,
): AppMediaHost {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host =
        remember(controller, audioPlayer, audioRecorder) {
            AppMediaHost(
                context = context,
                scope = scope,
                controller = controller,
                audioPlayer = audioPlayer,
                audioRecorder = audioRecorder,
                assetResolver = assetResolver,
                onDialogError = onDialogError,
            )
        }
    val cameraLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { captured ->
            host.onCameraResult(captured)
        }
    val galleryLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            host.onGalleryResult(uri)
        }
    val videoLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            host.onVideoResult(uri)
        }
    val videoFileLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            host.onVideoResult(uri)
        }
    val permissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            host.onAudioPermissionResult(granted)
        }
    host.launchCamera = cameraLauncher::launch
    host.launchGallery = galleryLauncher::launch
    host.launchVideoPicker = videoLauncher::launch
    host.launchVideoFilePicker = videoFileLauncher::launch
    host.launchAudioPermission = permissionLauncher::launch
    return host
}
