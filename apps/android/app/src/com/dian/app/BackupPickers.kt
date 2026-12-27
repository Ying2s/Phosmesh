package com.dian.app

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.dian.data.DianDocumentsProvider
import com.dian.model.WorkspaceController
import com.dian.model.backupSelectionFailed
import com.dian.model.exportBackup

internal class BackupPickers(val export: () -> Unit, val input: () -> Unit, val parent: () -> Unit)

private class BackupDocumentContract :
    ActivityResultContracts.CreateDocument("application/octet-stream") {
    override fun createIntent(context: Context, input: String): Intent =
        super.createIntent(context, input)
            .putExtra(DocumentsContract.EXTRA_INITIAL_URI, DianDocumentsProvider.restoresUri())
}

@Composable
internal fun rememberBackupPickers(
    controller: WorkspaceController,
    chooseInput: (String) -> Unit,
    chooseParent: (String) -> Unit,
): BackupPickers {
    val context = LocalContext.current
    val export =
        rememberLauncherForActivityResult(BackupDocumentContract()) { uri ->
            if (uri != null) controller.exportBackup(uri.toString())
        }
    val input =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) chooseInput(uri.toString())
        }
    val destination =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            if (uri != null)
                try {
                    context.contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    chooseParent(uri.toString())
                } catch (error: SecurityException) {
                    controller.backupSelectionFailed(error.message ?: error.toString())
                }
        }
    return BackupPickers(
        { export.launch("Phosmesh.phosmesh-backup") },
        { input.launch(arrayOf("*/*")) },
        { destination.launch(DianDocumentsProvider.restoresUri()) },
    )
}
