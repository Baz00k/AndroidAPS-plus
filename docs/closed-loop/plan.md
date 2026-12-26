# Closed-loop controller: the plan

The third AAPS+ goal: an insulin-only closed-loop algorithm in the style of the Cambridge controller
(Hovorka MPC, the algorithm in CamAPS FX), as its own APS plugin, with a harness that verifies it on
simulations and on real data.

Research behind this plan is in [research/](research/); the specification inherited from the legacy fork is
in [inherited/SPEC.md](inherited/SPEC.md). Findings below carry a pointer rather than a restatement.

## What the evidence says about the stated targets

The targets asked for are ≥70% time in range (3.9–10.0 mmol/L) with no carb entry, and ≥80% with carb entry.
Measured against the published record ([research/hovorka-and-camaps.md §4](research/hovorka-and-camaps.md)),
as group means from trials:

- **80% with carb entry is above every published AID system.** Best published means: MiniMed 780G 73.4%,
  CamAPS FX 71.6% (very young children) and 65% (APCam11), oref1 hybrid 69%, Omnipod 5 67.5%, Control-IQ
  67.0%, iLet 65%. 80% maps to HbA1c ≈ 6.5% on the ATTD scale.
- **70% without carb entry is not demonstrated anywhere.** Every Cambridge fully-closed-loop result in type 1
  diabetes is 45–50%. The one near-miss, CLOSE IT's fully-closed-loop arm at 66 ± 8%, ran *oref1* — the
  algorithm we would be replacing — in people already at 69–70% with announcement. Its finding is that
  dropping announcement cost them about 3 points, not that 66% is reachable from nothing.
- **The binding constraint looks physical.** Hovorka's own 2004 paper states over 90 minutes between
  subcutaneous delivery and peak action; fully-closed-loop type 1 adults spend a median 9.3% of time above
  16.7 mmol/L; both qualitative substudies record users complaining of slow postprandial response. A better
  estimator does not shorten insulin absorption.

Those are group means over unselected cohorts, and a single motivated user already running AAPS well can sit
above them — so the targets are not absurd as a personal outcome. They are unusable as an engineering gate:
we cannot tell from a TIR number whether the algorithm is good or the user's week was easy, and an absolute
TIR out of a simulator says almost nothing, because it is set mostly by the simulated patient.

## How we will know it works

Acceptance rests on comparison, not on an absolute number.

1. **Paired against oref1.** The in-tree Kotlin oref1 (`determine_basal`) runs on the identical plant,
   scenario and seed, and we compare per-scenario. Paired comparison cancels most of the plant's bias; an
   absolute in-silico TIR does not. The bar: no worse than oref1 on time in range, strictly no worse on time
   below range, on every scenario class.
2. **Safety properties as hard gates.** Every failure path in [inherited/SPEC.md](inherited/SPEC.md)'s
   verification checklist passes, including invalid and stale input with a high temp basal already running,
   partial and uncertain delivery, restart with lost estimator state, and solver timeout. These are pass/fail
   and no TIR result buys an exemption.
3. **TIR, time below range and CV reported, never used as the gate.** Measured per the 2019 ATTD consensus,
   on simulated cohorts and on replay, as description of behaviour.
4. **Replay states only what it can.** Replaying historical data answers "what would it have commanded";
   once it commands differently the recorded glucose no longer applies. Replay catches disagreement with
   oref1 and input-handling faults, and establishes nothing about outcome.

Passing all of this is not clinical validation, and the plan does not treat it as such.

## Stages

Each stage ends at a gate. Nothing reaches a pump before stage 5, and only the maintainer's own pump then.

**Stage 0 — Harness, before any controller exists.** A new multiplatform module with a `Plant` interface, a
scenario file format, an injected clock, a simulated pump sink that can fail, partially deliver and go
uncertain, seeded CGM noise and gaps, and the metrics. Its first and only customer is oref1: the harness has
to reproduce oref1's recorded decisions before it is allowed to judge anything new. Reuses the recorded-cycle
fixtures, `ReplayApsResultsTest`, Autotune's golden-file pattern, the YpsoPump rig's virtual time and the
pump emulator's fault vocabulary ([research/harness-options.md](research/harness-options.md)).
*Gate: oref1's recorded cycles replay identically, and the fault scenarios produce the documented outcomes.*

**Stage 1 — Real data in.** Readers for a Nightscout export and an AAPS database export (the JVM can already
open a real database), plus one public dataset for breadth. Separately, and as its own pull request: APS
result export has no call site any more, so the recorded-cycle corpus cannot grow — 85 cycles over five days,
every one with zero carbs. Restoring it is a production change and does not ride along with harness work.
*Gate: a week of the maintainer's own history replays end to end, with the gaps in it named.*

**Stage 2 — Plant.** A plant deliberately structured differently from the controller's model, built from the
variant equations already pinned in `equations.jsonl`, because a Hovorka plant driving a Hovorka controller
cannot show model mismatch. simglucose out of process as a nightly cross-check, never vendored; ReplayBG
external only. The harness owns pump quantisation in every case.
*Gate: oref1 on the plant lands near its published behaviour. If it does not, the plant is wrong, not oref1.*

**Stage 3 — Controller, offline.** Predictor from the confirmed Hovorka equations; estimator, cost, target
trajectory and bounded adaptation from the 2004 publication's numbers as a starting point, each justified
independently. Everything the public record omits — the learning gain, the priors, the window-selection rule
and the whole safety layer, which Hovorka explicitly placed out of scope and nobody has described since — is
ours to design and to test. Runs only in the harness.
*Gate: paired comparison against oref1 passes on announced-meal scenarios.*

**Stage 4 — Safety supervisor and unannounced meals.** Exposure bounds with an explicit domain and window,
predicted-low suspension, input validity, a bounded solver with an explicit unusable-result path. Then the
unannounced-meal behaviour, which is the part no source describes. Set failure and occlusion detection
belongs here: taking the user out of the dosing loop takes them out of the detection loop, and the iLet trial
logged 214 hyperglycaemia episodes against 2 in controls, mostly infusion-set failures.
*Gate: every safety property holds; paired comparison passes without carb entry.*

**Stage 5 — AAPS plugin.** Its own module, the seven upstream seams found in
[research/aaps-integration-surface.md](research/aaps-integration-surface.md) and no others, max IOB, LGS,
SMB permission and the temp-basal fallback read and honoured inside the plugin because nothing outside
enforces them, non-finite values rejected on our side, and its own algorithm identity and result
serialization. Verified on an emulator against the virtual pump.
*Gate: the composed failure paths behave as documented, on an emulator.*

**Stage 6 — Shadow, then supervised.** The plugin computes and records on the maintainer's phone while oref1
still drives the loop; decisions are compared on live data for weeks. Then supervised live use with carbs
announced, and only then without.
*Gate: the maintainer's judgement, on shadow divergence they have read.*

Stages 0–2 are independent of which controller we build and are worth doing whatever the algorithm turns out
to be. Stage 3 is where the Hovorka decision becomes expensive to reverse.

## Hazards found while researching

Carried here so the plan does not lose them:

- **A non-finite rate becomes the maximum dose.** Shared constraint code clamps a NaN rate to max basal and a
  NaN SMB to max bolus. Our plugin must reject non-finite values itself.
- **Max IOB, low-glucose suspend and the SMB permission are enforced only inside the APS plugin.** A plugin
  that does not read them doses in LGS mode and with SMB switched off.
- **An unrecognised algorithm identity that sets `eventualBG` aborts the run before the pump.** The result
  serialization is not a finishing touch; dosing does not work without it.
- **No fresh glucose means the APS is not called at all**, so it cannot cancel a high temp basal that is
  already running.
- Items one, three and the let-run behaviour look like upstream defects rather than our bugs. Per AGENTS.md
  they go to the maintainer with their evidence, and upstream code stays as it is until they decide.

## Open decisions

- **What the targets become.** Proposal: keep 70% and 80% as the personal outcome we are aiming at, and gate
  engineering on the paired comparison and the safety properties above.
- **Meal announcement.** Full carb counting, a qualitative announcement ("usual / more / less", which is how
  the iLet reaches 65% on body weight alone, at about 3 announcements a day), or none. Staging through
  announced to unannounced is in the plan either way; the question is where it is allowed to stop.
- **Whether the glucose target band widens** while unannounced-meal behaviour is immature, trading time in
  range for time below range.
