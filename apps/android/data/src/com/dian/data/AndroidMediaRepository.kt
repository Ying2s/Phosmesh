package com.dian.data

import android.content.Context
import com.dian.model.FailureKind
import com.dian.model.MediaUploadRequest
import com.dian.model.PublishedMediaResult
import com.dian.model.PublishedVideoResult
import com.dian.model.VideoDescriptor
import com.dian.model.VideoLinkPayload
import com.dian.model.WorkspaceFailure
import com.dian.model.WorkspaceMediaRepository
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class AndroidMediaRepository(
    private val context: Context,
    private val session: WorkspaceResourcesState,
    private val draftRepo: AndroidDraftRepository,
) : WorkspaceMediaRepository {
    override suspend fun publishMedia(
        operation: String,
        request: MediaUploadRequest,
    ): PublishedMediaResult = mediaIo { bridge -> bridge.publishMedia(operation, request) }

    override suspend fun publishVideoLink(
        operation: String,
        editToken: String,
        payload: VideoLinkPayload,
    ): PublishedVideoResult = mediaIo { bridge ->
        bridge.publishVideoLink(operation, editToken, payload)
    }

    override suspend fun rebindVideoLink(
        operation: String,
        assetPath: String,
        payload: VideoLinkPayload,
    ): VideoDescriptor = mediaIo { bridge -> bridge.rebindVideoLink(operation, assetPath, payload) }

    override suspend fun readVideoDescriptor(assetPath: String): VideoDescriptor =
        mediaIo { bridge ->
            bridge.readMediaDescriptor(assetPath)
        }

    override suspend fun collectWorkspaceDrafts(): Pair<List<String>, Boolean> =
        draftRepo.collectWorkspaceDrafts()

    fun resolveManagedAssetFile(assetPath: String): File? =
        session.tree
            ?.takeIf { assetPath.startsWith("assets/") }
            ?.let { tree ->
                try {
                    SafResourceStore(context, tree).requireGrant()
                    val root = ownedBackupFile(context, tree)
                    FileResources(root).resolve(assetPath).takeIf { it.isFile }
                } catch (_: WorkspaceFailure) {
                    null
                } catch (_: IOException) {
                    null
                } catch (_: IllegalArgumentException) {
                    null
                } catch (_: IllegalStateException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }

    private suspend fun <T> mediaIo(block: (NativeBridge) -> T): T =
        withContext(Dispatchers.IO) {
            session.mutex.withLock {
                checkedStorage {
                    checkedProtocol {
                        if (session.closed) throw WorkspaceFailure(FailureKind.CLOSED, "工作区已经关闭")
                        val bridge =
                            session.bridge ?: throw WorkspaceFailure(FailureKind.CLOSED, "请先选择工作区")
                        block(bridge)
                    }
                }
            }
        }
}
