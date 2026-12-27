package com.dian.app

import com.dian.model.LayoutPoint
import com.dian.model.ModuleInfo
import com.dian.model.NodeInfo

internal data class NodePresentation(
    val node: NodeInfo,
    val module: ModuleInfo?,
    val token: String,
    val busy: Boolean,
    val point: LayoutPoint,
    val highlights: List<String> = emptyList(),
)
