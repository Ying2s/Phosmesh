package com.dian.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dian.model.WorkspaceController
import com.dian.model.WorkspaceScreen

internal class WorkspacePickers(val open: (Boolean) -> Unit, val grant: () -> Unit)

internal class WorkspaceHomeActions(
    val pick: (Boolean) -> Unit,
    val markManualOpen: (String) -> Unit,
    val startupStatus: StartupStatus = StartupStatus.Idle,
    val retryStartup: () -> Unit = {},
)

@Composable
internal fun rememberWorkspaceHomeActions(
    controller: WorkspaceController,
    startup: WorkspaceStartupCoordinator,
    screen: WorkspaceScreen,
    pick: (Boolean) -> Unit,
): WorkspaceHomeActions {
    val startupStatus by startup.status.collectAsStateWithLifecycle()
    LaunchedEffect(controller, startup) { startup.maybeStartAutoAttach(controller) }
    LaunchedEffect(screen, startup) { startup.observeScreen(screen) }
    return WorkspaceHomeActions(
        pick = pick,
        markManualOpen = startup::markManualWorkspaceSelection,
        startupStatus = startupStatus,
        retryStartup = { startup.retryLastWorkspace(controller) },
    )
}
