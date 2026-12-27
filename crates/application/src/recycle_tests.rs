use super::*;
use dian_core::{Canvas, CanvasId, Graph, Narrative, Occurrence, OccurrenceId};
type TestResult = std::result::Result<(), Box<dyn std::error::Error>>;
fn archive(
    count: usize,
    body_bytes: usize,
) -> std::result::Result<RecycleArchive, Box<dyn std::error::Error>> {
    let canvas = CanvasId::new();
    let root = OccurrenceId::new();
    let mut graph = Graph::default();
    graph.canvases.insert(
        canvas,
        Canvas {
            id: canvas,
            title: "review".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let mut documents = BTreeMap::new();
    for index in 0..count {
        let mut document = Document::new(format!("note{index}"), "#123456".parse()?);
        document.body = "x".repeat(body_bytes);
        let id = if index == 0 {
            root
        } else {
            OccurrenceId::new()
        };
        graph.occurrences.insert(
            id,
            Occurrence {
                id,
                module: document.id(),
                canvas,
                parent: if index == 0 { None } else { Some(root) },
                x: 0.0,
                y: 0.0,
                pinned: true,
                collapsed: false,
                hide_subcanvas: false,
                date: None,
                segment: None,
                order: 0,
                shape: None,
                width: None,
                height: None,
                track: None,
                schedule: None,
            },
        );
        documents.insert(
            document.id(),
            RecycleDocument {
                path: DocumentPath::new(&format!("note{index}.md"))?,
                source: document.render()?,
            },
        );
    }
    let state = GraphState::new(graph)?;
    Ok(RecycleArchive {
        workspace: WorkspaceId::new(),
        operation: OperationId::new(),
        baseline: state.render()?,
        plan: GraphRecyclePlan::new(&state, RecycleTarget::Occurrence(root))?,
        documents,
        creation: None,
        missing: BTreeSet::new(),
    })
}
#[test]
fn aggregate_content_limit_is_rejected_without_dropping_sources() -> TestResult {
    let archive = archive(3, 3 * 1024 * 1024)?;
    assert!(matches!(
        archive.validate(),
        Err(RecycleArchiveError::Core(dian_core::Error::Limit(
            MAX_RECYCLE_CONTENT_BYTES
        )))
    ));
    assert_eq!(archive.documents.len(), 3);
    assert!(
        archive
            .documents
            .values()
            .all(|d| d.source.contains(&"x".repeat(1024)))
    );
    Ok(())
}
#[test]
fn duplicate_paths_and_duplicate_missing_ids_are_rejected() -> TestResult {
    let mut archive = archive(2, 10)?;
    for document in archive.documents.values_mut() {
        document.path = DocumentPath::new("same.md")?;
    }
    assert!(matches!(
        archive.validate(),
        Err(RecycleArchiveError::Record(_))
    ));
    let mut collision = self::archive(1, 0)?;
    let module = *collision.documents.keys().next().ok_or("document")?;
    collision.missing.insert(module);
    assert!(matches!(
        collision.validate(),
        Err(RecycleArchiveError::Record(_))
    ));
    let first = archive
        .plan
        .impact()
        .occurrences
        .iter()
        .next()
        .ok_or("no occurrence")?;
    let module = archive.plan.original().graph().node(*first)?.module;
    let wire = Wire {
        creation: None,
        schema: 1,
        workspace: archive.workspace,
        operation: archive.operation,
        graph_baseline: archive.baseline,
        target: archive.plan.target(),
        documents: vec![],
        missing: vec![module, module],
    };
    assert!(matches!(
        RecycleArchive::parse(&serde_json::to_string(&wire)?),
        Err(RecycleArchiveError::Record(_))
    ));
    Ok(())
}

fn created_archive() -> std::result::Result<RecycleArchive, Box<dyn std::error::Error>> {
    let mut value = archive(1, 0)?;
    let id = *value
        .plan
        .impact()
        .occurrences
        .iter()
        .next()
        .ok_or("point")?;
    let module = value.plan.original().graph().node(id)?.module;
    let record = value.documents.get_mut(&module).ok_or("document")?;
    let mut doc = Document::parse(&record.source)?;
    doc.front.dian.title.clear();
    record.source = doc.render()?;
    value.plan = GraphRecyclePlan::new(
        value.plan.original(),
        RecycleTarget::CreatedPoint {
            occurrence: id,
            module,
        },
    )?;
    value.creation = Some(
        crate::Transaction::new(
            value.workspace,
            record.path.clone(),
            dian_core::WritePlan::new(OperationId::new(), None, record.source.clone())?,
        )
        .render_journal()?,
    );
    Ok(value)
}

#[test]
fn created_empty_point_evidence_rejects_each_nonblank_field_and_each_receipt_mismatch() -> TestResult
{
    let valid = created_archive()?;
    assert_eq!(RecycleArchive::parse(&valid.render()?)?, valid);
    for field in 0..4 {
        let mut value = valid.clone();
        let record = value.documents.values_mut().next().ok_or("document")?;
        let mut doc = Document::parse(&record.source)?;
        match field {
            0 => doc.front.dian.title = "edited".into(),
            1 => doc.body = "edited\n".into(),
            2 => {
                doc.front.dian.tags.insert(dian_core::TagId::new());
            }
            _ => {
                doc.front
                    .dian
                    .paragraph_tags
                    .insert(dian_core::BlockId::new(), [dian_core::TagId::new()].into());
            }
        }
        record.source = doc.render()?;
        value.creation = Some(
            crate::Transaction::new(
                value.workspace,
                record.path.clone(),
                dian_core::WritePlan::new(OperationId::new(), None, record.source.clone())?,
            )
            .render_journal()?,
        );
        assert!(
            matches!(
                RecycleArchive::parse(&value.render()?),
                Err(RecycleArchiveError::Record(_))
            ),
            "field {field}"
        );
    }
    for mismatch in 0..4 {
        let mut value = valid.clone();
        let record = value.documents.values().next().ok_or("document")?;
        let mut doc = Document::parse(&record.source)?;
        doc.front.dian.color = "#abcdef".parse()?;
        let tx = crate::Transaction::new(
            if mismatch == 0 {
                WorkspaceId::new()
            } else {
                value.workspace
            },
            if mismatch == 1 {
                DocumentPath::new("other.md")?
            } else {
                record.path.clone()
            },
            dian_core::WritePlan::new(
                OperationId::new(),
                (mismatch == 2).then(|| record.source.clone()),
                if mismatch == 3 {
                    doc.render()?
                } else {
                    record.source.clone()
                },
            )?,
        );
        value.creation = Some(tx.render_journal()?);
        assert!(
            matches!(
                RecycleArchive::parse(&value.render()?),
                Err(RecycleArchiveError::Record(_))
            ),
            "receipt {mismatch}"
        );
    }
    let mut missing = valid.clone();
    missing.creation = None;
    assert!(matches!(
        RecycleArchive::parse(&missing.render()?),
        Err(RecycleArchiveError::Record(_))
    ));
    let mut unexpected = valid.clone();
    let id = *unexpected
        .plan
        .impact()
        .occurrences
        .iter()
        .next()
        .ok_or("point")?;
    unexpected.plan = GraphRecyclePlan::new(unexpected.plan.original(), RecycleTarget::Point(id))?;
    assert!(matches!(
        RecycleArchive::parse(&unexpected.render()?),
        Err(RecycleArchiveError::Record(_))
    ));
    Ok(())
}

#[test]
fn batch_archive_uses_schema3_rejects_old_schemas_and_forbids_creation_proof() -> TestResult {
    let base = archive(2, 128)?;
    let ids: Vec<_> = base
        .plan
        .original()
        .graph()
        .occurrences
        .keys()
        .copied()
        .collect();
    let target = RecycleTarget::points(base.plan.original(), ids)?;
    let plan = GraphRecyclePlan::new(base.plan.original(), target)?;
    let batch = RecycleArchive {
        workspace: base.workspace,
        operation: base.operation,
        baseline: base.baseline.clone(),
        plan,
        documents: base.documents.clone(),
        missing: BTreeSet::new(),
        creation: None,
    };
    let rendered = batch.render()?;
    let wire: serde_json::Value = serde_json::from_str(&rendered)?;
    assert_eq!(wire["schema"], 3);
    assert_eq!(RecycleArchive::parse(&rendered)?, batch);
    for wrong in [1u32, 2, 99] {
        let mut bad = wire.clone();
        bad["schema"] = wrong.into();
        assert!(matches!(
            RecycleArchive::parse(&bad.to_string()),
            Err(RecycleArchiveError::Core(dian_core::Error::Schema(s))) if s == wrong
        ));
    }
    let mut with_creation = batch;
    with_creation.creation = Some("unexpected".into());
    assert!(matches!(
        with_creation.validate(),
        Err(RecycleArchiveError::Record(_))
    ));

    // Exact MAX_RECYCLE_ARCHIVE_BYTES check on schema3 archive.
    let single = archive(2, 0)?;
    let ids: Vec<_> = single
        .plan
        .original()
        .graph()
        .occurrences
        .keys()
        .copied()
        .collect();
    let plan = GraphRecyclePlan::new(
        single.plan.original(),
        RecycleTarget::points(single.plan.original(), ids)?,
    )?;
    let oversized_docs = archive(3, 3 * 1024 * 1024)?;
    let ids: Vec<_> = oversized_docs
        .plan
        .original()
        .graph()
        .occurrences
        .keys()
        .copied()
        .collect();
    let over_plan = GraphRecyclePlan::new(
        oversized_docs.plan.original(),
        RecycleTarget::points(oversized_docs.plan.original(), ids)?,
    )?;
    let over_archive = RecycleArchive {
        workspace: oversized_docs.workspace,
        operation: oversized_docs.operation,
        baseline: oversized_docs.baseline,
        plan: over_plan,
        documents: oversized_docs.documents,
        missing: BTreeSet::new(),
        creation: None,
    };
    assert!(matches!(
        over_archive.validate(),
        Err(RecycleArchiveError::Core(dian_core::Error::Limit(
            MAX_RECYCLE_CONTENT_BYTES
        )))
    ));
    drop(plan);
    Ok(())
}

#[test]
fn restoring_legacy_archive_into_multitrack_graph_uses_v14_envelope() -> TestResult {
    let base = archive(1, 0)?;
    let (&root, occ) = base
        .plan
        .original()
        .graph()
        .occurrences
        .iter()
        .next()
        .ok_or("root")?;
    let mod_plan = GraphRecyclePlan::new(base.plan.original(), RecycleTarget::Module(occ.module))?;
    let legacy = RecycleArchive {
        workspace: base.workspace,
        operation: base.operation,
        baseline: base.baseline,
        plan: mod_plan,
        documents: base.documents,
        missing: BTreeSet::new(),
        creation: None,
    };
    let archive_str = legacy.render()?;
    let catalog_before = serde_json::json!({
        "schema": 1,
        "workspace": legacy.workspace,
        "items": [{
            "operation": legacy.operation,
            "archive_sha256": dian_core::fingerprint(archive_str.as_bytes()),
            "status": { "kind": "removed" }
        }]
    })
    .to_string();
    let canvas3 = CanvasId::new();
    let mut g3 = Graph {
        schema: dian_core::MULTITRACK_GRAPH_SCHEMA,
        ..Graph::default()
    };
    g3.canvases.insert(
        canvas3,
        Canvas {
            id: canvas3,
            title: "Target".into(),
            narrative: Narrative::Mindmap,
            owner: None,
            direction: None,
        },
    );
    let state3 = GraphState::new(g3)?;
    let session3 = crate::GraphSession::from_baseline(legacy.workspace, state3.render()?)?;
    let view3 = session3.with_documents(crate::WorkspaceSnapshot::empty(legacy.workspace))?;
    let options = dian_core::RestoreOptions {
        placements: BTreeMap::from([(
            root,
            dian_core::RestorePlacement {
                canvas: canvas3,
                parent: None,
            },
        )]),
        geometry: BTreeMap::from([(
            root,
            dian_core::NodeGeometry::new(dian_core::NodeShape::Circle, 160.0, 160.0)?,
        )]),
        ..Default::default()
    };
    let tx = crate::RecycleTransaction::prepare_restoration_with_options(
        &view3,
        OperationId::new(),
        &archive_str,
        &catalog_before,
        &options,
        None,
    )?;
    let journal = tx.render_journal()?;
    let header: serde_json::Value = serde_json::from_str(journal.lines().next().ok_or("header")?)?;
    assert_eq!(header["schema"], 14);
    assert_eq!(
        crate::TransactionRecord::parse_journal(&journal)?,
        crate::TransactionRecord::Recycle(tx)
    );
    Ok(())
}
