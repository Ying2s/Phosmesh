use super::*;
use dian_core::{GraphDelta, GraphWritePlan};
#[derive(Clone)]
pub(super) enum CanvasAction {
    Graph(GraphDelta),
    Color {
        module: ModuleId,
        before: Color,
        after: Color,
    },
    Recycle {
        archive: OperationId,
        target: dian_core::RecycleTarget,
        removal: bool,
        companion: Option<GraphDelta>,
    },
}
impl State {
    pub(super) fn history_payload(&self) -> Value {
        let (undo, redo, truncated) = self.history.counts();
        json!({"undo":undo,"redo":redo,"truncated":truncated,"invalidated":self.history_invalidated})
    }
    pub(super) fn clear_history(&mut self, external: bool) {
        let (undo, redo, _) = self.history.counts();
        if external && (undo > 0 || redo > 0) {
            self.history_invalidated = true;
        }
        self.history.clear();
        self.history_guard = None;
    }
    pub(super) fn check_history_documents(&mut self, view: &GraphWorkspace) {
        if !self.history_color_valid(view) {
            self.clear_history(true);
        }
    }
    fn history_color_valid(&self, view: &GraphWorkspace) -> bool {
        let mut expected = std::collections::BTreeMap::<ModuleId, Color>::new();
        for entry in self.history.iter_undo() {
            if let CanvasAction::Color {
                module,
                before,
                after,
            } = &entry.action
            {
                let current = expected.get(module).or_else(|| {
                    view.documents()
                        .get(*module)
                        .map(|d| &d.document().front.dian.color)
                });
                if current != Some(after) {
                    return false;
                }
                expected.insert(*module, before.clone());
            }
        }
        let mut redo_expected = std::collections::BTreeMap::<ModuleId, Color>::new();
        for entry in self.history.iter_redo() {
            if let CanvasAction::Color {
                module,
                before,
                after,
            } = &entry.action
            {
                let current = redo_expected.get(module).or_else(|| {
                    view.documents()
                        .get(*module)
                        .map(|d| &d.document().front.dian.color)
                });
                if current != Some(before) {
                    return false;
                }
                redo_expected.insert(*module, after.clone());
            }
        }
        true
    }
    pub(super) fn history_command(
        &mut self,
        operation: OperationId,
        token: Option<OperationId>,
        redo: bool,
    ) -> Result<Value, NativeFailure> {
        let view = self.displayed(token)?;
        let session = view.session().ok_or(ProtocolError::MissingGraph)?;
        self.check_history_guard(session.baseline());
        self.check_history_documents(&view);
        let entry = self
            .history
            .peek(redo)
            .cloned()
            .ok_or_else(|| NativeFailure::Input("没有可用历史；外部修改后需刷新".into()))?;
        let payload = match self.run_history_entry(operation, &view, session, &entry.action, redo) {
            Ok(payload) => payload,
            Err(error) => {
                self.clear_history(false);
                return Err(error);
            }
        };
        if payload["kind"] == "committed" && payload["replayed"] == false {
            self.history.acknowledge(redo)?;
            self.history_invalidated = false;
        } else {
            self.clear_history(false);
        }
        Ok(
            json!({"kind":"history_result","result":payload,"canvas":entry.canvas,"history":self.history_payload()}),
        )
    }
    fn run_history_entry(
        &mut self,
        operation: OperationId,
        view: &GraphWorkspace,
        session: &GraphSession,
        action: &CanvasAction,
        redo: bool,
    ) -> Result<Value, NativeFailure> {
        match action {
            CanvasAction::Graph(delta) => {
                let state = delta.apply(session.state(), !redo)?;
                let tx = GraphTransaction::new(
                    self.coordinator.workspace_id(),
                    GraphWritePlan::new(
                        operation,
                        Some(session.baseline().into()),
                        state.render()?,
                    )?,
                );
                journal_budget(&tx.render_journal()?)?;
                let result = self.coordinator.commit_graph(&tx)?;
                if matches!(result, GraphOutcome::Committed(_)) {
                    self.history_guard = Some(tx.plan().proposed().into());
                }
                Ok(graph_result(result))
            }
            CanvasAction::Color {
                module,
                before,
                after,
            } => {
                let (expected, color) = if redo {
                    (before, after)
                } else {
                    (after, before)
                };
                let doc = view
                    .documents()
                    .get(*module)
                    .ok_or(ProtocolError::MissingModule(*module))?;
                if &doc.document().front.dian.color != expected {
                    return Err(NativeFailure::Input("颜色已改变，请刷新历史".into()));
                }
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
                Ok(document_result(self.coordinator.commit(&tx)?))
            }
            CanvasAction::Recycle {
                archive,
                target,
                removal,
                companion,
            } => {
                let remove = if redo { *removal } else { !*removal };
                let tx = if remove {
                    self.removal_review(view, target.clone())?
                        .prepare(operation)?
                } else {
                    self.coordinator
                        .review_trash_entry(*archive)?
                        .restoration(view, *archive, Default::default(), None)?
                        .prepare(operation)?
                };
                if redo && tx.is_restoration() {
                    super::recycle::preflight_explicit_recycle_action(view, &tx)?;
                } else {
                    super::recycle::preflight_recycle_action(view, &tx)?;
                }
                let effects = tx.effects()?;
                let graph = effects
                    .iter()
                    .find(|e| *e.resource() == RecycleResource::Graph)
                    .and_then(|e| e.proposed())
                    .map(str::to_owned);
                let result = self.coordinator.commit_recycle(&tx)?;
                let payload = recycle_result(result);
                if payload["kind"] != "committed" || payload["replayed"] == true {
                    return Ok(payload);
                }
                self.history_guard = graph;
                // Redo removal creates a new archive; the next undo must restore that receipt.
                if remove {
                    self.history_replace_archive(
                        redo,
                        tx.archive()?.operation(),
                        tx.archive()?.plan().target(),
                    );
                }
                if let Some(delta) = companion {
                    let fresh_session = self
                        .coordinator
                        .load_graph()?
                        .ok_or(ProtocolError::MissingGraph)?;
                    let next_state = delta.apply(fresh_session.state(), !redo)?;
                    let companion_tx = GraphTransaction::new(
                        self.coordinator.workspace_id(),
                        GraphWritePlan::new(
                            OperationId::new(),
                            Some(fresh_session.baseline().into()),
                            next_state.render()?,
                        )?,
                    );
                    journal_budget(&companion_tx.render_journal()?)?;
                    let outcome = self.coordinator.commit_graph(&companion_tx)?;
                    if matches!(outcome, GraphOutcome::Committed(_)) {
                        self.history_guard = Some(companion_tx.plan().proposed().into());
                    } else {
                        return Ok(graph_result(outcome));
                    }
                }
                Ok(payload)
            }
        }
    }
    fn history_replace_archive(
        &mut self,
        redo: bool,
        archive: OperationId,
        target: dian_core::RecycleTarget,
    ) {
        if let Some(item) = self.history.peek_mut(redo)
            && let CanvasAction::Recycle {
                archive: old,
                target: old_target,
                ..
            } = &mut item.action
        {
            *old = archive;
            *old_target = target;
        }
    }
    pub(super) fn check_history_guard(&mut self, baseline: &str) {
        if self.history_guard.as_deref().is_some_and(|v| v != baseline) {
            self.clear_history(true);
        }
    }
}
