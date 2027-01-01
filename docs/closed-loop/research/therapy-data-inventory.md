# Therapy data inventory

Read-only source snapshot (captured Dec 2026; treat `:line` references as point-in-time pointers and re-verify against current source after rebases). All paths repo-relative. `—` means not stated in source.

## 1. Therapy models (`core/data` etc.)

### Shared types

| Type | Path:line | Fields |
|---|---|---|
| `HasIDs` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/HasIDs.kt:3` | `id: Long` non-null (`:5`); `version: Int` non-null (`:6`); `dateCreated: Long` non-null (`:7`); `isValid: Boolean` non-null (`:8`); `referenceId: Long?` nullable (`:9`); `ids: IDs` non-null (`:10`) |
| `TimeStamped` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TimeStamped.kt:8` | `timestamp: Long` non-null; event time in milliseconds since epoch (`:10-11`) |
| `IDs` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/IDs.kt:7` | `nightscoutSystemId: String?` (`:8`); `nightscoutId: String?` (`:9`); `pumpType: PumpType?` (`:10`); `pumpSerial: String?` (`:11`); `temporaryId: Long?` (`:12`); `pumpId: Long?` (`:13`); `startId: Long?` (`:14`); `endId: Long?` (`:15`) — all nullable |
| `ICfg` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/ICfg.kt:11` | `insulinLabel: String` non-null (`:15`); `insulinEndTime: Long` non-null, DIA in ms (`:17-19`); `insulinPeakTime: Long` non-null, peak from start in ms (`:21-23`); `concentration: Double` non-null default 1.0 (`:25-27`); computed `dia: Double` hours rounded 0.1 (`:65-66`); `peak: Int` minutes (`:71-72`); `isUsable: Boolean` (`:82-83`); `insulinNickname: String` (`:104`) |
| `Block` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/data/Block.kt:5` | `duration: Long` non-null (ms, day schedule — `checkSanity` sums 1 day `:7-10`); `amount: Double` non-null |
| `TargetBlock` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/data/TargetBlock.kt:5` | `duration: Long` non-null (ms, day schedule `:7-10`); `lowTarget: Double`; `highTarget: Double` (both in profile unit by `ProfileSealed` `:353-355`; mean converted via `toMgdl`) |
| `GlucoseUnit` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/GlucoseUnit.kt:4` | enum `MGDL("mg/dl")` (`:7`), `MMOL("mmol")` (`:8`); `displayLabel` (`:10-14`); `fromText` defaults `MGDL` (`:18`) |
| `TrendArrow` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TrendArrow.kt:18` | enum values with wire `text`: `NONE("NONE")`, `TRIPLE_UP("TripleUp")`, `DOUBLE_UP("DoubleUp")`, `SINGLE_UP("SingleUp")`, `FORTY_FIVE_UP("FortyFiveUp")`, `FLAT("Flat")`, `FORTY_FIVE_DOWN("FortyFiveDown")`, `SINGLE_DOWN("SingleDown")`, `DOUBLE_DOWN("DoubleDown")`, `TRIPLE_DOWN("TripleDown")` (`:19-28`); `fromString` falls back `NONE` (`:33-34`) |
| `SourceSensor` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/SourceSensor.kt:15` | enum sensor names `text` + aliases (`:15-66`); `fromString` falls back `UNKNOWN` (`:90-95`) |

### GV — glucose value

Type: `GV` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/GV.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `GV.kt:6` |
| `version` | `Int` | no | row version, default 0 | `GV.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1; unit not stated in model | `GV.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `GV.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `GV.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `GV.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `GV.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms at timestamp (`SystemTimeZone.kt:5-8`), default `systemUtcOffsetAt(timestamp)` | `GV.kt:13` |
| `raw` | `Double?` | yes | raw/filtered CGM value; mapped from `NSSgvV3.filtered` and written back as `filtered`; wire unit mg/dL (`plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/GlucoseValueExtension.kt:17`, `:32,35`) | `GV.kt:14` |
| `value` | `Double` | no | glucose value; canonical mg/dL (see §6) | `GV.kt:15` |
| `trendArrow` | `TrendArrow` | no | trend arrow enum | `GV.kt:16` |
| `noise` | `Double?` | yes | noise value from Nightscout `noise` | `GV.kt:17` |
| `sourceSensor` | `SourceSensor` | no | CGM source sensor | `GV.kt:18` |

### BS — bolus

Type: `BS` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/BS.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `BS.kt:6` |
| `version` | `Int` | no | row version, default 0 | `BS.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1 | `BS.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `BS.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `BS.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `BS.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `BS.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms | `BS.kt:13` |
| `amount` | `Double` | no | insulin amount, U (`RemoteTreatment.insulin` “Amount of insulin” `:53`; `DetailedBolusInfo.insulin` → `BS.amount` `DetailedBolusInfo.kt:24,58-62`) | `BS.kt:14` |
| `type` | `BS.Type` | no | `NORMAL` (`:38`), `SMB` (`:39`), `PRIMING` (`:40`); `fromString` falls back `NORMAL` (`:44`) | `BS.kt:15` |
| `notes` | `String?` | yes | free text, default null | `BS.kt:16` |
| `isBasalInsulin` | `Boolean` | no | basal insulin flag, default false | `BS.kt:17` |
| `iCfg` | `ICfg` | no | insulin configuration used (`ICfg.kt:11`) | `BS.kt:18` |

Markers: `BS.Type.PRIMING` = priming; `BS.Type.SMB` = SMB; `isValid == false` = invalid. `BS.iobCalc` ignores `isValid == false` and `PRIMING` (`core/data/src/commonMain/kotlin/app/aaps/core/data/model/BolusExtension.kt:12-13`). `Bolus.Type` DB enum has same `NORMAL`, `SMB`, `PRIMING` (`database/impl/src/commonMain/kotlin/app/aaps/database/entities/Bolus.kt:47-51`).

### CA — carbs

Type: `CA` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/CA.kt:7` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `CA.kt:8` |
| `version` | `Int` | no | row version, default 0 | `CA.kt:9` |
| `dateCreated` | `Long` | no | creation time, default -1 | `CA.kt:10` |
| `isValid` | `Boolean` | no | validity flag, default true | `CA.kt:11` |
| `referenceId` | `Long?` | yes | version-chain reference | `CA.kt:12` |
| `ids` | `IDs` | no | Nightscout/pump ids | `CA.kt:13` |
| `timestamp` | `Long` | no | event time, ms epoch | `CA.kt:14` |
| `utcOffset` | `Long` | no | UTC offset in ms | `CA.kt:15` |
| `duration` | `Long` | no | duration in ms (`:16`); `require(duration <= 10 hours in ms)` (`:23`) | `CA.kt:17` |
| `amount` | `Double` | no | carbs in grams (`ECarbs.grams` → `CA.amount` `DetailedBolusInfo.kt:80-84`; `CalculationResults.kt:259`); `require(abs(amount) <= 400)` (`CA.kt:24`) | `CA.kt:18` |
| `notes` | `String?` | yes | free text, default null | `CA.kt:19` |

No type enum on `CA`; invalid = `isValid == false`.

### TB — temporary basal

Type: `TB` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TB.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `TB.kt:6` |
| `version` | `Int` | no | row version, default 0 | `TB.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1 | `TB.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `TB.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `TB.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `TB.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `TB.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms | `TB.kt:13` |
| `type` | `TB.Type` | no | `NORMAL` (`:41`), `EMULATED_PUMP_SUSPEND` (`:42`), `PUMP_SUSPEND` (`:43`), `SUPERBOLUS` (`:44`), `FAKE_EXTENDED` in-memory only (`:45`); `fromString` falls back `NORMAL` (`:50`) | `TB.kt:14` |
| `isAbsolute` | `Boolean` | no | true: `rate` absolute; false: `rate` percent of profile basal | `TB.kt:15` |
| `rate` | `Double` | no | `isAbsolute=true` → U/h; `isAbsolute=false` → percent (100 = 100% of profile basal) (`core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/TemporaryBasalExtension.kt:32-38`, `:55-58`) | `TB.kt:16` |
| `duration` | `Long` | no | duration in ms (`:17`); `require(duration > 0)` (`:22`) | `TB.kt:18` |
| `end` | `Long` | no | computed `timestamp + duration` (`:54-55`) | `TB.kt:54` |

Markers: invalid = `isValid == false`; no priming/SMB value in `TB.Type`. `PUMP_SUSPEND`/`EMULATED_PUMP_SUSPEND` are basal-suspend records; `FAKE_EXTENDED` documented in-memory only (`:45`).

### EB — extended bolus

Type: `EB` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/EB.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `EB.kt:6` |
| `version` | `Int` | no | row version, default 0 | `EB.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1 | `EB.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `EB.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `EB.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `EB.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `EB.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms | `EB.kt:13` |
| `duration` | `Long` | no | duration in ms (`:14`); `require(duration > 0)` (`:21`) | `EB.kt:15` |
| `amount` | `Double` | no | insulin amount, U (`NSExtendedBolus.enteredinsulin` → `amount` `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/ExtendedBolusExtension.kt:18`) | `EB.kt:16` |
| `isEmulatingTempBasal` | `Boolean` | no | true when EB is represented as Nightscout temp basal (`:17`; `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/ExtendedBolusExtension.kt:24-28`) | `EB.kt:17` |
| `rate` | `Double` | no | computed `amount * 3_600_000 / duration`, U/h (`:38-39`) | `EB.kt:38` |
| `end` | `Long` | no | computed `timestamp + duration` (`:41-42`) | `EB.kt:41` |

No type enum on `EB`; invalid = `isValid == false`; no priming/SMB value.

### TT — temporary target

Type: `TT` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TT.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `TT.kt:6` |
| `version` | `Int` | no | row version, default 0 | `TT.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1 | `TT.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `TT.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `TT.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `TT.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `TT.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms | `TT.kt:13` |
| `reason` | `TT.Reason` | no | `CUSTOM("Custom")` (`:37`), `HYPOGLYCEMIA("Hypo")` (`:38`), `ACTIVITY("Activity")` (`:39`), `EATING_SOON("Eating Soon")` (`:40`), `AUTOMATION("Automation")` (`:41`), `WEAR("Wear")` (`:42`); fallback `CUSTOM` (`:47-48`) | `TT.kt:14` |
| `highTarget` | `Double` | no | high target, mg/dL (comment `:15`) | `TT.kt:15` |
| `lowTarget` | `Double` | no | low target, mg/dL (comment `:16`) | `TT.kt:16` |
| `duration` | `Long` | no | duration in ms (`:17`) | `TT.kt:18` |
| `end` | `Long` | no | computed; `Long.MAX_VALUE` when no end (`:52-54`) | `TT.kt:53` |
| `hasEnd` | `Boolean` | no | computed `end != Long.MAX_VALUE` (`:56-58`) | `TT.kt:57` |

Invalid = `isValid == false`; no priming/SMB value.

### PS — profile switch (requested)

Type: `PS` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/PS.kt:7` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `PS.kt:8` |
| `version` | `Int` | no | row version, default 0 | `PS.kt:9` |
| `dateCreated` | `Long` | no | creation time, default -1 | `PS.kt:10` |
| `isValid` | `Boolean` | no | validity flag, default true | `PS.kt:11` |
| `referenceId` | `Long?` | yes | version-chain reference | `PS.kt:12` |
| `ids` | `IDs` | no | Nightscout/pump ids | `PS.kt:13` |
| `timestamp` | `Long` | no | event time, ms epoch | `PS.kt:14` |
| `utcOffset` | `Long` | no | UTC offset in ms | `PS.kt:15` |
| `basalBlocks` | `List<Block>` | no | basal schedule, U/h blocks (`ProfileSealed.kt:371-372`) | `PS.kt:16` |
| `isfBlocks` | `List<Block>` | no | ISF schedule in `glucoseUnit` (converted to mg/dL by `ProfileSealed` `:359`) | `PS.kt:17` |
| `icBlocks` | `List<Block>` | no | I:C schedule, g/U (`ProfileSealed.kt:357,365-366`) | `PS.kt:18` |
| `targetBlocks` | `List<TargetBlock>` | no | low/high targets in `glucoseUnit` | `PS.kt:19` |
| `glucoseUnit` | `GlucoseUnit` | no | unit of `isfBlocks`/`targetBlocks`/`glucoseUnit` | `PS.kt:20` |
| `profileName` | `String` | no | profile name | `PS.kt:21` |
| `timeshift` | `Long` | no | timeshift in ms (`:22`); converted to hours in `ProfileSealed.PS` (`T.msecs(value.timeshift).hours().toInt()` `ProfileSealed.kt:77`) | `PS.kt:22` |
| `percentage` | `Int` | no | percent, 1–XXX [%] (`:23`) | `PS.kt:23` |
| `duration` | `Long` | no | duration in ms (`:24`); `end = timestamp + duration` (`:69-70`) | `PS.kt:25` |
| `iCfg` | `ICfg` | no | applied insulin configuration | `PS.kt:27` |

Invalid = `isValid == false`; no priming/SMB value.

### EPS — effective profile switch

Type: `EPS` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/EPS.kt:7` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `EPS.kt:8` |
| `version` | `Int` | no | row version, default 0 | `EPS.kt:9` |
| `dateCreated` | `Long` | no | creation time, default -1 | `EPS.kt:10` |
| `isValid` | `Boolean` | no | validity flag, default true | `EPS.kt:11` |
| `referenceId` | `Long?` | yes | version-chain reference | `EPS.kt:12` |
| `ids` | `IDs` | no | Nightscout/pump ids | `EPS.kt:13` |
| `timestamp` | `Long` | no | event time, ms epoch | `EPS.kt:14` |
| `utcOffset` | `Long` | no | UTC offset in ms | `EPS.kt:15` |
| `basalBlocks` | `List<Block>` | no | effective basal schedule, U/h | `EPS.kt:16` |
| `isfBlocks` | `List<Block>` | no | effective ISF schedule in `glucoseUnit` | `EPS.kt:17` |
| `icBlocks` | `List<Block>` | no | effective I:C schedule, g/U | `EPS.kt:18` |
| `targetBlocks` | `List<TargetBlock>` | no | effective target schedule | `EPS.kt:19` |
| `glucoseUnit` | `GlucoseUnit` | no | unit of ISF/target blocks | `EPS.kt:20` |
| `originalProfileName` | `String` | no | previous PS profile name | `EPS.kt:22` |
| `originalCustomizedName` | `String` | no | previous PS customized name | `EPS.kt:23` |
| `originalTimeshift` | `Long` | no | previous PS timeshift, ms | `EPS.kt:24` |
| `originalPercentage` | `Int` | no | previous PS percentage, % | `EPS.kt:25` |
| `originalPsId` | `Long?` | yes | id of triggering ProfileSwitch, default null (`:28`) | `EPS.kt:29` |
| `iCfg` | `ICfg` | no | applied insulin configuration | `EPS.kt:31` |

Since 4.0.2 an EPS has no `originalDuration` and no `originalEnd`: it runs until the next EPS, and how long a
switch lasts belongs to the `PS` alone. The database columns remain, written as `0` and as the timestamp.

Invalid = `isValid == false`; no priming/SMB value.

### TE — therapy event

Type: `TE` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TE.kt:5` (implements `HasIDs`, `TimeStamped`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `TE.kt:6` |
| `version` | `Int` | no | row version, default 0 | `TE.kt:7` |
| `dateCreated` | `Long` | no | creation time, default -1 | `TE.kt:8` |
| `isValid` | `Boolean` | no | validity flag, default true | `TE.kt:9` |
| `referenceId` | `Long?` | yes | version-chain reference | `TE.kt:10` |
| `ids` | `IDs` | no | Nightscout/pump ids | `TE.kt:11` |
| `timestamp` | `Long` | no | event time, ms epoch | `TE.kt:12` |
| `utcOffset` | `Long` | no | UTC offset in ms | `TE.kt:13` |
| `duration` | `Long` | no | duration in ms (`:14`), default 0 | `TE.kt:15` |
| `type` | `TE.Type` | no | enum `CANNULA_CHANGE("Site Change")` … `NONE("<none>")` (`:61-114`); `fromString` falls back `NONE` (`:118`) | `TE.kt:16` |
| `note` | `String?` | yes | free note | `TE.kt:17` |
| `enteredBy` | `String?` | yes | who entered | `TE.kt:18` |
| `glucose` | `Double?` | yes | glucose value; unit given by `glucoseUnit` | `TE.kt:19` |
| `glucoseType` | `TE.MeterType?` | yes | `FINGER("Finger")`, `SENSOR("Sensor")`, `MANUAL("Manual")` (`:48-51`) | `TE.kt:20` |
| `glucoseUnit` | `GlucoseUnit` | no | unit of `glucose` | `TE.kt:21` |
| `location` | `TE.Location?` | yes | site-rotation location enum (`:123-151`) | `TE.kt:22` |
| `arrow` | `TE.Arrow?` | yes | arrow enum (`:160-170`) | `TE.kt:23` |
| `hasEnd` | `Boolean` | no | computed, false when duration has no end (`:44-46`) | `TE.kt:45` |

Invalid = `isValid == false`; no priming/SMB value. `TE.Type.MEAL_BOLUS`, `CORRECTION_BOLUS`, `COMBO_BOLUS`, `TEMPORARY_BASAL`, `TEMPORARY_TARGET`, `PROFILE_SWITCH` etc. exist as constants marked “Used but not as a Therapy Event” (`TE.kt:78-90`).

### DS — device status

Type: `DS` — `core/data/src/commonMain/kotlin/app/aaps/core/data/model/DS.kt:5` (implements `TimeStamped` only; no `HasIDs`/`isValid`).

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `id` | `Long` | no | DB row id, default 0 | `DS.kt:6` |
| `ids` | `IDs` | no | Nightscout/pump ids | `DS.kt:7` |
| `timestamp` | `Long` | no | event time, ms epoch | `DS.kt:8` |
| `utcOffset` | `Long` | no | UTC offset in ms | `DS.kt:9` |
| `device` | `String?` | yes | device id string | `DS.kt:10` |
| `pump` | `String?` | yes | pump JSON string | `DS.kt:11` |
| `enacted` | `String?` | yes | enacted JSON string | `DS.kt:12` |
| `suggested` | `String?` | yes | suggested JSON string | `DS.kt:13` |
| `iob` | `String?` | yes | IOB JSON string | `DS.kt:14` |
| `uploaderBattery` | `Int` | no | uploader battery integer | `DS.kt:15` |
| `isCharging` | `Boolean?` | yes | charging flag | `DS.kt:16` |
| `configuration` | `String?` | yes | configuration string | `DS.kt:17` |

### APS result

Not in `core/data`; domain interface and DB entity separately.

Definition: `APSResult` — `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/APSResult.kt:7`.

| Field | Type | Nullable | Unit / meaning | Line |
|---|---|---|---|---|
| `date` | `Long` | no | result timestamp | `APSResult.kt:11` |
| `reason` | `String` | no | loop reason text | `APSResult.kt:12` |
| `rate` | `Double` | no | temp basal rate request | `APSResult.kt:13` |
| `percent` | `Int` | no | temp basal percent request | `APSResult.kt:14` |
| `duration` | `Int` | no | temp basal duration request | `APSResult.kt:15` |
| `smb` | `Double` | no | “super micro bolus in units” (`DetermineBasalResult.kt:73`) | `APSResult.kt:16` |
| `usePercent` | `Boolean` | no | percent vs absolute temp flag | `APSResult.kt:17` |
| `carbsReq` | `Int` | no | carbs required | `APSResult.kt:18` |
| `carbsReqWithin` | `Int` | no | carbs-required-within value | `APSResult.kt:19` |
| `deliverAt` | `Long` | no | delivery time | `APSResult.kt:20` |
| `targetBG` | `Double` | no | target BG | `APSResult.kt:21` |
| `hasPredictions` | `Boolean` | no | predictions-present flag | `APSResult.kt:22` |
| `variableSens` | `Double?` | yes | variable sensitivity | `APSResult.kt:23` |
| `isfMgdlForCarbs` | `Double?` | yes | ISF for carbs; name states mg/dL | `APSResult.kt:24` |
| `scriptDebug` | `List<String>?` | yes | debug lines | `APSResult.kt:25` |
| `stoppedEarly` | `Boolean` | no | default false (`:37`); not stored (`:33-35`) | `APSResult.kt:37` |
| `predictionsAsGv` | `MutableList<GV>` | no | predictions as GV | `APSResult.kt:39` |
| `latestPredictionsTime` | `Long` | no | latest prediction time | `APSResult.kt:40` |
| `isTempBasalRequested` | `Boolean` | no | temp basal requested flag | `APSResult.kt:42` |
| `isCarbsRequired` | `Boolean` | no | computed `carbsReq > 0` | `APSResult.kt:43` |
| `isBolusRequested` | `Boolean` | no | computed `smb > 0.0` | `APSResult.kt:44` |
| `carbsRequiredText` | `String` | no | display text | `APSResult.kt:46` |
| `inputConstraints` | `Constraint<Double>?` | yes | constraint object | `APSResult.kt:48` |
| `rateConstraint` | `Constraint<Double>?` | yes | constraint object | `APSResult.kt:49` |
| `percentConstraint` | `Constraint<Int>?` | yes | constraint object | `APSResult.kt:50` |
| `smbConstraint` | `Constraint<Double>?` | yes | constraint object | `APSResult.kt:51` |
| `algorithm` | `Algorithm` | no | `UNKNOWN`, `AMA`, `SMB`, `AUTO_ISF` (`:71-76`) | `APSResult.kt:54` |
| `autosensResult` | `AutosensResult?` | yes | input | `APSResult.kt:55` |
| `iobData` | `Array<IobTotal>?` | yes | input | `APSResult.kt:56` |
| `glucoseStatus` | `GlucoseStatus?` | yes | input | `APSResult.kt:57` |
| `currentTemp` | `CurrentTemp?` | yes | input | `APSResult.kt:58` |
| `oapsProfile` | `OapsProfile?` | yes | input | `APSResult.kt:59` |
| `oapsProfileAutoIsf` | `OapsProfileAutoIsf?` | yes | input | `APSResult.kt:60` |
| `mealData` | `MealData?` | yes | input | `APSResult.kt:61` |
| `iob` | `IobTotal?` | yes | computed `iobData?.get(0)` | `APSResult.kt:63` |

Concrete implementation: `DetermineBasalResult` — `implementation/src/commonMain/kotlin/app/aaps/implementation/aps/DetermineBasalResult.kt:49` (fields `:64-99`, includes `eventualBG`, `snoozeBG`, `result: RT` `:81-82,99`).

Stored payload `resultJson` is JSON of `RT`: `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/aps/RT.kt:19`, fields `:20-48`:

| Field | Type | Nullable | Note / line |
|---|---|---|---|
| `algorithm` | `APSResult.Algorithm` | no | default `UNKNOWN` `:20` |
| `runningDynamicIsf` | `Boolean` | no | `:21` |
| `timestamp` | `Long?` | yes | serialized as ISO string `:22-23,66-110` |
| `temp` | `String` | no | default `"absolute"` `:24` |
| `bg` | `Double?` | yes | `:25` |
| `tick` | `String?` | yes | `:26` |
| `eventualBG` | `Double?` | yes | `:27` |
| `targetBG` | `Double?` | yes | `:28` |
| `snoozeBG` | `Double?` | yes | AMA only `:29` |
| `insulinReq` | `Double?` | yes | `:30` |
| `carbsReq` | `Int?` | yes | `:31` |
| `carbsReqWithin` | `Int?` | yes | `:32` |
| `units` | `Double?` | yes | micro bolus `:33` |
| `deliverAt` | `Long?` | yes | serialized as ISO string `:34-35` |
| `sensitivityRatio` | `Double?` | yes | autosens ratio `:36` |
| `reason` | `StringBuilder` | no | serialized as string `:37-38,53-64` |
| `duration` | `Int?` | yes | `:39` |
| `rate` | `Double?` | yes | `:40` |
| `predBGs` | `Predictions?` | yes | `:41` |
| `COB` | `Double?` | yes | `:42` |
| `IOB` | `Double?` | yes | `:43` |
| `variable_sens` | `Double?` | yes | `:44` |
| `isfMgdlForCarbs` | `Double?` | yes | `:45` |
| `consoleLog` | `MutableList<String>?` | yes | `:47` |
| `consoleError` | `MutableList<String>?` | yes | `:48` |

DB entity: `APSResult` — `database/impl/src/commonMain/kotlin/app/aaps/database/entities/APSResult.kt:21` (table `apsResults` `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TableNames.kt:3`, `@Entity` `APSResult.kt:12`): `id: Long` `:23`; `version: Int` `:24`; `dateCreated: Long` `:25`; `isValid: Boolean` `:26`; `referenceId: Long?` `:27`; `interfaceIDs_backing: InterfaceIDs?` `:29`; `timestamp: Long` `:30`; `utcOffset: Long` `:31`; `algorithm: Algorithm` `:32`; `glucoseStatusJson: String?` `:33`; `currentTempJson: String?` `:34`; `iobDataJson: String?` `:35`; `profileJson: String?` `:36`; `autosensDataJson: String?` `:37`; `mealDataJson: String?` `:38`; `resultJson: String` non-null `:39`. Enum `Algorithm` `UNKNOWN/AMA/SMB/AUTO_ISF` `:42-47`. Conversion/JSON decode `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/APSResultExtension.kt:26-116`; `variableSens` extracted from `resultJson` path `$.variable_sens` (`database/impl/src/commonMain/kotlin/app/aaps/database/daos/APSResultDao.kt:40`).

## 2. PersistenceLayer queries

Interface: `PersistenceLayer` — `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/PersistenceLayer.kt:65`. Implementation: `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/PersistenceLayerImpl.kt:1` (Room-backed via `AppRepository`).

Verbatim signatures for time/range/active queries (all `suspend`):

### GV
```kotlin
// PersistenceLayer.kt:496
suspend fun getLastGlucoseValue(): GV?
// :518
suspend fun getBgReadingsDataFromTimeToTime(start: Long, end: Long, ascending: Boolean): List<GV>
// :519
suspend fun getBgReadingsDataFromTime(timestamp: Long, ascending: Boolean): List<GV>
// :520
suspend fun getBgReadingByNSId(nsId: String): GV?
// :526
suspend fun getBgReadingById(id: Long): GV?
// :1813
suspend fun getGlucoseValueByPumpIdAndSource(source: SourceSensor, pumpId: Long): GV?
// :1819
suspend fun getGlucoseValuesByPumpIdRange(source: SourceSensor, startPumpId: Long, endPumpId: Long): List<GV>
```

### BS
```kotlin
// :128, :135, :143, :149, :155, :161, :168
suspend fun getNewestBolus(): BS?
suspend fun getOldestBolus(): BS?
suspend fun getNewestBolusOfType(type: BS.Type): BS?
suspend fun getLastBolusId(): Long?
suspend fun getBolusByNSId(nsId: String): BS?
suspend fun getBolusById(id: Long): BS?
suspend fun getBoluses(): List<BS>
// :177
suspend fun getBolusesFromTime(startTime: Long, ascending: Boolean): List<BS>
// :187
suspend fun getBolusesFromTimeToTime(startTime: Long, endTime: Long, ascending: Boolean): List<BS>
// :196
suspend fun getBolusesFromTimeIncludingInvalid(startTime: Long, ascending: Boolean): List<BS>
```

### CA
```kotlin
// :277, :283, :289, :295, :301
suspend fun getNewestCarbs(): CA?
suspend fun getOldestCarbs(): CA?
suspend fun getLastCarbsId(): Long?
suspend fun getCarbsByNSId(nsId: String): CA?
suspend fun getCarbsById(id: Long): CA?
// :310
suspend fun getCarbsFromTime(startTime: Long, ascending: Boolean): List<CA>
// :319
suspend fun getCarbsFromTimeIncludingInvalid(startTime: Long, ascending: Boolean): List<CA>
// :328
suspend fun getCarbsFromTimeExpanded(startTime: Long, ascending: Boolean): List<CA>
// :337
suspend fun getCarbsFromTimeNotExpanded(startTime: Long, ascending: Boolean): List<CA>
// :347
suspend fun getCarbsFromTimeToTimeExpanded(startTime: Long, endTime: Long, ascending: Boolean): List<CA>
```

### PS
```kotlin
// :694
suspend fun getProfileSwitchActiveAt(timestamp: Long): PS?
// :700, :706
suspend fun getProfileSwitchByNSId(nsId: String): PS?
suspend fun getProfileSwitchById(id: Long): PS?
// :714
suspend fun getPermanentProfileSwitchActiveAt(timestamp: Long): PS?
// :721
suspend fun getProfileSwitches(): List<PS>
// :730
suspend fun getProfileSwitchesFromTime(startTime: Long, ascending: Boolean): List<PS>
// :739
suspend fun getProfileSwitchesIncludingInvalidFromTime(startTime: Long, ascending: Boolean): List<PS>
```

### EPS
```kotlin
// :586
suspend fun getEffectiveProfileSwitches(): List<EPS>
// :592
suspend fun getOldestEffectiveProfileSwitch(): EPS?
// :600
suspend fun getEffectiveProfileSwitchActiveAt(timestamp: Long): EPS?
// :606
suspend fun getEffectiveProfileSwitchByNSId(nsId: String): EPS?
// :615
suspend fun getEffectiveProfileSwitchesFromTime(startTime: Long, ascending: Boolean): List<EPS>
// :624
suspend fun getEffectiveProfileSwitchesIncludingInvalidFromTime(startTime: Long, ascending: Boolean): List<EPS>
// :634
suspend fun getEffectiveProfileSwitchesFromTimeToTime(startTime: Long, endTime: Long, ascending: Boolean): List<EPS>
```

### TB
```kotlin
// :986
suspend fun getTemporaryBasalActiveAt(timestamp: Long): TB?
// :997
suspend fun getTemporaryBasalsActiveAt(timestamp: Long): List<TB>
// :1004, :1010, :1016, :1022
suspend fun getOldestTemporaryBasalRecord(): TB?
suspend fun getLastTemporaryBasalId(): Long?
suspend fun getTemporaryBasalByNSId(nsId: String): TB?
suspend fun getTemporaryBasalById(id: Long): TB?
// :1032
suspend fun getTemporaryBasalsStartingFromTimeToTime(startTime: Long, endTime: Long, ascending: Boolean): List<TB>
// :1041
suspend fun getTemporaryBasalsStartingFromTime(startTime: Long, ascending: Boolean): List<TB>
// :1050
suspend fun getTemporaryBasalsStartingFromTimeIncludingInvalid(startTime: Long, ascending: Boolean): List<TB>
```

### EB
```kotlin
// :1160
suspend fun getExtendedBolusActiveAt(timestamp: Long): EB?
// :1171
suspend fun getExtendedBolusesActiveAt(timestamp: Long): List<EB>
// :1178, :1184, :1190, :1196
suspend fun getOldestExtendedBolusRecord(): EB?
suspend fun getLastExtendedBolusId(): Long?
suspend fun getExtendedBolusByNSId(nsId: String): EB?
suspend fun getExtendedBolusById(id: Long): EB?
// :1206
suspend fun getExtendedBolusesStartingFromTimeToTime(startTime: Long, endTime: Long, ascending: Boolean): List<EB>
// :1215
suspend fun getExtendedBolusesStartingFromTime(startTime: Long, ascending: Boolean): List<EB>
// :1224
suspend fun getExtendedBolusStartingFromTimeIncludingInvalid(startTime: Long, ascending: Boolean): List<EB>
```

### TT
```kotlin
// :1289
suspend fun getTemporaryTargetActiveAt(timestamp: Long): TT?
// :1300
suspend fun getTemporaryTargetsActiveAt(timestamp: Long): List<TT>
// :1306, :1312, :1318
suspend fun getLastTemporaryTargetId(): Long?
suspend fun getTemporaryTargetByNSId(nsId: String): TT?
suspend fun getTemporaryTargetById(id: Long): TT?
// :1327
suspend fun getTemporaryTargetDataFromTime(timestamp: Long, ascending: Boolean): List<TT>
// :1336
suspend fun getTemporaryTargetDataIncludingInvalidFromTime(timestamp: Long, ascending: Boolean): List<TT>
```

### TE
```kotlin
// :1382, :1388, :1394, :1396
suspend fun getLastTherapyEventId(): Long?
suspend fun getTherapyEventByNSId(nsId: String): TE?
suspend fun getTherapyEventById(id: Long): TE?
suspend fun getLastTherapyRecordUpToNow(type: TE.Type): TE?
// :1397
suspend fun getTherapyEventDataFromToTime(from: Long, to: Long): List<TE>
// :1406
suspend fun getTherapyEventDataIncludingInvalidFromTime(timestamp: Long, ascending: Boolean): List<TE>
// :1415
suspend fun getTherapyEventDataFromTime(timestamp: Long, ascending: Boolean): List<TE>
// :1416
suspend fun getTherapyEventDataFromTime(timestamp: Long, type: TE.Type, ascending: Boolean): List<TE>
```

### APS result
```kotlin
// :1750
suspend fun getApsResultCloseTo(timestamp: Long): APSResult?
// :1759
suspend fun getApsResults(start: Long, end: Long): List<APSResult>
// :1771
suspend fun getVariableSensitivities(start: Long, end: Long): List<VariableSensitivity>
// :1790
suspend fun getLoopSensitivities(start: Long, end: Long): List<LoopSensitivity>
// :1813
suspend fun getGlucoseValueByPumpIdAndSource(source: SourceSensor, pumpId: Long): GV?
```
`VariableSensitivity`: `timestamp: Long`, `valueMgdl: Double` (`PersistenceLayer.kt:1773-1776`). `LoopSensitivity`: `timestamp: Long`, `variableSensMgdl: Double?` (`PersistenceLayer.kt:1796-1799`).

### Device status

No time-range query in `PersistenceLayer`; only:
```kotlin
// :1508, :1515, :1517, :1525
suspend fun getNextSyncElementDeviceStatus(id: Long): DS?
suspend fun getLastDeviceStatusId(): Long?
suspend fun insertDeviceStatus(deviceStatus: DS)
suspend fun updateDeviceStatusesNsIds(deviceStatuses: List<DS>): TransactionResult<DS>
```
Searched `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/db/PersistenceLayer.kt`, `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/PersistenceLayerImpl.kt`, `database/impl/src/commonMain/kotlin/app/aaps/database/daos/DeviceStatusDao.kt`: no `getDeviceStatusesFromTime`/range query found. `DeviceStatusDao` has `findById`, `findByNSId`, `getLastId`, `getNextModifiedOrNewAfter` (`DeviceStatusDao.kt:19-36`), but `PersistenceLayer` exposes none of those except sync-element/last-id.

Also `getBolusCalculatorResultsFromTime` / `IncludingInvalidFromTime` exist for `BCR` (`PersistenceLayer.kt:433,442`), not listed above as BCR is outside the requested types.

## 3. Profile types

| Type | Path:line | Contents / role |
|---|---|---|
| `Profile` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/Profile.kt:14` | interface: `iCfg: ICfg?` `:47`; `percentage: Int` `:49`; `timeshift: Int` (hours, comment `:51-54`) `:54`; `getBasal(timestamp: Long): Double` `:69`; `getIc(timestamp: Long): Double` `:79`; `getIsfMgdl(caller: String): Double` `:84`; `getTargetMgdl()` `:94`; `getTargetLowMgdl()` / `getTargetLowMgdl(timestamp: Long)` `:95-96`; `getTargetHighMgdl()` / `getTargetHighMgdl(timestamp: Long)` `:97-98`; `getBasalTimeFromMidnight(timeAsSeconds: Int)` `:115`; `getIcTimeFromMidnight(timeAsSeconds: Int)` `:120`; `getIsfMgdlTimeFromMidnight(timeAsSeconds: Int)` `:125`; `getTargetLowMgdlTimeFromMidnight(timeAsSeconds: Int)` `:130`; `getTargetHighMgdlTimeFromMidnight(timeAsSeconds: Int)` `:135`; `toPureNsJson(dateUtil): JsonObject` `:143` |
| `EffectiveProfile` | `core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/EffectiveProfile.kt:9` | `Profile` with non-null `iCfg: ICfg` (`:12`); `toPump(): PumpProfile` `:23`; `isAppliedAs(running: Profile)` `:32`; `insulinConcentration(): Double = iCfg.concentration` `:40` |
| `ProfileSealed` | `core/objects/src/commonMain/kotlin/app/aaps/core/objects/profile/ProfileSealed.kt:44` | sealed implementation of `Profile`; properties `id`, `isValid`, `ids: IDs?`, `timestamp`, `basalBlocks`, `isfBlocks`, `icBlocks`, `targetBlocks`, `profileName`, `duration: Long?` ms, `ts: Int` hours, `pct: Int`, `utcOffset`, `aps: APS?` (`:45-58`); subclasses `PS` `:66` (implements `EffectiveProfile`, `iCfg` non-null `:81-83`), `EPS` `:95` (implements `EffectiveProfile`, `iCfg` non-null `:110-112`), `Pure` `:120` (`iCfg: ICfg?`, not `EffectiveProfile`), `PP` `:147` (`PumpProfile`, `iCfg = null`) |
| `ProfileSealed.Pure` | `ProfileSealed.kt:120` | built from `PureProfile` (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/PureProfile.kt:15`), `iCfg: ICfg? = null` `:137` |
| `ProfileSealed.PP` | `ProfileSealed.kt:147` | concentrated profile from `PureProfile`; `PumpProfile`; `iCfg = null` `:164` |

Which type/function returns values at a timestamp:

- `ProfileSealed` is the concrete type implementing all timestamp accessors; `EffectiveProfile` instances are `ProfileSealed.PS` and `ProfileSealed.EPS` (`ProfileSealed.kt:66,95`).
- Effective (pump-confirmed) profile for a time: `ProfileFunction.getProfile(time: Long): EffectiveProfile?` (`core/interfaces/src/commonMain/kotlin/app/aaps/core/interfaces/profile/ProfileFunction.kt:46`) and `getProfile(): EffectiveProfile?` (`:41`). Underlying persisted record: `PersistenceLayer.getEffectiveProfileSwitchActiveAt(timestamp: Long): EPS?` (`PersistenceLayer.kt:600`); convert with `ProfileSealed.EPS(value, activePlugin)` (`ProfileSealed.kt:95-110`).
- Basal at timestamp: `Profile.getBasal(timestamp: Long): Double` (`Profile.kt:69`), implemented `ProfileSealed.kt:332`; returns U/h (`getBasalList` labels units per hour `ProfileSealed.kt:371-372`; `toPump` comment states basal U/h `:144`). Alternate `getBasalTimeFromMidnight(timeAsSeconds)` `ProfileSealed.kt:356`.
- ISF at timestamp: no `getIsfMgdl(timestamp)` exists; timestamp form is `getIsfMgdlTimeFromMidnight(timeAsSeconds: Int): Double` (`Profile.kt:125`, implemented `ProfileSealed.kt:359`), returned in mg/dL. “Now” forms: `getIsfMgdl(caller)` (`ProfileSealed.kt:346-349`, may consult dynamic ISF through APS) and `getProfileIsfMgdl()` (`ProfileSealed.kt:343-344`).
- I:C at timestamp: `Profile.getIc(timestamp: Long): Double` (`Profile.kt:79`, implemented `ProfileSealed.kt:338-341`), grams per unit (`getIcList` `ProfileSealed.kt:365-366`); may consult dynamic IC through APS if `aps?.supportsDynamicIc()` (`:339-340`). Time-of-day form `getIcTimeFromMidnight(timeAsSeconds)` `ProfileSealed.kt:357`.
- Targets at timestamp: `getTargetLowMgdl(timestamp: Long)` and `getTargetHighMgdl(timestamp: Long)` (`Profile.kt:96,98`, implemented `ProfileSealed.kt:353,355`), both mg/dL; average `getTargetMgdl()` is “now” only (`ProfileSealed.kt:351`); `getRoundedTargetMgdl()` default now only (`Profile.kt:110`). Time-of-day forms `getTargetLowMgdlTimeFromMidnight` / `getTargetHighMgdlTimeFromMidnight` (`Profile.kt:130,135`, implemented `ProfileSealed.kt:360,363`).
- `ProfileSealed` unit conversion: profile block values are in `units`; `toMgdl` multiplies by `Constants.MMOLL_TO_MGDL` unless `GlucoseUnit.MGDL` (`ProfileSealed.kt:525-526`); `units` property from wrapped PS/EPS/Pure/PP `:301-307`. `percentage` and `timeshift` are applied in each accessor (`:331-363`).

## 4. Serialization / Nightscout / export

### Nightscout wire models (`core/nssdk`)

| Purpose | Type / conversion | Path:line |
|---|---|---|
| JSON config | `nsSdkJson`: `ignoreUnknownKeys=true`, `explicitNulls=false`, `isLenient=true`, `encodeDefaults=true`, `coerceInputValues=true` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/NsSdkJson.kt:55-61` |
| Treatment wire model | `RemoteTreatment` (all fields nullable defaults `:24-107`); `@SerialName` names listed below | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/remotemodel/RemoteTreatment.kt:23` |
| Treatments decode/encode | `String.toNSTreatment()` `TreatmentMapper.kt:30-31`; `RemoteTreatment.toTreatment()` `:33-395`; `NSTreatment.toRemoteTreatment()` `:397-645` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/mapper/TreatmentMapper.kt` |
| Glucose entry wire model | `RemoteEntry`: `type`, `sgv`, `date`, `dateString`, `device`, `direction`, `identifier`, `srvModified`, `srvCreated`, `app`, `utcOffset`, `subject`, `modifiedBy`, `isValid`, `isReadOnly`, `noise`, `filtered`, `unfiltered`, `units`, `mbg`, `sensorMgdlAtPairing`, `isCalibration` (`:22-46`) | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/remotemodel/RemoteEntry.kt:16` |
| Glucose entry decode/encode | `RemoteEntry.toSgv()` `SvgMapper.kt:15-37`; `NSSgvV3.toRemoteEntry()` `:42-60`; calibration `RemoteEntry.toCalibrationMbg()` `MbgMapper.kt:17-40`; `NSMbgV3.toRemoteEntry()` `:42-63` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/mapper/SvgMapper.kt`, `MbgMapper.kt` |
| Device status wire | `RemoteDeviceStatus` `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/remotemodel/RemoteDeviceStatus.kt:14`; `RemoteDeviceStatus.toNSDeviceStatus()` / `NSDeviceStatus.toRemoteDeviceStatus()` `DeviceStatusMapper.kt:13-43` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/mapper/DeviceStatusMapper.kt` |
| Nested insulin config | `RemoteICfg`: wire `insulinLabel`, `insulinEndTime`, `insulinPeakTime`, `concentration` (`:17-20`) | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/remotemodel/RemoteICfg.kt:16` |
| Local treatment models | `NSTreatment` sealed (`core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/treatment/NSTreatment.kt:11`), `NSBolus.kt:9`, `NSCarbs.kt:9`, `NSTemporaryBasal.kt:9`, `NSTemporaryTarget.kt:7`, `NSTherapyEvent.kt:9`, `NSEffectiveProfileSwitch.kt`, `NSProfileSwitch.kt`, `NSExtendedBolus.kt`, `NSOfflineEvent.kt`, `NSBolusWizard.kt:9`, `EventType.kt:8` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/treatment/` |
| Local entry models | `NSSgvV3` `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/entry/NSSgvV3.kt:6`; `NSMbgV3.kt:12`; `NsUnits` `NsUnits.kt:3` (`MG_DL("mg/dl")`, `MMOL_L("mmol")`) | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/entry/` |

### Domain <-> Nightscout sync converters (`plugins/sync`)

| Record | From wire to model | From model to wire |
|---|---|---|
| GV | `NSSgvV3.toGV()` `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/GlucoseValueExtension.kt:12-25` | `GV.toNSSvgV3()` `:27-40`; `GV.toJsonObject(isAdd, dateUtil)` (autotune/entries JSON) `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/GlucoseValueExtension.kt:28-38` |
| BS | `NSBolus.toBolus(insulinFallback)` `BolusExtension.kt:13-29` | `BS.toNSBolus()` `:34-50` |
| CA | `NSCarbs.toCarbs()` `CarbsExtension.kt:12-21` | `CA.toNSCarbs()` `:23-37` |
| TB | `NSTemporaryBasal.toTemporaryBasal()` `TemporaryBasalExtension.kt:12-22` | `TB.toNSTemporaryBasal(profile)` `:27-44` |
| EB | `NSExtendedBolus.toExtendedBolus()` `ExtendedBolusExtension.kt:13-22` | `EB.toNSExtendedBolus(profile, convertToTemporaryBasal)` `:24-44` |
| TT | `NSTemporaryTarget.toTemporaryTarget()` `TemporaryTargetExtension.kt:11-21` | `TT.toNSTemporaryTarget()` `:26-42` |
| TE | `NSTherapyEvent.toTherapyEvent()` `TherapyEventExtension.kt:12-27` | `TE.toNSTherapyEvent()` `:42-61` |
| PS | `NSProfileSwitch.toProfileSwitch(...)` `ProfileSwitchExtension.kt:25-55` | `PS.toNSProfileSwitch(dateUtil, decimalFormatter)` `:70-95` |
| EPS | `NSEffectiveProfileSwitch.toEffectiveProfileSwitch(...)` `EffectiveProfileSwitchExtension.kt:19-46` | `EPS.toNSEffectiveProfileSwitch(dateUtil)` `:48-69` |
| DS | `DeviceStatus.fromDb()` / `toDb()` `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/DeviceStatusExtension.kt:6-36`; `DS.toNSDeviceStatus()` `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/DeviceStatusExtension.kt:7-23` | wire upload via `NSDeviceStatus` / `DeviceStatusMapper` |
| BCR | `NSBolusWizard.toBolusCalculatorResult()` `BolusCalculatorResultExtension.kt:31-44` | `BCR.toNSBolusWizard()` `:46-61` |
| `NSTreatment` mapping | `RemoteTreatment.toTreatment()` `TreatmentMapper.kt:33` | `NSTreatment.toRemoteTreatment()` `:397` |

All paths in the table are under `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/` except the GV `toJsonObject` path cited explicitly.

### Wire field names

Glucose:
- Nightscout `entries` sgv document (`RemoteEntry`, `RemoteEntry.kt:22-43`): `"type"` (`"sgv"`), `"sgv"`, `"date"`, `"dateString"`, `"device"`, `"direction"`, `"identifier"`, `"srvModified"`, `"srvCreated"`, `"app"`, `"utcOffset"`, `"subject"`, `"modifiedBy"`, `"isValid"`, `"isReadOnly"`, `"noise"`, `"filtered"`, `"unfiltered"`, `"units"`. `NSSgvV3.toRemoteEntry` writes `type="sgv"`, `sgv`, `date`, `device`, `identifier`, `srvModified`, `srvCreated`, `utcOffset`, `subject`, `direction`, `isReadOnly`, `isValid`, `noise`, `filtered`, `unfiltered`, `units` (`SvgMapper.kt:42-60`); `GV.toNSSvgV3` writes `units = MG_DL`, `sgv = value`, `filtered = raw` (`plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/GlucoseValueExtension.kt:27-40`).
- AAPS calibration mbg (`RemoteEntry.kt:43-46`): `"type"="mbg"`, `"mbg"`, `"sensorMgdlAtPairing"`, `"isCalibration"`.
- `GV.toJsonObject` (entries export JSON, `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/GlucoseValueExtension.kt:28-38`): `"device"`, `"date"`, `"dateString"`, `"isValid"`, `"sgv"`, `"direction"`, `"type"="sgv"`, optional `"_id"`.

Bolus (`RemoteTreatment` keys, `RemoteTreatment.kt:26-107`):
- `"eventType"`: `"Meal Bolus"` normally, `"Correction Bolus"` when `BS.Type.SMB` (`BolusExtension.kt:36`).
- `"insulin"`: bolus amount (double).
- `"type"`: `NORMAL`, `SMB`, `PRIMING` (`BolusExtension.kt:41`, `:52-53`); local `NSBolus` model has `@SerialName("bolusType") val type` (`NSBolus.kt:28`), while `RemoteTreatment` wire field is `"type"` (`RemoteTreatment.kt:97`, `TreatmentMapper.kt:415`).
- `"isBasalInsulin"`, `"date"`, `"utcOffset"`, `"notes"`, `"identifier"`, `"pumpId"`, `"pumpType"`, `"pumpSerial"`, `"endId"`, `"icfg"` nested `{ "insulinLabel", "insulinEndTime", "insulinPeakTime", "concentration" }` (`RemoteICfg.kt:17-20`).

Carbs (`RemoteTreatment`):
- `"carbs"` (`RemoteTreatment.kt:50`; `CarbsExtension.kt:29`), `"duration"` in minutes and `"durationInMilliseconds"` in ms (`RemoteTreatment.kt:54-59`; `TreatmentMapper.kt:436-437`), `"eventType"` = `"Carb Correction"` if `amount < 12` else `"Meal Bolus"` (`CarbsExtension.kt:25`), plus `"date"`, `"utcOffset"`, `"notes"`, `"identifier"`, `"pumpId"`, `"pumpType"`, `"pumpSerial"`, `"endId"`.

Temp basal (`RemoteTreatment`):
- `"eventType"` = `"Temp Basal"` (`plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/TemporaryBasalExtension.kt:29`), `"duration"` minutes, `"durationInMilliseconds"` ms, `"rate"` absolute U/h, `"absolute"` = rate when absolute else null, `"percent"` = `rate - 100` when non-absolute else null (`TemporaryBasalExtension.kt:34-37`), `"type"` = `TB.Type` name (`:33`), plus `"date"`, `"utcOffset"`, `"notes"`, `"identifier"`, `"pumpId"`, `"pumpType"`, `"pumpSerial"`, `"endId"` (`:27-43`). `RemoteTreatment` has no `isAbsolute` field; decode infers `isAbsolute = this.absolute != null` (`core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/mapper/TreatmentMapper.kt:192`).

### Database persistence converters

Room entity <-> domain converters in `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/`: `GlucoseValueExtension.kt:6,23`; `BolusExtension.kt:6,23`; `CarbsExtension.kt:6,21`; `TemporaryBasalExtension.kt:6,22`; `ExtendedBolusExtension.kt:6,21`; `TemporaryTargetExtension.kt:26,42`; `ProfileSwitchExtension.kt:8,30`; `EffectiveProfileSwitchExtension.kt:8,33`; `TherapyEventExtension.kt:200,220`; `DeviceStatusExtension.kt:6,22`; `APSResultExtension.kt:26,70`; `CalibrationEntryExtension.kt`; `BolusCalculatorResultExtension.kt`. Entity list conversion via `PersistenceLayerImpl.kt`.

### Settings / database export formats (`implementation/`, `plugins/`)

- Settings export format: JSON container `{ "metadata": ..., "security": {"salt", "file_hash", "content_hash", "algorithm"}, "format": "aaps_encrypted", "content": "<base64>" }` documented/serialized in `implementation/src/commonMain/kotlin/app/aaps/implementation/maintenance/formats/PrefsFormatCodec.kt:36-46,72-117`; `metadata` keys from `PrefsMetadataKeyImpl.kt:19-25` (`format`, `created_at`, `aaps_version`, `aaps_flavour`, `device_name`, `device_model`, `encryption`); `format` value `"aaps_encrypted"` from `implementation/src/commonMain/kotlin/app/aaps/implementation/maintenance/data/PrefsFormatCommon.kt:18-22`; encryption AES-GCM, PBKDF2-HMAC-SHA1 50000 rounds (`PrefsFormatCodec.kt:43-46`); decode `:131` onward. Android save/load wrapper `ImportExportPrefsImpl.kt:387-417`; metadata builder `ExportMetadata.kt:28-45`; desktop/shared `LocalImportExportPrefs.kt`.
- Settings content is preference key/value map only (`PrefsFormatCodec.kt:76-80`); it does not contain therapy tables.
- No full database file export/backup found. Searched `implementation/`, `plugins/`, `app/` for `exportDatabase`, `database export`, `backup`, `exportDb`, `EXPORT_DATABASES`; only `Action.EXPORT_DATABASES` enum/translation references exist (`core/data/src/commonMain/kotlin/app/aaps/core/data/ue/Action.kt:89`, `database/impl/src/commonMain/kotlin/app/aaps/database/entities/UserEntry.kt:114`, `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/ActionExtension.kt:88,195`) with no export implementation found. What exists instead:
  - User-entry CSV: `ImportExportPrefsImpl.kt:722` `CsvExportWorker`; `executeCsvExport` `:658`; header/entry columns `implementation/src/commonMain/kotlin/app/aaps/implementation/userEntry/UserEntryPresentationHelperImpl.kt:316-336,338`; desktop equivalent `LocalImportExportPrefs.kt:251`; filename `UserEntries_<timestamp>.csv` (`ImportExportPrefsImpl.kt:706,807`). It exports `UE` user-entry log rows, not therapy tables.
  - APS result export (engineering mode): `ImportExportPrefsImpl.kt:870` `ApsResultExportWorker`; writes JSON `{ "algorithm": ..., "input": <json>, "output": <json> }` (`:304-310`); input/output already serialized JSON (`:289-290`).

## 5. Database module (`database/`)

- Schema version constant: `const val DATABASE_VERSION = 36` — `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabase.kt:50`; used at `@Database(version = DATABASE_VERSION, ...)` `:52-53`.
- Database class: `internal abstract class AppDatabase : RoomDatabase(), AppDatabaseDaos` — `AppDatabase.kt:66`; `@TypeConverters(Converters::class)` `:64`; `@ConstructedBy(AppDatabaseConstructor::class)` `:65`; `AppDatabaseDaos` lists 21 DAOs `database/impl/src/commonMain/kotlin/app/aaps/database/AppDatabaseDaos.kt:32-55`.
- Entities in `@Database(entities = [...])` (`AppDatabase.kt:54-59`), 21 total, with table name constants in `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TableNames.kt:3-23`:

| Entity | Table name | Entity declaration |
|---|---|---|
| `APSResult` | `apsResults` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/APSResult.kt:12,21` |
| `Bolus` | `boluses` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/Bolus.kt:13,28` |
| `BolusCalculatorResult` | `bolusCalculatorResults` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/BolusCalculatorResult.kt:12` |
| `Carbs` | `carbs` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/Carbs.kt:12,25` |
| `EffectiveProfileSwitch` | `effectiveProfileSwitches` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/EffectiveProfileSwitch.kt:16,29` |
| `ExtendedBolus` | `extendedBoluses` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/ExtendedBolus.kt:12,26` |
| `GlucoseValue` | `glucoseValues` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/GlucoseValue.kt:12,25` |
| `ProfileSwitch` | `profileSwitches` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/ProfileSwitch.kt:16,29` |
| `TemporaryBasal` | `temporaryBasals` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TemporaryBasal.kt:12,28` |
| `TemporaryTarget` | `temporaryTargets` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TemporaryTarget.kt:12,25` |
| `TherapyEvent` | `therapyEvents` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TherapyEvent.kt:13,27` |
| `TotalDailyDose` | `totalDailyDoses` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/TotalDailyDose.kt:12` |
| `PreferenceChange` | `preferenceChanges` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/PreferenceChange.kt:8` |
| `VersionChange` | `versionChanges` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/VersionChange.kt:8` |
| `UserEntry` | `userEntry` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/UserEntry.kt:10` |
| `Food` | `foods` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/Food.kt:11` |
| `DeviceStatus` | `deviceStatus` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/DeviceStatus.kt:11,19` |
| `RunningMode` | `runningModes` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/RunningMode.kt:12` |
| `HeartRate` | `heartRate` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/HeartRate.kt:12` |
| `StepsCount` | `stepsCount` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/StepsCount.kt:12` |
| `CalibrationEntry` | `calibrationEntries` | `database/impl/src/commonMain/kotlin/app/aaps/database/entities/CalibrationEntry.kt:12` |

- Plain JVM test: yes. `JvmAppDatabaseBuilder` in `database/impl/src/jvmMain/kotlin/app/aaps/database/di/AppDatabaseBuilder.jvm.kt:47` provides `provideAppDatabase(fileName: String, driver: SQLiteDriver = BundledSQLiteDriver())` (`:54-68`) using `Room.databaseBuilder<AppDatabase>(name = databasePath(fileName))`, `.setDriver(driver)`, `Dispatchers.IO`, no Android `Context`; `provideAppRepository(fileName)` `:50-51`. Proof: `database/impl/src/jvmTest/kotlin/app/aaps/database/QueryPlanTest.kt:35-39` constructs `JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db", driver)` in a plain JVM test. Android builder `database/impl/src/androidMain/kotlin/app/aaps/database/di/AppDatabaseBuilder.kt:18,20-22` requires `Context` and adds migrations `:28`; JVM builder passes no migrations (`AppDatabaseBuilder.jvm.kt:54-68`, comment `:35-45`).
- Database tests exist under `database/impl/src/jvmTest/kotlin/app/aaps/database/` (e.g. `QueryPlanTest.kt`, `InsulinConfigMigration33Test.kt`, `ApsResultVariableSensTest.kt`).

## 6. Units and conversions

| Item | Value / behavior | Path:line |
|---|---|---|
| mmol/L -> mg/dL factor | `Constants.MMOLL_TO_MGDL = 18.01559` | `core/data/src/commonMain/kotlin/app/aaps/core/data/configuration/Constants.kt:10` |
| mg/dL -> mmol/L factor | `Constants.MGDL_TO_MMOLL = 1 / MMOLL_TO_MGDL` | `Constants.kt:11` |
| Units enum | `GlucoseUnit.MGDL("mg/dl")`, `GlucoseUnit.MMOL("mmol")`; display labels `mg/dL`, `mmol/L` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/GlucoseUnit.kt:4-14` |
| Canonical glucose storage | glucose in `GV.value` is always mg/dL; DB `GlucoseValue` has no unit column and `GV.toDb()` copies `value` unchanged | `plugins/source/src/androidMain/kotlin/app/aaps/plugins/source/instara/InstaraPlugin.kt:322` (“always mg/dL in GV.value”); `database/persistence/src/commonMain/kotlin/app/aaps/database/persistence/converters/GlucoseValueExtension.kt:15-16,33`; `database/impl/src/commonMain/kotlin/app/aaps/database/entities/GlucoseValue.kt:25-41` |
| Canonical unit statement | “persisted/canonical form is always mg/dL” for unit preferences | `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/clientcontrol/PreferencesClientPublisher.kt:52-57` |
| DB glucose queries | filter `value >= 39` (mg/dL error threshold) | `database/impl/src/commonMain/kotlin/app/aaps/database/daos/GlucoseValueDao.kt:35,38` |
| Wire glucose unit | `GV.toNSSvgV3` sets `units = NsUnits.MG_DL`; `NsUnits.MG_DL("mg/dl")` | `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/GlucoseValueExtension.kt:35`; `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/entry/NsUnits.kt:3-5` |
| mg/dL display conversion | `ProfileUtilImpl.fromMgdlToUnits` multiplies by `MGDL_TO_MMOLL`; `fromMmolToUnits` multiplies by `MMOLL_TO_MGDL`; `convertToMgdl` / `convertToMmol` | `implementation/src/commonMain/kotlin/app/aaps/implementation/profile/ProfileUtilImpl.kt:45-49,81-85` |
| UI strings/detection | `isMgdl` >= 36, `isMmol` < 36; `convertToMgdlDetect` | `ProfileUtilImpl.kt:66-79` |
| Temp target storage | `TT.highTarget` / `lowTarget` in mg/dL (comments) | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/TT.kt:15-16` |
| Temp target wire | converted with `NSTreatment.asMgdl()` (`MG_DL` unchanged, `MMOL_L * 18`, null unchanged); uploaded as `NsUnits.MG_DL` | `core/nssdk/src/commonMain/kotlin/app/aaps/core/nssdk/localmodel/treatment/NSTreatment.kt:31-36`; `plugins/sync/src/commonMain/kotlin/app/aaps/plugins/sync/nsclientV3/extensions/TemporaryTargetExtension.kt:17-18,33-35` |
| Calibration storage | fields explicitly `fingerstickMgdl`, `sensorMgdlAtPairing` (mg/dL) | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/CAL.kt:19-20` |
| Profile targets/ISF | stored in profile's `glucoseUnit`; getters convert via `ProfileSealed.toMgdl` (`value * MMOLL_TO_MGDL` if not `MGDL`) | `ProfileSealed.kt:525-526`, `:353-355`, `:359` |
| Profile validation | “BG values are stored in the profile unit, the limits are always mg/dL.” | `implementation/src/commonMain/kotlin/app/aaps/implementation/profile/ProfileRepositoryImpl.kt:311-312` |
| Range setting heuristic | `GlucoseRange`: values < `10.0` treated as mmol/L, >= `10.0` mg/dL | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/GlucoseRange.kt:5-18,23,26-47` |
| Temp basal rate units | `TB.rate` absolute U/h when `isAbsolute`; otherwise percent of basal (`profile.getBasal(time) * rate / 100`) | `core/objects/src/commonMain/kotlin/app/aaps/core/objects/extensions/TemporaryBasalExtension.kt:32-38` |
| EB rate units | `EB.rate` U/h computed from `amount` and `duration` | `core/data/src/commonMain/kotlin/app/aaps/core/data/model/EB.kt:38-39` |
