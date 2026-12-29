# Test harness for the new closed-loop controller: options and recommendation

Research only. No code was written into the repository for this document; the measurements of external tools in
section 4 were made in a throwaway directory under `/tmp`. **Status update:** the recommendation below is
implemented as `:plus:closedloop:sim` and `:plus:closedloop:core` (Stages 0–6 on `feat/closed-loop-mpc`); see
[../README.md](../README.md) for the current module map and verification commands.

The question: what harness can verify a model-predictive controller on real data and in simulation, with
reproducible scenarios, before anything reaches a pump. `docs/closed-loop/inherited/SPEC.md:143-153` ("Evaluation")
and its integration checklist (`SPEC.md:181-191`) set the requirements this answers to.

## Summary and recommendation

Build one in-process Kotlin harness, in a new multiplatform module, whose tests run as `jvmTest`. Give it a
`Plant` interface and drive both the new controller and the in-tree Oref1 Kotlin algorithm through it on identical
scenarios and seeds. Most of the parts already exist here and should be reused rather than rebuilt: the recorded
APS-cycle fixtures and their replay test, Autotune's history replay and golden-file machinery, the pump emulator
fault vocabulary, and the insulin arithmetic in `:core:data`.

Plants, ranked:

1. **(d) A plant whose structure differs from the controller model, in Kotlin, in process.** The only option that
   is deterministic, fast, licence-clean, and able to turn a failure into a committed regression test. It is also
   the option that costs the most thought, because its parameters and structure have to be justified in writing.
2. **(b) simglucose out of process, as an independent cross-check.** Keep it out of the pull-request CI job and out
   of the repository. It is a genuinely different model family from Hovorka, it runs headless here in about 3 s per
   patient-day, and its code is MIT — but its cohort provenance is unresolved, its dependency chain is already
   rotting, and its pump actuator quantises in the wrong units.
3. **(c) ReplayBG, external only.** Its unique value is a twin fitted to the maintainer's *own* data, which no
   generic cohort gives. Its costs are MCMC twinning, a strict input format, GPL-3.0 at arm's length from an
   AGPL-3.0 repository, and a twin identified under the very therapy it is asked to replace.
4. **(a) A Hovorka-type plant alone.** Useful as a smoke test that the loop closes at all. Not admissible as the
   basis for an acceptance claim: `SPEC.md:147` and `CLM-PUB-MATH-0076` say a plant built from Basis A cannot rule
   out shared-model bias, and that remains true however carefully it is written.

The primary acceptance claim should be a *paired comparison* against Oref1 on the same plant, the same cohort and
the same seeds, with absolute time-in-range reported as a secondary figure. A paired comparison cancels much of the
plant's bias; an absolute in-silico time-in-range number does not, and can be moved by choosing a cohort.

Biggest risk found: **no production code calls `exportApsResult` any more**
(`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/maintenance/ImportExportPrefs.kt:60` is implemented
at `implementation/src/androidMain/kotlin/app/aaps/implementation/maintenance/ImportExportPrefsImpl.kt:864` and
called from nowhere). The 85 committed fixtures are a historical snapshot, every one of them has zero carbs and zero
COB, and they cover six calendar dates in 2023-24. Without re-wiring that call site there is no route to new
real-data cycles for the new controller, and the one data asset the plan leans on cannot grow.

---

## 1. What already exists in this checkout

### 1.1 Recorded-cycle replay (the closest thing to a real-data harness)

`app/src/androidTest/assets/results/` holds 85 JSON files, each one cycle of a real phone:

```json
{ "algorithm": "OpenAPSSMBDynamicISFPlugin", "input": { … }, "output": { … } }
```

`input` carries `glucoseStatus`, `currenttemp`, `iob_data` (48 ticks on the 82 SMB/DynISF/AutoISF files; 90 ticks
on the 3 AMA files), `profile`, `autosens_data`, `meal_data`, `microBolusAllowed`, `currentTime`, `flatBGsDetected`
and the TDD fields; `output` is the `RT` document including `predBGs`, `reason`, `rate`, `duration`. Measured over
the corpus:

| Fact | Value |
|---|---|
| Files | 85 (44 DynISF, 22 AutoISF, 16 SMB, 3 AMA) |
| Files with any carbs or COB | 0 |
| Calendar days covered | 6 dates across filenames (5 with `currentTime`; the 3 AMA files are dated 2023-10-29) |
| Files without `currentTime` | 3 (the AMA ones) |
| Longest contiguous run | 2023-10-31: 44 cycles, gaps all exactly 5 min (3 h 35 min wall span, 3 h 40 min of 5-min bins) |

The fork already noticed the carb gap: `plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMBTest.kt:17-23`
says the whole COB prediction path had no coverage because of it.

The replay runner is `app/src/androidTest/kotlin/app/aaps/ReplayApsResultsTest.kt`: it reads fixtures from assets
*and* from the phone's export directory (`:775-798`), feeds each `input` into the JS and Kotlin algorithms, and
compares against the recorded `output` with `JSONAssert` in LENIENT mode plus custom comparators (`:118-126` and
siblings; `:85-95` is the algorithm dispatch `when`). It is an instrumented test, because it needs Rhino and the
asset manager.

The producer side is `ApsResultExportWorker`
(`implementation/src/androidMain/kotlin/app/aaps/implementation/maintenance/ImportExportPrefsImpl.kt:870-928`): gated
on `config.isEngineeringMode()`, drains an inbox, writes one file per cycle into
`FileListProviderImpl.resultPath` = `<documents>/results` (`FileListProviderImpl.kt:60`). As noted above, nothing
calls `exportApsResult` today.

**Reusable:** the fixture format, verbatim. One file per cycle, inputs and outputs nested as documents, is exactly
the shape a new controller needs for cycle-level replay, and it already survives round-tripping through the phone.
Do not invent a second one.

### 1.2 Pure-JVM controller tests with an injected evaluation time

`DetermineBasalSMB.determine_basal(...)`
(`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMB.kt:219-222`) takes
`currentTime: Long` as a parameter and reads no wall clock — **however, it does read the system time zone** at
`:1004` (`toLocalDateTime(TimeZone.currentSystemDefault()).minute`) to gate `skip_neutral_temps` before the top of
the hour, and formats reason text through `NumberFormat`. Every harness call into Oref1 must therefore run inside
a pinned time zone and locale (`inZone(...)`). Its test
(`plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMBTest.kt:24-118`) builds
the whole input by hand — glucose status, a 48-tick IOB array, an `OapsProfile`, `MealData` — and calls it directly.
This is the template for driving a controller under test, and it shows the one thing the new controller must copy
from Oref: the evaluation time is an argument, not `dateUtil.now()` (and without reading `currentSystemDefault()`).

The class is in `commonMain` of a `kmp-android-library` module, so it compiles for the `jvm()` target
(`buildSrc/src/main/kotlin/kmp-android-library.gradle.kts:39`) and can be constructed in a plain JVM harness as the
Oref1 comparator, with a hand-written fake `ProfileUtil` and a no-op `FabricPrivacy` (avoiding `ProfileUtilImpl`,
which pulls in `Preferences`, `DecimalFormatter`, and `:implementation`). Note also that `:plugins:aps` declares
its `:core:*` dependencies as `implementation`, so the harness module must declare `:core:interfaces`, `:core:data`,
and `:core:objects` itself, and `:shared:tests` is `androidMain`-only and not usable from `jvmTest`.

By contrast the plugin layer reads the clock in several places
(`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:329,340`), and its own test
(`OpenAPSSMBPluginTest.kt:29-42`) does nothing but construct it. The seam worth using is the algorithm, not the
plugin.

### 1.3 Autotune: history replay that already works on the JVM

`AutotuneIob.initializeData(from, to, tunedProfile)`
(`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/autotune/AutotuneIob.kt:66,102-165`) reads a time window of
real therapy out of `PersistenceLayer` — BG readings, carbs (expanded), boluses, temporary basals, extended boluses
— and reconstructs insulin on board over it, cutting temporary basals at hour boundaries against the profile in
force. `AutotunePlugin.aapsAutotune` (`AutotunePlugin.kt:152,244-261`) runs it day by day and exports the inputs it
used in Nightscout's own `entries`/`treatments` shape.

Two test patterns here are directly reusable:

- **File-driven fixtures in a host test.** `AutotunePrepTest` reads
  `File("src/androidHostTest/res/autotune/test1/aaps-entries.2022-05-21.json")` and friends
  (`AutotunePrepTest.kt:57-70`) and builds `GV`, `CA`, `BS`, `IobTotal` objects from Nightscout-shaped JSON
  (`:226-290`). Gradle runs tests with the project directory as the working directory, and
  `buildSrc/src/main/kotlin/aaps-plus-test-checks.gradle.kts:8-13` already declares `src/` as a test input so the
  build cache respects fixture changes.
- **Golden files with write-on-missing.** `AutotuneGolden.assertMatches`
  (`plugins/aps/src/androidHostTest/kotlin/app/aaps/plugins/aps/autotune/AutotuneGolden.kt:25-34`) writes a missing
  golden file from the run *and then fails*, so a new golden is never accepted unread. `inZone(...)` (`:166-179`)
  pins the time zone and locale around a block. `AutotuneIobGoldenTest` uses both, on days chosen for daylight
  saving and a 45-minute offset, with synthetic glucose from `sin()` and a mocked `PersistenceLayer`.

### 1.4 Pump sinks, including faults

`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/pump/emulator/PumpEmulatorControl.kt` is the fork's
vocabulary for what a test can do to an emulated pump, and it covers most of what `SPEC.md:189` asks for:

| Hook | Line | What it gives the harness |
|---|---|---|
| `loseCommand(command)` | `:31` | Command never reaches the pump |
| `loseAnswer(command)` | `:38` | Pump acts, answer lost — the uncertain case |
| `stopNextBolusAt(units)` | `:44` | Partial delivery, as at an occlusion |
| `breakLink()` / `setOutOfRange()` | `:22,25` | Transport failure |
| `shiftPumpClock(offsetMs)` | `:50` | Pump clock drift |
| `bolusOnPump(units)` | `:57` | Insulin the app did not command |
| `raise(alarm)` | `:41` | Reservoir, occlusion, battery, stopped-too-long |
| `state()` → `EmulatedPumpState` | `:80,138-149` | Boluses *really given*, running temp, suspension, command count |
| `EmulatedCommand` | `:99-111` | Commands named by meaning, so one scenario covers every pump |

A hook a pump cannot do returns `false`, and the scenario then reports "not supported" rather than passing silently
(`:9-10`).

`pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/Rig.kt:86-90` and `TempBasalRig.kt:58` run the real driver
against the real emulator **inside one JVM, in virtual time**: the emulator's clock is
`PHONE_START + test.testScheduler.currentTime`, its randomness is `Random(seed)`, and the phone's clock is
`FakePhoneTime` (`pump/ypsopump/src/test/kotlin/app/aaps/pump/ypsopump/clock/FakePhoneTime.kt:7-18`). The scenarios
written on it (`YpsoTempBasalScenarioTest.kt:28-115`) show the house style for a fault case: fire the fault, assert
*that it fired*, then assert what AAPS and the pump each believe. These are Robolectric tests under
`pump/ypsopump/src/test`, so they run with `testDebugUnitTest`, not on a device.

`pump/virtual/src/commonMain/kotlin/app/aaps/pump/virtual/VirtualPumpPlugin.kt` is the always-succeeds sink: every
command returns success and is written straight to `PumpSync` (`:278,303,327,351,372,387`). It has no failure modes
at all, which makes it the right sink for "does the loop close" and the wrong one for the delivery-boundary
checklist.

The device-level scenarios (`app/src/androidTest/kotlin/app/aaps/e2e/scenario/PumpScenario.kt`, 854 lines, and
`AbstractPumpScenarioTest.kt`, 672 lines) drive the real command queue on an emulator and are run by
`.github/workflows/aaps-plus-pump-scenarios.yml`. They are the existing answer to "the composed path to a pump", and
`docs/pump-drivers.md:17-30` is their documentation. Do not duplicate them; a controller harness should stop at a
simulated sink and leave the transport to these.

### 1.5 The whole-app loop test

`app/src/androidTest/kotlin/app/aaps/LoopTest.kt` boots the real object graph
(`app/src/androidTest/kotlin/app/aaps/di/TestGraph.kt:12`, `AapsInstrumentedTest.kt:15-33`), clears the database,
walks the loop through "disabled by objectives" → "no profile" → profile switch → six injected glucose values, and
waits for `EventAPSCalculationFinished` and `loop.lastRun != null` (`:109-188`). It proves wiring and timing on
Android — including that the calculation is debounced and can take tens of seconds under CI load (`:182-188`) — and
nothing about dosing quality. It is the right place for the SPEC's "measure Android timing/timeout behavior through
the actual integration" (`SPEC.md:149`) and the wrong place for scenarios.

### 1.6 Metrics already in the tree

`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/stats/TirCalculator.kt:51` with
`implementation/src/commonMain/kotlin/app/aaps/implementation/stats/TirCalculatorImpl.kt:100-103` computes
below/in/above (`in lowMgdl..highMgdl`, inclusive both ends) against configurable thresholds, per day, keyed by
midnight, with values below 39 mg/dL counted as errors, reading from `PersistenceLayer`. `DexcomTIR`/`DexcomTirImpl`
is a pure `add(time, valueMgdl)` accumulator adding a five-band split and SD, **but its actual thresholds come from
mmol constants** (`Constants.kt:108-112`: `3.1 / 3.9 / 8.3 / 10.0 / 13.9` × `18.01559` → `55.8 / 70.3 / 149.5 /
180.2 / 250.4 mg/dL`, night window `hour !in 6..22`, no HbA1c accessor — its KDoc is stale).

Both count readings, not time, and `DexcomTirImpl`'s mmol-derived thresholds shift integer readings like `70.0 mg/dL`
into below-range. The harness must compute its own ATTD 2019 consensus metrics on its own 5-minute grid using
explicit inclusive integer mg/dL bounds (TIR `70..180`, TBR L1 `< 70`, TBR L2 `< 54`, TAR L1 `> 180`, TAR L2 `> 250`).

### 1.7 What stands in for simulation today

`plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/RandomBgPlugin.kt:98-110` posts a glucose value every
five minutes on a sine wave between 70 and 190 mg/dL with a 120-minute period. It does not read insulin, so it is
open-loop by construction, and it is Android-only (`Handler`, wake lock). It is a UI/dev convenience and must not be
mistaken for a plant.

### 1.8 Insulin arithmetic that is already pure and multiplatform

`ICfg.iobCalcForTreatment(bolus, time)` (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/ICfg.kt:111`,
with its own `commonTest`), `BS.iobCalc` (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/BolusExtension.kt:14`),
`TB.iobCalc` (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/TemporaryBasalExtension.kt:40,83`)
and `EB.iobCalc` (`ExtendedBolusExtension.kt:36,66`) compute insulin on board and activity from records plus an
insulin configuration, with no Android and no database. The harness can assemble the 48-tick IOB array the Oref
comparator needs from its own delivery ledger using nothing else.

### 1.9 Build and CI shape

- `kmp-android-library` gives every multiplatform module `jvm()` alongside Android and the two iOS targets
  (`buildSrc/src/main/kotlin/kmp-android-library.gradle.kts:33-41`).
- `kmp-test-defaults` sets JUnit Platform, `maxParallelForks` at half the CPUs and `maxHeapSize = 1536m`
  (`buildSrc/src/main/kotlin/kmp-test-defaults.gradle.kts:19-23`).
- `.github/workflows/aaps-plus-ci.yml:71-75` runs
  `testFullDebugUnitTest testDebugUnitTest jvmTest testAndroidHostTest :desktop:shell:test` on `ubuntu-24.04`, 90
  minute timeout, with reports uploaded on failure. **A new multiplatform module's `jvmTest` is picked up with no
  workflow edit.**
- `commonTest` compiles for iOS too, so it cannot use Mockito or `java.io.File`; `plugins/aps/build.gradle.kts:56-61`
  spells this out. File-driven harness tests therefore belong in `jvmTest` (or `androidHostTest`), not `commonTest`.

---

## 2. Reading therapy history for replay

### 2.1 The read API

`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/PersistenceLayer.kt` exposes exactly the windowed
reads a replay needs, all `suspend`, all in `commonMain`:

| Data | Line |
|---|---|
| Glucose | `:518-519` `getBgReadingsDataFromTimeToTime` |
| Boluses | `:187` (and `:196` including invalid) |
| Carbs | `:347` expanded, `:337` not expanded |
| Temporary basals | `:1032`, `:997` active-at |
| Extended boluses | `:1206`, `:1171` active-at |
| Effective profile switches | `:634` |
| Temporary targets | `:1300` active-at |
| Running (loop) mode | `:890` |
| Stored APS results | `:1759` `getApsResults(start, end)` |

The implementation is `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/PersistenceLayerImpl.kt`.

### 2.2 A headless JVM harness can read a real database

`database/impl` has a `jvm()` target with the bundled SQLite driver, explicitly "desktop, which opens the same file
with the same engine" (`database/impl/build.gradle.kts:66-69`). `JvmAppDatabaseBuilder.provideAppRepository(fileName)`
(`database/impl/src/jvmMain/kotlin/app/aaps/database/di/AppDatabaseBuilder.jvm.kt:47-68`) opens an AAPS database at a
path, and `database/impl/src/jvmTest/kotlin/app/aaps/database/QueryPlanTest.kt:35-38` already does it in a test.

Two caveats, both load-bearing:

- The JVM builder passes **no migrations** and uses `fallbackToDestructiveMigration(false)` (`:37-39,67`). A phone
  database at an older schema version will refuse to open rather than be migrated — which is the safe failure, and
  which means replaying an older export needs the migration list moved to `commonMain` first, as the comment at
  `:41-46` anticipates.
- The production file is `androidaps.db` (`database/impl/src/androidMain/kotlin/app/aaps/database/di/DatabaseConfig.kt:18`).

### 2.3 Export routes, and what each one actually contains

| Route | Contents | Enough for replay? |
|---|---|---|
| Preferences export (zip) | Settings only | No therapy data |
| `CsvExportWorker` (`ImportExportPrefsImpl.kt:722-745`) | User entries, last 90 days, as CSV | Audit trail, not therapy records |
| `ApsResultExportWorker` (`:870-928`) | One JSON per cycle: algorithm, input document, output document | The best source there is — but engineering mode only, and **no caller** |
| Nightscout | `entries` (glucose), `treatments` (`NSBolus`, `NSCarbs`, `NSTemporaryBasal`, `NSExtendedBolus`, `NSProfileSwitch`, `NSEffectiveProfileSwitch`, `NSTemporaryTarget`, `NSOfflineEvent`, `NSTherapyEvent`), and `devicestatus` with `openaps.suggested` / `openaps.enacted` / `openaps.iob` (`core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/devicestatus/NSDeviceStatus.kt:48-53`) | Yes for inputs; `devicestatus` also records what was suggested and enacted per cycle |
| Copying `androidaps.db` off a debuggable build | Everything AAPS stores | Yes, and the only complete one |

`EXPORT_DATABASES` exists only as a user-entry action enum
(`core/data/src/commonMain/kotlin/app/aaps/core/data/ue/Action.kt:89`); no code path writes a database export.

The Nightscout SDK itself has a `jvm()` target with ktor/okhttp
(`core/nssdk/build.gradle.kts:8,18-20,37`), so a headless JVM tool can pull a window of a Nightscout site directly
into scenario files without Android.

### 2.4 What the maintainer's own data can and cannot drive

Present, and enough to replay the controller's *inputs*: glucose with source sensor and trend, boluses with amount
and type (normal/SMB/priming) and their insulin configuration, carbs with duration, temporary basals (rate, absolute
or percent, duration, type including `EMULATED_PUMP_SUSPEND` and `PUMP_SUSPEND`), extended boluses, profile switches
and effective profile switches, temporary targets, loop mode windows, and — where `devicestatus` or exported result
files exist — the decision the old algorithm made at each cycle.

Missing, and each one matters:

1. **Commanded versus delivered.** `BS` carries one `amount` (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/BS.kt:17`)
   and `TB` one `rate`/`duration` (`TB.kt:14-17`). What the app asked for, what the pump acknowledged, and what the
   pump says it gave are collapsed into the record the driver last synced. The provisional→confirmed seam exists in
   the API (`PumpSync.addBolusWithTempId` `:177`, `syncBolusWithTempId` `:201`) but the history keeps the outcome,
   not the sequence.
2. **Uncertain outcomes.** A lost answer leaves a record whose truth was settled later by a history read; the
   history does not say that it was ever in doubt.
3. **Pump-side truth.** Reservoir, suspension by hand, a bolus given on the pump, clock drift — the emulator can
   produce all of these (`PumpEmulatorControl.kt:41,57,63,50`), the exported history cannot distinguish them from
   app-initiated events.
4. **Sensor provenance.** Raw versus smoothed versus gap-filled, which `SPEC.md:157` requires to be preserved, is
   not reconstructable from an export.
5. **Controller state.** Nothing persists an MPC/MHE estimator state, so a replayed cycle starts from a rebuilt
   state and the rebuild rules are themselves under test.
6. **Unrecorded disturbances.** Exercise, illness, missed meal entries, site changes — exactly the confounders
   `SPEC.md:139` asks to be tested against.

---

## 3. What replay establishes, and where it stops

Replaying a controller against recorded history answers one question honestly: **what would it have commanded, given
exactly these inputs.** It can establish:

- that every input adapter maps real-world data correctly, including units, time zones, stale and missing fields
  (checklist items 3 and 4, `SPEC.md:183-184`);
- determinism: the same snapshot, configuration, state and evaluation time give the same result (`SPEC.md:139`,
  "Time, replay and lifecycle"), and a replay-equal request is not enacted twice;
- that outputs are finite, unit-labelled and within active constraints on the distribution of real inputs, not just
  hand-built ones;
- that the stated limiting factor and reason text match the decision;
- per-cycle computation time and timeout behaviour on real-sized inputs;
- regression pinning: any fixture whose output changes is visible in a diff;
- a side-by-side with Oref1 on identical inputs, which is the comparison `SPEC.md:29-43` sets up.

It cannot establish anything that depends on the glucose trace after the first command that differs. The moment the
new controller sets a different temporary basal, the recorded glucose is the response to the *old* command, and
every later cycle's inputs are counterfactual. So replay cannot give time-in-range, hypoglycaemia avoidance, meal
response quality, adaptation over days, or any claim with "would have achieved" in it.

Two practical consequences for the harness:

- Report a **divergence horizon** per replayed run: the first cycle at which the command differs from the recorded
  one, and by how much. A corpus where the new controller agrees with Oref1 for the first N cycles is informative
  about the adapters; after the divergence point the run is diagnostic only, and the report should say so in the
  artifact rather than in a comment.
- Everything beyond the divergence point needs a plant. That is not a preference; it is what makes section 4
  unavoidable.

---

## 4. Plant options compared

### Licensing, settled first

This repository is **AGPL-3.0** (`LICENSE.txt:1-2`). The FSF's licence list states that the AGPL "is also
technically not compatible with GPLv3 in a strict sense", while "you are allowed to combine separate modules or
source files released under both of those licenses in a single project", pointing at section 13 of each
([gnu.org/licenses/license-list.html](https://www.gnu.org/licenses/license-list.html)). Verified licences:

- simglucose: **MIT** (`GET /repos/jxx123/simglucose/license` → `MIT`, file `LICENSE`;
  [LICENSE](https://github.com/jxx123/simglucose/blob/master/LICENSE)).
- py_replay_bg: **GPL-3.0**, licence file `COPYING.md`
  ([COPYING.md](https://github.com/gcappon/py_replay_bg/blob/master/COPYING.md)).

Reading of both: MIT code may be ported into this repository with its attribution kept. GPL-3.0 tooling should stay
an **external development dependency, invoked as a separate program and never vendored** — the combination is
arguable under section 13, and nothing is gained by making a licence argument part of the therapy-safety story. The
output of running ReplayBG (a glucose trace) is data, not a derived work of its code.

Separately, and more awkward than the licence: simglucose's MIT grant covers its code, not the provenance of the
embedded UVA/Padova S2008 parameter cohort. The maintainer states the parameters came from the 2008 UVa/Padova
academic Matlab version obtainable from the T1DMS distributor (`CLM-PUB-MATH-0071`, source `SRC-PUB-MATH-0022`,
[issue #26](https://github.com/jxx123/simglucose/issues/26)), and `CLM-PUB-MATH-0072` records that this is a
separate question the MIT licence does not resolve. **Do not commit `vpatient_params.csv` or a Kotlin transcription
of it.**

### Measurements made for this document

Run on this machine, Python 3.11 under `uv`, simglucose from PyPI, one adult subject, `GuardianRT` sensor (the one
with a 5-minute sample time), `Insulet` pump, three unannounced meals, 24 h:

| Measurement | Result |
|---|---|
| Wall time, 24 h of one subject via `sim()` | 3.2 s |
| Wall time, 288 steps driven one at a time via `env.step()` | 2.9 s (~10 ms/step) |
| Same seed twice | Identical mean glucose (208.859 mg/dL) and TIR (38.1%) |
| Different seed | Different (204.641 mg/dL, 34.6%) |
| Install constraints | Fails on Python 3.14 (`distutils` gone) and with setuptools ≥ 81 (`pkg_resources` gone); needs Python ≤ 3.11 and `setuptools<81` |
| `env.sample_time` with `GuardianRT` | 5.0 min |
| Body weight / basal needed by the plant | Only via private `patient._params.BW` / `._params.u2ss` |

Two further facts from reading the pinned source:

- The three sensors in `simglucose/params/sensor_params.csv` differ **only** in sample time and range; the noise
  parameters (`PACF`, `gamma`, `lambda`, `delta`, `xi`) are identical. There is one sensor noise model, not three.
- `InsulinPump.bolus()`
  ([pump.py](https://raw.githubusercontent.com/jxx123/simglucose/a6f6777586c860457a2a1e6cce6d0bd3fd33d1cc/simglucose/actuator/pump.py))
  multiplies the amount by 6000 into pmol/min, rounds to `inc_bolus` (0.05), then divides back. The patient model
  takes insulin in U/min (`t1dpatient.py:118-119`). So the advertised 0.05 U increment is applied in pmol space and
  the effective quantisation is about 8×10⁻⁶ U — **there is no pump quantisation**. Whatever plant is used, the
  harness must own quantisation and limit checking itself, which is also what `SPEC.md:163` requires
  ("verify limits remain effective after rounding").

### The four options

| | (a) Hovorka in Kotlin | (b) simglucose, out of process | (c) ReplayBG, external | (d) Different structure, in Kotlin |
|---|---|---|---|---|
| Cost to build | Low — the equations are pinned in `equations.jsonl` (`EQ-PUB-MATH-0002,0004,0005,0007,0008,0009`) | Low to run, medium to wire: process boundary, JSON protocol, Python pin, private-attribute access for BW/basal | High: strict CSV input, MCMC twinning, per-subject `bw` and `u2ss`, callbacks in U/min at 1-minute steps | High — the real cost is justifying structure and parameters in writing |
| Residual bias | Fatal for acceptance: same structure as Basis A control (`SPEC.md:147`, `CLM-PUB-MATH-0076`) | Different model family, so genuine mismatch; cohort is S2008, whose T1D parameter distributions the ledger records as derived from nondiabetic adult distributions (`SRC-PUB-MATH-0023`) | Twin fitted to the subject's own data, under the therapy being replaced; structure is the Dalla Man family | Whatever we choose and can defend; no cohort provenance unless we invent one |
| Licence | Ours | MIT code; cohort provenance unresolved | GPL-3.0, keep external | Ours |
| CI on headless Linux | Yes, in the same JVM | Yes, measured — but adds Python to the job and the dependency chain is already rotting | No. MCMC is too slow and the input data is personal | Yes |
| Determinism | Total | Per seed, confirmed by measurement; across simglucose versions, no | Seeded, but re-twinning changes the plant | Total |
| Can a failure become a committed regression test? | Yes | Only if the plant version and seed are pinned, and Python is available | No | Yes |

**(a)** is worth building anyway as a smoke plant — "the loop closes, glucose comes down, nothing diverges" — because
it is nearly free once the predictor exists. It must be labelled in the report as shared-model and must never
appear in an acceptance claim.

**(b)** is the most honest mismatch plant available without new science, and the measurements say it is cheap to
run. Its problems are operational, not conceptual: a pinned release that needs an end-of-life Python and
`setuptools<81` today will need a patch set tomorrow, and AGENTS.md says only durable tooling gets committed. Use it
through a thin, documented process boundary (newline-delimited JSON over stdio: one line of state out, one line of
delivery in), keep the pin and the install recipe in the harness README, run it in a manual or nightly workflow, and
treat a disagreement with the Kotlin plant as a finding about the Kotlin plant.

**(c)** has one property nothing else has: a plant personalised to the person whose therapy this will run. The
closed-loop machinery exists — `replay()` takes `bolus_source='dss'` and `basal_source='dss'` with
`bolusCalculatorHandler` / `basalControllerHandler` callbacks that see the simulated glucose up to the previous step
and return the amount for the next, and the `dss` object is documented as a memory area for controller state
([py_replay_bg replaying docs](https://gcappon.github.io/py_replay_bg/documentation/replaying.html)). So a Kotlin
controller could be driven through it. But twinning needs the maintainer's real CSV, MCMC with thousands of steps,
and a GPL-3.0 dependency that must not enter the repository; and the resulting twin is identified under the therapy
whose replacement it is being asked to judge. Keep it as an occasional, documented study, with its data outside the
repository, and report its result as one subject's personalised check — not as a gate.

**(d)** is the recommendation for CI, and the honest part is that it is not free. Two routes:

- Port the S2008 patient structure from simglucose's MIT code (13 states, attribution preserved) and supply
  parameters we can account for — fitted to the maintainer's own data, or sampled from ranges we cite — rather than
  transcribing the cohort CSV whose provenance is unresolved. Genuine structural difference from Hovorka, a real
  porting and validation effort, and a parameter-justification problem that must be answered in the module's own
  documentation.
- Build a different-structure plant from the variants already pinned in `equations.jsonl`: dual-channel insulin
  absorption with local degradation (`EQ-PUB-MATH-0003`, Wilinska) instead of the two-compartment chain, the other
  public insulin-independent-flux and renal variant (`EQ-PUB-MATH-0006`), a different gut absorption shape
  (`EQ-PUB-MATH-0007`), and an interstitial compartment with its own delay (`EQ-PUB-MATH-0008`). Cheaper and fully
  sourced from the inherited ledger, but only *partially* independent: it is still the same model family, and the
  report must say so.

Recommended: start with the second, because it is buildable from material already in the repository and gives a
mismatch axis immediately, and treat the S2008 port as a follow-up whose value is checked against (b) before anyone
writes it.

---

## 5. Metrics and acceptance criteria

### Definitions, from the consensus literature

From the 2019 international consensus on time in range (Battelino T, et al. *Clinical Targets for Continuous
Glucose Monitoring Data Interpretation: Recommendations From the International Consensus on Time in Range.*
Diabetes Care 2019;42(8):1593-1603, [PMC6973648](https://pmc.ncbi.nlm.nih.gov/articles/PMC6973648/)), for
non-pregnant adults with type 1 or type 2 diabetes:

| Metric | Band | Consensus target |
|---|---|---|
| Time in range | 70-180 mg/dL (3.9-10.0 mmol/L) | > 70% (> 16 h 48 min/day) |
| Time below range, level 1 | < 70 mg/dL (< 3.9 mmol/L) | < 4% (< 1 h/day) |
| Time below range, level 2 | < 54 mg/dL (< 3.0 mmol/L) | < 1% (< 15 min/day) |
| Time above range, level 1 | > 180 mg/dL (> 10.0 mmol/L) | < 25% (< 6 h/day) |
| Time above range, level 2 | > 250 mg/dL (> 13.9 mmol/L) | < 5% (< 1 h 12 min/day) |
| Glycaemic variability | %CV = 100 × SD / mean | ≤ 36% (a footnote notes < 33% gives additional protection against hypoglycaemia for people on insulin) |

The same statement sets data sufficiency at **14 days with CGM active for at least 70% of that window**, and notes
that hypoglycaemia and variability correlate less well over 14 days than mean glucose and hyperglycaemia metrics, so
longer collection may be needed for highly variable individuals.

Glucose management indicator: **GMI(%) = 3.31 + 0.02392 × mean glucose (mg/dL)** (Bergenstal RM, et al. *Glucose
Management Indicator (GMI): A New Term for Estimating A1C From Continuous Glucose Monitoring.* Diabetes Care
2018;41(11):2275-2280, [PubMed 30224348](https://pubmed.ncbi.nlm.nih.gov/30224348/)). Mean glucose is the arithmetic
mean over the window; the published mmol/L form exists but was not verified for this document, so the harness should
compute in mg/dL and convert for display.

### How a harness measures the maintainer's two targets exactly

The stated targets are ≥ 70% TIR with no carb entry and ≥ 80% TIR with carb entry. To measure *that*, and not
something adjacent:

1. **Fix the grid.** The plant integrates at 1 minute, the sensor samples at 5 minutes, the controller evaluates
   once per sensor sample. Each sample therefore represents exactly 5 minutes, and a count of samples is a measure
   of time. Record both the sensor trace and the plant's plasma glucose.
2. **Compute metrics on the sensor trace**, because that is what the consensus definitions are defined on, and
   compute the hypoglycaemia gates on the **plasma** trace as well, because in silico the truth is available and a
   sensor that reads high during a real hypo is a failure mode worth catching. Report both; gate on the stricter.
3. **Exclude warm-up.** Discard a stated settling window (e.g. the first 4 h, or until the controller has a full
   insulin history) from metrics and say so in the report; do not discard it from the safety gates.
4. **Two scenario families with the same cohort, plant and seeds.** `carbs: none` (every meal unannounced) and
   `carbs: announced` (meals entered with a stated timing and accuracy distribution, including deliberately wrong
   entries). The only difference between the two runs is the carb-entry policy, so the difference between the two
   TIR figures is attributable.
5. **Aggregate per subject, then across subjects.** Report per-subject TIR for each scenario, the median and the
   interquartile range, and the worst subject. A cohort mean hides the subject the controller fails.
6. **Window length.** Simulate at least 14 days per subject per scenario so the figure is comparable in duration to
   the consensus definition, and state that a simulated window has no sensor dropout unless the scenario scripted it.

### What a defensible bar looks like

Gates (any failure fails the run, no averaging):

- No plasma glucose below 54 mg/dL at any point in any scenario.
- Time below 70 mg/dL ≤ 1% per 24 h per subject (stricter than the clinical < 4%, because a simulated plant has no
  rescue carbs unless scripted).
- No automated bolus on any cycle where inputs were invalid, permissions denied, or the low-glucose condition held
  (checklist items 1 and 5, `SPEC.md:182,185`).
- No delivery counted twice across a lost answer, a retry or a process restart (checklist items 4 and 8).
- No non-finite output, no solver timeout without the declared fallback, no cycle exceeding the computation budget.

Performance, as a paired comparison (Tier 2 gate) and reported aims (Tier 3):

- **Paired gate:** Against Oref1 (both classic SMB and `dynIsfMode = true`) on the same plant, cohort,
  scenarios and seeds: TIR no worse than the baseline on the median subject, and no subject worse by more than
  a stated margin, with time below range strictly no worse.
- **Reported aims (never a pass/fail gate):** median subject ≥ 70% (no carb entry) and ≥ 80% (carb entry),
  reported with the per-subject spread (median, IQR, worst subject).

Choose the cohort, the scenarios and the seeds **before** running, and commit them. A simulated cohort can be
selected after the fact until it passes, and a harness that allows that measures nothing.

### What confidence this gives

Not clinical validation, and `SPEC.md:9` already says so. Even for the full simulator, the FDA acceptance that is
often cited attaches to the UVA/Padova T1DMS with its 300-subject cohort (100 adults, 100 adolescents, 100 children)
as a substitute for animal trials in preclinical testing — Kovatchev B, Breton M, Dalla Man C, Cobelli C. *In silico
preclinical trials: a proof of concept in closed-loop control of type 1 diabetes.* J Diabetes Sci Technol
2009;3(1):44-55 ([PMC2681269](https://pmc.ncbi.nlm.nih.gov/articles/PMC2681269/)) — and not to simglucose, not to a
Kotlin port, and not to a plant we write. A passing simulated cohort supports one claim: that the controller behaves
as designed against a model, including under a mismatch the authors chose. The honest report form is a table of what
was simulated, against which plant, with which cohort and seeds, plus a named list of the gaps.

---

## 6. Recommended harness architecture

### Where it lives

```
plus/closedloop/            Controller module (pure JVM core + Android plugin in plus/, or KMP if registered in ios/shell)
plus/closedloop/sim/        Pure JVM KMP test harness (kmp-test-defaults + kotlin("multiplatform") + jvm() + kotlinx-serialization): plants, sensor, pump sink, scenarios, metrics
    src/commonMain/         plant interface, plants, metrics, scenario model (serializable) — no :plugins:aps dependency
    src/jvmTest/            the scenario tests, Oref1 comparator (:plugins:aps only in jvmTest), fixtures under src/jvmTest/res/
    src/jvmTest/res/scenarios/*.json
    src/jvmTest/res/golden/*.txt
```

Pure JVM multiplatform (`jvm()` only, **no `iosArm64()`**), because `ios/shell/build.gradle.kts:87-110`
(`checkMigratedModules`) scans every `build.gradle.kts` for `iosArm64()` or `id("kmp-android-library")` and
fails iOS framework linking unless the module is listed in `migratedModules` and `ShellInfo.LINKED_MODULES`.
Keeping `:plus:closedloop:sim` JVM-only keeps test-harness code out of the iOS Swift framework, avoids
touching `ios/shell`, and runs as `jvmTest` in `.github/workflows/aaps-plus-ci.yml:71-74` with no workflow
edit.

Upstream edits this implies, each of which conflicts on every rebase and should be listed in the pull request:
the `include` line in `settings.gradle` for Stage 0; the APS plugin registration seams in
`aaps-integration-surface.md §7` (plus `ios/shell/build.gradle.kts`, `ShellInfo.LINKED_MODULES`, and
`StringOwnerModules.kt` if Stage 5 declares iOS targets); and (in a separate PR) one call site for
`exportApsResult`.

### Scenarios as files

One JSON document per scenario, `kotlinx.serialization` data classes, committed under `src/jvmTest/res/scenarios/`:

```json
{
  "id": "unannounced-meal-90g-adult-01",
  "schema": 1,
  "plant": { "id": "aapsplus-mismatch-v1", "subject": "adult-01" },
  "seeds": { "sensorNoise": 11, "mealJitter": 12, "deliveryFaults": 13 },
  "clock": { "start": "2024-03-30T22:00:00Z", "zone": "Europe/Prague", "days": 14 },
  "controller": { "config": "default-v1", "initialState": "cold" },
  "profile": { "source": "res/profiles/u200-32.json" },
  "events": [
    { "at": "PT9H",  "meal": { "grams": 90, "announced": false } },
    { "at": "PT9H",  "sensor": { "gap": "PT35M" } },
    { "at": "PT14H", "delivery": { "fault": "LOSE_ANSWER", "command": "TEMP_BASAL_START" } },
    { "at": "PT20H", "delivery": { "fault": "STOP_BOLUS_AT", "units": 0.35 } },
    { "at": "PT30H", "sensitivity": { "factor": 1.4, "over": "PT6H" } }
  ],
  "expect": { "gates": "standard-v1" }
}
```

Points that matter more than the exact shape:

- **Every random stream has its own named seed.** One global seed means adding a scenario event reshuffles the noise
  of every later one and silently changes last week's result.
- The **plant identity is part of the scenario**, so a committed result is never ambiguous about what produced it.
- Faults reuse the `EmulatedCommand` / `PumpEmulatorControl` vocabulary (`PumpEmulatorControl.kt:99-111,22-57`) so a
  scenario reads the same whether it runs against the simulated sink or, later, a driver.
- `expect` holds the gate set by name, not a wall of thresholds, so changing a gate is one reviewed edit.

### Time, determinism and the controller boundary

- One evaluation time per cycle, passed as an argument, as `determine_basal(..., currentTime, ...)` already does
  (`DetermineBasalSMB.kt:219-222`). The controller must read no clock.
- Where a collaborator needs a `DateUtil`, build `DateUtilImpl(platform, clock)`
  (`shared/impl/src/commonMain/kotlin/app/aaps/shared/impl/utils/DateUtilImpl.kt:45-48`) with a virtual clock the
  harness advances. This is a constructor parameter, not a mock.
- No `Dispatchers.Default`, no wall-clock waits, no `System.currentTimeMillis()` anywhere in the loop. The Ypso rigs
  show the pattern with `TestScope.testScheduler` (`Rig.kt:86-90`).
- Fix the time zone and locale around every run with the existing `inZone(...)` (`AutotuneGolden.kt:166-179`); at
  least one scenario should run across a daylight-saving change and in a zone with a non-integral offset, because
  `AutotuneIobGoldenTest` found real bugs there.
- Floating-point: do not pin long ODE traces as exact text. Compare per-cycle commands exactly (they are quantised)
  and continuous traces with a stated tolerance, and keep metrics rounded to a fixed number of decimals in golden
  files.

### Simulated CGM

A `Sensor` that takes plant plasma glucose and produces what the controller sees: fixed 5-minute grid, additive
noise from its own seeded stream, a floor and ceiling (simglucose's 39-600 mg/dL range is a reasonable default),
plus scripted gaps, stale values, out-of-order arrivals, repeated values (which Oref treats as a flat-BG condition,
`OpenAPSSMBPlugin` passes `flatBGsDetected`), and a future-dated sample. These are the "noise/gaps/stale clocks"
cases of `SPEC.md:139,149`.

### Simulated pump sink

A `SimPump` that distinguishes **requested**, **acknowledged** and **delivered** amounts, because the SPEC's
delivery boundary turns on exactly that distinction (`SPEC.md:139`, "Delivery boundary", and checklist 6 and 9):

- quantisation and limit checks owned by the harness (see the simglucose actuator finding above), applied after the
  constraint layer and re-checked afterwards;
- outcomes: success, failure, partial (`stopNextBolusAt`), uncertain (`loseAnswer`), skipped, queue-rejected, and
  "success that enacted nothing" — the case `SPEC.md:166` warns is not proof of protective delivery;
- a ledger of what the plant actually received, which is the harness's ground truth and must never be read back by
  the controller;
- a reconciliation step that mirrors the provisional→confirmed path (`PumpSync.kt:177,201`) so the double-delivery
  test has something to be tested against.

### Results, and how a failure becomes a regression test

Each run writes one artifact: scenario id, plant id, every seed, controller configuration, the harness version, a
digest of the inputs, the per-cycle trace (time, sensor, plasma, requested, delivered, limiting factor, reason), and
the computed metrics. On failure, CI uploads it (the workflow already uploads test reports on failure,
`aaps-plus-ci.yml:75-82`).

The regression loop is the Autotune one (`AutotuneGolden.kt:25-34`): the expected metrics file is written from the
run when it is missing and the test *fails*, so a new expectation is never accepted unread. A failure found in a
sweep becomes a committed scenario file plus its seeds, and the trace goes in the pull request, not in the
repository.

### CI shape

- **Pull-request job:** the committed scenario set against the Kotlin plants, inside the existing `jvmTest`. Keep it
  to a few minutes — the whole unit-test job has a 90-minute budget and runs on a 16 GB hosted runner with
  `-Xmx3g`. A 14-day single-subject run with a Kotlin plant at 5-minute steps is about 4000 controller calls; the
  cost is dominated by the optimiser, which is the thing to budget.
- **Nightly or manual workflow:** the cohort sweep, and the simglucose cross-check with its pinned Python. Model it
  on `.github/workflows/aaps-plus-pump-scenarios.yml`, which already fans scenarios out into a job matrix.
- **Instrumented, unchanged:** Android timing, WorkManager debounce and the composed path to a pump stay with
  `LoopTest` and the pump scenarios. The controller harness must not grow a transport.

---

## 7. What would make this expensive to maintain

- **A Python dependency in the blocking CI job.** Measured today: simglucose needs Python ≤ 3.11 and
  `setuptools<81`. That pin will rot, and it will rot in the job that gates every pull request. Keep it out.
- **Vendoring simglucose or its cohort.** MIT permits the code; the cohort's provenance is unresolved
  (`CLM-PUB-MATH-0072`), and a transcription of `vpatient_params.csv` into Kotlin carries the same question with
  none of the upstream history.
- **A second scenario language.** The pump scenarios are already a Kotlin API (`PumpScenario.kt`, 854 lines) and
  Autotune fixtures are already Nightscout-shaped JSON. A third convention means three things to learn and three to
  keep working. Use JSON scenario files for the controller harness and reuse the fault vocabulary from
  `PumpEmulatorControl`.
- **Golden files over continuous traces.** Exact-text goldens are right for the quantised command stream and wrong
  for an ODE trace: a JVM upgrade will produce a diff in the last digit and a red CI nobody can act on.
- **Mockito in the harness.** `commonTest` cannot use it at all, and a harness built from mocks tests the mocks.
  Hand-written fakes, as `plugins/aps/build.gradle.kts:56-61` already prescribes.
- **A plant nobody can justify.** The expensive failure mode is not a slow test; it is a plant whose parameters
  cannot be defended at review, which makes every number it produced unusable.

---

## 8. Open questions for the maintainer

1. **Re-wire `exportApsResult`?** Without a call site there is no new real-data corpus. Adding one is a small
   upstream edit in `:implementation` or the new plugin, gated on engineering mode as today.
2. **Which real data may the harness use, and where does it live?** A database copy and a Nightscout window are both
   personal data; neither belongs in the repository. The scenarios committed should be synthetic or derived.
3. **Plant route for (d):** the cheaper different-variant Hovorka plant from the pinned ledger equations first, or
   the S2008 port straight away?
4. **Paired comparison against Oref1 (settled in `plan.md`):** adopted as the Tier 2 engineering gate, while
   70%/80% TIR stay as Tier 3 reported aims.
5. **Cohort size and run budget.** 10 subjects × 2 scenario families × 14 days is the smallest thing that can
   support a median and a worst case; it is also the thing that sets the nightly job's runtime.

## 9. What this document did not verify

- No Gradle task was run. Module layout, source-set and task claims come from the build files cited, not from a
  build.
- The S2008-versus-S2013 cohort provenance statement is taken from the inherited ledger (`SRC-PUB-MATH-0023`, Dalla
  Man C, et al. *The UVA/PADOVA Type 1 Diabetes Simulator: New Features.* J Diabetes Sci Technol 2014;8(1):26-34,
  [PMC4454102](https://pmc.ncbi.nlm.nih.gov/articles/PMC4454102/)); PMC served a browser check rather than the
  article when fetched for this document, so the quotation was not re-confirmed first-hand.
- ReplayBG was not run: it needs personal data and is GPL-3.0. Its closed-loop capability is taken from its
  published documentation, cited above.
- simglucose numbers are single measurements on this machine, with one subject and one scenario. They are
  indicative of cost, not a benchmark.
- The GMI formula was confirmed in the mg/dL form only; the mmol/L variant was not verified.
