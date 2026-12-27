package com.dian.app

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.LayoutStatus
import com.dian.model.Narrative
import com.dian.model.NodeInfo
import com.dian.model.ShapeGeometry
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.clearTemporaryFocus
import com.dian.model.refresh
import com.dian.model.returnToSearchResults

@Composable
internal fun CanvasStatusBanners(screen: WorkspaceScreen, controller: WorkspaceController) {
    val scene = screen.scene ?: return
    val canvas = scene.canvases.find { it.id == scene.canvas }
    if (screen.reconciliationBlocked) ReconciliationBlockedBanner(screen.busy, controller)
    if (screen.searchReturn != null) ReturnToSearchBanner(screen.busy, controller)
    if (scene.temporaryFocus != null) TemporaryFocusBanner(screen.busy, controller)
    if (scene.unsupportedCoordinates.isNotEmpty()) {
        UnsupportedCoordinatesBanner(scene.unsupportedCoordinates.size)
    }
    if (canvas?.narrative == Narrative.MINDMAP && hasPinnedOverlap(scene.nodes)) {
        StatusPillBanner("固定节点间存在历史重叠，解锁后可重新避让")
    }
    if (screen.layoutStatus == LayoutStatus.BUDGET_EXHAUSTED) {
        StatusPillBanner("布局达到运算预算，已停止。可折叠分支或固定节点。")
    }
}

@Composable
private fun ReconciliationBlockedBanner(busy: Boolean, controller: WorkspaceController) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(start = AppSpace.medium, end = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("检测到外部图谱变化，已暂停画布操作", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = controller::refresh, enabled = !busy) { Text("刷新") }
        }
    }
}

@Composable
private fun ReturnToSearchBanner(busy: Boolean, controller: WorkspaceController) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(start = AppSpace.medium, end = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("来自检索结果", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = controller::returnToSearchResults, enabled = !busy) {
                Text("返回检索结果")
            }
        }
    }
}

@Composable
private fun TemporaryFocusBanner(busy: Boolean, controller: WorkspaceController) {
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(start = AppSpace.medium, end = AppSpace.tiny),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("已临时展开命中位置", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = controller::clearTemporaryFocus, enabled = !busy) {
                Text("退出命中临时展开")
            }
        }
    }
}

@Composable
private fun UnsupportedCoordinatesBanner(count: Int) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
    ) {
        Text(
            "$count 个旧坐标超出显示范围；原值已保留，请调整后再升级。",
            Modifier.padding(horizontal = AppSpace.medium, vertical = AppSpace.small),
            style = MaterialTheme.typography.labelMedium,
        )
    }
}

@Composable
private fun StatusPillBanner(text: String) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text,
            Modifier.padding(horizontal = AppSpace.medium, vertical = 6.dp),
            style = MaterialTheme.typography.labelSmall,
        )
    }
}

private fun hasPinnedOverlap(nodes: List<NodeInfo>): Boolean {
    val pinned = nodes.filter { it.pinned }
    return pinned.indices.any { i ->
        val shapeA = ShapeGeometry(pinned[i].point, pinned[i].dimensions)
        (i + 1 until pinned.size).any { j ->
            shapeA.overlaps(ShapeGeometry(pinned[j].point, pinned[j].dimensions))
        }
    }
}
