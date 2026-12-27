package com.dian.app

import com.dian.model.CanvasInfo
import com.dian.model.NodeInfo

sealed interface DialogRequest {
    data class Tag(val value: com.dian.model.TagInfo?) : DialogRequest

    data class Canvas(val owner: String?) : DialogRequest

    data class Module(val parent: String?, val reference: Boolean = false) : DialogRequest

    data class Relations(val token: String, val occurrence: String) : DialogRequest

    data class Target(val from: String, val reparent: Boolean = false) : DialogRequest

    data class Event(val node: NodeInfo) : DialogRequest

    data class Rename(val canvas: CanvasInfo) : DialogRequest

    data object MultitrackUpgrade : DialogRequest

    data object MultitrackSettings : DialogRequest

    data object RulerFeedbackSettings : DialogRequest

    data class TodayEntry(val plan: com.dian.model.TodayEntryPlan) : DialogRequest

    data class Error(val message: String) : DialogRequest
}
