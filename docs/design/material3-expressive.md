# Material 3 Expressive interface

The Android presentation uses the existing pinned Compose Material3 1.5.0-rc01 APIs.
`PhosmeshTheme` supplies `MaterialExpressiveTheme`, `MotionScheme.expressive()`, the
Expressive default type scale and shared rounded shapes. Android 12+ uses system dynamic
light/dark palettes; older devices use complete paired green light/dark schemes. The
platform launch theme also has a dark resource variant.

`ExpressiveButton` centralizes medium primary actions and the Material animated pressed
shape. Secondary actions, fields, chips, dialogs, dividers and progress remain Material3
components under the same theme. `AppSpace` owns the shared 8dp spacing scale. Home uses
an adaptive lazy card grid; the library uses the current clickable Expressive list API.
All editor, backup, trash, conflict, search, tag and recovery panels inherit this theme.
Welcome actions stay outside the scrolling introduction, so directory reauthorization
remains reachable when error and recoverable-draft banners reduce the available height.

`AppWorkspace` computes WindowSizeClass from actual available pane dimensions. At 600dp
and above it provides workspace navigation or a module list alongside the editor. Unsaved
changes disable module switching. Forms and reading content are capped at 1040dp. Actions
wrap in the library/editor; the graph toolbar scrolls horizontally. Edge-to-edge system
bars, safe drawing and keyboard insets are applied once. `FoldSafeWorkspace` observes
WindowManager folding features and puts content on the larger unobstructed side of a
separating fold or opaque hinge, computing size classes after that exclusion.

The durable invariant is unchanged: Rust owns graph/document identities, transactions,
merging and recovery. The UI never acknowledges a save, drops a missing reference or
resolves a conflict on its own. Module/tag colors remain user data: graph-node text uses
the higher-contrast black/white foreground for its actual fill, and cloud colors are
swatches alongside theme-colored labels. Graph backgrounds and edges use theme roles.

The welcome introduction scrolls independently of its fixed create/open actions, keeping
reauthorization reachable even with storage-error and recoverable-draft banners. Resume
events also schedule a read-only compensation scan: a quick pause/resume need not pass
through stop/start. A JVM regression verifies that the new snapshot is admitted without
replacing the original editor baseline or unsaved input, and that background scans stay off.

## Verification & Boundaries

- **Automated gates**: Verified through `python3 scripts/quality.py check` / `ci` (Compose static `UnrememberedMutableState` control, Kotlin format/Detekt, Android Lint) and `python3 scripts/quality.py device` (Android 15 Redroid layout, rotation, observation compensation, and 10,000-module / 200-node baseline). See [handoff.md](../handoff.md) for current run records.
- **UI-only pass isolation**: Per [AGENTS.md](../../AGENTS.md), UI refinements stay within `apps/android/app` while preserving `crates/*`, `apps/android/data`, `apps/android/model`, and `apps/android/device-check` accessibility/text contracts.
- **Unverified external targets**: Physical foldable hardware hinges, pre-API 31 runtime rendering, TalkBack manual accessibility, and sustained physical-device performance/battery remain physical-device acceptance items (see [physical-device-acceptance.md](../engineering/physical-device-acceptance.md)).
