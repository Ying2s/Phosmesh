package com.dian.app

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import com.dian.model.StudyCardInput
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import kotlinx.coroutines.launch

@Composable
internal fun StudyCardControls(screen: WorkspaceScreen, controller: WorkspaceController) {
    var menu by remember { mutableStateOf(false) }
    var link by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val submit = studyCardSubmit(screen, controller)
    val pick = rememberPaperPicker(screen, submit)
    Box {
        FilterChip(
            selected = false,
            onClick = { menu = true },
            enabled = !screen.busy && !screen.dirty,
            label = { Text("论文与链接") },
        )
        StudyCardMenu(
            menu,
            { menu = false },
            pick,
            rememberTextDocumentPicker(screen, controller),
            { link = true },
            { settings = true },
        )
    }
    if (link)
        LinkCardDialog({ link = false }) {
            submit(StudyCardInput.Link(it), null)
            link = false
        }
    if (settings) LinkOpeningDialog { settings = false }
}

@Composable
internal fun StudyCardLauncherHost(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    menuOpen: Boolean,
    onCloseMenu: () -> Unit,
) {
    var link by remember { mutableStateOf(false) }
    var settings by remember { mutableStateOf(false) }
    val submit = studyCardSubmit(screen, controller)
    val pick = rememberPaperPicker(screen, submit)
    StudyCardMenu(
        menuOpen,
        onCloseMenu,
        pick,
        rememberTextDocumentPicker(screen, controller),
        { link = true },
        { settings = true },
    )
    if (link) {
        LinkCardDialog({ link = false }) {
            submit(StudyCardInput.Link(it), null)
            link = false
        }
    }
    if (settings) LinkOpeningDialog { settings = false }
}

@Composable
private fun StudyCardMenu(
    expanded: Boolean,
    close: () -> Unit,
    pick: () -> Unit,
    pickText: () -> Unit,
    showLink: () -> Unit,
    showSettings: () -> Unit,
) {
    DropdownMenu(expanded = expanded, onDismissRequest = close) {
        DropdownMenuItem(
            text = { Text("导入 PDF") },
            onClick = {
                close()
                pick()
            },
        )
        DropdownMenuItem(
            text = { Text("阅读 TXT 或 HTML") },
            onClick = {
                close()
                pickText()
            },
        )
        DropdownMenuItem(
            text = { Text("粘贴链接卡") },
            onClick = {
                close()
                showLink()
            },
        )
        DropdownMenuItem(
            text = { Text("链接打开方式") },
            onClick = {
                close()
                showSettings()
            },
        )
    }
}

@Composable
private fun rememberPaperPicker(
    screen: WorkspaceScreen,
    submit: (StudyCardInput, StudyCardDropTarget?) -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val host = LocalMediaHost.current
    val scene = screen.scene
    var pendingWorkspace by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingCanvas by rememberSaveable { mutableStateOf<String?>(null) }
    val pick =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (
                uri != null &&
                    scene?.canvas == pendingCanvas &&
                    scene?.workspace == pendingWorkspace
            ) {
                scope.launch {
                    paperOperation(host.onDialogError) {
                        val paper = importPaper(context, uri)
                        submit(StudyCardInput.Import(paper.name, paper.bytes), null)
                    }
                }
            }
            pendingWorkspace = null
            pendingCanvas = null
        }
    return {
        pendingWorkspace = scene?.workspace
        pendingCanvas = scene?.canvas
        pick.launch(arrayOf("application/pdf"))
    }
}

@Composable
internal fun LinkCardDialog(close: () -> Unit, create: (String) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("粘贴链接卡") },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { input = it },
                singleLine = true,
                label = { Text("模块链接或网址") },
            )
        },
        confirmButton = {
            TextButton(enabled = input.isNotBlank(), onClick = { create(input) }) { Text("创建链接卡") }
        },
        dismissButton = { TextButton(onClick = close) { Text("取消") } },
    )
}

@Composable
private fun LinkOpeningDialog(close: () -> Unit) {
    AlertDialog(
        onDismissRequest = close,
        title = { Text("链接打开方式") },
        text = {
            Column {
                LinkPreferenceRow(false)
                LinkPreferenceRow(true)
            }
        },
        confirmButton = { TextButton(onClick = close) { Text("完成") } },
    )
}

@Composable
private fun LinkPreferenceRow(web: Boolean) {
    val context = LocalContext.current
    var value by remember { mutableStateOf(linkPreference(context, web)) }
    Text(if (web) "网页" else "内部模块")
    androidx.compose.foundation.layout.FlowRow {
        LinkOpening.entries.forEach { mode ->
            val text =
                when (mode) {
                    LinkOpening.AUTO -> "随窗口"
                    LinkOpening.SINGLE -> if (web) "浏览器" else "全屏"
                    LinkOpening.SIDE -> if (web) "请求并排浏览器" else "宽窗旁开"
                }
            FilterChip(
                selected = value == mode,
                onClick = {
                    context.getSharedPreferences("link_opening", Context.MODE_PRIVATE).edit {
                        putString(if (web) "web" else "module", mode.name)
                    }
                    value = mode
                },
                label = { Text(text) },
            )
        }
    }
}
