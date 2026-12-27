package com.dian.app

import androidx.compose.foundation.layout.Box
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.dian.model.CanvasDeletionReview
import com.dian.model.WorkspaceController
import com.dian.model.deleteReviewedCanvas
import com.dian.model.dismissCanvasDeletion

@Composable
internal fun CanvasDeleteMenu(title: String, enabled: Boolean, preview: () -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = enabled,
            colors =
                IconButtonDefaults.iconButtonColors(
                    disabledContentColor = LocalContentColor.current
                ),
        ) {
            Icon(AppIcons.More, contentDescription = "画布菜单 · $title")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text("删除画布") },
                onClick = {
                    expanded = false
                    preview()
                },
            )
        }
    }
}

@Composable
internal fun CanvasDeletionDialog(
    review: CanvasDeletionReview,
    busy: Boolean,
    controller: WorkspaceController,
) {
    AlertDialog(
        onDismissRequest = controller::dismissCanvasDeletion,
        title = { Text("永久删除「${review.title}」？") },
        text = {
            Text(
                "将彻底删除 ${review.canvases} 张画布（含子画布）和仅在其中出现的 ${review.exclusive} 个模块。" +
                    "另有 ${review.shared} 个模块也出现在其他画布上，会保留。\n\n" +
                    "你会很久都见不到它们了。真的很久 :("
            )
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = controller::deleteReviewedCanvas) { Text("永久删除") }
        },
        dismissButton = { TextButton(onClick = controller::dismissCanvasDeletion) { Text("取消") } },
    )
}
