package com.dian.data

import com.dian.generated.DianNative
import com.dian.generated.PlatformStorage
import com.dian.model.BackupPreflight
import com.dian.model.Editor
import com.dian.model.FailureKind
import com.dian.model.MediaUploadRequest
import com.dian.model.PublishedMediaResult
import com.dian.model.PublishedVideoResult
import com.dian.model.RecoveredDraft
import com.dian.model.VideoDescriptor
import com.dian.model.VideoLinkPayload
import com.dian.model.WorkspaceBackupReceipt
import com.dian.model.WorkspaceCommand
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceFailureReason
import com.dian.model.WorkspaceReply
import java.io.IOException
import org.json.JSONObject

/** The sole handwritten consumer of generated bindings. All calls and close serialize. */
internal class NativeBridge(
    private val store: SafResourceStore,
    create: Boolean,
    expectedWorkspace: String? = null,
) : AutoCloseable {
    private var runtime: DianNative.WorkspaceRuntime? = translateNative {
        val storage = PlatformStorage(store::perform)
        if (expectedWorkspace != null) {
            require(!create) { "受约束挂载不能同时创建工作区" }
            DianNative.WorkspaceRuntime.openExpected(storage, expectedWorkspace)
        } else {
            DianNative.WorkspaceRuntime(storage, create)
        }
    }

    @Synchronized
    fun execute(operation: String, view: String?, command: WorkspaceCommand): WorkspaceReply =
        translateNative {
            store.requireGrant()
            val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
            val encoded =
                try {
                    encode(command)
                } catch (error: NumberFormatException) {
                    throw WorkspaceFailure(FailureKind.INPUT, "顺序必须是非负整数", error)
                }
            val request =
                obj("schema" to 1, "operation" to operation, "view" to view, "command" to encoded)
                    .toString()
            val rawReply =
                when (command) {
                    is WorkspaceCommand.Load,
                    is WorkspaceCommand.Observe,
                    is WorkspaceCommand.RebindDocuments ->
                        store.withScanClient { active.execute(request) }
                    else -> active.execute(request)
                }
            val response = JSONObject(rawReply)
            if (response.getInt("schema") != 1 || response.getString("operation") != operation) {
                throw WorkspaceFailure(FailureKind.PROTOCOL, "原生回复与请求身份不一致")
            }
            val result = decode(response.getJSONObject("result"))
            if (
                result is WorkspaceReply.Committed &&
                    result.operation != operation &&
                    command != WorkspaceCommand.Recover
            ) {
                throw WorkspaceFailure(FailureKind.PROTOCOL, "提交回执身份不一致")
            }
            result
        }

    @Synchronized
    fun checkpointDraft(operation: String, draft: Editor): EncodedDraft = translateNative {
        val response =
            draftResponse(runtime, operation) { active ->
                active.checkpointDraft(operation, draft.token, draft.title, draft.color, draft.body)
            }
        EncodedDraft(response.getString("workspace"), response.getString("source"))
    }

    @Synchronized
    fun prepareDraft(operation: String, source: String): PreparedDraft = translateNative {
        store.requireGrant()
        val response =
            draftResponse(runtime, operation) { it.prepareDraftRestore(operation, source) }
        val result = response.getJSONObject("result")
        PreparedDraft(
            response.getString("prepared"),
            result.getString("workspace"),
            recoveredDraft(result),
        )
    }

    @Synchronized
    fun acceptDraft(operation: String, prepared: String): RecoveredDraft = translateNative {
        recoveredDraft(
            draftResponse(runtime, operation) { it.acceptDraftRestore(operation, prepared) }
                .getJSONObject("result")
        )
    }

    @Synchronized
    fun workspaceIdentity(): String = translateNative {
        store.requireGrant()
        (runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")).workspaceIdentity()
    }

    @Synchronized
    fun publishMedia(operation: String, upload: MediaUploadRequest): PublishedMediaResult =
        translateNative {
            store.requireGrant()
            val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
            val request =
                obj(
                    "schema" to 1,
                    "operation" to operation,
                    "edit" to upload.editToken,
                    "canvas" to upload.canvas,
                    "kind" to upload.kind.wireName,
                    "extension" to upload.extension,
                    "label" to upload.label,
                )
            val response = JSONObject(active.publishMedia(request.toString(), upload.bytes))
            if (response.getInt("schema") != 1 || response.getString("operation") != operation) {
                throw WorkspaceFailure(FailureKind.PROTOCOL, "媒体发布回复与请求身份不一致")
            }
            decodePublishedMedia(response.getJSONObject("result"))
        }

    @Synchronized
    fun publishVideoLink(
        operation: String,
        editToken: String,
        payload: VideoLinkPayload,
    ): PublishedVideoResult = translateNative {
        store.requireGrant()
        val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
        val request =
            obj(
                "schema" to 1,
                "operation" to operation,
                "edit" to editToken,
                "uri" to payload.uri,
                "display_name" to payload.displayName,
                "mime_type" to payload.mimeType,
                "duration_ms" to payload.durationMs,
                "poster_extension" to payload.posterExtension,
            )
        val response = JSONObject(active.publishVideoLink(request.toString(), payload.posterBytes))
        if (response.getInt("schema") != 1 || response.getString("operation") != operation) {
            throw WorkspaceFailure(FailureKind.PROTOCOL, "视频链接发布回复与请求身份不一致")
        }
        decodePublishedVideo(response.getJSONObject("result"))
    }

    @Synchronized
    fun rebindVideoLink(
        operation: String,
        assetPath: String,
        payload: VideoLinkPayload,
    ): VideoDescriptor = translateNative {
        store.requireGrant()
        val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
        val request =
            obj(
                "schema" to 1,
                "operation" to operation,
                "asset_path" to assetPath,
                "uri" to payload.uri,
                "display_name" to payload.displayName,
                "mime_type" to payload.mimeType,
                "duration_ms" to payload.durationMs,
                "poster_extension" to payload.posterExtension,
            )
        val response = JSONObject(active.rebindVideoLink(request.toString(), payload.posterBytes))
        if (response.getInt("schema") != 1 || response.getString("operation") != operation) {
            throw WorkspaceFailure(FailureKind.PROTOCOL, "视频重绑定回复与请求身份不一致")
        }
        decodeVideoDescriptor(response.getJSONObject("result").getJSONObject("descriptor"))
    }

    @Synchronized
    fun readMediaDescriptor(assetPath: String): VideoDescriptor = translateNative {
        store.requireGrant()
        val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
        val response = JSONObject(active.readMediaDescriptor(assetPath))
        if (response.getInt("schema") != 1) {
            throw WorkspaceFailure(FailureKind.PROTOCOL, "未知视频描述回复版本")
        }
        decodeVideoDescriptor(response.getJSONObject("descriptor"))
    }

    @Synchronized
    override fun close() {
        runtime?.close()
        runtime = null
    }

    companion object {
        fun publishNewFile(source: String, destination: String): Boolean =
            try {
                translateNative { DianNative.publishNewFile(source, destination) }
            } catch (failure: WorkspaceFailure) {
                throw IOException(failure.message, failure)
            }

        fun inspectDraft(source: String): JSONObject = translateNative {
            val response = JSONObject(DianNative.inspectEditDraft(source))
            if (response.getInt("schema") != 1)
                throw WorkspaceFailure(FailureKind.PROTOCOL, "未知恢复草稿回复版本")
            response
        }
    }
}

internal fun draftResponse(
    runtime: DianNative.WorkspaceRuntime?,
    operation: String,
    call: (DianNative.WorkspaceRuntime) -> String,
): JSONObject {
    val active = runtime ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
    val response = JSONObject(call(active))
    if (response.getInt("schema") != 1 || response.getString("operation") != operation)
        throw WorkspaceFailure(FailureKind.PROTOCOL, "草稿回复与请求身份不一致")
    return response
}

internal fun recoveredDraft(result: JSONObject): RecoveredDraft {
    val original =
        (decode(result) as? WorkspaceReply.Editing)?.editor
            ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "没有返回原草稿编辑会话")
    val fields = result.getJSONObject("draft_fields")
    return RecoveredDraft(
        original,
        original.copy(
            title = fields.getString("title"),
            color = fields.getString("color"),
            body = fields.getString("body"),
        ),
    )
}

internal data class EncodedDraft(val workspace: String, val source: String)

internal data class PreparedDraft(
    val token: String,
    val workspace: String,
    val recovered: RecoveredDraft,
)

internal fun executeBackupInspect(resources: BackupResources, workspace: String): BackupPreflight =
    translateNative {
        val runtime = DianNative.BackupRuntime(PlatformStorage(resources::perform))
        try {
            val response = JSONObject(runtime.inspectBackup(workspace))
            if (response.getInt("schema") != 1) {
                throw WorkspaceFailure(FailureKind.PROTOCOL, "未知备份预检回复版本")
            }
            decodeBackupPreflight(response.getJSONObject("preflight"))
        } finally {
            runtime.close()
        }
    }

internal fun executeBackup(resources: BackupResources, workspace: String?): WorkspaceBackupReceipt =
    translateNative {
        val runtime = DianNative.BackupRuntime(PlatformStorage(resources::perform))
        try {
            val response =
                JSONObject(
                    if (workspace == null) runtime.restoreBackup()
                    else runtime.exportBackup(workspace)
                )
            if (response.getInt("schema") != 1)
                throw WorkspaceFailure(FailureKind.PROTOCOL, "未知备份回复版本")
            val value = response.getJSONObject("receipt")
            WorkspaceBackupReceipt(
                value.getString("workspace"),
                value.getInt("entries"),
                value.getLong("source_bytes"),
                value.getLong("archive_bytes"),
                value.getString("sha256"),
            )
        } finally {
            runtime.close()
        }
    }

internal fun verifyExpectedWorkspace(store: SafResourceStore, expectedWorkspace: String) =
    translateNative {
        DianNative.verifyExpectedWorkspace(PlatformStorage(store::perform), expectedWorkspace)
    }

internal inline fun <T> translateNative(block: () -> T): T =
    try {
        block()
    } catch (error: DianNative.NativeFailure) {
        throw failureFromNative(error)
    }

internal fun failureFromNative(error: DianNative.NativeFailure): WorkspaceFailure =
    when (error) {
        is DianNative.NativeFailure.Input -> inputFailure(error)
        is DianNative.NativeFailure.Protocol ->
            WorkspaceFailure(FailureKind.PROTOCOL, error.field0, error)
        is DianNative.NativeFailure.Storage ->
            WorkspaceFailure(FailureKind.STORAGE, error.field0, error)
        is DianNative.NativeFailure.Pending ->
            WorkspaceFailure(FailureKind.PENDING, "工作区有待恢复的操作：${error.field0}", error)
        is DianNative.NativeFailure.WorkspaceMismatch ->
            WorkspaceFailure(
                FailureKind.STORAGE,
                "该目录已不再是上次打开的工作区，请重新选择",
                error,
                WorkspaceFailureReason.WORKSPACE_MISMATCH,
            )
        is DianNative.NativeFailure.ManifestChanged ->
            WorkspaceFailure(
                FailureKind.STORAGE,
                "工作区清单在校验期间发生变化，请重新打开",
                error,
                WorkspaceFailureReason.MANIFEST_CHANGED,
            )
        is DianNative.NativeFailure.MissingWorkspace ->
            WorkspaceFailure(
                FailureKind.STORAGE,
                "工作区清单缺失或恢复未完成，请手动选择工作区",
                error,
                WorkspaceFailureReason.MISSING_WORKSPACE,
            )
        is DianNative.NativeFailure.StaleSession ->
            WorkspaceFailure(FailureKind.STALE_SESSION, "界面已变化，请刷新后重试", error)
        is DianNative.NativeFailure.Poisoned ->
            WorkspaceFailure(FailureKind.CLOSED, "工作区处理器异常，请重新打开", error)
    }

private fun inputFailure(error: DianNative.NativeFailure.Input): WorkspaceFailure =
    if (error.field0 == "invalid expected workspace identity") {
        WorkspaceFailure(
            FailureKind.INPUT,
            "工作区身份格式无效",
            error,
            WorkspaceFailureReason.INVALID_WORKSPACE_ID,
        )
    } else {
        WorkspaceFailure(FailureKind.INPUT, error.field0, error)
    }
