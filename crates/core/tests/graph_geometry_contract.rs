use dian_core::{
    Canvas, CanvasId, Graph, GraphEdit, GraphState, ModuleId, NodeGeometry, NodeShape, Occurrence,
    OccurrenceId,
};
use std::collections::BTreeMap;
type TestResult = Result<(), Box<dyn std::error::Error>>;

fn legacy() -> dian_core::Result<(GraphState, OccurrenceId)> {
    let canvas = CanvasId::new();
    let id = OccurrenceId::new();
    let state = GraphState::new(Graph::default())?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "旧画布".into(),
            narrative: dian_core::Narrative::Mindmap,
            owner: None,
            direction: None,
        }))?
        .apply(GraphEdit::AddOccurrence(Occurrence {
            id,
            module: ModuleId::new(),
            canvas,
            parent: None,
            x: 12.0,
            y: -20.0,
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
        }))?;
    Ok((state, id))
}

#[test]
fn geometry_rejects_invalid_sizes_and_accepts_exact_boundaries() -> TestResult {
    for size in [96.0, 160.0, 240.0, 480.0] {
        NodeGeometry::new(NodeShape::Circle, size, size)?;
    }
    for size in [95.999, 480.001, 0.0, -1.0, f64::NAN, f64::INFINITY] {
        assert!(NodeGeometry::new(NodeShape::RoundedRectangle, size, 160.0).is_err());
        assert!(NodeGeometry::new(NodeShape::Capsule, 160.0, size).is_err());
    }
    assert!(NodeGeometry::new(NodeShape::Circle, 160.0, 161.0).is_err());
    Ok(())
}

#[test]
fn upgrade_requires_all_occurrences_and_keeps_legacy_bytes_and_top_left_anchor() -> TestResult {
    let (old, id) = legacy()?;
    let source = old.render()?;
    assert!(!source.contains("width"));
    assert!(old.with_geometry(&BTreeMap::new()).is_err());
    let geometry = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    let mut choices = BTreeMap::from([(id, geometry)]);
    let upgraded = old.with_geometry(&choices)?;
    assert_eq!(upgraded.graph().schema, 2);
    assert_eq!(upgraded.graph().node(id)?.x, 12.0);
    assert_eq!(upgraded.graph().node(id)?.y, -20.0);
    assert!(upgraded.graph().node(id)?.pinned);
    assert_eq!(old.render()?, source);
    assert_eq!(GraphState::parse(&upgraded.render()?)?, upgraded);
    choices.insert(OccurrenceId::new(), geometry);
    assert!(old.with_geometry(&choices).is_err());
    assert!(
        upgraded
            .with_geometry(&BTreeMap::from([(id, geometry)]))
            .is_err()
    );
    Ok(())
}

#[test]
fn schema_two_requires_each_geometry_field_and_rejects_unknown_or_null_values() -> TestResult {
    let (old, id) = legacy()?;
    let geometry = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    let source = old
        .with_geometry(&BTreeMap::from([(id, geometry)]))?
        .render()?;
    let original: serde_json::Value = serde_json::from_str(&source)?;
    for field in ["shape", "width", "height"] {
        let mut value = original.clone();
        value["occurrences"][id.to_string()]
            .as_object_mut()
            .ok_or("node")?
            .remove(field);
        assert!(GraphState::parse(&value.to_string()).is_err());
        let mut value = original.clone();
        value["occurrences"][id.to_string()][field] = serde_json::Value::Null;
        assert!(GraphState::parse(&value.to_string()).is_err());
    }
    for (field, value) in [
        ("shape", serde_json::json!("triangle")),
        ("width", serde_json::json!("160")),
        ("height", serde_json::json!(161)),
    ] {
        let mut changed = original.clone();
        changed["occurrences"][id.to_string()][field] = value;
        assert!(GraphState::parse(&changed.to_string()).is_err());
    }
    let mut mixed = original;
    mixed["schema"] = serde_json::json!(1);
    assert!(GraphState::parse(&mixed.to_string()).is_err());
    Ok(())
}

#[test]
fn resize_keeps_center_and_pin_and_rejects_invalid_candidate_without_mutation() -> TestResult {
    let (old, id) = legacy()?;
    let geometry = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    let state = old.with_geometry(&BTreeMap::from([(id, geometry)]))?;
    let resized = state.apply(GraphEdit::SetGeometry {
        occurrence: id,
        geometry: NodeGeometry::new(NodeShape::Capsule, 240.0, 96.0)?,
    })?;
    assert_eq!(resized.graph().node(id)?.x, -28.0);
    assert_eq!(resized.graph().node(id)?.y, 12.0);
    assert!(resized.graph().node(id)?.pinned);
    assert!(
        old.apply(GraphEdit::SetGeometry {
            occurrence: id,
            geometry
        })
        .is_err()
    );
    let before = state.render()?;
    assert!(
        state
            .apply(GraphEdit::UpdateLayout(vec![dian_core::NodeLayout {
                occurrence: id,
                x: 1_000_001.0,
                y: 0.0,
                pinned: true,
            }]))
            .is_err()
    );
    assert_eq!(state.render()?, before);
    Ok(())
}

#[test]
fn legacy_outliers_remain_readable_but_cannot_be_migrated_or_newly_written() -> TestResult {
    let (old, id) = legacy()?;
    let mut raw = old.graph().clone();
    raw.occurrences.get_mut(&id).ok_or("node")?.x = 1_000_001.0;
    let outlier = GraphState::new(raw)?;
    let source = outlier.render()?;
    assert_eq!(GraphState::parse(&source)?, outlier);
    let geometry = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    assert!(
        outlier
            .with_geometry(&BTreeMap::from([(id, geometry)]))
            .is_err()
    );
    assert_eq!(outlier.render()?, source);
    let mut added = outlier.graph().node(id)?.clone();
    added.id = OccurrenceId::new();
    assert!(old.apply(GraphEdit::AddOccurrence(added)).is_err());
    for x in [-1_000_000.0, 1_000_000.0] {
        old.apply(GraphEdit::UpdateLayout(vec![dian_core::NodeLayout {
            occurrence: id,
            x,
            y: -x,
            pinned: true,
        }]))?;
    }
    Ok(())
}

#[test]
fn geometry_journals_and_recycle_records_preserve_each_version_without_rewriting_evidence()
-> TestResult {
    let (old, id) = legacy()?;
    let legacy_archive =
        dian_core::GraphRecyclePlan::new(&old, dian_core::RecycleTarget::Occurrence(id))?
            .render()?;
    let upgraded = old.with_geometry(&BTreeMap::from([(
        id,
        NodeGeometry::new(NodeShape::RoundedRectangle, 240.0, 96.0)?,
    )]))?;
    let baseline = format!(" {}\n", old.render()?);
    let plan = dian_core::GraphWritePlan::new(
        dian_core::OperationId::new(),
        Some(baseline.clone()),
        upgraded.render()?,
    )?;
    let replay = dian_core::GraphWritePlan::parse_journal(&plan.render_journal()?)?;
    assert_eq!(replay.baseline(), Some(baseline.as_str()));
    assert_eq!(GraphState::parse(replay.proposed())?, upgraded);
    let archive =
        dian_core::GraphRecyclePlan::new(&upgraded, dian_core::RecycleTarget::Occurrence(id))?;
    let encoded = archive.render()?;
    let decoded = dian_core::GraphRecyclePlan::parse(&encoded)?;
    assert_eq!(
        decoded.restore_into(decoded.remaining(), &BTreeMap::new())?,
        upgraded
    );
    assert_eq!(
        dian_core::GraphRecyclePlan::parse(&legacy_archive)?.render()?,
        legacy_archive
    );
    Ok(())
}

#[test]
fn backup_preserves_legacy_archive_and_migration_journal_bytes() -> TestResult {
    let (old, id) = legacy()?;
    let old_bytes = format!(" {}\n", old.render()?);
    let geometry = NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?;
    let upgraded = old.with_geometry(&BTreeMap::from([(id, geometry)]))?;
    let journal = dian_core::GraphWritePlan::new(
        dian_core::OperationId::new(),
        Some(old_bytes.clone()),
        upgraded.render()?,
    )?
    .render_journal()?;
    let manifest = dian_core::WorkspaceManifest::new();
    let files = vec![
        dian_core::BackupEntry::directory(".dian")?,
        dian_core::BackupEntry::file(".dian/workspace.json", manifest.render()?.into_bytes())?,
        dian_core::BackupEntry::file(".dian/graph.json", old_bytes.clone().into_bytes())?,
        dian_core::BackupEntry::file(".dian/pending.jsonl", journal.clone().into_bytes())?,
    ];
    let backup = dian_core::WorkspaceBackup::new(manifest.id(), files)?;
    let restored = dian_core::WorkspaceBackup::parse(&backup.render()?)?;
    for (path, expected) in [
        (".dian/graph.json", old_bytes),
        (".dian/pending.jsonl", journal),
    ] {
        assert_eq!(
            restored
                .entries()
                .find(|e| e.path() == path)
                .and_then(dian_core::BackupEntry::contents),
            Some(expected.as_bytes())
        );
    }
    Ok(())
}

#[test]
fn legacy_recycle_restoration_requires_exact_reviewed_geometry_without_rewriting_archive()
-> TestResult {
    let (old, id) = legacy()?;
    let plan = dian_core::GraphRecyclePlan::new(&old, dian_core::RecycleTarget::Occurrence(id))?;
    let archived = plan.render()?;
    let current = plan.remaining().with_geometry(&BTreeMap::new())?;
    assert!(plan.restore_into(&current, &BTreeMap::new()).is_err());
    let shape = NodeGeometry::new(NodeShape::Capsule, 240.0, 96.0)?;
    let mut choices = BTreeMap::from([(id, shape)]);
    let restored = plan.restore_into_with_geometry(&current, &BTreeMap::new(), &choices)?;
    let node = restored.graph().node(id)?;
    assert_eq!(node.geometry()?, Some(shape));
    assert_eq!((node.x, node.y, node.pinned), (12.0, -20.0, true));
    assert_eq!(plan.render()?, archived);
    assert!(!current.graph().occurrences.contains_key(&id));
    choices.insert(OccurrenceId::new(), shape);
    assert!(
        plan.restore_into_with_geometry(&current, &BTreeMap::new(), &choices)
            .is_err()
    );
    assert!(
        plan.restore_into_with_geometry(
            plan.remaining(),
            &BTreeMap::new(),
            &BTreeMap::from([(id, shape)])
        )
        .is_err()
    );
    let upgraded_plan =
        dian_core::GraphRecyclePlan::new(&restored, dian_core::RecycleTarget::Occurrence(id))?;
    assert!(
        upgraded_plan
            .restore_into(plan.remaining(), &BTreeMap::new())
            .is_err()
    );
    Ok(())
}

#[test]
fn geometry_coordinate_proposals_report_typed_boundary_failures_for_either_axis() -> TestResult {
    let (old, id) = legacy()?;
    for (x, y) in [
        (f64::NAN, 0.0),
        (0.0, f64::NAN),
        (f64::INFINITY, 0.0),
        (0.0, f64::NEG_INFINITY),
        (1_000_001.0, 0.0),
        (0.0, -1_000_001.0),
    ] {
        assert!(matches!(
            old.apply(GraphEdit::UpdateLayout(vec![dian_core::NodeLayout {
                occurrence: id,
                x,
                y,
                pinned: true
            }])),
            Err(dian_core::Error::Geometry(_))
        ));
    }
    Ok(())
}

#[test]
fn geometry_restoration_requires_destination_review_when_canvas_narrative_changed() -> TestResult {
    let (old, id) = legacy()?;
    let plan = dian_core::GraphRecyclePlan::new(&old, dian_core::RecycleTarget::Occurrence(id))?;
    let mut changed = plan.remaining().graph().clone();
    let canvas = old.graph().node(id)?.canvas;
    changed.canvases.get_mut(&canvas).ok_or("canvas")?.narrative = dian_core::Narrative::Timeline;
    let current = GraphState::new(changed)?;
    for state in [&current, &current.with_geometry(&BTreeMap::new())?] {
        let sizes = if state.graph().schema == 2 {
            BTreeMap::from([(id, NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)?)])
        } else {
            BTreeMap::new()
        };
        for places in [
            BTreeMap::new(),
            BTreeMap::from([(
                id,
                dian_core::RestorePlacement {
                    canvas,
                    parent: None,
                },
            )]),
        ] {
            assert!(
                matches!(plan.restore_into_with_geometry(state, &places, &sizes), Err(dian_core::RecycleError::DestinationRequired { occurrence }) if occurrence == id)
            );
        }
    }
    Ok(())
}
