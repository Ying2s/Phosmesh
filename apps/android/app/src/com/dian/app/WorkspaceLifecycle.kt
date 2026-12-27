package com.dian.app

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.dian.data.DianDocumentsProvider
import com.dian.model.WorkspaceController
import com.dian.model.attach
import com.dian.model.autoSaveQuickEdit
import com.dian.model.isFullScreenEditor
import com.dian.model.isQuickEditSheet
import com.dian.model.reauthorize
import com.dian.model.saveEditor

@Composable
internal fun rememberWorkspacePicker(
    controller: WorkspaceController,
    navigation: AppNavigation,
    onWorkspaceSelected: (String) -> Unit = {},
): WorkspacePickers {
    val context = LocalContext.current
    var create by rememberSaveable { mutableStateOf(false) }
    var grant by rememberSaveable { mutableStateOf(false) }
    val picker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null) {
                try {
                    if (!grant)
                        context.contentResolver.takePersistableUriPermission(
                            uri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION or
                                Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                        )
                    onWorkspaceSelected(uri.toString())
                    if (grant) controller.reauthorize(uri.toString())
                    else controller.attach(uri.toString(), create)
                } catch (error: SecurityException) {
                    navigation.dialog = DialogRequest.Error(error.message ?: error.toString())
                }
            }
        }
    return WorkspacePickers(
        { value ->
            create = value
            grant = false
            picker.launch(DianDocumentsProvider.initialUri())
        },
        {
            grant = true
            create = false
            picker.launch(
                controller.state.value.treeUri?.let(android.net.Uri::parse)
                    ?: DianDocumentsProvider.initialUri()
            )
        },
    )
}

@Composable
internal fun WorkspaceLifecycle(
    controller: WorkspaceController,
    canvasVisible: Boolean,
    onForeground: (Boolean) -> Unit = {},
    onBackground: () -> Unit = {},
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, controller, onForeground, onBackground) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                controller.foreground(true)
                onForeground(true)
            }
            if (event == Lifecycle.Event.ON_RESUME) controller.resumeObservation()
            if (event == Lifecycle.Event.ON_STOP) {
                controller.foreground(false)
                onForeground(false)
                onBackground()
            }
        }
        lifecycle.addObserver(observer)
        val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        controller.foreground(started)
        onForeground(started)
        onDispose {
            lifecycle.removeObserver(observer)
            controller.foreground(false)
            onForeground(false)
        }
    }
    DisposableEffect(lifecycle, controller, canvasVisible) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) controller.visible(canvasVisible)
            if (event == Lifecycle.Event.ON_STOP) controller.visible(false)
        }
        lifecycle.addObserver(observer)
        controller.visible(
            canvasVisible && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        )
        onDispose {
            lifecycle.removeObserver(observer)
            controller.visible(false)
        }
    }
}

@Composable
internal fun PhosmeshBackgroundLifecycle(
    controller: WorkspaceController,
    rulerFeedback: RulerFeedbackCoordinator,
    mediaHost: AppMediaHost,
    canvasMotion: CanvasMotionCoordinator,
) {
    WorkspaceLifecycle(
        controller = controller,
        canvasVisible = true,
        onForeground = rulerFeedback::setForeground,
    ) {
        flushActiveEditorOnStop(controller, mediaHost)
        mediaHost.audioPlayer.pauseForBackground()
        mediaHost.audioRecorder.cancelForBackground()
        mediaHost.quickMedia.cancelForBackground()
        canvasMotion.clearAll()
    }
    DisposableEffect(canvasMotion) { onDispose { canvasMotion.clearAll() } }
}

private fun flushActiveEditorOnStop(controller: WorkspaceController, mediaHost: AppMediaHost) {
    val current = controller.state.value
    val shouldFlushSave =
        current.editorSaveAvailable &&
            !current.busy &&
            current.review == null &&
            current.error == null &&
            !mediaHost.hasActivePicker()
    if (shouldFlushSave) {
        if (current.isQuickEditSheet()) controller.autoSaveQuickEdit()
        else if (current.isFullScreenEditor()) controller.saveEditor()
    }
}
