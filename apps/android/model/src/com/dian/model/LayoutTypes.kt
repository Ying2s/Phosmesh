package com.dian.model

data class LayoutPoint(val x: Double, val y: Double)

data class LayoutNode(val id: String, val point: LayoutPoint, val pinned: Boolean)

data class LayoutEdge(val from: String, val to: String)

enum class LayoutStatus {
    RUNNING,
    SETTLED,
    BUDGET_EXHAUSTED,
}
