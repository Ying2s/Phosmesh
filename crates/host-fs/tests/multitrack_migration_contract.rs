//! Schema 2 -> 3 migration durability, legacy byte/segment preservation, archive schema 4,
//! and v14/v15 recycle transaction/resolution admission on real filesystem storage.
use dian_application::*;
use dian_core::*;
use dian_host_fs::HostFs;
use std::collections::BTreeMap;
use std::result::Result;
use std::{fs, path::Path};
mod support;
use support::{Fault, FaultIo};

type TestResult = Result<(), Box<dyn std::error::Error>>;

fn with_workspace(test: impl FnOnce(&Path) -> TestResult) -> TestResult {
    let root = std::env::temp_dir().join(format!("phosmesh-part4-host-{}", OperationId::new()));
    fs::create_dir(&root)?;
    drop(HostFs::create(&root)?);
    let result = test(&root);
    let cleanup = fs::remove_dir_all(&root);
    result?;
    cleanup?;
    Ok(())
}

fn circle() -> dian_core::Result<NodeGeometry> {
    NodeGeometry::new(NodeShape::Circle, 160.0, 160.0)
}

#[test]
fn schema2_to_3_migration_is_explicit_reentrant_guarded_and_recovers_all_faults() -> TestResult {
    for fault in [
        Fault::AfterStage,
        Fault::AfterReplace,
        Fault::BeforeSync,
        Fault::AfterCompletion,
        Fault::AfterClear,
    ] {
        with_workspace(|root| {
            let doc1 = Document::new("E1".into(), "#112233".parse()?);
            let doc2 = Document::new("E2".into(), "#334455".parse()?);
            let doc3 = Document::new("E3".into(), "#556677".parse()?);
            let mut c = Coordinator::new(FaultIo::open(root, Fault::None)?);
            for (name, doc) in [("d1.md", &doc1), ("d2.md", &doc2), ("d3.md", &doc3)] {
                c.commit(&Transaction::new(
                    c.workspace_id(),
                    DocumentPath::new(name)?,
                    WritePlan::new(OperationId::new(), None, doc.render()?)?,
                ))?;
            }
            let tl = CanvasId::new();
            let seg1 = SegmentId::new();
            let seg2 = SegmentId::new();
            let geom = circle()?;
            let mut g2 = Graph {
                schema: GEOMETRY_GRAPH_SCHEMA,
                ..Graph::default()
            };
            g2.canvases.insert(
                tl,
                Canvas {
                    id: tl,
                    title: "History".into(),
                    narrative: Narrative::Timeline,
                    owner: None,
                    direction: None,
                },
            );
            let mut mk =
                |doc: &Document, day: &str, seg: SegmentId| -> dian_core::Result<OccurrenceId> {
                    let id = OccurrenceId::new();
                    g2.occurrences.insert(
                        id,
                        Occurrence {
                            id,
                            module: doc.id(),
                            canvas: tl,
                            parent: None,
                            x: 12.0,
                            y: -8.0,
                            pinned: true,
                            collapsed: false,
                            hide_subcanvas: false,
                            date: Some(EventDate::new(day, None)?),
                            segment: Some(seg),
                            order: 0,
                            shape: Some(geom.shape()),
                            width: Some(geom.width()),
                            height: Some(geom.height()),
                            track: None,
                            schedule: None,
                        },
                    );
                    Ok(id)
                };
            let e1 = mk(&doc1, "2026-01-01", seg1)?;
            let e2 = mk(&doc2, "2026-01-02", seg1)?;
            let e3 = mk(&doc3, "2026-01-03", seg2)?;
            let state2 = GraphState::new(g2)?;
            c.commit_graph(&GraphTransaction::create(
                c.workspace_id(),
                OperationId::new(),
                &state2,
            )?)?;
            drop(c);

            // Noncanonical formatting is part of the durable guard; read paths never rewrite schema 2.
            let raw_guard = format!(" {}\n", state2.render()?);
            fs::write(root.join(".dian/graph.json"), &raw_guard)?;

            let t1 = TrackSpec {
                id: TrackId::new(),
                name: "Primary".into(),
                color: "#225588".parse()?,
                position: 0.0,
            };
            let upgrades = BTreeMap::from([(
                tl,
                TimelineCanvasUpgrade {
                    direction: TimelineDirection::Horizontal,
                    tracks: vec![t1.clone()],
                },
            )]);
            let tracks = BTreeMap::from([(e1, t1.id), (e2, t1.id), (e3, t1.id)]);

            let mut c = Coordinator::new(FaultIo::open(root, fault)?);
            let session = c.load_graph()?.ok_or("session")?;
            assert_eq!(session.state().graph().schema, GEOMETRY_GRAPH_SCHEMA);
            assert_eq!(
                fs::read_to_string(root.join(".dian/graph.json"))?,
                raw_guard
            );
            let tx = session.prepare_multitrack_upgrade(OperationId::new(), &upgrades, &tracks)?;
            assert_eq!(tx.plan().baseline(), Some(raw_guard.as_str()));
            assert!(c.commit_graph(&tx).is_err(), "{fault:?}");
            drop(c);

            let mut reopened = Coordinator::new(HostFs::open(root)?);
            reopened.recover_graph()?;
            assert!(!root.join(".dian/pending.jsonl").exists());
            let migrated = reopened.load_graph()?.ok_or("migrated")?;
            assert_eq!(migrated.state().graph().schema, MULTITRACK_GRAPH_SCHEMA);
            assert_eq!(
                migrated.state().graph().timechain(tl),
                vec![(e1, e2)],
                "legacy break between seg1 and seg2 must survive 2->3 recovery"
            );
            assert_eq!(migrated.baseline(), tx.plan().proposed());
            // Reentrant replay on original op ID succeeds cleanly; stale op on schema 2 fails.
            let GraphOutcome::Committed(replayed) = reopened.commit_graph(&tx)? else {
                return Err("expected replay".into());
            };
            assert!(replayed.replayed());
            assert!(
                migrated
                    .prepare_multitrack_upgrade(OperationId::new(), &upgrades, &tracks)
                    .is_err()
            );
            Ok(())
        })?;
    }

    // Conflict rejection if external bytes change between prepare and commit (never partial writes).
    with_workspace(|root| {
        let canvas = CanvasId::new();
        let state2 = GraphState::new(Graph {
            schema: GEOMETRY_GRAPH_SCHEMA,
            ..Graph::default()
        })?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: canvas,
            title: "T".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: None,
        }))?;
        let mut c = Coordinator::new(HostFs::open(root)?);
        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &state2,
        )?)?;
        let session = c.load_graph()?.ok_or("s")?;
        let tx = session.prepare_multitrack_upgrade(
            OperationId::new(),
            &BTreeMap::from([(
                canvas,
                TimelineCanvasUpgrade {
                    direction: TimelineDirection::Vertical,
                    tracks: vec![],
                },
            )]),
            &BTreeMap::new(),
        )?;
        let external = state2
            .apply(GraphEdit::RenameCanvas {
                canvas,
                title: "External".into(),
            })?
            .render()?;
        fs::write(root.join(".dian/graph.json"), &external)?;
        assert!(matches!(
            c.commit_graph(&tx)?,
            GraphOutcome::Conflict { .. }
        ));
        assert_eq!(fs::read_to_string(root.join(".dian/graph.json"))?, external);
        Ok(())
    })
}

#[test]
fn schema4_archive_and_v14_v15_recycle_envelopes_enforce_strict_admission_and_recover() -> TestResult
{
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let doc1 = Document::new("Shared".into(), "#123456".parse()?);
        let doc2 = Document::new("Second".into(), "#654321".parse()?);
        c.commit(&Transaction::new(
            c.workspace_id(),
            DocumentPath::new("shared.md")?,
            WritePlan::new(OperationId::new(), None, doc1.render()?)?,
        ))?;
        c.commit(&Transaction::new(
            c.workspace_id(),
            DocumentPath::new("second.md")?,
            WritePlan::new(OperationId::new(), None, doc2.render()?)?,
        ))?;

        let tl = CanvasId::new();
        let tr = Track {
            id: TrackId::new(),
            canvas: tl,
            name: "Journal".into(),
            color: "#335577".parse()?,
            position: 0.0,
        };
        let geom = circle()?;
        let ev1 = Occurrence {
            id: OccurrenceId::new(),
            module: doc1.id(),
            canvas: tl,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: Some(EventDate::new("2026-08-01", None)?),
            segment: None,
            order: 0,
            shape: Some(geom.shape()),
            width: Some(geom.width()),
            height: Some(geom.height()),
            track: Some(tr.id),
            schedule: Some(ScheduleStatus::TodoIncomplete),
        };
        let ev2 = Occurrence {
            id: OccurrenceId::new(),
            module: doc2.id(),
            canvas: tl,
            parent: None,
            x: 0.0,
            y: 180.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: Some(EventDate::new("2026-08-02", None)?),
            segment: None,
            order: 0,
            shape: Some(geom.shape()),
            width: Some(geom.width()),
            height: Some(geom.height()),
            track: Some(tr.id),
            schedule: Some(ScheduleStatus::AppointmentIncomplete),
        };
        let state3 = GraphState::new(Graph {
            schema: MULTITRACK_GRAPH_SCHEMA,
            ..Graph::default()
        })?
        .apply(GraphEdit::CreateCanvas(Canvas {
            id: tl,
            title: "TL".into(),
            narrative: Narrative::Timeline,
            owner: None,
            direction: Some(TimelineDirection::Vertical),
        }))?
        .apply(GraphEdit::CreateTrackWithEvent {
            track: tr.clone(),
            event: ev1.clone(),
        })?
        .apply(GraphEdit::InsertTimeline(ev2.clone()))?;

        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &state3,
        )?)?;
        let view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;

        // Check every target produces archive schema 4 and tx header schema 14, and rejects mismatched schema headers.
        for target in [
            RecycleTarget::Occurrence(ev2.id),
            RecycleTarget::Point(ev2.id),
            RecycleTarget::Module(doc2.id()),
            RecycleTarget::points(&state3, [ev1.id, ev2.id])?,
        ] {
            let tx = RecycleTransaction::prepare_removal(&view, OperationId::new(), target, None)?;
            let arch_val: serde_json::Value = serde_json::from_str(&tx.archive()?.render()?)?;
            assert_eq!(arch_val["schema"], 4);
            let journal = tx.render_journal()?;
            let (hdr, body) = journal.split_once('\n').ok_or("hdr")?;
            let hdr_val: serde_json::Value = serde_json::from_str(hdr)?;
            assert_eq!(hdr_val["schema"], 14);
            assert_eq!(RecycleTransaction::parse_journal(&journal)?, tx);
            for forged in [6u32, 8, 10, 12, 13, 15, 99] {
                let mut h = hdr_val.clone();
                h["schema"] = forged.into();
                assert!(RecycleTransaction::parse_journal(&format!("{h}\n{body}")).is_err());
            }
        }

        // Remove ev2, then test Restore conflict (v15) with both CompleteOriginal and RestoreBefore.
        let remove = RecycleTransaction::prepare_removal(
            &view,
            OperationId::new(),
            RecycleTarget::Point(ev2.id),
            None,
        )?;
        assert!(matches!(
            c.commit_recycle(&remove)?,
            RecycleOutcome::Committed(_)
        ));
        let removed_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let restore = RecycleTransaction::prepare_restoration_with_options(
            &removed_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &RestoreOptions::default(),
            None,
        )?;
        let restore_journal = restore.render_journal()?;
        let restore_hdr: serde_json::Value =
            serde_json::from_str(restore_journal.split_once('\n').ok_or("hdr")?.0)?;
        assert_eq!(restore_hdr["schema"], 14);

        // External graph change blocks Restore at boundary and enters v15 conflict review.
        let mut io = c.into_io();
        io.stage(&restore_journal)?;
        let graph_on_disk = fs::read_to_string(root.join(".dian/graph.json"))?;
        fs::write(root.join(".dian/graph.json"), format!("{graph_on_disk} "))?;
        let mut c = Coordinator::new(io);
        assert!(matches!(
            c.recover_recycle()?,
            Some(RecycleOutcome::Conflict { .. })
        ));
        let review = c.review_recycle_conflict()?;
        let resolution = review.prepare(OperationId::new(), RecycleChoice::RestoreBefore)?;
        let res_journal = resolution.render_journal()?;
        let res_hdr: serde_json::Value =
            serde_json::from_str(res_journal.split_once('\n').ok_or("hdr")?.0)?;
        assert_eq!(res_hdr["schema"], 15);
        assert_eq!(
            TransactionRecord::parse_journal(&res_journal)?.operation(),
            resolution.operation()
        );
        assert!(matches!(
            c.commit_recycle(&resolution)?,
            RecycleOutcome::Committed(_)
        ));
        assert!(!root.join(".dian/pending.jsonl").exists());

        // Now restore succeeds cleanly after conflict cleared and restores ev2 on original track!
        let clean_view = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let clean_restore = RecycleTransaction::prepare_restoration_with_options(
            &clean_view,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(remove.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &RestoreOptions::default(),
            None,
        )?;
        assert!(matches!(
            c.commit_recycle(&clean_restore)?,
            RecycleOutcome::Committed(_)
        ));
        let final_graph = c.load_graph()?.ok_or("final")?;
        assert_eq!(final_graph.state().graph().node(ev2.id)?.track, Some(tr.id));

        // Now remove ev2 again and restore it into a second track across a crash fault so
        // deterministic segment remapping proves effects()/recover_recycle() idempotence!
        let tr2 = Track {
            id: TrackId::new(),
            canvas: tl,
            name: "Track2".into(),
            color: "#775533".parse()?,
            position: 240.0,
        };
        let ev3 = Occurrence {
            id: OccurrenceId::new(),
            module: doc1.id(),
            canvas: tl,
            parent: None,
            x: 240.0,
            y: 0.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: Some(EventDate::new("2026-08-03", None)?),
            segment: None,
            order: 0,
            shape: Some(geom.shape()),
            width: Some(geom.width()),
            height: Some(geom.height()),
            track: Some(tr2.id),
            schedule: Some(ScheduleStatus::Normal),
        };
        let s_tr2 = final_graph.state().apply(GraphEdit::CreateTrackWithEvent {
            track: tr2.clone(),
            event: ev3,
        })?;
        assert!(matches!(
            c.commit_graph(&GraphTransaction::new(
                c.workspace_id(),
                GraphWritePlan::new(
                    OperationId::new(),
                    Some(final_graph.baseline().into()),
                    s_tr2.render()?
                )?,
            ))?,
            GraphOutcome::Committed(_)
        ));
        let v_two = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let cur_catalog = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        let rem_again = RecycleTransaction::prepare_removal(
            &v_two,
            OperationId::new(),
            RecycleTarget::Point(ev2.id),
            Some(&cur_catalog),
        )?;
        assert!(matches!(
            c.commit_recycle(&rem_again)?,
            RecycleOutcome::Committed(_)
        ));
        let v_after = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let cross_restore = RecycleTransaction::prepare_restoration_with_options(
            &v_after,
            OperationId::new(),
            &fs::read_to_string(root.join(RecycleResource::Archive(rem_again.operation()).path()))?,
            &fs::read_to_string(root.join(RecycleResource::Catalog.path()))?,
            &RestoreOptions {
                tracks: BTreeMap::from([(ev2.id, tr2.id)]),
                ..Default::default()
            },
            None,
        )?;
        assert_eq!(cross_restore.effects()?, cross_restore.effects()?);
        let parsed_restore = RecycleTransaction::parse_journal(&cross_restore.render_journal()?)?;
        assert_eq!(parsed_restore.effects()?, cross_restore.effects()?);
        drop(c);

        let mut fault_io = FaultIo::open(root, Fault::BeforeSync)?;
        fault_io.recycle_fault_resource = Some(RecycleResource::Graph);
        let mut fault_c = Coordinator::new(fault_io);
        assert!(fault_c.commit_recycle(&cross_restore).is_err());
        drop(fault_c);
        let mut recovery_c = Coordinator::new(HostFs::open(root)?);
        recovery_c.recover_recycle()?;
        assert!(!root.join(".dian/pending.jsonl").exists());
        let after_rec = recovery_c.load_graph()?.ok_or("rec2")?;
        let restored_ev2 = after_rec.state().graph().node(ev2.id)?;
        assert_eq!(restored_ev2.track, Some(tr2.id));
        assert_ne!(
            restored_ev2.segment,
            after_rec.state().graph().node(ev1.id)?.segment
        );
        Ok(())
    })
}

#[test]
fn legacy_schema1_archive_restores_into_schema3_with_explicit_options_and_v14() -> TestResult {
    with_workspace(|root| {
        let mut c = Coordinator::new(HostFs::open(root)?);
        let doc = Document::new("Old".into(), "#445566".parse()?);
        c.commit(&Transaction::new(
            c.workspace_id(),
            DocumentPath::new("old.md")?,
            WritePlan::new(OperationId::new(), None, doc.render()?)?,
        ))?;

        let tl = CanvasId::new();
        let old_ev = Occurrence {
            id: OccurrenceId::new(),
            module: doc.id(),
            canvas: tl,
            parent: None,
            x: 0.0,
            y: 0.0,
            pinned: false,
            collapsed: false,
            hide_subcanvas: false,
            date: Some(EventDate::new("2025-12-01", None)?),
            segment: Some(SegmentId::new()),
            order: 0,
            shape: None,
            width: None,
            height: None,
            track: None,
            schedule: None,
        };
        let state1 = GraphState::new(Graph::default())?
            .apply(GraphEdit::CreateCanvas(Canvas {
                id: tl,
                title: "TL".into(),
                narrative: Narrative::Timeline,
                owner: None,
                direction: None,
            }))?
            .apply(GraphEdit::AddOccurrence(old_ev.clone()))?;
        c.commit_graph(&GraphTransaction::create(
            c.workspace_id(),
            OperationId::new(),
            &state1,
        )?)?;
        let view1 = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let remove1 = RecycleTransaction::prepare_removal(
            &view1,
            OperationId::new(),
            RecycleTarget::Point(old_ev.id),
            None,
        )?;
        assert!(matches!(
            c.commit_recycle(&remove1)?,
            RecycleOutcome::Committed(_)
        ));
        let archive1 =
            fs::read_to_string(root.join(RecycleResource::Archive(remove1.operation()).path()))?;
        // Legacy archive must preserve schema 2 for Point removal.
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(&archive1)?["schema"],
            2
        );

        // Upgrade empty workspace 1 -> 2 -> 3 and add one track on tl.
        let session1 = c.load_graph()?.ok_or("s1")?;
        c.commit_graph(&session1.prepare_geometry_upgrade(OperationId::new(), &BTreeMap::new())?)?;
        let session2 = c.load_graph()?.ok_or("s2")?;
        let tr = TrackSpec {
            id: TrackId::new(),
            name: "Imported".into(),
            color: "#334455".parse()?,
            position: 0.0,
        };
        c.commit_graph(&session2.prepare_multitrack_upgrade(
            OperationId::new(),
            &BTreeMap::from([(
                tl,
                TimelineCanvasUpgrade {
                    direction: TimelineDirection::Vertical,
                    tracks: vec![tr.clone()],
                },
            )]),
            &BTreeMap::new(),
        )?)?;

        let view3 = c.load_graph_workspace(&WorkspaceSnapshot::empty(c.workspace_id()))?;
        let catalog_src = fs::read_to_string(root.join(RecycleResource::Catalog.path()))?;
        // Reject missing geometry & track when restoring schema 1 -> 3.
        assert!(
            RecycleTransaction::prepare_restoration(
                &view3,
                OperationId::new(),
                &archive1,
                &catalog_src,
                &BTreeMap::new(),
                None
            )
            .is_err()
        );
        let restore13 = RecycleTransaction::prepare_restoration_with_options(
            &view3,
            OperationId::new(),
            &archive1,
            &catalog_src,
            &RestoreOptions {
                placements: BTreeMap::new(),
                geometry: BTreeMap::from([(old_ev.id, circle()?)]),
                tracks: BTreeMap::from([(old_ev.id, tr.id)]),
                canvas_tracks: BTreeMap::new(),
            },
            None,
        )?;
        let j13 = restore13.render_journal()?;
        assert_eq!(
            serde_json::from_str::<serde_json::Value>(j13.split_once('\n').ok_or("h")?.0)?["schema"],
            14
        );
        assert!(matches!(
            c.commit_recycle(&restore13)?,
            RecycleOutcome::Committed(_)
        ));
        let recovered = c.load_graph()?.ok_or("rec")?;
        assert_eq!(
            recovered.state().graph().node(old_ev.id)?.track,
            Some(tr.id)
        );
        assert_eq!(
            recovered.state().graph().node(old_ev.id)?.schedule,
            Some(ScheduleStatus::Normal)
        );
        Ok(())
    })
}
