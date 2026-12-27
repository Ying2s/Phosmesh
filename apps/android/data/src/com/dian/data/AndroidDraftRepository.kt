package com.dian.data

import android.content.Context
import com.dian.model.DraftCopy
import com.dian.model.DraftPreview
import com.dian.model.Editor
import com.dian.model.FailureKind
import com.dian.model.RecoverableDraft
import com.dian.model.RecoveredDraft
import com.dian.model.WorkspaceDraftRepository
import com.dian.model.WorkspaceFailure
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AndroidDraftRepository(
    context: Context,
    private val session: WorkspaceResourcesState,
) : WorkspaceDraftRepository {
    private val store = PrivateDraftStore(context.filesDir)
    private var ownedWorkspace: String? = null
    private var owned = emptySet<String>()
    private var previewed: Pair<RecoverableDraft.Ready, Map<DraftCopy, String>>? = null

    override suspend fun draftCandidates(): List<RecoverableDraft> = draftIo {
        val candidates = store.candidates()
        val interrupted =
            candidates.filter { it.copy == DraftCopy.INTERRUPTED }.map { it.workspace }.toSet()
        candidates.filterNot {
            it.copy == DraftCopy.SAVED &&
                it.workspace !in interrupted &&
                it.workspace == session.workspace &&
                it.workspace == ownedWorkspace &&
                it.guard in owned
        }
    }

    override suspend fun previewDraft(candidate: RecoverableDraft.Ready): DraftPreview = draftIo {
        val frame = store.frame(candidate)
        val inspected = NativeBridge.inspectDraft(frame.source)
        check(inspected.getString("workspace") == candidate.workspace) { "草稿与资源工作区身份不一致" }
        val peers = store.guards(candidate.workspace)
        check(peers[candidate.copy] == candidate.guard) { "草稿版本已变化，请重新查看" }
        val fields = inspected.getJSONObject("fields")
        val preview =
            DraftPreview(
                candidate,
                inspected.getString("module"),
                inspected.getString("target"),
                fields.getString("title"),
                fields.getString("color"),
                fields.getString("body"),
                peers.size - 1,
            )
        previewed = candidate to peers
        preview
    }

    override suspend fun restoreDraft(candidate: RecoverableDraft.Ready): RecoveredDraft = draftIo {
        val viewed = previewed
        check(viewed?.first == candidate) { "请先查看这一份恢复草稿" }
        val frame = store.frame(candidate)
        check(
            session.workspace == candidate.workspace && session.tree.toString() == frame.treeUri
        ) {
            "当前目录不是草稿原工作区"
        }
        val native = bridge()
        val prepared = native.prepareDraft(identity(), frame.source)
        check(prepared.workspace == candidate.workspace) { "恢复草稿工作区身份不一致" }
        store.choose(candidate, checkNotNull(viewed).second)
        val accepted = native.acceptDraft(identity(), prepared.token)
        check(accepted == prepared.recovered) { "草稿激活结果与预览不一致" }
        ownedWorkspace = candidate.workspace
        owned = setOf(candidate.guard)
        previewed = null
        accepted
    }

    override suspend fun persistDraft(operation: String, draft: Editor) = draftIo {
        val native = bridge()
        val workspace = checkNotNull(session.workspace) { "没有草稿工作区身份" }
        val uri = checkNotNull(session.tree) { "没有草稿原目录" }
        val encoded = native.checkpointDraft(operation, draft)
        check(encoded.workspace == workspace) { "草稿工作区身份不一致" }
        val guards = store.guards(workspace)
        check(DraftCopy.INTERRUPTED !in guards) { "有中断草稿待处理，请先查看恢复副本" }
        val expected = guards[DraftCopy.SAVED]
        check(expected == null || (ownedWorkspace == workspace && expected in owned)) {
            "存在未查看的草稿，已保留"
        }
        val bytes = DraftFrame(uri.toString(), encoded.source).bytes()
        val guard = DraftFrame.guard(bytes)
        ownedWorkspace = workspace
        owned = setOfNotNull(expected, guard)
        store.write(workspace, bytes, expected)
        owned = setOf(guard)
    }

    override suspend fun clearDraft() = draftIo {
        val workspace = ownedWorkspace
        if (workspace != null) store.clearOwned(workspace, owned)
        ownedWorkspace = null
        owned = emptySet()
    }

    override suspend fun discardDraft(candidate: RecoverableDraft) = draftIo {
        store.discard(candidate)
        if (ownedWorkspace == candidate.workspace) owned = owned - candidate.guard
        previewed = null
    }

    internal suspend fun collectWorkspaceDrafts(): Pair<List<String>, Boolean> = draftIo {
        val workspace = session.workspace ?: return@draftIo emptyList<String>() to false
        try {
            val candidates = store.candidates().filter { it.workspace == workspace }
            if (candidates.any { it !is RecoverableDraft.Ready }) {
                return@draftIo emptyList<String>() to true
            }
            val sources =
                candidates.filterIsInstance<RecoverableDraft.Ready>().map { candidate ->
                    store.frame(candidate).source
                }
            sources to false
        } catch (_: IOException) {
            emptyList<String>() to true
        } catch (_: IllegalArgumentException) {
            emptyList<String>() to true
        } catch (_: IllegalStateException) {
            emptyList<String>() to true
        }
    }

    private fun bridge(): NativeBridge =
        session.bridge ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开草稿原工作区")

    private suspend fun <T> draftIo(block: () -> T): T =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedStorage {
                    checkedProtocol {
                        if (session.closed) throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                        block()
                    }
                }
            }
        }

    private fun identity(): String = UUID.randomUUID().toString()
}
