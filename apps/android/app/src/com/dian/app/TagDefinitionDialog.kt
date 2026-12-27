package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.dian.model.TagInfo
import com.dian.model.WorkspaceController
import com.dian.model.createTag
import com.dian.model.updateTag

@Composable
internal fun TagDefinitionDialog(
    tag: TagInfo?,
    controller: WorkspaceController,
    close: () -> Unit,
) {
    var title by rememberSaveable(tag?.id) { mutableStateOf(tag?.title.orEmpty()) }
    var color by rememberSaveable(tag?.id) { mutableStateOf(tag?.color ?: "#b87650") }
    var pickingColor by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = close,
        title = { Text(if (tag == null) "新建标签" else "编辑标签") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(AppSpace.small)) {
                OutlinedTextField(
                    title,
                    { title = it },
                    label = { Text("标签名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                ColorPickerRow(color, "标签颜色", true) { pickingColor = true }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    if (tag == null) controller.createTag(title, color)
                    else controller.updateTag(tag.id, title, color)
                    close()
                },
                enabled = title.isNotBlank(),
            ) {
                Text("保存标签")
            }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
    if (pickingColor) {
        ColorPicker(color, { pickingColor = false }) {
            color = it
            pickingColor = false
        }
    }
}
