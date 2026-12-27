package com.dian.data

import com.dian.model.ArchivedTimelineOccurrence
import com.dian.model.FailureKind
import com.dian.model.ScheduleStatus
import com.dian.model.TimelineCanvasUpgradeSpec
import com.dian.model.TimelineDirection
import com.dian.model.TrackInfo
import com.dian.model.TrackSpec
import com.dian.model.WorkspaceFailure
import org.json.JSONArray
import org.json.JSONObject

internal fun JSONObject.optionalString(key: String): String? =
    if (!has(key) || isNull(key)) null else getString(key)

internal fun decodeDirection(raw: String?): TimelineDirection? =
    when (raw) {
        null -> null
        "vertical" -> TimelineDirection.VERTICAL
        "horizontal" -> TimelineDirection.HORIZONTAL
        else -> throw WorkspaceFailure(FailureKind.PROTOCOL, "未知时间线方向：$raw")
    }

internal fun decodeSchedule(raw: String?): ScheduleStatus? =
    when (raw) {
        null -> null
        else ->
            ScheduleStatus.entries.firstOrNull { it.wireName == raw }
                ?: throw WorkspaceFailure(FailureKind.PROTOCOL, "未知日程状态：$raw")
    }

internal fun decodeTracks(view: JSONObject?): List<TrackInfo> {
    val array = view?.optJSONArray("tracks") ?: return emptyList()
    return List(array.length()) { index ->
        val item = array.getJSONObject(index)
        TrackInfo(
            id = item.getString("id"),
            canvas = item.getString("canvas"),
            name = item.getString("name"),
            color = item.getString("color"),
            position = item.getDouble("position"),
        )
    }
}

internal fun encodeTrackJson(track: TrackInfo): JSONObject =
    obj(
        "id" to track.id,
        "canvas" to track.canvas,
        "name" to track.name,
        "color" to track.color,
        "position" to track.position,
    )

internal fun encodeTrackSpecJson(spec: TrackSpec): JSONObject =
    obj(
        "id" to spec.id,
        "name" to spec.name,
        "color" to spec.color,
        "position" to spec.position,
    )

internal fun trackChoicesJson(choices: Map<String, String>): JSONArray =
    JSONArray(
        choices.map { (occurrence, track) -> obj("occurrence" to occurrence, "track" to track) }
    )

internal fun canvasTrackChoicesJson(choices: Map<String, TimelineCanvasUpgradeSpec>): JSONArray =
    JSONArray(
        choices.map { (canvas, spec) ->
            obj(
                "canvas" to canvas,
                "upgrade" to
                    obj(
                        "direction" to spec.direction.wireName,
                        "tracks" to JSONArray(spec.tracks.map(::encodeTrackSpecJson)),
                    ),
            )
        }
    )

internal fun timelineOccurrencesCanvasMap(graph: JSONObject?, schema: Int?): Map<String, String> {
    val result = LinkedHashMap<String, String>()
    if (graph != null && schema == 2) {
        val canvases = graph.getJSONObject("canvases")
        val timelineIds =
            canvases
                .keys()
                .asSequence()
                .filter { canvases.getJSONObject(it).getString("narrative") == "timeline" }
                .toSet()
        if (timelineIds.isNotEmpty()) {
            val occurrences = graph.getJSONObject("occurrences")
            occurrences.keys().forEach { id ->
                val canvasId = occurrences.getJSONObject(id).getString("canvas")
                if (canvasId in timelineIds) result[id] = canvasId
            }
        }
    }
    return result
}

internal fun decodeArchivedTimelineOccurrences(
    entry: JSONObject
): List<ArchivedTimelineOccurrence> {
    val array = entry.optJSONArray("timeline_occurrences") ?: return emptyList()
    return List(array.length()) { index ->
        val item = array.getJSONObject(index)
        ArchivedTimelineOccurrence(
            occurrence = item.getString("occurrence"),
            canvas = item.getString("canvas"),
            parent = item.optionalString("parent"),
            track = item.optionalString("track"),
            inDeletedCanvas = item.getBoolean("in_deleted_canvas"),
        )
    }
}

internal fun encodeMultitrackGraph(action: com.dian.model.GraphAction): JSONObject =
    when (action) {
        is com.dian.model.GraphAction.CreateTrackWithEvent ->
            obj(
                "kind" to "create_track_with_event",
                "value" to
                    obj(
                        "track" to encodeTrackJson(action.track),
                        "event" to occurrenceJson(action.event),
                    ),
            )
        is com.dian.model.GraphAction.AddFreeChild ->
            obj("kind" to "add_free_child", "value" to occurrenceJson(action.node))
        is com.dian.model.GraphAction.ChangeTimelineDirection ->
            obj(
                "kind" to "change_timeline_direction",
                "value" to obj("canvas" to action.canvas, "direction" to action.direction.wireName),
            )
        is com.dian.model.GraphAction.SetTrackPosition ->
            obj(
                "kind" to "set_track_position",
                "value" to obj("track" to action.track, "position" to action.position),
            )
        is com.dian.model.GraphAction.SetSchedule ->
            obj(
                "kind" to "set_schedule",
                "value" to
                    obj("occurrence" to action.occurrence, "schedule" to action.schedule.wireName),
            )
        is com.dian.model.GraphAction.SetFreeChildDate ->
            obj(
                "kind" to "set_free_child_date",
                "value" to
                    obj(
                        "occurrence" to action.occurrence,
                        "date" to action.event?.let { obj("day" to it.day, "time" to it.time) },
                    ),
            )
        else -> throw IllegalArgumentException("Not a multitrack graph action")
    }
