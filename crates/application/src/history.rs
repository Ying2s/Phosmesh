//! Workspace-session history. Call acknowledge only after a durable receipt; failures never advance it.
use dian_core::{Error, GraphDelta, Result};
use std::collections::VecDeque;
pub const MAX_HISTORY_STEPS: usize = 100;
pub const MAX_HISTORY_BYTES: usize = 32 * 1024 * 1024;
#[derive(Clone, Debug)]
pub struct HistoryEntry<T> {
    pub action: T,
    pub canvas: Option<dian_core::CanvasId>,
    bytes: usize,
}
#[derive(Clone, Debug)]
pub struct SessionHistory<T> {
    undo: VecDeque<HistoryEntry<T>>,
    redo: VecDeque<HistoryEntry<T>>,
    bytes: usize,
    truncated: bool,
}
impl<T> Default for SessionHistory<T> {
    fn default() -> Self {
        Self {
            undo: VecDeque::new(),
            redo: VecDeque::new(),
            bytes: 0,
            truncated: false,
        }
    }
}
impl<T> SessionHistory<T> {
    pub fn clear(&mut self) {
        *self = Self::default();
    }
    pub fn counts(&self) -> (usize, usize, bool) {
        (self.undo.len(), self.redo.len(), self.truncated)
    }
    pub fn peek_mut(&mut self, redo: bool) -> Option<&mut HistoryEntry<T>> {
        if redo {
            self.redo.back_mut()
        } else {
            self.undo.back_mut()
        }
    }
    pub fn peek(&self, redo: bool) -> Option<&HistoryEntry<T>> {
        if redo {
            self.redo.back()
        } else {
            self.undo.back()
        }
    }
    pub fn iter_undo(&self) -> impl Iterator<Item = &HistoryEntry<T>> {
        self.undo.iter().rev()
    }
    pub fn iter_redo(&self) -> impl Iterator<Item = &HistoryEntry<T>> {
        self.redo.iter().rev()
    }
    pub fn record(&mut self, action: T, canvas: Option<dian_core::CanvasId>, bytes: usize) {
        while let Some(entry) = self.redo.pop_front() {
            self.bytes -= entry.bytes;
        }
        if bytes > MAX_HISTORY_BYTES {
            self.clear();
            self.truncated = true;
            return;
        }
        while self.undo.len() >= MAX_HISTORY_STEPS
            || self.bytes.saturating_add(bytes) > MAX_HISTORY_BYTES
        {
            if let Some(entry) = self.undo.pop_front() {
                self.bytes -= entry.bytes;
                self.truncated = true;
            } else {
                break;
            }
        }
        self.undo.push_back(HistoryEntry {
            action,
            canvas,
            bytes,
        });
        self.bytes += bytes;
    }
    pub fn acknowledge(&mut self, redo: bool) -> Result<()> {
        let entry = if redo {
            self.redo.pop_back()
        } else {
            self.undo.pop_back()
        }
        .ok_or_else(|| Error::Graph("no history action".into()))?;
        if redo {
            self.undo.push_back(entry);
        } else {
            self.redo.push_back(entry);
        }
        Ok(())
    }
}
impl SessionHistory<GraphDelta> {
    pub fn record_graph(
        &mut self,
        delta: GraphDelta,
        canvas: Option<dian_core::CanvasId>,
    ) -> Result<()> {
        if !delta.is_empty() {
            let bytes = delta.evidence_bytes()?;
            self.record(delta, canvas, bytes);
        }
        Ok(())
    }
}
