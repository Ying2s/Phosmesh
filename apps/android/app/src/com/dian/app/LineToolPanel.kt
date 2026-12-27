package com.dian.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.cancelLineUpgrade
import com.dian.model.confirmLineUpgrade

@Composable
internal fun LineUpgradeDialog(screen: WorkspaceScreen, controller: WorkspaceController) {
    val scene = screen.scene ?: return
    val anchors = screen.interaction.lines.upgrade?.edit is com.dian.model.CanvasLineEdit.SetAnchors
    when (scene.graphSchema) {
        1 -> GeometryUpgrade(scene, controller, controller::cancelLineUpgrade)
        2 -> MultitrackUpgradeDialog(controller, controller::cancelLineUpgrade)
        else ->
            AlertDialog(
                onDismissRequest = controller::cancelLineUpgrade,
                title = { Text(if (anchors) "升级图谱以保存锚点" else "升级图谱以保存线条") },
                text = {
                    Text(
                        if (anchors) "升级到图谱版本 5 后，旧版应用将无法打开这个工作区。画布撤销和重做历史会清空，已有连线和曲线会保留。"
                        else "这次升级后须用支持线工具的新版本打开此工作区。本次会话的画布撤销和重做历史会清空。"
                    )
                },
                confirmButton = {
                    TextButton(onClick = controller::confirmLineUpgrade) { Text("确认升级并保存") }
                },
                dismissButton = {
                    TextButton(onClick = controller::cancelLineUpgrade) { Text("取消") }
                },
            )
    }
}
