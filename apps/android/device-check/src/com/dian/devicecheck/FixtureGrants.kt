package com.dian.devicecheck

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.DocumentsContract

/** Release only runner-owned grants; never revoke a user's parent directory permission. */
internal fun releaseFixtureGrants(
    context: Context,
    options: Bundle,
    releasingFailure: Boolean = false,
) {
    if (shouldKeepGrants(options, releasingFailure)) return
    val roots = mutableListOf<String>()
    options.getString("folder")?.let {
        require(it.matches(Regex("Acceptance-[0-9a-f]{32}")))
        roots.add(
            (if (options.getString("phase") in setOf("permission", "draft")) "restores/"
            else "workspace/") + it
        )
    }
    options.getString("backup_area")?.let {
        require(it.matches(Regex("Acceptance-[0-9a-f]{32}")))
        roots.add("restores/$it")
    }
    val resolver = context.contentResolver
    resolver.persistedUriPermissions.forEach { permission ->
        val uri = permission.uri
        if (uri.authority == "com.dian.workspace") {
            val id =
                when {
                    DocumentsContract.isTreeUri(uri) -> DocumentsContract.getTreeDocumentId(uri)
                    DocumentsContract.isDocumentUri(context, uri) ->
                        DocumentsContract.getDocumentId(uri)
                    else -> return@forEach
                }
            if (roots.any { id == it || id.startsWith("$it/") }) {
                val flags =
                    (if (permission.isReadPermission) Intent.FLAG_GRANT_READ_URI_PERMISSION
                    else 0) or
                        (if (permission.isWritePermission) Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        else 0)
                check(flags != 0)
                resolver.releasePersistableUriPermission(uri, flags)
            }
        }
    }
}

private fun shouldKeepGrants(options: Bundle, releasingFailure: Boolean): Boolean =
    keepUpgradeGrants(options) || (!releasingFailure && keepCreationGrants(options))

private fun keepUpgradeGrants(options: Bundle): Boolean =
    options.getString("phase") == "upgrade-prepare" &&
        options.getString("isolated_release_device") == "true"

private fun keepCreationGrants(options: Bundle): Boolean =
    options.getString("phase") == "creation" && options.getString("keep_grants") == "true"
