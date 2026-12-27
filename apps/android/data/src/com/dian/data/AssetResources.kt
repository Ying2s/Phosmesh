package com.dian.data

import java.io.File
import java.io.FileNotFoundException
import java.io.RandomAccessFile
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject

private const val MAX_ASSET_DEPTH = 16
private const val MAX_ASSET_COUNT = 20_000

internal fun executeAssetAction(
    resources: FileResources,
    kind: String,
    action: JSONObject,
): JSONObject =
    when (kind) {
        "list_assets" -> obj("kind" to "assets", "entries" to listWorkspaceAssets(resources))
        "read_asset_chunk" ->
            obj(
                "kind" to "asset_chunk",
                "hex" to
                    readAssetChunk(
                        resources,
                        action.getString("path"),
                        action.getLong("offset"),
                        action.getInt("limit"),
                    ),
            )
        "write_asset_stage",
        "publish_asset_stage",
        "replace_asset_stage",
        "discard_asset_stage",
        "remove_asset" -> executeAssetMutation(resources, kind, action)
        "supports_guarded_asset_delete" -> obj("kind" to "flag", "value" to true)
        else -> throw IllegalArgumentException("未知媒体资源动作")
    }

internal fun resolveAssetFile(resources: FileResources, relative: String): File {
    require(relative.startsWith("assets/")) { "受控媒体路径必须位于 assets/ 目录" }
    return resources.resolve(relative)
}

private fun listWorkspaceAssets(resources: FileResources): JSONArray {
    val assetsRoot = File(resources.root, "assets")
    val entries =
        if (!assetsRoot.exists()) {
            emptyList()
        } else {
            if (!assetsRoot.isDirectory || Files.isSymbolicLink(assetsRoot.toPath())) {
                throw FileNotFoundException("assets 不是普通目录")
            }
            val collected = mutableListOf<Pair<String, Long>>()
            collectAssetEntries(resources, assetsRoot, 1, collected)
            collected.sortedBy { it.first }
        }
    return JSONArray(entries.map { (path, bytes) -> obj("path" to path, "bytes" to bytes) })
}

private fun collectAssetEntries(
    resources: FileResources,
    dir: File,
    depth: Int,
    collected: MutableList<Pair<String, Long>>,
) {
    check(depth <= MAX_ASSET_DEPTH) { "受控媒体目录层级超限" }
    for (child in checkNotNull(dir.listFiles()) { "受控媒体目录枚举失败" }) {
        val rel = child.relativeTo(resources.root).invariantSeparatorsPath
        resolveAssetFile(resources, rel)
        if (child.isDirectory) {
            collectAssetEntries(resources, child, depth + 1, collected)
        } else {
            check(child.isFile) { "受控媒体不是普通文件" }
            if (!isStageTempName(child.name)) {
                check(collected.size < MAX_ASSET_COUNT) { "受控媒体文件数量超限" }
                collected.add(rel to child.length())
            }
        }
    }
}

private fun readAssetChunk(
    resources: FileResources,
    path: String,
    offset: Long,
    limit: Int,
): String? {
    require(offset >= 0L && limit in 0..BACKUP_CHUNK) { "无效的媒体读取范围" }
    val file = resolveAssetFile(resources, path)
    return if (!file.exists()) {
        null
    } else {
        if (!file.isFile) throw FileNotFoundException("受控媒体不是普通文件")
        if (limit == 0) "" else bytesHex(readChunkBytes(file, offset, limit))
    }
}

private fun readChunkBytes(file: File, offset: Long, limit: Int): ByteArray =
    RandomAccessFile(file, "r").use { raf ->
        if (offset >= raf.length()) {
            ByteArray(0)
        } else {
            raf.seek(offset)
            val buffer = ByteArray(limit)
            var total = 0
            while (total < limit) {
                val read = raf.read(buffer, total, limit - total)
                if (read < 0) break
                total += read
            }
            buffer.copyOf(total)
        }
    }
