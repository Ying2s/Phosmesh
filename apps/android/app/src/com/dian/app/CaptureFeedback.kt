package com.dian.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable

internal fun PendingCapture.isEmpty() = text.isBlank() && thought.isBlank() && uri == null

@Composable
internal fun CaptureImageStatus(capture: PendingCapture) {
    val image = capture.image
    if (image != null) Text(image.label, style = MaterialTheme.typography.labelMedium)
    else if (capture.uri != null && capture.error == null) Text("正在读取图片…")
}

@Composable
internal fun CaptureDiscardDialog(capture: PendingCapture, close: () -> Unit) {
    val resume = { capture.confirmingDiscard = false }
    AlertDialog(
        onDismissRequest = resume,
        title = { Text("放弃这条记录？") },
        text = { Text("内容尚未记入日记，放弃后无法恢复。") },
        confirmButton = { TextButton(onClick = close) { Text("放弃记录") } },
        dismissButton = { TextButton(onClick = resume) { Text("继续编辑") } },
    )
}
