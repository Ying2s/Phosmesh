package com.dian.data

import android.net.Uri
import kotlinx.coroutines.sync.Mutex

internal class WorkspaceResourcesState {
    val mutex = Mutex()
    @Volatile var bridge: NativeBridge? = null
    @Volatile var closed = false
    @Volatile var tree: Uri? = null
    @Volatile var workspace: String? = null
}
