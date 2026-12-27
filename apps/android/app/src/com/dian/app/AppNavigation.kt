package com.dian.app

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.dian.model.Editor
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen
import com.dian.model.activateTool
import com.dian.model.cancelCanvasAction
import com.dian.model.clearBoxSelection
import com.dian.model.closeBackup
import com.dian.model.closeDraftRecovery
import com.dian.model.closeEditor
import com.dian.model.closeOrphanReview
import com.dian.model.closeQuickEdit
import com.dian.model.closeRecycleAction
import com.dian.model.closeRecycleReview
import com.dian.model.closeReview
import com.dian.model.closeTagResults
import com.dian.model.closeTrash
import com.dian.model.dismissCanvasCandidates
import com.dian.model.isQuickEditSheet
import com.dian.model.navigate
import com.dian.model.selectNode
import com.dian.model.useBoxSelection

internal class AppNavigation {
    var dialog by mutableStateOf<DialogRequest?>(null)
    var discard by mutableStateOf(false)
    var lastDetailSaveAttempt: Editor? = null

    fun back(screen: WorkspaceScreen, controller: WorkspaceController) {
        when {
            screen.draftRecoveryOpen -> controller.closeDraftRecovery()
            screen.orphanReview != null -> controller.closeOrphanReview()
            screen.backupOpen -> controller.closeBackup()
            screen.searchOpen -> controller.closeTagResults()
            screen.recycleReview != null -> controller.closeRecycleReview()
            screen.recycleAction != null -> controller.closeRecycleAction()
            screen.trash != null -> controller.closeTrash()
            screen.review != null -> controller.closeReview()
            screen.editor != null -> handleEditorBack(screen, controller)
            cancelCanvasInteraction(screen, controller) -> Unit
            screen.scene?.canvas != null -> controller.navigate(null)
        }
    }

    private fun handleEditorBack(screen: WorkspaceScreen, controller: WorkspaceController) {
        if (screen.dirty) {
            discard = true
        } else if (screen.isQuickEditSheet()) {
            controller.closeQuickEdit()
        } else {
            controller.closeEditor()
        }
    }

    private fun cancelCanvasInteraction(
        screen: WorkspaceScreen,
        controller: WorkspaceController,
    ): Boolean {
        return when {
            screen.interaction.branch != null -> {
                controller.cancelCanvasAction()
                true
            }
            screen.interaction.candidates.isNotEmpty() -> {
                controller.dismissCanvasCandidates()
                true
            }
            screen.interaction.linkStart != null ||
                screen.interaction.lines.freeStart != null ||
                screen.interaction.deleting != null ||
                screen.interaction.datePoint != null -> {
                controller.cancelCanvasAction()
                true
            }
            screen.interaction.boxSelection?.isNotEmpty() == true -> {
                controller.clearBoxSelection()
                true
            }
            screen.interaction.boxSelection != null -> {
                controller.useBoxSelection(false)
                true
            }
            screen.activeTool != null -> {
                controller.activateTool(null)
                true
            }
            screen.selectedNode != null && screen.editor == null -> {
                controller.selectNode(null)
                true
            }
            else -> false
        }
    }

    fun canGoBack(screen: WorkspaceScreen): Boolean {
        val detail = screen.editor != null || screen.review != null
        return screen.activeTool != null ||
            screen.selectedNode != null ||
            detail ||
            screen.draftRecoveryOpen ||
            screen.orphanReview != null ||
            screen.backupOpen ||
            screen.searchOpen ||
            screen.recycleOverlay ||
            screen.scene?.canvas != null
    }
}
