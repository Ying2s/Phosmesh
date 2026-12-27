package com.dian.app

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dian.model.Editor
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.saveEditor
import kotlinx.coroutines.delay

private val STATUS_DOT_SIZE = 7.dp
private val HEADER_ICON_SIZE = 20.dp
internal const val AUTO_SAVE_DEBOUNCE_MS = 3_000L

internal class DetailTopCallbacks(
    val back: () -> Unit,
    val openSwitcher: () -> Unit,
    val onToggleFocus: () -> Unit,
    val returnToSearch: (() -> Unit)? = null,
)

@Composable
internal fun rememberDetailSaveAndExit(
    screen: WorkspaceScreen,
    draft: Editor,
    controller: WorkspaceController,
    navigation: AppNavigation,
): (() -> Unit) -> Unit {
    var pendingExit by remember(draft.module) { mutableStateOf<(() -> Unit)?>(null) }
    DetailAutoSaveEffect(screen, draft, controller, navigation)
    LaunchedEffect(
        pendingExit,
        screen.editorSaveAvailable,
        screen.busy,
        screen.review,
        screen.error,
    ) {
        val exit = pendingExit ?: return@LaunchedEffect
        when {
            screen.review != null || screen.error != null -> pendingExit = null
            !screen.busy && !screen.editorSaveAvailable -> {
                pendingExit = null
                exit()
            }
        }
    }
    return { exit ->
        val latest = controller.state.value
        when {
            latest.busy -> {
                if (latest.editor != null) pendingExit = exit
            }
            latest.editorSaveAvailable -> {
                pendingExit = exit
                navigation.lastDetailSaveAttempt = latest.draft
                controller.saveEditor()
            }
            else -> exit()
        }
    }
}

@Composable
private fun DetailAutoSaveEffect(
    screen: WorkspaceScreen,
    draft: Editor,
    controller: WorkspaceController,
    navigation: AppNavigation,
) {
    LaunchedEffect(
        draft,
        screen.editorSaveAvailable,
        screen.busy,
        screen.review,
        screen.error,
    ) {
        if (!screen.editorSaveAvailable || screen.busy || screen.review != null)
            return@LaunchedEffect
        if (screen.error != null || navigation.lastDetailSaveAttempt == draft) return@LaunchedEffect
        delay(AUTO_SAVE_DEBOUNCE_MS)
        navigation.lastDetailSaveAttempt = draft
        controller.saveEditor()
    }
}

@Composable
internal fun DetailCompactHeader(
    screen: WorkspaceScreen,
    moduleCount: Int,
    focusWriting: Boolean,
    callbacks: DetailTopCallbacks,
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DetailHeaderLeading(screen, callbacks)
        DetailHeaderTrailing(screen, moduleCount, focusWriting, callbacks)
    }
}

@Composable
private fun DetailHeaderLeading(screen: WorkspaceScreen, callbacks: DetailTopCallbacks) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = callbacks.back,
            enabled = !screen.busy,
            modifier = Modifier.semantics { contentDescription = "返回画布" },
        ) {
            Icon(
                AppIcons.Back,
                contentDescription = null,
                modifier = Modifier.size(HEADER_ICON_SIZE),
            )
        }
        callbacks.returnToSearch?.let { backToSearch ->
            IconButton(
                onClick = backToSearch,
                enabled = !screen.busy && !screen.dirty,
                modifier = Modifier.semantics { contentDescription = "返回检索结果" },
            ) {
                Icon(
                    AppIcons.Search,
                    contentDescription = null,
                    modifier = Modifier.size(HEADER_ICON_SIZE),
                )
            }
        }
    }
}

@Composable
private fun DetailHeaderTrailing(
    screen: WorkspaceScreen,
    moduleCount: Int,
    focusWriting: Boolean,
    callbacks: DetailTopCallbacks,
) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DetailAutoSaveIndicator(screen)
        if (moduleCount > 1) {
            IconButton(
                onClick = callbacks.openSwitcher,
                enabled = !screen.busy && !screen.dirty,
                modifier = Modifier.semantics { contentDescription = "切换模块" },
            ) {
                Icon(
                    AppIcons.Library,
                    contentDescription = null,
                    modifier = Modifier.size(HEADER_ICON_SIZE),
                )
            }
        }
        IconButton(
            onClick = callbacks.onToggleFocus,
            modifier =
                Modifier.semantics {
                    contentDescription = if (focusWriting) "显示属性" else "专注写作"
                },
        ) {
            Icon(
                if (focusWriting) AppIcons.More else AppIcons.Edit,
                contentDescription = null,
                tint =
                    if (focusWriting) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(HEADER_ICON_SIZE),
            )
        }
    }
}

@Composable
internal fun DetailAutoSaveIndicator(screen: WorkspaceScreen) {
    val needsSave = screen.editorSaveAvailable
    val dotColor =
        when {
            screen.draftError != null || screen.error != null -> MaterialTheme.colorScheme.error
            screen.busy || needsSave || screen.draftSaving -> MaterialTheme.colorScheme.tertiary
            else -> MaterialTheme.colorScheme.primary
        }
    val label =
        when {
            screen.draftError != null -> "草稿异常"
            screen.error != null && needsSave -> "保存失败"
            screen.busy || screen.draftSaving -> "自动保存中"
            needsSave -> "待同步"
            else -> "已自动保存"
        }
    Row(
        horizontalArrangement = Arrangement.spacedBy(AppSpace.tiny),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(end = AppSpace.tiny),
    ) {
        Box(Modifier.size(STATUS_DOT_SIZE).background(dotColor, CircleShape))
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
