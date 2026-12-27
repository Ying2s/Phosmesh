package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.dian.model.ConflictReview
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.closeReview
import com.dian.model.resolve

private val CONFLICT_TWO_PANE_WIDTH = 720.dp
private const val CONFLICT_CARD_ALPHA = 0.4f

@Composable
internal fun ConflictPanel(screen: WorkspaceScreen, controller: WorkspaceController) {
    val review = screen.review ?: return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(adaptivePagePadding(maxWidth)),
            verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
        ) {
            Text("保存冲突 · ${review.target}", style = MaterialTheme.typography.headlineSmall)
            Text(
                "请选择完整版本。确认时会再次核对外部内容；外部再变化时不会覆盖。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            ConflictVersionsPane(review, Modifier.weight(1f).fillMaxWidth())
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                CompactPrimaryButton(
                    onClick = { controller.resolve(true) },
                    enabled = !screen.busy,
                ) {
                    Text("保留本地版本")
                }
                OutlinedButton(
                    onClick = { controller.resolve(false) },
                    enabled = !screen.busy && review.external != null,
                ) {
                    Text("采用外部版本")
                }
                TextButton(onClick = controller::closeReview, enabled = !screen.busy) {
                    Text("返回，暂不解决")
                }
            }
        }
    }
}

@Composable
private fun ConflictVersionsPane(review: ConflictReview, modifier: Modifier = Modifier) {
    val localHeading = "本地版本：${review.localSummary ?: "保留当前编辑"}"
    val externalHeading =
        "外部版本：${review.externalSummary ?: if (review.external == null) "文件已删除" else "已读取外部内容"}"
    val externalBody = review.external ?: "〈已删除〉"
    BoxWithConstraints(modifier) {
        if (maxWidth >= CONFLICT_TWO_PANE_WIDTH) {
            Row(
                Modifier.fillMaxSize(),
                horizontalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    VersionPreviewCard(localHeading, review.local, false)
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                    VersionPreviewCard(externalHeading, externalBody, true)
                }
            }
        } else {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(AppSpace.medium),
            ) {
                VersionPreviewCard(localHeading, review.local, false)
                VersionPreviewCard(externalHeading, externalBody, true)
            }
        }
    }
}

@Composable
private fun VersionPreviewCard(heading: String, body: String, isExternal: Boolean) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color =
            if (isExternal)
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = CONFLICT_CARD_ALPHA)
            else MaterialTheme.colorScheme.primaryContainer.copy(alpha = CONFLICT_CARD_ALPHA),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            Modifier.padding(AppSpace.medium),
            verticalArrangement = Arrangement.spacedBy(AppSpace.small),
        ) {
            Text(heading, style = MaterialTheme.typography.titleSmall)
            SelectionContainer {
                Text(
                    body,
                    style =
                        MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        }
    }
}
