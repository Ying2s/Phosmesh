package com.dian.devicecheck

import android.graphics.PointF
import java.io.File

internal class BoxRecycleChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val log: ProbeLog,
) {
    private val canvas = facts.canvas("DeviceMindmap")
    private val targets =
        facts.nodes(canvas).filter { !it.isNull("parent") || it.getBoolean("pinned") }

    fun run() {
        val before = facts.graphSource()
        val notes = targets.associate {
            val path = facts.note(it.getString("module"))
            path to path.readBytes()
        }
        val archives = archiveCount()
        log.check("box drag after zoom selects rendered centers and two fingers cancel the draft") {
            ui.scrollTo("删除")
            ui.click("删除")
            ui.click("框选")
            val anchor = center("RootShared")
            gestures.zoom(anchor, BOX_PINCH_RADIUS, BOX_ZOOM, PointF(anchor.x, anchor.y + BOX_DRAG))
            awaitSelection(0, "pinch cancels the box")
            check(ui.find("删除范围") == null && facts.graphSource() == before)
            ui.returnToViewportOrigin()
            val root = center("RootShared")
            val branch = center("Branch")
            dragBox(root, branch)
            awaitSelection(2, "mindmap box drag")
            gestures.capture(facts, "part3-mindmap-box")
            gestures.tap(center("Branch"))
            awaitSelection(1, "remove branch with physical tap")
            ui.click("Branch")
            awaitSelection(2, "add branch back with accessibility action")
            check(facts.quiet() && archiveCount() == archives)
        }
        log.check("batch preview can be cancelled and one confirmation gives one undo and redo") {
            preview()
            check(facts.graphSource() == before && facts.quiet())
            ui.back()
            awaitSelection(2, "cancel preview preserves the selection")
            check(archiveCount() == archives && facts.graphSource() == before)
            preview()
            ui.click("确认移入回收站")
            ui.awaitText("已移入回收站")
            val removed = targets.map { it.getString("id") }
            facts.awaitGraph("both box targets removed") { graph ->
                removed.none { graph.getJSONObject("occurrences").has(it) }
            }
            val after = facts.graphSource()
            check(archiveCount() == archives + 1)
            ui.dismissOptionalNotice()
            ui.awaitCanvas("DeviceMindmap")
            awaitSelection(0, "batch removal clears the box")
            check(ui.find("我的画布") == null && ui.toolSelected("删除"))
            history("撤销", before)
            history("重做", after)
            history("撤销", before)
            check(notes.all { (file, bytes) -> file.readBytes().contentEquals(bytes) })
            ui.click("RootShared")
            ui.awaitText("编辑")
            ui.click("收起")
        }
        log.check(
            "timeline box selection follows rendered rows and back clears selection",
            ::timeline,
        )
    }

    private fun timeline() {
        val before = facts.graphSource()
        ui.returnToCanvasList()
        ui.click("DeviceTimeline")
        ui.scrollTo("删除")
        ui.click("删除")
        ui.click("框选")
        ui.zoomTo(TIMELINE_BOX_ZOOM_PERCENT)
        ui.returnToViewportOrigin()
        dragBox(center("EventA"), center("EventB"))
        awaitSelection(2, "timeline box drag")
        ui.back()
        awaitSelection(0, "back clears the box")
        ui.back()
        ui.awaitText("框选")
        ui.back()
        awaitCondition("delete tool inactive after back") { !ui.toolSelected("删除") }
        check(facts.graphSource() == before && facts.quiet())
        ui.returnToCanvasList()
        ui.click("DeviceMindmap")
    }

    private fun dragBox(firstCenter: PointF, secondCenter: PointF) {
        val first =
            PointF(
                maxOf(firstCenter.x, secondCenter.x) + BOX_INSET,
                maxOf(firstCenter.y, secondCenter.y) + BOX_INSET,
            )
        val last =
            PointF(
                minOf(firstCenter.x, secondCenter.x) - BOX_INSET,
                minOf(firstCenter.y, secondCenter.y) - BOX_INSET,
            )
        gestures.move(first, last)
    }

    private fun preview() {
        ui.click("删除所选")
        ui.awaitText("确认移除影响")
        ui.awaitText("范围：所选点及其自有子画布；未选普通孩子保留")
        ui.awaitText("已选 2 个点 · 2 个受影响模块")
    }

    private fun awaitSelection(count: Int, action: String) {
        awaitCondition("$action · expect $count selected") {
            ui.find("框选")?.stateDescription?.toString() == "已选 $count 个点"
        }
    }

    private fun history(action: String, graph: String) {
        ui.scrollTo(action)
        ui.click(action)
        awaitCondition("batch history $action") { facts.quiet() && facts.graphSource() == graph }
        ui.awaitText("画布操作区")
    }

    private fun center(label: String): PointF =
        ui.canvasNodeBounds(label).let { PointF(it.exactCenterX(), it.exactCenterY()) }

    private fun archiveCount(): Int =
        File(facts.root, ".dian/trash").listFiles()?.count { it.extension == "json" } ?: 0

    private companion object {
        const val TIMELINE_BOX_ZOOM_PERCENT = 64
        const val BOX_DRAG = 80f
        const val BOX_INSET = 44f
        const val BOX_PINCH_RADIUS = 48f
        const val BOX_ZOOM = 0.65f
    }
}
