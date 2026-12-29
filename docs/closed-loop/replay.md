# Historical replay and the personal baseline

`:plus:closedloop:sim` reads therapy histories, of one person or of thousands, computes consensus CGM metrics over them,
and asks a controller what it would have commanded in every recorded cycle. This is stage 1 of [plan.md](plan.md).

No history of a real person is in this repository, and none may be added. Tests use invented ones.

## What replay can and cannot establish

Every cycle is rebuilt from the recorded history up to that moment, never from the controller's own earlier commands.
A replay is therefore a series of one-step comparisons.

It can establish that real inputs are read correctly, that a controller is deterministic and finite on them, and where
its command first differs from the recorded one, and by how much.

It cannot establish a glucose outcome. The recorded glucose is the response to the recorded commands. Time in range,
hypoglycaemia and meal response under another controller need a plant (stage 2).

**Many subjects do not change that.** A sweep over a corpus stresses the readers, the estimators and the controller's
safety limits with sensors, pumps, habits and faults one person does not have, and shows how often a controller rejects
its input or fails. Its agreement figures say how alike two controllers command, not which is better. The time in range
in a cohort report was produced by the systems those people wore. No number of subjects turns it into the time in range
of the controller under test, and a controller must not be tuned to raise its agreement.

**Divergence horizon:** the first cycle whose basal rate, duration or SMB differs by more than the tolerance (0.05 U/h,
5 min, 0.05 U). The report names the cycle, its time, both commands and the difference, and marks every later cycle
`diagnosticOnly`. An agreement of 100% also says nothing about outcome.

- Rates are compared as the basal that would run afterwards, because "no change" and "set the rate that already runs"
  are the same therapy. Durations are compared as the time it would still run, so extending a temporary basal with
  2 min left differs from leaving it alone. Where both sides run the scheduled basal, duration does not matter.
- The reference is the recorded decision (`apsResults`, else `openaps.suggested`, else `openaps.enacted`). A cycle
  without one is compared with what was started or cancelled, and the SMBs given, before the next reading. Durations
  are not compared then, because history does not hold the one that was set.
- NaN, infinite and negative outputs count as divergence, and so does an answer the controller itself calls invalid.
- Cycles are skipped, and counted, when no profile is known or when the history starts less than one insulin action
  earlier, because their insulin on board is unknown.

## Known gaps in the data

The report lists every gap it finds, with its time and count. Nothing is filled in without an entry there.

- **Commanded and delivered are one record.** History holds the settled amount. Whether a dose was provisional, partial
  or in doubt is gone, so replay cannot test delivery faults.
- **Temporary basals keep the duration they reached,** not the one that was set. That end would tell the controller what
  came next, so replay never uses it for a running one. It takes the recorded decision's duration, or 30 min without
  one, and at least 1 min for one that runs longer than that. Without decisions, a temporary basal that ends more than
  1 min short of 30 min with no successor counts as cancelled.
- **Decisions without a time of their own** carry only their upload time, which is after the dose they led to. They are
  replayed at the reading before it, so that they do not see that dose. A late upload may land on the wrong cycle.
- **A missing effective profile** falls back to the requested profile switch, then to the Nightscout profile document.
  Without either, the cycles are skipped. The public studies have neither, see [below](#estimated-profiles).
- **Zero-carb periods** mix fasting, meals not entered, and data loss.
- **Unrecorded disturbances:** exercise, illness, missed entries, set failures, pump-side actions.
- **Late and smoothed glucose:** history does not say when a reading arrived or what the smoothing plugin made of it.
  Replay uses the stored value at its own time.
- **Autosens and COB** are taken from the recorded decision. Without one, autosens is 1.0 and COB decays linearly over
  3 h.
- **Dynamic ISF** takes its TDD from `apsResults`, else from the recorded `variable_sens`, else rebuilds it from the
  insulin of the days before.
- **Temporary targets** set the target range, but the oref1 adapter does not tell the algorithm that one is active, so
  its rules for SMB and sensitivity under a target are not replayed.
- **The recorded-cycle fixtures** in `app/src/androidTest/assets/results` are 85 cycles from 6 dates, all without
  carbs. They cannot test meal behaviour.

`apsResults` is the better corpus. It holds the full input and output of every cycle, and AAPS keeps it for months. A
database copy is therefore worth more than a Nightscout export, whose `devicestatus` has the decisions but only part of
their inputs. The database's own `deviceStatus` table keeps 2 days.

## Running it on your own history

Keep the export and the reports outside every git checkout. The tool refuses to write reports into one, and it never
sends anything anywhere.

**Nightscout:** save the collections into one directory as `entries*.json`, `treatments*.json`, `devicestatus*.json` and
`profile*.json`. Several files per collection are joined. API v1, API v3 and `mongoexport` output all work. Ask for
enough documents: the API returns only a few by default.

**Database:** copy `androidaps.db` together with `androidaps.db-wal` if there is one, which holds the newest records.
Only a debuggable build lets `adb` read them. The reader works on a private scratch copy and deletes it. It needs the
schema version of this checkout and refuses any other by name, because the JVM build has no migrations.

```bash
./gradlew :plus:closedloop:sim:replayCli -q --args="--aaps-db $HOME/therapy/androidaps.db --zone Europe/Prague --replay --dyn-isf --out $HOME/therapy/report"
./gradlew :plus:closedloop:sim:replayCli -q --args="--nightscout $HOME/therapy/nightscout --zone Europe/Prague --replay --out $HOME/therapy/report"
./gradlew :plus:closedloop:sim:replayCli -q --args="--help"
```

Without `--replay` only the baseline is written. `--from` and `--to` narrow the window, and `--period week` splits by
week instead of by day. Set `--max-basal`, `--max-iob` and `--smb-always` to your own settings for a Nightscout export,
which does not hold them. A database does.

`baseline.md` has the metrics for the whole window, for periods with entered carbs and for periods without, plus one row
per period. The consensus asks for 14 days with the CGM active at least 70% of the time; the report says whether that is
met, for each group separately.

## Sweeping a corpus

```bash
./gradlew :plus:closedloop:sim:replayCli -q --args="--corpus $HOME/.cache/aaps-closedloop-datasets/azt1d --out $HOME/therapy/azt1d"
./gradlew :plus:closedloop:sim:replayCli -q --args="--corpus <dir> --format jaeb-loop --max-subjects 50 --replay --out <dir>"
./gradlew :plus:closedloop:sim:replayCli -q --args="--corpus <dir> --subject 17 --replay --out <dir>"
./gradlew :plus:closedloop:sim:replayCli -q --args="--corpus <dir> --export-normalized <dir>"
```

`--format auto`, the default, goes by the directory's layout and refuses one that fits none or several. One subject gives
the detailed `baseline` and `replay` reports. Several give `cohort-baseline` and `cohort-replay`, each as Markdown and
JSON: median, quartiles and range over subjects, the entered-carbs and zero-carbs groups, how many subjects have each data
gap, rejected outputs, controller errors, agreement and divergence horizons. Every subject counts once, however long the
history. A subject that cannot be read is listed with the reason, and the sweep goes on.

One history is in memory at a time. Only the summaries of the others are kept, so memory does not grow with the length of
the histories. A replay does 2,000 to 3,000 cycles per second, and a year of one person has 105,000. Start with the
baseline alone or `--max-subjects`.

`--out` and `--export-normalized` refuse any directory inside a git checkout or worktree.

## Datasets

Keep them in `~/.cache/aaps-closedloop-datasets/<name>/`, or anywhere else outside git. They are never committed, not
even in part, and neither are reports or normalized copies made from them. The licence or agreement of a dataset covers
its normalized copies too.

| Dataset | Access | `--format` | Reader checked against |
|---|---|---|---|
| Your own history | [above](#running-it-on-your-own-history) | `nightscout`, `aaps-db` | AAPS's own schema and exports |
| [AZT1D](https://doi.org/10.17632/gk9m674wcx.1), 25 adults on Control-IQ | download, CC BY 4.0 | `azt1d` | all 25 real files |
| [Loop Observational Study](https://public.jaeb.org/dataset/560), about 845 people with insulin data | form with name and terms | `jaeb-loop` | published descriptions only |
| [MetaboNet](https://metabo-net.org), many studies in one table | login | `metabonet` | its data dictionary only |
| [OpenAPS Data Commons](https://openaps.org/outcomes/data-commons/) | application and data use agreement | `nightscout` | the project's own scripts |

**The first run on a real copy of the last three is a test of the reader.** Compare a few subjects with the source before
using the numbers. A file whose columns differ is refused by the name of the missing column.

**AZT1D:** download `AZT1D 2025.zip` (776 MB, SHA-256
`2c6b4183fdc729c708c1b3230ab1988d2c9006dd35729537f2de07f649f0d113`) and unpack it into `azt1d/`. Only
`CGM Records/Subject N/Subject N.csv` is read.

- Columns and units: [arXiv:2506.14789](https://arxiv.org/abs/2506.14789), section III-B. Zone: the archive's README
  (Arizona).
- Basal is an hourly value the authors read from PDF reports. Values over 15 U/h lost their decimal point and are
  dropped. Many hours are missing.
- Subject 14 mixes CGM and fingerstick values in one column.

**Loop Observational Study:** unpack it into `jaeb-loop/`, so that `jaeb-loop/Data Tables/PtRoster.txt` exists. The tables
stay as they are. The reader goes through them once to find each participant's rows.

- Files, columns and units: [babelbetes](https://github.com/nudgebg/babelbetes), `docs/data_sets/LOOP.md` and
  `babelbetes/studies/loop.py`, which quote the archive's glossary, and
  [DIAX](https://github.com/Center-for-Diabetes-Technology/DIAX), `scripts/loop.py`.
- CGM is in mmol/L, times are UTC, basal durations are in milliseconds, and a suspend is 0 U/h.
- Participants without basal records gave CGM data only and are left out.
- Settings and temporary targets are not read.
- A missing CGM, basal, bolus, food or calculator table is refused, because histories would look complete without it.
- Basal rows and extended boluses without a duration, or with one over 24 h, are dropped and counted.

**MetaboNet:** download the Parquet file and let [DuckDB](https://duckdb.org) split it into one CSV per subject:

```bash
cd ~/.cache/aaps-closedloop-datasets/metabonet
duckdb -c "COPY (SELECT source_file, id, strftime(date, '%Y-%m-%dT%H:%M:%S') AS date, CGM, basal, bolus, insulin, carbs, insulin_delivery_modality, insulin_delivery_device FROM read_parquet('metabonet_public.parquet')) TO 'corpus' (FORMAT csv, HEADER, PARTITION_BY (source_file, id))"
```

Then pass `--corpus ~/.cache/aaps-closedloop-datasets/metabonet/corpus`. A subject is called `<source_file>/<id>`.

- Columns and units: the data dictionary on [metabo-net.org](https://metabo-net.org), which matches `run.py` in
  [metabonet_processor](https://github.com/replicahealth/metabonet_processor). `basal` is U per 5 minutes up to the row's
  time, not U/h.
- `date` is local time without a zone.
- People on injections are refused, and so are studies that did not split insulin into basal and bolus.
- It contains several studies that are also published alone. Do not add up its subjects with theirs.

**OpenAPS Data Commons:** unpack to one directory per member. The original `<member>/direct-sharing-31/entries*.json.gz`
and the `<member>_entries.json` files of
[OpenHumansDataTools](https://github.com/danamlewis/OpenHumansDataTools) both work, and so does any directory of
Nightscout exports with one subdirectory per person. The time zone comes from each person's newest profile, else from
`--zone`, else UTC, and the report says which. The AAPS uploader's files (`direct-sharing-396`) are not read.

**Not supported:** DCLP3 ([dataset 573](https://public.jaeb.org/dataset/573)) has no carbs and no extended-bolus
durations, and MetaboNet contains it. OhioT1DM and T1DEXI need an agreement, and their layout was not checked.

### Estimated profiles

AZT1D, the Loop study and MetaboNet record delivery but no usable profile. Each day therefore gets one estimated from the
seven days before it: the median basal of each hour, ISF 1800/TDD, carb ratio 500/TDD, target 100 to 120 mg/dL. Nothing of
the same or a later day goes into it. A day after one with less than 18 h of basal on record gets no profile, and its
cycles are skipped. So the first day never replays.

These are not the settings those people used. Agreement on these datasets compares oref1 on estimated settings with
another algorithm on its own, and low values are expected.

### What a sweep looks like

AZT1D, all 25 subjects, dynamic ISF, 2026-12-27:

| Median [quartiles] (range) over subjects | |
|---|---|
| Days, CGM active | 43.8 (28.0 to 48.7), 98.6%; all sufficient |
| TIR | 81.3 [70.0 to 84.8] (44.8 to 92.6)% |
| <70 / <54 | 1.0 / 0.2% |
| >180 / >250 | 15.7 / 1.7% |
| CV, GMI | 30.9%, 6.7% |
| Cycles replayed, skipped for lack of a profile | 181,774, 116,202 |
| Controller errors, rejected outputs | 0, 0 |
| Agreement with Control-IQ | 8.3 [5.6 to 13.3] (4.2 to 19.9)% |

It shows that the readers and oref1 get through 25 real histories without a fault. It is no benchmark for oref1.

## Normalized histories: `aapsplus-history-v1`

`--export-normalized` writes each history it reads as `<subject>.ndjson.gz`, and `--format normalized` reads such a
directory. A history replays the same from its copy. The copy has no Nightscout, database or pump identifiers, but keeps
notes, times and doses, so it is as personal as the original.

To add a dataset without writing a reader, convert it into this format, one file per person, named `<id>.ndjson` or
`<id>.ndjson.gz`. Line 1 is the header; every other line is one record, in any order:

```json
{"schema":"aapsplus-history-v1","source":"OTHER","label":"p1","zoneId":"Europe/Prague","windowStartMs":1718409600000,"windowEndMs":1718496000000}
{"type":"glucose","t":1718409600000,"mgdl":120}
{"type":"bolus","t":1718409660000,"units":0.4,"kind":"SMB","insulin":{"diaMs":21600000,"peakMs":4500000}}
{"type":"tempBasal","t":1718409720000,"durationMs":1800000,"uph":0.5}
```

Times are epoch milliseconds, durations milliseconds, insulin U, carbs g, and glucose mg/dL except where `units` says
otherwise.

| `type` | Required besides `t` | Optional |
|---|---|---|
| `glucose` | `mgdl` | `raw`, `noise`, `trend`, `sensor` |
| `bolus` | `units`, `insulin` | `kind` (`NORMAL`, `SMB`, `PRIMING`), `basalInsulin`, `notes` |
| `carbs` | `grams` | `durationMs`, `notes` |
| `tempBasal` | `durationMs`, and `uph` or `percent` | `kind` |
| `extendedBolus` | `durationMs`, `units` | `emulatesTempBasal` |
| `tempTarget` | `durationMs`, `lowMgdl`, `highMgdl` | `reason` |
| `effectiveProfile` | `schedule` | `requestedName`, `requestedPercentage`, `requestedShiftMs`, `requestedDurationMs`, `requestedEndMs` |
| `profileSwitch` | `schedule` | `percentage`, `shiftMs`, `durationMs` (0 is permanent) |
| `profile`, one nobody recorded switching to | `schedule` | `percentage`, `shiftHours`, `derived` with `endMs` |
| `event` | `kind` | `durationMs`, `note`, `glucose`, `glucoseUnits` |
| `decision` | `origin` | `uph` with `durationMinutes`, `smbUnits`, `algorithm`, `reason`, `eventualBgMgdl`, `iobUnits`, `cobGrams`, `sensitivityRatio`, `variableSensMgdl`, `mealData`, `oapsProfile`, `timeIsUpload` |
| `gap`, something the source does not say; `t` is optional | `kind`, `detail` | `count`, `endMs` |

- All but `profile`, `decision` and `gap` also take `valid` and `utcOffsetMs`.
- A `schedule` has `units` (`mg/dl` or `mmol`, for `isf` and `target`), `basal`, `isf` and `ic` as lists of
  `{"durationMs","value"}`, `target` as a list of `{"durationMs","low","high"}`, `insulin`, and optionally `name`. Each
  list starts at local midnight and adds up to 24 h.
- An `effectiveProfile` has percentage and shift already applied. A `profileSwitch` and a `profile` do not.
- The enum values are those of the types in `HistoricalDataset`. A wrong one is refused with the list of known ones.
- Record what you had to assume as a `gap`. It appears in every report.

The reader refuses unknown fields, wrong types, numbers that are not finite and other schema versions by line number,
because a misspelt optional field would otherwise change the therapy unnoticed. An export leaves out records the format
does not allow, and says so in a `gap`. A change that alters the meaning of a file needs a new version name.

## Personal baseline

**Stage 1 reader/replay tooling is implemented; the maintainer's personal baseline is not recorded yet, so this
data-dependent part of the gate remains open.** It needs at least 14 days of the maintainer's own history, run as
above. Record only the summary here, never the export or the per-day report:

| | All | Announced carbs | Zero carbs entered |
|---|---|---|---|
| Days, CGM active | | | |
| TIR / <70 / <54 / >180 / >250 | | | |
| Mean, CV, GMI | | | |
| Agreement, classic / dynamic ISF | | | |
| Gaps that matter | | | |
