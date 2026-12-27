package com.dian.app

import android.content.Context
import android.provider.DocumentsContract
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import com.dian.data.DianDocumentsProvider
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceFailureReason
import com.dian.model.WorkspaceScreen
import com.dian.model.attachExpected
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val STARTUP_PREFS = "phosmesh_workspace_startup"
private const val KEY_TREE_URI = "tree_uri"
private const val KEY_WORKSPACE_ID = "workspace_id"
private val LOADING_CARD_MAX_WIDTH = 420.dp
private val BANNER_CARD_WIDTH = 1.dp

internal data class RememberedWorkspace(val treeUri: String, val workspaceId: String)

internal sealed interface StartupStatus {
    data object Idle : StartupStatus

    data class AutoAttaching(val saved: RememberedWorkspace) : StartupStatus

    data object Completed : StartupStatus

    data class AuthLost(val saved: RememberedWorkspace) : StartupStatus

    data class Mismatch(val saved: RememberedWorkspace, val message: String) : StartupStatus

    data class TransientFailure(val saved: RememberedWorkspace, val message: String) : StartupStatus
}

internal object ProcessAutoAttachGate {
    private val consumed = AtomicBoolean(false)

    fun tryConsume(): Boolean = consumed.compareAndSet(false, true)

    fun markConsumed() {
        consumed.set(true)
    }
}

internal class WorkspaceStartupCoordinator(private val appContext: Context) {
    private val mutableStatus = MutableStateFlow<StartupStatus>(StartupStatus.Idle)
    val status: StateFlow<StartupStatus> = mutableStatus.asStateFlow()
    private var pendingManualUri: String? = null

    fun markManualWorkspaceSelection(uri: String) {
        ProcessAutoAttachGate.markConsumed()
        pendingManualUri = uri
        if (mutableStatus.value !is StartupStatus.Completed) {
            mutableStatus.value = StartupStatus.Idle
        }
    }

    fun maybeStartAutoAttach(controller: WorkspaceController) {
        if (controller.state.value.attached) {
            ProcessAutoAttachGate.markConsumed()
        } else if (ProcessAutoAttachGate.tryConsume()) {
            loadRememberedWorkspace(appContext)?.let { saved ->
                launchAutoAttach(controller, saved)
            }
        }
    }

    fun retryLastWorkspace(controller: WorkspaceController) {
        val current = mutableStatus.value
        val saved =
            when (current) {
                is StartupStatus.TransientFailure -> current.saved
                is StartupStatus.AuthLost -> current.saved
                else -> loadRememberedWorkspace(appContext)
            }
        saved?.let { launchAutoAttach(controller, it) }
    }

    fun observeScreen(screen: WorkspaceScreen) {
        handleAutoAttachOutcome(screen)
        handleManualConfirmation(screen)
    }

    private fun launchAutoAttach(controller: WorkspaceController, saved: RememberedWorkspace) {
        if (!hasPersistedReadWriteGrant(appContext, saved.treeUri)) {
            mutableStatus.value = StartupStatus.AuthLost(saved)
        } else {
            mutableStatus.value = StartupStatus.AutoAttaching(saved)
            controller.attachExpected(saved.treeUri, saved.workspaceId)
        }
    }

    private fun handleAutoAttachOutcome(screen: WorkspaceScreen) {
        val current = mutableStatus.value as? StartupStatus.AutoAttaching
        if (current != null) {
            val failure = screen.error
            if (hasOpenedOrConflictState(screen)) {
                mutableStatus.value = StartupStatus.Completed
            } else if (!screen.busy && failure != null) {
                mutableStatus.value = classifyStartupFailure(current.saved, failure)
            }
        }
    }

    private fun handleManualConfirmation(screen: WorkspaceScreen) {
        val targetUri = pendingManualUri
        if (targetUri != null && !screen.busy && screen.error != null) {
            pendingManualUri = null
        } else if (targetUri != null && isConfirmedMount(screen, targetUri)) {
            val scene = screen.scene
            val uri = screen.treeUri
            if (scene != null && uri != null) {
                saveRememberedWorkspace(appContext, RememberedWorkspace(uri, scene.workspace))
                pendingManualUri = null
                mutableStatus.value = StartupStatus.Completed
            }
        }
    }
}

internal fun hasOpenedOrConflictState(screen: WorkspaceScreen): Boolean {
    val hasConflict = screen.review != null || screen.recycleReview != null || screen.recyclePending
    return screen.scene != null || hasConflict
}

internal fun isConfirmedMount(screen: WorkspaceScreen, targetUri: String): Boolean {
    val clean = !screen.busy && screen.attached && !screen.reauthorizationNeeded
    val loaded = screen.error == null && screen.scene != null
    val noConflict = screen.review == null && screen.recycleReview == null && !screen.recyclePending
    val ready = clean && loaded
    return ready && noConflict && screen.treeUri == targetUri
}

internal fun classifyStartupFailure(
    saved: RememberedWorkspace,
    failure: WorkspaceFailure,
): StartupStatus =
    when (failure.reason) {
        WorkspaceFailureReason.WORKSPACE_MISMATCH ->
            StartupStatus.Mismatch(saved, "该目录已不再是上次打开的工作区，请重新选择")
        WorkspaceFailureReason.PERMISSION_DENIED -> StartupStatus.AuthLost(saved)
        WorkspaceFailureReason.INVALID_WORKSPACE_ID,
        WorkspaceFailureReason.MANIFEST_CHANGED,
        WorkspaceFailureReason.MISSING_WORKSPACE ->
            StartupStatus.Mismatch(saved, failure.message ?: "无法自动打开上次工作区，请手动选择")
        WorkspaceFailureReason.GENERAL ->
            StartupStatus.TransientFailure(saved, failure.message ?: "暂时无法打开上次工作区，请重试")
    }

internal fun loadRememberedWorkspace(context: Context): RememberedWorkspace? {
    val prefs = context.getSharedPreferences(STARTUP_PREFS, Context.MODE_PRIVATE)
    val uri = prefs.getString(KEY_TREE_URI, null)?.takeIf { it.isNotBlank() }
    val id = prefs.getString(KEY_WORKSPACE_ID, null)?.takeIf { it.isNotBlank() }
    return if (uri != null && id != null) RememberedWorkspace(uri, id) else null
}

internal fun saveRememberedWorkspace(context: Context, remembered: RememberedWorkspace) {
    context.getSharedPreferences(STARTUP_PREFS, Context.MODE_PRIVATE).edit {
        putString(KEY_TREE_URI, remembered.treeUri)
        putString(KEY_WORKSPACE_ID, remembered.workspaceId)
    }
}

internal fun hasPersistedReadWriteGrant(context: Context, treeUriString: String): Boolean {
    val target = runCatching { treeUriString.toUri() }.getOrNull()
    val validTarget =
        target != null &&
            DocumentsContract.isTreeUri(target) &&
            target.authority == DianDocumentsProvider.AUTHORITY
    val selectedId = if (validTarget) DocumentsContract.getTreeDocumentId(target) else null
    return selectedId != null &&
        target != null &&
        context.contentResolver.persistedUriPermissions.any { permission ->
            val granted = permission.uri
            val sameAuthority =
                granted.authority == target.authority && DocumentsContract.isTreeUri(granted)
            val rw = permission.isReadPermission && permission.isWritePermission
            if (sameAuthority && rw) {
                val parentId = DocumentsContract.getTreeDocumentId(granted)
                selectedId == parentId || selectedId.startsWith("$parentId/")
            } else {
                false
            }
        }
}

@Composable
internal fun UnattachedWorkspaceContent(busy: Boolean, actions: WorkspaceHomeActions) {
    if (actions.startupStatus is StartupStatus.AutoAttaching) WorkspaceAutoAttachPanel()
    else WelcomePanel(busy, actions.pick, actions.startupStatus, actions.retryStartup)
}

@Composable
private fun WorkspaceAutoAttachPanel() {
    Box(Modifier.fillMaxSize().padding(AppSpace.large), contentAlignment = Alignment.Center) {
        Surface(
            modifier = Modifier.widthIn(max = LOADING_CARD_MAX_WIDTH).fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(BANNER_CARD_WIDTH, MaterialTheme.colorScheme.outlineVariant),
        ) {
            Column(
                Modifier.padding(AppSpace.large),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                MatrixMorphLoader(
                    color = MaterialTheme.colorScheme.primary,
                    size = 36.dp,
                )
                Text("正在恢复工作区…", style = MaterialTheme.typography.titleMedium)
            }
        }
    }
}

@Composable
internal fun WelcomeStartupBanner(status: StartupStatus, busy: Boolean, onRetry: () -> Unit) {
    val text =
        when (status) {
            is StartupStatus.AuthLost -> "上次工作区的目录授权已失效，请重新选择或授权原目录。"
            is StartupStatus.Mismatch -> status.message
            is StartupStatus.TransientFailure -> status.message
            StartupStatus.Idle,
            is StartupStatus.AutoAttaching,
            StartupStatus.Completed -> return
        }
    val isMismatch = status is StartupStatus.Mismatch
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color =
            if (isMismatch) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondaryContainer,
        contentColor =
            if (isMismatch) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            Modifier.fillMaxWidth().padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
            ) {
                Icon(AppIcons.Warning, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(text, style = MaterialTheme.typography.bodyMedium)
            }
            if (status is StartupStatus.TransientFailure) {
                OutlinedButton(onClick = onRetry, enabled = !busy) { Text("重试打开上次工作区") }
            }
        }
    }
}
