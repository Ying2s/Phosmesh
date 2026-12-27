package com.dian.data

import android.content.Context
import android.content.Intent
import android.provider.DocumentsContract
import androidx.core.net.toUri
import com.dian.model.BackupPreflight
import com.dian.model.BackupResult
import com.dian.model.ConstrainedWorkspaceRepository
import com.dian.model.FailureKind
import com.dian.model.WorkspaceBackupReceipt
import com.dian.model.WorkspaceBackupRepository
import com.dian.model.WorkspaceCommand
import com.dian.model.WorkspaceDraftRepository
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceFailureReason
import com.dian.model.WorkspaceGrantRepository
import com.dian.model.WorkspaceMediaRepository
import com.dian.model.WorkspaceObservationRepository
import com.dian.model.WorkspaceReply
import com.dian.model.WorkspaceRepository
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidWorkspaceRepository
private constructor(
    private val context: Context,
    private val session: WorkspaceResourcesState,
    private val draftRepo: AndroidDraftRepository,
    private val mediaRepo: AndroidMediaRepository,
) :
    WorkspaceRepository,
    ConstrainedWorkspaceRepository,
    WorkspaceBackupRepository,
    WorkspaceMediaRepository by mediaRepo,
    WorkspaceObservationRepository,
    WorkspaceGrantRepository,
    WorkspaceDraftRepository by draftRepo {
    constructor(context: Context) : this(context, WorkspaceResourcesState())

    private constructor(
        context: Context,
        session: WorkspaceResourcesState,
        draftRepo: AndroidDraftRepository = AndroidDraftRepository(context, session),
    ) : this(context, session, draftRepo, AndroidMediaRepository(context, session, draftRepo))

    override val changes
        get() = workspaceChanges(context, session.tree)

    override suspend fun attach(treeUri: String, create: Boolean) =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedStorage {
                    if (session.closed) throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                    val store = SafResourceStore(context, treeUri.toUri())
                    store.verifyCapabilities()
                    val candidate = NativeBridge(store, create)
                    if (session.closed) {
                        candidate.close()
                        throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                    }
                    val identity = candidate.workspaceIdentity()
                    session.bridge?.close()
                    session.workspace = identity
                    session.bridge = candidate
                    session.tree = treeUri.toUri()
                }
            }
        }

    override suspend fun attachExpected(treeUri: String, expectedWorkspace: String) =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedStorage {
                    if (session.closed) throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                    val store = SafResourceStore(context, treeUri.toUri())
                    store.verifyProviderAndGrant()
                    val candidate =
                        NativeBridge(store, create = false, expectedWorkspace = expectedWorkspace)
                    if (session.closed) {
                        candidate.close()
                        throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                    }
                    val identity = candidate.workspaceIdentity()
                    if (identity != expectedWorkspace) {
                        candidate.close()
                        throw WorkspaceFailure(
                            FailureKind.STORAGE,
                            "该目录已不再是上次打开的工作区，请重新选择",
                            reason = WorkspaceFailureReason.WORKSPACE_MISMATCH,
                        )
                    }
                    session.bridge?.close()
                    session.workspace = identity
                    session.bridge = candidate
                    session.tree = treeUri.toUri()
                }
            }
        }

    override suspend fun execute(
        operation: String,
        view: String?,
        command: WorkspaceCommand,
    ): WorkspaceReply =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedProtocol {
                    (session.bridge ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先选择工作区"))
                        .execute(
                            operation,
                            view,
                            command,
                        )
                }
            }
        }

    override suspend fun reauthorize(treeUri: String) =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedStorage {
                    if (session.closed || session.bridge == null)
                        throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                    val original =
                        session.tree ?: throw WorkspaceFailure(FailureKind.CLOSED, "没有原工作区目录")
                    val chosen = treeUri.toUri()
                    if (
                        !DocumentsContract.isTreeUri(chosen) ||
                            chosen.authority != original.authority ||
                            DocumentsContract.getTreeDocumentId(chosen) !=
                                DocumentsContract.getTreeDocumentId(original)
                    ) {
                        throw WorkspaceFailure(FailureKind.INPUT, "请选择原工作区目录；未保存修改已保留")
                    }
                    context.contentResolver.takePersistableUriPermission(
                        chosen,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION or
                            Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
                    )
                    val expected =
                        session.workspace ?: throw WorkspaceFailure(FailureKind.CLOSED, "没有原工作区身份")
                    val store = SafResourceStore(context, chosen)
                    store.verifyProviderAndGrant()
                    verifyExpectedWorkspace(store, expected)
                }
            }
        }

    override suspend fun inspectBackup(): BackupPreflight = backupIo {
        val source = session.tree ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
        val identity =
            (session.bridge ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已关闭"))
                .workspaceIdentity()
        BackupResources(context, source, null, null, null).use {
            executeBackupInspect(it, identity)
        }
    }

    override suspend fun exportBackup(destination: String): WorkspaceBackupReceipt = backupIo {
        val source = session.tree ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先打开工作区")
        val identity =
            (session.bridge ?: throw WorkspaceFailure(FailureKind.CLOSED, "工作区已关闭"))
                .workspaceIdentity()
        BackupResources(context, source, destination.toUri(), null, null).use {
            executeBackup(it, identity)
        }
    }

    override suspend fun restoreBackup(
        archive: String,
        parent: String,
        folder: String,
    ): BackupResult = backupIo {
        val parentUri = parent.toUri()
        val receipt =
            BackupResources(context, null, archive.toUri(), parentUri, folder).use {
                executeBackup(it, null)
            }
        val path = File(ownedBackupFile(context, parentUri), folder)
        val restored =
            DocumentsContract.buildTreeDocumentUri(
                DianDocumentsProvider.AUTHORITY,
                ProviderDirectory(context).id(path),
            )
        BackupResult(receipt, restored.toString())
    }

    fun resolveManagedAssetFile(assetPath: String): File? =
        mediaRepo.resolveManagedAssetFile(assetPath)

    private suspend fun <T> backupIo(block: () -> T): T =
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

    override fun close() {
        session.closed = true
        session.bridge?.close()
        session.bridge = null
    }
}
