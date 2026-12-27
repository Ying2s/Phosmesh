#!/usr/bin/env python3
"""Canonical task graph. Run from the project root with Python 3.11+."""

import argparse
from datetime import datetime, timezone
import json
import os
from pathlib import Path
import subprocess
import sys
import time
import tomllib
import unittest

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "quality"))
from contracts import OWNERS, check_metadata, check_versions
from device_run import (DEVICE_PHASES, build_probe, device_acceptance,
                        study_device_acceptance, verify_cached_study_apks)
from android import (android_ownership, native_android, kotlin_format, kotlin_detekt, kotlin_tests, android_build, android_lint, shell_contracts)
from release import compose_static, kotlin_coverage, release_apk
from release_device import isolated_upgrade


def ownership():
    baseline = tomllib.loads((ROOT / "quality/toolchain.toml").read_text())
    toolchain = tomllib.loads((ROOT / "rust-toolchain.toml").read_text())
    workspace = tomllib.loads((ROOT / "Cargo.toml").read_text())
    metadata = json.loads(subprocess.check_output(
        ["cargo", "metadata", "--locked", "--format-version", "1"], text=True
    ))
    errors = check_metadata(metadata)
    errors.extend(check_versions(
        baseline["language"]["rust"], toolchain["toolchain"]["channel"],
        workspace["workspace"]["package"]["rust-version"],
    ))
    actual = subprocess.check_output(["rustc", "--version"], text=True).split()[1]
    if actual != baseline["language"]["rust"]:
        errors.append(f"Active rustc does not match baseline: {actual}")
    for package in metadata["packages"]:
        if package["id"] not in metadata["workspace_members"]:
            continue
        owner = OWNERS.get(package["name"])
        if owner and Path(package["manifest_path"]).parent != ROOT / owner:
            errors.append(f"Owner path mismatch: {package['name']}")
        manifest = tomllib.loads(Path(package["manifest_path"]).read_text())
        if manifest.get("lints", {}).get("workspace") is not True:
            errors.append(f"Workspace lints not inherited: {package['name']}")
    if errors:
        raise ValueError("\n".join(errors))


def ownership_tests():
    suite = unittest.defaultTestLoader.discover(str(ROOT / "quality"), pattern="test_*.py")
    if suite.countTestCases() == 0:
        raise ValueError("No ownership tests discovered")
    result = unittest.TextTestRunner(stream=sys.stderr).run(suite)
    if not result.wasSuccessful() or result.skipped:
        raise ValueError("Ownership tests failed or were skipped")


HOST_TASKS = [
    ("ownership-tests", ownership_tests),
    ("ownership", ownership),
    ("rust-fmt", ["cargo", "fmt", "--all", "--check"]),
    ("rust-clippy", ["cargo", "clippy", "--workspace", "--all-targets", "--locked", "--", "-D", "warnings"]),
    ("rust-tests", ["cargo", "nextest", "run", "--workspace", "--all-targets", "--locked", "--no-tests=fail"]),
    ("rust-doc-compile-and-tests", ["cargo", "test", "--workspace", "--doc", "--locked"]),
]

COVERAGE_TASK = ("rust-coverage", [
    "cargo", "llvm-cov", "--workspace", "--all-targets", "--locked", "--summary-only",
    "--ignore-filename-regex", r"(/tests/|_tests\.rs$)",
    "--fail-under-lines", "80", "--output-path", "target/quality/rust-coverage.txt",
])

MUTATION_TASK = ("write-protocol-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/core/src/write.rs", "--cap-lints", "false",
    "--test-tool", "nextest", "--output", "target/quality/write-mutations",
])

TRANSACTION_MUTATION_TASK = ("transaction-recovery-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/application/src/lib.rs",
    "--file", "crates/host-fs/src/lib.rs", "--file", "crates/application/src/resource_io.rs", "--cap-lints", "false", "--jobs", "2",
    "--re", "ResourceWorkspace::|<impl .* for ResourceWorkspace.*>::|Coordinator.*(commit|recover|was_completed|execute)|load_record|publish_prepared|create_document_link|<impl WorkspaceIo for HostFs>::(replace|record_completed|clear_pending)",
    "--test-workspace", "true", "--test-tool", "nextest",
    "--output", "target/quality/transaction-mutations",
])

WORKSPACE_MUTATION_TASK = ("workspace-scan-merge-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/core/src/document_merge.rs",
    "--file", "crates/core/src/workspace.rs", "--file", "crates/application/src/scan.rs",
    "--file", "crates/application/src/lib.rs", "--file", "crates/host-fs/src/mount.rs",
    "--file", "crates/host-fs/src/scan.rs", "--file", "crates/host-fs/src/lib.rs", "--cap-lints", "false", "--jobs", "2",
    "--re", "merge_document|merged_source|header|choose|field|merge_set|merge_map|clean|WorkspaceManifest::(parse|render)|Coordinator.*(scan|check_workspace|ensure_no_pending)|candidate|unused_metadata|HostFs::(create|open|check_workspace|check_identity)|list_documents|EnumerationBudget|Transaction::parse_journal|validate_journal|load_record_with",
    "--test-workspace", "true", "--test-tool", "nextest",
    "--output", "target/quality/workspace-mutations",
])

EDITOR_MUTATION_TASK = ("editor-merge-submission-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/core/src/editor.rs", "--file", "crates/core/src/document_edit.rs",
    "--file", "crates/core/src/write.rs", "--file", "crates/application/src/editor.rs",
    "--file", "crates/application/src/lib.rs", "--cap-lints", "false", "--jobs", "2",
    "--re", "Document::(edit_source|quick_body_plan|edit_quick_segments)|marker_segment_start|trim_trailing_newlines|patch|scalar_comment|EditorSession::|EditEvidence::|EditSession::|EditConflictReview::|WritePlan::(parse_journal|render_journal|missing_tag_targets|edit_evidence)|Coordinator.*(begin_edit|begin_module_edit|prepare_edit|review_edit_conflict|read)",
    "--test-workspace", "true", "--test-tool", "nextest",
    "--output", "target/quality/editor-mutations",
])

RESOLUTION_MUTATION_TASK = ("conflict-resolution-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/core/src/write.rs",
    "--file", "crates/core/src/document.rs",
    "--file", "crates/application/src/resolution.rs", "--file", "crates/application/src/lib.rs",
    "--file", "crates/host-fs/src/resolution.rs", "--file", "crates/host-fs/src/lib.rs",
    "--cap-lints", "false", "--jobs", "2",
    "--re", "Document::parse_structure|WritePlan::(resolve|repair|from_repair|is_repair|parse_journal|render_journal)|ConflictReview::|Transaction::(verify_predecessor|supersedes|parse_journal)|Coordinator.*(commit|recover|review_conflict|check_provenance)|HostFs::(validate_lineage|load_pending|prepare_supersession|publish_resolution)|<impl WorkspaceIo for HostFs>::(superseded|supersede_pending|stage)",
    "--test-workspace", "true", "--test-tool", "nextest",
    "--output", "target/quality/resolution-mutations",
])


GRAPH_MUTATION_TASK = ("graph-edit-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120", "--file", "crates/core/src/graph_edit.rs",
    "--file", "crates/core/src/graph_geometry.rs", "--file", "crates/core/src/graph.rs", "--file", "crates/core/src/graph_store.rs",
    "--file", "crates/core/src/graph_narrative.rs", "--file", "crates/core/src/graph_view.rs",
    "--file", "crates/application/src/graph_store.rs", "--file", "crates/application/src/lib.rs",
    "--file", "crates/application/src/graph_resolution.rs",
    "--file", "crates/application/src/graph_workspace.rs",
    "--file", "crates/host-fs/src/graph_store.rs", "--file", "crates/host-fs/src/lib.rs",
    "--file", "crates/host-fs/src/resolution.rs", "--cap-lints", "false", "--jobs", "2",
    "--re", "NodeGeometry::|Occurrence::(geometry|set_geometry)|GeometryFields|check_node_coordinates|present_geometry|GraphState::|GraphWritePlan::|GraphTransaction::|GraphSession::|GraphWorkspace::|GraphReceipt::|GraphConflictReview::|TransactionRecord::|ordered|insert_timeline|set_event|set_event_date|reorder_timeline_group|split_timeline|join_timeline|create_track_with_event|add_free_child|set_free_child_date|change_timeline_direction|set_track_position|set_schedule|deterministic_segment|check_label|unique_map|node_mut|insert_new|Graph::validate|acyclic|Coordinator.*(load_graph|commit_graph|recover_graph|review_graph_conflict|check_graph_provenance|check_graph_workspace|graph_completed|execute_graph|ensure_no_pending|was_completed|commit|recover)|HostFs::(replace_file|validate_lineage|load_pending|prepare_supersession|publish_resolution)|validate_journal|<impl (GraphIo|WorkspaceIo) for HostFs>::(read_graph|replace_graph|sync_graph|stage|supersede_pending)",
    "--test-workspace", "true", "--test-tool", "nextest",
    "--output", "target/quality/graph-mutations",
])


GEOMETRY_MUTATION_TASK = ("geometry-protocol-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/core/src/graph_geometry.rs", "--file", "crates/core/src/graph_edit.rs",
    "--file", "crates/core/src/graph.rs", "--file", "crates/core/src/recycle.rs",
    "--file", "crates/application/src/recycle_transaction.rs", "--file", "crates/application/src/recycle_resolution.rs",
    "--file", "crates/application/src/recycle.rs", "--file", "crates/application/src/recycle_store.rs",
    "--file", "crates/application/src/graph_store.rs", "--file", "crates/native/src/runtime/recycle.rs",
    "--cap-lints", "false", "--jobs", "2", "--test-tool", "nextest",
    "--re", "NodeGeometry::|Occurrence::(geometry|set_geometry)|check_node_coordinates|present_geometry|GraphState::with_geometry|GraphRecyclePlan::restore_into_with_geometry|parse_geometry|present_string|RecycleArchive::validate|Coordinator.*verify_recycle_creation|State::removal_review|RecycleTransaction::(envelope_schema|geometry_evidence|parse_journal|render_journal|parse_resolution|render_resolution)|TransactionRecord::parse_journal|present_choices|checked_geometry",
    "--cargo-arg=--package=dian-core", "--cargo-arg=--package=dian-application",
    "--cargo-arg=--package=dian-host-fs", "--cargo-arg=--package=dian-native",
    "--cargo-arg=--lib", "--cargo-arg=--test=graph_geometry_contract",
    "--cargo-arg=--test=graph_store_contract", "--cargo-arg=--test=recycle_store_contract",
    "--cargo-arg=--test=runtime_contract", "--cargo-arg=--test=recycle_contract", "--cargo-arg=--test=recycle_resolution_contract", "--cargo-test-arg=-E",
    "--cargo-test-arg=binary(graph_geometry_contract) | binary(recycle_contract) | test(geometry) | test(recycle::tests::) | test(created_empty_point) | test(point_recycle_choices) | test(empty_node) | test(record_dispatch_enforces_header_and_total_budgets_before_parsing) | test(recycle_choice_round_trip_admits_the_exact_total_journal_budget)",
    "--output", "target/quality/geometry-mutations",
])


CANVAS_MUTATION_TASK = ("canvas-history-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/core/src/graph_delta.rs", "--file", "crates/core/src/preview.rs",
    "--file", "crates/application/src/history.rs", "--file", "crates/native/src/runtime/history.rs",
    "--cap-lints", "false", "--jobs", "2", "--test-tool", "nextest",
    "--cargo-arg=--package=dian-core", "--cargo-arg=--package=dian-application",
    "--cargo-arg=--package=dian-host-fs", "--cargo-arg=--package=dian-native",
    "--cargo-arg=--lib", "--cargo-arg=--test=history_contract", "--cargo-arg=--test=recycle_contract",
    "--cargo-arg=--test=preview_contract", "--cargo-arg=--test=runtime_contract",
    "--cargo-test-arg=-E", "--cargo-test-arg=binary(history_contract) | binary(recycle_contract) | binary(preview_contract) | test(history_) | test(empty_node) | test(visible_previews)",
    "--output", "target/quality/canvas-mutations",
])


RECYCLE_MUTATION_TASK = ("recycle-domain-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/core/src/recycle.rs", "--package", "dian-core", "--test-package", "dian-core",
    "--cap-lints", "false", "--jobs", "2", "--test-tool", "nextest",
    "--re", "check_batch_ids|PointBatch::(new|ids|validate_against)|BatchVisitor>::visit_seq|for PointBatch>::deserialize|RecycleTarget::points|GraphRecyclePlan::(new|parse|render|restore_into|restore_reparented|place_branch|roots)|expected_schema|nearest_surviving_ancestor|affected_parent_edges|affected_timechain_links|removal_closure|node_children|require_vacant",
    "--output", "target/quality/recycle-mutations",
])


BACKUP_MUTATION_TASK = ("backup-boundary-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/core/src/backup.rs", "--file", "crates/host-fs/src/backup.rs",
    "--file", "crates/core/src/backup/stream.rs", "--file", "crates/application/src/backup.rs",
    "--file", "crates/native/src/backup.rs",
    "--cap-lints", "false", "--jobs", "1", "--test-workspace", "true", "--test-tool", "nextest",
    "--re", "WorkspaceBackup::|BackupEntry::|checked_path|validate_workspace_relative_path|inspect|inspect_backup|budget|encode|decode|HostFs::(export_backup_with|restore_backup_with|capture_backup)|walk|reject_workspace_parent|Counting::|BackupRuntime::|CallbackBackup::|for CallbackBackup|capture|export_workspace|restore_workspace|check|append|read|write|flush|serialize|verify|hex",
    # Keep every backup contract and both executors, including core-only iterations.
    # Unrelated recycle-history tests were timing out under the old concurrent run.
    "--cargo-arg=--package=dian-core", "--cargo-arg=--package=dian-application",
    "--cargo-arg=--package=dian-host-fs", "--cargo-arg=--package=dian-native",
    "--cargo-arg=--lib", "--cargo-arg=--test=backup_contract",
    "--cargo-arg=--test=backup_stream_contract", "--cargo-arg=--test=portable_backup_contract",
    "--cargo-arg=--test=backup_boundary_contract", "--cargo-arg=--test=resource_workspace_contract",
    "--cargo-test-arg=-E",
    "--cargo-test-arg=binary(~backup) | test(backup::tests::) | test(backup_tests::) | test(incomplete_restore_blocks)",
    "--output", "target/quality/backup-stream-mutations",
])

DRAFT_MUTATION_TASK = ("draft-recovery-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/application/src/draft.rs", "--file", "crates/application/src/editor.rs",
    "--file", "crates/native/src/runtime.rs", "--file", "crates/native/src/lib.rs",
    "--cap-lints", "false", "--jobs", "1", "--test-tool", "nextest",
    "--re", "DraftFields::|EditDraft::|Coordinator.*restore_draft|EditSession::restore|WorkspaceRuntime::(checkpoint_draft|prepare_draft_restore|accept_draft_restore)|inspect_edit_draft",
    "--cargo-arg=--package=dian-application", "--cargo-arg=--package=dian-host-fs",
    "--cargo-arg=--package=dian-native", "--cargo-arg=--lib",
    "--cargo-arg=--test=draft_contract", "--cargo-arg=--test=runtime_contract",
    "--cargo-test-arg=-E", "--cargo-test-arg=binary(draft_contract) | test(draft_tests::)",
    "--output", "target/quality/draft-mutations",
])

PUBLICATION_MUTATION_TASK = ("exclusive-publication-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/native/src/publication.rs", "--cap-lints", "false", "--jobs", "1",
    "--test-tool", "nextest", "--cargo-arg=--package=dian-native",
    "--cargo-arg=--test=publication_contract", "--output", "target/quality/publication-mutations",
])

TAG_MUTATION_TASK = ("tag-query-observation-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/core/src/document_tags.rs", "--file", "crates/core/src/graph_view.rs",
    "--file", "crates/core/src/document_links.rs", "--file", "crates/core/src/graph_edit.rs", "--file", "crates/core/src/graph.rs",
    "--file", "crates/application/src/search.rs", "--file", "crates/native/src/runtime/tags.rs",
    "--file", "crates/native/src/runtime/observation.rs",
    "--cap-lints", "false", "--jobs", "2", "--test-workspace", "true", "--test-tool", "nextest",
    "--re", "Document::(tag_source|mark_paragraphs|links)|module_reference|link_target|reference_budget|patch_field|change|GraphState::(focused_view|apply)|Graph::validate|TagSearch::|GraphWorkspace::(tag_source|query_tags)|matches|excerpt|State::(execute_tags|editor_payload|commit_edit_source|tag_editor|observe)|require_paragraph|search_payload",
    "--cargo-arg=--package=dian-host-fs",
    "--cargo-arg=--package=dian-native",
    "--cargo-test-arg=--test=tag_contract", "--cargo-test-arg=--test=graph_workspace_contract",
    "--cargo-test-arg=--test=runtime_contract",
    "--cargo-test-arg=--test=link_contract", "--cargo-test-arg=--test=graph_contract", "--cargo-test-arg=--test=graph_edit_contract",
    "--cargo-test-arg=--test=multitrack_contract", "--cargo-test-arg=--test=media_contract",
    "--output", "target/quality/tag-mutations",
])

RECYCLE_EXECUTION_MUTATION_TASK = ("recycle-execution-mutations", [
    "cargo", "mutants", "--gitignore", "true", "--minimum-test-timeout", "120",
    "--file", "crates/application/src/recycle_store.rs", "--file", "crates/host-fs/src/recycle_store.rs",
    "--file", "crates/application/src/resource_io.rs", "--file", "crates/application/src/graph_store.rs",
    "--file", "crates/application/src/recycle_resolution.rs",
    "--file", "crates/application/src/recycle_actions.rs",
    "--cap-lints", "false", "--jobs", "2", "--test-workspace", "true", "--test-tool", "nextest",
    "--re", "recycle|Recycle|Trash|trash|TransactionRecord::|Coordinator.*recover_any",
    # cargo-mutants 27.1 chooses baseline packages from mutated files only. Pin
    # both executors so application-only iterations discover all test targets.
    "--cargo-arg=--package=dian-native",
    "--cargo-arg=--package=dian-host-fs",
    "--cargo-test-arg=--test=resource_workspace_contract",
    "--cargo-test-arg=--test=recycle_store_contract",
    "--cargo-test-arg=--test=runtime_contract",
    "--cargo-test-arg=--test=journal_contract",
    "--cargo-test-arg=--test=recycle_resolution_contract",
    "--cargo-test-arg=--test=multitrack_migration_contract",
    "--output", "target/quality/recycle-active-mutations",
])


def verify_mutation_results(action):
    directory = ROOT / action[action.index("--output") + 1] / "mutants.out"
    outcomes = json.loads((directory / "outcomes.json").read_text())["outcomes"]
    baseline = [o for o in outcomes if o["scenario"] == "Baseline"]
    if len(baseline) != 1 or baseline[0]["summary"] != "Success":
        raise ValueError("Mutation baseline did not pass")
    mutants = [o for o in outcomes if o["scenario"] != "Baseline"]
    if not mutants or all(o["summary"] == "Unviable" for o in mutants):
        raise ValueError("Mutation run has no viable mutants; inspect build/runner failures")
    for outcome in outcomes:
        for phase in outcome["phase_results"]:
            status = phase["process_status"]
            if isinstance(status, dict) and "Failure" in status and status["Failure"] not in (4, 100, 101):
                raise ValueError(f"Mutation infrastructure failed: {outcome['log_path']}, exit {status['Failure']}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("gate", choices=["dev", "check", "ci", "device", "drag-release", "study-device", "release", "release-upgrade", "coverage", "mutate-write", "mutate-transactions", "mutate-workspace", "mutate-editor", "mutate-resolution", "mutate-graph", "mutate-geometry", "mutate-canvas", "mutate-recycle", "mutate-backup", "mutate-tags", "mutate-draft", "mutate-publication", "mutate-recycle-execution"])
    parser.add_argument("--iterate", action="store_true", help="Mutation gates only: skip previously caught/unviable mutants using cargo-mutants' saved outcomes")
    parser.add_argument("--phase", action="append", choices=DEVICE_PHASES, help="Device only: focused phase verification, reported separately from the full device gate")
    args = parser.parse_args()
    if args.iterate and not args.gate.startswith("mutate-"):
        parser.error("--iterate is only valid for mutation gates")
    if args.phase and args.gate != "device":
        parser.error("--phase is only valid for the device gate")
    report_name = "device-focused" if args.phase else args.gate
    os.chdir(ROOT)
    report = {
        "gate": report_name,
        "scope": "Rust core/application/executors/native and Android integration",
        "started_at": datetime.now(timezone.utc).isoformat(),
        "checks": [],
    }
    directory = ROOT / "target/quality"
    directory.mkdir(parents=True, exist_ok=True)
    report["status"] = "running"
    drag_gate = args.gate == "drag-release"
    if drag_gate:
        args.phase = ["drag-release", "canvas-gestures"]
    if args.phase:
        report["scope"] = "Focused Android phases only"
        report["selected_phases"] = args.phase
    save_report(directory, report_name, report)
    tasks = list(HOST_TASKS) if args.gate != "device" else []
    if args.gate == "device" or drag_gate:
        acceptance_report = "drag-release-acceptance" if drag_gate else None
        tasks = [("generated-ffi-four-abi", native_android), ("android-app-build", android_build), ("device-probe-build", build_probe), ("android15-acceptance", lambda: device_acceptance(args.phase, report_name=acceptance_report))]
    if args.gate == "study-device":
        report["scope"] = "Focused Redroid acceptance using previously verified debug APKs"
        tasks = [("cached-debug-apks", verify_cached_study_apks),
                 ("study-device-default", study_device_acceptance),
                 ("study-device-wide", lambda: study_device_acceptance(wide=True))]
    if args.gate == "release":
        tasks = [("four-abi-release-apk-elf", release_apk)]
    if args.gate == "release-upgrade":
        tasks = [("four-abi-release-apk-elf", release_apk), ("device-probe-build", build_probe), ("isolated-signed-upgrade", isolated_upgrade)]
    if args.gate == "coverage":
        tasks = [COVERAGE_TASK]
    if args.gate == "mutate-write":
        tasks = [MUTATION_TASK]
    if args.gate == "mutate-transactions":
        tasks = [TRANSACTION_MUTATION_TASK]
    if args.gate == "mutate-workspace":
        tasks = [WORKSPACE_MUTATION_TASK]
    if args.gate == "mutate-editor":
        tasks = [EDITOR_MUTATION_TASK]
    if args.gate == "mutate-resolution":
        tasks = [RESOLUTION_MUTATION_TASK]
    if args.gate == "mutate-graph":
        tasks = [GRAPH_MUTATION_TASK]
    if args.gate == "mutate-geometry":
        tasks = [GEOMETRY_MUTATION_TASK]
    if args.gate == "mutate-canvas":
        tasks = [CANVAS_MUTATION_TASK]
    if args.gate == "mutate-recycle":
        tasks = [RECYCLE_MUTATION_TASK]
    if args.gate == "mutate-backup":
        tasks = [BACKUP_MUTATION_TASK]
    if args.gate == "mutate-recycle-execution":
        tasks = [RECYCLE_EXECUTION_MUTATION_TASK]
    if args.gate == "mutate-tags":
        tasks = [TAG_MUTATION_TASK]
    if args.gate == "mutate-draft":
        tasks = [DRAFT_MUTATION_TASK]
    if args.gate == "mutate-publication":
        tasks = [PUBLICATION_MUTATION_TASK]
    if args.iterate:
        tasks = [(name, action + ["--iterate"]) for name, action in tasks]
        report["mutation_mode"] = "iterate: previously caught and unviable mutants skipped; other mutants retested"
    if args.gate in {"check", "ci"}:
        tasks.append(("rust-unused-dependencies", ["cargo", "machete"]))
        tasks.extend([
            ("android-ownership", android_ownership),
            ("kotlin-format", kotlin_format),
            ("kotlin-detekt", kotlin_detekt),
            ("generated-ffi-four-abi", native_android),
            ("kotlin-behavior-tests", kotlin_tests),
            ("android-app-build", android_build),
            ("device-probe-build", build_probe),
            ("android-lint", android_lint),
            ("shell-contracts", shell_contracts),
        ])
    if args.gate == "ci":
        deny_args = ["--offline"] if os.environ.get("CARGO_NET_OFFLINE", "").lower() in {"1", "true", "yes"} else []
        tasks.extend([
            COVERAGE_TASK,
            ("cargo-deny", ["cargo", "deny", *deny_args, "--locked", "check"]),
            ("kotlin-coverage", kotlin_coverage),
            ("compose-static", compose_static),
            ("four-abi-release-apk-elf", release_apk),
        ])
    for name, action in tasks:
        print(f"Running {name}", file=sys.stderr, flush=True)
        started = time.monotonic()
        result = {"name": name}
        try:
            if callable(action):
                action()
            else:
                environment = os.environ.copy()
                if len(action) > 1 and action[1] == "mutants":
                    environment["NEXTEST_TEST_THREADS"] = "8"
                    if name in {"backup-boundary-mutations", "draft-recovery-mutations", "geometry-protocol-mutations", "canvas-history-mutations", "transaction-recovery-mutations"}:
                        environment["NEXTEST_TEST_THREADS"] = "2"
                        # Exercise the real 64MiB boundaries without repeating slow
                        # debug JSON encoding for each mutant; strict lints remain on.
                        environment["CARGO_PROFILE_TEST_OPT_LEVEL"] = "1"
                subprocess.run(action, check=True, stdout=sys.stderr, stderr=sys.stderr, env=environment)
                if len(action) > 1 and action[1] == "mutants":
                    verify_mutation_results(action)
            result["status"] = "passed"
        except (OSError, ValueError, subprocess.SubprocessError) as error:
            result.update(status="failed", detail=str(error))
        result["seconds"] = round(time.monotonic() - started, 3)
        report["checks"].append(result)
        save_report(directory, report_name, report)
        if drag_gate and result["status"] != "passed":
            break
        if args.gate == "study-device" and name == "cached-debug-apks" and result["status"] != "passed":
            break
    statuses = {check["status"] for check in report["checks"]}
    report["status"] = "failed" if "failed" in statuses else (
        "incomplete" if "unimplemented" in statuses else "passed"
    )
    save_report(directory, report_name, report)
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return {"passed": 0, "failed": 1, "incomplete": 2}[report["status"]]


def save_report(directory, gate, report):
    temporary = directory / f"{gate}.json.tmp"
    temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n")
    temporary.replace(directory / f"{gate}.json")


if __name__ == "__main__":
    sys.exit(main())
