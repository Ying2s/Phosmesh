package com.dian.devicecheck

import android.graphics.PointF
import android.graphics.Rect
import org.json.JSONObject

internal class CanvasLineChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    fun run() {
        openMindmap()
        curve()
        freeLine()
        openMindmap()
        check(facts.graph().getJSONObject("relationship_curves").length() == 1)
        check(facts.graph().getJSONObject("free_lines").length() == 1)
        log.check(
            "reconnect a curved start, reverse, straighten and undo each change",
            ::curveActions,
        )
        log.check("dragging a curved endpoint respects cancellation and one undo", ::dragEndpoint)
        log.check("anchor upgrade cancellation, round trip, reset and undo", ::anchor)
        log.check("shared relation upgrade, name, hide and undo") { checkSharedRelation(ui, facts) }
        log.check("semantic upgrade consent, parallel edges and duplicate selection") {
            checkParallelRelations(ui, facts, gestures)
        }
        log.check("reference parallel links across canvases, cancel, confirm and undo") {
            checkCrossCanvasReference(ui, facts, gestures)
        }
        log.check("leaf deletion retires all shared relations and restores the original graph") {
            checkGlobalPointDeletion(ui, facts)
        }
    }

    private fun anchor() {
        selectCurve()
        val before = facts.graphSource()
        val graph = facts.graph()
        val id = graph.getJSONObject("relationship_curves").keys().asSequence().single()
        val start = ui.bounds("关联起点手柄")
        val root = ui.canvasNodeBounds("RootShared")
        val handle = PointF(start.exactCenterX(), start.exactCenterY())
        val top = PointF(root.exactCenterX(), root.top + ANCHOR_INSET)
        gestures.move(handle, top)
        ui.awaitText("升级图谱以保存锚点")
        ui.click("取消")
        check(facts.quiet() && facts.graphSource() == before)
        gestures.move(handle, top)
        ui.click("确认升级并保存")
        facts.awaitGraph("only the start anchor is fixed") {
            val anchors = it.optJSONObject("relationship_anchors")?.optJSONArray(id)
            anchors != null && anchors.getInt(0) == TOP_ANGLE && anchors.isNull(1)
        }
        val anchored = facts.graphSource()
        val updated = facts.graph()
        graph.put("schema", ANCHOR_SCHEMA)
        check(updated.getJSONObject("relationship_anchors").length() == 1)
        updated.remove("relationship_anchors")
        check(graph.toString() == updated.toString())
        ui.awaitText("关联起点手柄")
        check(kotlin.math.abs(ui.bounds("关联起点手柄").exactCenterY() - root.top) < ANCHOR_TOLERANCE)
        ui.click("更多")
        ui.click("恢复自动锚点")
        facts.awaitGraph("reset anchors keeps the curve") {
            it.getJSONObject("relationship_anchors").length() == 0
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores anchors") {
            facts.quiet() && facts.graphSource() == anchored
        }
        openMindmap()
        selectCurve()
        val reopened = ui.canvasNodeBounds("RootShared")
        check(kotlin.math.abs(ui.bounds("关联起点手柄").exactCenterY() - reopened.top) < ANCHOR_TOLERANCE)
    }

    private fun dragEndpoint() {
        selectCurve()
        ui.awaitText("关联起点手柄")
        ui.click("更多")
        ui.click("关闭拖动换接")
        awaitCondition("endpoint handles disabled") { ui.find("关联终点手柄") == null }
        ui.click("更多")
        ui.awaitText("更换终点")
        ui.click("开启拖动换接")
        val before = facts.graphSource()
        ui.awaitText("关联终点手柄")
        ui.awaitStableViewport()
        val handle = ui.bounds("关联终点手柄")
        val origin = PointF(handle.exactCenterX(), handle.exactCenterY())
        val peer = ui.canvasNodeBounds("Peer")
        val destination = PointF(peer.exactCenterX(), peer.exactCenterY())
        val area = ui.bounds("画布操作区")
        val blank =
            PointF(area.left + handle.width().toFloat(), area.bottom - handle.height().toFloat())
        check(!peer.contains(blank.x.toInt(), blank.y.toInt()))
        gestures.move(origin, blank)
        ui.awaitStableViewport()
        check(facts.quiet() && facts.graphSource() == before) {
            "Dropping on empty canvas changed the graph"
        }
        val radius = handle.width().toFloat()
        gestures.zoom(PointF(destination.x + radius, destination.y), radius, 1f, dragStart = origin)
        check(facts.quiet() && facts.graphSource() == before) {
            "Pinch cancellation changed the graph"
        }
        gestures.move(origin, destination) {
            check(facts.quiet() && facts.graphSource() == before)
        }
        val expected = JSONObject(before)
        val id = expected.getJSONObject("relationship_curves").keys().asSequence().single()
        expected.getJSONObject("relationships").getJSONObject(id).put("to", PEER_ID)
        facts.awaitGraph("only the endpoint changes after release") {
            it.toString() == expected.toString()
        }
        ui.scrollTo("撤销")
        ui.click("撤销")
        awaitCondition("one undo restores the curved association") {
            facts.quiet() && facts.graphSource() == before
        }
    }

    private fun selectCurve() {
        ui.scrollTo("连线", backwards = true)
        ui.click("连线")
        ui.awaitText("关联")
        ui.click("RootShared")
        ui.click("Branch")
        ui.awaitText("反转方向")
    }

    private fun curveActions() {
        val before = facts.graphSource()
        val expected = JSONObject(before)
        val curves = expected.getJSONObject("relationship_curves")
        val id = curves.keys().asSequence().single()
        val edge = expected.getJSONObject("relationships").getJSONObject(id)
        val branch = edge.getString("to")
        selectCurve()
        ui.click("更多")
        ui.click("更换起点")
        ui.awaitText("确认换接")
        ui.click("Peer")
        ui.click("确认换接")
        edge.put("from", PEER_ID)
        facts.awaitGraph("only the curved start changes") { it.toString() == expected.toString() }
        val reconnected = facts.graphSource()

        ui.click("反转方向")
        edge.put("from", branch).put("to", PEER_ID)
        val controls = curves.getJSONArray(id)
        check(controls.length() == 1)
        val control = controls.getJSONObject(0)
        control.put("ratio", 1.0 - control.getDouble("ratio"))
        control.put("perpendicular_offset", -control.getDouble("perpendicular_offset"))
        facts.awaitGraph("curve stays in place on reversal") {
            it.toString() == expected.toString()
        }
        val reversed = facts.graphSource()

        ui.click("更多")
        ui.click("恢复直线")
        curves.remove(id)
        facts.awaitGraph("only the selected controls disappear") {
            it.toString() == expected.toString()
        }
        listOf(reversed, reconnected, before).forEachIndexed { index, source ->
            ui.scrollTo("撤销")
            ui.click("撤销")
            awaitCondition("exact graph after curve undo ${index + 1}") {
                facts.quiet() && facts.graphSource() == source
            }
        }
    }

    private fun openMindmap() {
        if (ui.find("我的画布") == null) ui.returnToCanvasList()
        ui.revealCanvas("DeviceMindmap")
        ui.click("DeviceMindmap")
        ui.awaitText("RootShared")
    }

    private fun curve() {
        ui.scrollTo("连线")
        ui.click("连线")
        ui.awaitText("关联")
        ui.click("曲线")
        log.check("automatic parent curve is excluded from the edit targets") {
            val before = facts.graphSource()
            tapOverlappingCurves()
            ui.awaitText("升级多轨时间线")
            ui.click("取消")
            check(facts.graphSource() == before && facts.quiet())
            tapOverlappingCurves()
            ui.awaitText("升级多轨时间线")
            ui.click("确认升级")
            facts.awaitGraph("legacy timeline upgraded with existing confirmation") {
                it.getInt("schema") == TRACK_GRAPH_SCHEMA
            }
        }
        log.check("first control is saved after separate upgrade and can be undone") {
            tapOverlappingCurves()
            ui.awaitText("升级图谱以保存线条")
            ui.click("确认升级并保存")
            facts.awaitGraph("first control saved") {
                it.getInt("schema") == LINE_GRAPH_SCHEMA &&
                    it.getJSONObject("relationship_curves").length() == 1
            }
            ui.scrollTo("撤销")
            ui.click("撤销")
            facts.awaitGraph("first control undone inside new format") {
                it.getInt("schema") == LINE_GRAPH_SCHEMA &&
                    it.getJSONObject("relationship_curves").length() == 0
            }
            ui.scrollTo("重做")
            ui.click("重做")
            facts.awaitGraph("first control redone") {
                it.getJSONObject("relationship_curves").length() == 1
            }
        }
        log.check("curve handle drag changes only the ordinary association") {
            ui.scrollTo("连线", backwards = true)
            ui.click("连线")
            ui.click("曲线")
            tapOverlappingCurves()
            val before = facts.graph()
            val source = facts.graphSource()
            ui.zoomTo(NORMAL_ZOOM)
            ui.awaitStableViewport()
            dragHandleWithoutJump("曲线控制点 1", source)
            facts.awaitGraph("curve endpoint projection changed") {
                it.getJSONObject("relationship_curves").toString() !=
                    before.getJSONObject("relationship_curves").toString()
            }
            check(
                facts.graph().getJSONObject("occurrences").toString() ==
                    before.getJSONObject("occurrences").toString()
            )
        }
    }

    private fun tapOverlappingCurves() {
        ui.zoomTo(OVERLAP_ZOOM)
        ui.awaitStableViewport()
        val root = ui.canvasNodeBounds("RootShared")
        val branch = ui.canvasNodeBounds("Branch")
        gestures.tap(PointF((root.right + branch.left) / 2f, root.exactCenterY()))
        ui.awaitText("请选择操作对象")
        val texts = ui.texts()
        check(texts.none { "父子关系 ·" in it })
        ui.click(texts.single { it.endsWith("关联线 · RootShared → Branch") })
    }

    private fun freeLine() {
        ui.click("自由线")
        log.check("free line anchors use canvas coordinates and deletion is undoable") {
            val area = ui.bounds("画布操作区")
            val y = area.exactCenterY() + FREE_LINE_MARGIN
            val start = PointF(area.exactCenterX() - FREE_LINE_MARGIN, y)
            val end = PointF(area.exactCenterX() + FREE_LINE_MARGIN, y)
            val before = facts.graphSource()
            gestures.tap(start)
            check(facts.graphSource() == before)
            gestures.tap(end)
            facts.awaitGraph("free line saved") { it.getJSONObject("free_lines").length() == 1 }
            val original = facts.graph().getJSONObject("free_lines").toString()
            dragHandleWithoutJump("自由线终点手柄", facts.graphSource())
            facts.awaitGraph("free handle moved") {
                it.getJSONObject("free_lines").toString() != original
            }
            ui.click("删除自由线")
            facts.awaitGraph("free line removed") { it.getJSONObject("free_lines").length() == 0 }
            ui.scrollTo("撤销")
            ui.click("撤销")
            facts.awaitGraph("free line restored by undo") {
                it.getJSONObject("free_lines").length() == 1
            }
        }
    }

    private fun dragHandleWithoutJump(label: String, source: String) {
        val handle = ui.bounds(label)
        val position = PointF(handle.exactCenterX(), handle.exactCenterY())
        val destination = PointF(position.x, position.y + HANDLE_DRAG)
        val destinationBounds = Rect(handle).apply { offset(0, HANDLE_DRAG.toInt()) }
        val background = pixelsAt(destinationBounds)
        var held = IntArray(0)
        gestures.move(position, destination, holdBeforeUpMs = FRAME_SETTLE_MS) {
            check(facts.graphSource() == source && facts.quiet())
            held = pixelsAt(destinationBounds)
        }
        val handlePixels = held.indices.filter { held[it] != background[it] }
        check(handlePixels.isNotEmpty()) { "$label was not rendered at the destination" }
        repeat(RELEASE_FRAME_SAMPLES) { sample ->
            val frame = pixelsAt(destinationBounds)
            val retained = handlePixels.count { frame[it] == held[it] }
            check(retained > handlePixels.size / 2) {
                "$label jumped after release at frame $sample"
            }
        }
    }

    private fun pixelsAt(bounds: Rect): IntArray {
        val bitmap = gestures.screenshot()
        return try {
            IntArray(bounds.width() * bounds.height()).also {
                bitmap.getPixels(
                    it,
                    0,
                    bounds.width(),
                    bounds.left,
                    bounds.top,
                    bounds.width(),
                    bounds.height(),
                )
            }
        } finally {
            bitmap.recycle()
        }
    }

    private companion object {
        const val OVERLAP_ZOOM = 33
        const val NORMAL_ZOOM = 100
        const val ANCHOR_SCHEMA = 5
        const val TOP_ANGLE = 270
        const val ANCHOR_INSET = 5f
        const val ANCHOR_TOLERANCE = 6f
        const val PEER_ID = "00000000-0000-4000-8000-000000000003"
        const val TRACK_GRAPH_SCHEMA = 3
        const val LINE_GRAPH_SCHEMA = 4
        const val HANDLE_DRAG = 100f
        const val FREE_LINE_MARGIN = 220f
        const val FRAME_SETTLE_MS = 100L
        const val RELEASE_FRAME_SAMPLES = 8
    }
}
