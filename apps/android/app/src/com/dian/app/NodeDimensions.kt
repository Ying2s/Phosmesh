package com.dian.app

import com.dian.model.NodeGeometry
import com.dian.model.NodeInfo
import com.dian.model.displayGeometry

internal val NodeInfo.dimensions: NodeGeometry
    get() = displayGeometry
