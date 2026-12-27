package com.dian.app

import android.app.Application
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.dian.data.AndroidWorkspaceRepository
import com.dian.model.WorkspaceController
import com.dian.model.restoreViewing
import java.io.File

class WorkspaceViewModel(application: Application) : AndroidViewModel(application) {
    private val repository = AndroidWorkspaceRepository(application)
    internal val captures = CaptureQueue()
    val controller =
        WorkspaceController(repository, viewModelScope).apply {
            restoreViewing(
                application.viewingPreferences().getStringSet("canvases", emptySet()).orEmpty()
            )
        }
    internal val startup = WorkspaceStartupCoordinator(application)
    internal val audioPlayer = SingleAudioPlayer(application)
    internal val audioRecorder = MediaAudioRecorder(application)
    internal val rulerFeedback = RulerFeedbackCoordinator(application, audioRecorder)
    internal val canvasMotion = CanvasMotionCoordinator()

    internal fun resolveAssetFile(assetPath: String): File? =
        repository.resolveManagedAssetFile(assetPath)

    override fun onCleared() {
        canvasMotion.clearAll()
        rulerFeedback.release()
        audioRecorder.release()
        audioPlayer.release()
        controller.close()
    }
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycle.addObserver(FloatingDiary(this))
        DotMatrixFontBank.init(applicationContext)
        val model = ViewModelProvider(this)[WorkspaceViewModel::class.java]
        if (savedInstanceState == null) model.captures.receive(intent, ::showCaptureError)
        setContent {
            PhosmeshApp(
                controller = model.controller,
                captures = model.captures,
                startup = model.startup,
                audioPlayer = model.audioPlayer,
                audioRecorder = model.audioRecorder,
                rulerFeedback = model.rulerFeedback,
                canvasMotion = model.canvasMotion,
                resolveAssetFile = model::resolveAssetFile,
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        ViewModelProvider(this)[WorkspaceViewModel::class.java]
            .captures
            .receive(intent, ::showCaptureError)
    }

    private fun showCaptureError(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    fun rememberTree(uri: android.net.Uri) {
        contentResolver.takePersistableUriPermission(
            uri,
            Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
    }
}
