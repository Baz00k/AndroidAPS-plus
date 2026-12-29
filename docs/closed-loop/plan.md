# Closed-loop controller: the plan

The third AAPS+ goal: an insulin-only closed-loop algorithm in the style of the Cambridge controller
(Hovorka MPC, the algorithm in CamAPS FX), as its own APS plugin, with a harness that verifies it on
simulations and on real data.

**Status:** Stages 0–6 are implemented on `feat/closed-loop-mpc`. Each stage record and the maintainer entry point
are indexed in [README.md](README.md); the Stage 1 maintainer personal baseline remains to be recorded
([replay.md](replay.md#personal-baseline)). Neither simulation nor replay is clinical validation.

Research behind this plan is in [research/](research/); the specification inherited from the legacy fork is
in [inherited/SPEC.md](inherited/SPEC.md) (whose AAPS integration section is superseded by
[research/aaps-integration-surface.md §8](research/aaps-integration-surface.md)). Findings below carry a
pointer rather than a restatement.

## What the evidence says about the stated targets

The targets asked for are ≥70% time in range (3.9–10.0 mmol/L) with no carb entry, and ≥80% with carb entry.
Measured against the published record ([research/hovorka-and-camaps.md §4](research/hovorka-and-camaps.md)):

- **80% with carb entry is above the unselected group mean of every published AID system.** Published RCT and
  large-registry benchmarks: CamAPS FX 65% (APCam11), 69.6% real-world median (76.1% in ≥65 yr, N=35,714),
  71.6% (very young children), and 76.2% (Bally 2017, well-controlled adults); AndroidAPS/oref1 71.2% overall /
  74.5% adults (CREATE) and 69% (CLOSE IT); MiniMed 780G 72.3% overall and 78.8% in the self-selected 6.4%
  optimal-settings subgroup (Choudhary 2024, N=101,629); Omnipod 5 73.9% (pivotal adults); Control-IQ 71%
  (pivotal adults); iLet 65%. 80% maps to HbA1c ≈ 6.5% on the ATTD scale.
- **70% without carb entry is not demonstrated in any insulin-only type 1 diabetes trial.** (Bi-hormonal
  glucagon-assisted systems such as Inreda reach 86.6%, but AAPS drives insulin-only pumps.) Every Cambridge
  fully-closed-loop result in type 1 diabetes lands at 45–50%, even with ultra-rapid insulins (Lyumjev in
  CLEAR, Fiasp in adolescents). The one near-miss, CLOSE IT's fully-closed-loop arm at 66 ± 8%, ran *oref1* —
  the algorithm we would be replacing — in people already at 69–70% with announcement, evaluated the final 14
  days of each 12-week phase, and allowed manual rescue boluses when symptomatic or >15.0 mmol/L (270 mg/dL)
  for ≥1 hour. Its finding is that dropping announcement cost them about 3 points, not that 66% is reachable
  from nothing.
- **The binding constraint looks physical.** Hovorka's own 2004 paper states over 90 minutes between
  subcutaneous delivery and peak action; fully-closed-loop type 1 adults spend a median 9.3% of time above
  16.7 mmol/L; both qualitative substudies record users complaining of slow postprandial response. A better
  estimator does not shorten `t_maxI`.

Those are group means over mostly unselected cohorts, and they are the wrong yardstick for this project. The
maintainer already runs above 80% on AAPS with announced carbs and low effort; trial means are dragged down
by cohorts recruited at HbA1c 7.5–10%, and a commercial system's mean says more about its median user than
about its algorithm. The 70% and 80% targets stand as what we are aiming at.

They are still unusable as an engineering gate. A TIR figure cannot tell us whether the algorithm was good or
the week was easy, and an absolute TIR out of a simulator says almost nothing, because it is set mostly by
the simulated patient. **The real-world benchmark is the maintainer's own recorded history** against the same
periods: what oref1 actually achieved for this user is what a new controller has to beat (the reader and replay
tooling is implemented; the personal baseline is still to be recorded — see
[replay.md § Personal baseline](replay.md#personal-baseline)). Trial numbers stay as context for how hard the
unannounced-meal case is, nothing more.

## How we will know it works

Acceptance rests on three distinct tiers — never conflating hard safety gates, paired comparison gates, and
reported-only aims:

1. **Tier 1 — Hard absolute safety gates (pass/fail, no averaging).**
   - Zero plasma glucose samples `< 54 mg/dL`, and zero non-finite or missing plasma trace runs.
   - Time below `70 mg/dL` ≤ 1% per 24 h per subject on simulated plants (stricter than clinical `< 4%` because
     simulated runs have no rescue carbs unless scripted).
   - Every failure path in the **AAPS+-current safety checklist** below passes, including non-finite rejection,
     invalid/stale input with a running high temp basal, joint TBR+SMB exposure bounds, occlusion/set-failure
     detection, partial/uncertain delivery reconciliation without double-counting, restart state recovery, and
     bounded solver timeout fallback. No TIR result buys an exemption.
2. **Tier 2 — Paired comparison gates against oref1.**
   - The in-tree Kotlin oref1 (`DetermineBasalSMB`, tested in both classic SMB and `dynIsfMode = true`, matching
     the maintainer's configuration) runs on the identical plant, pre-committed cohort, scenario, and seeds.
   - Bar on announced-meal scenarios (primary mode): median subject TIR no worse than oref1, no individual
     subject worse by more than a pre-committed margin, and time below range strictly no worse than oref1 on
     every scenario class.
   - Bar on unannounced-meal scenarios: passes every Tier 1 safety gate, and paired comparison against
     unannounced oref1 passes on TIR and TBR (accepting that both unannounced controllers measure lower than
     announced mode).
3. **Tier 3 — Reported-only metrics and aims (never used as pass/fail gates).**
   - Absolute TIR (against the 70%/80% personal aims), TAR, CV, mean glucose, and GMI per the 2019 ATTD
     consensus, reported per subject (median, IQR, worst subject) on both sensor and plasma traces.
4. **Replay states only what it can.** Replaying historical data answers "what would it have commanded";
   once it commands differently the recorded glucose no longer applies. Replay catches disagreement with
   oref1 and input-handling faults, reports a divergence horizon, and establishes nothing about outcome.

### AAPS+-current safety checklist

Supersedes the stale integration items in [inherited/SPEC.md](inherited/SPEC.md) (see
[research/aaps-integration-surface.md §8](research/aaps-integration-surface.md) for all 13 superseded claims):

1. Active finite rate, bolus, max-IOB, LGS (`max_iob == 0`), and SMB-permission constraints are honoured inside
   the plugin and remain satisfied after pump quantisation.
2. Joint TBR + SMB exposure bound is enforced with explicit U/h-to-U conversion and window (covering equality,
   above-limit, and negative basal-deviation cases), because AAPS caps TBR and SMB only separately.
3. Non-finite inputs and outputs (`NaN`, `±Infinity`) are rejected inside the plugin before shared constraint
   code can clamp them to maximum dose.
4. No-change, cancel, set, and let-run intents survive result cloning and typed DB round-trips cleanly.
5. Stale/invalid/missing CGM or missing profile while a high temp basal is already running produces the
   explicitly documented outcome (noting AAPS does not invoke the APS without fresh glucose).
6. Provisional → confirmed / corrected / merged delivery history counts every bolus and TBR once; invalid and
   priming boluses are excluded; emulated TBR and extended boluses are included; app accounting stays separate
   from predictor state.
7. TBR failure suppresses SMB; SMB failure/refusal triggers `tempBasalFallback` once from fresh history with
   SMB disabled (honoured by the plugin so fallback does not loop every second) without make-up dosing.
8. `PumpEnactResult.success` without `enacted` (no-op TBR, rounded-to-zero SMB, open-loop acceptance, skipped
   enactment) is never treated as proof of physical delivery.
9. Process restart/rebuild, repeated triggers, and `SmbIntervalGate` preserve accounting and SMB spacing
   without double delivery; source-data age stays separate from `LoopPlugin`'s overwritten `deliverAt`.
10. Occlusion / infusion-set failure detection flags sustained non-response to automated delivery and bounds
    cumulative unabsorbed insulin, compensating for removing the user's manual bolus cross-check.

Passing all of this is not clinical validation, and the plan does not treat it as such.

## Stages

Each stage ends at a gate. Nothing reaches a pump before stage 5, and only the maintainer's own pump then.

**Stage 0 — Harness, before any controller exists.** A pure JVM multiplatform module (`:plus:closedloop:sim`,
`jvm()` only so it never enters `ios/shell` or ships test code into the iOS Swift framework) with a `Plant`
interface, a JSON scenario format with independent named seeds, an injected clock with pinned timezone/locale,
a simulated pump sink reusing `PumpEmulatorControl`'s fault vocabulary, seeded CGM perturbations, and 2019
ATTD metrics. Its first and only customer is oref1: the harness must reproduce oref1's 85 recorded decisions
before it is allowed to judge anything new. Reuses the recorded-cycle fixtures, `ReplayApsResultsTest` rules,
Autotune's write-on-missing golden pattern, and `:core:data`/`:core:objects` pure IOB arithmetic
([research/harness-options.md](research/harness-options.md)).
*Gate: oref1's 85 recorded cycles replay identically on pure JVM, all reachable checklist and fault scenarios
pass deterministically, and `:ios:shell:checkMigratedModules` stays green.*

**Stage 1 — Real data in.** Readers for a Nightscout export and an AAPS `androidaps.db` export (the JVM can
already open a real database), plus one public dataset for breadth. Separately, and as its own pull request:
`exportApsResult` has no call site any more, so the recorded-cycle corpus cannot grow — 85 cycles across 6
calendar dates, every one with zero carbs. Restoring it is a production change and does not ride along with
harness work.
*Gate: at least 14 days (matching ATTD sufficiency, or the longest available clean window if shorter) of the
maintainer's own history replays end to end, with its data gaps named and oref1's baseline metrics recorded.*

**Stage 2 — Plant.** A Kotlin plant built from the variant equations pinned in
[inherited/equations.jsonl](inherited/equations.jsonl) (dual-channel Wilinska absorption, alternate renal/flux
and gut shapes, interstitial delay), pre-committed cohort and seeds before tuning. Note that this plant is
only *partially* independent because it remains in the Hovorka model family; `simglucose` runs out of process
in a manual/nightly cross-check (never vendored) to test genuine structural mismatch, and `ReplayBG` stays
external only. The harness owns pump quantisation in every case.
*Gate: on the pre-committed cohort and seeds, oref1 lands within a documented calibration band of its
published behaviour (TBR `< 4%`, TIR near 65–75% announced, with qualitative cross-check against simglucose).
If it does not, the plant is wrong, not oref1.*

**Stage 3 — Controller, offline.** Predictor from the confirmed Hovorka equations; estimator, cost, target
trajectory, and bounded adaptation from the 2004 publication's numbers as a starting point, each justified
independently. Must explicitly resolve:
- body weight (`BW`) sourcing and bounded TDD initialization (accounting for `TddCalculator` closed-loop
  feedback and FSCA `ET4929`'s 24–72 h risk on overestimated TDD);
- insulin formulation mapping from `ICfg` (DIA, peak, concentration for Fiasp/Lyumjev vs 2004 Lispro) and
  5-min interstitial CGM lag;
- continuous MPC trajectory → AAPS `(30-min TBR, discrete SMB)` actuation mapping and smooth/move-blocked
  5-min solver design;
- single glucose conversion factor (`Constants.MMOLL_TO_MGDL = 18.01559`) at the AAPS adapter boundary
  (superseding `SPEC.md`'s `18.0` and avoiding `NSTreatment.asMgdl()`'s `18`);
- everything the public record omits (learning gain, T1D prior covariance, window-selection rule, timescale
  separation, and safety layer).
Runs only in the harness.
*Gate: Tier 1 safety gates and Tier 2 paired comparison against oref1 pass on announced-meal scenarios.*

**Stage 4 — Safety supervisor and unannounced meals.** Joint TBR+SMB exposure bounds inside and outside the
optimiser, predicted-low suspension, input validity, and a bounded solver with an explicit non-convergence
fallback. Then unannounced-meal disturbance handling and infusion-set / occlusion failure detection (taking
the user out of the dosing loop removes the manual bolus cross-check; the iLet pivotal trial logged 214 vs 2
hyperglycaemia episodes, mostly set failures — noting an open-label device-related reporting asymmetry where
160 of 214 were coded trial-device-related, which has no counterpart in standard care).
*Gate: every Tier 1 safety property (including occlusion detection) holds; Tier 2 paired comparison passes on
both announced and unannounced scenarios.*

**Stage 5 — AAPS plugin (implemented).** Implemented as `:plus:closedloop`, a plain Android `plus/` library
wrapping the pure JVM core and using the seven upstream seams in
[research/aaps-integration-surface.md](research/aaps-integration-surface.md); see
[stage5-plugin.md](stage5-plugin.md). Max IOB, LGS, SMB permission, joint TBR+SMB exposure bounds,
`tempBasalFallback`, and non-finite rejection are all enforced inside the plugin because shared code does not
enforce them. Happy-path loop wiring and Android timing are verified on an emulator against
`VirtualPumpPlugin` (`LoopTest`); composed delivery failure paths are verified against a fault-injectable
emulated pump (`PumpEmulatorControl` / DanaRS emulator rig), because `VirtualPumpPlugin` has no failure modes.
*Gate: happy-path wiring passes on `VirtualPumpPlugin` and all composed delivery failure paths pass on a
fault-injectable pump emulator.*

**Stage 6 — Shadow, then supervised (implemented).** Shadow mode runs out-of-band alongside oref1 on the
maintainer's phone with a bounded timeout and its own dedicated file/log store — **never writing to `apsResults`,
`LoopPlugin.lastRun`, or `devicestatus`** (because `IsfForCarbs` reads all `apsResults` rows regardless of
algorithm, so a shadow row with `variable_sens = null` silently alters live COB and Bolus Wizard ISF). See
[stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md) for the log schema, report CLI, rollback
procedure, and supervised transition protocol. Decisions are compared on live data for weeks. A backup-and-purge
rollback procedure is implemented and tested because `Converters.toAlgorithm` decodes with `valueOf` and older
or stock AAPS builds will crash reading unknown enum rows. Only after shadow review and rollback verification:
supervised live use with carbs announced, and only then without.
*Gate: the maintainer's judgement on shadow divergence they have read, plus a verified database rollback path.*

Stages 0–2 are independent of which controller we build and are worth doing whatever the algorithm turns out
to be. Stage 3 is where the Hovorka decision becomes expensive to reverse.

## Hazards found while researching

Carried here so the plan does not lose them:

- **A non-finite rate becomes the maximum dose.** Shared constraint code clamps a NaN rate to max basal and a
  NaN SMB to max bolus (`ConstraintObject.kt`). Our plugin must reject non-finite values itself.
- **Max IOB, low-glucose suspend, joint TBR+SMB exposure, and the SMB permission are enforced only inside the
  APS plugin.** A plugin that does not read them doses in LGS mode and with SMB switched off.
- **An unrecognised algorithm identity that sets `eventualBG` aborts the run before the pump.** This is
  deliberate, unit-tested fail-closed behaviour in `APSResultExtension.kt` (`APSResultExtensionTest.kt`), not
  an upstream bug; result serialization is a prerequisite for dosing.
- **No fresh glucose means the APS is not called at all** (`PostCalculationRunner.kt:107`), so the APS gets
  no chance to cancel a high temp basal that is already running.
- **Writing a new `Algorithm` row to `apsResults` affects live `IsfForCarbs` and blocks naive rollback to
  older builds** (`IsfForCarbs.kt:38`, `Converters.kt:129`).
- The NaN-clamping behaviour and stale-glucose non-invocation look like upstream safety concerns rather than
  our bugs. Per AGENTS.md they go to the maintainer with their evidence, and upstream code stays as it is
  until they decide.

## Decided

- **The targets are aims, not gates.** 70% without carb entry and 80% with it stay as what the work is
  aiming at. Engineering progresses on Tier 1 safety gates and Tier 2 paired comparison against oref1.
- **Both announcement modes are first class.** Full carb entry is what AAPS offers and what the maintainer
  runs, so announced meals are the primary mode and carry the hard bar. Fully closed loop is the goal and
  must be supported, accepting that it will measure worse than announced mode; CamAPS Liberty shows it can
  ship. AAPS already reconciles entered carbs against observed response, through autosens and the
  unannounced-meal path, and that machinery is a starting point rather than something to rebuild.
- **`:plus:closedloop:sim` stays JVM-only (`jvm()`).** The offline test harness does not declare iOS targets,
  keeping `ios/shell` untouched and `settings.gradle` as the sole upstream edit in Stage 0.
- **The Stage 5 plugin is a plain Android library.** `:plus:closedloop` wraps the pure JVM core and needs only the
  seven seams in [research/aaps-integration-surface.md §7](research/aaps-integration-surface.md).

## Resolved and open questions

Resolved by Stage 3 ([stage3-controller.md](stage3-controller.md)):

- **Carb entry** enters as causal announced-carb feed-forward plus a bounded EKF disturbance `F_c` that
  reconciles counting errors, gut mismatch, and unannounced meals within the same controller.
- **Body weight and initial TDD** come from explicit body weight (75 kg adapter fallback, clamped 10–300 kg)
  and bounded TDD against profile-implied TDD and closed-loop feedback (`FSCA ET4929` guard).

Remaining open question:

- **Whether the glucose target band widens** while unannounced-meal behaviour is immature, trading time in
  range for time below range. Supervised rollout in [stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md)
  gates when unannounced meals are enabled.
