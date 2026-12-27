package com.dian.model

const val LINE_GRAPH_SCHEMA = 4
const val ANCHOR_GRAPH_SCHEMA = 5
internal const val CURVE_POINT_LIMIT = 16

enum class LineMode(val label: String) {
    CONNECT("连接模块"),
    CURVE("编辑曲线"),
    FREE("自由线"),
}

enum class LineEnd {
    START,
    END,
}

data class FreeLineInfo(val id: String, val start: LayoutPoint, val end: LayoutPoint) {
    internal fun hit(): CanvasHit = CanvasHit(HitKind.FREE, id, id, id)
}

sealed interface CanvasLineEdit {
    data class SetAnchors(val canvas: String, val edge: String, val anchors: EdgeAnchors) :
        CanvasLineEdit

    data class SetCurve(
        val canvas: String,
        val edge: String,
        val points: List<AssociationCurvePoint>,
    ) : CanvasLineEdit

    data class AddFree(val canvas: String, val line: FreeLineInfo) : CanvasLineEdit

    data class MoveFree(
        val canvas: String,
        val id: String,
        val end: LineEnd,
        val point: LayoutPoint,
    ) : CanvasLineEdit

    data class RemoveFree(val canvas: String, val id: String) : CanvasLineEdit
}

sealed interface LineHandle {
    data class Curve(val edge: String, val index: Int) : LineHandle

    data class Free(val line: String, val end: LineEnd) : LineHandle
}

data class LineTap(
    val token: String,
    val point: LayoutPoint,
    val positions: Map<String, LayoutPoint>,
    val tolerance: Double,
)

data class LineProposal(
    val token: String,
    val workspace: String,
    val canvas: String,
    val edit: CanvasLineEdit,
    val selection: CanvasHit?,
    val control: LineHandle.Curve? = null,
)

data class LineTools(
    val mode: LineMode = LineMode.CONNECT,
    val freeStart: LayoutPoint? = null,
    val control: LineHandle.Curve? = null,
    val choice: LineTap? = null,
    val upgrade: LineProposal? = null,
)

val WorkspaceScreen.editingCurve: Boolean
    get() = activeTool == CanvasTool.LINK && interaction.lines.mode == LineMode.CURVE
