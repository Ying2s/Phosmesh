package com.dian.app

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import com.dian.model.WorkspaceScreen

private val HEADER_MENU_SIZE = 44.dp

@Composable
internal fun WorkspaceMenu() {
    val drawer = LocalWorkspaceDrawerState.current
    val badgeAnchor = LocalPhosmeshBadgeAnchor.current
    val feedback = LocalRulerFeedback.current
    val view = LocalView.current
    val hiddenForSplash = badgeAnchor?.splashActive == true
    Surface(
        onClick = {
            feedback.pulseFeedback(view, HapticStyle.MICRO_TICK)
            drawer?.open = true
        },
        shape = CircleShape,
        color = Color.Transparent,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier =
            Modifier.size(HEADER_MENU_SIZE)
                .onGloballyPositioned { coords -> badgeAnchor?.update(coords) }
                .graphicsLayer { alpha = if (hiddenForSplash) 0f else 1f },
    ) {
        Box(contentAlignment = Alignment.Center) {
            PhosmeshLiveBadge(
                contentDesc = "工作区菜单",
                modifier = Modifier.fillMaxSize(),
                enableIdleSweep = !hiddenForSplash,
            )
        }
    }
}

internal fun canSwitchWorkspace(screen: WorkspaceScreen): Boolean {
    val sessionFree = !screen.busy && !screen.dirty
    val docsReady = screen.draftStorageChecked && !screen.reauthorizationNeeded
    val overlayFree = !screen.recycleOverlay && screen.orphanReview == null && screen.review == null
    val modalFree = !screen.draftRecoveryOpen && screen.draftPreview == null
    val active = screen.scene?.workspace
    val noActiveDrafts = active == null || screen.draftCandidates.none { it.workspace == active }
    val ready = sessionFree && docsReady
    return ready && overlayFree && modalFree && noActiveDrafts
}
