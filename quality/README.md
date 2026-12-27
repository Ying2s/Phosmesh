# Engineering Gates and Verification Policy

## 1. Canonical Task Graph & Offline Wrapper

- **Single entry point**: Run `python3 scripts/quality.py <gate>` or `just <gate>` ([Justfile](../Justfile)) from the project root using Python 3.11+. Helper modules under `quality/` (`contracts.py`, `android.py`, `release.py`, `jni_dex.py`, `device_run.py`, `release_device.py`) belong to this single task graph; never create a competing runner or second build graph.
- **Offline wrapper**: `./scripts/offline_test.sh <command>` ([offline_test.sh](../scripts/offline_test.sh)) unsets proxy variables, sets `CARGO_NET_OFFLINE=true`, preserves standard `~/.cargo` and `~/.gradle` caches, checks `git diff --check`, and delegates to [scripts/quality.py](../scripts/quality.py). Commands: `preflight`, `dev`, `check`, `ci`, `release`, `device`, `drag-release`, `study`, `release-upgrade`, `mutate <name> [--iterate]`, `all` (serial `ci` → `device` → installed APK SHA-256 readback → `release-upgrade`), and `gate <name>`.

## 2. Machine-Readable Report & Exit Contract

- Progress and tool logs stream to `stderr`; structured JSON reports emit to `stdout` and are written atomically to `target/quality/<gate>.json` (focused device runs write `target/quality/device-focused.json`).
- Reports initialize with `"status": "running"` and update after every check so an interrupted run never leaves a stale `"passed"` report behind. Only a completed `"passed"` report constitutes success.
- Exit codes: `0` = `passed`, `1` = `failed`, `2` = `incomplete`.

## 3. Gate Reference

| Gate | Scope & Required Checks |
| --- | --- |
| `dev` (6 checks) | `ownership-tests` (unit tests in `quality/test_*.py`, fails if zero or skipped), `ownership` (Cargo metadata inward graph, owner paths, workspace lint inheritance, Rust version parity against [toolchain.toml](toolchain.toml)), `rust-fmt`, `rust-clippy` (`--all-targets --locked -- -D warnings`), `rust-tests` (`cargo nextest` `--no-tests=fail`), `rust-doc-compile-and-tests`. |
| `check` (16 checks) | `dev` + `rust-unused-dependencies` (`cargo-machete`), `android-ownership` (FFI confined to `NativeBridge.kt`, `model` free of Android/FFI/data, no `MANAGE_EXTERNAL_STORAGE`), `kotlin-format` (`ktfmt --kotlinlang-style --dry-run`), `kotlin-detekt` (strict default + coroutines; [detekt.yml](detekt.yml) customizes only `@Composable` function naming; 0 findings), `generated-ffi-four-abi` (pinned `boltffi` CLI hash + 4-ABI source/artifact hash validation), `kotlin-behavior-tests` (JUnit 5 over `apps/android/model` JVM; zero/skipped fails), `android-app-build` (pinned `./kotlin` wrapper/CLI SHA-256 + explicit Gradle repackage + debug DEX class ownership + 4-ABI `.so` hash verification), `device-probe-build` (plus zero-AndroidX DEX check), `android-lint` (verifies `app`/`data`/`model` source owners are all present in the Lint model; 0 issues), `shell-contracts` (`bash -n` on `kotlin` and all non-build `.sh` scripts). |
| `ci` (21 checks) | `check` + `rust-coverage` (`cargo-llvm-cov`, **≥ 80%** production line floor excluding `/tests/` and `_tests.rs`), `cargo-deny` (advisories, licenses, bans, sources in [deny.toml](../deny.toml); passes `--offline` when `CARGO_NET_OFFLINE=true`), `kotlin-coverage` (JaCoCo over `apps/android/model/src` only, **≥ 75%** line floor; never claimed as Android UI/resource coverage), `compose-static` (positive/negative Lint control verifying `UnrememberedMutableState` is actively detected and absent from clean source), `four-abi-release-apk-elf` (isolated [boltffi.release.toml](../boltffi.release.toml) build, 4-ABI NDK-stripped ELF segment alignment check, `zipalign -P 16`, signed release APK, R8 final DEX JNI check via [jni_dex.py](jni_dex.py)). |
| `device` (4 checks, 27 phases) | `generated-ffi-four-abi`, `android-app-build`, `device-probe-build`, `android15-acceptance` across all 27 phases (`--phase <name>` runs a focused subset reported separately in `device-focused.json`). See [device-acceptance.md](../docs/engineering/device-acceptance.md). |
| `drag-release` | Build current app and platform probe, then run `drag-release` and `canvas-gestures` on Android 15. Check the rendered positions during release for ordinary, single-selection and group drags, one-step undo, fast overshoot and paused settling. See `drag-release.json` and `drag-release-acceptance.json`. |
| `study-device` (offline wrapper: `study`) | Verify the cached Debug APKs against the DEX build reports. Run `study`, `links`, `backup`, and `recycle-active` on Redroid and repeat `study` at wide-window density. The task restores the previous density after the wide run and writes `study-device-default.json` and `study-device-wide.json`. |
| `release` (1 check) | Generate the Release native bindings and verify a signed four-ABI APK without a device or a Debug build. |
| `release-upgrade` (3 checks) | `four-abi-release-apk-elf`, `device-probe-build`, `isolated-signed-upgrade` (exclusively owned Android 15 container verifying `versionCode` in-place upgrade, UID/workspace/SAF/private-state retention, and legacy backup restoration). See [release-readiness.md](../docs/engineering/release-readiness.md). |
| `coverage` (7 checks) | `dev` checks + `rust-coverage` (80% line floor). |
| `mutate-*` (14 gates) | Targeted Rust `cargo-mutants` suites (`--gitignore true --cap-lints false --test-tool nextest --minimum-test-timeout 120`): `mutate-write`, `mutate-transactions`, `mutate-workspace`, `mutate-editor`, `mutate-resolution`, `mutate-graph`, `mutate-geometry`, `mutate-canvas`, `mutate-recycle`, `mutate-recycle-execution`, `mutate-backup`, `mutate-tags`, `mutate-draft`, `mutate-publication`. Supports `--iterate` (explicitly recorded as iterative outcome reuse, never claimed as a fresh run). |

## 4. Enforced Architecture & Toolchain Contracts

- **Single toolchain version source**: [quality/toolchain.toml](toolchain.toml) pins Rust (`1.99.1`), JDK (`27`), JVM release (`25`), Kotlin CLI (`0.14.0-dev-4626` + wrapper/dist SHA-256), Android SDK (`min_sdk = 26`, `compile_sdk = 37`, `platforms/android-37.2`, `build_tools = 37.0.0`, `ndk = 29.0.14206865`), BoltFFI (`2e6320a6d92cb591d22b908477f3a47da7ebc9bc` + CLI SHA-256), Redroid digest, and SHA-verified quality JARs (`ktfmt`, `detekt`, `jacoco`). Drift against [Cargo.toml](../Cargo.toml), `rust-toolchain.toml`, `./kotlin`, or active `rustc` fails `ownership` / `android-app-build`.
- **Rust ownership & lints**: Every workspace member in [Cargo.toml](../Cargo.toml) must map in `contracts.OWNERS`, inherit `[workspace.lints]` (`unsafe_code = "forbid"`, strict `clippy::all`/`unwrap_used`/`expect_used`), and respect inward dependencies (`host-fs` → `application` → `core`; `native` → `application` → `core`, no `host-fs`).
- **Packaged app permissions**: Inspect Debug and Release app APKs with the pinned aapt2 after manifest merging. Reject unknown permission output or additions outside the reviewed set in [android.py](android.py), including network access and all-files management.
- **Release ELF & DEX ABI verification**: Release native libraries (`arm64-v8a`, `armeabi-v7a`, `x86`, `x86_64`) are verified for stripped symbols, `16 KiB` (`64`-bit) / `4 KiB` (`32`-bit) `PT_LOAD` alignment, and exact `boltffi` C-glue / Kotlin `external` / R8-kept callback consistency (`PlatformStorageCallbacks`, `BoltFfiErrorBufferException`) via `dexdump`.
- **Mutation verification rule**: `verify_mutation_results` requires a passing baseline, at least one viable mutant, and no infrastructure failures (unexpected exit codes). `unviable` mutants never count as test detections; running, interrupted, or missed outcomes never count as passing.

## 5. Device & Upgrade Acceptance Isolation Rules

- Device acceptance fixtures (`Acceptance-<UUID>`) are generated from checked Rust types (`crates/host-fs/examples/device_fixture.rs`), tracked in `target/quality/device-fixtures.json`, archived as `.tar.gz`, read back and verified before deleting **only** runner-owned fixture directories. Pre-existing user files are SHA-256 hashed before and after runs and must remain untouched.
- Focused `--phase` device runs, Redroid software-rendered measurements, and debug APK runs never substitute for full `device`, `ci`, `release-upgrade`, or physical phone/tablet acceptance.
- Local acceptance signing keys live under `~/.local/share/phosmesh/signing` (`0700` dir, `0600` files) and never enter version control or machine reports. GitHub Actions uses the main-only `android-signing` environment and a temporary signing directory.

## 6. Adapted Engineering Rules & Evidence Location

Adapted from `unsigned57/lomo` at commit `55233d2c4832386b3409c559e9d2e00e48a029fb` (practices rewritten for Phosmesh; Lomo's package identities, custom Detekt implementation, capability policies, hardcoded paths, script bodies, product workflows, and generated bindings are excluded):

- Verify facts in current source/manifests; explain invariants and failure boundaries before nontrivial changes.
- One owner per durable fact; inward dependencies only; generated bindings are build outputs; reject unsupported versions/identities with typed failures.
- Keep mutable Android UI state private with immutable state exposure; derived flows never mutate durable state.
- Edit CAS baselines come from the editor session and are never refreshed to bypass conflicts; UI effects require acknowledged operation identities.
- Never suppress structural lints or weaken checks; evaluate dependencies against upstream evidence before adoption ([dependencies.md](../docs/engineering/dependencies.md)).
- Tests assert observable behavior (merge, recovery, ordering, identities, bounds, cancellation) with real RED/GREEN evidence. Coverage is not a substitute for conflict/recovery or mutation verification.

> **Where verification results live**: Never append dated run snapshots, test counts, coverage figures, or APK hashes to this file. Latest verification runs, artifact SHA-256 digests, and remaining gaps are recorded in [../docs/handoff.md](../docs/handoff.md) and `target/quality/*.json`.
