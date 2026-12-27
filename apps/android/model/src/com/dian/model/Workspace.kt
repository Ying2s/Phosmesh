package com.dian.model

enum class Narrative {
    TIMELINE,
    MINDMAP,
}

enum class TimelineDirection(val wireName: String, val label: String) {
    VERTICAL("vertical", "竖向时间线"),
    HORIZONTAL("horizontal", "横向时间线"),
}

enum class ScheduleStatus(val wireName: String, val label: String) {
    NORMAL("normal", "普通"),
    TODO_INCOMPLETE("todo_incomplete", "待办未完成"),
    TODO_COMPLETE("todo_complete", "待办已完成"),
    APPOINTMENT_INCOMPLETE("appointment_incomplete", "约定未完成"),
    APPOINTMENT_COMPLETE("appointment_complete", "约定已完成"),
}

data class TrackInfo(
    val id: String,
    val canvas: String,
    val name: String,
    val color: String,
    val position: Double,
)

internal val trackPositionOrder = compareBy(TrackInfo::position, TrackInfo::id)

data class TrackSpec(val id: String, val name: String, val color: String, val position: Double)

data class TimelineCanvasUpgradeSpec(
    val direction: TimelineDirection,
    val tracks: List<TrackSpec>,
)

data class CanvasInfo(
    val id: String,
    val title: String,
    val narrative: Narrative,
    val owner: String?,
    val direction: TimelineDirection? = null,
)

data class ModuleInfo(val id: String, val title: String, val color: String)

data class EventFields(val day: String, val time: String?)

data class QuickOccurrenceEdits(
    val geometry: NodeGeometry? = null,
    val schedule: ScheduleStatus? = null,
    val event: EventFields? = null,
    val clearFreeChildDate: Boolean = false,
)

data class NodeInfo(
    val id: String,
    val module: String,
    val parent: String?,
    val point: LayoutPoint,
    val pinned: Boolean,
    val collapsed: Boolean,
    val hiddenEntrance: Boolean,
    val event: EventFields?,
    val segment: String?,
    val order: String,
    val hiddenDescendants: Int,
    val subcanvas: String?,
    val geometry: NodeGeometry? = null,
    val track: String? = null,
    val derivedTrack: String? = null,
    val schedule: ScheduleStatus? = null,
)

data class Scene(
    val token: String,
    val workspace: String,
    val graphPresent: Boolean,
    val canvases: List<CanvasInfo>,
    val modules: Map<String, ModuleInfo>,
    val canvas: String?,
    val breadcrumbs: List<String>,
    val nodes: List<NodeInfo>,
    val parents: List<LayoutEdge>,
    val relations: List<NamedLink>,
    val timechain: List<LayoutEdge>,
    val missingModules: Set<String>,
    val unreferenced: Set<String>,
    val tags: List<TagInfo> = emptyList(),
    val temporaryFocus: String? = null,
    val graphSchema: Int? = null,
    val history: CanvasHistory = CanvasHistory(),
    val previews: Map<String, BodyPreview> = emptyMap(),
    val legacyOccurrences: List<String> = emptyList(),
    val unsupportedCoordinates: Set<String> = emptySet(),
    val tracks: List<TrackInfo> = emptyList(),
    val timelineOccurrenceCanvas: Map<String, String> = emptyMap(),
    val hiddenNodes: List<NodeInfo> = emptyList(),
    val allTracks: List<TrackInfo> = emptyList(),
    val freeLines: List<FreeLineInfo> = emptyList(),
    val workspaceLinks: List<WorkspaceLink> = emptyList(),
    val sharedRelations: Map<String, SharedRelationInfo> = emptyMap(),
)

data class NamedLink(
    val id: String,
    val edge: LayoutEdge,
    val curvePoints: List<AssociationCurvePoint> = emptyList(),
    val anchors: EdgeAnchors = EdgeAnchors(),
)

enum class EditorPresentation {
    QUICK_SHEET,
    FULL_SCREEN,
}

data class QuickBodySegment(val id: String, val prefix: String, val text: String)

sealed interface QuickBodyEditability {
    data object FullBody : QuickBodyEditability

    data class MarkedSegments(val segments: List<QuickBodySegment>, val suffix: String) :
        QuickBodyEditability

    data class Unsupported(val reason: String) : QuickBodyEditability
}

data class QuickSegmentPatch(val id: String, val text: String)

data class Editor(
    val token: String,
    val module: String,
    val title: String,
    val color: String,
    val body: String,
    val tags: Set<String> = emptySet(),
    val paragraphs: List<ParagraphInfo> = emptyList(),
    val links: List<NoteLink> = emptyList(),
    val reference: String = "",
    val quickBody: QuickBodyEditability = QuickBodyEditability.FullBody,
    val targetPath: String = "",
    val media: CardMediaSummary = CardMediaSummary(),
)

data class ConflictReview(
    val token: String,
    val target: String,
    val local: String,
    val external: String?,
    val localSummary: String?,
    val externalSummary: String?,
)

data class RecycleResourceReview(
    val path: String,
    val before: String?,
    val after: String?,
    val observed: String?,
)

data class RecycleReview(
    val token: String,
    val restoration: Boolean,
    val resources: List<RecycleResourceReview>,
    val completeError: String?,
    val restoreError: String?,
)

enum class FailureKind {
    INPUT,
    STORAGE,
    PROTOCOL,
    PENDING,
    STALE_SESSION,
    CLOSED,
}

enum class WorkspaceFailureReason {
    GENERAL,
    INVALID_WORKSPACE_ID,
    WORKSPACE_MISMATCH,
    MANIFEST_CHANGED,
    MISSING_WORKSPACE,
    PERMISSION_DENIED,
}

class WorkspaceFailure(
    val kind: FailureKind,
    message: String,
    cause: Throwable? = null,
    val reason: WorkspaceFailureReason = WorkspaceFailureReason.GENERAL,
) : Exception(message, cause)

sealed interface WorkspaceReply {
    data class CardContent(val title: String, val body: String) : WorkspaceReply

    data class PointPrepared(val point: PreparedPoint) : WorkspaceReply

    data class Linked(val edge: String, val result: WorkspaceReply?) : WorkspaceReply

    data class HistoryResult(val result: WorkspaceReply, val canvas: String?) : WorkspaceReply

    data class Previews(val items: Map<String, BodyPreview>) : WorkspaceReply

    data object Unchanged : WorkspaceReply

    data object ExternalGraphChanged : WorkspaceReply

    data class TagResults(val page: TagSearchPage) : WorkspaceReply

    data class TrashLoaded(val listing: TrashListing) : WorkspaceReply

    data class TrashPurged(val receipt: TrashPurgeReceipt) : WorkspaceReply

    data class CanvasDeletionPrepared(val review: CanvasDeletionReview) : WorkspaceReply

    data class RecyclePrepared(val preview: RecycleActionPreview) : WorkspaceReply

    data class Loaded(val scene: Scene) : WorkspaceReply

    data class Editing(val editor: Editor) : WorkspaceReply

    data class Committed(val operation: String, val target: String, val replayed: Boolean) :
        WorkspaceReply

    data class PendingConflict(val target: String) : WorkspaceReply

    data class Reviewed(val review: ConflictReview) : WorkspaceReply

    data class RecycleReviewed(val review: RecycleReview) : WorkspaceReply

    data class OrphanReviewed(val review: OrphanAssetReview) : WorkspaceReply

    data class OrphanCleaned(val receipt: OrphanCleanupReceipt) : WorkspaceReply

    data object NoPending : WorkspaceReply
}

sealed interface GraphAction {
    data class Line(val action: CanvasLineEdit) : GraphAction

    data class CreateCanvas(
        val id: String,
        val title: String,
        val narrative: Narrative,
        val owner: String?,
        val direction: TimelineDirection? = null,
    ) : GraphAction

    data class RenameCanvas(val canvas: String, val title: String) : GraphAction

    data class AddNode(
        val id: String,
        val module: String,
        val canvas: String,
        val parent: String?,
        val point: LayoutPoint,
        val event: EventFields?,
        val order: String = "0",
        val geometry: NodeGeometry? = null,
        val track: String? = null,
        val schedule: ScheduleStatus? = null,
    ) : GraphAction

    data class CreateTrackWithEvent(val track: TrackInfo, val event: AddNode) : GraphAction

    data class AddFreeChild(val node: AddNode) : GraphAction

    data class ChangeTimelineDirection(val canvas: String, val direction: TimelineDirection) :
        GraphAction

    data class SetTrackPosition(val track: String, val position: Double) : GraphAction

    data class SetSchedule(val occurrence: String, val schedule: ScheduleStatus) : GraphAction

    data class SetFreeChildDate(val occurrence: String, val event: EventFields?) : GraphAction

    data class Resize(val id: String, val geometry: NodeGeometry) : GraphAction

    data class Relation(val id: String, val from: String, val to: String) : GraphAction

    data class RenameRelation(val edge: String, val name: String) : GraphAction

    data class ShowRelation(val relation: String, val display: Relation) : GraphAction

    data class ReconnectRelation(val display: Relation) : GraphAction

    data class ReferenceGroup(val canvas: String, val placements: Map<String, LayoutNode>) :
        GraphAction

    data class RemoveRelation(val id: String) : GraphAction

    data class Reparent(val id: String, val parent: String?) : GraphAction

    data class Collapse(val id: String, val collapsed: Boolean) : GraphAction

    data class HideEntrance(val id: String, val hidden: Boolean) : GraphAction

    data class SetEvent(val id: String, val event: EventFields, val order: String) : GraphAction

    data class SetEventDate(val id: String, val event: EventFields) : GraphAction

    data class ReorderTimelineGroup(
        val canvas: String,
        val event: EventFields,
        val occurrences: List<String>,
        val track: String? = null,
    ) : GraphAction

    data class SplitTime(val from: String, val to: String, val segment: String) : GraphAction

    data class JoinTime(val from: String, val to: String) : GraphAction

    data class Layout(val nodes: List<LayoutNode>) : GraphAction
}

sealed interface WorkspaceCommand {
    data class PrepareLinkCard(val input: String) : WorkspaceCommand

    data class PrepareVideoNote(
        val path: String,
        val uri: String,
        val startMs: Long,
        val endMs: Long?,
        val thought: String,
    ) : WorkspaceCommand

    data class PreparePaperCard(
        val paper: String,
        val page: Int,
        val name: String,
        val text: String,
        val image: String?,
        val region: PaperRegion? = null,
    ) : WorkspaceCommand

    data class Points(val action: PointAction) : WorkspaceCommand

    data class History(val redo: Boolean) : WorkspaceCommand

    data class Previews(val modules: List<String>) : WorkspaceCommand

    data class SetColor(val module: String, val color: String) : WorkspaceCommand

    data class Observe(val canvas: String?) : WorkspaceCommand

    data class Tags(val action: TagAction) : WorkspaceCommand

    data class Recycle(val action: RecycleAction) : WorkspaceCommand

    data class Load(val canvas: String?) : WorkspaceCommand

    data class Navigate(val canvas: String?) : WorkspaceCommand

    data class ShowCommittedLayout(val commit: String) : WorkspaceCommand

    data class RebindDocuments(val canvas: String?) : WorkspaceCommand

    data class Graph(
        val create: Boolean,
        val edits: List<GraphAction>,
        val geometryGraph: Boolean = false,
        val multitrackGraph: Boolean = false,
    ) : WorkspaceCommand

    data class UpgradeGeometry(val choices: Map<String, NodeGeometry>) : WorkspaceCommand

    data class UpgradeRelations(val canvas: String, val presets: Boolean = false) : WorkspaceCommand

    data class UpgradeLines(val canvas: String, val anchors: Boolean = false) : WorkspaceCommand

    data class UpgradeMultitrack(
        val canvases: Map<String, TimelineCanvasUpgradeSpec>,
        val occurrenceTracks: Map<String, String>,
    ) : WorkspaceCommand

    data class CreateModule(
        val id: String,
        val title: String,
        val color: String,
        val body: String,
    ) : WorkspaceCommand

    data class BeginEdit(val module: String) : WorkspaceCommand

    data class SaveEdit(
        val edit: String,
        val title: String,
        val color: String,
        val body: String,
        val quickSegments: List<QuickSegmentPatch>? = null,
    ) : WorkspaceCommand

    data object Recover : WorkspaceCommand

    data object ReviewGraph : WorkspaceCommand

    data object ReviewDocument : WorkspaceCommand

    data object ReviewRecycle : WorkspaceCommand

    data class ResolveRecycle(val review: String, val completeOriginal: Boolean) : WorkspaceCommand

    data class ReviewOrphans(val drafts: List<String>, val unverifiedDrafts: Boolean) :
        WorkspaceCommand

    data class CommitOrphanCleanup(
        val review: String,
        val selected: List<String>,
        val drafts: List<String>,
        val unverifiedDrafts: Boolean,
    ) : WorkspaceCommand

    data class Resolve(val review: String, val local: Boolean) : WorkspaceCommand
}

interface WorkspaceRepository {
    suspend fun attach(treeUri: String, create: Boolean)

    suspend fun execute(operation: String, view: String?, command: WorkspaceCommand): WorkspaceReply

    fun close()
}

/** Platform notifications are hints; the controller always asks Rust to reconcile facts. */
interface WorkspaceObservationRepository {
    val changes: kotlinx.coroutines.flow.Flow<Unit>
}

interface WorkspaceGrantRepository {
    suspend fun reauthorize(treeUri: String)
}

interface ConstrainedWorkspaceRepository {
    suspend fun attachExpected(treeUri: String, expectedWorkspace: String)
}
