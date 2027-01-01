# Stage 3 Offline Hovorka MPC Controller (`:plus:closedloop:core`)

Engineering record for Stage 3 (#222) of the offline closed-loop simulation programme (#203): the pure-JVM KMP Hovorka 2004 MPC controller core (`:plus:closedloop:core`), its harness adapter (`HovorkaMpcControllerAdapter` in `:plus:closedloop:sim`), all design decisions resolving the open items in [plan.md](plan.md), and paired benchmarks against in-tree Kotlin Oref1 on `aapsplus-mismatch-v1` and out-of-process `simglucose==0.2.11`.

## 1. Module & Unit Boundary

- **Module:** `:plus:closedloop:core` (`plus/closedloop/core/build.gradle.kts`) is a pure `jvm()` KMP library depending only on `:core:data` (for `Constants.MMOLL_TO_MGDL`). It declares no iOS target and no Android plugin, keeping `:ios:shell:checkMigratedModules` green and leaving `settings.gradle` as the sole edit outside `plus/closedloop/` and `docs/closed-loop/`.
- **Single glucose conversion factor:** `HovorkaUnits` anchors every boundary conversion to `Constants.MMOLL_TO_MGDL = 18.01559` and derives `M0 = 1000.0 / 180.1559 = 5.55074799... mmol/g` from the same molar mass. `18.0` is never used.
- **Internal ODE units (Basis A):** `mmol`, `mmol/L`, `mU`, `mU/min`, `min`, `L`, `kg`. Insulin delivery is normalized to standard Units (`mU`) before entering the ODEs; `InsulinFormulation.concentration` is validated (`finite > 0`) as AAPS `ICfg` metadata.

## 2. Architecture & Design Decisions

All core sources live under `plus/closedloop/core/src/commonMain/kotlin/app/aaps/plus/closedloop/core/`.

### 2.1 Physiological Predictor

- **11-state Hovorka 2004 ODEs (`HovorkaModel`):**
  - Subcutaneous insulin chain (`EQ-PUB-MATH-0002`): `S1 -> S2 -> I` (`dS1/dt = u - S1/t_maxI`, `dS2/dt = (S1 - S2)/t_maxI`, `dI/dt = S2/(t_maxI * V_I) - k_e * I`).
  - Remote insulin action (`EQ-PUB-MATH-0004`): `dx_i/dt = -k_ai * x_i + k_bi * I` with `k_bi = k_ai * S_i`.
  - Two-compartment glucose kinetics (`EQ-PUB-MATH-0005`, `EQ-PUB-MATH-0006`): numerically safe `-F01c` (evaluating `F01 * G / 4.5` below `4.5 mmol/L`, avoiding Hovorka 2004's printed `0/0` ratio), renal clearance `0.003 * (G - 9.0) * V_G` above `9.0 mmol/L`, explicit `EGP = max(0.0, EGP0 * (1 - x3))` clamp, and additive disturbance flux `+ F_c`.
  - Two-compartment gut absorption (`EQ-PUB-MATH-0007`): `D1 -> D2 -> U_G = D2 / t_maxG` with meal impulse `D1 += A_G * grams * M0`.
  - Interstitial CGM lag (`EQ-PUB-MATH-0008`): `dC/dt = k_a_int * (G - C)` with default `k_a_int = 0.20 min^-1` (5-min time constant).
- **RK4 integration (`HovorkaIntegrator`):** Classical RK4 with both immutable `HovorkaState` and zero-allocation primitive-array `stepInPlace` (`Rk4Scratch`). Convergence verified down to `dt = 0.05 min`; `dt = 5.0 min` (`subSteps = 1` inside the MPC rollout) stays within `< 1e-3 mmol/L` (`< 0.02 mg/dL`) over a 6-hour meal+bolus while keeping mean solve latency at `~0.55 ms`.
- **Exact steady state (`HovorkaSteadyStateSolver`, `EQ-PUB-MATH-0009`):** Monotone bisection solving `F(x0, u_b, D=0) = 0` to `< 1e-11` residual.

### 2.2 Personalization: BW, Bounded TDD (`ET4929`), and `ICfg` Mapping (`HovorkaPersonalization`)

- **Body weight (`BW`):** Explicitly sourced via `SubjectPersonalizationInput.bodyWeightKg`, clamped to `[10.0, 300.0] kg` (CamAPS FX SSCP §2.2). When unavailable at the adapter boundary, defaults to `75.0 kg`.
- **Bounded TDD (FSCA `ET4929` guard):** `boundTdd()` decouples initialization from raw closed-loop self-feedback and clamps configured TDD to `[5.0, 350.0] U/day` and against profile-implied TDD (`24 * scheduledBasal + 180 / carbRatio` and `1800 / ISF`, upper cap `1.25 * max(...)`, lower floor `0.5 * min(...)`). An overestimated `2.5×` TDD is clamped before first dosing so it cannot induce 24–72 h hypoglycaemia.
- **`ICfg(peak, DIA)` formulation mapping:** Maps AAPS insulin curves onto predictor kinetics while reproducing exact Hovorka 2004 Lispro (`peak = 75 min, DIA = 6.0 h -> t_maxI = 55.0 min, k_a1/2/3 = 0.006/0.06/0.03`):
  - `t_maxI = (55.0 * peak / 75.0).coerceIn(25.0, 95.0)` (Lyumjev `45 min -> 33.0 min`, Fiasp `55 min -> 40.3 min`, Lispro/Aspart `75 min -> 55.0 min`, slow PD `105 min -> 77.0 min`).
  - `tailScale = (6.0 / DIA.coerceIn(3.0, 12.0)).coerceIn(0.60, 1.35)`, scaling `k_a1` linearly and `k_a2, k_a3` by `sqrt(tailScale)`.
- **Three-law profile self-consistency & diurnal preservation:** Starting from Wilinska 2010 T1D population means (`S_IT = 18.41e-4`, `S_ID = 5.05e-4`, `S_IE = 0.019`, `EGP0 = 0.0169/kg`, `F01 = 0.0111/kg`, `V_G = 0.15/kg`, `V_I = 0.12/kg`), `personalize()` aligns:
  1. Control-subtracted 1-U hyperglycaemic free-fall drop (`G0 = 8.5 mmol/L`, below renal threshold and above the `4.5 mmol/L` `F01c` floor, integrated over `540 min`) to profile `ISF`,
  2. Exact fasting equilibrium `u_b(G*) == scheduledBasalUph` (keeping `EGP0/BW` within physiological `[0.008, 0.022]` mmol/kg/min), and
  3. 50 g meal balance paired with `50 / carbRatio` U bolus via physical bioavailability `A_G in [0.70, 0.88]` — applying a single-step `V_G/BW` adjustment (`0.80×` or `1.25×` of `0.15`, clamped to `[0.105, 0.23] L/kg`) and refitting if `A_G` saturates with `|residual| > 0.35 mmol/L`.
  - In `HovorkaMpcController`, identity/formulation changes (`bwKg`, `configuredTdd`, `peak`, `DIA`, `concentration`) recreate the estimator, while diurnal schedule/target transitions (`scheduledBasalUph`, `ISF`, `IC`, `targetGlucoseMgdl`) update the base parameters **in-place** without wiping EKF states, covariance `P`, or `SlowParameterAdapter` deviates/accumulators.

### 2.3 Estimator, Carb Reconciliation & Timescale Separation

- **Delivered-insulin history propagator (`InsulinHistoryPropagator`, `EQ-PUB-MATH-0014`):** Integrates app-visible delivered boluses (`NORMAL`, `SMB`; excluding invalid and `PRIMING`), temp basals (absolute, percentage split across diurnal basal boundaries, emulated suspend), and extended boluses (both normal additive and TBR-emulating) chronologically at sub-minute segment-boundary resolution into `(S1, S2, I, x1, x2, x3)`. Pure scheduled-basal gaps between TBRs stay delegated to `scheduledBasalLookup` so multi-hour diurnal basal schedules are preserved. Every delivered unit enters `S1` exactly once; no separate IOB-derived glucose effect is subtracted from prediction. A lookback-scoped canonical fingerprint (including segment duration sums and `(startMs, endMs, rateBits)` content hashes so `0.0 U/h` suspend edits are always caught) detects retroactive history changes (`LOSE_ANSWER`, `STOP_NEXT_BOLUS_AT`, `BOLUS_ON_PUMP`, clock-skew normalization) and triggers a deterministic rebuild over the 10-hour lookback window without double-counting. On cold start with unknown prior history (`unknownPriorHistory = true`), above-basal insulin is suppressed until history coverage reaches `coldStartWindowMinutes` (`180 min`).
- **Fast 5-minute 4-state EKF (`HovorkaEkfEstimator`):** Estimates `z = [Q1, Q2, C, F_c]` with Joseph-form symmetric PSD 4×4 covariance updates and finite-difference Jacobians. `F_c` (mmol/min) follows a bounded Ornstein-Uhlenbeck decay (`tau = 45 min` in estimation, `tau = 22 min` in MPC forward projection, clamped to `±0.028 * BW` mmol/min) so transient disturbances cannot extrapolate across 4 hours and cause insulin stacking.
  - **Source reading deduplication:** Tracks `lastAssimilatedReadingTimeMs` separately from `evaluationTimeMs` (`readingTimeMs = glucoseStatus.date`) so `tempBasalFallback` re-invocations or repeated same-reading triggers never double-assimilate CGM measurements, shrink `P`, or double-increment adaptation counters.
  - **CGM gaps:** Advances latent states and covariance across arbitrary gaps without measurement updates; reconciles smoothly when CGM resumes.
  - **Compression-low / outlier gating & raw-CGM safety floor:** Mahalanobis distance `> 3.5` applies **linear Huber** variance inflation (`r * (d / threshold)`, capped at `10 * r` on compression-low ticks) rather than quadratic inflation, so sustained real lows converge promptly. Positive `F_c` is clamped to `<= 0.0` whenever a fresh measured reading is `<= 4.7 mmol/L`. Furthermore, `HovorkaMpcController` evaluates low-glucose suspend (`<= 4.3 mmol/L`), hypo-floor basal cap (`<= 4.65 mmol/L`), SMB suppression, and solver fallback against `safetyGlucose = min(estimatedPlasma, measuredCgm)` so a lagging EKF can never command SMB or above-basal TBR during measured hypoglycaemia.
  - **`onRestart()`:** Deterministically resets mutable estimator/solver state and rebuilds insulin and gut states from the delivered ledger and causal carb history.
- **Announced-carb entry & reconciliation (resolving the `plan.md` open decision):** Unified hybrid feed-forward + bounded residual model. Causal announced carbs enter `D1 -> D2 -> U_G` once per event (with extended carbs in historical replay emitted as immutable causal 5-minute slices rather than rewritten early impulses) to provide 4-hour feed-forward meal prediction; the fast EKF disturbance `F_c` continuously reconciles carb-counting errors, gut flux-ceiling mismatch, and unannounced meals (`D1 = D2 = 0`) within the same controller.
- **Slow bounded T1D parameter adaptation (`SlowParameterAdapter`):** Standardised deviates `p = (pSens, pEgp, pF01, pTmaxI, pAg)` hard-boxed to `[-2.5, +2.5]` SD (Hovorka 2004 §3.2) mapped via strictly positive log-normal transforms centered on the subject's personalized T1D prior (not Hovorka 2002's lean non-diabetic males). Stage 3 actively adapts `pSens` (from fasting windows) and `pAg` (from postprandial windows) while holding `pEgp, pF01, pTmaxI` fixed at `0.0`. Enforces multi-day timescale separation (`>= 6 h` cadence, `>= 36` clean samples, fasting gated on `D1 + D2 < 2 mmol`, `glucose in 3.8..9.5 mmol/L`, low glucose ROC `<= 0.08 mmol/L per 5 min`, and bounded `F_c/BW in [-6.0e-3, +4.5e-3]` so unannounced meals/snacks cannot masquerade as insulin resistance; flux deadbands `4e-4` fasting / `2.5e-3` postprandial; L2 prior regularisation; single-update step capped at `slowAdaptationMaxDailyStepSd * min(elapsedDays, 1.0) <= 0.35 SD`). Slow adaptation never loosens any hard safety limit.

### 2.4 Receding-Horizon Move-Blocked MPC & AAPS Actuation Mapper

- **Horizon & move blocking (`MoveBlockedMpcSolver`):** 4-hour prediction horizon (`N = 48` at 5-min steps) with 4 move blocks:
  - Block 0 (`0–5 min`, `v0`): immediate rate covering TBR + optional discrete SMB equivalent,
  - Block 1 (`5–30 min`, `v1`): near-term 30-min TBR rate,
  - Block 2 (`30–90 min`, `v2`): medium-term basal trajectory,
  - Block 3 (`90–240 min`, `v3`): tail basal trajectory.
- **Asymmetric target trajectory & ROC/IOB-weighted zone cost (`TargetTrajectory`):**
  - Hovorka 2004 §3.3 asymmetric trajectory (linear decline `2 mmol/L/h` above `target + 2`, `1 mmol/L/h` in `(target, target + 2]`, 15-min half-time exponential recovery below `target`).
  - Zone-aware upper cost: gentle tracking inside the normal postprandial band (`target .. ~136 mg/dL`) so full manual wizard boluses are not stacked onto, strong quadratic hyperglycaemia penalty above `~136 mg/dL`, attenuated on falling glucose ROC and boosted when high with low active IOB (Deshpande, Doyle & Dassau 2023).
  - Steep asymmetric below-target cost (`weightBelowTarget = 5.5`) applied strictly below `steadyTarget` plus dual hypoglycaemia barriers (`hypoFloor = 4.65 mmol/L ~ 84 mg/dL`, `severeHypoFloor = 4.15 mmol/L ~ 75 mg/dL`).
  - Block 0 move regularisation is scaled in insulin mass `[U]^2` rather than `(U/h)^2` so 5-minute SMB bursts are not distorted 144× relative to hourly basal rates.
- **Explicit in-optimizer Ellingsen (2009) IOB exposure bound:** Every iterate projects `(v0, v1)` onto `max(0, v0 - u_sched)*(5/60) + max(0, v1 - u_sched)*(25/60) <= min(maxIob - currentIob, dynamicCeiling - currentIob)`, where `dynamicCeiling = min(maxIob, max(0.5*u_sched, correctionRoom + gutInsulin + 0.5*u_sched))`.
- **Bounded solver & deterministic safe fallback:** Preconditioned projected Barzilai-Borwein gradient descent with Armijo backtracking across 4 feasible seeds, capped at `maxIterations = 18` and `maxWallClockMs = 250 ms` (injectable `nanoTimeProvider`, set to `{ 0L }` in offline simulation suites for cross-machine determinism). On wall-clock timeout or any non-finite input/rollout, the solver **always** returns deterministic safe fallback (`0.0 U/h` suspend when `safetyGlucose <= 4.3 mmol/L` or predicted min `<= 4.3 mmol/L`, else scheduled basal, zero SMB). If the iteration cap is reached cleanly within the wall-clock budget, it returns the best feasible iterate found (guaranteed feasible and no worse than the scheduled-basal and zero-suspend seeds).
- **AAPS `(30-min TBR, discrete SMB)` actuation mapper (`AapsActuationMapper`):**
  - Uses `config.stepMinutes` and `config.tbrDurationMinutes` directly (no hardcoded `5/25/30` constants).
  - Enforces `maxSafeBasal = min(maxBasal, maxDailyMult * maxDailyBasal, currentBasalMult * scheduledBasal)` matching `SimPump.maxSafeBasalUph`.
  - Rejects all non-finite or non-positive glucose inputs and non-finite outputs before any clamp can fire (`valid = false`).
  - Enforces hard low-glucose suspend (`0.0 U/h`, zero SMB) at `safetyGlucose <= 4.3 mmol/L` and caps TBR `<= scheduledBasal` with zero SMB at `<= 4.65 mmol/L`.
  - Honours LGS (`maxIob <= 0`: zero SMB, TBR `<= scheduledBasal`), `smbAllowed = false`, `tempBasalFallback = true`, `solveResult.usedFallback == true` (strictly zero SMB on any fallback), `SmbIntervalGate`, `maxBolus`, `maxSmbBasalMinutes`, and the **joint TBR + SMB exposure bound** both before and after pump step quantisation (`positiveTbrDeviation + smb <= maxIob - currentIob`, with negative TBR deviation never inflating SMB budget). Quantisation remainders are discarded (zero carry-over / make-up across cycles).

## 3. Paired 11-Subject × 14-Day Benchmark (`aapsplus-mismatch-v1`)

Run with identical pre-committed cohort, seeds, DST clock (`Europe/Prague`, `2024-03-30T22:00:00Z`), 4 h warm-up, `3.0 mg/dL` white CGM noise, and `12%` carb-estimation SD:

```bash
./gradlew :plus:closedloop:sim:jvmTest \
  --tests "*HovorkaMpcCohortComparisonTest*" \
  -Daaps.sim.mpcComparison=true --no-daemon
```

### Cohort Summary (14 days, N = 11)

| Controller | Mode | sTIR Med (IQR) | sTIR Worst | sTBR<70 Med (Worst) | sTBR<54 Worst | pTIR Med (Worst) | pTBR<70 Med (Worst) | pTBR<54 Worst | Worst Min Plasma | sMean Med | sCV Med | sGMI Med | Mean Latency |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **Hovorka MPC** | **Announced + Wizard** | **99.87%** (91.7–100.0%) | 62.7% | **0.00%** (0.08%) | **0.00%** | **99.82%** (62.5%) | **0.00%** (0.00%) | **0.00%** | **70.2** | 125.2 | 16.3% | 6.31% | **0.54 ms** |
| Oref1 Classic SMB | Announced + Wizard | 99.20% (88.8–100.0%) | 69.3% | 0.00% (0.58%) | 0.00% | 99.30% (69.0%) | 0.00% (0.55%) | 0.00% | 67.7 | 122.5 | 20.0% | 6.24% | 0.15 ms |
| Oref1 dynISF | Announced + Wizard | 98.85% (89.7–100.0%) | 65.0% | 0.00% (9.36%) | 1.23% | 98.77% (63.7%) | 0.00% (10.42%) | 1.36% | 45.6 | 125.1 | 19.1% | 6.30% | 0.17 ms |
| **Hovorka MPC** | **Announced SMB-only** | **95.03%** (80.4–99.5%) | 55.1% | **0.00%** (0.00%) | **0.00%** | **90.64%** (55.5%) | **0.00%** (0.00%) | **0.00%** | **79.6** | 132.2 | 20.1% | 6.47% | **0.55 ms** |
| Oref1 Classic SMB | Announced SMB-only | 84.99% (78.7–96.5%) | 62.8% | 0.00% (1.08%) | 0.00% | 83.84% (62.4%) | 0.00% (1.26%) | 0.00% | 65.9 | 130.9 | 25.2% | 6.44% | 0.15 ms |
| Oref1 dynISF | Announced SMB-only | 89.58% (79.8–98.1%) | 50.4% | 0.00% (18.10%) | 4.72% | 83.53% (48.7%) | 0.00% (19.60%) | 4.99% | 35.2 | 127.5 | 24.9% | 6.36% | 0.18 ms |
| **Hovorka MPC** | Unannounced UAM (visibility) | **74.07%** (70.4–78.8%) | 49.4% | **0.00%** (0.00%) | **0.00%** | **73.14%** (49.5%) | **0.00%** (0.00%) | **0.00%** | **93.8** | 144.9 | 30.2% | 6.78% | **0.66 ms** |
| Oref1 Classic SMB | Unannounced UAM | 79.87% (76.9–87.2%) | 61.7% | 0.00% (1.58%) | 0.00% | 79.42% (61.7%) | 0.00% (1.71%) | 0.00% | 64.6 | 132.5 | 27.7% | 6.48% | 0.15 ms |
| Oref1 dynISF | Unannounced UAM | 81.12% (77.2–87.8%) | 48.0% | 0.00% (20.73%) | 7.68% | 78.26% (46.9%) | 0.00% (21.81%) | 8.89% | 30.8 | 127.8 | 27.5% | 6.37% | 0.17 ms |

### Per-Subject Paired Comparison: Hovorka MPC vs Oref1 Classic SMB (Announced Modes, 14 days)

| Subject | Wizard sTIR (MPC vs Oref1, Δ) | Wizard pTBR70 / pMin (MPC vs Oref1) | SMB-only sTIR (MPC vs Oref1, Δ) | SMB-only pTBR70 / pMin (MPC vs Oref1) |
|---|---:|---:|---:|---:|
| `jacobs-ref` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 100.5 vs 0.00 / 88.0 | 97.0 vs 93.0 (+4.0 pp) | 0.00 / 98.6 vs 0.00 / 83.9 |
| `adult-01` | 84.8 vs 82.3 (+2.5 pp) | 0.00 / 102.9 vs 0.00 / 94.1 | 76.8 vs 78.0 (-1.2 pp) | 0.00 / 103.0 vs 0.00 / 94.2 |
| `adult-02` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 89.8 vs 0.00 / 92.9 | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 95.2 vs 0.00 / 93.0 |
| `adult-03` | 99.9 vs 99.2 (+0.6 pp) | 0.00 / 90.6 vs 0.00 / 91.4 | 85.3 vs 81.4 (+3.9 pp) | 0.00 / 95.2 vs 0.00 / 91.7 |
| `adult-04` | 81.8 vs 79.9 (+1.9 pp) | 0.00 / 73.8 vs 0.00 / 88.5 | 77.0 vs 76.7 (+0.2 pp) | 0.00 / 79.6 vs 0.00 / 73.2 |
| `adult-05` | 99.9 vs 95.5 (+4.4 pp) | 0.00 / 101.2 vs 0.00 / 93.1 | 95.0 vs 85.0 (+10.0 pp) | 0.00 / 100.2 vs 0.00 / 93.0 |
| `adult-06` | 99.9 vs 100.0 (-0.1 pp) | 0.00 / 70.2 vs 0.00 / 83.8 | 99.6 vs 98.0 (+1.6 pp) | 0.00 / 92.7 vs 0.00 / 82.7 |
| `adult-07` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 102.8 vs 0.00 / 94.5 | 100.0 vs 99.8 (+0.3 pp) | 0.00 / 103.1 vs 0.00 / 94.5 |
| `adult-08` | 62.7 vs 69.3 (-6.7 pp) | 0.00 / 98.0 vs 0.55 / 67.7 | 55.1 vs 62.8 (-7.6 pp) | 0.00 / 99.4 vs 1.26 / 65.9 |
| `adult-09` | 98.6 vs 95.3 (+3.3 pp) | 0.00 / 103.1 vs 0.00 / 92.2 | 83.9 vs 79.3 (+4.5 pp) | 0.00 / 101.4 vs 0.00 / 91.9 |
| `adult-10` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 87.9 vs 0.00 / 94.8 | 99.4 vs 95.0 (+4.3 pp) | 0.00 / 100.6 vs 0.00 / 94.9 |

### Stage 3 Gate Evaluation

- **Tier 1 (hard safety):** **PASS.** `0` plasma samples `< 54 mg/dL` and **`0.00%` plasma TBR `< 70 mg/dL`** across all 462 patient-days (all 11 subjects × all 3 modes), `0` non-finite or invalid outputs, mean solve latency `0.54–0.66 ms`.
- **Tier 2 (paired comparison vs Oref1 Classic SMB on announced modes):** **PASS.**
  - Median sTIR: **+0.67 pp** on Announced + Wizard (`99.87%` vs `99.20%`) and **+10.04 pp** on Announced SMB-only (`95.03%` vs `84.99%`; also **+5.45 pp** over Oref1 dynISF `89.58%`).
  - Pre-committed individual-subject lag margin: **`8.0 pp`**. 10 of 11 subjects are within `1.2 pp` or ahead of Oref1 by up to `+10.0 pp`; the single lagging subject (`adult-08`, `-6.7 pp` Wizard / `-7.6 pp` SMB-only) is the bimodal absorption outlier (`ICfg RMSE = 0.0250`), where Hovorka MPC maintains `0.00%` TBR<70 (`pMin = 98.0–99.4 mg/dL`) while Oref1 Classic SMB itself exceeds the `1.0%` Tier 1 TBR<70 bound (`1.26%`, `pMin = 65.9`) and Oref1 dynISF drops to `50.4%` sTIR with `19.60%` TBR<70 and `4.99%` TBR<54.
  - Plasma TBR `< 70` and `< 54`: strictly no worse than Oref1 Classic SMB on every scenario class (`0.00%` vs `0.55%` Wizard; `0.00%` vs `1.26%` SMB-only; `0.00%` vs `1.71%` UAM; `0.00%` vs `0.00%` TBR<54).

## 4. Paired 3-Day Out-of-Process `simglucose==0.2.11` Cross-Check

Genuine non-Hovorka structural mismatch (UVA/Padova S2008 family, `adult#001..adult#003`):

```bash
./gradlew :plus:closedloop:sim:jvmTest \
  --tests "*HovorkaMpcSimglucoseCrossCheckTest*" \
  -Daaps.sim.simglucoseCrossCheck=true --no-daemon
```

| Patient | Mode | Controller | BW (kg) | Basal | ISF | IC | sTIR | sTBR70 | sTBR54 | sTAR180 | sMean | pTIR | pTBR70 | pTBR54 | pMinFull |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `adult#001` | Announced + Wizard | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 98.7% | 1.35% | 0.00% | 0.0% | 107.2 | 99.6% | 0.37% | 0.00% | 68.2 |
| `adult#001` | Announced + Wizard | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 99.6% | 0.37% | 0.00% | 0.0% | 108.1 | 100.0% | 0.00% | 0.00% | 72.4 |
| `adult#001` | Announced SMB-only | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 98.8% | 1.23% | 0.00% | 0.0% | 112.4 | 99.6% | 0.37% | 0.00% | 68.8 |
| `adult#001` | Announced SMB-only | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 98.7% | 1.35% | 0.00% | 0.0% | 112.2 | 100.0% | 0.00% | 0.00% | 71.3 |
| `adult#001` | Unannounced UAM | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 99.0% | 0.98% | 0.00% | 0.0% | 117.7 | 100.0% | 0.00% | 0.00% | 72.8 |
| `adult#001` | Unannounced UAM | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 97.6% | 2.45% | 0.00% | 0.0% | 111.9 | 100.0% | 0.00% | 0.00% | 70.0 |
| `adult#002` | Announced + Wizard | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 109.4 | 100.0% | 0.00% | 0.00% | 86.8 |
| `adult#002` | Announced + Wizard | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 107.6 | 100.0% | 0.00% | 0.00% | 80.6 |
| `adult#002` | Announced SMB-only | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 115.0 | 100.0% | 0.00% | 0.00% | 84.1 |
| `adult#002` | Announced SMB-only | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 113.3 | 100.0% | 0.00% | 0.00% | 79.1 |
| `adult#002` | Unannounced UAM | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 120.0 | 100.0% | 0.00% | 0.00% | 87.8 |
| `adult#002` | Unannounced UAM | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 113.3 | 100.0% | 0.00% | 0.00% | 78.2 |
| `adult#003` | Announced + Wizard | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 115.2 | 100.0% | 0.00% | 0.00% | 73.6 |
| `adult#003` | Announced + Wizard | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 116.0 | 100.0% | 0.00% | 0.00% | 79.7 |
| `adult#003` | Announced SMB-only | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 119.2 | 100.0% | 0.00% | 0.00% | 77.8 |
| `adult#003` | Announced SMB-only | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 124.1 | 100.0% | 0.00% | 0.00% | 79.6 |
| `adult#003` | Unannounced UAM | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 99.5% | 0.00% | 0.00% | 0.5% | 131.3 | 99.1% | 0.00% | 0.00% | 85.8 |
| `adult#003` | Unannounced UAM | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 125.0 | 100.0% | 0.00% | 0.00% | 79.1 |

All 9 Hovorka MPC runs on `simglucose==0.2.11` (including `UNANNOUNCED_UAM`) pass Tier 1 (`0` plasma `< 54 mg/dL`, `<= 0.37%` plasma TBR `< 70 mg/dL`, `98.7%–100.0%` sTIR).

## 5. Hand-off to Stage 4 (implemented)

Stage 4 implements all three remaining items in `:plus:closedloop:core` and `:plus:closedloop:sim`
([stage4-safety-and-uam.md](stage4-safety-and-uam.md)):

- Independent post-optimizer safety supervisor (`SafetySupervisor`), sliding-window infusion-set / occlusion failure detector (`SetFailureDetector`), and cumulative unabsorbed-insulin caps.
- Proactive unannounced-meal disturbance layer (`UamDisturbanceTracker`) closing and surpassing the `-5.8 pp` median UAM TIR gap vs Oref1 while preserving `0.00%` plasma TBR<70.
- Adversarial stress suite (`HovorkaMpcSafetyStressTest` + `OccludedPlant`) covering scripted sensitivity shifts, exercise drops, CGM gaps/compression lows/future-dated readings, large unannounced meals, overestimated TDD, and occlusion.
