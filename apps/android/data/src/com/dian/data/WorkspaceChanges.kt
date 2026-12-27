package com.dian.data

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.dian.model.FailureKind
import com.dian.model.WorkspaceFailure
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate

/** Owned-provider changes are hints; lost/coalesced callbacks are covered by periodic scans. */
internal fun workspaceChanges(context: Context, tree: Uri?): Flow<Unit> = callbackFlow {
    if (tree == null) throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
    val resolver = context.contentResolver
    val selected = DocumentsContract.getTreeDocumentId(tree)
    val observer =
        object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                trySend(Unit)
            }

            override fun onChange(selfChange: Boolean, uri: Uri?) {
                if (uri == null || uri.mayAffectTree(selected)) trySend(Unit)
            }
        }
    val documents = "content://${DianDocumentsProvider.AUTHORITY}/document".toUri()
    try {
        resolver.registerContentObserver(documents, true, observer)
    } catch (failure: SecurityException) {
        throw WorkspaceFailure(FailureKind.STORAGE, "目录通知授权已失效", failure)
    }
    awaitClose { resolver.unregisterContentObserver(observer) }
}
    .conflate()

internal fun Uri.mayAffectTree(selected: String): Boolean {
    val route = pathSegments
    if (route.size != 2 || route[0] != "document" || route[1].isEmpty()) return true
    val changed = route[1]
    return changed == selected ||
        changed.startsWith("$selected/") ||
        selected.startsWith("$changed/")
}
