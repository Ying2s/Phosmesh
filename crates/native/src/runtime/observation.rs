use super::*;

impl State {
    /// Notification signals never acknowledge external graph bytes as a new edit guard.
    pub(super) fn observe(
        &mut self,
        token: Option<OperationId>,
        canvas: Option<CanvasId>,
    ) -> Result<Value, NativeFailure> {
        let displayed = self.displayed(token)?;
        let fresh = self.coordinator.refresh_graph_workspace(&displayed)?;
        if displayed.session().map(|s| s.baseline()) != fresh.session().map(|s| s.baseline()) {
            return Ok(json!({"kind":"external_graph_changed"}));
        }
        let old = displayed.documents().documents();
        let new = fresh.documents().documents();
        let same = old.len() == new.len()
            && old.iter().all(|(id, entry)| {
                new.get(id).is_some_and(|now| {
                    now.path() == entry.path() && now.fingerprint() == entry.fingerprint()
                })
            });
        if same {
            return Ok(json!({"kind":"unchanged"}));
        }
        // Existing EditSession retains its common baseline independently of this projection.
        self.scene_focus(fresh, canvas, self.focus)
    }
}
