package com.dian.devicecheck

private const val SCHEMA_GEOMETRY = 2
private const val SCHEMA_MULTITRACK = 3
private const val REMAINING_BEFORE_UPGRADE = 2
private const val EXPECTED_TRACKS_AFTER_CREATE = 2
private const val EXPECTED_RESTORED_MAIN_EVENTS = 4

internal class TimelineMultitrackChecks(
    private val ui: UiDriver,
    private val facts: FixtureFacts,
    private val gestures: Gestures,
    private val canvas: String,
    private val eventAId: String,
    private val eventBId: String,
    private val reveal: (String, Boolean) -> Unit,
) {
    fun run() {
        archiveInsertedInSchema1()
        upgradeSchema1To2To3()
        exerciseDirectionAndNewTrack()
        ui.canvasMenu("时间线详情页")
        ui.click("设为默认打开详情页")
        ui.awaitText("已设为默认打开详情页")
        ui.click("返回画布视图")
        exerciseFreeChildPromotionAndUndo()
        ui.awaitText("画布操作区")
        check(ui.find("返回画布视图") == null)
        ui.returnToCanvasList()
        ui.click("DeviceTimeline")
        ui.click("已设为默认打开详情页")
        ui.awaitText("设为默认打开详情页")
        ui.click("返回画布视图")
        restoreSchema1ArchiveIntoSchema3()
        TimelinePart5Checks(ui, facts, gestures, canvas, eventAId, eventBId, reveal).run()
    }

    private fun archiveInsertedInSchema1() {
        reveal("Inserted", false)
        ui.click("Inserted")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("移除此处及分支…")
        ui.click("移除此处及分支…")
        ui.awaitText("确认移除影响")
        ui.click("确认移入回收站")
        ui.awaitText("已移入回收站")
        ui.dismissOptionalNotice()
        facts.awaitGraph("inserted archived in schema 1") {
            it.getInt("schema") == 1 && facts.nodes(canvas).size == REMAINING_BEFORE_UPGRADE
        }
    }

    private fun upgradeSchema1To2To3() {
        reveal("EventA", true)
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.awaitText(DETAIL_BACK)
        ui.scrollTo("启用形状与尺寸")
        ui.click("启用形状与尺寸")
        ui.awaitText("升级节点几何")
        ui.click("确认升级")
        facts.awaitGraph("upgraded to schema 2") { it.getInt("schema") == SCHEMA_GEOMETRY }
        ui.click("返回画布")
        ui.awaitText("EventA")
        ui.canvasMenu("升级多轨时间线")
        ui.awaitText("升级多轨时间线")
        ui.click("确认升级")
        facts.awaitGraph("upgraded to schema 3") {
            it.getInt("schema") == SCHEMA_MULTITRACK &&
                it.getJSONObject("tracks").length() == 1 &&
                it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") ==
                    "vertical"
        }
    }

    private fun exerciseDirectionAndNewTrack() {
        ui.canvasMenu("轨道与方向")
        ui.click("横向时间线")
        facts.awaitGraph("timeline horizontal") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") ==
                "horizontal"
        }
        ui.click("竖向时间线")
        facts.awaitGraph("timeline vertical") {
            it.getJSONObject("canvases").getJSONObject(canvas).getString("direction") == "vertical"
        }
        ui.scrollTo("新建轨道与首事件")
        ui.click("新建轨道与首事件")
        ui.fill(0, "轨道二")
        ui.fill(2, "TrackTwoFirst")
        ui.scrollTo("待办未完成")
        ui.click("待办未完成")
        ui.click("创建轨道")
        facts.awaitGraph("second track and first event created") {
            it.getJSONObject("tracks").length() == EXPECTED_TRACKS_AFTER_CREATE &&
                facts.nodes(canvas).any { node ->
                    node.optString("schedule") == "todo_incomplete"
                }
        }
        ui.click("完成")
    }

    private fun exerciseFreeChildPromotionAndUndo() {
        reveal("EventA", true)
        ui.click("EventA")
        ui.scrollTo("编辑")
        ui.click("编辑")
        ui.scrollTo("添加自由子事件")
        ui.click("添加自由子事件")
        ui.click("设为无日期")
        ui.fill(0, "FreeUndated")
        ui.scrollTo("约定未完成")
        ui.click("约定未完成")
        ui.click("保存并添加")
        facts.awaitGraph("undated free child added") {
            facts.nodes(canvas).any { node ->
                node.optString("parent") == eventAId &&
                    node.isNull("date") &&
                    node.optString("schedule") == "appointment_incomplete"
            }
        }
        ui.dismissOptionalNotice()
        ui.scrollTo("删除")
        ui.click("删除")
        awaitCondition("delete tool selected") { ui.toolSelected("删除") }
        reveal("EventA", true)
        ui.click("EventA")
        ui.awaitText("删除范围")
        ui.click("只删这个点")
        awaitCondition("promotion notice shown") {
            ui.texts().any { it.contains("已提升 1 个子事件") }
        }
        ui.dismissOptionalNotice()
        val freeId =
            facts
                .nodes(canvas)
                .single {
                    it.isNull("parent") &&
                        it.getString("id") != eventBId &&
                        it.optString("schedule") == "appointment_incomplete"
                }
                .getString("id")
        check(!facts.graph().getJSONObject("occurrences").getJSONObject(freeId).isNull("date"))
        ui.scrollTo("撤销")
        ui.click("撤销")
        facts.awaitGraph("undo demotes promoted free child") {
            val restoredFree = it.getJSONObject("occurrences").getJSONObject(freeId)
            restoredFree.optString("parent") == eventAId && restoredFree.isNull("date")
        }
        if (ui.toolSelected("删除")) {
            ui.scrollTo("删除")
            ui.click("删除")
        }
    }

    private fun restoreSchema1ArchiveIntoSchema3() {
        ui.canvasMenu("回收站")
        ui.scrollTo("选择恢复位置")
        ui.click("选择恢复位置")
        ui.awaitText("默认节点外观")
        ui.awaitText("目标时间线轨道")
        ui.click("查看恢复影响")
        ui.awaitText("确认恢复影响")
        ui.click("确认恢复")
        ui.awaitText("已从回收站恢复")
        ui.dismissOptionalNotice()
        facts.awaitGraph("legacy schema1 archive restored into schema3") {
            facts.nodes(canvas).count { node ->
                node.isNull("parent") &&
                    !node.isNull("track") &&
                    node.optString("shape") == "circle"
            } >= EXPECTED_RESTORED_MAIN_EVENTS
        }
    }
}
