# Stage 6 — Out-of-Band Shadow Mode, Divergence Reporting, and Database Rollback

Stage 6 enables multi-week live shadow comparison of Hovorka MPC alongside stock Oref1 (`OpenAPSSMBPlugin`,
`OpenAPSAMAPlugin`, or `OpenAPSAutoISFPlugin`) without modifying `LoopPlugin`, pump drivers, or the database
schema (`DATABASE_VERSION` remains `36`), and provides a tested, data-preserving rollback procedure to stock
AndroidAPS.

## Architecture

| Component | Path | Responsibility |
|---|---|---|
| Shared read-only cycle preparer | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/HovorkaCyclePreparer.kt` | Read-only profile, CGM, IOB/COB, constraints, and history assembly plus `validateCommand()` shared between `HovorkaMpcPlugin` and `HovorkaMpcShadowPlugin` |
| Out-of-band shadow plugin | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/shadow/HovorkaMpcShadowPlugin.kt` | Metro-registered `PluginType.GENERAL` plugin (`@IntKey(905)`), disabled outside engineering dev builds, subscribes to `EventLoopUpdateGui`, deduplicates by `(lastAPSRun, request.date)`, runs an isolated `HovorkaMpcController` asynchronously under a 2 s wall-clock timeout |
| Rotating NDJSON log store | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/shadow/ShadowLogStore.kt` | Writes UTC daily files `shadow-YYYY-MM-DD.ndjson` under `<filesDir>/closedloop/shadow/` with 30-day / 32 MiB bounded retention, atomic bundle export, and clear |
| Wire contracts & UI state | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/shadow/ShadowContracts.kt` | Wire-compatible `aapsplus-shadow-v1` DTOs with `StrictFiniteDoubleSerializer`, `ShadowArchiveStats`, `HovorkaShadowUiState`, and `HovorkaShadowControlSurface` |
| Database rollback engine | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/rollback/HovorkaDatabaseRollback.kt` | Inspects `apsResults` for non-stock algorithm rows, exports all `HOVORKA_MPC` rows to an archival NDJSON backup first, clears self-referential `referenceId` links and deletes `WHERE algorithm = 'HOVORKA_MPC'` in a single SQLite transaction, and verifies post-purge stock-enum compatibility |
| Shadow status & rollback UI | `plus/closedloop/src/main/kotlin/app/aaps/plus/closedloop/compose/HovorkaShadowComposeContent.kt`, `HovorkaShadowViewModel.kt` | Native Material3 `PullToRefreshBox` screen (pull-to-refresh matching `plugins/aps/src/commonMain/kotlin/app/aaps/plugins/aps/compose/OpenAPSScreen.kt`; the redundant top **Refresh** button is removed on both `HovorkaMpcComposeContent` and `HovorkaShadowComposeContent`) displaying shadow status, latest paired live-vs-shadow cycle in the user's `GlucoseUnit`, archive stats, **Export Shadow Logs**, confirmed **Clear Shadow Logs** dialog, and confirmed **Purge HOVORKA_MPC Rows for Rollback** dialog |
| Offline analyzer & CLI | `plus/closedloop/sim/src/commonMain/kotlin/app/aaps/plus/closedloop/sim/shadow/`, `plus/closedloop/sim/src/jvmMain/kotlin/app/aaps/plus/closedloop/sim/shadow/ShadowReportCli.kt` | Streaming `ShadowLogCodec`, multi-file `ShadowLogArchive`, constant-memory `ShadowDivergenceAnalyzer`, Markdown renderer, and `:plus:closedloop:sim:shadowReportCli` |

Zero production upstream files were edited in Stage 6 (only `app/src/test/kotlin/app/aaps/di/metro/ContributedPluginsTest.kt`
added order key `905`).

## Hard Shadow Isolation Guarantees

When `HovorkaMpcShadowPlugin` is enabled:

1. **No pump commands:** `HovorkaMpcShadowPlugin` does not inject or reference `CommandQueue` or any pump enactment path.
2. **No Room `apsResults` writes or side-effecting limit checks:** Shadow cycles read history, profile, and constraints strictly read-only (`readOnly = true` in `HovorkaCyclePreparer`, using pure range/clamp checks instead of `HardLimits.checkHardLimits`/`verifyHardLimits` so Careportal records, snackbars, and notifications are never emitted) and never call `PersistenceLayer.insertOrUpdateApsResult(...)`.
3. **No live-state or dynamic-ISF mutation:** Shadow reads static `profile.getProfileIsfMgdl()` and `profile.getIcTimeFromMidnight(...)` (never invoking `OpenAPSSMBPlugin`'s dynamic ISF/IC cache or fallback notifications), excludes treatments stamped after `live.timestampMs` (`maxFutureSkewMs = 0L`) so newly enacted live SMBs/TBRs never leak into the paired shadow decision, reads the SMB switch in force (`SmbSwitch.inForce()`) for SMB gating, never modifies `Loop.lastRun`, `HovorkaMpcPlugin.lastAPSResult`, or `IsfForCarbs`, and never emits `EventAPSCalculationFinished`, `EventLoopUpdateGui`, or Nightscout `devicestatus`.
4. **Separate controller & lifecycle:** Shadow owns a private `HovorkaMpcController`, private `Mutex`, and per-start `CoroutineScope(Dispatchers.Default + SupervisorJob())` cancelled in `onStop()`. Pump-identity resets run before `isNewReading` is computed so the first post-switch cycle always evaluates freshly. If `activePlugin.activeAPS` is `HovorkaMpcPlugin`, shadow skips silently.
5. **Strict timeout, I/O offload & fault containment:** Every shadow evaluation runs inside `withTimeout(2_000L)`, with disk writes offloaded to `Dispatchers.IO` and user-confirmed log export/clear/rollback actions protected by `NonCancellable + Dispatchers.IO`. `TimeoutCancellationException` and runtime exceptions are caught, recorded as valid `aapsplus-shadow-v1` lines (`valid = false`, `timedOut = true` or `error = <message>`), and never delay or interrupt the live Oref1 loop.

## `aapsplus-shadow-v1` Log Schema and Divergence Report CLI

Each line of `<filesDir>/closedloop/shadow/shadow-YYYY-MM-DD.ndjson` is a single RFC-8259 JSON object with no
header line:

- Required top-level fields: `schemaVersion` (`"aapsplus-shadow-v1"`), `timestampMs` (epoch ms), `live`, `shadow`.
- Optional top-level context: `glucoseMgdl`, `iobUnits`, `cobGrams`, `scheduledBasalUph`.
- Decision snapshot (`live` and `shadow`): `algorithm`, paired `rateUph` + `durationMinutes` (both `null` when leaving the running basal unchanged; `durationMinutes = 0` cancels the temporary basal; AAPS `-1` sentinels are normalized to `null`), `bolusUnits`, `eventualBgMgdl`, `targetBgMgdl`, `reason`, required `valid`, `limitingFactor`, EKF/UAM diagnostics (`estimatedPlasmaMgdl`, `fluxCorrectionMmolPerMin`, `uamPhase`, `pSens`, `pAg`), safety/set-failure fields (`supervisorViolations`, `setFailureState`, `cumulativeUnabsorbedUnits`), latency (`solverLatencyMs`, `wallClockMs`), required `timedOut`, and `error`.
- Every floating-point value is strictly finite; `NaN` and `Infinity` are rejected by both writer and reader.

### Generating a Divergence Report

Export shadow logs from the **Hovorka MPC Shadow** screen (written to
`<externalFilesDir>/closedloop/exports/shadow-export-YYYYMMDD-HHmmss.ndjson`) or pull the daily files via `adb`,
then run:

```bash
./gradlew :plus:closedloop:sim:shadowReportCli \
  --args="--input /path/to/shadow-logs --out /path/to/shadow-report.md --top 20"
```

The CLI merges overlapping `.ndjson` and `.ndjson.gz` files chronologically, deduplicates by `timestampMs`, reports
ingest integrity (malformed lines, duplicates, damaged files), shadow health (valid/timeout/error counts and solver/wall-clock p50/p95/max latencies), basal & SMB agreement, suspend disagreements, supervisor violations, set-failure state counts, and the top-N largest dosing divergences.

## Database Rollback Procedure (Stock AAPS Compatibility)

AAPS+ keeps `DATABASE_VERSION = 36` (identical to stock AAPS) so `adb install -r` can install stock AAPS over
AAPS+ **without uninstalling** and **without erasing therapy data**, provided no `algorithm = 'HOVORKA_MPC'` rows
remain in `apsResults` (stock AAPS's Room enum converter only recognizes `UNKNOWN`, `AMA`, `SMB`, and `AUTO_ISF`).

### Option A — In-App Rollback (Recommended)

1. Switch the active APS back to stock **OpenAPS SMB** (or AMA / AutoISF) in **Configuration → APS**.
2. Open **Configuration → General → Hovorka MPC Shadow → Open plugin**.
3. Check the **Database Rollback** card: it shows the current `HOVORKA_MPC` row count in `apsResults` and stock compatibility status.
4. Tap **Purge HOVORKA_MPC Rows for Rollback** and confirm the dialog.
   - `HovorkaMpcShadowPlugin.purgeHovorkaDatabaseRows()` refuses to run if `activePlugin.activeAPS` is still `HovorkaMpcPlugin`.
   - `HovorkaDatabaseRollback` exports every `HOVORKA_MPC` row (recording the exact set of exported row `id`s) to `<externalFilesDir>/closedloop/exports/hovorka-apsresults-backup-YYYYMMDD-HHmmss.ndjson` (flushed and fsynced) **before** modifying the database.
   - Inside a single SQLite transaction (`BEGIN IMMEDIATE`, `PRAGMA foreign_keys = ON`), it re-queries `SELECT id FROM apsResults WHERE algorithm = 'HOVORKA_MPC'` and rolls back without deleting if any unexported row appeared (TOCTOU guard), clears any self-referential `referenceId` pointers into `HOVORKA_MPC` rows, deletes `WHERE algorithm = 'HOVORKA_MPC'`, records `SELECT changes()`, verifies `COUNT(*) == 0` and that all remaining `apsResults.algorithm` values are in `{UNKNOWN, AMA, SMB, AUTO_ISF}`, commits, and runs a best-effort `PRAGMA wal_checkpoint(PASSIVE)`.
   - Therapy tables (`boluses`, `temporaryBasals`, `carbs`, `glucoseValues`, `effectiveProfileSwitches`) and non-Hovorka `apsResults` rows are untouched.
5. Once the card shows **Compatible (0 HOVORKA_MPC rows)**, install stock AAPS in place (never uninstall):
   ```bash
   adb install -r path/to/stock-aaps.apk
   ```

### Option B — Standalone `adb` / `sqlite3` Rollback (Emergency / Offline)

If rolling back a backed-up or pulled `androidaps.db` outside the app:

```bash
# 1. Inspect schema version (must be 36) and HOVORKA_MPC rows
sqlite3 androidaps.db "PRAGMA user_version; SELECT algorithm, COUNT(*) FROM apsResults GROUP BY algorithm;"

# 2. Export HOVORKA_MPC rows to archival JSON before deleting
sqlite3 -json androidaps.db "SELECT * FROM apsResults WHERE algorithm = 'HOVORKA_MPC' ORDER BY timestamp, id;" \
  > hovorka-apsresults-backup.json

# 3. Transactional purge preserving foreign-key integrity and all other rows
sqlite3 androidaps.db <<'SQL'
PRAGMA foreign_keys = ON;
BEGIN IMMEDIATE;
UPDATE apsResults
   SET referenceId = NULL
 WHERE referenceId IN (SELECT id FROM apsResults WHERE algorithm = 'HOVORKA_MPC');
DELETE FROM apsResults WHERE algorithm = 'HOVORKA_MPC';
COMMIT;
SQL

# 4. Verify 0 HOVORKA_MPC rows and only stock algorithms remain
sqlite3 androidaps.db "SELECT DISTINCT algorithm FROM apsResults;"
```

Never uninstall AAPS or downgrade below `DATABASE_VERSION = 36` on a physical device; always update in place with
`adb install -r`.

## Verification

### Automated Unit Tests & Builds

Canonical Gradle commands are in [README.md](README.md#verification). Totals recorded at Stage 6 verification
(test counts can change as suites evolve):

| Module / Check | Result |
|---|---|
| `:plus:closedloop:testDebugUnitTest` | 102 passed, 0 failed (`AapsHistoryReaderTest`: 12, `HovorkaMpcCycleTest`: 22, `HovorkaMpcPluginTest`: 11, `HovorkaMpcResultStorageTest`: 3, `HovorkaMpcScreenTest`: 14, `HovorkaShadowScreenTest`: 17, `HovorkaDatabaseRollbackTest`: 5, `HovorkaMpcShadowPluginTest`: 11, `ShadowLogStoreTest`: 7) |
| `:plus:closedloop:core:jvmTest` | 113 passed, 0 failed |
| `:plus:closedloop:sim:jvmTest` | 267 passed, 0 failed, 4 skipped (271 total, including `ShadowLogCodec`, `ShadowLogArchive`, `ShadowDivergenceAnalyzer`, and `ShadowReportCli` suites) |
| `:app:testFullDebugUnitTest` | 176 passed, 0 failed (including `ContributedPluginsTest` with key `905`, `PluginLifetimeWorkScanTest`, `PluginEnforcementTest`, and `PreferenceKeySnapshotTest`) |
| `:app:assembleFullDebug` & `:app:assembleFullDebugAndroidTest` | Built cleanly |
| `:ios:shell:checkMigratedModules` | Passed |

### Android 13 Emulator Verification (`Compat_API33` / `emulator-5554`)

1. **Instrumented Test Suite — `OK (2 tests)` in 15.794 s (0 failures, 0 `RetryRule` retries):**
   ```bash
   adb -s emulator-5554 shell am instrument -w -r \
     -e class app.aaps.plus.closedloop.HovorkaMpcShadowAndRollbackTest \
     info.nightscout.androidaps.test/app.aaps.runners.AapsTestRunner
   ```
   - `outOfBandShadow_logsPairedRecords_enforcesHardIsolation_andSurvivesTimeoutAndException`: ran live `OpenAPSSMBPlugin` on `VirtualPumpPlugin` with `HovorkaMpcShadowPlugin` enabled; verified daily `shadow-*.ndjson` contained valid `aapsplus-shadow-v1` paired records, `0` `HOVORKA_MPC` rows in Room `apsResults`, `0` extra pump commands enqueued by shadow, `HovorkaMpcPlugin.lastAPSResult == null`, `IsfForCarbs` untouched at 45.0 mg/dL/U, and both an injected 40 ms shadow timeout and an injected exception logged cleanly without disrupting live Oref1.
   - `realRoomSqliteDatabaseRollback_exportsAndPurgesHovorkaRows_preservingSmbAndTherapyData`: built a real file-backed Room database (`PRAGMA user_version == 36`) on `Compat_API33` with `SMB` + a versioned same-timestamp `HOVORKA_MPC` `referenceId` foreign-key chain + `Bolus`/`TemporaryBasal`/`GlucoseValue` therapy rows; confirmed pre-rollback rejection by stock enum set `{UNKNOWN, AMA, SMB, AUTO_ISF}`; executed rollback via `HovorkaMpcShadowPlugin.purgeHovorkaDatabaseRows()` while the WAL-mode Room `AppRepository` remained **open**; verified archival NDJSON backup contained both purged `HOVORKA_MPC` rows (including the versioned child row with non-null `referenceId`), `0` `HOVORKA_MPC` rows remained, post-rollback DB decoded cleanly under stock enum set, and both the still-open and freshly reopened Room `AppRepository` preserved the `SMB` row and all therapy rows intact.

2. **Live UI Visual Inspection (`Compat_API33`, 1080×2400 via bound `agent-device` + `device_screenshot`):**
   - Enabled **Hovorka MPC Shadow** under **Configuration → General**, opened the status screen, pulled to refresh through the native Material3 `PullToRefreshBox` (matching `OpenAPSScreen.kt`; no top **Refresh** button), opened the **Purge HOVORKA_MPC rows?** confirmation dialog, and confirmed execution against the live `androidaps.db`.
   - Verified clean Material3 dark layout, pull-to-refresh indicator without a redundant top **Refresh** button, proper disabled states for empty log export/clear actions, live `HOVORKA_MPC` DB count (`0`, `Compatible`), clean rollback feedback banner and summary rows, and zero overlap, clipping, or crashes.

## Supervised Maintainer Transition Protocol

### Phase 6a — Multi-Week Out-of-Band Shadow (Live Oref1 Active)

- Keep stock `OpenAPSSMBPlugin` as the live APS and enable **Hovorka MPC Shadow** (`PluginType.GENERAL`).
- Run for at least 2–4 weeks across routine meals, exercise, overnight basal periods, and infusion-set changes.
- Export shadow logs weekly and review `:plus:closedloop:sim:shadowReportCli` output:
  - Target: `0` malformed lines, `< 0.1%` timeouts/errors, p95 wall-clock latency well below 2 s, no unexplained aggressive dosing during falling/low BG, and acceptable suspend agreement.
- Any unexpected divergence or safety-supervisor override must be investigated and resolved before advancing to Phase 6b.

### Phase 6b — Supervised Announced Live Use

- Prerequisites: clean Phase 6a shadow report, verified `ClosedLoopDoubleKey.BodyWeight` and cautious `TotalDailyDose` (`0` = profile floor), `ClosedLoopBooleanKey.UnannouncedMeals = false`, conservative `ApsSmbMaxIob` and `ApsMaxBasal` caps.
- Switch active APS to **Hovorka MPC** during daytime supervised periods first (with routine meal announcements and normal bolus calculator workflow).
- Monitor the **Hovorka MPC** status screen (EKF plasma estimate, `F_c`, supervisor violations, infusion-set state) and keep stock Oref1 + the **Database Rollback** procedure ready for immediate fallback if any anomalous behaviour occurs.

### Phase 6c — Supervised Unannounced Live Use

- Prerequisites: stable multi-day Phase 6b announced live operation with predictable post-prandial control and zero unexpected set-failure false positives.
- Enable `ClosedLoopBooleanKey.UnannouncedMeals = true` during supervised daytime meals first before extending to overnight/full-day operation.
- Continue periodic database backups and offline replay/audit reviews of `androidaps.db`.
