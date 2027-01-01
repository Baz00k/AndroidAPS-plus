# AAPS integration surface for a new APS plugin

Read-only map of this checkout, for a model-predictive closed-loop controller in its own module. It records what the
code does, not what the controller should do. Nothing was built or run; every statement comes from reading source,
except where section 9 says otherwise.

**Status update:** the Stage 5 plugin and Stage 6 shadow mode are implemented in `:plus:closedloop`
([../stage5-plugin.md](../stage5-plugin.md), [../stage6-shadow-and-rollback.md](../stage6-shadow-and-rollback.md));
see [../README.md](../README.md) for the current module map.

A citation gives the full repo-relative path the first time on a line or table row, then the file name only.
"Clone" means the copy of the APS result that the Loop constrains and enacts.

## Read this first

1. **Only the APS enforces max IOB, LGS and SMB permission.** `getMaxIOBAllowed` and `isSMBModeEnabled` are read only by
   the APS plugins (and max IOB by the check of Objective 6, `plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/objectives/Objective6.kt:44`). The Loop, the queue and the pump wrapper
   apply rate and bolus-size limits and a separate SMB interval, nothing else. An APS that does not read them doses in low-glucose-suspend mode and with SMB switched off (section 5).
2. **NaN is clamped to the maximum dose, not rejected** (section 3.5).
3. **A new `Algorithm` value that sets `eventualBG` aborts the run before the pump**, until the persistence converter
   knows it. With `eventualBG` null the result is enacted but never stored (section 1.4).
4. **"No result" and "no rate" leave the running temp basal alone**, including a high one (sections 1.3, 3.1).
5. **`tempBasalFallback` is only a request to the plugin.** The Loop does not remove the SMB itself (section 3.4).

## 1. APS plugin contract

### 1.1 `APS` interface

| Member | Meaning | Source |
|---|---|---|
| `algorithm` | Identity of the algorithm | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:10` |
| `lastAPSResult: APSResult?` | The output channel: `invoke` returns nothing, the Loop reads this property afterwards | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:15`; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:582-583` |
| `lastAPSRun: Long` | Epoch ms of the last run | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:20` |
| `suspend invoke(initiator, tempBasalFallback)` | Compute one decision. `tempBasalFallback = true` means the previous SMB failed | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:84` |
| `getGlucoseStatusData(allowOldData): GlucoseStatus?` | Must be implemented: the app-wide provider delegates to the active APS | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:91`; `implementation/src/commonMain/kotlin/app/aaps/implementation/iob/GlucoseStatusProviderImpl.kt:21-22` |
| `isEnabled()` | Supplied by `PluginBase` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:77` |
| `usingDynamicIsf()`, `supportsDynamicIc()` | Default false. If true, the profile asks the APS for ISF or IC | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:26, 40`; `core/objects/src/commonMain/kotlin/app/aaps/core/objects/profile/ProfileSealed.kt:333-349` |
| `getIsfMgdl(...)`, `getIc(...)` | Default implementation throws; called only when the flags above are true | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:56, 63, 71` |
| `offersDynamicSensitivity()`, `getSensitivityOverviewString()` | UI only; defaults false and null | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APS.kt:34, 46` |

`invoke` must clear `lastAPSResult` before it can return early. Otherwise the Loop reads the previous cycle's result and
enacts it again. OpenAPSSMB clears it first: `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:284`.

### 1.2 Data types

Glucose is mg/dL everywhere in these types, whatever unit the user sees. "Input" and "output" are from the algorithm's
point of view.

**`RT`: raw algorithm output, and the JSON sent to Nightscout and stored** (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/RT.kt:19-49`). Everything is nullable except
where noted.

| Field | Type | Unit and meaning |
|---|---|---|
| `algorithm` | enum, default `UNKNOWN` | Copied to the `APSResult` (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:102`) |
| `runningDynamicIsf` | `Boolean`, **no default** | Must always be passed |
| `timestamp`, `deliverAt` | `Long?` | Epoch ms; ISO text on the wire |
| `rate` | `Double?` | Absolute U/h of insulin |
| `duration` | `Int?` | Minutes |
| `units` | `Double?` | Micro bolus, U of insulin |
| `bg`, `eventualBG`, `targetBG` | `Double?` | mg/dL. `eventualBG` also controls persistence (1.4) |
| `insulinReq`, `IOB` | `Double?` | U |
| `COB` / `carbsReq` / `carbsReqWithin` | `Double?` / `Int?` / `Int?` | g / g / min |
| `sensitivityRatio` | `Double?` | Ratio, 1.0 neutral |
| `variable_sens` | `Double?` | mg/dL per U. Not only for display, see 1.5 |
| `isfMgdlForCarbs` | `Double?` | mg/dL per U, for AAPSClient |
| `predBGs` | `Predictions?` | See below |
| `reason` | `StringBuilder`, non-null | Free text for user and Nightscout |
| `consoleLog`, `consoleError` | `MutableList<String>?` | Debug text; `consoleError` becomes `scriptDebug` (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:122`) |

**`APSResult`: what the Loop handles** (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:7-77`). Implemented by `DetermineBasalResult`; plugins receive a
`() -> APSResult` provider and call `with(rt)`.

| Group | Fields | Notes |
|---|---|---|
| Output, non-null | `date` ms, `reason`, `rate` U/h, `duration` min, `smb` U, `carbsReq` g, `carbsReqWithin` min, `deliverAt` ms, `targetBG` mg/dL, `hasPredictions` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:11-22`. Before `with`, `rate` and `duration` are -1 and `smb` is 0 (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:66-73`) |
| Output, nullable | `variableSens`, `isfMgdlForCarbs`, `scriptDebug` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:23-25` |
| Set by the Loop | `percent`, `usePercent`, `rateConstraint`, `percentConstraint`, `smbConstraint` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:14, 17, 49-51`; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:595-607` |
| Set by the plugin after `with` | `inputConstraints`, `autosensResult`, `iobData`, `glucoseStatus`, `currentTemp`, `oapsProfile`, `oapsProfileAutoIsf`, `mealData`; all nullable | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:48, 55-61`; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:484-492` |
| Request flags | `isTempBasalRequested` is stored; `isBolusRequested` is computed as `smb > 0.0`; `isCarbsRequired` as `carbsReq > 0` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:42-44` |

**`OapsProfile`: input, Oref-specific** (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/OapsProfile.kt:6-51`). All non-null except `lgsThreshold: Int?` (mg/dL).
A new controller needs it only if it stores itself as SMB (section 7).

- Limits: `max_iob` U; `max_basal`, `max_daily_basal`, `current_basal` U/h; `bolus_increment` U; `maxSMBBasalMinutes` min;
  `SMBInterval` min.
- Therapy: `sens` mg/dL/U; `carb_ratio` g/U; `min_bg`, `max_bg`, `target_bg` mg/dL.
- `variable_sens`, `insulinDivisor` and `TDD` are for dynamic ISF; `dia` and `min_5m_carbimpact` are AMA only.

**Other inputs**

| Type | Fields and units | Source |
|---|---|---|
| `GlucoseStatus` (interface, all non-null) | `glucose` mg/dL; `delta`, `shortAvgDelta`, `longAvgDelta` mg/dL per 5 min; `noise`; `date` ms | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/GlucoseStatus.kt:3-11` |
| `CurrentTemp` | `duration` = **remaining** min; `rate` U/h absolute; `minutesrunning: Int?` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/CurrentTemp.kt:6-10` |
| `MealData` | `carbs`, `mealCOB` g; two slopes (defaults 0 and 999); `lastBolusTime`, `lastCarbTime` ms; `usedMinCarbsImpact` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/MealData.kt:6-15` |
| `IobTotal` | `time` ms; `iob` U; `activity` U/min; `basaliob` U; `lastBolusTime` ms; `iobWithZeroTemp: IobTotal?`; others non-null, default 0 | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/IobTotal.kt:7-21` |
| `AutosensResult` | `ratio`, `ratioFromTdd`, `ratioFromCarbs` default 1.0; the text fields say why | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/AutosensResult.kt:6-19` |
| `Predictions` | `IOB`, `ZT`, `COB`, `aCOB`, `UAM`: each `List<Int>?`, mg/dL, 5-minute steps. Element 0 is "now" and is not plotted | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/Predictions.kt:6-12`; `implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:215-287` |

`CurrentTemp` is filled with `0 / 0.0 / null` when no temp runs (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:331-335`). A rate of 0.0 therefore means
"zero temp" only when `duration > 0` or `minutesrunning != null`.

### 1.3 What each output means on the wire

`with(rt)` sets `isTempBasalRequested` only if **both** `rate` and `duration` are non-null, and raises a negative rate to
0.0 (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:112-116`). From there:

| Output | Result |
|---|---|
| `rate` or `duration` null | No temp basal command. The Loop returns `success=true, enacted=false` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:857-858`). The running temp continues, and an SMB may still follow. After constraints the clone shows `rate = 0.0` (raised from -1), but the request flag stays false, so this is not a suspend |
| `rate = 0.0` and `duration = 0` | **Cancel** the running temp, or a successful no-op if there is none (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:871-880`) |
| Rate within one `basalStep` of the pump's base basal, any duration | Also a **cancel** or no-op, by the same condition (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:871`) |
| Any other `rate` + `duration` | **Set** an absolute temp: U/h for that many minutes. It is skipped when an equal temp has more than 5 min left and the request adds less than 30 min (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:914-921`) |
| `rate = 0.0`, `duration > 0` | A zero temp (suspends basal), unless base basal is itself below one step |
| `units > 0` | Request an SMB of that many U, after the temp basal step |
| `units` null or 0 | No SMB (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:117`) |
| `lastAPSResult = null` | No decision: no command, the running temp continues, GUI shows "no APS selected" (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:587-590`) |

Neither the Loop nor the queue validates `duration`. A non-zero rate with duration 0 or a negative duration reaches the
driver (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:932`, `implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:784-794`).

### 1.4 Results without `eventualBG`, and storage

- `stoppedEarly` is `eventualBG == null` (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:127-128`). Such a result **is enacted** but not stored
  (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:941-944`). Its documented meaning is "stopped at the CGM checks" (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:27-37`).
- Otherwise it is stored before enactment (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:592`). `toDb()` accepts only AMA, SMB and AUTO_ISF, and throws
  "Unsupported" for the rest (`database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt:71-99`). `insertOrUpdateApsResult` rethrows
  (`database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/PersistenceLayerImpl.kt:2682-2703`), so the run ends without a pump command.
- An SMB result must carry a `GlucoseStatusSMB`; an AUTO_ISF result a `GlucoseStatusAutoIsf`. The casts are unchecked
  (`database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt:77, 90`).
- `newAndClone()` rebuilds from `RT` alone (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:160`). `percent`, `usePercent`, `inputConstraints` and
  all input fields are lost on the clone.
- The stored JSON tolerates NaN (`database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt:21-24`). `json()`, used for the Nightscout device status, throws on
  NaN or infinity on purpose (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:161-182`).

### 1.5 Who else reads the active APS or its result

- `variable_sens` of stored results feeds `IsfForCarbs`, a 24 h average (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/aps/IsfForCarbs.kt:33-96`). That value drives COB, the
  bolus wizard and the overview. If the newest row has none, the profile ISF is used.
- The overview draws predictions from the clone (`lastRun.constraintsProcessed`): `workflow/src/commonMain/kotlin/app/aaps/workflow/PostCalculationRunner.kt:121, 147`.
- AAPSClient decodes `RT` from Nightscout. It skips `UNKNOWN` and early-stopped results (`plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/data/NSDeviceStatusHandler.kt:286, 289`);
  a client that does not know a new enum name fails to decode it and stores nothing (`plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/data/NSDeviceStatusHandler.kt:258-269`).
- The AAPS and WeightedAverage sensitivity plugins are visible only when no APS is active or it is AMA
  (`plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityAAPSPlugin.kt:59-60`, `plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityWeightedAveragePlugin.kt:57-58`). A new algorithm gets Oref1 sensitivity.

## 2. How an existing APS plugin is built and registered

### 2.1 Class, using OpenAPSSMB

| Part | How | Source |
|---|---|---|
| DI scope | `@SingleIn(AppScope::class) @Inject`, constructor injection (Metro) | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:79-105` |
| Supertypes | `PluginBaseWithPreferences(...)`, `APS`, `PluginConstraints` | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:106-125` |
| `PluginDescription` | `mainType(PluginType.APS)`, `composeContent`, `icon`, `pluginName`, `showInList`, `description`; `setDefault()` belongs to SMB only | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:107-122` |
| Own preference keys | `ownPreferences = ApsIntentKey.entries` | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:123` |
| Run | `invoke` on `Dispatchers.Default` | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:282-500` |
| Constraints | Super bolus, max IOB, basal, SMB, UAM, autosens | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:504-566` |
| Settings page | `getPreferenceScreenContent()` | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:567-603` |

`invoke` in order: clear the result (284); check profile, enabled, glucose (288-302); hard limits on DIA, IC, ISF and basal
(306-315); current temp (330-335); targets and temp target (336-345); autosens (370-383); IOB array and meal data (385-386);
`OapsProfile` with constraint results (388-432); SMB permission (433); non-finite input check (440-459); algorithm (472-483);
attach inputs and publish (484-496). All in `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:282-500`.

OpenAPSAutoISF has the same shape (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt:72-120`). Two differences matter:

- It is disabled unless engineering mode and a dev build are both on, through `.enforce(EnforcedState.Disabled) { ... }`
  (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt:116`). This is the existing pattern for an experimental APS.
- `usingDynamicIsf()` is always true, and its input is stored in `oapsProfileAutoIsf` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSAutoISF/OpenAPSAutoISFPlugin.kt:150, 390`).

### 2.2 Registration

- The three Oref plugins are provided by a binding container with order keys 210, 220 and 230
  (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/di/ApsPluginRegistrations.kt:36-54`).
- A plugin in another module does not need that file. `HomePlugin` registers itself with
  `@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>()) @IntKey(900)` (`plus/home/src/main/kotlin/app/aaps/plus/home/HomePlugin.kt:20-23`).
  `LoopPlugin` does the same (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:104-108`).
- `MetroGraphs` merges the buckets and sorts by key (`app/src/main/kotlin/app/aaps/di/metro/MetroGraphs.kt:182-208`); `MainApp` hands the list to the plugin store
  (`app/src/main/kotlin/app/aaps/MainApp.kt:292`). Neither needs an edit.
- Keys 231-239 are free. Constraints run in key order and `SafetyPlugin` is 800 (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:45`), where the rate is
  floored to the pump step. An APS keyed above 800 would cap the rate after that rounding.

### 2.3 Selection

- `PluginStore` uses the first enabled APS in key order, else the default one (`implementation/src/commonMain/kotlin/app/aaps/implementation/plugin/PluginStore.kt:123-135`). `activeAPS` is
  nullable (`implementation/src/commonMain/kotlin/app/aaps/implementation/plugin/PluginStore.kt:254-255`).
- The selection is stored as `APS_` + the simple class name (`plugins/configuration/src/commonMain/kotlin/app/aaps/plugins/configuration/configBuilder/ConfigBuilderImpl.kt:361-362`). Renaming the class loses it.
- Switching compares plugins by localized name (`plugins/configuration/src/commonMain/kotlin/app/aaps/plugins/configuration/configBuilder/ConfigBuilderImpl.kt:331`), so the name must be unique.
- The selected APS also syncs to clients by plugin id; a client ignores an id it does not know (`plugins/configuration/src/commonMain/kotlin/app/aaps/plugins/configuration/configBuilder/ConfigBuilderImpl.kt:113-114, 163`).

### 2.4 Preference keys

- Key enums implement the `*PreferenceKey` interfaces and are registered through `ownPreferences`
  (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/plugin/PluginBaseWithPreferences.kt:12-23`, `implementation/src/commonMain/kotlin/app/aaps/implementation/sharedPreferences/PreferencesImpl.kt:471-474`). They may live in the plugin's own module, as
  `HomeStringKey`, `HomeIntKey` and `HomeBooleanKey` do (`plus/home/src/main/kotlin/app/aaps/plus/home/HomePlugin.kt:29`). A key nobody registers is skipped by export.
- Existing shared keys, all in `core/keys`:

| Key | Also read by | Source |
|---|---|---|
| `ApsSmbMaxIob` (U) | | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt:99` |
| `ApsMaxBasal` (U/h) | Equil driver, Objective 4 | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt:87`; `pump/equil/src/main/kotlin/app/aaps/pump/equil/EquilPumpPlugin.kt:183-194`; `plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/objectives/Objective4.kt:36` |
| `ApsMaxDailyMultiplier`, `ApsMaxCurrentBasalMultiplier` | | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt:123, 134` |
| `SafetyMaxBolus` (U) | `SafetyPlugin`, for every bolus | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/DoubleKey.kt:77`; `plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:152` |
| `ApsUseSmb` | Written by automation. Since 4.0.2 a scene no longer writes it: while the scene runs, its SMB setting is the switch in force (`SmbSwitch`), and the APS reads `SmbSwitch.inForce()` instead of the key | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/BooleanKey.kt`; `plugins/automation/src/commonMain/kotlin/app/aaps/plugins/automation/actions/ActionSMBChange.kt:36`; `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/SmbSwitch.kt`; `implementation/src/commonMain/kotlin/app/aaps/implementation/scenes/SmbSwitchImpl.kt:31-48` |
| `ApsMaxSmbFrequency` (min) | Loop and queue, whichever APS runs | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/IntKey.kt:312`; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:952`; `implementation/src/commonMain/kotlin/app/aaps/implementation/queue/commands/CommandSMBBolus.kt:41` |
| `ApsLgsThreshold` | | `core/keys/src/commonMain/kotlin/app/aaps/core/keys/UnitDoubleKey.kt:25` |

`GlucoseStatusSMB.delta` and `shortAvgDelta` are not only measured: `createBucketedData5min` interpolates the
readings in between once the spacing exceeds 8 whole minutes (`abs((bgTime - lastBgTime) / 60000) > 8`) and marks
the points `filledGap`, while `createBucketedDataRecalculated` marks any grid point more than 30 s from both
neighbours `filledGap` (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt`),
and `DeltaCalculator` averages them without looking at that flag
(`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPS/DeltaCalculator.kt`); only AutoISF's own
calculator filters on it. An APS that doses on those deltas has to decide what it does with a gap of its own.

A new APS has to read `SmbSwitch.inForce()`, as `OpenAPSSMBPlugin` does. Reading `ApsUseSmb` alone would miss the running scene's setting, so a scene that turns SMB off would not stop its SMB, and nothing later in the path would.

### 2.5 Strings and Compose UI

- An Android library module uses `TextRef.AndroidRes(R.string.x)`, as `YpsoPumpPlugin` does (`pump/ypsopump/src/main/kotlin/app/aaps/pump/ypsopump/YpsoPumpPlugin.kt:128-130`).
- A KMP module calls `registerKeyStrings("name")` (`plugins/aps/build.gradle.kts:9`) and must be listed in
  `buildSrc/src/main/kotlin/StringOwnerModules.kt:58-78, 87-92`, an upstream file.
- The plugin screen is a `ComposablePluginContent` (`core/ui/src/commonMain/kotlin/app/aaps/core/ui/compose/ComposablePluginContent.kt:11-31`). `OpenAPSComposeContent` is the example
  (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSComposeContent.kt:14-45`); it lives in `:plugins:aps` and shows Oref inputs (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSViewModel.kt:51-215`).
- Its pull-to-refresh calls `apsPlugin.invoke(..., false)` directly (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSViewModel.kt:78`): outside the Loop's mutex and
  without enactment. A plugin must tolerate two concurrent `invoke` calls if its screen copies this.
- Settings show the active APS's preference page (`ui/src/commonMain/kotlin/app/aaps/ui/compose/preferences/AllPreferencesScreen.kt:120`).

## 3. From decision to pump

### 3.1 Trigger and entry checks

1. New glucose → calculation → `PostCalculationRunner` calls the Loop. It needs a reading less than 9 min old, and runs
   at most once per glucose timestamp (`workflow/src/commonMain/kotlin/app/aaps/workflow/PostCalculationRunner.kt:106-118`). **No fresh glucose means no run at all**, so the
   APS gets no chance to cancel a high temp.
2. Other triggers: a temp target change, debounced 10 s (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:210-222`); pull-to-refresh on the Loop screen
   (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/compose/LoopViewModel.kt:73`); the "Accept temp" button (`ui/src/commonMain/kotlin/app/aaps/ui/compose/main/MainViewModel.kt:728`); the SMB fallback (3.4).

`LoopPlugin.invoke` runs under a non-reentrant mutex (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:550`). In order:

| Check | If it fails | Line |
|---|---|---|
| Reconcile the running mode with pump state and constraints; may switch to DISABLED, OPEN, LGS or SUSPENDED_BY_PUMP | Mode changes in the database | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:417-516, 555` |
| Mode is not `DISABLED_LOOP` | GUI message, return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:556-561` |
| Loop plugin enabled | **Silent** return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:564` |
| Profile set and valid | GUI message, return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:565-570` |
| Queue empty (waits up to 2 min) | "Pump busy", return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:538-546, 572-576` |
| Base basal ≥ 0.01 U/h | **Silent** return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:579` |
| An APS is active | **Silent** return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:580` |
| `lastAPSResult` not null after `invoke` | GUI message, return | `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:582-590` |

### 3.2 Constrain, then decide whether to enact

1. Store the raw result (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:592`).
2. Clone it and apply basal, percent and bolus constraints to the clone (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:601-607`). The percent step has no
   effect, because the clone's percent is always 0 and `usePercent` always false (1.4).
3. Schedule the Nightscout device status (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:622`).
4. Paused modes (disconnected, suspended, super bolus) return here (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:624-631`).
5. Closed loop or LGS: enact only if `isChangeRequested()`, no bolus is in the queue, and the queue is not held
   (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:689-692`). Otherwise the decision is dropped **without a log line** (`LoopPlugin.kt:750-753`).
6. Any other running mode (open loop): show a suggestion only (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:754-761`).

In open loop the user can accept the suggestion. Acceptance is refused when the queue is held, the mode is paused, or the
result is older than 9 min. It applies the **temp basal only; the SMB is never delivered** (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:804-850`).

### 3.3 Temp basal first, then SMB

The enactment block cannot be cancelled (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:723`).

1. `applyTBRRequest` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:724`).
2. The SMB is attempted only if the temp basal result is `enacted || success` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:727`). `success` includes "no
   temp requested", "nothing to cancel" and "let temp basal run" (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:858, 879, 920`), so it does **not** prove
   that a protective low temp was programmed.
3. `deliverAt` is overwritten with the current time (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:731`). The plugin's own `deliverAt` never limits the SMB.
4. `applySMBRequest` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:733-734`).

`applySMBRequest` refuses the SMB if the newest bolus is inside `ApsMaxSmbFrequency`, the pump is not initialized, the mode
is paused, or a user bolus awaits confirmation (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:951-969`).

### 3.4 Failure and fallback

| Failure | What happens |
|---|---|
| Temp basal fails | No SMB, no fallback, no log in this block: the `if` has no `else` (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:727-747`). The next run decides again |
| SMB fails or is refused | One replaceable job calls `invoke("tempBasalFallback", ..., true)` after 1 s (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:740-742, 1041-1047`) |
| Fallback run, plugin honours the flag | A fresh decision without SMB. OpenAPSSMB passes `!tempBasalFallback` as the start value of the SMB constraint (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:433`) |
| Fallback run, plugin ignores the flag | It may return an SMB again. If that also fails, another fallback is scheduled, about once per second |

There is no retry of a command in the queue. A driver exception becomes a failed result (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandExecutor.kt:306-311`).

### 3.5 Every stage that can change or reject a dose

| Stage | Temp basal | SMB |
|---|---|---|
| `DetermineBasalResult.with` | Negative rate → 0.0 (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:114`) | Copied unchanged (`DetermineBasalResult.kt:117`) |
| Loop constraints (1st pass) | Capped, floored to pump step (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:603`) | Same (`LoopPlugin.kt:607`) |
| Loop request | Pump not initialized or suspended → fail; cancel; let-run (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:857-921`) | Four refusals, see 3.3 |
| Queue, running-mode gate | Non-zero rejected when disconnected or super bolus; **both non-zero and `TEMP_BASAL_ZERO` rejected** when suspended by DST or pump, leaving only `CANCEL_TEMP_BASAL` allowed (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/runningMode/PumpCommandGate.kt:61-99`). Cancel is not gated (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:819-826`) | Rejected in the same modes, except super bolus. The gate **allows** the command if the mode cannot be read (`CommandQueueImplementation.kt:422-427`) |
| Queue, admission | Fails if a temp command is executing. A waiting one is dropped, and its caller is told `success=true` (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:454, 788-789`) | Refused if any bolus is queued or running, during the confirmation pause, or if a newer bolus exists (`CommandQueueImplementation.kt:682-695`) |
| Queue constraints (2nd pass) | `implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:790` | `CommandQueueImplementation.kt:718` |
| While waiting | Dropped if replaced or the queue is cleared | Dropped by a user bolus (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:703`) |
| Command execution | Passed through (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/commands/CommandTempBasalAbsolute.kt:25-28`) | Interval checked again; refused if more than 1 min past `deliverAt` (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/commands/CommandSMBBolus.kt:39-49`) |
| Concentration wrapper | Refused while a concentration change is pending. Constraints a 3rd time, IU→cU, floor to step (`implementation/src/commonMain/kotlin/app/aaps/implementation/pump/PumpWithConcentrationImpl.kt:175-188`) | Same refusal; max bolus guard, IU→cU, floor. **Rounding to 0 returns `success=true, enacted=false`** (`PumpWithConcentrationImpl.kt:144-167`), which the Loop records as a done SMB |
| Driver | May change the dose, see below | May deliver partially; `bolusDelivered` reports the amount |

**Example driver, DanaRS.** It converts the absolute rate to a percentage in 10 % steps, caps it at 500 %, and replaces the
requested duration, except for a zero temp longer than 30 min (`pump/dana/danars/src/main/kotlin/app/aaps/pump/danars/DanaRSPlugin.kt:385-456`).

**`success` is not delivery.** `success` means "processed, maybe nothing to change"; `enacted` means "a change was made"
(`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/pump/PumpEnactResult.kt:7-8`).

**NaN.** `max(0.0, NaN)` is NaN (`implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:114`). `ConstraintObject` compares through `Comparable`
(`core/objects/src/commonMain/kotlin/app/aaps/core/objects/constraints/ConstraintObject.kt:45-51, 58-64`), where NaN is greater than every number. So `setIfGreater(0.0)` does nothing and
`setIfSmaller(max)` sets the maximum: a NaN or +infinite rate becomes max basal, and a NaN SMB becomes max bolus. The Oref
plugins check for this before returning (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/DetermineBasalSMB.kt:152-155`, `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:440-459`); no shared code does.

### 3.6 What is recorded

- Drivers write to `PumpSync`. A driver either creates a provisional bolus before delivery and corrects the same row later
  (`implementation/src/commonMain/kotlin/app/aaps/implementation/pump/PumpSyncImplementation.kt:246-283`), or adds it after reading pump history (`PumpSyncImplementation.kt:285-302`). With the
  second kind, a delivered bolus is missing from the database for a while.
- A record is dropped if there is no profile or if it comes from another pump (`implementation/src/commonMain/kotlin/app/aaps/implementation/pump/PumpSyncImplementation.kt:67-75, 129-162`).
- The newest-bolus query counts provisional rows and ignores priming and invalid rows (`database/impl/src/commonMain/kotlin/app/aaps/database/daos/BolusDao.kt:43-44`).

## 4. Inputs and their freshness

### 4.1 Glucose

| Need | How | Unit and freshness |
|---|---|---|
| Raw readings | `iobCobCalculator.ads.bgReadings` | `GV`, newest first, mg/dL (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:64`). Loaded for 34 h (`workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt:196-200`) |
| 5-minute grid | `ads.getBucketedDataTableCopy()` or `bucketedData` | Null with fewer than 3 readings (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:411-414, 476-479`). Gaps are interpolated and flagged `filledGap` (`AutosensDataStoreObject.kt:490-511`) |
| Value to use | `InMemoryGlucoseValue.recalculated` | smoothed, else calibrated, else raw (`core/data/src/commonMain/kotlin/app/aaps/core/data/iob/InMemoryGlucoseValue.kt:44`). Calibration runs before smoothing (`workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt:220-229`) |
| Latest valid | `ads.actualBg()` | Null when older than 9 min (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:167-170`) |
| Status with deltas | `GlucoseStatusProvider` | Calls back into the active APS (1.1). The Oref version returns null after 7 min (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/GlucoseStatusCalculatorSMB.kt:40`); with one reading all deltas are 0 (`GlucoseStatusCalculatorSMB.kt:46-55`) |
| Data quality | `BgQualityCheck.state` | `FLAT`, `DOUBLED`, `RECALCULATED`, `FIVE_MIN_DATA`, `UNKNOWN` (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/bgQualityCheck/BgQualityCheckPlugin.kt:103-128`) |

- Grid timestamps are not measurement times: readings are moved onto the grid (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:538-571`), and in
  recalculated mode the newest bucket can be up to 30 s in the future (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:424-447`).
- `lastBg()` does not check age or a minimum value (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:154-160`).
- `GlucoseStatusCalculatorSMB` and `DeltaCalculator` live in `:plugins:aps`. A `plus` module must depend on it or bring its
  own.

### 4.2 Insulin on board and activity

All through `IobCobCalculator`, in U of insulin and U/min.

| Call | Gives |
|---|---|
| `calculateFromTreatmentsAndTemps(time, profile)` | One `IobTotal`; time is rounded up to the minute, past values are cached (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:306-341`) |
| `calculateIobArrayForSMB(...)` | 48 points, 5 min apart, from now. Temps are measured against basal × autosens ratio (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:451-462`; `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/TemporaryBasalExtension.kt:83-141`) |
| `calculateIobArrayInDia(profile)` | DIA + 30 min in 5-minute steps (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:437-449`) |
| `calculateAbsoluteIobFromBaseBasals(time)` | IOB of the scheduled basal alone (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:622-645`) |

- **`iob` is net, not absolute**: bolus IOB plus temp basal IOB relative to scheduled basal (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/IobTotalExtension.kt:78-91`).
- **`activity`** is the insulin acting now, in U/min (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/ICfg.kt:111-133`). The app computes its 5-minute glucose effect as
  `-activity * sens * 5` (`workflow/src/commonMain/kotlin/app/aaps/workflow/PrepareGraphDataRunner.kt:384`). It is rounded to 0.0001 and `iob` to 0.001
  (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/IobTotalExtension.kt:23-33`).
- **Future points assume the running temp stops now** (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:660, 699`). `iobWithZeroTemp` adds a zero
  temp from now + 1 min for 240 min (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:319-333`).
- Each temp uses the profile in force **at its start** (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:659, 698`).
- Temps are fetched by start time, so one that began before the look-back window is missing even if it still runs
  (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:655, 694`; `database/impl/src/commonMain/kotlin/app/aaps/database/daos/TemporaryBasalDao.kt:62`).
- Each bolus uses its own insulin curve; priming and invalid boluses count as zero (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/BolusExtension.kt:12-14`).
- Extended boluses count once: as bolus, or as basal when the pump emulates temps with them
  (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:600-620, 665-686`).

### 4.3 Everything else

| Input | How to get it | Unit, freshness |
|---|---|---|
| COB | `getMealDataWithWaitingForCalculationFinish()`, `getCobInfo()` | g (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:391-435`). Without autosens data `mealCOB` is 0, not null |
| Autosens | `getLastAutosensDataWithWaitForCalculationFinish()` | Null when older than 11 min (`plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/IobCobCalculatorPlugin.kt:386-389`; `plugins/main/src/commonMain/kotlin/app/aaps/plugins/main/iob/iobCobCalculator/data/AutosensDataStoreObject.kt:204-231`) |
| Profile | `suspend ProfileFunction.getProfile(): EffectiveProfile?` | The profile confirmed by the pump (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/ProfileFunction.kt:41, 46`). Basal U/h, IC g/U, ISF and targets mg/dL (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/Profile.kt:64-151`); DIA in h and peak in min from `iCfg` |
| Scheduled basal | `profile.getBasal()` | May be the pump-rounded delivered rate (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:244-272`) |
| Temp target | `persistenceLayer.getTemporaryTargetActiveAt(now)` | mg/dL; replaces the profile targets (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:340-345`) |
| Current temp | `ProcessedTbrEbData.getTempBasalIncludingConvertedExtended(now)` | Database view, not a pump query; includes emulated temps (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/ProcessedTbrEbData.kt:7-14`; `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/TemporaryBasalExtension.kt:29-34`) |
| Pump base basal | `ch.fromPump(activePlugin.activePump.baseBasalRate)` | The pump value is in pump units; `ch` is `ConcentrationHelper` (`implementation/src/commonMain/kotlin/app/aaps/implementation/pump/PumpWithConcentrationImpl.kt:133`; `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:425`) |
| Pump steps and limits | `activePlugin.activePump.pumpDescription` | Already scaled to insulin units (`implementation/src/commonMain/kotlin/app/aaps/implementation/pump/PumpWithConcentrationImpl.kt:227-246`) |
| TDD | `TddCalculator`, suspend | U, nullable (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/stats/TddCalculator.kt:10-84`; use at `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:248-259`). It includes the controller's own delivery |
| Hard limits | `HardLimits` | By patient age (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/utils/HardLimits.kt:9-79`). `verifyHardLimits` clamps and notifies; `checkHardLimits` returns a Boolean (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:306-344`) |
| Body weight | Not available | A case-insensitive search of all Kotlin sources for `body weight` and `weightKg` variants found nothing |

## 5. Constraints

`ConstraintsCheckerImpl` asks every **enabled** plugin that implements `PluginConstraints`, in key order
(`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/ConstraintsCheckerImpl.kt:133-139`). The interface is `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/constraints/PluginConstraints.kt:12-27`. Then the active pump's own rate and bolus
caps are applied (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/ConstraintsCheckerImpl.kt:143-146, 163-166`).

| Constraint | Limited by | Read by the platform after the APS? |
|---|---|---|
| Loop invocation | Safety: pump can run temps (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:73-76`); Objectives (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/ObjectivesPlugin.kt:96`); signature check (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/signatureVerifier/SignatureVerifierPlugin.kt:110`); ComboV2 (`pump/combov2/src/main/kotlin/info/nightscout/pump/combov2/ComboV2Plugin.kt:1549`) | Checked before it (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:421`) |
| Closed loop | Safety: dev build, running extended bolus (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:78-90`); Objectives (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/ObjectivesPlugin.kt:112`); free storage (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/storage/StorageConstraintPlugin.kt:47`) | Yes |
| LGS forced | Objectives (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/ObjectivesPlugin.kt:104`); glucose quality (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/bgQualityCheck/BgQualityCheckPlugin.kt:97`) | Only changes the mode (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:473-477`) |
| **Max IOB** | Loop: 0 in LGS mode (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:518-526`); active APS: preference and hard limit (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:509-516`); expired version → 0 (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/versionChecker/VersionCheckerPlugin.kt:51`); doubled glucose → 0 (`plugins/constraints/src/androidMain/kotlin/app/aaps/plugins/constraints/bgQualityCheck/BgQualityCheckPlugin.kt:88`) | **No** |
| **SMB allowed** | Safety: closed loop required (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:92-96`); Objectives (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/ObjectivesPlugin.kt:128`); open loop (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:93-104`); active APS: the SMB switch in force (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:548-552`) | **No** |
| **UAM, autosens, advanced filtering** | Active APS (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:548-566`); Oref1 sensitivity (`plugins/sensitivity/src/commonMain/kotlin/app/aaps/plugins/sensitivity/SensitivityOref1Plugin.kt:221`); Objectives (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/objectives/ObjectivesPlugin.kt:120`); Safety (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:98-101`) | **No** |
| Basal rate, U/h | Active APS: max basal and two multipliers (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/openAPSSMB/OpenAPSSMBPlugin.kt:518-540`); Safety: ≥ 0, hard limit, pump max, floor to step (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:103-122`); pump cap | Yes, three times (3.5) |
| Bolus size, U | Safety: `SafetyMaxBolus`, hard limit, floor to step (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:150-163`); pump cap | Yes, three times (3.5) |
| SMB interval, min | `ApsMaxSmbFrequency`; not a `PluginConstraints` member | Yes, twice (3.5) |
| Extended bolus, carbs, percent rate | Safety (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/safety/SafetyPlugin.kt:124-148, 165-184`) | Not used by an APS |

How a new plugin takes part:

- **As a source.** Implement `PluginConstraints`. The limits in `OpenAPSSMBPlugin` stop applying when another APS is
  active, because the checker skips disabled plugins (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/ConstraintsCheckerImpl.kt:137, 210`). Without its own
  `applyMaxIOBConstraints`, `getMaxIOBAllowed()` is `Double.MAX_VALUE` in normal closed loop
  (`plugins/constraints/src/commonMain/kotlin/app/aaps/plugins/constraints/ConstraintsCheckerImpl.kt:255-256`). Without `applyBasalConstraints`, the rate is limited only by the hard limit and pump.
- **As a reader.** Call `getMaxIOBAllowed()`, `getMaxBasalAllowed(profile)` and
  `isSMBModeEnabled(ConstraintObject(!tempBasalFallback, ...))` in every run and respect the answers. That is the only
  place where LGS, expiry, doubled glucose, objectives and the SMB switch take effect on an SMB.
- **Not covered by any stage:** the sum of temp basal and SMB. Each is limited on its own.

## 6. Module and build

- Template: `plus/home/build.gradle.kts:1-25`. Plugins: `android.library`, `compose.compiler`, `metro`, and the convention plugins
  `android-module-dependencies`, `test-module-dependencies`, `compose-test-module-dependencies`,
  `jacoco-module-dependencies`. Tests use `:shared:tests`.
- Sources go in `src/main/kotlin`, `src/main/res` and `src/test/kotlin`. **All `plus` modules are plain Android
  libraries**, not KMP.
- Unit tests: `./gradlew :plus:<name>:testDebugUnitTest` (`AGENTS.md:41-43`). CI runs that task for all modules (`.github/workflows/aaps-plus-ci.yml:71-74`).
- KMP (`id("kmp-android-library")`, `plugins/aps/build.gradle.kts:1-90`) is needed only if the module must also run on desktop or iOS. Its
  test tasks are `testAndroidHostTest` and `jvmTest`. The desktop shell lists its plugins itself, with no `plus` module
  (`desktop/shell/build.gradle.kts:204-224`).
- Every app flavour gets the `plus` modules (`app/build.gradle.kts:181-182`). `config.APS` is true only in the `full` flavour
  (`app/src/main/kotlin/app/aaps/implementations/ConfigImpl.kt:39-45`), so `showInList` must handle the others.

## 7. Minimal upstream seams

| # | File | Edit | Why it is unavoidable |
|---|---|---|---|
| 1 | `settings.gradle:27-29` | `include ':plus:<name>'` | Gradle does not see the module otherwise |
| 2 | `app/build.gradle.kts:181-182` | `implementation(project(":plus:<name>"))` | Metro finds the plugin only on the app's classpath |
| 3 | `app/src/test/kotlin/app/aaps/di/metro/ContributedPluginsTest.kt:31-51` | Add the order key | The test asserts the exact key set; `900 /* AAPS+ home */` is the precedent |
| 4 | `app/src/testFull/resources/prefs-schema.txt:214-217` | Regenerate | Only if the plugin has its own preference keys; a test compares the file (`app/src/testFull/kotlin/app/aaps/keys/PreferenceKeySnapshotTest.kt:68-86`) |
| 5 | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:71-76` | New `Algorithm` value | Own identity in results, on the wire and in the UI |
| 6 | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/APSResult.kt:42-47` | Same value in the database enum | The converter maps one enum to the other |
| 7 | `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt:26-52, 70-100, 102-116` | Four `when` branches | Without them the run aborts (1.4) |

Seams 5-7 belong together. Two ways to avoid them exist in the code, each with a cost:

- **Report `Algorithm.SMB`** with an `OapsProfile` and `GlucoseStatusSMB`. Stored results then cannot be told apart from
  OpenAPSSMB's.
- **Keep `UNKNOWN` and leave `eventualBG` null** (or supply another `APSResult` implementation with `stoppedEarly = true`).
  Results are enacted but never stored, locally or on clients. History, replay and the `IsfForCarbs` average are lost.

Conditional seams: `buildSrc/src/main/kotlin/StringOwnerModules.kt:58-78` for a KMP module with strings; **mandatory** `ios/shell/build.gradle.kts` (`migratedModules`) and `ShellInfo.LINKED_MODULES` whenever any module declares `iosArm64()` or `id("kmp-android-library")` (`ios/shell/build.gradle.kts:87-110` fails `checkMigratedModules` otherwise); the desktop shell if desktop clients must know the plugin; a new typed field in `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:55-61` if the controller's inputs should be stored in their own type; an out-of-band shadow hook (never touching `apsResults`) for Stage 6 shadow logging.

**No edit needed:** `ApsPluginRegistrations`, `MetroGraphs`, `PluginStore`, `ConfigBuilderImpl`, `LoopPlugin`,
`CommandQueueImplementation`, any pump driver.

An older build that reads a row with a new enum name throws, because the column is read with `valueOf`
(`database/impl/src/commonMain/kotlin/app/aaps/database/Converters.kt:126-129`).

## 8. Where the inherited spec is wrong for this checkout

The spec is `docs/closed-loop/inherited/SPEC.md`; its AAPS part is `docs/closed-loop/inherited/SPEC.md:153-193`. It pins files by SHA-256.

**Wrong or misleading**

| # | The spec says | This checkout |
|---|---|---|
| 1 | Integration sources are pinned in `aaps-sources.json` | Every AAPS source pin is stale. Most files moved from `src/main` to `src/commonMain` or `src/androidMain`; no moved file still has its pinned hash. `ImplementationModule.kt` and `LoopFragment.kt` are gone (Metro annotations and Compose screens). `pump/danar` is now `pump/dana/danar` |
| 2 | An SMB follows "only after a TBR **callback** reports success"; checklist 5 and 6 test callbacks | There are no callbacks. Queue methods are suspend functions that return a `PumpEnactResult` after the command finished (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:784-794`). The order and the success condition still hold |
| 3 | "Queued bolus" is an outcome to test (checklist 6) | The Loop waits for the bolus (`implementation/src/commonMain/kotlin/app/aaps/implementation/queue/CommandQueueImplementation.kt:732`). `queued` is only a GUI placeholder (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:693-697`). An SMB is refused, not queued behind another bolus (`CommandQueueImplementation.kt:682-685`) |
| 4 | "SMB failure recomputes with bolus disabled", without repeated retries (checklist 5) | The Loop only passes a flag. The **plugin** must disable the bolus, or the fallback repeats about every second (3.4) |
| 5 | "Nonfinite data ... rejected" (checklist 2) | Shared code turns NaN into the maximum dose (3.5). Rejection must happen in the plugin |
| 6 | Preserve intent "through clone/constraints/persistence" | The clone is rebuilt from `RT` alone (1.4). Anything not in `RT` is lost, and "no change" shows a clone rate of 0.0 |
| 7 | Outcomes are "a decision" or "no APS result" | There is a third: a result without `eventualBG` is enacted but never stored (1.4) |
| 8 | "Add a dedicated result/input serialization path" | It is a precondition for dosing, not an addition: an unknown algorithm with `eventualBG` aborts the run (1.4) |
| 9 | Preserve LGS, doubled-glucose and expiry zero constraints | True, but it does not say that these act **only** through `getMaxIOBAllowed()`, which nothing after the APS reads (section 5) |
| 10 | Bolus in "U"; pump base basal is the neutral-cancel reference | Insulin units and pump units are now separate types. `baseBasalRate` needs `ConcentrationHelper`, and pump steps must come from `activePump.pumpDescription` (4.3) |
| 11 | Rebuild past delivery against the profile in force "at each past time" | App IOB uses the profile at the **start** of each temp (4.2). A reconstruction that follows the spec will differ from app IOB when the profile changes during a temp |
| 12 | "Capability/style flags" for the pump | The percent path cannot be reached: the clone never has `usePercent` (3.2). Only absolute temps are enacted |
| 13 | The command deadline is "refreshed" (checklist 8), as a case to test | It is unconditional: `deliverAt` from the plugin is always overwritten (`plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/loop/LoopPlugin.kt:731`). An SMB based on old glucose must be stopped in the plugin |

**Missing from the spec**

- An SMB below the pump step after concentration conversion returns `success` with nothing delivered (3.5).
- A replaced temp basal command reports `success=true` to its caller (3.5).
- A failed temp basal has no fallback and no log in the Loop (3.4).
- Without fresh glucose the APS is not called, so it cannot cancel a high temp (3.1).
- `variable_sens` in a stored result changes COB and wizard results (1.5).

**Checked and still correct**

- The 7-minute glucose cutoff belongs to Oref, not to the platform (4.1).
- A null rate or duration leaves the temp running; `0/0` cancels; a rate near pump base basal also cancels (1.3).
- An equivalent temp is left running, and the Loop does not validate `duration` (1.3).
- A `Double.MAX_VALUE` from a max getter is not a usable limit, and Oref's SMB preference is inactive under another APS
  (section 5).
- Extended boluses that emulate temps must be counted once; provisional boluses count for spacing, priming does not
  (3.6, 4.2).
- No body-weight source exists (4.3).

## 9. Limits of this map

- **Nothing was built or run in AAPS.** The NaN ordering in 3.5 was confirmed only with a small Java program
  (`0 > NaN` false, `25 < NaN` true for boxed doubles), plus the Kotlin rule that generic comparison uses `compareTo`.
- **Drivers:** only DanaRS and the virtual pump were read for dose handling. Other drivers may round, cap or replace
  durations differently.
- **Database version:** seam 6 adds an enum name stored as text, so a schema change is not expected. This was not tested
  against Room's schema check (`DATABASE_VERSION` is 36, `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabase.kt:50`).
- **Seams 1-4** follow the files the home module changed. Other repository-wide tests could still object to a new module.
