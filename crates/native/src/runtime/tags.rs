use super::*;
use dian_core::{BlockId, OccurrenceId, Tag, TagId, TagTarget, module_reference};
use std::collections::{BTreeMap, BTreeSet};

const SEARCH_PAGE: usize = 100;
#[derive(Deserialize)]
#[serde(
    tag = "kind",
    content = "value",
    rename_all = "snake_case",
    deny_unknown_fields
)]
pub(super) enum TagCommand {
    Create {
        id: TagId,
        title: String,
        color: Color,
        create_graph: bool,
    },
    Update {
        id: TagId,
        title: String,
        color: Color,
    },
    Attach {
        edit: OperationId,
        target: TagTarget,
        tag: TagId,
        attached: bool,
    },
    MarkParagraphs {
        edit: OperationId,
    },
    Query {
        #[serde(deserialize_with = "required_option")]
        canvas: Option<CanvasId>,
        tags: Vec<TagId>,
        mode: TagMatch,
        text: String,
    },
    Page {
        search: OperationId,
        offset: usize,
    },
    Locate {
        module: ModuleId,
        #[serde(deserialize_with = "required_option")]
        occurrence: Option<OccurrenceId>,
        #[serde(deserialize_with = "required_option")]
        paragraph: Option<BlockId>,
    },
    EditTarget {
        module: ModuleId,
        #[serde(deserialize_with = "required_option")]
        paragraph: Option<BlockId>,
    },
}
fn require_paragraph(document: &Document, paragraph: Option<BlockId>) -> Result<(), NativeFailure> {
    if let Some(id) = paragraph
        && !document.paragraphs()?.iter().any(|p| p.id == id)
    {
        return Err(NativeFailure::Protocol(format!(
            "paragraph target is missing: {id}; no text similarity migration"
        )));
    }
    Ok(())
}
pub(super) fn editor_preview(
    session: &EditSession,
    paragraph: Option<BlockId>,
) -> Result<(OperationId, Value), NativeFailure> {
    let doc = Document::parse(session.baseline())?;
    require_paragraph(&doc, paragraph)?;
    let token = OperationId::new();
    let live = doc.paragraphs()?;
    let index: BTreeMap<_, _> = live.iter().map(|p| (p.id, p)).collect();
    let order = live.iter().map(|p| p.id).chain(doc.missing_tag_targets()?);
    let paragraphs:Vec<_>=order.map(|id| {
            json!({"id":id,"missing":!index.contains_key(&id),"text":index.get(&id).map(|p|p.text.as_str()),
                "tags":doc.front.dian.paragraph_tags.get(&id).cloned().unwrap_or_default(),
                "reference":index.get(&id).map(|_|module_reference(doc.id(),&doc.front.dian.title,Some(id)))})
        }).collect();
    let doc_path = session.target().as_str();
    let payload = json!({"kind":"edit","edit":token,"module":doc.id(),"title":doc.front.dian.title,
            "color":doc.front.dian.color,"body":doc.body,"tags":doc.front.dian.tags,"paragraphs":paragraphs,
            "links":doc.links_at(doc_path)?,"reference":module_reference(doc.id(),&doc.front.dian.title,None),
            "quick_body":doc.quick_body_plan()?,"target":doc_path,"media":doc.card_preview_at(doc_path).media});
    payload_budget(&payload)?;
    Ok((token, payload))
}
impl State {
    pub(super) fn editor_payload(
        &mut self,
        session: EditSession,
        paragraph: Option<BlockId>,
    ) -> Result<Value, NativeFailure> {
        let (token, payload) = editor_preview(&session, paragraph)?;
        self.edit = Some((token, session));
        Ok(payload)
    }
    pub(super) fn commit_edit_source(
        &mut self,
        session: &EditSession,
        operation: OperationId,
        local: &str,
    ) -> Result<Value, NativeFailure> {
        drop(Document::parse(local)?.links()?);
        match self.coordinator.prepare_edit(session, operation, local)? {
            Submission::Ready(tx) => {
                drop(Document::parse(tx.plan().proposed())?.links()?);
                self.commit_document(tx)
            }
            Submission::Conflict(_) | Submission::Deleted { .. } => {
                let review = self
                    .coordinator
                    .review_edit_conflict(session, operation, local)?;
                self.review_payload(Review::Edit(Box::new(review)))
            }
        }
    }
    pub(super) fn execute_tags(
        &mut self,
        operation: OperationId,
        view_token: Option<OperationId>,
        command: TagCommand,
    ) -> Result<Value, NativeFailure> {
        match command {
            TagCommand::Create {
                id,
                title,
                color,
                create_graph,
            } => {
                let view = self.displayed(view_token)?;
                let edit = GraphEdit::CreateTag(Tag { id, title, color });
                let tx = if create_graph {
                    view.prepare_create(
                        operation,
                        &GraphState::new(Graph::default())?.apply(edit)?,
                    )?
                } else {
                    view.prepare(operation, [edit])?
                };
                self.commit_graph(tx)
            }
            TagCommand::Update { id, title, color } => {
                let view = self.displayed(view_token)?;
                self.commit_graph(
                    view.prepare(operation, [GraphEdit::UpdateTag { id, title, color }])?,
                )
            }
            TagCommand::Attach {
                edit,
                target,
                tag,
                attached,
            } => {
                let view = self.displayed(view_token)?;
                let session = self.tag_editor(edit)?;
                let local = view.tag_source(&session, target, tag, attached)?;
                self.commit_edit_source(&session, operation, &local)
            }
            TagCommand::MarkParagraphs { edit } => {
                let session = self.tag_editor(edit)?;
                let local = Document::mark_paragraphs(session.baseline())?;
                self.commit_edit_source(&session, operation, &local)
            }
            TagCommand::Query {
                canvas,
                tags,
                mode,
                text,
            } => {
                if tags.len() > 64 {
                    return Err(NativeFailure::Input("query exceeds 64 tags".into()));
                }
                let length = tags.len();
                let tags: BTreeSet<_> = tags.into_iter().collect();
                if length != tags.len() {
                    return Err(NativeFailure::Input("duplicate query tag".into()));
                }
                let view = self.displayed(view_token)?;
                let search = view.query_tags(&TagQuery {
                    canvas,
                    tags,
                    mode,
                    text,
                })?;
                let token = OperationId::new();
                let payload = search_payload(token, &search, 0)?;
                self.search = Some((token, search));
                Ok(payload)
            }
            TagCommand::Page { search, offset } => match &self.search {
                Some((token, projection)) if *token == search => {
                    search_payload(*token, projection, offset)
                }
                _ => Err(NativeFailure::StaleSession),
            },
            TagCommand::Locate {
                module,
                occurrence,
                paragraph,
            } => {
                let view = self.coordinator.load_graph_workspace(&self.documents)?;
                let document = view
                    .documents()
                    .get(module)
                    .ok_or(ProtocolError::MissingModule(module))?;
                require_paragraph(document.document(), paragraph)?;
                let canvas = occurrence
                    .map(|id| {
                        view.session()
                            .ok_or(ProtocolError::MissingGraph)?
                            .state()
                            .graph()
                            .node(id)
                            .map(|n| n.canvas)
                            .map_err(ProtocolError::from)
                    })
                    .transpose()?;
                self.scene_focus(view, canvas, occurrence.map(|id| (id, module)))
            }
            TagCommand::EditTarget { module, paragraph } => {
                let view = self.displayed(view_token)?;
                let session = self
                    .coordinator
                    .begin_module_edit(view.documents(), module)?;
                self.editor_payload(session, paragraph)
            }
        }
    }
    fn tag_editor(&self, token: OperationId) -> Result<EditSession, NativeFailure> {
        match &self.edit {
            Some((id, session)) if *id == token => Ok(session.clone()),
            _ => Err(NativeFailure::StaleSession),
        }
    }
}
fn search_payload(
    token: OperationId,
    search: &TagSearch,
    offset: usize,
) -> Result<Value, NativeFailure> {
    if offset > search.hits.len() {
        return Err(NativeFailure::Input(
            "query page offset out of range".into(),
        ));
    }
    let end = (offset + SEARCH_PAGE).min(search.hits.len());
    let payload = json!({"kind":"tag_search","search":token,"cloud":search.cloud,"hits":&search.hits[offset..end],
        "total":search.hits.len(),"next":if end<search.hits.len(){Some(end)}else{None},
        "highlights":search.highlights,"missing_modules":search.missing_modules});
    payload_budget(&payload)?;
    Ok(payload)
}
