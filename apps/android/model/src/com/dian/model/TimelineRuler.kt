package com.dian.model

import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlin.math.abs

data class TimelineRulerSlot(
    val index: Int,
    val occurrenceId: String,
    val moduleId: String,
    val title: String,
    val day: String,
    val epochDay: Long,
    val time: String?,
    val trackId: String?,
    val trackName: String?,
    val trackColor: String?,
    val schedule: ScheduleStatus?,
    val order: String,
) {
    val incomplete: Boolean
        get() = schedule.isIncompleteSchedule()
}

data class TimelineScheduleTarget(
    val occurrenceId: String,
    val clusterRootId: String,
    val slotIndex: Int,
    val title: String,
    val day: String,
    val time: String?,
    val trackName: String?,
    val schedule: ScheduleStatus,
)

data class TimelineFocusState(
    val canvasId: String,
    val requestId: Long,
    val targetOccurrenceId: String?,
    val activeOccurrenceId: String?,
    val explicit: Boolean,
    val entryConsumed: Boolean,
)

object TimelineRulerModel {
    const val SLOT_PITCH_DP = 56.0
    private const val FALLBACK_TITLE = "未命名事件"

    fun buildSlots(scene: Scene): List<TimelineRulerSlot> {
        val trackById = scene.tracks.associateBy { it.id }
        val trackRanks =
            scene.tracks.sortedWith(trackPositionOrder).withIndex().associate { (idx, track) ->
                track.id to idx
            }
        val entries =
            scene.nodes.mapNotNull { node ->
                buildRawEntry(scene, node, trackById, trackRanks)
            }
        return entries.sortedWith(rawSlotComparator()).mapIndexed { idx, entry ->
            entry.toSlot(idx)
        }
    }

    fun tapeLengthDp(slotCount: Int): Double = maxOf(1, slotCount) * SLOT_PITCH_DP

    fun nearestSlotIndex(slots: List<TimelineRulerSlot>, today: LocalDate): Int? {
        if (slots.isEmpty()) return null
        val todayEpoch = today.toEpochDay()
        return slots
            .minWithOrNull(
                compareBy(
                    { abs(it.epochDay - todayEpoch) },
                    { it.epochDay > todayEpoch },
                    { it.index },
                )
            )
            ?.index
    }

    fun incompleteTargets(
        scene: Scene,
        slots: List<TimelineRulerSlot>,
    ): List<TimelineScheduleTarget> {
        if (slots.isEmpty()) return emptyList()
        val slotByRootId = slots.associateBy { it.occurrenceId }
        val targets =
            scene.nodes.mapNotNull { node ->
                val status =
                    node.schedule?.takeIf { it.isIncompleteSchedule() } ?: return@mapNotNull null
                if (node.id in scene.unsupportedCoordinates) return@mapNotNull null
                val rootId =
                    if (node.parent == null) node.id
                    else TimelineLayout.clusterRootId(node.id, scene.nodes, scene.hiddenNodes)
                val slot = rootId?.let(slotByRootId::get) ?: return@mapNotNull null
                val title =
                    scene.modules[node.module]?.title?.ifBlank { FALLBACK_TITLE } ?: FALLBACK_TITLE
                TimelineScheduleTarget(
                    occurrenceId = node.id,
                    clusterRootId = slot.occurrenceId,
                    slotIndex = slot.index,
                    title = title,
                    day = slot.day,
                    time = slot.time,
                    trackName = slot.trackName,
                    schedule = status,
                )
            }
        return targets.sortedWith(
            compareBy(
                { it.slotIndex },
                { it.occurrenceId != it.clusterRootId },
                { it.occurrenceId },
            )
        )
    }

    fun nextIncompleteTarget(
        targets: List<TimelineScheduleTarget>,
        currentOccurrenceId: String?,
    ): TimelineScheduleTarget? {
        if (targets.isEmpty()) return null
        val currentIdx = targets.indexOfFirst { it.occurrenceId == currentOccurrenceId }
        val nextIdx = if (currentIdx < 0) 0 else (currentIdx + 1) % targets.size
        return targets[nextIdx]
    }

    fun slotIndexFor(
        scene: Scene,
        slots: List<TimelineRulerSlot>,
        occurrenceId: String?,
    ): Int? {
        val resolvedId =
            when {
                occurrenceId == null || slots.isEmpty() -> null
                slots.any { it.occurrenceId == occurrenceId } -> occurrenceId
                else -> TimelineLayout.clusterRootId(occurrenceId, scene.nodes, scene.hiddenNodes)
            }
        return resolvedId?.let { id ->
            slots.indexOfFirst { it.occurrenceId == id }.takeIf { it >= 0 }
        }
    }

    fun formatReadout(slot: TimelineRulerSlot): String =
        listOfNotNull(
                slot.day,
                slot.time?.takeIf { it.isNotBlank() },
                slot.trackName?.takeIf { it.isNotBlank() },
            )
            .joinToString(" · ")

    fun formatAccessibilityReadout(slot: TimelineRulerSlot, total: Int): String {
        val status = slot.schedule?.label
        val details =
            listOfNotNull(
                    slot.day,
                    slot.time?.takeIf { it.isNotBlank() } ?: "全天",
                    slot.trackName?.takeIf { it.isNotBlank() },
                    status,
                )
                .joinToString("，")
        return "第 ${slot.index + 1} / $total 格，$details"
    }
}

internal data class RawRulerEntry(
    val node: NodeInfo,
    val day: String,
    val epochDay: Long,
    val time: String?,
    val trackId: String?,
    val track: TrackInfo?,
    val trackRank: Int,
    val title: String,
) {
    fun toSlot(index: Int): TimelineRulerSlot =
        TimelineRulerSlot(
            index = index,
            occurrenceId = node.id,
            moduleId = node.module,
            title = title,
            day = day,
            epochDay = epochDay,
            time = time,
            trackId = trackId,
            trackName = track?.name,
            trackColor = track?.color,
            schedule = node.schedule,
            order = node.order,
        )
}

internal fun buildRawEntry(
    scene: Scene,
    node: NodeInfo,
    trackById: Map<String, TrackInfo>,
    trackRanks: Map<String, Int>,
): RawRulerEntry? {
    val event =
        if (node.parent == null && node.id !in scene.unsupportedCoordinates) node.event else null
    val epochDay = event?.let { parseIsoEpochDay(it.day) }
    return if (event == null || epochDay == null) {
        null
    } else {
        val trackId = node.derivedTrack ?: node.track
        val track = trackId?.let(trackById::get)
        val trackRank = trackId?.let(trackRanks::get) ?: Int.MAX_VALUE
        val title = scene.modules[node.module]?.title?.ifBlank { "未命名事件" } ?: "未命名事件"
        RawRulerEntry(
            node = node,
            day = event.day,
            epochDay = epochDay,
            time = event.time,
            trackId = trackId,
            track = track,
            trackRank = trackRank,
            title = title,
        )
    }
}

internal fun rawSlotComparator(): Comparator<RawRulerEntry> =
    compareBy(
        { it.epochDay },
        { it.time != null },
        { it.time.orEmpty() },
        { it.trackRank },
        { it.trackId.orEmpty() },
        { it.node.order.toULongOrNull() ?: ULong.MAX_VALUE },
        { it.node.id },
    )

internal fun ScheduleStatus?.isIncompleteSchedule(): Boolean =
    this == ScheduleStatus.TODO_INCOMPLETE || this == ScheduleStatus.APPOINTMENT_INCOMPLETE

internal fun parseIsoEpochDay(day: String): Long? =
    try {
        LocalDate.parse(day).toEpochDay()
    } catch (_: DateTimeParseException) {
        null
    }
