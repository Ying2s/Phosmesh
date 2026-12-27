package com.dian.app

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.openTagResults
import com.dian.model.refresh
import com.dian.model.toggleViewing
import com.dian.model.useBoxSelection

private val VIEWING_BAR_HEIGHT = 48.dp
private val ENTRY_BTN_SIZE = 38.dp
private val DIVIDER_HEIGHT_VIEW = 22.dp

internal fun Context.viewingPreferences() =
    getSharedPreferences("canvas_viewing", Context.MODE_PRIVATE)

internal fun WorkspaceController.switchViewing(context: Context) {
    toggleViewing { keys ->
        val saved = context.viewingPreferences().edit().putStringSet("canvases", keys).commit()
        saved
    }
}

@Composable
internal fun CanvasViewingBar(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    showChains: Boolean,
    onToggleChains: () -> Unit,
    menuActions: CanvasMenuCallbacks,
) {
    val context = LocalContext.current
    Surface(
        modifier = Modifier.blockBoardTouch(),
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = 0.96f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.heightIn(min = VIEWING_BAR_HEIGHT)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 6.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            CanvasLeftAnchorMenu(screen, showChains, onToggleChains, menuActions)
            VerticalDivider(Modifier.heightIn(max = DIVIDER_HEIGHT_VIEW).padding(horizontal = 2.dp))
            ToolbarIconAction(AppIcons.Back, "退出查看", enabled = !screen.busy) {
                controller.switchViewing(context)
            }
            ToolbarIconAction(AppIcons.Search, "搜索", enabled = !screen.busy) {
                controller.openTagResults()
            }
        }
    }
}

@Composable
internal fun ViewingDrawer(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    payload: CanvasBlurDrawerPayload,
    close: () -> Unit,
) {
    val context = LocalContext.current
    BlurDrawerRow("退出查看", CanvasIcons.Browse, !screen.busy) {
        close()
        controller.switchViewing(context)
    }
    payload.menuActions.onOpenTimelineDetail?.let { open ->
        BlurDrawerRow("时间线详情页", AppIcons.Timeline, !screen.busy) {
            close()
            open()
        }
    }
    BlurDrawerRow("刷新", AppIcons.Refresh, !screen.busy) {
        close()
        controller.refresh()
    }
    FloatingDiaryPreference()
    DrawerVisualPreferencesSection()
}

@Composable
internal fun SelectionEntry(screen: WorkspaceScreen, controller: WorkspaceController) {
    if (screen.activeTool == null) {
        var peekTick by remember { mutableIntStateOf(0) }
        val enabled = !screen.busy
        val tint =
            if (enabled) MaterialTheme.colorScheme.onSurfaceVariant
            else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f)
        Surface(
            onClick = {
                peekTick++
                controller.useBoxSelection(true)
            },
            enabled = enabled,
            shape = CircleShape,
            color = Color.Transparent,
            modifier =
                Modifier.width(ENTRY_BTN_SIZE).heightIn(min = ENTRY_BTN_SIZE).semantics {
                    contentDescription = "多选"
                },
        ) {
            Box(Modifier.padding(horizontal = 3.dp, vertical = 4.dp), Alignment.Center) {
                DotMatrixMorphContent(
                    icon = CanvasIcons.BoxSelect,
                    shortLabel = "多选",
                    peekTick = peekTick,
                    tint = tint,
                )
            }
        }
    }
}
