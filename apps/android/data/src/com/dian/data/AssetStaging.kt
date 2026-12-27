package com.dian.data

import android.system.Os
import android.system.OsConstants
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONObject

private const val DIGEST_BUFFER_BYTES = 8192
private const val ASSET_MODE = 384
private const val ASSET_STAGE_PREFIX = ".dian-asset-"
private const val ASSET_STAGE_SUFFIX = ".tmp"
private val STAGE_TOKEN_REGEX = Regex("^[0-9a-fA-F-]+$")

private class ReplaceAssetArgs(
    val token: String,
    val path: String,
    val expectedSha: String,
    val expectedLen: Long,
    val proposedLen: Long,
    val proposedSha: String,
)

internal fun isStageTempName(name: String): Boolean =
    name.startsWith(ASSET_STAGE_PREFIX) && name.endsWith(ASSET_STAGE_SUFFIX)

internal fun executeAssetMutation(
    resources: FileResources,
    kind: String,
    action: JSONObject,
): JSONObject =
    when (kind) {
        "write_asset_stage" -> {
            writeAssetStage(
                resources,
                action.getString("token"),
                action.getString("path"),
                action.getLong("offset"),
                hexBytes(action.getString("hex")),
            )
            obj("kind" to "written")
        }
        "publish_asset_stage" -> {
            publishAssetStage(
                resources,
                action.getString("token"),
                action.getString("path"),
                action.getLong("expected_len"),
                action.getString("expected_sha256"),
            )
            obj("kind" to "written")
        }
        "replace_asset_stage" ->
            obj(
                "kind" to "flag",
                "value" to
                    replaceAssetStage(
                        resources,
                        ReplaceAssetArgs(
                            token = action.getString("token"),
                            path = action.getString("path"),
                            expectedSha = action.getString("expected_sha256"),
                            expectedLen = action.getLong("expected_len"),
                            proposedLen = action.getLong("proposed_len"),
                            proposedSha = action.getString("proposed_sha256"),
                        ),
                    ),
            )
        "discard_asset_stage" -> {
            discardAssetStage(resources, action.getString("token"), action.getString("path"))
            obj("kind" to "written")
        }
        "remove_asset" ->
            obj(
                "kind" to "flag",
                "value" to
                    removeGuardedAsset(
                        resources,
                        action.getString("path"),
                        action.getString("expected_sha256"),
                        action.getLong("expected_len"),
                    ),
            )
        else -> throw IllegalArgumentException("未知媒体写入动作")
    }

private fun stageFileFor(target: File, token: String): Pair<File, File> {
    require(STAGE_TOKEN_REGEX.matches(token)) { "无效的媒体暂存令牌" }
    val parent = target.parentFile ?: throw FileNotFoundException("缺少媒体父目录")
    val stage = File(parent, "$ASSET_STAGE_PREFIX$token$ASSET_STAGE_SUFFIX")
    return parent to stage
}

private fun ensureParentDirectories(root: File, directory: File) {
    if (directory == root) return
    if (!directory.exists()) {
        val parent = checkNotNull(directory.parentFile) { "缺少父目录" }
        ensureParentDirectories(root, parent)
        check(directory.mkdir()) { "媒体目录创建失败" }
        FileResources.syncDirectory(parent)
    }
    if (!directory.isDirectory || Files.isSymbolicLink(directory.toPath())) {
        throw FileNotFoundException("媒体父路径不是普通目录")
    }
}

private fun writeAssetStage(
    resources: FileResources,
    token: String,
    path: String,
    offset: Long,
    bytes: ByteArray,
) {
    require(offset >= 0L && bytes.size <= BACKUP_CHUNK) { "无效的媒体暂存块" }
    val dest = resolveAssetFile(resources, path)
    val (parent, stage) = stageFileFor(dest, token)
    ensureParentDirectories(resources.root, parent)
    if (Files.isSymbolicLink(stage.toPath())) throw FileNotFoundException("拒绝符号链接暂存文件")
    if (offset == 0L) {
        val fd =
            Os.open(
                stage.absolutePath,
                OsConstants.O_WRONLY or OsConstants.O_CREAT or OsConstants.O_EXCL,
                ASSET_MODE,
            )
        FileOutputStream(fd).use { stream ->
            if (bytes.isNotEmpty()) stream.write(bytes)
            stream.fd.sync()
        }
        FileResources.syncDirectory(parent)
    } else {
        check(stage.isFile) { "缺少前置媒体暂存块" }
        RandomAccessFile(stage, "rw").use { raf ->
            check(raf.length() == offset) { "媒体暂存偏移不一致" }
            raf.seek(offset)
            raf.write(bytes)
            raf.fd.sync()
        }
    }
}

private fun publishAssetStage(
    resources: FileResources,
    token: String,
    path: String,
    expectedLen: Long,
    expectedSha: String,
) {
    val dest = resolveAssetFile(resources, path)
    val (parent, stage) = stageFileFor(dest, token)
    try {
        if (!stage.isFile || Files.isSymbolicLink(stage.toPath())) {
            throw FileNotFoundException("媒体暂存文件缺失")
        }
        check(matchesDigest(stage, expectedLen, expectedSha)) { "媒体暂存校验和不匹配" }
        syncRegularFile(stage)
        check(NativeBridge.publishNewFile(stage.absolutePath, dest.absolutePath)) { "受控媒体目标已存在" }
        FileResources.syncDirectory(parent)
    } finally {
        runCatching { Files.deleteIfExists(stage.toPath()) }
    }
}

private fun replaceAssetStage(resources: FileResources, args: ReplaceAssetArgs): Boolean {
    val dest = resolveAssetFile(resources, args.path)
    val (parent, stage) = stageFileFor(dest, args.token)
    return try {
        if (!stage.isFile || Files.isSymbolicLink(stage.toPath())) {
            throw FileNotFoundException("媒体暂存文件缺失")
        }
        check(matchesDigest(stage, args.proposedLen, args.proposedSha)) { "媒体替换暂存校验和不匹配" }
        syncRegularFile(stage)
        val validDest =
            dest.isFile &&
                !Files.isSymbolicLink(dest.toPath()) &&
                matchesDigest(dest, args.expectedLen, args.expectedSha)
        if (validDest) {
            Files.move(
                stage.toPath(),
                dest.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
            FileResources.syncDirectory(parent)
            true
        } else {
            false
        }
    } finally {
        runCatching { Files.deleteIfExists(stage.toPath()) }
    }
}

private fun discardAssetStage(resources: FileResources, token: String, path: String) {
    val dest = resolveAssetFile(resources, path)
    val (_, stage) = stageFileFor(dest, token)
    if (Files.isSymbolicLink(stage.toPath())) throw FileNotFoundException("拒绝符号链接暂存文件")
    Files.deleteIfExists(stage.toPath())
}

private fun removeGuardedAsset(
    resources: FileResources,
    path: String,
    expectedSha: String,
    expectedLen: Long,
): Boolean {
    val file = resolveAssetFile(resources, path)
    val removed =
        when {
            !file.exists() -> false
            !file.isFile -> throw FileNotFoundException("受控媒体不是普通文件")
            !matchesDigest(file, expectedLen, expectedSha) -> false
            else -> {
                check(file.delete()) { "受控媒体删除失败" }
                FileResources.syncDirectory(
                    file.parentFile ?: throw FileNotFoundException("缺少媒体父目录")
                )
                true
            }
        }
    return removed
}

private fun syncRegularFile(file: File) {
    val fd = Os.open(file.absolutePath, OsConstants.O_RDONLY, 0)
    try {
        Os.fsync(fd)
    } finally {
        Os.close(fd)
    }
}

private fun matchesDigest(file: File, expectedLen: Long, expectedSha: String): Boolean {
    if (file.length() != expectedLen) return false
    val digest = MessageDigest.getInstance("SHA-256")
    file.inputStream().use { input ->
        val buffer = ByteArray(DIGEST_BUFFER_BYTES)
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            digest.update(buffer, 0, count)
        }
    }
    return bytesHex(digest.digest()) == expectedSha
}
