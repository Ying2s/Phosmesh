package com.dian.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.applyTagSearch

@Composable
internal fun TagSearchControls(screen: WorkspaceScreen, controller: WorkspaceController) {
    var text by rememberSaveable { mutableStateOf(screen.tagFilter.text) }
    var global by rememberSaveable { mutableStateOf(screen.tagFilter.workspace) }
    var union by rememberSaveable { mutableStateOf(screen.tagFilter.union) }
    val workspace = global || screen.scene?.canvas == null
    OutlinedTextField(
        text,
        { text = it },
        label = { Text("检索名称与正文") },
        leadingIcon = {
            Icon(AppIcons.Search, contentDescription = null, modifier = Modifier.size(18.dp))
        },
        singleLine = true,
        enabled = !screen.busy,
        modifier = Modifier.fillMaxWidth(),
    )
    FlowRow(horizontalArrangement = Arrangement.spacedBy(AppSpace.small)) {
        FilterChip(
            selected = workspace,
            onClick = { global = !global },
            enabled = !screen.busy && screen.scene?.canvas != null,
            label = { Text(if (workspace) "全工作区" else "当前画布及子画布") },
        )
        FilterChip(
            selected = union,
            onClick = { union = !union },
            enabled = !screen.busy,
            label = { Text(if (union) "并集" else "交集") },
        )
    }
    ExpressiveButton(
        onClick = { controller.applyTagSearch(text, workspace, union) },
        enabled = !screen.busy,
    ) {
        Text("应用检索条件")
    }
    TagCloudWords(screen) { id -> controller.applyTagSearch(text, workspace, union, id) }
}
