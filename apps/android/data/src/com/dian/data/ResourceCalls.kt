package com.dian.data

import android.os.Bundle
import android.system.ErrnoException
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONException

private val resourceLocks = ConcurrentHashMap<String, Any>()

internal fun resourceLock(file: File): Any =
    resourceLocks.computeIfAbsent(file.canonicalPath) { Any() }

internal fun resourceCall(
    directory: ProviderDirectory,
    method: String,
    argument: String?,
    extras: Bundle?,
): Bundle =
    try {
        val root = directory.file(requireNotNull(extras?.getString("root")) { "缺少工作区根身份" })
        require(root.isDirectory) { "工作区根目录不存在" }
        synchronized(resourceLock(directory.base)) {
            val backend = FileResources(root)
            when (method) {
                "dian.capabilities" -> {
                    backend.verifyCapabilities()
                    Bundle().apply {
                        putInt("schema", 1)
                        putBoolean("namespace_sync", true)
                    }
                }
                "dian.resource" ->
                    Bundle().apply {
                        putString(
                            "response",
                            backend.execute(requireNotNull(argument) { "缺少资源请求" }),
                        )
                    }
                else -> throw UnsupportedOperationException("未知资源方法")
            }
        }
    } catch (error: IOException) {
        failedResource(error)
    } catch (error: DirectoryIteratorException) {
        failedResource(error)
    } catch (error: ErrnoException) {
        failedResource(error)
    } catch (error: JSONException) {
        failedResource(error)
    } catch (error: IllegalArgumentException) {
        failedResource(error)
    } catch (error: IllegalStateException) {
        failedResource(error)
    } catch (error: UnsupportedOperationException) {
        failedResource(error)
    } catch (error: SecurityException) {
        failedResource(error)
    }

private fun failedResource(error: Exception): Bundle =
    Bundle().apply { putString("error", error.message ?: error.toString()) }
