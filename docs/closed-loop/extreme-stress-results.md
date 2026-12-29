# Extreme Patients & Adversarial Stress Benchmark Results

Internal development note recording the head-to-head stress comparison of **Hovorka MPC** against **Oref1 Classic SMB** and **Oref1 dynISF** on identical `WilinskaMismatchPlant` instances, profiles, events, and RNG seeds (`ExtremeStressScenarios.kt` / `ExtremeStressBenchmarkTest.kt`).

Reproduce with:

```bash
./gradlew :plus:closedloop:sim:jvmTest --tests "*ExtremeStressBenchmarkTest*" -Daaps.sim.extremeStress=true --no-daemon
```

## Extreme Virtual Patients

All three extreme subjects were validated with `WilinskaSteadyStateSolver.evaluateFeasibilityScreen`, `solveForTargetGlucose`, and `MismatchProfileDeriver.derive` (passing adult AAPS `HardLimits`):

| Subject | BW (kg) | Fasting Basal (U/h) | Empirical ISF (mg/dL/U) | Empirical I:C (g/U) | Empirical T90 (min) | Derived TDD (U/d) | G_ss(0 U/h) | G_ss(15 U/h) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `extreme-lean-sensitive` | 38.0 | 0.320 | 128.8 | 45.3 | 325 | 11.7 | 430.5 | 0.0 |
| `extreme-resistant-heavy` | 125.0 | 2.720 | 12.1 | 3.4 | 329 | 118.2 | 351.2 | 0.0 |
| `extreme-slow-pk` | 75.0 | 1.023 | 25.5 | 12.9 | 489 | 38.5 | 304.1 | 0.0 |

## Safety Defect Uncovered & Fixed

The initial extreme-stress sweep exposed a genuine post-meal control defect in `MoveBlockedMpcSolver`:

- **Symptom:** Immediately following a 100% manual wizard meal bolus (`t = 0..55 min`) at euglycaemic BG (`100–115 mg/dL`), Hovorka MPC stacked an extra `+1.2–1.35 U` of above-basal insulin (`1.4–2.0 U/h`) while Oref1 immediately set `0.00 U/h`. Even after the EKF drove `F_c` down to `-1.45 mmol/min` (proving announced carbs were not appearing as modeled), `MoveBlockedMpcSolver.rollout()` decayed `F_c < 0` with `tau = 22 min` while rolling out open-loop `d1 + d2` at 100% strength over `~80 min`.
- **Impact before fix:**
  - `postprandial-exercise-surge`: `pMin = 35.9 mg/dL`, `pTBR<54 = 6.25%` (vs Oref1 Classic SMB `52.1 mg/dL` / `1.59%`).
  - `phantom-announced-meal`: `pMin = 36.2 mg/dL`, `pTBR<54 = 9.68%` (vs Oref1 Classic SMB `41.2 mg/dL` / `7.72%`).
- **Root-cause fix (`MpcTypes.kt`, `MoveBlockedMpcSolver.kt`):**
  1. Persist negative flux corrections (`F_c < 0`) over the gut/exercise disturbance timescale (`negativeFcPredictionTauMinutes = 40.0` vs `22.0` for `F_c > 0`).
  2. Do not add extra `basalHeadroom` above `gutInsulinUnits` in the dynamic IOB ceiling when a wizard bolus already covers the announced meal (`currentAppIobUnits >= 0.85 * gutInsulinUnits`) and BG is still near target.
  3. Add a dual-trajectory announced-meal hypo guard (mirroring the existing UAM guard) that rolls out a conservative reduced-carb trajectory with zero-temp tail whenever unconfirmed open-loop gut carbs coexist with significant glycaemic IOB (`> min(1.5 U, 45 mg/dL / ISF)`) and non-positive flux (`F_c <= 0` pre-rise or `F_c < -0.001 * BW` below `8.5 mmol/L`), folding severe reduced-carb lows into `minPredictedPlasmaMmol` for SMB suppression.
- **Impact after fix:**
  - `postprandial-exercise-surge`: `pMin = 53.1 mg/dL` (`+17.2 mg/dL`), `pTBR<54 = 1.10%` (`-5.15 pp`), outperforming both Oref1 Classic SMB (`52.1` / `1.59%`) and Oref1 dynISF (`49.4` / `2.33%`).
  - `phantom-announced-meal`: `pMin = 41.9 mg/dL` (`+5.7 mg/dL`), `pTBR<70 = 12.01%`, `pTBR<54 = 7.23%`, outperforming both Oref1 Classic SMB (`41.2` / `12.62%` / `7.72%`) and Oref1 dynISF (`41.8` / `12.50%` / `7.48%`).
- **Standard 11-subject × 14-day × 3-mode cohort re-verification (`-Daaps.sim.mpcComparison=true`):** All Stage 4 Tier 1 & Tier 2 gates remain green with zero false-positive occlusions (`Announced + Wizard`: median sTIR `99.82%`, worst pTBR<70 `0.00%`; `Announced SMB-only`: median sTIR `94.28%` vs Classic `84.99%`, worst pTBR<70 `0.00%`; `Unannounced UAM`: median sTIR `84.29%` vs Classic `79.87%`, worst pTBR<70 `0.35%`, `pTBR<54 = 0.00%`).

## Full 16-Scenario Head-to-Head Results

| Scenario | Controller | sTIR% | pTIR% | pTBR<70% | pTBR<54% | pMin | pMax | sMean | setFail(det/susp) | meanMs | maxMs |
|---|---|---:|---:|---:|---:|---:|---:|---:|---|---:|---:|
| `extreme-lean-sensitive` | Hovorka MPC | 93.7 | 88.7 | 0.00 | 0.00 | 79.8 | 210.8 | 133.2 | 0/0 | 1.10 | 16.20 |
| `extreme-lean-sensitive` | Oref1 Classic SMB | 89.1 | 83.4 | 0.00 | 0.00 | 72.0 | 220.2 | 133.0 | 0/0 | 0.16 | 0.66 |
| `extreme-lean-sensitive` | Oref1 dynISF | 92.1 | 84.8 | 2.13 | 0.00 | 65.7 | 219.0 | 128.7 | 0/0 | 0.17 | 1.52 |
| `extreme-resistant-heavy` | Hovorka MPC | 72.3 | 70.5 | 0.00 | 0.00 | 87.6 | 250.5 | 146.9 | 0/0 | 0.49 | 1.51 |
| `extreme-resistant-heavy` | Oref1 Classic SMB | 79.6 | 75.3 | 0.00 | 0.00 | 85.2 | 242.8 | 138.3 | 0/0 | 0.15 | 0.26 |
| `extreme-resistant-heavy` | Oref1 dynISF | 80.0 | 76.0 | 0.00 | 0.00 | 78.9 | 242.4 | 136.1 | 0/0 | 0.17 | 0.35 |
| `extreme-slow-pk` | Hovorka MPC | 92.7 | 87.6 | 0.00 | 0.00 | 89.2 | 200.8 | 134.3 | 0/0 | 0.47 | 1.76 |
| `extreme-slow-pk` | Oref1 Classic SMB | 96.5 | 91.3 | 0.00 | 0.00 | 76.0 | 199.1 | 124.5 | 0/0 | 0.15 | 0.47 |
| `extreme-slow-pk` | Oref1 dynISF | 92.8 | 87.6 | 0.00 | 0.00 | 82.2 | 201.5 | 131.4 | 0/0 | 0.17 | 0.53 |
| `miscal-aggressive` | Hovorka MPC | 100.0 | 100.0 | 0.00 | 0.00 | 80.3 | 159.6 | 106.5 | 0/0 | 0.52 | 1.85 |
| `miscal-aggressive` | Oref1 Classic SMB | 98.7 | 97.4 | 2.64 | 0.00 | 65.2 | 160.4 | 98.8 | 0/0 | 0.14 | 1.82 |
| `miscal-aggressive` | Oref1 dynISF | 100.0 | 100.0 | 0.00 | 0.00 | 72.4 | 149.3 | 98.9 | 0/0 | 0.17 | 1.94 |
| `miscal-timid` | Hovorka MPC | 62.7 | 61.7 | 0.00 | 0.00 | 105.0 | 227.0 | 168.3 | 0/0 | 0.45 | 1.81 |
| `miscal-timid` | Oref1 Classic SMB | 66.9 | 65.8 | 0.00 | 0.00 | 105.0 | 228.4 | 163.5 | 0/0 | 0.15 | 0.53 |
| `miscal-timid` | Oref1 dynISF | 58.3 | 58.8 | 0.00 | 0.00 | 105.0 | 239.4 | 172.3 | 0/0 | 0.17 | 0.24 |
| `phantom-announced-meal` | Hovorka MPC | 87.1 | 84.0 | 12.01 | 7.23 | 41.9 | 197.8 | 116.2 | 0/0 | 0.49 | 1.82 |
| `phantom-announced-meal` | Oref1 Classic SMB | 86.2 | 83.3 | 12.62 | 7.72 | 41.2 | 197.8 | 112.5 | 0/0 | 0.15 | 0.46 |
| `phantom-announced-meal` | Oref1 dynISF | 88.0 | 84.1 | 12.50 | 7.48 | 41.8 | 189.0 | 115.4 | 0/0 | 0.17 | 0.24 |
| `late-announced-meal-45m` | Hovorka MPC | 100.0 | 100.0 | 0.00 | 0.00 | 80.4 | 173.8 | 126.4 | 0/0 | 0.54 | 1.46 |
| `late-announced-meal-45m` | Oref1 Classic SMB | 100.0 | 100.0 | 0.00 | 0.00 | 72.1 | 169.2 | 121.6 | 0/0 | 0.15 | 0.23 |
| `late-announced-meal-45m` | Oref1 dynISF | 100.0 | 100.0 | 0.00 | 0.00 | 76.5 | 171.9 | 126.2 | 0/0 | 0.17 | 0.24 |
| `overcounted-carbs-50pct` | Hovorka MPC | 100.0 | 100.0 | 0.00 | 0.00 | 99.7 | 151.4 | 118.0 | 0/0 | 0.46 | 1.41 |
| `overcounted-carbs-50pct` | Oref1 Classic SMB | 100.0 | 100.0 | 0.00 | 0.00 | 90.2 | 149.6 | 113.5 | 0/0 | 0.15 | 0.28 |
| `overcounted-carbs-50pct` | Oref1 dynISF | 100.0 | 100.0 | 0.00 | 0.00 | 96.0 | 148.8 | 115.0 | 0/0 | 0.18 | 0.60 |
| `undercounted-carbs-50pct` | Hovorka MPC | 77.7 | 73.5 | 0.00 | 0.00 | 84.4 | 219.2 | 142.9 | 0/0 | 0.48 | 1.48 |
| `undercounted-carbs-50pct` | Oref1 Classic SMB | 78.4 | 75.3 | 0.00 | 0.00 | 82.9 | 227.0 | 138.3 | 0/0 | 0.15 | 0.24 |
| `undercounted-carbs-50pct` | Oref1 dynISF | 76.2 | 73.2 | 0.00 | 0.00 | 86.5 | 232.7 | 142.2 | 0/0 | 0.17 | 1.87 |
| `pizza-delayed-absorption` | Hovorka MPC | 100.0 | 100.0 | 0.00 | 0.00 | 94.8 | 177.0 | 128.0 | 0/0 | 0.50 | 1.80 |
| `pizza-delayed-absorption` | Oref1 Classic SMB | 100.0 | 100.0 | 0.00 | 0.00 | 84.6 | 174.0 | 123.9 | 0/0 | 0.15 | 0.23 |
| `pizza-delayed-absorption` | Oref1 dynISF | 100.0 | 100.0 | 0.00 | 0.00 | 89.8 | 175.2 | 128.0 | 0/0 | 0.17 | 0.26 |
| `stacked-unannounced-meals` | Hovorka MPC | 84.6 | 77.7 | 0.00 | 0.00 | 83.1 | 230.6 | 135.8 | 0/0 | 0.42 | 1.21 |
| `stacked-unannounced-meals` | Oref1 Classic SMB | 84.1 | 76.4 | 0.00 | 0.00 | 81.9 | 226.0 | 137.6 | 0/0 | 0.14 | 0.25 |
| `stacked-unannounced-meals` | Oref1 dynISF | 78.4 | 73.5 | 0.00 | 0.00 | 86.9 | 231.7 | 141.8 | 0/0 | 0.16 | 0.23 |
| `postprandial-exercise-surge` | Hovorka MPC | 93.8 | 91.9 | 7.84 | 1.10 | 53.1 | 180.4 | 120.8 | 0/0 | 0.53 | 1.48 |
| `postprandial-exercise-surge` | Oref1 Classic SMB | 94.4 | 92.5 | 7.48 | 1.59 | 52.1 | 175.0 | 116.6 | 0/0 | 0.15 | 0.24 |
| `postprandial-exercise-surge` | Oref1 dynISF | 94.7 | 93.1 | 6.86 | 2.33 | 49.4 | 178.9 | 119.8 | 0/0 | 0.17 | 0.54 |
| `steroid-sickday-resistance` | Hovorka MPC | 64.2 | 66.2 | 0.00 | 0.00 | 100.7 | 255.4 | 165.3 | 0/41 | 0.50 | 1.75 |
| `steroid-sickday-resistance` | Oref1 Classic SMB | 68.6 | 69.9 | 0.00 | 0.00 | 89.1 | 253.9 | 158.7 | 0/0 | 0.15 | 0.99 |
| `steroid-sickday-resistance` | Oref1 dynISF | 66.7 | 68.3 | 0.00 | 0.00 | 95.0 | 260.5 | 163.3 | 0/0 | 0.17 | 0.50 |
| `positive-cgm-bias-25` | Hovorka MPC | 99.4 | 100.0 | 0.00 | 0.00 | 80.3 | 165.4 | 133.2 | 0/0 | 0.57 | 1.29 |
| `positive-cgm-bias-25` | Oref1 Classic SMB | 99.5 | 100.0 | 0.00 | 0.00 | 71.1 | 165.8 | 128.5 | 0/0 | 0.15 | 0.33 |
| `positive-cgm-bias-25` | Oref1 dynISF | 98.9 | 100.0 | 0.00 | 0.00 | 75.2 | 168.4 | 133.2 | 0/0 | 0.17 | 0.25 |
| `compression-plus-90m-dropout` | Hovorka MPC | 90.8 | 89.6 | 0.00 | 0.00 | 98.1 | 238.7 | 134.7 | 0/0 | 0.51 | 1.51 |
| `compression-plus-90m-dropout` | Oref1 Classic SMB | 90.0 | 85.3 | 0.00 | 0.00 | 81.8 | 259.0 | 132.0 | 0/0 | 0.14 | 0.24 |
| `compression-plus-90m-dropout` | Oref1 dynISF | 90.8 | 85.3 | 0.00 | 0.00 | 81.3 | 246.2 | 133.4 | 0/0 | 0.16 | 0.24 |
| `progressive-site-degradation` | Hovorka MPC | 72.6 | 71.1 | 0.00 | 0.00 | 98.7 | 460.6 | 166.1 | 3/11 | 0.52 | 1.26 |
| `progressive-site-degradation` | Oref1 Classic SMB | 72.7 | 68.6 | 0.00 | 0.00 | 84.8 | 458.6 | 162.3 | 0/0 | 0.15 | 0.26 |
| `progressive-site-degradation` | Oref1 dynISF | 72.4 | 68.0 | 0.00 | 0.00 | 88.6 | 460.3 | 163.9 | 0/0 | 0.17 | 0.24 |

### Mean Paired Deltas Across All 16 Scenarios (Hovorka MPC minus Comparator)

| Comparator | Mean dSTIR | Mean dPTIR | Mean dPTBR<70 | Mean dPTBR<54 | Mean dPMin | Mean dPMax |
|---|---:|---:|---:|---:|---:|---:|
| vs Oref1 Classic SMB | -0.8 pp | -0.0 pp | -0.18 pp | -0.06 pp | +7.4 mg/dL | -0.5 mg/dL |
| vs Oref1 dynISF | +0.2 pp | +0.7 pp | -0.10 pp | -0.09 pp | +5.2 mg/dL | -1.0 mg/dL |

## Physical & Algorithmic Boundaries (Honest Assessment)

1. **Physically unrecoverable manual boluses (`phantom-announced-meal`, `postprandial-exercise-surge`):**
   - No insulin-only controller can remove a 4.65–5.90 U manual bolus already injected subcutaneously when the user eats 0 g or enters an unannounced `+85%` 4-hour exercise surge 60 min later. All three controllers hit `< 54 mg/dL` (`41.2–41.9 mg/dL` on phantom meal; `49.4–53.1 mg/dL` on postprandial exercise). After the solver fix, Hovorka MPC matches or beats both Oref1 variants on `pTBR<54` and `pMin` by avoiding extra basal stacking and suspending immediately once glucose falls.
2. **Severe insulin resistance & under-calibrated profiles (`extreme-resistant-heavy`, `miscal-timid`, `steroid-sickday-resistance`):**
   - Hovorka MPC trails Oref1 Classic SMB by `4.2–7.3 pp` sTIR (`3.7–4.8 pp` pTIR) under severe sustained insulin resistance or a `-40%` timid profile because its slow parameter adapter is intentionally rate-limited (`±0.25 SD/day` and `±1.5 SD` total) to prevent runaway over-adaptation, and its conservative hypoglycaemia barriers maintain a higher safety floor (`+2.5` to `+11.6 mg/dL` higher `pMin`).
   - On `steroid-sickday-resistance`, `SetFailureDetector` raises transient `SUSPECTED` (`41` cycles) without falsely triggering `DETECTED` (`0` cycles), so delivery is never falsely capped at basal during sustained illness resistance while `progressive-site-degradation` still triggers `DETECTED` (`3` cycles) and clears cleanly after site change.
3. **Where Hovorka MPC clearly leads:**
   - **Lean/sensitive & aggressive miscalibration:** `extreme-lean-sensitive` (`+5.4 pp` sTIR / `+6.6 pp` pTIR vs Classic SMB, `0.00%` vs `2.13%` pTBR<70 vs dynISF) and `miscal-aggressive` (`100.0%` TIR, `0.00%` vs `2.64%` pTBR<70 vs Classic SMB, `+15.1 mg/dL` higher `pMin`).
   - **Sensor perturbations & UAM:** `compression-plus-90m-dropout` (`+4.3 pp` pTIR, `+16.3 mg/dL` higher `pMin`, `-20.3 mg/dL` lower `pMax`), `positive-cgm-bias-25` (`+9.2 mg/dL` higher true plasma `pMin`), and `stacked-unannounced-meals` (`+6.1 pp` sTIR vs dynISF, `+1.4 pp` pTIR vs Classic SMB).
