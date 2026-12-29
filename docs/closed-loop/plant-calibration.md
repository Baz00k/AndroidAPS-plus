# Stage 2 Plant & Calibration (`aapsplus-mismatch-v1`)

Engineering record for the Stage 2 structurally mismatched physiological patient plant in `:plus:closedloop:sim`, its pre-committed virtual cohort, open-loop profile derivation, Oref1 calibration against the in-tree Kotlin algorithm (`DetermineBasalSMB`), and out-of-process `simglucose` cross-check.

## 1. Model Equations & Structural Mismatch Axis

`WilinskaMismatchPlant` (`id = "aapsplus-mismatch-v1"`, `plus/closedloop/sim/src/commonMain/kotlin/app/aaps/plus/closedloop/sim/plant/mismatch/`) implements the 12-state variant system pinned in [inherited/equations.jsonl](inherited/equations.jsonl), deliberately diverging from the 2004 two-compartment Hovorka predictor implemented in Stage 3 ([stage3-controller.md](stage3-controller.md)):

| Submodel | Ledger ID | Implemented Equations (Basis A units) | Structural Difference vs 2004 Predictor |
|---|---|---|---|
| s.c. insulin absorption | `EQ-PUB-MATH-0003` | `dQ1a/dt = K*iota - k_ia1*Q1a - V_maxLD*Q1a/(k_mLD + Q1a)`<br>`dQ1b/dt = (1-K)*iota - k_ia2*Q1b - V_maxLD*Q1b/(k_mLD + Q1b)`<br>`dQ2i/dt = k_ia1*Q1a - k_ia1*Q2i`<br>`dQ3/dt = k_ia1*Q2i + k_ia2*Q1b - k_e*Q3`; `I = Q3 / V_I` | Dual-channel (slow + fast) absorption with saturating Michaelis-Menten local degradation instead of linear 2-compartment chain (`S1 -> S2 -> I`). |
| Remote insulin action | `EQ-PUB-MATH-0004` | `dx_i/dt = k_ai * (-x_i + S_i * s * I)` for `i in {1,2,3}` (`S_IT, S_ID, S_IE`) | Includes exogenous sensitivity shift factor `s` from `PlantEvent.SensitivityShift`. |
| Glucose kinetics & EGP | `EQ-PUB-MATH-0005` | `dQ1/dt = -F01c - F_R - x1*Q1 + k12*Q2 + EGP + U_G`<br>`dQ2/dt = x1*Q1 - (k12 + x2)*Q2`; `G = Q1 / V_G`<br>`EGP = max(0, EGP0 * (1 - x3))` | Includes `EGP >= 0` clamp; parameter validation enforces `EGP0/BW in [0.005, 0.04]` mmol/(kg min), explicitly rejecting Pompa's dropped-zero misprint `0.161 * BW` (`CLM-PUB-MATH-0017`). |
| Non-insulin flux & renal | `EQ-PUB-MATH-0006` | `F01c = (F01 / 0.85) * G / (G + 1.0)`<br>`F_R = R_cl * (G - R_thr) * V_G` if `G >= R_thr` else `0` | Smooth hyperbolic `F01c` and subject-specific `(R_thr, R_cl >= 0)` instead of piecewise-linear `G/4.5` and fixed `(9.0, 0.003)`. |
| Gut carbohydrate absorption | `EQ-PUB-MATH-0007` | Meal impulse `D1 += A_G * grams * M0`; `dD1/dt = -D1/t_maxG`<br>`U_G_raw = D2/t_maxG`; `U_G_max = U_Gceil * BW`<br>`t_eff = if (U_G_raw > U_G_max) D2/U_G_max else t_maxG`<br>`U_G = D2/t_eff`; `dD2/dt = D1/t_maxG - U_G` | Wilinska 2010 mass-conserving appearance ceiling `U_Gceil * BW` instead of uncapped linear chain. |
| Interstitial glucose | `EQ-PUB-MATH-0008` | `dC/dt = k_a_int * (G - C)` | Explicit first-order plasma-to-interstitial lag fed to `SimSensor`, separated from ground-truth plasma `G` recorded in `plasmaValues`. |
| Steady state & screen | `EQ-PUB-MATH-0009` | Exact nonlinear root finder for `(x0, u_b)` at `G*` including Michaelis-Menten local degradation; feasibility screen `G_ss(0) > 300 mg/dL` and `G_ss(15 U/h) < 100 mg/dL` | Solves exact closed-form channel quadratics + monotone bisection to `< 1e-12` residual. |

## 2. Unit Boundary (`EQ-PUB-MATH-0001`)

All internal ODE states use canonical Basis A units (`mmol`, `mmol/L`, `mU`, `mU/min`, `min`, `L`, `kg`). Conversions happen strictly at the `MismatchUnits` boundary:

- Glucose concentration: `Constants.MMOLL_TO_MGDL = 18.01559 mg/dL per mmol/L` (single AAPS conversion factor, anhydrous D-glucose molar mass `M_wG = 180.1559 g/mol`).
- Carbohydrate conversion: `M0 = 1000 / 180.1559 = 5.55074799... mmol/g`, consistent with `18.01559` so `1 g` glucose in `1 L` equals exactly `100.0 mg/dL`. Differs by `0.087%` from `EQ-PUB-MATH-0001`'s rounded `18.0` / `5.55556` pair; the two conventions are never mixed.
- Insulin delivery: basal `iota [mU/min] = rate [U/h] * 1000 / 60`; bolus impulse `units * 1000 mU` split `K` into `Q1a` and `1 - K` into `Q1b`.

## 3. Integrator Choice & Step-Size Convergence

`WilinskaMismatchPlant` integrates each 1-minute step with sub-stepped classical RK4 (`DEFAULT_SUB_STEPS_PER_MINUTE = 5`, `dt = 0.2 min`). With maximum physiological rate constants `< 0.5 min^-1`, `dt * |lambda_max| < 0.1` sits well inside RK4's stability region. Any numerical underflow in `[-1e-9, 0)` is clamped to `0.0`; any state `< -1e-9` or non-finite fails fast.

Measured max absolute error over a 12-hour `jacobs-ref` run with two bolused meals (`75 g / 6.5 U`, `55 g / 4.0 U`) and a 60-minute `2.5x` temp basal, relative to a 50-sub-step (`dt = 0.02 min`) reference:

| Sub-steps / min | `dt` (min) | Max Plasma Error (mg/dL) | Max Interstitial Error (mg/dL) |
|---:|---:|---:|---:|
| 1 | 1.00 | `1.02e-3` | `4.74e-4` |
| 2 | 0.50 | `2.06e-4` | `9.51e-5` |
| **5 (default)** | **0.20** | **`2.40e-5`** | **`1.23e-5`** |
| 10 | 0.10 | `7.94e-6` | `3.91e-6` |

## 4. Pre-Committed Virtual Cohort & Prior Truncations

`MismatchCohort` commits 11 adult subjects before any controller evaluation:

- `jacobs-ref`: Published Paoletti/Jacobs reference subject (`SRC-PUB-MATH-0009` Table 2, `BW = 75 kg`, `k_a_int = 0.025 min^-1`).
- `adult-01`..`adult-10`: First 10 feasible draws from fixed `COHORT_SEED = 20260206L` using documented priors in `equations.jsonl`:
  - `exp(x) ~ N(...)` in Wilinska 2010 Table 2 (`V_G/BW`, `1/t_maxG`, `k_a_int`) is read as `ln(x) ~ N(...)` per [research/hovorka-and-camaps.md §2.1](research/hovorka-and-camaps.md).
  - Renal clearance `R_cl ~ N(0.01, 0.025^2)` (which has 34% negative mass, `CLM-PUB-MATH-REVIEW-0010`) is resampled until `R_cl in [0.001, 0.035] min^-1`.
  - Bioavailability `A_G` is sampled from `U(0.70, 1.00)` (capped at 100% physical conservation vs Wilinska Table 2's printed `70–120%`).
  - Sensitivities `(S_IT, S_ID, S_IE)` are correlated lognormal (`r = 0.65`, log-SD `0.32`) centered on Wilinska 2010 Table 1 T1D population means (`18.41e-4`, `5.05e-4`, `0.019`).
  - Dual-channel absorption `(k_ia1, k_ia2)` spans Jacobs (`0.0113, 0.0197`) through rapid-acting aspart variability (log-SD `0.22`, `SRC-PUB-MATH-0020`).
  - Interstitial rate `k_a_int` is truncated to `[0.04, 0.25] min^-1` (physiological 4–25 min sensor lag).
  - Candidates are screened solely on the Paoletti/Jacobs feasibility screen (`G_ss(0) > 300`, `G_ss(15) < 100`), fasting basal in `[0.25, 2.8] U/h`, and raw unclamped adult AAPS `HardLimits` — never on controller performance.

## 5. Open-Loop Profile Derivation (`MismatchProfileDeriver`)

Every subject's `ProfileConfig` is derived purely from four open-loop plant experiments (zero controller involvement):

1. **Fasting basal `u_b`**: Exact steady-state basal at target midpoint `105.0 mg/dL` (`5.83 mmol/L`), rounded to `0.05 U/h` pump step.
2. **Euglycaemic clamp (1.0 U bolus at `G* = 105.0 mg/dL`, 12 h) for insulin PD shape**: Holds `Q1 = Q1*` constant and integrates glucose infusion rate `GIR(t)` to measure undistorted insulin pharmacodynamics (`EmpPeak`, `T90`) and least-squares fit of AAPS's exponential `ICfg(peak, DIA)` curve over adult `HardLimits` (`peak in 35..120 min`, `DIA in 5.0..9.0 h`), avoiding the `u_b(G0)` rebound truncation that artificially compressed `FitDIA` to `5.0 h` under naive free-fall fitting.
3. **Control-subtracted free-fall bolus (1.0 U vs 0.0 U holding fasting `u_b(105)`, 10 h) for ISF**: Starts two identical plants from `G0 = min(180, max(120, R_thr_mgdl - 2))` below renal threshold, holds both at the subject's true fasting basal `u_b(105)`, delivers `1.0 U` to the treated trajectory, and takes `ISF = max_t (BG_0U(t) - BG_1U(t))`.
   - *Clamp vs free-fall ISF comparison:* Dividing the euglycaemic-clamp glucose integral by `V_G` (`integral(GIR) / V_G`) ignores `Q2` equilibration and glucose-effectiveness damping (`F01c(G)` + `x1 * V_G * G` decline as `G` falls), overestimating achievable free-fall glucose drop by **1.40×–2.45×** (median **1.88×**). Using clamp ISF biased Classic SMB `+11..+24 mg/dL` high (median mean `133.7 / 141.7 / 151.7 mg/dL` across Wizard / SMB-only / UAM with artificial `0.00%` TBR on every subject). Keeping the euglycaemic clamp strictly for `(FitPeak, FitDIA)` while deriving `ISF` from the control-subtracted free-fall bolus removes both biases.
4. **Meal balance (50 g CHO at `G* = 105.0 mg/dL`, 8 h)**: Bisects simultaneous meal bolus `B` (asserting valid bracketing) so `G(480 min) = G*`, yielding `IC = 50.0 / B`.
5. **TDD & safety bounds**: `TDD = 24 * u_b + 180 / IC`; `maxBasal`, `maxBolus`, `maxIOB` capped within adult AAPS `HardLimits`.

| Subject | BW (kg) | `u_b` (U/h) | Sched (U/h) | ISF (Free-Fall) | ISF (Clamp) | Clamp/FF Ratio | IC | EmpPeak (m) | T90 (m) | FitPeak | FitDIA | IOB Fit RMSE | TDD (U) | `G_ss(0)` | `G_ss(15)` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `jacobs-ref` | 75.0 | 1.007 | 1.00 | 30.1 | 54.6 | 1.81× | 12.8 | 87 | 319 | 95 | 9.0 | 0.0080 | 38.2 | 304.1 | 0.0 |
| `adult-01` | 101.5 | 2.407 | 2.40 | 19.3 | 37.1 | 1.92× | 7.5 | 95 | 321 | 95 | 9.0 | 0.0137 | 81.8 | 423.5 | 0.0 |
| `adult-02` | 69.2 | 1.476 | 1.50 | 33.5 | 79.8 | 2.38× | 13.3 | 81 | 256 | 75 | 8.5 | 0.0116 | 49.0 | 338.2 | 0.0 |
| `adult-03` | 70.5 | 1.115 | 1.10 | 21.7 | 30.4 | 1.40× | 7.4 | 88 | 234 | 85 | 6.0 | 0.0094 | 51.1 | 321.2 | 0.0 |
| `adult-04` | 92.1 | 1.183 | 1.20 | 31.9 | 55.0 | 1.72× | 13.1 | 102 | 297 | 95 | 8.5 | 0.0086 | 42.1 | 436.9 | 0.0 |
| `adult-05` | 57.5 | 1.577 | 1.60 | 33.3 | 81.7 | 2.45× | 13.7 | 91 | 319 | 95 | 9.0 | 0.0131 | 51.0 | 340.2 | 0.0 |
| `adult-06` | 81.9 | 2.178 | 2.20 | 13.9 | 26.2 | 1.88× | 5.0 | 72 | 209 | 70 | 5.5 | 0.0095 | 88.3 | 473.8 | 0.0 |
| `adult-07` | 97.3 | 1.411 | 1.40 | 28.8 | 55.9 | 1.94× | 16.9 | 106 | 354 | 110 | 9.0 | 0.0153 | 44.5 | 799.4 | 0.0 |
| `adult-08` | 58.0 | 0.753 | 0.75 | 44.0 | 89.3 | 2.03× | 11.4 | 59 | 360 | 105 | 9.0 | 0.0250 | 33.9 | 375.5 | 0.0 |
| `adult-09` | 89.4 | 1.249 | 1.25 | 25.4 | 44.7 | 1.76× | 8.5 | 87 | 294 | 90 | 8.5 | 0.0062 | 51.1 | 436.1 | 0.0 |
| `adult-10` | 81.3 | 1.623 | 1.60 | 30.4 | 55.3 | 1.82× | 9.7 | 75 | 205 | 75 | 5.0 | 0.0083 | 57.5 | 307.1 | 0.0 |

*Irreducible curve-fit mismatch:* Five subjects (`jacobs-ref`, `adult-01`, `adult-05`, `adult-07`, `adult-08`) hit AAPS's `HardLimits.LIMIT_DIA` upper bound of `9.0 h` because the two-stage slow channel (`Q1a -> Q2i -> Q3`) plus `x1` transport (`1/k_a1 ~ 130-220 min`) produces a long action tail (`T90 = 319-360 min`). `adult-08` has the largest residual (`RMSE = 0.0250`) because its fast channel (`k_ia2 = 0.0258`, early EGP suppression `EmpPeak = 59 min`) combined with a very slow main channel (`k_ia1 = 0.0101`, `T90 = 360 min`) is bimodal and cannot be matched exactly by a single-exponential AAPS `ICfg` curve.

## 6. Full 11-Subject × 14-Day Oref1 Calibration

All runs use pre-committed seeds (`sensorNoise=4201`, `mealJitter=4202`, `deliveryFaults=4203`, `mealSizes=4200`, `carbEstimation=4204`), start `2024-03-30T22:00:00Z` in `Europe/Prague` (crossing spring DST), 4 h warm-up excluded from reported metrics (included in safety gates), `3.0 mg/dL` white Gaussian CGM noise (`SENSOR_NOISE_STD_MGDL = 3.0`, lighter than real-world ~8–10% MARD with autocorrelated drift), 3 daily meals (`40–55 g` breakfast, `55–75 g` lunch, `55–75 g` dinner → `150–205 g/day`, jitter ±20–25 min), `12%` Gaussian carb-estimation error (`CARB_ESTIMATION_ERROR_STD = 0.12`, tighter than real-world ~20–25% carb-counting error) on announced modes, strictly causal 1-minute manual meal bolus delivery (`maxBolusUnits`-capped like AAPS Bolus Wizard), strictly causal AAPS-faithful deviation-based `MealData` (`AapsMealDataTracker`, `min_5m_carbimpact = 8.0`), and in-tree Kotlin `DetermineBasalSMB`.

### Cohort Summary (14 days, N = 11)

| Controller | Mode | sTIR Median (IQR) | sTIR Worst | sTBR<70 Med (Worst) | sTBR<54 Worst | pTIR Med (Worst) | pTBR<70 Med (Worst) | pTBR<54 Worst | Worst Min Plasma (mg/dL) | sMean Med | sCV Med | sGMI Med |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Classic SMB | Announced + Wizard | **99.2%** (88.8–100.0%) | 69.3% | **0.00%** (0.58%) | 0.00% | 99.3% (69.0%) | **0.00%** (0.55%) | **0.00%** | 67.7 | 122.5 | 20.0% | 6.24% |
| Classic SMB | Announced SMB-only | **85.0%** (78.7–96.5%) | 62.8% | **0.00%** (1.08%) | 0.00% | 83.8% (62.4%) | **0.00%** (1.26%) | **0.00%** | 65.9 | 130.9 | 25.2% | 6.44% |
| Classic SMB | Unannounced UAM | **79.9%** (76.9–87.2%) | 61.7% | **0.00%** (1.58%) | 0.00% | 79.4% (61.7%) | **0.00%** (1.71%) | **0.00%** | 64.6 | 132.5 | 27.7% | 6.48% |
| dynISF | Announced + Wizard | **98.9%** (89.7–100.0%) | 65.0% | **0.00%** (9.36%) | 1.23% | 98.8% (63.7%) | **0.00%** (10.42%) | 1.36% | 45.6 | 125.1 | 19.1% | 6.30% |
| dynISF | Announced SMB-only | **89.6%** (79.8–98.1%) | 50.4% | **0.00%** (18.10%) | 4.72% | 83.5% (48.7%) | **0.00%** (19.60%) | 4.99% | 35.2 | 127.5 | 24.9% | 6.36% |
| dynISF | Unannounced UAM | **81.1%** (77.2–87.8%) | 48.0% | **0.00%** (20.73%) | 7.68% | 78.3% (46.9%) | **0.00%** (21.81%) | 8.89% | 30.8 | 127.8 | 27.5% | 6.37% |

### Per-Subject Results: Oref1 Classic SMB (14 days)

| Subject | Wizard sTIR / pTIR | Wizard pTBR70 / pTBR54 / pMin | SMB-only sTIR / pTIR | SMB-only pTBR70 / pTBR54 / pMin | UAM sTIR / pTIR | UAM pTBR70 / pTBR54 / pMin |
|---|---:|---:|---:|---:|---:|---:|
| `jacobs-ref` | 100.0 / 99.4 | 0.00 / 0.00 / 88.0 | 93.0 / 84.8 | 0.00 / 0.00 / 83.9 | 85.1 / 79.9 | 0.00 / 0.00 / 79.2 |
| `adult-01` | 82.3 / 81.5 | 0.00 / 0.00 / 94.1 | 78.0 / 77.5 | 0.00 / 0.00 / 94.2 | 76.1 / 76.1 | 0.00 / 0.00 / 93.4 |
| `adult-02` | 100.0 / 100.0 | 0.00 / 0.00 / 92.9 | 100.0 / 100.0 | 0.00 / 0.00 / 93.0 | 98.2 / 97.8 | 0.00 / 0.00 / 93.0 |
| `adult-03` | 99.2 / 99.3 | 0.00 / 0.00 / 91.4 | 81.4 / 81.4 | 0.00 / 0.00 / 91.7 | 79.5 / 79.4 | 0.00 / 0.00 / 91.0 |
| `adult-04` | 79.9 / 79.9 | 0.00 / 0.00 / 88.5 | 76.7 / 76.6 | 0.00 / 0.00 / 73.2 | 76.3 / 76.3 | 0.00 / 0.00 / 75.6 |
| `adult-05` | 95.5 / 94.8 | 0.00 / 0.00 / 93.1 | 85.0 / 83.8 | 0.00 / 0.00 / 93.0 | 79.9 / 79.4 | 0.00 / 0.00 / 93.1 |
| `adult-06` | 100.0 / 100.0 | 0.00 / 0.00 / 83.8 | 98.0 / 97.3 | 0.00 / 0.00 / 82.7 | 89.4 / 87.6 | 0.00 / 0.00 / 82.2 |
| `adult-07` | 100.0 / 100.0 | 0.00 / 0.00 / 94.5 | 99.8 / 100.0 | 0.00 / 0.00 / 94.5 | 98.4 / 98.6 | 0.00 / 0.00 / 94.6 |
| `adult-08` | 69.3 / 69.0 | 0.55 / 0.00 / 67.7 | 62.8 / 62.4 | 1.26 / 0.00 / 65.9 | 61.7 / 61.7 | 1.71 / 0.00 / 64.6 |
| `adult-09` | 95.3 / 95.6 | 0.00 / 0.00 / 92.2 | 79.3 / 79.1 | 0.00 / 0.00 / 91.9 | 77.4 / 77.3 | 0.00 / 0.00 / 92.3 |
| `adult-10` | 100.0 / 100.0 | 0.00 / 0.00 / 94.8 | 95.0 / 94.7 | 0.00 / 0.00 / 94.9 | 83.6 / 83.0 | 0.00 / 0.00 / 94.8 |

### Per-Subject Results: Oref1 `dynIsfMode = true` (14 days)

| Subject | Wizard sTIR / pTIR | Wizard pTBR70 / pTBR54 / pMin | SMB-only sTIR / pTIR | SMB-only pTBR70 / pTBR54 / pMin | UAM sTIR / pTIR | UAM pTBR70 / pTBR54 / pMin |
|---|---:|---:|---:|---:|---:|---:|
| `jacobs-ref` | 99.9 / 98.8 | 0.00 / 0.00 / 91.4 | 91.7 / 83.5 | 0.00 / 0.00 / 89.0 | 81.1 / 77.3 | 0.00 / 0.00 / 83.1 |
| `adult-01` | 84.1 / 83.2 | 0.00 / 0.00 / 89.5 | 80.1 / 79.7 | 0.00 / 0.00 / 72.4 | 77.0 / 76.6 | 2.23 / 0.00 / 61.1 |
| `adult-02` | 100.0 / 100.0 | 0.00 / 0.00 / 93.2 | 100.0 / 100.0 | 0.00 / 0.00 / 92.7 | 99.0 / 98.8 | 0.00 / 0.00 / 92.7 |
| `adult-03` | 98.9 / 98.8 | 0.00 / 0.00 / 96.7 | 79.9 / 79.6 | 0.00 / 0.00 / 96.4 | 77.3 / 77.0 | 0.00 / 0.00 / 96.4 |
| `adult-04` | 80.2 / 80.2 | 0.33 / 0.00 / 66.6 | 68.5 / 68.1 | 10.37 / 1.10 / 45.3 | 65.1 / 65.1 | 13.20 / 2.38 / 47.9 |
| `adult-05` | 98.8 / 98.7 | 0.00 / 0.00 / 92.9 | 89.6 / 88.2 | 0.00 / 0.00 / 92.5 | 84.8 / 84.1 | 0.00 / 0.00 / 91.9 |
| `adult-06` | 100.0 / 100.0 | 0.00 / 0.00 / 84.0 | 98.2 / 97.5 | 0.00 / 0.00 / 88.6 | 86.9 / 85.3 | 0.00 / 0.00 / 86.3 |
| `adult-07` | 100.0 / 100.0 | 0.00 / 0.00 / 96.3 | 99.6 / 99.8 | 0.00 / 0.00 / 96.3 | 97.3 / 97.3 | 0.00 / 0.00 / 96.3 |
| `adult-08` | 65.0 / 63.7 | 10.42 / 1.36 / 45.6 | 50.4 / 48.7 | 19.60 / 4.99 / 35.2 | 48.0 / 46.9 | 21.81 / 8.89 / 30.8 |
| `adult-09` | 95.2 / 95.3 | 0.00 / 0.00 / 94.8 | 79.7 / 79.9 | 0.00 / 0.00 / 95.2 | 78.5 / 78.3 | 0.00 / 0.00 / 88.2 |
| `adult-10` | 100.0 / 100.0 | 0.00 / 0.00 / 92.1 | 98.0 / 98.1 | 0.00 / 0.00 / 93.3 | 88.8 / 88.3 | 0.00 / 0.00 / 94.3 |

### Interpretation of Calibration Findings

- **Classic SMB** achieves `0.00%` TBR<54 across all 11 subjects and all 3 modes (462 patient-days), with realistic mild TBR<70 on the hardest subject (`adult-08`: `0.55%` Wizard, `1.26%` SMB-only, `1.71%` UAM; `pMin = 64.6–67.7 mg/dL`) and clean monotonic TIR progression (`99.2%` Wizard → `85.0%` SMB-only → `79.9%` UAM) with realistic mean glucose (`122.5 / 130.9 / 132.5 mg/dL`, GMI `6.24%–6.48%`).
- **Why static-sensitivity Announced + Wizard TIR (`99.2%`) exceeds clinical trial means (`69–75%`):** In a deterministic simulation with exact basal/ISF/IC profiles, zero diurnal or exercise sensitivity drift, `3.0 mg/dL` white CGM noise, `12%` carb-estimation SD, and 100% bolused meals, both `aapsplus-mismatch-v1` and `simglucose` yield ~95–100% TIR. Real-world clinical cohorts include unmodelled sensitivity swings, late/missed meal boluses, autocorrelated CGM error, and larger carb-counting errors; Stage 3/4 paired comparisons and the Stage 4 stress suite cover scripted sensitivity shifts and fault scenarios ([stage3-controller.md](stage3-controller.md), [stage4-safety-and-uam.md](stage4-safety-and-uam.md)).
- **Why `dynIsfMode = true` induces late postprandial hypo on `adult-08` and `adult-04`:** Untuned logarithmic dynISF (`variable_sens = 1800 / (TDD * ln(BG / 55 + 1))`) ignores profile ISF and compresses `adult-08`'s sensitivity down to `~31 mg/dL/U` during transient `250 mg/dL` postprandial spikes (caused by small `V_G = 7.27 L` + fast gut `t_maxG = 33.3 min`), stacking SMBs on top of slow dual-channel absorption (`T90 = 360 min`). On the other 9 subjects, dynISF keeps `0.00%` TBR<70 in Announced + Wizard.

## 7. Out-of-Process `simglucose` Cross-Check

`SimglucoseStdioPlant` (`plus/closedloop/sim/src/jvmMain/kotlin/app/aaps/plus/closedloop/sim/plant/simglucose/SimglucoseStdioPlant.kt`) communicates over newline-delimited JSON stdio with `plus/closedloop/sim/tools/simglucose_stdio_plant.py` (with daemon stderr draining, bounded startup/step read timeouts, and fail-fast `UnsupportedOperationException` on `PlantEvent.SensitivityShift`). Neither `simglucose` nor `vpatient_params.csv` is vendored in this repository (MIT code vs unresolved UVA/Padova S2008 cohort provenance, `CLM-PUB-MATH-0071/0072`). The bridge bypasses `simglucose`'s pmol/min pump actuator bug by feeding harness-quantized delivery directly in `U/min` to `T1DPatient`.

Run recipe (uses `uv` with Python `3.11`, `setuptools<81`, and verified `simglucose==0.2.11`; override `uv` with
`-Daaps.sim.uvBin=<path>`):

```bash
./gradlew :plus:closedloop:sim:jvmTest \
  --tests "*plant.simglucose.SimglucoseCrossCheckTest*" \
  -Daaps.sim.simglucoseCrossCheck=true --no-daemon
```

Measured 3-day cross-check (`Europe/Prague`, identical pre-committed meals and seeds, Oref1 Classic SMB):

| Plant / Subject | Mode | Basal (U/h) | ISF | IC | sTIR | sTBR70 | sTAR180 | sMean | pTIR | pTBR70 | pMinFull |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `simglucose:adult#001` | Announced + Wizard | 1.25 | 8.8 | 10.0 | 99.6% | 0.37% | 0.0% | 108.1 | 100.0% | 0.00% | 72.4 |
| `simglucose:adult#001` | Unannounced UAM | 1.25 | 8.8 | 10.0 | 97.6% | 2.45% | 0.0% | 111.9 | 100.0% | 0.00% | 70.0 |
| `simglucose:adult#002` | Announced + Wizard | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.0% | 107.6 | 100.0% | 0.00% | 80.6 |
| `simglucose:adult#002` | Unannounced UAM | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.0% | 113.3 | 100.0% | 0.00% | 78.2 |
| `simglucose:adult#003` | Announced + Wizard | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.0% | 116.0 | 100.0% | 0.00% | 79.7 |
| `simglucose:adult#003` | Unannounced UAM | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.0% | 125.0 | 100.0% | 0.00% | 79.1 |
| `mismatch:jacobs-ref` | Announced + Wizard | 1.00 | 30.1 | 12.8 | 100.0% | 0.00% | 0.0% | 121.9 | 100.0% | 0.00% | 89.8 |
| `mismatch:jacobs-ref` | Unannounced UAM | 1.00 | 30.1 | 12.8 | 85.3% | 0.00% | 14.7% | 133.7 | 79.4% | 0.00% | 79.2 |
| `mismatch:adult-01` | Announced + Wizard | 2.40 | 19.3 | 7.5 | 82.8% | 0.00% | 17.2% | 133.3 | 81.5% | 0.00% | 95.3 |
| `mismatch:adult-01` | Unannounced UAM | 2.40 | 19.3 | 7.5 | 75.1% | 0.00% | 24.9% | 140.2 | 75.4% | 0.00% | 94.1 |
| `mismatch:adult-02` | Announced + Wizard | 1.50 | 33.5 | 13.3 | 100.0% | 0.00% | 0.0% | 115.8 | 100.0% | 0.00% | 93.7 |
| `mismatch:adult-02` | Unannounced UAM | 1.50 | 33.5 | 13.3 | 98.3% | 0.00% | 1.7% | 124.0 | 97.7% | 0.00% | 93.8 |

Qualitative finding: `simglucose` S2008's linear `-kp2 * Gp` hepatic glucose-effectiveness feedback and `5 g/min` meal eating rate strongly damp postprandial excursions (even unannounced UAM stays at `97.6–100.0%` TIR). `aapsplus-mismatch-v1` exhibits more realistic postprandial spikes and a `1.7–14.7 pp` unannounced-meal TIR drop across these three subjects (`19.3 pp` cohort median drop over 14 days) while matching `simglucose`'s low hypoglycaemia profile under well-matched profiles.

## 8. Residual Bias & Limitations

- **Shared model family:** Although `aapsplus-mismatch-v1` swaps insulin absorption, `F01c`, renal clearance, gut flux ceiling, and interstitial dynamics relative to the 2004 Hovorka predictor, it remains inside the Hovorka two-compartment glucose / three-action-state model family (`CLM-PUB-MATH-0076`). Passing on `aapsplus-mismatch-v1` alone cannot rule out shared-family bias; acceptance relies on paired comparisons against Oref1 and out-of-process `simglucose` cross-checks ([stage3-controller.md](stage3-controller.md), [stage4-safety-and-uam.md](stage4-safety-and-uam.md)).
- **Not clinically validated:** Neither `aapsplus-mismatch-v1` nor `simglucose` is FDA-accepted or clinically validated for human dosing decisions.
- **Static baseline physiology:** Unless scenarios explicitly schedule `PlantEvent.SensitivityShift`, circadian sensitivity oscillations, dawn phenomenon, exercise, fat/protein delayed absorption, and infusion-set degradation are absent.
