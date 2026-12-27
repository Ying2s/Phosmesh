package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeRecycleReview
import com.dian.model.resolveRecycle
import com.dian.model.reviewRecycleAgain

@Composable
internal fun RecycleConflictPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    val review = screen.recycleReview ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            Text("回收操作冲突", style = MaterialTheme.typography.headlineSmall)
            Text(
                (if (review.restoration) "恢复操作尚未完成。" else "移除操作尚未完成。") +
                    "选择作用于整笔操作，会替换下方已审查资源。外部再次变化时需重新确认。归档始终保留，原文保存在历史记录中。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            LazyColumn(
                Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                items(review.resources, key = { it.path }) { resource ->
                    SectionCard(resource.path) {
                        Text(
                            "操作前：\n${resource.before ?: "〈不存在〉"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "原操作结果：\n${resource.after ?: "〈不存在〉"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            "当前外部内容：\n${resource.observed ?: "〈不存在〉"}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            review.completeError?.let {
                Text("暂不能完成：$it", color = MaterialTheme.colorScheme.error)
            }
            review.restoreError?.let {
                Text("暂不能恢复：$it", color = MaterialTheme.colorScheme.error)
            }
            RecycleConflictActions(review, screen.busy, controller)
        }
    }
}

@Composable
private fun RecycleConflictActions(
    review: com.dian.model.RecycleReview,
    busy: Boolean,
    controller: WorkspaceController,
) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        CompactPrimaryButton(
            onClick = { controller.resolveRecycle(true) },
            enabled = !busy && review.completeError == null,
        ) {
            Text("完成原操作")
        }
        OutlinedButton(
            onClick = { controller.resolveRecycle(false) },
            enabled = !busy && review.restoreError == null,
        ) {
            Text("恢复操作前状态")
        }
        TextButton(onClick = controller::reviewRecycleAgain, enabled = !busy) {
            Text("重新读取冲突")
        }
        TextButton(onClick = controller::closeRecycleReview, enabled = !busy) {
            Text("返回，暂不解决")
        }
    }
}
