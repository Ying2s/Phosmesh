package com.dian.data

import android.content.ContentProviderClient
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.RemoteException
import android.provider.DocumentsContract
import com.dian.model.FailureKind
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceFailureReason
import org.json.JSONObject

internal class SafResourceStore(private val context: Context, private val tree: Uri) {
    private var scanClient: ContentProviderClient? = null

    fun verifyProviderAndGrant() {
        if (
            !DocumentsContract.isTreeUri(tree) || tree.authority != DianDocumentsProvider.AUTHORITY
        ) {
            throw WorkspaceFailure(
                FailureKind.STORAGE,
                "当前仅支持 Phosmesh 提供的目录。请点目录选择器左上角菜单，选择 Phosmesh，再创建或选择文件夹。",
            )
        }
        requireGrant()
    }

    fun verifyCapabilities() {
        verifyProviderAndGrant()
        val reply = call("dian.capabilities", null)
        val versionConfirmed = reply.containsKey("schema") && reply.getInt("schema") == 1
        val syncConfirmed =
            reply.containsKey("namespace_sync") && reply.getBoolean("namespace_sync")
        if (!versionConfirmed || !syncConfirmed) {
            throw WorkspaceFailure(FailureKind.STORAGE, "提供方没有确认目录与文件同步能力")
        }
    }

    fun perform(request: String): String {
        val kind = JSONObject(request).getJSONObject("action").getString("kind")
        // A checked read command can finish its scan. Every mutation rechecks access,
        // including recovery/sync primitives, even if authorization changed mid-command.
        if (kind !in READ_ONLY_RESOURCE_ACTIONS) requireGrant()
        return call("dian.resource", request).getString("response")
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "提供方遗漏资源回复")
    }

    /** A bridge serializes scans and their synchronous storage callbacks. */
    fun <T> withScanClient(scan: () -> T): T {
        check(scanClient == null)
        val client =
            context.contentResolver.acquireContentProviderClient(tree)
                ?: throw WorkspaceFailure(FailureKind.STORAGE, "无法连接工作区提供方")
        return client.use {
            scanClient = client
            try {
                scan()
            } finally {
                scanClient = null
            }
        }
    }

    private companion object {
        val READ_ONLY_RESOURCE_ACTIONS =
            setOf(
                "read",
                "read_guarded_document",
                "list_documents",
                "list_metadata",
                "list_assets",
                "read_asset_chunk",
                "supports_guarded_asset_delete",
            )
    }

    private fun call(method: String, request: String?): Bundle {
        val extras = Bundle().apply { putString("root", DocumentsContract.getTreeDocumentId(tree)) }
        val result =
            providerCall(method, request, extras)
                ?: throw WorkspaceFailure(FailureKind.STORAGE, "提供方没有返回执行结果")
        if (result.containsKey("error"))
            throw WorkspaceFailure(FailureKind.STORAGE, result.getString("error") ?: "提供方执行失败")
        return result
    }

    private fun providerCall(method: String, request: String?, extras: Bundle): Bundle? =
        try {
            val active = scanClient
            if (active == null) context.contentResolver.call(tree, method, request, extras)
            else active.call(method, request, extras)
        } catch (error: RemoteException) {
            throw WorkspaceFailure(FailureKind.STORAGE, "工作区提供方连接已中断", error)
        }

    fun requireGrant() {
        val selected = DocumentsContract.getTreeDocumentId(tree)
        val granted =
            context.contentResolver.persistedUriPermissions.any { permission ->
                if (
                    permission.uri.authority != tree.authority ||
                        !DocumentsContract.isTreeUri(permission.uri)
                )
                    false
                else {
                    val parent = DocumentsContract.getTreeDocumentId(permission.uri)
                    permission.isReadPermission &&
                        permission.isWritePermission &&
                        (selected == parent || selected.startsWith("$parent/"))
                }
            }
        if (!granted) {
            throw WorkspaceFailure(
                FailureKind.STORAGE,
                "工作区目录授权已失效，请重新通过系统选择器授权",
                reason = WorkspaceFailureReason.PERMISSION_DENIED,
            )
        }
    }
}
