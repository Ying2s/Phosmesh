package com.dian.devicecheck

import android.app.UiAutomation
import android.graphics.Bitmap
import android.graphics.Rect
import java.io.File
import java.io.FileOutputStream
import org.json.JSONArray
import org.json.JSONObject

internal fun failureDiagnostics(
    automation: UiAutomation,
    files: File,
    folder: String?,
    report: JSONObject,
) {
    val driver = UiDriver(automation)
    report.put("visible", JSONArray(driver.texts()))
    val scrolling =
        driver
            .nodes()
            .filter { it.isScrollable }
            .map { node ->
                JSONObject()
                    .put("class", node.className)
                    .put("editable", node.isEditable)
                    .put("bounds", Rect().also(node::getBoundsInScreen).toShortString())
                    .put("actions", JSONArray(node.actionList.map { it.id }))
            }
    report.put("scrolling", JSONArray(scrolling))
    val selection =
        driver
            .nodes()
            .filter { it.isCheckable || it.isSelected }
            .map { node ->
                JSONObject()
                    .put("text", node.text)
                    .put("description", node.contentDescription)
                    .put("selected", node.isSelected)
                    .put("checked", node.checkedForProbe())
                    .put("enabled", node.isEnabled)
            }
    report.put("selection", JSONArray(selection))
    if (folder != null && folder.matches(Regex("Acceptance-[a-zA-Z0-9-]+"))) {
        val root =
            listOf("workspace", "restored-workspaces")
                .map { File(files, "$it/$folder") }
                .single { File(it, "fixture-mode.txt").isFile }
        val bitmap = checkNotNull(automation.takeScreenshot())
        try {
            FileOutputStream(File(root, "failure.png")).use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 0, it))
            }
        } finally {
            bitmap.recycle()
        }
    }
}
