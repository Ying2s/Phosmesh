package com.dian.app

import android.graphics.Bitmap
import com.dian.model.VideoDescriptor
import com.dian.model.readVideoDescriptor
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

private const val MAX_VIDEO_DESCRIPTOR_CACHE = 32
private const val MAX_CONCURRENT_COVER_LOADS = 2
private const val CACHE_LOAD_FACTOR = 0.75f

internal data class VideoCoverState(
    val ready: Boolean,
    val descriptor: VideoDescriptor?,
    val poster: Bitmap?,
    val error: String?,
)

private class CachedVideoDescriptor(val stamp: String?, val descriptor: VideoDescriptor)

internal class MediaVideoCache {
    private val mutex = Mutex()
    private val coverSemaphore = Semaphore(MAX_CONCURRENT_COVER_LOADS)
    private var workspaceKey: String? = null
    private val entries =
        LinkedHashMap<String, CachedVideoDescriptor>(
            MAX_VIDEO_DESCRIPTOR_CACHE,
            CACHE_LOAD_FACTOR,
            true,
        )
    private val mutableVersion = MutableStateFlow(0L)
    val version: StateFlow<Long> = mutableVersion.asStateFlow()

    suspend fun syncWorkspace(key: String?) {
        mutex.withLock {
            if (workspaceKey != key) {
                workspaceKey = key
                entries.clear()
                mutableVersion.value += 1L
            }
        }
    }

    suspend fun invalidate(assetPath: String) {
        mutex.withLock {
            if (entries.remove(assetPath) != null) {
                mutableVersion.value += 1L
            }
        }
    }

    suspend fun invalidateAll() {
        mutex.withLock {
            entries.clear()
            mutableVersion.value += 1L
        }
    }

    suspend fun loadDescriptor(
        workspaceKey: String?,
        assetPath: String,
        descriptorFile: File?,
        loader: suspend (String) -> Result<VideoDescriptor>,
    ): Result<VideoDescriptor> {
        syncWorkspace(workspaceKey)
        val stamp = fileStamp(descriptorFile)
        val cached = lookupCached(workspaceKey, assetPath, stamp)
        return if (cached != null) {
            Result.success(cached)
        } else {
            coverSemaphore.withPermit {
                fetchAndStoreDescriptor(workspaceKey, assetPath, stamp, loader)
            }
        }
    }

    suspend fun loadCover(
        workspaceKey: String?,
        assetPath: String,
        maxEdgePx: Int,
        host: AppMediaHost,
    ): VideoCoverState {
        syncWorkspace(workspaceKey)
        val descriptorFile = host.resolveAssetFile(assetPath)
        val stamp = fileStamp(descriptorFile)
        return coverSemaphore.withPermit {
            val cached = lookupCached(workspaceKey, assetPath, stamp)
            val descriptorResult =
                if (cached != null) Result.success(cached)
                else
                    fetchAndStoreDescriptor(workspaceKey, assetPath, stamp) { path ->
                        host.controller.readVideoDescriptor(path)
                    }
            val descriptor = descriptorResult.getOrNull()
            if (descriptor == null) {
                VideoCoverState(
                    ready = true,
                    descriptor = null,
                    poster = null,
                    error = descriptorResult.exceptionOrNull()?.message ?: "无法读取外部视频描述",
                )
            } else {
                val posterFile = descriptor.poster?.let(host::resolveAssetFile)
                val poster = posterFile?.let { file ->
                    withContext(Dispatchers.IO) { MediaBitmapCache.load(file, maxEdgePx) }
                }
                VideoCoverState(
                    ready = true,
                    descriptor = descriptor,
                    poster = poster,
                    error = null,
                )
            }
        }
    }

    private suspend fun lookupCached(
        expectedWorkspace: String?,
        assetPath: String,
        stamp: String?,
    ): VideoDescriptor? = mutex.withLock {
        if (workspaceKey != expectedWorkspace) null
        else entries[assetPath]?.takeIf { it.stamp == stamp }?.descriptor
    }

    private suspend fun fetchAndStoreDescriptor(
        expectedWorkspace: String?,
        assetPath: String,
        stamp: String?,
        loader: suspend (String) -> Result<VideoDescriptor>,
    ): Result<VideoDescriptor> {
        val loaded = loader(assetPath)
        loaded.getOrNull()?.let { descriptor ->
            mutex.withLock {
                if (workspaceKey == expectedWorkspace) {
                    entries[assetPath] = CachedVideoDescriptor(stamp, descriptor)
                    while (entries.size > MAX_VIDEO_DESCRIPTOR_CACHE) {
                        val eldest = entries.entries.iterator().next().key
                        entries.remove(eldest)
                    }
                }
            }
        }
        return loaded
    }

    private fun fileStamp(file: File?): String? =
        file?.takeIf { it.isFile }?.let { "${it.length()}|${it.lastModified()}" }
}

internal fun AppMediaHost.currentWorkspaceKey(): String? {
    val state = controller.state.value
    return state.scene?.workspace ?: state.treeUri
}

internal fun AppMediaHost.resolvePreferredAssetPath(
    primary: String,
    fallback: String? = null,
): String =
    if (resolveAssetFile(primary) != null) primary
    else fallback?.takeIf { resolveAssetFile(it) != null } ?: primary
