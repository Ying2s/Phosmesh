use crate::platform::CallbackResources;
use crate::{
    MAX_NATIVE_SOURCE_BYTES, MAX_NATIVE_WIRE_BYTES, NativeFailure, PlatformStorage, required_option,
};
use dian_application::*;
use dian_core::{
    CanvasId, Color, Document, Graph, GraphEdit, GraphState, ModuleId, OperationId,
    QuickSegmentPatch, WritePlan,
};
use serde::Deserialize;
use serde_json::{Value, json};
use std::sync::{Arc, Mutex};
mod recycle;
use recycle::RecycleCommand;
mod tags;
use tags::TagCommand;
mod history;
mod media;
mod observation;
mod points;
mod preview;
use history::CanvasAction;
use media::MediaCommand;

#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct Request {
    schema: u32,
    operation: OperationId,
    #[serde(deserialize_with = "required_option")]
    view: Option<OperationId>,
    command: Command,
}
#[derive(Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
enum Command {
    PrepareVideoNote {
        path: dian_core::AssetPath,
        uri: String,
        start_ms: u64,
        #[serde(deserialize_with = "required_option")]
        end_ms: Option<u64>,
        thought: String,
    },
    PreparePaperCard {
        paper: String,
        page: u32,
        name: String,
        text: String,
        image: Option<String>,
        region: Option<dian_core::PaperRegion>,
    },
    PrepareLinkCard {
        input: String,
    },
    Points(points::PointCommand),
    Media(MediaCommand),
    Observe {
        #[serde(deserialize_with = "required_option")]
        canvas: Option<CanvasId>,
    },
    Tags(TagCommand),
    Recycle(RecycleCommand),
    Load {
        #[serde(deserialize_with = "required_option")]
        canvas: Option<CanvasId>,
    },
    Navigate {
        #[serde(deserialize_with = "required_option")]
        canvas: Option<CanvasId>,
    },
    ShowCommittedLayout {
        commit: OperationId,
    },
    RebindDocuments {
        #[serde(deserialize_with = "required_option")]
        canvas: Option<CanvasId>,
    },
    Graph {
        create: bool,
        #[serde(default)]
        geometry_graph: bool,
        #[serde(default)]
        multitrack_graph: bool,
        edits: Vec<GraphEdit>,
    },
    UpgradeGeometry {
        choices: Vec<recycle::GeometryChoice>,
    },
    UpgradeMultitrack {
        canvases: Vec<recycle::CanvasTrackChoice>,
        occurrence_tracks: Vec<recycle::TrackChoice>,
    },
    UpgradeRelations {
        canvas: CanvasId,
        #[serde(default)]
        presets: bool,
    },
    UpgradeLines {
        canvas: CanvasId,
        #[serde(default)]
        anchors: bool,
    },
    CreateModule {
        module: ModuleId,
        title: String,
        color: Color,
        body: String,
    },
    BeginEdit {
        module: ModuleId,
    },
    SaveEdit {
        edit: OperationId,
        title: String,
        color: Color,
        body: String,
        #[serde(default)]
        quick_segments: Option<Vec<QuickSegmentPatch>>,
    },
    Previews {
        modules: Vec<ModuleId>,
    },
    SetColor {
        module: ModuleId,
        color: Color,
    },
    History {
        redo: bool,
    },
    Recover,
    ReviewGraph,
    ReviewDocument,
    ReviewRecycle,
    ResolveRecycle {
        review: OperationId,
        choice: RecycleChoice,
    },
    Resolve {
        review: OperationId,
        choice: Choice,
    },
}
#[derive(Deserialize)]
#[serde(rename_all = "snake_case")]
enum Choice {
    Local,
    External,
}
enum Review {
    Graph(Box<GraphConflictReview>),
    Document(Box<ConflictReview>),
    Edit(Box<EditConflictReview>),
}
struct State {
    coordinator: Coordinator<ResourceWorkspace<CallbackResources>>,
    documents: WorkspaceSnapshot,
    view: Option<(OperationId, GraphWorkspace)>,
    layout_commit: Option<LayoutCommit>,
    edit: Option<(OperationId, EditSession)>,
    prepared_draft: Option<PreparedDraft>,
    review: Option<(OperationId, Review)>,
    recycle_review: Option<(OperationId, RecycleConflictReview)>,
    canvas_deletion: Option<CanvasDeletion>,
    recycle_action: Option<(OperationId, RecycleActionReview)>,
    orphan_review: Option<(OperationId, OrphanAssetReview)>,
    trash: Option<(OperationId, TrashReview)>,
    search: Option<(OperationId, TagSearch)>,
    created: std::collections::BTreeMap<ModuleId, (OperationId, String)>,
    history: SessionHistory<CanvasAction>,
    history_guard: Option<String>,
    history_invalidated: bool,
    canvas: Option<CanvasId>,
    point: Option<points::PreparedPoint>,
    focus: Option<(dian_core::OccurrenceId, ModuleId)>,
}

struct LayoutCommit {
    view: OperationId,
    transaction: GraphTransaction,
    receipt: GraphReceipt,
}

struct PreparedDraft {
    token: OperationId,
    session: EditSession,
    payload: Value,
    accepted: bool,
    predecessor: Option<OperationId>,
}

pub struct WorkspaceRuntime {
    state: Mutex<State>,
}
#[boltffi::export]
impl WorkspaceRuntime {
    /// Encode private recovery evidence without reading or writing workspace resources.
    pub fn checkpoint_draft(
        &self,
        operation: String,
        edit: String,
        title: String,
        color: String,
        body: String,
    ) -> Result<String, NativeFailure> {
        let operation: OperationId = operation.parse()?;
        let edit: OperationId = edit.parse()?;
        let state = self.state.lock().map_err(|_| NativeFailure::Poisoned)?;
        let session = match &state.edit {
            Some((token, session)) if *token == edit => session,
            _ => return Err(NativeFailure::StaleSession),
        };
        let draft = EditDraft::new(operation, session, DraftFields { title, color, body })?;
        encode(
            json!({"schema":1,"operation":operation,"workspace":draft.workspace_id(),"source":draft.render()?}),
        )
    }

    /// Restore the original baseline; no durable document write is authorized here.
    pub fn prepare_draft_restore(
        &self,
        operation: String,
        source: String,
    ) -> Result<String, NativeFailure> {
        let operation: OperationId = operation.parse()?;
        let draft = EditDraft::parse(&source)?;
        let mut state = self.state.lock().map_err(|_| NativeFailure::Poisoned)?;
        let snapshot = state
            .view
            .as_ref()
            .ok_or(NativeFailure::StaleSession)?
            .1
            .documents()
            .clone();
        let session = state.coordinator.restore_draft(&snapshot, &draft)?;
        let (token, mut payload) = tags::editor_preview(&session, None)?;
        payload["draft_fields"] = serde_json::to_value(draft.fields())?;
        payload["workspace"] = json!(draft.workspace_id());
        payload_budget(&payload)?;
        let response =
            encode(json!({"schema":1,"operation":operation,"prepared":token,"result":payload}))?;
        let predecessor = state.edit.as_ref().map(|(token, _)| *token);
        state.prepared_draft = Some(PreparedDraft {
            token,
            session,
            payload,
            accepted: false,
            predecessor,
        });
        Ok(response)
    }

    pub fn accept_draft_restore(
        &self,
        operation: String,
        prepared: String,
    ) -> Result<String, NativeFailure> {
        let operation: OperationId = operation.parse()?;
        let token: OperationId = prepared.parse()?;
        let mut state = self.state.lock().map_err(|_| NativeFailure::Poisoned)?;
        let ready = state
            .prepared_draft
            .as_ref()
            .filter(|r| r.token == token)
            .ok_or(NativeFailure::StaleSession)?;
        if ready.accepted
            && !state
                .edit
                .as_ref()
                .is_some_and(|(current, _)| *current == token)
        {
            return Err(NativeFailure::StaleSession);
        }
        if !ready.accepted && state.edit.as_ref().map(|(token, _)| *token) != ready.predecessor {
            return Err(NativeFailure::StaleSession);
        }
        let response = encode(json!({"schema":1,"operation":operation,"result":ready.payload}))?;
        let session = ready.session.clone();
        state.edit = Some((token, session));
        state
            .prepared_draft
            .as_mut()
            .ok_or(NativeFailure::StaleSession)?
            .accepted = true;
        Ok(response)
    }

    /// Creation is explicit. An unsupported/missing manifest never becomes a new workspace.
    pub fn new(storage: Arc<dyn PlatformStorage>, create: bool) -> Result<Self, NativeFailure> {
        let io = CallbackResources::new(storage);
        let workspace = if create {
            ResourceWorkspace::create(io)?
        } else {
            ResourceWorkspace::open(io)?
        };
        Ok(build_runtime(workspace))
    }

    pub fn open_expected(
        storage: Arc<dyn PlatformStorage>,
        expected_workspace: String,
    ) -> Result<Self, NativeFailure> {
        let expected: dian_core::WorkspaceId = expected_workspace
            .parse()
            .map_err(|_| NativeFailure::Input("invalid expected workspace identity".into()))?;
        let workspace =
            ResourceWorkspace::open_expected(CallbackResources::new(storage), expected)?;
        Ok(build_runtime(workspace))
    }
    pub fn execute(&self, request: String) -> Result<String, NativeFailure> {
        if request.len() > MAX_NATIVE_SOURCE_BYTES {
            return Err(NativeFailure::Input(
                "native command byte limit exceeded".into(),
            ));
        }
        let request: Request = serde_json::from_str(&request)?;
        if request.schema != 1 {
            return Err(NativeFailure::Input(format!(
                "unsupported native command schema {}",
                request.schema
            )));
        }
        let operation = request.operation;
        let mut state = self.state.lock().map_err(|_| NativeFailure::Poisoned)?;
        let payload = state.execute(request)?;
        encode(json!({"schema":1,"operation":operation,"result":payload}))
    }
    pub fn workspace_identity(&self) -> Result<String, NativeFailure> {
        Ok(self
            .state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .coordinator
            .workspace_id()
            .to_string())
    }
    pub fn publish_media(&self, request: String, bytes: Vec<u8>) -> Result<String, NativeFailure> {
        self.state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .publish_media(request, bytes)
    }
    pub fn publish_video_link(
        &self,
        request: String,
        poster_bytes: Vec<u8>,
    ) -> Result<String, NativeFailure> {
        self.state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .publish_video_link(request, poster_bytes)
    }
    pub fn rebind_video_link(
        &self,
        request: String,
        poster_bytes: Vec<u8>,
    ) -> Result<String, NativeFailure> {
        self.state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .rebind_video_link(request, poster_bytes)
    }
    pub fn read_media_descriptor(&self, asset_path: String) -> Result<String, NativeFailure> {
        self.state
            .lock()
            .map_err(|_| NativeFailure::Poisoned)?
            .read_media_descriptor(asset_path)
    }
}
pub(crate) fn encode(value: Value) -> Result<String, NativeFailure> {
    let source = serde_json::to_string(&value)?;
    if source.len() > MAX_NATIVE_WIRE_BYTES {
        return Err(NativeFailure::Input(
            "native response wire limit exceeded".into(),
        ));
    }
    Ok(source)
}
fn payload_budget(value: &Value) -> Result<(), NativeFailure> {
    if serde_json::to_vec(value)?.len() > MAX_NATIVE_WIRE_BYTES - 256 {
        return Err(NativeFailure::Input(
            "native payload exceeds the response budget".into(),
        ));
    }
    Ok(())
}
fn journal_budget(source: &str) -> Result<(), NativeFailure> {
    if source.len() > MAX_NATIVE_SOURCE_BYTES {
        return Err(NativeFailure::Input(
            "transaction exceeds the native recovery source limit".into(),
        ));
    }
    Ok(())
}
fn graph_result(outcome: GraphOutcome) -> Value {
    match outcome {
        GraphOutcome::Committed(r) => {
            json!({"kind":"committed","target":"graph","operation":r.operation(),"fingerprint":r.fingerprint(),"replayed":r.replayed()})
        }
        GraphOutcome::Conflict { transaction, .. } => {
            json!({"kind":"pending_conflict","target":"graph","operation":transaction.plan().operation()})
        }
    }
}
fn document_result(outcome: Outcome) -> Value {
    match outcome {
        Outcome::Committed(r) => {
            json!({"kind":"committed","target":"document","operation":r.operation(),"module":r.module(),"fingerprint":r.fingerprint(),"replayed":r.replayed()})
        }
        Outcome::Conflict { transaction, .. } => {
            json!({"kind":"pending_conflict","target":"document","operation":transaction.plan().operation()})
        }
    }
}
fn recycle_result(outcome: RecycleOutcome) -> Value {
    match outcome {
        RecycleOutcome::Committed(r) => {
            json!({"kind":"committed","target":"recycle","operation":r.operation(),"fingerprint":r.fingerprint(),"replayed":r.replayed()})
        }
        RecycleOutcome::Conflict { transaction, .. } => {
            json!({"kind":"pending_conflict","target":"recycle","operation":transaction.operation()})
        }
    }
}
fn recycle_choice_error(review: &RecycleConflictReview, choice: RecycleChoice) -> Option<String> {
    let prepare = || -> Result<(), NativeFailure> {
        let tx = review.prepare(OperationId::new(), choice)?;
        journal_budget(&tx.render_journal()?)
    };
    prepare().err().map(|e| e.to_string())
}
fn graph_summary(source: Option<&str>) -> Value {
    match source {
        None => json!({"kind":"deleted"}),
        Some(s) => match GraphState::parse(s) {
            Ok(state) => {
                json!({"kind":"valid","canvases":state.graph().canvases.len(),"occurrences":state.graph().occurrences.len()})
            }
            Err(error) => json!({"kind":"invalid","message":error.to_string()}),
        },
    }
}
impl State {
    fn displayed(&self, token: Option<OperationId>) -> Result<GraphWorkspace, NativeFailure> {
        match &self.view {
            Some((id, view)) if Some(*id) == token => Ok(view.clone()),
            _ => Err(NativeFailure::StaleSession),
        }
    }
    fn scene(
        &mut self,
        view: GraphWorkspace,
        canvas: Option<CanvasId>,
    ) -> Result<Value, NativeFailure> {
        self.scene_focus(view, canvas, None)
    }
    fn scene_focus(
        &mut self,
        view: GraphWorkspace,
        canvas: Option<CanvasId>,
        focus: Option<(dian_core::OccurrenceId, ModuleId)>,
    ) -> Result<Value, NativeFailure> {
        let canvas_view = if let Some((id, module)) = focus {
            Some(
                view.session()
                    .ok_or(ProtocolError::MissingGraph)?
                    .state()
                    .focused_view(id, module)?,
            )
        } else {
            canvas
                .map(|id| {
                    view.session()
                        .ok_or(ProtocolError::MissingGraph)?
                        .state()
                        .canvas_view(id)
                        .map_err(ProtocolError::from)
                })
                .transpose()?
        };
        if let Some(session) = view.session() {
            self.check_history_guard(session.baseline());
        }
        self.check_history_documents(&view);
        let token = OperationId::new();
        let modules:Vec<_>=view.documents().documents().iter().map(|(id,entry)|json!({"id":id,"title":entry.document().front.dian.title,"color":entry.document().front.dian.color,"path":entry.path().as_str()})).collect();
        let mut payload = json!({"kind":"scene","view":token,"workspace":self.coordinator.workspace_id(),
            "graph":view.session().map(|s|s.state().graph()),"canvas_view":canvas_view,"modules":modules,
            "missing_modules":view.missing_modules(),"unreferenced_modules":view.unreferenced_modules(),"temporary_focus":focus.map(|(id,_)|id)});
        if let Some(canvas_view) = &canvas_view {
            for (index, node) in canvas_view.nodes.iter().enumerate() {
                // Preserve the full u64 ordering key across Android's signed JSON numbers.
                payload["canvas_view"]["nodes"][index]["occurrence"]["order"] =
                    json!(node.occurrence.order.to_string());
            }
        }
        payload["history"] = self.history_payload();
        payload["unsupported_coordinates"] = json!(
            view.session()
                .iter()
                .flat_map(|s| s.state().graph().occurrences.values())
                .filter(|n| n.x.abs() > dian_core::MAX_NODE_COORDINATE
                    || n.y.abs() > dian_core::MAX_NODE_COORDINATE)
                .map(|n| n.id)
                .collect::<Vec<_>>()
        );
        let modules = canvas_view
            .iter()
            .flat_map(|v| v.nodes.iter().map(|n| n.occurrence.module));
        payload["previews"] = preview::previews(&view, modules)?;
        // Do not invalidate the caller's old display token on serialization/budget failure.
        payload_budget(&payload)?;
        self.history_invalidated = false;
        self.observe_point_document(&view);
        self.created.retain(|module, (_, source)| {
            view.documents()
                .get(*module)
                .is_none_or(|doc| doc.source() == source)
        });
        self.documents = view.documents().clone();
        self.view = Some((token, view));
        self.canvas = canvas;
        self.focus = focus;
        self.canvas_deletion = None;
        self.recycle_action = None;
        Ok(payload)
    }
    fn commit_graph(&mut self, tx: GraphTransaction) -> Result<Value, NativeFailure> {
        self.commit_graph_outcome(&tx).map(graph_result)
    }
    fn commit_graph_outcome(
        &mut self,
        tx: &GraphTransaction,
    ) -> Result<GraphOutcome, NativeFailure> {
        journal_budget(&tx.render_journal()?)?;
        let after = GraphState::parse(tx.plan().proposed())?;
        let before = Some(match tx.plan().baseline() {
            Some(source) => GraphState::parse(source)?,
            None => GraphState::new(empty_graph(after.graph().schema))?,
        });
        if let Some(source) = tx.plan().baseline() {
            self.check_history_guard(source);
        }
        let delta = before
            .as_ref()
            .map(|old| dian_core::GraphDelta::between(old, &after))
            .transpose();
        let result = match self.coordinator.commit_graph(tx) {
            Ok(result) => result,
            Err(error) => {
                self.clear_history(false);
                return Err(error.into());
            }
        };
        if matches!(&result, GraphOutcome::Committed(receipt) if !receipt.replayed()) {
            if let Ok(Some(delta)) = delta {
                if !delta.is_empty() {
                    let bytes = delta.evidence_bytes()?;
                    let action = match delta.single_added_occurrence() {
                        Some((id, companion)) => CanvasAction::Recycle {
                            archive: tx.plan().operation(),
                            target: dian_core::RecycleTarget::Point(id),
                            removal: false,
                            companion: (!companion.is_empty()).then_some(companion),
                        },
                        None => CanvasAction::Graph(delta),
                    };
                    self.history.record(action, self.canvas, bytes);
                    self.history_invalidated = false;
                }
            } else {
                self.clear_history(false);
            }
            self.history_guard = Some(tx.plan().proposed().into());
        } else {
            self.clear_history(false);
        }
        Ok(result)
    }
    fn commit_document(&mut self, tx: Transaction) -> Result<Value, NativeFailure> {
        journal_budget(&tx.render_journal()?)?;
        let mut color_changed = None;
        if let Some(baseline) = tx.plan().baseline() {
            let before_doc = Document::parse(baseline)?;
            let after_doc = Document::parse(tx.plan().proposed())?;
            let module = after_doc.id();
            self.retire_point_creation(module);
            self.created.remove(&module);
            if before_doc.front.dian.color != after_doc.front.dian.color {
                color_changed = Some(module);
            }
        }
        let outcome = self.coordinator.commit(&tx)?;
        if let Some(module) = color_changed
            && matches!(&outcome, Outcome::Committed(_))
            && self.history.iter_undo().chain(self.history.iter_redo()).any(|entry| {
                matches!(&entry.action, CanvasAction::Color { module: target, .. } if *target == module)
            })
        {
            self.clear_history(false);
        }
        Ok(document_result(outcome))
    }
    fn review_payload(&mut self, review: Review) -> Result<Value, NativeFailure> {
        let token = OperationId::new();
        let (target, baseline, local, external) = match &review {
            Review::Graph(r) => (
                "graph",
                r.transaction().plan().baseline(),
                r.transaction().plan().proposed(),
                r.observed(),
            ),
            Review::Document(r) => (
                "document",
                r.transaction().plan().baseline(),
                r.transaction().plan().proposed(),
                r.observed(),
            ),
            Review::Edit(r) => (
                "edit",
                Some(r.session().baseline()),
                r.local(),
                r.observed(),
            ),
        };
        let mut payload = json!({"kind":"conflict_review","target":target,"review":token,"baseline":baseline,"local":local,"external":external});
        if target == "graph" {
            payload["local_summary"] = graph_summary(Some(local));
            payload["external_summary"] = graph_summary(external);
        }
        payload_budget(&payload)?;
        self.review = Some((token, review));
        self.recycle_review = None;
        Ok(payload)
    }
    fn recycle_review_payload(
        &mut self,
        review: RecycleConflictReview,
    ) -> Result<Value, NativeFailure> {
        let token = OperationId::new();
        let resources: Vec<_> = review.resources().iter().map(|r| json!({
            "path":r.resource.path(),"before":r.expected,"after":r.proposed,"observed":r.observed,
        })).collect();
        let payload = json!({"kind":"recycle_review","review":token,"restoration":review.transaction().is_restoration(),
            "resources":resources,"complete_error":recycle_choice_error(&review, RecycleChoice::CompleteOriginal),
            "restore_error":recycle_choice_error(&review, RecycleChoice::RestoreBefore)});
        payload_budget(&payload)?;
        self.recycle_review = Some((token, review));
        self.review = None;
        Ok(payload)
    }
    fn execute(&mut self, request: Request) -> Result<Value, NativeFailure> {
        let operation = request.operation;
        // The committed layout projection is valid only for the next command.
        let layout_commit = self.layout_commit.take();
        match request.command {
            Command::Previews { modules } => {
                let view = self.displayed(request.view)?;
                if modules.len() > 512 {
                    return Err(NativeFailure::Input(
                        "preview batch exceeds 512 modules".into(),
                    ));
                }
                let mut payload = preview::previews(&view, modules)?;
                payload["kind"] = json!("previews");
                Ok(payload)
            }
            Command::SetColor { module, color } => {
                let view = self.displayed(request.view)?;
                let doc = view
                    .documents()
                    .get(module)
                    .ok_or(ProtocolError::MissingModule(module))?;
                let before = doc.document().front.dian.color.clone();
                let proposed = Document::edit_source(
                    doc.source(),
                    doc.document().front.dian.title.clone(),
                    color.clone(),
                    doc.document().body.clone(),
                )?;
                let tx = Transaction::new(
                    self.coordinator.workspace_id(),
                    doc.path().clone(),
                    WritePlan::new(operation, Some(doc.source().into()), proposed)?,
                );
                journal_budget(&tx.render_journal()?)?;
                self.created.remove(&module);
                self.retire_point_creation(module);
                let result = match self.coordinator.commit(&tx) {
                    Ok(result) => result,
                    Err(error) => {
                        self.clear_history(false);
                        return Err(error.into());
                    }
                };
                if matches!(&result, Outcome::Committed(receipt) if !receipt.replayed())
                    && before != color
                {
                    self.history_guard = view.session().map(|s| s.baseline().to_owned());
                    self.history.record(
                        CanvasAction::Color {
                            module,
                            before,
                            after: color,
                        },
                        self.canvas,
                        256,
                    );
                    self.history_invalidated = false;
                } else if !matches!(&result, Outcome::Committed(_)) {
                    self.clear_history(false);
                }
                Ok(document_result(result))
            }
            Command::PrepareVideoNote {
                path,
                uri,
                start_ms,
                end_ms,
                thought,
            } => {
                self.displayed(request.view)?;
                let descriptor = self.coordinator.read_video_descriptor(&path)?;
                let (title, body) =
                    dian_core::video_note(&path, &descriptor, &uri, start_ms, end_ms, &thought)?;
                Ok(json!({"kind":"link_card","title":title,"body":body}))
            }
            Command::PreparePaperCard {
                paper,
                page,
                name,
                text,
                image,
                region,
            } => {
                self.displayed(request.view)?;
                let body = dian_core::paper_card_body(
                    &paper,
                    page,
                    &name,
                    &text,
                    image.as_deref(),
                    region,
                )?;
                let title = if text.is_empty() && image.is_none() {
                    name
                } else {
                    format!("{name} · 第 {page} 页")
                };
                Ok(json!({"kind":"link_card","title":title,"body":body}))
            }
            Command::PrepareLinkCard { input } => {
                self.displayed(request.view)?;
                let (title, body) = dian_core::prepare_link_card(&input)?;
                Ok(json!({"kind":"link_card","title":title,"body":body}))
            }
            Command::Points(command) => self.execute_points(operation, request.view, command),
            Command::Media(command) => self.execute_media(command),
            Command::History { redo } => self.history_command(operation, request.view, redo),
            Command::Observe { canvas } => self.observe(request.view, canvas),
            Command::Tags(command) => self.execute_tags(operation, request.view, command),
            Command::Recycle(command) => {
                self.execute_recycle_action(operation, request.view, command)
            }
            Command::Navigate { canvas } => {
                let view = self.displayed(request.view)?;
                self.coordinator.ensure_no_pending()?;
                self.scene(view, canvas)
            }
            Command::ShowCommittedLayout { commit } => {
                let view = self.displayed(request.view)?;
                let proof = layout_commit
                    .filter(|proof| {
                        request.view == Some(proof.view) && proof.receipt.operation() == commit
                    })
                    .ok_or(NativeFailure::StaleSession)?;
                let view = self.coordinator.load_committed_graph(
                    &view,
                    &proof.transaction,
                    &proof.receipt,
                )?;
                self.scene(view, self.canvas)
            }
            Command::Load { canvas } => {
                let view = match &self.view {
                    Some((_, previous)) => self.coordinator.refresh_graph_workspace(previous)?,
                    None => self.coordinator.load_graph_workspace(&self.documents)?,
                };
                self.scene(view, canvas)
            }
            Command::RebindDocuments { canvas } => {
                let view = self.displayed(request.view)?;
                let snapshot = match self.coordinator.scan(view.documents())? {
                    ScanResult::Published { snapshot, .. } => snapshot,
                    ScanResult::Rejected { issues, .. } => {
                        return Err(NativeFailure::Protocol(format!(
                            "document scan rejected: {issues:?}"
                        )));
                    }
                };
                self.scene(view.with_documents(snapshot)?, canvas)
            }
            Command::Graph {
                create,
                geometry_graph,
                multitrack_graph,
                edits,
            } => {
                if geometry_graph && multitrack_graph {
                    return Err(NativeFailure::Input(
                        "choose at most one graph creation schema".into(),
                    ));
                }
                if (geometry_graph || multitrack_graph) && !create {
                    return Err(NativeFailure::Input(
                        "schema creation flags require a new graph".into(),
                    ));
                }
                let view = self.displayed(request.view)?;
                let layout_only =
                    !create && matches!(edits.as_slice(), [GraphEdit::UpdateLayout(_)]);
                if edits.iter().any(|edit| matches!(edit, GraphEdit::Line(line) if Some(line.canvas()) != self.canvas)) {
                    return Err(NativeFailure::StaleSession);
                }
                for edit in &edits {
                    let graph = view.session().map(|s| s.state().graph());
                    let canvas = match edit {
                        GraphEdit::ReferenceGroup { canvas, placements } => {
                            if placements.len() > 4096 {
                                return Err(NativeFailure::Input(
                                    "group reference limit exceeded".into(),
                                ));
                            }
                            Some(*canvas)
                        }
                        GraphEdit::RenameRelation { edge, .. } => graph
                            .and_then(|g| {
                                g.relationships
                                    .get(edge)
                                    .and_then(|e| g.occurrences.get(&e.from))
                            })
                            .map(|n| n.canvas),
                        GraphEdit::AddSemanticRelation { display, .. }
                        | GraphEdit::ShowRelation { display, .. }
                        | GraphEdit::ReconnectRelation(display) => graph
                            .and_then(|g| g.occurrences.get(&display.from))
                            .map(|n| n.canvas),
                        _ => continue,
                    };
                    if canvas.is_none() || canvas != self.canvas {
                        return Err(NativeFailure::StaleSession);
                    }
                }
                if edits.len() > 256
                    || edits
                        .iter()
                        .any(|e| matches!(e,GraphEdit::UpdateLayout(nodes) if nodes.len()>4096))
                {
                    return Err(NativeFailure::Input(
                        "native graph edit count limit exceeded".into(),
                    ));
                }
                let tx = if create {
                    let mut state = if multitrack_graph {
                        GraphState::new(empty_graph(dian_core::MULTITRACK_GRAPH_SCHEMA))?
                    } else {
                        GraphState::new(Graph::default())?
                    };
                    if geometry_graph {
                        state = state.with_geometry(&Default::default())?;
                    }
                    for edit in edits {
                        state = state.apply(edit)?;
                    }
                    view.prepare_create(operation, &state)?
                } else {
                    view.prepare(operation, edits)?
                };
                let result = self.commit_graph_outcome(&tx)?;
                if layout_only
                    && let Some(view) = request.view
                    && let GraphOutcome::Committed(receipt) = &result
                    && !receipt.replayed()
                {
                    self.layout_commit = Some(LayoutCommit {
                        view,
                        transaction: tx,
                        receipt: receipt.clone(),
                    });
                }
                Ok(graph_result(result))
            }
            Command::UpgradeGeometry { choices } => {
                let view = self.displayed(request.view)?;
                let sizes = recycle::checked_geometry(choices)?;
                let session = view.session().ok_or(ProtocolError::MissingGraph)?;
                let tx = session.prepare_geometry_upgrade(operation, &sizes)?;
                self.commit_graph(tx)
            }
            Command::UpgradeMultitrack {
                canvases,
                occurrence_tracks,
            } => {
                let view = self.displayed(request.view)?;
                let canvas_upgrades = recycle::checked_canvas_tracks(canvases)?;
                let tracks = recycle::checked_tracks(occurrence_tracks)?;
                let session = view.session().ok_or(ProtocolError::MissingGraph)?;
                let tx =
                    session.prepare_multitrack_upgrade(operation, &canvas_upgrades, &tracks)?;
                self.commit_graph(tx)
            }
            upgrade @ (Command::UpgradeLines { canvas, .. }
            | Command::UpgradeRelations { canvas, .. }) => {
                let view = self.displayed(request.view)?;
                if self.canvas != Some(canvas) {
                    return Err(NativeFailure::StaleSession);
                }
                let session = view.session().ok_or(ProtocolError::MissingGraph)?;
                let transaction = match upgrade {
                    Command::UpgradeRelations { presets: true, .. } => {
                        session.prepare_preset_upgrade(operation)?
                    }
                    Command::UpgradeRelations { .. } => {
                        session.prepare_relation_upgrade(operation)?
                    }
                    Command::UpgradeLines { anchors: true, .. } => {
                        session.prepare_anchor_upgrade(operation)?
                    }
                    _ => session.prepare_line_upgrade(operation)?,
                };
                let guard = transaction.plan().proposed().to_owned();
                let reply = self.commit_graph(transaction)?;
                if reply["kind"] != "committed" {
                    return Ok(reply);
                }
                let upgraded = self.coordinator.load_graph_workspace(&self.documents)?;
                if upgraded.session().map(GraphSession::baseline) != Some(guard.as_str()) {
                    return Err(NativeFailure::StaleSession);
                }
                self.scene(upgraded, Some(canvas))
            }
            Command::CreateModule {
                module,
                title,
                color,
                body,
            } => {
                let new_module = self
                    .displayed(request.view)?
                    .documents()
                    .get(module)
                    .is_none();
                let mut doc = Document::new(title, color);
                doc.front.dian.id = module;
                doc.body = body;
                let source = doc.render()?;
                drop(Document::parse(&source)?.links()?);
                let point_creation = self.point_document_attempt(module, operation, &source)?;
                let tx = Transaction::new(
                    self.coordinator.workspace_id(),
                    DocumentPath::new(&format!("{module}.md"))?,
                    WritePlan::new(operation, None, source)?,
                );
                let empty = doc.front.dian.title.is_empty() && doc.body.is_empty();
                let result = self.commit_document(tx)?;
                if empty
                    && result["kind"] == "committed"
                    && ((result["replayed"] == false && new_module) || point_creation)
                {
                    self.created.insert(module, (operation, doc.render()?));
                }
                Ok(result)
            }
            Command::BeginEdit { module } => {
                let view = self.displayed(request.view)?;
                let session = self
                    .coordinator
                    .begin_module_edit(view.documents(), module)?;
                self.editor_payload(session, None)
            }
            Command::SaveEdit {
                edit,
                title,
                color,
                body,
                quick_segments,
            } => {
                let session = match &self.edit {
                    Some((token, session)) if *token == edit => session.clone(),
                    _ => return Err(NativeFailure::StaleSession),
                };
                let local = if let Some(patches) = quick_segments {
                    let candidate =
                        Document::edit_quick_segments(session.baseline(), title, color, &patches)?;
                    if Document::parse(&candidate)?.body != body {
                        return Err(NativeFailure::Input(
                            "quick edit segments do not match draft body".into(),
                        ));
                    }
                    candidate
                } else {
                    Document::edit_source(session.baseline(), title, color, body)?
                };
                self.commit_edit_source(&session, operation, &local)
            }
            Command::Recover => match self.coordinator.recover_any() {
                Ok(None) => Ok(json!({"kind":"no_pending"})),
                Ok(Some(outcome)) => {
                    self.clear_history(false);
                    Ok(match outcome {
                        RecoveryOutcome::CanvasDeleted(operation) => {
                            json!({"kind":"committed","target":"canvas_deletion","operation":operation,"replayed":true})
                        }
                        RecoveryOutcome::Graph(outcome) => graph_result(outcome),
                        RecoveryOutcome::Document(outcome) => document_result(outcome),
                        RecoveryOutcome::Recycle(outcome) => recycle_result(outcome),
                    })
                }
                Err(error) => {
                    self.clear_history(false);
                    Err(error.into())
                }
            },
            Command::ReviewGraph => {
                let review = self.coordinator.review_graph_conflict()?;
                self.review_payload(Review::Graph(Box::new(review)))
            }
            Command::ReviewDocument => {
                let review = self.coordinator.review_conflict()?;
                self.review_payload(Review::Document(Box::new(review)))
            }
            Command::ReviewRecycle => {
                let review = self.coordinator.review_recycle_conflict()?;
                self.recycle_review_payload(review)
            }
            Command::ResolveRecycle { review, choice } => {
                let reviewed = match &self.recycle_review {
                    Some((token, value)) if *token == review => value,
                    _ => return Err(NativeFailure::StaleSession),
                };
                let tx = reviewed.prepare(operation, choice)?;
                journal_budget(&tx.render_journal()?)?;
                self.clear_history(false);
                Ok(recycle_result(self.coordinator.commit_recycle(&tx)?))
            }
            Command::Resolve { review, choice } => {
                let review = match &self.review {
                    Some((id, review_value)) if *id == review => review_value,
                    _ => return Err(NativeFailure::StaleSession),
                };
                let source = match (review, choice) {
                    (Review::Graph(r), Choice::Local) => {
                        r.transaction().plan().proposed().to_owned()
                    }
                    (Review::Document(r), Choice::Local) => {
                        r.transaction().plan().proposed().to_owned()
                    }
                    (Review::Edit(r), Choice::Local) => r.local().to_owned(),
                    (Review::Graph(r), Choice::External) => r
                        .observed()
                        .ok_or_else(|| {
                            NativeFailure::Input(
                                "external graph was deleted; restore local content explicitly"
                                    .into(),
                            )
                        })?
                        .to_owned(),
                    (Review::Document(r), Choice::External) => r
                        .observed()
                        .ok_or_else(|| {
                            NativeFailure::Input(
                                "external document was deleted; restore local content explicitly"
                                    .into(),
                            )
                        })?
                        .to_owned(),
                    (Review::Edit(r), Choice::External) => r
                        .observed()
                        .ok_or_else(|| {
                            NativeFailure::Input(
                                "external document was deleted; restore local content explicitly"
                                    .into(),
                            )
                        })?
                        .to_owned(),
                };
                match review {
                    Review::Graph(r) => {
                        let tx = r.prepare(operation, source)?;
                        self.commit_graph(tx)
                    }
                    Review::Document(r) => {
                        let tx = r.prepare(operation, source)?;
                        self.commit_document(tx)
                    }
                    Review::Edit(r) => {
                        let tx = r.prepare(operation, source)?;
                        self.commit_document(tx)
                    }
                }
            }
        }
    }
}

fn build_runtime(workspace: ResourceWorkspace<CallbackResources>) -> WorkspaceRuntime {
    let documents = WorkspaceSnapshot::empty(workspace.workspace_id());
    WorkspaceRuntime {
        state: Mutex::new(State {
            coordinator: Coordinator::new(workspace),
            documents,
            view: None,
            layout_commit: None,
            edit: None,
            prepared_draft: None,
            review: None,
            recycle_review: None,
            canvas_deletion: None,
            recycle_action: None,
            orphan_review: None,
            trash: None,
            search: None,
            created: Default::default(),
            history: SessionHistory::default(),
            history_guard: None,
            history_invalidated: false,
            canvas: None,
            point: None,
            focus: None,
        }),
    }
}

#[boltffi::export]
pub fn verify_expected_workspace(
    storage: Arc<dyn PlatformStorage>,
    expected_workspace: String,
) -> Result<(), NativeFailure> {
    let expected: dian_core::WorkspaceId = expected_workspace
        .parse()
        .map_err(|_| NativeFailure::Input("invalid expected workspace identity".into()))?;
    ResourceWorkspace::verify_expected(CallbackResources::new(storage), expected)?;
    Ok(())
}

fn empty_graph(schema: u32) -> Graph {
    Graph {
        schema,
        ..Graph::default()
    }
}
