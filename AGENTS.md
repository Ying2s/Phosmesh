# Phosmesh Engineering Guide

## 1. Authority & Entry

- User instructions override this guide. Implement authorized reversible work without repeated permission.
- Current source files and manifests own implementation facts; never rely on prior conversation memory or stale summaries.
- Read [ARCHITECTURE.md](ARCHITECTURE.md) for ownership, invariants, and schema budgets; read [quality/README.md](quality/README.md) for verification gates.
- For Codex / AGY handoffs, read [the product decisions and open questions](docs/agy-handoff.md) alongside [the verification ledger](docs/handoff.md). Recheck the current sources before implementation.
- Preserve existing edits; never discard uncommitted edits in `git status`.
- **Windows / WSL delivery for Codex and AGY**: The user opens deliverables on Windows. Keep user-facing files accessible from Windows and provide a copyable full Windows path in the reply. In WSL, use `wslpath -w` and verify readability where possible. A Linux-only link is insufficient.

## 2. Hard Operational Prohibitions

- **No auto-shutdown or quota workflows**: Never automatically shut down the computer after this or future projects finish. Never monitor quota usage, start quota-triggered pause workflows, or invoke shutdown scripts.
- **No Lomo code copying**: Adapted engineering practices originate from `unsigned57/lomo` at commit `55233d2c4832386b3409c559e9d2e00e48a029fb`. This guide is rewritten for Phosmesh; never copy Lomo-specific module names, custom rules, scripts, or business implementations.

## 3. Pre-Edit Research & Design Discipline

- Always inspect current workspace files, symbols, manifests, and callers with `rg` before editing.
- Explain the domain invariant and failure boundary before making substantial changes.

## 4. Ownership, Boundaries & Fail-Closed Rules

- **Language ownership**: Rust owns durable business facts, identity, codecs, merge/conflict planning, graph invariants, transactions, and recovery. Kotlin owns Android resources, lifecycle, Compose UI, gestures, and immutable presentation state; never duplicate durable business rules in Kotlin.
- **Inward dependencies**:
  - Rust: `host-fs` / `native` → `application` → `core`. Portable crates (`core`, `application`, `host-fs`) must remain free of Android/NDK/JNI and test without Android; `native` must not depend on `host-fs`.
  - Android: `apps/android/app` → `apps/android/data` → `apps/android/model` + `apps/android/native-bindings`. `apps/android/model` stays free of Android, FFI, and `data`; `apps/android/device-check` stays on platform APIs with zero AndroidX dependencies.
- **FFI confinement**: Keep JNI and generated-binding consumption strictly within `crates/native` and `apps/android/data/src/com/dian/data/NativeBridge.kt`. Generated bindings and native `.so` binaries remain untracked outputs.
- **Fail closed at boundaries**: Reject invalid schemas, versions, identifiers, graphs, paths, budgets, and parse failures at the boundary with typed errors. Never silently erase content, discard failures, refresh an edit baseline to bypass conflicts, or manufacture successful defaults.
- **Dependency hygiene**: Dependencies belong strictly in manifests and lockfiles (`Cargo.toml`, `Cargo.lock`, `apps/android/*/module.yaml`, `quality/toolchain.toml`).

## 5. Verification & Honest Reporting

- Test observable behavior, especially merge conflicts, deletion, recovery, graph cycles, exact budget limits, and interruption boundaries.
- Never suppress structural lint errors, weaken coverage floors, or disable checks merely to make builds pass.
- Run canonical checks from the project root (`python3 scripts/quality.py <gate>`, `just <gate>`, or `./scripts/offline_test.sh <cmd>`) and keep standard Cargo and Gradle caches in their normal locations.
- Report **implementation**, **verification**, and **integration readiness** separately. Record only checks actually executed after the final edit; missing tools, zero tests, skipped gates, or stale prior runs never constitute success.

## 6. Multi-Agent Handoff & Documentation Hygiene

- **UI-only isolation**: Multi-agent UI-only passes (Codex / Antigravity) must stay within `apps/android/app` while preserving `crates/*`, `apps/android/data`, `apps/android/model`, and `apps/android/device-check` accessibility and text contracts.
- **Specs vs. logs**: Keep `AGENTS.md`, `ARCHITECTURE.md`, `quality/README.md`, and living specifications in `docs/` timeless. Never append chronological event logs, phase labels, test counts, coverage percentages, or APK hashes into governance, architecture, or specification files; update them in place only when durable ownership, invariants, schemas, or gate rules change.
- **Handoff ledger**: After each finished change and gate run, prepend a dated handoff note to the top of [docs/handoff.md](docs/handoff.md) listing modified files, preserved selectors/boundaries, exact verified checks, and remaining integration gaps.
