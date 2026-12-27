package com.dian.app

import android.content.Context
import androidx.core.content.edit
import com.dian.model.BodyPreview
import com.dian.model.ModuleInfo
import com.dian.model.NodeInfo
import com.dian.model.Scene
import com.dian.model.TimelineRulerSlot
import com.dian.model.TimelineScheduleTarget
import com.dian.model.TrackInfo
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.DateTimeParseException

private const val TIMELINE_VIEW_PREFS = "phosmesh_timeline_view_mode"
private const val KEY_PREFIX_DEFAULT = "default_stream|"
private const val KEY_PREFIX_TRACK = "last_track|"
private const val STREAM_SEPARATOR = "|"
private const val FALLBACK_ENTRY_TITLE = "未命名日记"
private const val WEEKDAY_MON = "周一"
private const val WEEKDAY_TUE = "周二"
private const val WEEKDAY_WED = "周三"
private const val WEEKDAY_THU = "周四"
private const val WEEKDAY_FRI = "周五"
private const val WEEKDAY_SAT = "周六"
private const val WEEKDAY_SUN = "周日"

internal data class TimelineViewPref(
    val defaultToStream: Boolean = false,
    val lastTrackId: String? = null,
)

internal object TimelineViewModeStore {
    fun read(context: Context, workspaceId: String, canvasId: String): TimelineViewPref {
        val prefs = prefs(context)
        val suffix = "$workspaceId$STREAM_SEPARATOR$canvasId"
        return TimelineViewPref(
            defaultToStream = prefs.getBoolean("$KEY_PREFIX_DEFAULT$suffix", false),
            lastTrackId = prefs.getString("$KEY_PREFIX_TRACK$suffix", null)?.ifBlank { null },
        )
    }

    fun setDefaultStream(
        context: Context,
        workspaceId: String,
        canvasId: String,
        enabled: Boolean,
    ) {
        val suffix = "$workspaceId$STREAM_SEPARATOR$canvasId"
        prefs(context).edit { putBoolean("$KEY_PREFIX_DEFAULT$suffix", enabled) }
    }

    fun rememberTrack(
        context: Context,
        workspaceId: String,
        canvasId: String,
        trackId: String?,
    ) {
        val suffix = "$workspaceId$STREAM_SEPARATOR$canvasId"
        prefs(context).edit {
            if (trackId.isNullOrBlank()) remove("$KEY_PREFIX_TRACK$suffix")
            else putString("$KEY_PREFIX_TRACK$suffix", trackId)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(TIMELINE_VIEW_PREFS, Context.MODE_PRIVATE)
}

internal data class TrackStreamEntry(
    val slotIndex: Int,
    val node: NodeInfo,
    val module: ModuleInfo?,
    val preview: BodyPreview?,
    val date: LocalDate,
    val yearMonth: YearMonth,
    val dayText: String,
    val weekdayText: String,
    val timeText: String?,
    val title: String,
    val directChildren: List<NodeInfo>,
)

internal sealed interface TrackStreamRow {
    data class MonthHeader(val yearMonth: YearMonth, val label: String, val count: Int) :
        TrackStreamRow

    data class EntryItem(val entry: TrackStreamEntry) : TrackStreamRow
}

internal data class TrackStreamModel(
    val activeTrack: TrackInfo?,
    val tracks: List<TrackInfo>,
    val entries: List<TrackStreamEntry>,
    val rows: List<TrackStreamRow>,
    val entryRowIndices: Map<Int, Int>,
    val slots: List<TimelineRulerSlot>,
    val priorities: List<RulerSlotPriority>,
    val incompleteTargets: List<TimelineScheduleTarget>,
    val childrenByParent: Map<String, List<NodeInfo>>,
    val moduleIdsToLoad: List<String>,
)

internal fun buildTrackStreamModel(scene: Scene, requestedTrackId: String?): TrackStreamModel {
    val tracks = scene.tracks.sortedWith(compareBy({ it.position }, { it.id }))
    val activeTrack = tracks.firstOrNull { it.id == requestedTrackId } ?: tracks.firstOrNull()
    val allNodes = (scene.nodes + scene.hiddenNodes).distinctBy { it.id }
    val childrenByParent = buildChildrenMap(allNodes)
    val rootEntries = collectSortedTrackEntries(scene, allNodes, activeTrack, childrenByParent)
    val slots = rootEntries.map { toRulerSlot(it, activeTrack) }
    val priorities = computeStreamPriorities(rootEntries, childrenByParent)
    val targets = computeStreamIncompleteTargets(rootEntries, childrenByParent, activeTrack)
    val (rows, rowIndices) = buildGroupedRows(rootEntries)
    val toLoad =
        allNodes
            .filter { belongsToStream(it, rootEntries, childrenByParent) }
            .map { it.module }
            .distinct()
            .filter { scene.previews[it]?.status != "ready" }
    return TrackStreamModel(
        activeTrack = activeTrack,
        tracks = tracks,
        entries = rootEntries,
        rows = rows,
        entryRowIndices = rowIndices,
        slots = slots,
        priorities = priorities,
        incompleteTargets = targets,
        childrenByParent = childrenByParent,
        moduleIdsToLoad = toLoad,
    )
}

private fun buildChildrenMap(allNodes: List<NodeInfo>): Map<String, List<NodeInfo>> =
    allNodes
        .filter { it.parent != null }
        .groupBy { checkNotNull(it.parent) }
        .mapValues { (_, list) ->
            list.sortedWith(
                compareBy(
                    { it.order.toULongOrNull() ?: ULong.MAX_VALUE },
                    { it.event?.day ?: "" },
                    { it.id },
                )
            )
        }

private fun collectSortedTrackEntries(
    scene: Scene,
    allNodes: List<NodeInfo>,
    activeTrack: TrackInfo?,
    childrenByParent: Map<String, List<NodeInfo>>,
): List<TrackStreamEntry> {
    val filtered = allNodes.mapNotNull { node ->
        val event = node.event
        val isRoot = node.parent == null && event != null
        val matchesTrack =
            activeTrack == null ||
                node.track == activeTrack.id ||
                node.derivedTrack == activeTrack.id
        val parsedDate = if (isRoot && matchesTrack) parseLocalDate(event.day) else null
        if (parsedDate != null) node to parsedDate else null
    }
    val sorted =
        filtered.sortedWith(
            compareByDescending<Pair<NodeInfo, LocalDate>> { it.second.toEpochDay() }
                .thenByDescending { it.first.event?.time.orEmpty() }
                .thenBy { it.first.order.toULongOrNull() ?: ULong.MAX_VALUE }
                .thenBy { it.first.id }
        )
    return sorted.mapIndexed { index, (node, date) ->
        val module = scene.modules[node.module]
        val title = module?.title?.trim().orEmpty().ifBlank { FALLBACK_ENTRY_TITLE }
        TrackStreamEntry(
            slotIndex = index,
            node = node,
            module = module,
            preview = scene.previews[node.module],
            date = date,
            yearMonth = YearMonth.from(date),
            dayText = date.dayOfMonth.toString(),
            weekdayText = chineseWeekday(date.dayOfWeek),
            timeText = node.event?.time?.trim()?.ifEmpty { null },
            title = title,
            directChildren = childrenByParent[node.id].orEmpty(),
        )
    }
}

private fun buildGroupedRows(
    entries: List<TrackStreamEntry>
): Pair<List<TrackStreamRow>, Map<Int, Int>> {
    val rows = ArrayList<TrackStreamRow>()
    val entryRowIndices = LinkedHashMap<Int, Int>()
    val grouped = entries.groupBy { it.yearMonth }
    val currentYear = LocalDate.now().year
    grouped.forEach { (ym, monthEntries) ->
        val label =
            if (ym.year == currentYear) "${ym.monthValue}月" else "${ym.year}年 ${ym.monthValue}月"
        rows.add(TrackStreamRow.MonthHeader(ym, label, monthEntries.size))
        monthEntries.forEach { entry ->
            entryRowIndices[entry.slotIndex] = rows.size
            rows.add(TrackStreamRow.EntryItem(entry))
        }
    }
    return rows to entryRowIndices
}

private fun toRulerSlot(entry: TrackStreamEntry, track: TrackInfo?): TimelineRulerSlot =
    TimelineRulerSlot(
        index = entry.slotIndex,
        occurrenceId = entry.node.id,
        moduleId = entry.node.module,
        title = entry.title,
        day = entry.node.event?.day ?: entry.date.toString(),
        epochDay = entry.date.toEpochDay(),
        time = entry.timeText,
        trackId = track?.id,
        trackName = track?.name,
        trackColor = entry.module?.color?.ifBlank { null } ?: track?.color,
        schedule = entry.node.schedule,
        order = entry.node.order,
    )

private fun computeStreamPriorities(
    entries: List<TrackStreamEntry>,
    childrenByParent: Map<String, List<NodeInfo>>,
): List<RulerSlotPriority> = entries.map { entry ->
    var best = schedulePriority(entry.node.schedule)
    collectDescendants(entry.node.id, childrenByParent).forEach { child ->
        val p = schedulePriority(child.schedule)
        if (p.rank > best.rank) best = p
    }
    best
}

private fun computeStreamIncompleteTargets(
    entries: List<TrackStreamEntry>,
    childrenByParent: Map<String, List<NodeInfo>>,
    track: TrackInfo?,
): List<TimelineScheduleTarget> = buildList {
    entries.forEach { entry ->
        val allInEntry = listOf(entry.node) + collectDescendants(entry.node.id, childrenByParent)
        val incompleteNode = allInEntry.firstOrNull {
            schedulePriority(it.schedule).rank >= RulerSlotPriority.TODO_INCOMPLETE.rank
        }
        if (incompleteNode != null && incompleteNode.schedule != null) {
            add(
                TimelineScheduleTarget(
                    occurrenceId = incompleteNode.id,
                    clusterRootId = entry.node.id,
                    slotIndex = entry.slotIndex,
                    title = entry.title,
                    day = entry.node.event?.day ?: entry.date.toString(),
                    time = entry.timeText,
                    trackName = track?.name,
                    schedule = checkNotNull(incompleteNode.schedule),
                )
            )
        }
    }
}

private fun belongsToStream(
    node: NodeInfo,
    entries: List<TrackStreamEntry>,
    childrenByParent: Map<String, List<NodeInfo>>,
): Boolean {
    if (entries.any { it.node.id == node.id }) return true
    return entries.any { entry ->
        collectDescendants(entry.node.id, childrenByParent).any { it.id == node.id }
    }
}

internal fun collectDescendants(
    rootId: String,
    childrenByParent: Map<String, List<NodeInfo>>,
): List<NodeInfo> {
    val result = ArrayList<NodeInfo>()
    val stack = ArrayDeque<String>()
    val visited = HashSet<String>()
    visited.add(rootId)
    stack.addLast(rootId)
    while (stack.isNotEmpty()) {
        val current = stack.removeFirst()
        childrenByParent[current].orEmpty().forEach { child ->
            if (visited.add(child.id)) {
                result.add(child)
                stack.addLast(child.id)
            }
        }
    }
    return result
}

private fun parseLocalDate(raw: String): LocalDate? =
    try {
        LocalDate.parse(raw)
    } catch (_: DateTimeParseException) {
        null
    }

private fun chineseWeekday(dayOfWeek: DayOfWeek): String =
    when (dayOfWeek) {
        DayOfWeek.MONDAY -> WEEKDAY_MON
        DayOfWeek.TUESDAY -> WEEKDAY_TUE
        DayOfWeek.WEDNESDAY -> WEEKDAY_WED
        DayOfWeek.THURSDAY -> WEEKDAY_THU
        DayOfWeek.FRIDAY -> WEEKDAY_FRI
        DayOfWeek.SATURDAY -> WEEKDAY_SAT
        DayOfWeek.SUNDAY -> WEEKDAY_SUN
    }
