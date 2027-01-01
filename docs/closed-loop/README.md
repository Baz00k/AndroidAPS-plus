# Closed-loop controller (Hovorka MPC)

AAPS+ adds an insulin-only Hovorka MPC closed-loop controller as an opt-in APS plugin, with a deterministic offline
harness, historical replay, an out-of-band shadow mode, and a tested database rollback path.

**Status:** Stages 0–6 are implemented on `feat/closed-loop-mpc`. The plugin and shadow mode are enforced disabled
outside engineering mode in a dev build (`config.isEngineeringMode() && config.isDev()`) and are never the default
APS. Neither the simulator nor replay is clinical validation.

## Architecture and module map

| Module / location | Build | Responsibility |
|---|---|---|
| `:plus:closedloop:core` (`plus/closedloop/core`) | Pure `jvm()` KMP, depends only on `:core:data` | Hovorka 2004 predictor and personalization, delivered-insulin propagator, fast EKF and slow bounded adaptation, move-blocked MPC solver and AAPS actuation mapper, post-optimizer `SafetySupervisor` and `SetFailureDetector`, proactive UAM tracker |
| `:plus:closedloop:sim` (`plus/closedloop/sim`) | Pure `jvm()` KMP test harness; no `:plugins:aps` dependency outside `jvmTest` | `aapsplus-mismatch-v1` plant and pre-committed cohort, in-tree Oref1 adapter, scenario runner, CGM/pump models, metrics, Nightscout/AAPS DB/AZT1D/JAEB Loop/MetaboNet/normalized readers, historical replay, shadow divergence analyzer, `replayCli`, `shadowReportCli`, and the out-of-process `simglucose` bridge (`plus/closedloop/sim/tools/simglucose_stdio_plant.py`) |
| `:plus:closedloop` (`plus/closedloop`) | Android library (`app.aaps.plus.closedloop`) | `HovorkaMpcPlugin` (`@IntKey(235)`, `APS` + `PluginConstraints`, Compose UI), `HovorkaMpcShadowPlugin` (`@IntKey(905)`, out-of-band shadow), `AapsHistoryReader` and shared `HovorkaCyclePreparer`, shadow NDJSON store, database rollback engine, and preference keys (`ClosedLoopDoubleKey`, `ClosedLoopBooleanKey`) |

Upstream wiring is limited to `settings.gradle` (the three module includes), `app/build.gradle.kts` (the plugin
dependency), `ContributedPluginsTest` order keys `235` and `905`, `app/src/testFull/resources/prefs-schema.txt`
(the four `closedloop_*` keys), `Algorithm.HOVORKA_MPC` in `APSResult.kt` and its database/persistence converters,
and `IsfForCarbs` isolation (`variable_sens = null`, `runningDynamicIsf = false`). `DATABASE_VERSION` remains `36`;
stock AAPS reads only `UNKNOWN`, `AMA`, `SMB`, and `AUTO_ISF`, so any `HOVORKA_MPC` rows must be purged with the
backup-and-delete rollback before installing stock AAPS in place (`adb install -r`, never uninstall).

### Instrumented tests

| File | Covers |
|---|---|
| `app/src/androidTest/kotlin/app/aaps/plus/closedloop/HovorkaMpcVirtualPumpTest.kt` | Happy-path loop wiring on `VirtualPumpPlugin`: stores `HOVORKA_MPC` with `variable_sens = null`, leaves `IsfForCarbs` on profile ISF, enforces LGS and SMB-disabled modes (3 tests) |
| `app/src/androidTest/kotlin/app/aaps/plus/closedloop/HovorkaMpcShadowAndRollbackTest.kt` | Hard shadow isolation, timeout/exception containment, and real Room SQLite rollback/backup preserving SMB and therapy rows (2 tests) |
| `app/src/androidTestPumps/dana/danars/kotlin/app/aaps/plus/closedloop/HovorkaMpcFaultScenarioTest.kt` | Composed Dana-i BLE emulator faults: TBR failure, SMB failure and one-shot `tempBasalFallback`, lost-answer/partial bolus reconciliation, restart and SMB interval gate (4 tests). Added to the `androidTestFull` and `androidTestPumpcontrol` source sets when `:pump:dana:danars` is in `settings.gradle` |

A sensor whose consecutive readings are more than 10 minutes apart leaves the plugin without an SMB while
that spacing is inside the 20-minute delta window, and a newest reading more than 20 minutes after the previous
one leaves it on basal only for that cycle (see [stage5-plugin.md](stage5-plugin.md)). AAPS itself interpolates
buckets from a spacing of more than 8 whole minutes; the 10-minute SMB and 20-minute basal thresholds are the
approved limits. A sensor whose own cadence is above 10 or 20 minutes stays in SMB-off or basal-only for as long
as it is used. This raises no notification: the reason of every cycle (live and shadow logs) and the status
screen say it, AAPS already reports data quality through `BgQualityCheck`, and the plugin runs only in an
engineering dev build. Whether the user should be alarmed about it is the maintainer's call.

Run instrumented tests only on an emulator you started: the tests clear app settings. Build with
`:app:assembleFullDebug :app:assembleFullDebugAndroidTest`, install on the emulator, then run a class with:

```bash
adb -s <serial> shell am instrument -w -r \
  -e class app.aaps.plus.closedloop.HovorkaMpcVirtualPumpTest \
  info.nightscout.androidaps.test/app.aaps.runners.AapsTestRunner
```

## Verification

Canonical full check:

```bash
./gradlew :plus:closedloop:core:jvmTest \
  :plus:closedloop:sim:jvmTest \
  :plus:closedloop:testDebugUnitTest \
  :app:testFullDebugUnitTest \
  :app:assembleFullDebug \
  :app:assembleFullDebugAndroidTest \
  :ios:shell:checkMigratedModules \
  --no-daemon
```

| Target | Gradle task | Notes |
|---|---|---|
| Controller core | `:plus:closedloop:core:jvmTest` | Multiplatform JVM tests (`commonTest` + `jvmTest`) |
| Sim harness | `:plus:closedloop:sim:jvmTest` | Includes Oref1 recorded-fixture replay, deterministic scenarios, replay/shadow tests; opt-in suites skip by default |
| Android library | `:plus:closedloop:testDebugUnitTest` | Plugin, history reader, cycle, Compose screen, shadow, log store, rollback |
| App integration | `:app:testFullDebugUnitTest` | `ContributedPluginsTest`, `PreferenceKeySnapshotTest`, app-level plugin checks |
| App builds | `:app:assembleFullDebug :app:assembleFullDebugAndroidTest` | Includes the instrumented test source sets |
| iOS migration guard | `:ios:shell:checkMigratedModules` | `:plus:closedloop:core` and `:plus:closedloop:sim` declare only `jvm()` and never link into the iOS shell |

### Opt-in benchmarks and cross-checks

`plus/closedloop/sim/build.gradle.kts` forwards these JVM system properties to the `:plus:closedloop:sim:jvmTest`
task. The corresponding tests skip unless the flag is `true`:

| Flag | Test(s) | Workload |
|---|---|---|
| `-Daaps.sim.fullCalibration=true` | `CohortCalibrationReportTest` | Full 11-subject × 14-day Stage 2 calibration report (Classic SMB and dynISF across all three modes) |
| `-Daaps.sim.mpcComparison=true` | `HovorkaMpcCohortComparisonTest` | Full 11-subject × 14-day paired Hovorka MPC vs Oref1 comparison across announced and unannounced modes |
| `-Daaps.sim.simglucoseCrossCheck=true` | `HovorkaMpcSimglucoseCrossCheckTest`, `SimglucoseCrossCheckTest` | 3-day out-of-process `simglucose==0.2.11` cross-checks on `adult#001..adult#003` (UVA/Padova S2008) |
| `-Daaps.sim.uvBin=<path>` | `SimglucoseStdioPlant` | Overrides the `uv` executable used for the simglucose bridge (default `uv` on `PATH`) |

```bash
./gradlew :plus:closedloop:sim:jvmTest --tests "*HovorkaMpcCohortComparisonTest*" \
  -Daaps.sim.mpcComparison=true --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*HovorkaMpcSimglucoseCrossCheckTest*" \
  -Daaps.sim.simglucoseCrossCheck=true --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*CohortCalibrationReportTest*" \
  -Daaps.sim.fullCalibration=true --no-daemon
```

The simglucose bridge invokes `uv run --python 3.11 --with "setuptools<81" --with "simglucose==0.2.11"`; neither
`simglucose` nor its cohort data is vendored. Gradle itself sets `aaps.sim.fixturesDir`, `aaps.sim.resDir`, and
`aaps.sim.toolsDir` for the JVM test task; they are not user flags.

## Command-line reports

Both CLIs run from `:plus:closedloop:sim`; see [replay.md](replay.md) for datasets, normalized schema, and report
fields, and [stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md) for the shadow log schema.

### `replayCli`

```bash
./gradlew :plus:closedloop:sim:replayCli -q --args="--help"
./gradlew :plus:closedloop:sim:replayCli -q \
  --args="--aaps-db $HOME/therapy/androidaps.db --zone Europe/Prague --replay --dyn-isf --out $HOME/therapy/report"
./gradlew :plus:closedloop:sim:replayCli -q \
  --args="--nightscout $HOME/therapy/nightscout --zone Europe/Prague --replay --out $HOME/therapy/report"
./gradlew :plus:closedloop:sim:replayCli -q \
  --args="--corpus $HOME/.cache/aaps-closedloop-datasets/azt1d --max-subjects 50 --replay --out $HOME/therapy/azt1d"
```

Input: exactly one of `--nightscout <dir>`, `--aaps-db <file or dir>`, or `--corpus <dir>` (with optional
`--format auto|nightscout|aaps-db|normalized|azt1d|jaeb-loop|metabonet`). Options: `--subject <id>`,
`--max-subjects <n>`, `--export-normalized <dir>`, `--zone <id>`, `--from <time>`, `--to <time>`,
`--period day|week`, `--out <dir>`, `--controller <class>`, `--max-basal <U/h>`, `--max-iob <U>`, `--tdd <U>`,
`--entry-units mmol|mg/dl`, `--insulin-peak <min>`, `--insulin-dia <h>`; flags `--replay`, `--dyn-isf`,
`--smb-always`, `--help`. Without `--replay` only the baseline is reported. `--out` and `--export-normalized`
refuse any directory inside a git checkout or worktree.

### `shadowReportCli`

```bash
./gradlew :plus:closedloop:sim:shadowReportCli --args="--help"
./gradlew :plus:closedloop:sim:shadowReportCli \
  --args="--input /path/to/shadow-logs --out /path/to/shadow-report.md --top 20"
```

`--input <file or dir>` accepts one `aapsplus-shadow-v1` `.ndjson`/`.ndjson.gz` file or a directory; `--out <file>`
writes Markdown (default prints it); `--top <n>` sets the largest-divergence list size.

## Zero patient data in the repository

No real person's therapy history — Nightscout exports, `androidaps.db` copies, shadow logs, normalized
`aapsplus-history-v1` copies, replay reports, or exported backups — may be committed or added anywhere in this
repository. Keep them outside every git checkout/worktree (for example under `~/therapy/` or
`~/.cache/aaps-closedloop-datasets/<name>/`). Tests use invented or synthetic data only. The report CLIs refuse
output paths inside a git checkout or worktree, and build output under `build/` is untracked and must stay that way.

## Documentation index

| Document | Contents |
|---|---|
| [plan.md](plan.md) | Goals, acceptance tiers, AAPS+-current safety checklist, stages 0–6, hazards, decisions |
| [replay.md](replay.md) | Historical readers, datasets, normalized `aapsplus-history-v1` schema, baseline and replay reports, personal baseline |
| [plant-calibration.md](plant-calibration.md) | Stage 2 `aapsplus-mismatch-v1` plant, cohort, profile derivation, Oref1 calibration, `simglucose` cross-check |
| [stage3-controller.md](stage3-controller.md) | Stage 3 pure-JVM Hovorka MPC core, estimator/adaptation/MPC design, paired 14-day benchmark |
| [stage4-safety-and-uam.md](stage4-safety-and-uam.md) | Stage 4 safety supervisor, occlusion detection, UAM layer, stress suite, paired benchmark |
| [stage5-plugin.md](stage5-plugin.md) | Stage 5 AAPS plugin, upstream seams, hazard mitigations, emulator verification |
| [stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md) | Stage 6 out-of-band shadow mode, `aapsplus-shadow-v1` schema, rollback procedure, transition protocol |

### Research (read-only background)

| Document | Contents |
|---|---|
| [research/aaps-integration-surface.md](research/aaps-integration-surface.md) | AAPS loop/constraints/pump/persistence integration surface and superseded legacy claims |
| [research/harness-options.md](research/harness-options.md) | Harness and plant options, reuse inventory, `simglucose` analysis, recommendation |
| [research/hovorka-and-camaps.md](research/hovorka-and-camaps.md) | Published Hovorka 2004 equations and Cambridge/CamAPS algorithm literature findings |
| [research/test-infrastructure-inventory.md](research/test-infrastructure-inventory.md) | Gradle module/test task inventory and CI wiring snapshot |
| [research/therapy-data-inventory.md](research/therapy-data-inventory.md) | Therapy model and data-source inventory snapshot |

### Inherited reference (read-only; do not edit)

| Document | Contents |
|---|---|
| [inherited/SPEC.md](inherited/SPEC.md) | Legacy engineering specification (AAPS integration section superseded; see its notice) |
| [inherited/equations.jsonl](inherited/equations.jsonl) | Pinned equation ledger with IDs and sources |
| [inherited/claims.jsonl](inherited/claims.jsonl) | Pinned claim ledger |
| [inherited/sources.jsonl](inherited/sources.jsonl) | Pinned source ledger |
