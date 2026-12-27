package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

private const val PAPER_TOOLBAR_ALPHA = 0.94f

@Composable
internal fun PaperReaderControls(
    paper: PaperLocation,
    state: PaperReaderState,
    page: Int,
    total: Int,
    modifier: Modifier,
    navigate: (Int) -> Unit,
    content: @Composable () -> Unit = {},
) {
    val reader = LocalStudyReader.current
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    if (state.jumpDialogOpen && total > 0)
        PaperJumpDialog(page, total, onClose = { state.jumpDialogOpen = false }) {
            state.jumpDialogOpen = false
            navigate(it)
        }
    Surface(
        modifier.padding(AppSpace.small),
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = PAPER_TOOLBAR_ALPHA),
        contentColor = MaterialTheme.colorScheme.onSurface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        shadowElevation = 2.dp,
    ) {
        Column(Modifier.padding(horizontal = AppSpace.small)) {
            content()
            FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
                TextButton(
                    onClick = {
                        feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                        reader.closePaper(paper)
                    }
                ) {
                    Text("关闭原文")
                }
                if (total > 0) {
                    PaperPageNavRow(
                        page = page,
                        total = total,
                        onNavigate = { target ->
                            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                            navigate(target)
                        },
                        onOpenJump = {
                            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
                            state.jumpDialogOpen = true
                        },
                    )
                }
            }
            if (total > 0) PaperTools(state)
        }
    }
}

@Composable
private fun PaperPageNavRow(
    page: Int,
    total: Int,
    onNavigate: (Int) -> Unit,
    onOpenJump: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = page > 1, onClick = { onNavigate(page - 1) }) { Text("上一页") }
        TextButton(onClick = onOpenJump) { Text("第 $page / $total 页") }
        TextButton(enabled = page < total, onClick = { onNavigate(page + 1) }) { Text("下一页") }
    }
}

@Composable
private fun PaperTools(state: PaperReaderState) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny)) {
        PaperToolChip(state, PaperTool.BROWSE, "浏览")
        PaperToolChip(state, PaperTool.TEXT, "选择文字")
        PaperToolChip(state, PaperTool.IMAGE, "框选摘图")
    }
}

@Composable
private fun PaperToolChip(state: PaperReaderState, tool: PaperTool, label: String) {
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    FilterChip(
        selected = state.tool == tool,
        onClick = {
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            state.changeTool(tool)
        },
        label = { Text(label) },
    )
}

@Composable
private fun PaperJumpDialog(page: Int, total: Int, onClose: () -> Unit, navigate: (Int) -> Unit) {
    var input by remember { mutableStateOf(page.toString()) }
    val target = input.toIntOrNull()?.takeIf { it in 1..total }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("跳转页码") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { value ->
                    if (value.length <= total.toString().length && value.all { it in '0'..'9' }) {
                        input = value
                    }
                },
                label = { Text("页码") },
                supportingText = { Text("1–$total") },
                isError = input.isNotEmpty() && target == null,
                singleLine = true,
                keyboardOptions =
                    KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { target?.let(navigate) }),
            )
        },
        confirmButton = {
            TextButton(enabled = target != null, onClick = { target?.let(navigate) }) { Text("跳转") }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("取消") } },
    )
}
