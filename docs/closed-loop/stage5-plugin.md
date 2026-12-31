# Stage 5 — Hovorka MPC AAPS Plugin

Stage 5 implements the pure-JVM Hovorka MPC core (`:plus:closedloop:core`, Stages 3–4) as a plain Android library
module (`:plus:closedloop`) that plugs into AndroidAPS as a first-class `APS` and `PluginConstraints` plugin
without modifying any upstream loop, command-queue, or pump-driver code. Module map and canonical verification
commands are in [README.md](README.md).

## Architecture

| Component | Path | Responsibility |
|---|---|---|
| Plugin & safety gate | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/HovorkaMpcPlugin.kt` | Metro-registered `APS` + `PluginConstraints` plugin (`@IntKey(235)`), mutex-serialized `invoke()` and `markInfusionSetChanged()`, NaN/input/output guards, constraint reading/publishing, `RT`/`APSResult` publication, and `StateFlow<HovorkaMpcUiState>` |
| Exact history reader | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/AapsHistoryReader.kt` | Reads confirmed + provisional boluses (excluding priming/invalid, 15-min skew clamping), exact-timestamp TBRs and extended boluses (splitting schedule-dependent overrides across diurnal basal changes, deduplicating `FAKE_EXTENDED`), causal 5-min extended-carb slices, and oldest-record cold-start coverage |
| UI state & host contract | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/HovorkaMpcUiState.kt` | Immutable UI state (`DecisionState`, `EstimatorState`, `SafetyState`, `SetFailureUiState`) and `HovorkaMpcControlSurface` |
| Compose status screen | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/compose/HovorkaMpcComposeContent.kt`, `HovorkaMpcViewModel.kt` | Native Material3 `PullToRefreshBox` status screen (pull-to-refresh matching `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSScreen.kt`; the redundant top **Refresh** button is removed, as in `HovorkaShadowComposeContent.kt`) displaying last decision, EKF/UAM state, safety supervisor overrides/constraints, and infusion-set failure state with an **Infusion Set Changed** reset button |
| Plugin preferences | `ClosedLoopDoubleKey.kt`, `ClosedLoopBooleanKey.kt` | Body weight (10–300 kg), optional TDD override (0 = cautious profile floor), unannounced-meals toggle, and diagnostics toggle, alongside shared AAPS safety keys (`ApsMaxBasal`, `ApsSmbMaxIob`, `ApsUseSmb` with its scene note, `ApsMaxSmbFrequency`, basal multipliers) |

The plugin is enforced disabled outside engineering dev builds (`!(config.isEngineeringMode() && config.isDev())`)
and never becomes the default APS. `:plus:closedloop:core` remains pure JVM (`jvm()` only), keeping `:ios:shell`
unaffected.

## Exact 7 Upstream Seams

All upstream edits are strictly confined to Chunk 1's 7 files (from `docs/closed-loop/research/aaps-integration-surface.md §7`):

1. `settings.gradle` — `include ':plus:closedloop'`
2. `app/build.gradle.kts` — `implementation(project(":plus:closedloop"))`
3. `app/src/test/kotlin/app/aaps/di/metro/ContributedPluginsTest.kt` — order key `235`
4. `app/src/testFull/resources/prefs-schema.txt` — registered the 4 exportable `closedloop_*` keys
5. `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt` — `Algorithm.HOVORKA_MPC`
6. `database/impl/src/commonMain/kotlin/app/aaps/database/entities/APSResult.kt` — DB enum `HOVORKA_MPC`
7. `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt` — `toDb()`/`fromDb()` branches preserving `GlucoseStatusSMB` and `RT`

Zero additional upstream files were modified.

## Safety Hazard Mitigations

Every runtime hazard identified in `docs/closed-loop/research/aaps-integration-surface.md` is enforced inside
`HovorkaMpcPlugin` and `AapsHistoryReader`:

- **Stale result prevention:** `lastAPSResult = null` executes at the start of `invoke()` under `cycleMutex` before any early-return check (disabled, missing profile, missing/stale/future/invalid CGM, hard limits, or rejected outputs).
- **Concurrency & lifecycle reset:** `cycleMutex` serializes `invoke()` (from `LoopPlugin` or UI pull-to-refresh) and `markInfusionSetChanged()`. `markInfusionSetChanged()` runs under `NonCancellable + Dispatchers.Default` so a user-initiated site reset completes even if the Compose tab leaves composition while waiting on the mutex. `onStop()` clears `lastAPSResult` and resets controller state, and switching active pump identity `(model, serialNumber)` resets the controller cleanly. `HovorkaMpcViewModel` catches non-cancellation exceptions (surfacing them in `statusMessage` without crashing the UI scope) and uses `compareAndSet` to suppress duplicate refresh triggers.
- **Cold-start fail-closed guard:** `AapsHistoryReader` sets `unknownPriorHistory = true` and `historyStartMs = oldestKnownMs?.coerceAtMost(nowMs) ?: nowMs`, so empty or fresh databases enforce the 180-minute cold-start cap (`maxIob = 0, smbAllowed = false`) until sufficient history accumulates.
- **NaN, invalid preference, and unconstrained sentinel rejection before `ConstraintObject`:** `getGlucoseStatusData()` catches `IllegalArgumentException` thrown by `GlucoseStatusCalculatorSMB`/`Round.roundTo` on `NaN` readings and rejects non-finite or `<= 0` glucose/deltas. `applyMaxIOBConstraints()` and `applyBasalConstraints()` fail closed to `0.0` on non-finite or invalid preferences/profile values. `invoke()` validates finiteness/bounds on `ApsSmbMaxIob`, `ApsMaxBasal`, `SafetyMaxBolus`, profile values, targets, `ConcentrationHelper.fromPump(activePump.baseBasalRate)`, IOB/meal data, preferences, constraints (explicitly rejecting `Double.MAX_VALUE` unconstrained sentinels), and final `ActuationCommand` fields before constructing `RT` or `APSResult`.
- **The SMB switch in force:** Every cycle, and `isSMBModeEnabled()`, read `SmbSwitch.inForce()` rather than the `ApsUseSmb` checkbox, so a running scene that turns SMB off stops the SMB of this plugin too (shadow mode included). The preference row carries the same scene note as OpenAPS SMB.
- **Readings behind the cycle (`HovorkaCyclePreparer.readingStreamState`):** 4.0.2 runs the loop also when the last hour holds few readings, so a cycle can sit right after a CGM gap. Two rules, both of which only remove insulin:
  - **More than 20 minutes with no reading, or none at all:** the cycle runs on the fallback the cold start uses (`maxIob = 0, smbAllowed = false`, `basalHoldLabel = "CGM_GAP"`), and `EstimatorMeasurement.gapActive` is true, so the EKF does not assimilate the reading as one of a stream, the slow adapter does not count it as a clean sample, the UAM tracker and the set-failure detector see the break, and the supervisor's stale branch holds delivery at the scheduled basal (or suspends it when the newest reading is low or falling). The reading itself is still passed as safety evidence, so the hypo floor and the hard suspend see it.
  - **More than 10 minutes between any two readings inside the last 20 minutes:** SMB only is suppressed; the basal authority is untouched. Above 8 minutes `createBucketedData5min` interpolates the readings in between and marks them `filledGap`, and `DeltaCalculator` reads them unfiltered, so `delta` and `shortAvgDelta` can be pure interpolation. Interpolation understates a fall, the direction that would let an SMB go out against a drop. The window matches `shortAvgDelta`'s 17.5 minutes, so the cycles that follow a long gap keep SMB off until their delta window holds only real readings. A single interpolated point can still reach the far edge of `shortAvgDelta` about three cycles after a gap; `delta` is clean from the second cycle on.
  - A sensor whose own cadence is above 10 or 20 minutes stays in SMB-off or basal-only for as long as it is used. Every such cycle says so in its reason and on the status screen; no notification is raised (see README).
- **Low-glucose wording:** `maxIob = 0` is not only the loop's LGS mode, so `MpcConstraints.basalHoldLabel` carries why delivery is held (`CGM_GAP`, `COLD_START`) and the mapper uses it instead of the "Low-glucose suspend" text, which would otherwise claim a hypo at a high glucose in a log or a shadow report.
- **Platform-unenforced constraints:** Every cycle reads `getMaxIOBAllowed()`, `getMaxBasalAllowed(profile)`, `isSMBModeEnabled(ConstraintObject(!tempBasalFallback, ...))`, `applyBolusConstraints(ConstraintObject(SafetyMaxBolus, ...))`, `ApsMaxSmbFrequency`, `ApsMaxMinutesOfBasalToLimitSmb`, and `activePump.pumpDescription` steps. LGS (`maxIob <= 0`), SMB disabled, `tempBasalFallback == true`, and post-quantisation joint TBR+SMB exposure (`positiveTbrDev + smb <= max(0, maxIob - currentIob)` across set, cancel, and no-change TBR intents) are enforced both inside `HovorkaMpcController`/`SafetySupervisor` and re-verified by `HovorkaMpcPlugin.validateCommand()`.
- **`tempBasalFallback` loop prevention:** Passing `!tempBasalFallback` to `isSMBModeEnabled` and verifying `smb == 0` during fallback guarantees `LoopPlugin`'s 1-second fallback triggers at most once.
- **Concentration scaling:** Pump base basal is converted via `ConcentrationHelper.fromPump(activePump.baseBasalRate)` (scaling U-200 and U-50 into insulin units) while pump steps come from `activePump.pumpDescription`.
- **Exact delivery, historical profile switches & causal carb accounting:** `AapsHistoryReader` loads the historical `EffectiveProfileSwitch` timeline across the 10-hour lookback, preserves exact sub-minute TBR/EB timestamps, splits percent TBRs and emulating/additive extended boluses across both diurnal schedule changes and profile switches, deduplicates `TB.Type.FAKE_EXTENDED`, includes provisional boluses in both `boluses` and `lastBolusTimeMs` while excluding priming/invalid rows, slices extended carbs causally up to `nowMs`, and passes `emptyList()` when `ClosedLoopBooleanKey.UnannouncedMeals` is enabled.
- **`IsfForCarbs` isolation:** `RT` always publishes `runningDynamicIsf = false` and `variable_sens = null`, leaving `IsfForCarbs` on the profile ISF.
- **`RT.smbAllowed` (shown only):** `ActuationCommand.smbAllowed` is set from the same conditions the SMB itself passes — the switch in force, max IOB, temp-basal fallback, solver fallback, the mapper's glucose threshold and interval gate, and every supervisor branch that blocks a bolus (stale CGM, hard and predictive hypo, hypo floor, set-failure cap, LGS, inter-bolus lockout) — whether or not the run asked for an SMB. The status screen reads the same flag, so it cannot disagree with the overview. An abort publishes no result at all; `LoopPlugin` then keeps the previous run's, which the overview shows until it is older than its valid minutes, as for every APS.
- **Set-failure recovery:** Sustained non-response enters `SetFailureState.DETECTED` (capping delivery at scheduled basal and suppressing SMB) until the user confirms **Infusion Set Changed** via the confirmation `AlertDialog` inside the Infusion Set card, calling `markInfusionSetChanged()`.

## Verification

### Automated Unit Tests & Builds (Passing)

Canonical Gradle commands are in [README.md](README.md#verification). Current aggregate unit-test totals are in
[stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md#verification); Stage 5's plugin suites are
`AapsHistoryReaderTest`, `HovorkaMpcCycleTest`, `HovorkaMpcPluginTest`, `HovorkaMpcResultStorageTest`, and
`HovorkaMpcScreenTest`. App unit tests (`ContributedPluginsTest`, `PreferenceKeySnapshotTest`), the app builds,
and `:ios:shell:checkMigratedModules` pass.

### Android Instrumented Tests & Live Emulator Verification (Passing on `Compat_API33`)

Both Android instrumented test suites passed 100% on Android 13.0 emulator `Compat_API33` (`emulator-5554`) with
zero `RetryRule` retries:

1. **Happy-path wiring on `VirtualPumpPlugin` — `OK (3 tests)` in 20.19 s:**
   ```bash
   adb -s emulator-5554 shell am instrument -w -r \
     -e class app.aaps.plus.closedloop.HovorkaMpcVirtualPumpTest \
     info.nightscout.androidaps.test/app.aaps.runners.AapsTestRunner
   ```
   - `closedLoop_enactsTbrAndSmb_storesHovorkaMpc_andLeavesIsfForCarbsOnProfile` — live `LoopPlugin` invoked `HovorkaMpcPlugin`, stored `HOVORKA_MPC` with `variable_sens = null` in Room DB, enacted elevated TBR + SMB on `VirtualPumpPlugin`, and left `IsfForCarbs` on the 45.0 mg/dL/U profile ISF.
   - `lgsMode_capsTbrAtBasal_andSuppressesSmb` — `RM.Mode.CLOSED_LOOP_LGS` (`maxIob == 0`) suppressed SMB and capped TBR at scheduled basal.
   - `smbDisabled_suppressesSmb_whileEnactingElevatedTbr` — `BooleanKey.ApsUseSmb = false` suppressed SMB while enacting elevated TBR.

2. **Composed delivery failure paths on `DanaRSPumpUnderTest` (Dana-i BLE5 emulator) — `OK (4 tests)` in 88.22 s:**
   ```bash
   adb -s emulator-5554 shell am instrument -w -r \
     -e class app.aaps.plus.closedloop.HovorkaMpcFaultScenarioTest \
     info.nightscout.androidaps.test/app.aaps.runners.AapsTestRunner
   ```
   Every test asserted `EmulatorBleTransport.lostCommands`/`lostAnswers` emptied AND confirmed fault firing in logcat (`LTag.PUMPEMULATOR`), with zero `RetryRule` retries:
   - `tbrCommandFailure_suppressesSmb_andFaultFires` — controller requested `TBR 2.50U/h 30m, SMB 0.25U`; logcat recorded `fault: TEMP_BASAL_START never reaches the pump`; `lastSMBRequest == 0`, `lastSMBEnact == 0`, and 0 boluses reached the pump.
   - `smbFailure_triggersOneShotTempBasalFallback_withoutLooping` — controller requested `TBR 2.50U/h 30m, SMB 0.25U`; logcat recorded `fault: BOLUS_START never reaches the pump`; triggered exactly one `tempBasalFallback=true` cycle (`TBR 2.50U/h 30m [TBR]: Temp basal fallback: SMB suppressed`) with zero 1-second retry loop.
   - `loseAnswerBolus_andPartialBolusReconciliation_countDeliveredUnitsOnce` — logcat recorded `fault: the pump did BOLUS_START, its answer is lost`; one-shot fallback suppressed SMB without double-bolusing; subsequent partial stopped bolus reconciled cleanly and `AapsHistoryReader.deliveredBolusSummary()` matched the emulated pump's exact delivered total once.
   - `smbIntervalGate_andControllerRestartRecovery_preventDoubleBolus` — delivered initial 0.25 U SMB, simulated `onControllerRestart()` and a fresh 5-minute CGM bucket, and verified `lgsActive == false` with `TBR 2.50U/h 30m [TBR]: SMB interval gate active` and 1 bolus total on the pump.

3. **Live UI Visual Inspection (`Compat_API33`, 1080×2400 via bound `agent-device` + `device_screenshot`):**
   - Enabled Engineering Mode (`/sdcard/AAPS/extra/engineering_mode`), selected `Hovorka MPC` in Config Builder, opened the **Hovorka MPC** plugin screen, pulled to refresh through the native Material3 `PullToRefreshBox` (matching `OpenAPSScreen.kt`; no top **Refresh** button), opened and confirmed the **Infusion Set Changed** `AlertDialog`, and opened **Hovorka MPC** settings.
   - Inspected rendered screenshots: clean Material3 dark layout, pull-to-refresh indicator without a redundant top **Refresh** button, single **Infusion Set Changed** button gated by confirmation dialog, all preference items visible (`Body weight (kg)`, `Total daily dose (U)`, `Unannounced meals`, `Advanced Settings` with `Max minutes of basal to limit SMB`, multipliers, and `Diagnostics`), zero overlap, clipping, or crashes.
