# Architecture and Implementation Ownership

## 1. System Layering & Dependency Direction

Markdown bodies, versioned `.dian/` metadata, and controlled `assets/` are the authoritative sources of truth. Any future SQLite index is strictly a disposable, rebuildable search projection.

- **Product & identifier compatibility**: The display brand is **Phosmesh（光脉）**. Legacy technical identifiers (`com.dian.*` package names, `dian-*` Rust crates, and the `.dian/` metadata directory) are intentionally preserved for installation and workspace compatibility.
- **Dependency direction (enforced by [quality/contracts.py](quality/contracts.py) and [quality/android.py](quality/android.py))**:
  - Rust inward graph: `dian-host-fs` → `dian-application` → `dian-core`, and `dian-native` → `dian-application` → `dian-core`. `dian-core`, `dian-application`, and `dian-host-fs` must remain free of Android/NDK/JNI dependencies; `dian-native` must not depend on `dian-host-fs`; `dian-application` must not depend on concrete platform executors.
  - Android inward graph: `apps/android/app` → `apps/android/data` → `apps/android/model` + `apps/android/native-bindings` (generated, untracked). `apps/android/model` stays free of `android.*`, `com.dian.data`, and `com.dian.generated`; `apps/android/device-check` is an independent instrumentation probe using platform APIs only (no AndroidX).
  - Canonical quality orchestration lives solely in [scripts/quality.py](scripts/quality.py) (wrapped by [Justfile](Justfile) and [scripts/offline_test.sh](scripts/offline_test.sh)).

## 2. Module Ownership Matrix

### Rust Workspace Crates

| Crate & Path | Responsibility & Owned Facts | Key Modules |
| --- | --- | --- |
| `dian-core` ([crates/core](crates/core)) | Pure domain logic with zero I/O: checked identities/color/date, workspace manifest, Markdown front-matter & paragraph codecs, source-preserving edits/tags/links, 3-way line & document merge, write/repair/choice plans & journals, checked `GraphState` (schema 1–7, shared relation identity and presets, node geometry, multitrack narrative, association anchors, controls and canvas-owned free lines, deltas, visibility/breadcrumb projections), quick point creation, bounded read-only previews, graph recycle plans, streaming backup codecs, controlled media rules, `VideoDescriptor`, and conservative media reference auditing. | `identity.rs`, `workspace.rs`, `document.rs`, `document_edit.rs`, `document_tags.rs`, `document_links.rs`, `merge.rs`, `document_merge.rs`, `write.rs`, `editor.rs`, `graph.rs`, `graph_edit.rs`, `graph_geometry.rs`, `graph_lines.rs`, `shared_relations.rs`, `graph_narrative.rs`, `graph_store.rs`, `graph_delta.rs`, `graph_view.rs`, `point_creation.rs`, `preview.rs`, `recycle.rs`, `backup.rs`, `backup/stream.rs`, `media.rs` |
| `dian-application` ([crates/application](crates/application)) | Portable transaction orchestration & `WorkspaceIo` / `ResourceWorkspace<ResourceIo>` / `AssetIo` contracts: shared pending-slot commit/recovery & completed receipts, observer isolation, atomic scan publication with fingerprint reuse, workspace/path-bound `EditSession`, schema-1 uncommitted editor drafts, immutable conflict/graph/recycle reviews & 64-step predecessor lineage, disposable tag clouds & scoped all/any search, session undo/redo history & invalidation flags (`history_invalidated`), streaming backup coordination, fail-closed `OrphanAssetReview` / `delete_orphan_assets`, and `BackupPreflight`. | `lib.rs`, `resource_io.rs`, `scan.rs`, `editor.rs`, `draft.rs`, `resolution.rs`, `graph_store.rs`, `graph_resolution.rs`, `graph_workspace.rs`, `recycle.rs`, `recycle_transaction.rs`, `recycle_store.rs`, `recycle_resolution.rs`, `recycle_actions.rs`, `search.rs`, `history.rs`, `backup.rs`, `media.rs` |
| `dian-host-fs` ([crates/host-fs](crates/host-fs)) | Cooperative host filesystem executor: `File::try_lock` workspace lock, bounded reads, `.part` → sync → hard-link/rename exclusive publication, predecessor archive & receipt storage, host backup export/restore with `.dian/restore-incomplete` guard, host exclusive asset publication & guarded orphan deletion. Used for host execution, fixtures, and fault-injection tests. | `lib.rs`, `mount.rs`, `scan.rs`, `resolution.rs`, `graph_store.rs`, `recycle_store.rs`, `backup.rs`, `media.rs` |
| `dian-native` ([crates/native](crates/native)) | BoltFFI checked DTO facade (`WorkspaceRuntime`, `BackupRuntime`, `PlatformStorage`) and `publish_new_file` (`renameat2(RENAME_NOREPLACE)`). Serializes runtime commands via mutex, owns ephemeral session/search/review/orphan tokens, preflights links, delegates all durable decisions to `dian-application` / `dian-core`, and carries zero independent business authority. | `lib.rs`, `platform.rs`, `publication.rs`, `backup.rs`, `runtime.rs`, `runtime/history.rs`, `runtime/media.rs`, `runtime/observation.rs`, `runtime/points.rs`, `runtime/preview.rs`, `runtime/recycle.rs`, `runtime/tags.rs` |

### Android / Kotlin Modules

| Module & Path | Responsibility & Owned Facts | Key Types / Scope |
| --- | --- | --- |
| `model` ([apps/android/model](apps/android/model)) | Pure JVM/Kotlin immutable presentation state & interaction logic (zero Android/FFI/data dependencies): workspace/canvas/editor/draft/recycle/backup/media/tag/multitrack controllers, `ShapeGeometry` Minkowski rounded-box math, `SpatialGrid` & causal `LocalCollisionSolver` (`pinned` obstacles fixed; bounds/count violations rejected before Markdown creation), one-shot high-degree deadzone `AutoArrange`, variable-height `TimelineLayout` / `TimelineClusterLayout` / `TimelineRuler`, CommonMark-aligned `MarkdownMediaTarget` standalone media parser, unified gesture slop/arbitration, and workspace/canvas-serialized `PointCreation`. | `WorkspaceController`, `WorkspaceLayout`, `WorkspaceObservation`, `WorkspaceMedia`, `WorkspaceMultitrack`, `CanvasState`, `CanvasGesture`, `CanvasInteraction`, `ShapeGeometry`, `SpatialGrid`, `LocalCollisionSolver`, `AutoArrange`, `TimelineLayout`, `MarkdownMediaTarget`, `PointCreation`, `QuickEdit` |
| `data` ([apps/android/data](apps/android/data)) | Android resource execution & FFI consumer: `NativeBridge` (sole handwritten `com.dian.generated` consumer), `DianDocumentsProvider` (app-owned SAF provider with real file/dir sync), `SafResourceStore`, `FileResources`, `AssetResources`, `AssetStaging`, `BackupResources`, `AndroidWorkspaceRepository`, `AndroidMediaRepository`, `AndroidDraftRepository` / `PrivateDraftStore` (0600 atomic private cache), wire codecs, and foreground `WorkspaceChanges` directory observer. Explicit dispatch for `unchanged` and `external_graph_changed` replies. | `NativeBridge.kt`, `DianDocumentsProvider.kt`, `SafResourceStore.kt`, `AssetResources.kt`, `AssetStaging.kt`, `AndroidWorkspaceRepository.kt`, `AndroidMediaRepository.kt`, `AndroidDraftRepository.kt`, `PrivateDraftStore.kt`, `WorkspaceChanges.kt` |
| `app` ([apps/android/app](apps/android/app)) | Material 3 Expressive Compose UI (`PhosmeshTheme`, adaptive `WindowSizeClass`, `FoldSafeWorkspace`), single board recognizer (body/resize/pan/multitouch; selected-node Z-order; busy state blocks touch and accessibility; controller-epoch & finite-transform guards), editor/tag/link/conflict/recycle/backup/draft/orphan-media panels, media capture/playback pipelines (`MediaImagePipeline`, `MediaAudioRecorder`, `SingleAudioPlayer`, `MediaVideoPipeline`), and minimal R8 [proguard-rules.pro](apps/android/app/proguard-rules.pro). | `PhosmeshApp.kt`, `MainActivity.kt`, `CanvasPanel.kt`, `GraphBoard.kt`, `GraphNode.kt`, `DetailPanel.kt`, `MarkdownPreviewParser.kt`, `OrphanMediaPanel.kt`, `RestoreOptions.kt` |
| `native-bindings` ([apps/android/native-bindings](apps/android/native-bindings)) | Untracked BoltFFI-generated Kotlin bindings (`com.dian.generated.DianNative`). Consumed solely by `NativeBridge.kt`. | `DianNative.kt` (generated) |
| `device-check` ([apps/android/device-check](apps/android/device-check)) | Independent instrumentation probe APK targeting `com.dian.app` via platform APIs (`UiAutomation`, SAF picker, exclusive `Acceptance-<UUID>` fixtures). Zero AndroidX dependencies. | `DianInstrumentation.kt` and phase suites |

## 3. Core Domain Invariants & Failure Boundaries

1. **Identity separation**: `WorkspaceId`, `ModuleId` (shared note content), `OccurrenceId` (canvas placement/layout/pin/collapse/subcanvas ownership), `CanvasId`, `TrackId`, paragraph/block ID, and `OperationId` are distinct validated identities. Parent trees and subcanvas containment must be acyclic; general relationships may cycle. In schemas 6 and 7, a workspace RelationId may have zero or more EdgeId displays. Display endpoints must match the ordered ModuleId pair. Removing a display keeps the relation and protects its endpoint documents.
2. **Baseline vs. replacement guard**: The three-way merge common baseline originates strictly from the `EditSession` open snapshot; the replacement guard is the observed file state at preparation/commit time. Neither document merge nor graph rebinding may silently refresh an edit baseline to bypass an external conflict.
3. **Single-slot serialized transactions**: Documents, graphs, and recycle operations share `.dian/pending.jsonl`, `.dian/completed/<operation>.jsonl`, and `.dian/superseded/<operation>.jsonl`. `VerifiedWrite` certifies byte equality only; durability requires staging the journal before publication, rechecking the guard, syncing file + parent directory, reading back exact bytes, and writing the completion receipt. Observers never publish pending intermediate states.
4. **Two-transaction creation boundary**: Creating a new module and adding its canvas occurrence are two separate durable transactions. Failure of the graph step leaves an unreferenced module on disk (accessible from the library) and is surfaced explicitly to the user.
5. **Cooperative locking & non-CAS honesty**: Host locks serialize cooperating executors only. Both host-fs and SAF perform final reread and rename/replace as separate syscalls, so neither provides atomic CAS against noncooperating external editors. Unverified third-party SAF providers are rejected before workspace writes.
6. **Fail-closed media & orphan protection**: `OrphanAssetReview` and `delete_orphan_assets` protect assets referenced by live Markdown (including unused reference definitions and raw literal/escaped targets), trash archives, pending journals, local drafts, and live video descriptors/posters. Ambiguous targets (such as encoded path separators or `%XX`/whitespace ambiguities) and missing referenced `.video.json` descriptors block orphan deletion fail-closed. Android `MarkdownMediaTarget` aligns standalone preview parsing with CommonMark rules.
7. **Restore completeness & ephemeral tokens**: `.dian/restore-incomplete` blocks mounting and open-handle operations in both host-fs and `ResourceWorkspace`. Native session/review/search/orphan tokens pin exact reviewed guards and fail with `StaleSession` or typed protocol errors when superseded or expired.

## 4. Durable Schema & Budget Registry

All constants below are enforced in `crates/core`, `crates/application`, and `crates/native`.

### Core & Resource Schemas

| Artifact / Protocol | Current Supported Schemas | Size / Structural Bounds |
| --- | --- | --- |
| Workspace manifest (`.dian/workspace.json`) | `1` (`WORKSPACE_SCHEMA = 1`) | `4096` B (`MAX_WORKSPACE_BYTES`) |
| Markdown document front matter | `1` (`DOCUMENT_SCHEMA = 1`) | `4 MiB` (`MAX_DOCUMENT_BYTES`) |
| Graph file (`.dian/graph.json`) | `1` (legacy), `2` (`NodeGeometry`), `3` (multitrack timeline), `4` (line tools), `5` (endpoint anchors), `6` (shared relations), `7` (relation presets) | `4 MiB` (`MAX_GRAPH_BYTES`). `NodeGeometry` supports circles, rounded rectangles, and capsules at sizes `96.0–480.0` with presets `96`, `160`, and `240`. Circles require equal width and height. Node coordinates, free endpoints, and control offsets are bounded by `1,000,000.0`. Each relationship has up to `16` strictly ordered control points. Each end may have an explicit clockwise angle in whole degrees from 0 to 359. |
| Core document write journal | `1` (ordinary), `2` (merged session), `3` (body-marker repair), `4` (explicit edit choice) | `100,664,320` B (`24 * 4 MiB + 1024`, `MAX_JOURNAL_BYTES`) |
| Core graph write journal | `1` | `50,332,672` B (`12 * 4 MiB + 1024`, `MAX_GRAPH_JOURNAL_BYTES`) |
| Recycle archives & trash catalog | Archives `1..=8`, catalog `1` | Core `4 MiB`, workspace archive `16 MiB`, content `8 MiB`, batch points `4096`, catalog `4 MiB` |
| Uncommitted editor draft | `1` | `16 MiB` serialized (`MAX_DRAFT_BYTES`), `4 MiB` raw inputs; Android stores up to `16` workspaces |
| Portable workspace backup | `1` (streaming hex + SHA-256) | `50,000` entries, `64 MiB` raw source, `192 MiB` encoded archive, depth `32`, `64 KiB` chunks (`BACKUP_CHUNK_BYTES`) |
| Video descriptor (`.video.json`) | `1` (`VIDEO_DESCRIPTOR_SCHEMA = 1`) | `8 KiB` (`MAX_VIDEO_DESCRIPTOR_BYTES`) |

### Workspace Transaction Envelopes (`.dian/pending.jsonl`)

Line 1 header budget: `4096` B (`MAX_HEADER_BYTES`); shared transaction total budget: `100,668,417` B (`MAX_TRANSACTION_BYTES`); graph transaction budget: `50,336,769` B (`MAX_GRAPH_TRANSACTION_BYTES`); predecessor archive chain depth: `64` (`MAX_RESOLUTION_DEPTH`).

| Envelope Schema | Purpose | Notes |
| --- | --- | --- |
| `v2` / `v3` | Document write / document conflict supersession | `v1` (no `workspace` ID) is rejected and preserved; `v3` carries `supersedes` |
| `v4` / `v5` | Graph write / graph conflict supersession | `v5` carries `supersedes` |
| `v6` / `v7` | Occurrence/module recycle / recycle conflict supersession | `CompleteOriginal` / `RestoreBefore` whole-operation choices |
| `v8` / `v9` | Cross-version `schema 1 → schema 2` restore / supersession | Explicit per-occurrence `NodeGeometry` evidence (`≤ 4 MiB`) |
| `v10` / `v11` | Single point & created-point cleanup recycle / supersession | Created-point deletion requires matching receipt, unchanged blank source, unique ref |
| `v12` / `v13` | Batch point recycle (`PointBatch`) / supersession | Up to `4096` points per batch |
| `v14` / `v15` | Recycle / supersession for graph schemas `3` through `7` | Covers multitrack structure, line geometry and shared relation removal and restoration |
| `v16` | Permanent top-level canvas deletion | Records the exact graph baseline and exclusive Markdown identities, paths, and SHA-256 fingerprints. No Markdown body or recycle archive is stored. |

### Query, Preview, Media & Runtime Budgets

- **Workspace scan**: `20,000` documents, `128 MiB` total source, `100,000` enumerated entries, depth `64`, relative path `1024` UTF-8 bytes.
- **Tag search & cloud**: `64` query tags, `1024` B query text, `100,000` hits (`MAX_SEARCH_HITS`), `20,000` cloud tags (`MAX_CLOUD_TAGS`), `100` items/page in native pagination.
- **Trash listing**: `1024` items (`MAX_TRASH_REVIEW_ITEMS`), `32 MiB` combined catalog + archive bytes (`MAX_TRASH_REVIEW_BYTES`).
- **Markdown links & previews**: `10,000` links/doc, `65,536` B reference expansion, `4096` B link URL; read-only text preview `1024` scalars / `512 KiB` batch; card preview `8` blocks, `240` scalars/block, `16` spans/block, `4` media items, `256` label scalars.
- **Session history**: `100` steps (`MAX_HISTORY_STEPS`), `32 MiB` (`MAX_HISTORY_BYTES`).
- **Controlled media (`assets/`) & native wire**: `8 MiB` image, `16 MiB` audio or PDF, `1 MiB` video poster, `20,000` managed assets, `1,024` cleanup candidates, `64 KiB` asset I/O chunks (`ASSET_CHUNK_BYTES`), `1024` B media path; native `16 MiB` source / `64 MiB` wire.

## 5. Platform Storage, Native Publication & Release ABI

- **Exclusive new-file publication**: Android SELinux forbids untrusted apps from creating hard links. `DianDocumentsProvider` + `SafResourceStore` stage complete synced bytes and publish new files through the narrow `crates/native/src/publication.rs` primitive calling `rustix` `renameat2(RENAME_NOREPLACE)`, returning typed `Storage`/`Input` errors or `false` on occupied destinations without fallback overwrites.
- **R8 & release verification**: R8 code shrinking remains enabled. [apps/android/app/proguard-rules.pro](apps/android/app/proguard-rules.pro) preserves only `com.dian.generated.PlatformStorageCallbacks.{free,clone,perform}` and `com.dian.generated.BoltFfiErrorBufferException.<init>(byte[])`. Release gates verify stripped 4-ABI ELFs (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64` with `16 KiB` 64-bit / `4 KiB` 32-bit segment alignment), `zipalign -P 16`, signature schemes, and final APK DEX conformance against generated C glue (`quality/jni_dex.py`).

## 6. Known Unimplemented Scope & External Acceptance Boundaries

- **Unimplemented software scope**: Derived SQLite search index (search runs over admitted in-memory snapshots), automated repair of damaged transaction journals / damaged front matter / non-UTF-8 files, graph three-way merge, multi-file atomic graph+content transactions, and retention/compaction policies for `.dian/superseded/` and `.dian/completed/`.
- **External environment boundaries**: Redroid virtual acceptance runs software rendering with SELinux Disabled. Physical phone/tablet/foldable layout ergonomics, real camera/microphone/external-video intent workflows, IME/haptics, SELinux-enforcing behavior, and sustained thermal/battery consumption remain physical-device acceptance responsibilities.

## 7. Domain Specification Index

- **Workspace & Documents**: [workspace-reconciliation.md](docs/protocols/workspace-reconciliation.md), [write-protocol.md](docs/protocols/write-protocol.md), [host-transactions.md](docs/protocols/host-transactions.md), [editor-sessions.md](docs/protocols/editor-sessions.md), [conflict-resolution.md](docs/protocols/conflict-resolution.md), [document-repair.md](docs/protocols/document-repair.md), [draft-recovery.md](docs/protocols/draft-recovery.md)
- **Graph, Canvas & Timeline**: [graph-operations.md](docs/protocols/graph-operations.md), [graph-persistence.md](docs/protocols/graph-persistence.md), [graph-resolution.md](docs/protocols/graph-resolution.md), [geometry-restoration.md](docs/protocols/geometry-restoration.md), [canvas-interaction-plan.md](docs/design/canvas-interaction.md)
- **Data Protection & Retrieval**: [data-protection.md](docs/protocols/data-protection.md), [recycle-actions.md](docs/protocols/recycle-actions.md), [recycle-resolution.md](docs/protocols/recycle-resolution.md), [tag-search.md](docs/protocols/tag-search.md)
- **Android & Verification**: [android-integration-plan.md](docs/engineering/android-integration.md), [material3-expressive.md](docs/design/material3-expressive.md), [device-acceptance.md](docs/engineering/device-acceptance.md), [release-readiness.md](docs/engineering/release-readiness.md), [quality/README.md](quality/README.md)
- **Status & Evidence Logs**: [docs/status.md](docs/status.md), [docs/handoff.md](docs/handoff.md)
