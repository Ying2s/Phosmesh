package com.dian.model

import kotlinx.coroutines.flow.update

private const val MULTITRACK_SCHEMA = 3

private fun isCreationDialogBlocked(screen: WorkspaceScreen): Boolean =
    screen.reconciliationBlocked || screen.recycleOverlay || screen.review != null || screen.busy

fun WorkspaceController.openTrackDateCreation(trackId: String) {
    if (!isCreationDialogBlocked(mutable.value)) {
        mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(
                        datePoint = LayoutPoint(0.0, 0.0),
                        dateTrack = trackId,
                        dateNewTrack = false,
                        dateTrackPosition = null,
                    )
            )
        }
    }
}

fun WorkspaceController.openNewTrackCreation(position: Double? = null) {
    if (!isCreationDialogBlocked(mutable.value)) {
        mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(
                        datePoint = LayoutPoint(0.0, 0.0),
                        dateTrack = null,
                        dateNewTrack = true,
                        dateTrackPosition = position,
                    )
            )
        }
    }
}

internal fun WorkspaceController.newToolTap(point: LayoutPoint, screen: WorkspaceScreen) {
    val scene = screen.scene
    val canvas = scene?.canvases?.find { it.id == scene.canvas }
    when {
        canvas?.narrative != Narrative.TIMELINE -> creation.enqueue(point, null)
        (scene.graphSchema ?: 1) < MULTITRACK_SCHEMA -> legacyTimelineNewTap(point, screen)
        else -> multitrackTimelineNewTap(point, screen, scene, canvas)
    }
}

private fun WorkspaceController.legacyTimelineNewTap(point: LayoutPoint, screen: WorkspaceScreen) {
    if (screen.interaction.style.event == null) {
        mutable.update {
            it.copy(
                interaction =
                    it.interaction.copy(
                        datePoint = point,
                        dateTrack = null,
                        dateNewTrack = false,
                        dateTrackPosition = null,
                    )
            )
        }
    } else {
        creation.enqueue(point, null)
    }
}

private fun WorkspaceController.multitrackTimelineNewTap(
    point: LayoutPoint,
    screen: WorkspaceScreen,
    scene: Scene,
    canvas: CanvasInfo,
) {
    val direction = canvas.direction ?: TimelineDirection.VERTICAL
    val hitTrack =
        TimelineLayout.trackAtPoint(
            point,
            scene.nodes,
            scene.tracks,
            direction,
        )
    val perp = if (direction == TimelineDirection.HORIZONTAL) point.y else point.x
    val style = screen.interaction.style
    val missingTrack = style.track == null || scene.tracks.none { it.id == style.track }
    val needsDateOrTrack = style.event == null || (missingTrack && style.newTrack == null)
    val tappedBlankOutsideTracks = hitTrack == null && scene.tracks.isNotEmpty()
    when {
        needsDateOrTrack -> promptTimelineCreationDate(point, hitTrack?.id, hitTrack == null, perp)
        tappedBlankOutsideTracks -> promptTimelineCreationDate(point, null, true, perp)
        hitTrack != null && hitTrack.id != style.track -> {
            val switched = style.copy(track = hitTrack.id, newTrack = null)
            creationStyle(switched)
            creation.enqueue(point, null, switched)
        }
        else -> creation.enqueue(point, null)
    }
}

private fun WorkspaceController.promptTimelineCreationDate(
    point: LayoutPoint,
    trackId: String?,
    createNewTrack: Boolean,
    perp: Double,
) {
    mutable.update {
        it.copy(
            interaction =
                it.interaction.copy(
                    datePoint = point,
                    dateTrack = trackId,
                    dateNewTrack = createNewTrack,
                    dateTrackPosition = if (createNewTrack) perp else null,
                )
        )
    }
}
