package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.toColorInt
import com.dian.model.WorkspaceScreen
import kotlin.math.ln

private const val CLOUD_PAGE = 12
private const val CLOUD_MIN_FONT = 12
private const val CLOUD_MAX_GROWTH = 10
private const val CLOUD_WEIGHT = 2

@Composable
internal fun TagCloudWords(screen: WorkspaceScreen, toggle: (String) -> Unit) {
    val cloud = screen.search?.cloud ?: return
    var page by rememberSaveable(screen.scene?.canvas) { mutableIntStateOf(0) }
    if (cloud.isEmpty()) {
        Text("此范围还没有已附着标签。", style = MaterialTheme.typography.bodySmall)
    }
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        verticalArrangement = Arrangement.spacedBy(AppSpace.tiny),
    ) {
        cloud.drop(page * CLOUD_PAGE).take(CLOUD_PAGE).forEach { tag ->
            val color = tag.color?.let { Color(it.toColorInt()) } ?: MaterialTheme.colorScheme.error
            val growth =
                (ln(tag.modules.toDouble() + 1) * CLOUD_WEIGHT)
                    .coerceAtMost(CLOUD_MAX_GROWTH.toDouble())
                    .toInt()
            FilterChip(
                selected = tag.id in screen.tagFilter.selected,
                onClick = { toggle(tag.id) },
                enabled = !screen.busy,
                border = BorderStroke(1.dp, color.copy(alpha = 0.5f)),
                label = {
                    Text(
                        "${tag.title ?: "缺定义 ${tag.id}"} · ${tag.modules}",
                        fontSize = (CLOUD_MIN_FONT + growth).sp,
                    )
                },
                leadingIcon = { Box(Modifier.size(12.dp).background(color, CircleShape)) },
            )
        }
    }
    if (cloud.isNotEmpty()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            TextButton(onClick = { page-- }, enabled = page > 0) { Text("上一页词云") }
            Text("共 ${cloud.size} 个标签", style = MaterialTheme.typography.labelMedium)
            TextButton(onClick = { page++ }, enabled = (page + 1) * CLOUD_PAGE < cloud.size) {
                Text("下一页词云")
            }
        }
    }
    val missing = cloud.sumOf { it.missingTargets }
    if (missing > 0) {
        Text(
            "$missing 处段落标签目标丢失，结果保留诊断，不会自动迁移。",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
