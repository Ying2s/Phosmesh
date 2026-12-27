package com.dian.data

import org.json.JSONObject

private const val MAX_MANIFEST_BYTES = 4096
private const val RESTORE_MARKER = ".dian/restore-incomplete"
private const val MANIFEST = ".dian/workspace.json"

internal fun readGuardedDocument(resources: FileResources, action: JSONObject): JSONObject {
    val expected = action.getString("manifest")
    if (resources.read(resources.resolve(RESTORE_MARKER), MAX_MANIFEST_BYTES) != null) {
        return obj("kind" to "restore_incomplete")
    }
    val actual = resources.read(resources.resolve(MANIFEST), MAX_MANIFEST_BYTES)
    return if (actual != expected) obj("kind" to "changed", "observed" to actual)
    else {
        val source =
            resources.read(resources.resolve(action.getString("path")), action.getInt("limit"))
        obj("kind" to "source", "source" to source)
    }
}

internal fun verifyCapabilitiesGuarded(resources: FileResources, action: JSONObject): JSONObject {
    require(action.has("manifest") && action.has("staged_manifest")) { "缺少工作区清单预检字段" }
    val expectedManifest = if (action.isNull("manifest")) null else action.getString("manifest")
    val expectedStaged =
        if (action.isNull("staged_manifest")) null else action.getString("staged_manifest")
    val restorePresent =
        resources.read(resources.resolve(RESTORE_MARKER), MAX_MANIFEST_BYTES) != null
    val actualManifest = resources.read(resources.resolve(MANIFEST), MAX_MANIFEST_BYTES)
    val actualStaged = resources.read(resources.resolve("$MANIFEST.part"), MAX_MANIFEST_BYTES)
    if (restorePresent || actualManifest != expectedManifest || actualStaged != expectedStaged) {
        return obj("kind" to "changed", "observed" to null)
    }
    resources.verifyCapabilities()
    return obj("kind" to "written")
}
