package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.unit.dp
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.isFullScreenEditor

private val CONTENT_MAX_WIDTH = 960.dp
private val EDITOR_MAX_WIDTH = 1180.dp
private val COMPACT_SHEET_TOP_RADIUS = 24.dp
private const val CONTAINER_BORDER_ALPHA = 0.45f

/** Canvas fills the full available window; non-canvas views center ergonomically. */
@Composable
internal fun AppWorkspace(
    screen: WorkspaceScreen,
    controller: WorkspaceController,
    navigation: AppNavigation,
    homeActions: WorkspaceHomeActions,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sizeClass =
            WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(
                maxWidth.value,
                maxHeight.value,
            )
        val wide = sizeClass.isWidthAtLeastBreakpoint(WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND)
        val canvasContent = isCanvasContent(screen)
        StudyWorkspace(screen, controller, wide, canvasContent) {
            WorkspaceContainer(wide, canvasContent, screen.isFullScreenEditor()) {
                val sideEditor =
                    wide && LocalStudyReader.current.modulePane && screen.isFullScreenEditor()
                if (sideEditor && screen.allowsLinkedCanvasPreview()) {
                    androidx.compose.foundation.layout.Row(Modifier.fillMaxSize()) {
                        Box(Modifier.weight(1f)) { LinkedCanvasPreview(screen, controller) }
                        Box(Modifier.weight(1f)) {
                            AppContent(screen, controller, navigation, homeActions)
                        }
                    }
                } else AppContent(screen, controller, navigation, homeActions)
            }
        }
    }
}

private fun WorkspaceScreen.allowsLinkedCanvasPreview(): Boolean {
    val overlay = backupOpen || searchOpen || recycleOverlay
    return scene?.canvas != null && review == null && !overlay
}

@Composable
private fun WorkspaceContainer(
    wide: Boolean,
    canvasContent: Boolean,
    editing: Boolean,
    content: @Composable () -> Unit,
) {
    if (canvasContent) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            shape = RectangleShape,
            color = MaterialTheme.colorScheme.surface,
            content = content,
        )
        return
    }
    val maxWidth = if (editing && wide) EDITOR_MAX_WIDTH else CONTENT_MAX_WIDTH
    val outerModifier =
        if (wide)
            Modifier.fillMaxSize().padding(horizontal = AppSpace.large, vertical = AppSpace.small)
        else Modifier.fillMaxSize()
    val sheetShape =
        if (wide) MaterialTheme.shapes.extraLarge
        else
            RoundedCornerShape(
                topStart = COMPACT_SHEET_TOP_RADIUS,
                topEnd = COMPACT_SHEET_TOP_RADIUS,
            )
    val sheetBorder =
        if (wide) {
            BorderStroke(
                1.dp,
                MaterialTheme.colorScheme.outlineVariant.copy(alpha = CONTAINER_BORDER_ALPHA),
            )
        } else null
    Box(modifier = outerModifier, contentAlignment = Alignment.TopCenter) {
        Surface(
            modifier =
                if (wide) Modifier.widthIn(max = maxWidth).fillMaxSize()
                else Modifier.fillMaxSize(),
            shape = sheetShape,
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            tonalElevation = if (wide) 1.dp else 0.dp,
            border = sheetBorder,
            content = content,
        )
    }
}

private fun isCanvasContent(screen: WorkspaceScreen): Boolean {
    val overlay = screen.backupOpen || screen.searchOpen || screen.recycleOverlay
    val mainContent = !overlay && screen.review == null
    val fullEditing = screen.isFullScreenEditor()
    val canvas = screen.scene?.canvas != null && !fullEditing
    return canvas && mainContent
}
