# Realistic Compound Chaos Benchmark & Control Optimization Results

Internal development note recording the Realistic Compound Messy-Life Chaos benchmark (`RealisticChaosScenarios.kt` / `RealisticChaosBenchmarkTest.kt`) and the paired **Before → After** results of five physically grounded control/estimator improvements in `:plus:closedloop:core` across all four simulation suites (`Hovorka MPC` vs `Oref1 Classic SMB` and `Oref1 dynISF`).

## Reproduce

```bash
./gradlew :plus:closedloop:testDebugUnitTest :plus:closedloop:core:jvmTest :plus:closedloop:sim:jvmTest :app:testFullDebugUnitTest :ios:shell:checkMigratedModules --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*HovorkaMpcCohortComparisonTest*" -Daaps.sim.mpcComparison=true --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*ExtremeStressBenchmarkTest*" -Daaps.sim.extremeStress=true --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*RealisticChaosBenchmarkTest*" -Daaps.sim.chaosBenchmark=true --no-daemon
./gradlew :plus:closedloop:sim:jvmTest --tests "*HovorkaMpcSimglucoseCrossCheckTest*" -Daaps.sim.simglucoseCrossCheck=true --no-daemon
```

## 1. Realistic Compound Messy-Life Chaos Design (`RealisticChaosScenarios.kt`)

Nine diverse subjects (`jacobs-ref`, `adult-01`, `adult-03`, `adult-05`, `adult-08`, `adult-10`, `extreme-lean-sensitive`, `extreme-resistant-heavy`, `extreme-slow-pk`) run for 14 days with simultaneous real-world clinical stressors:

- **Profile miscalibration:** deterministic per-subject `±15%` basal, ISF, and carb-ratio errors within adult AAPS `HardLimits`.
- **Autocorrelated CGM noise:** deterministic `RealisticChaosPlant` AR(1) relative error (`phi = 0.85` per 5 min, `8%` SD) + dual-sinusoid slow baseline drift (`7.5 mg/dL` amplitude) + `2.0 mg/dL` white measurement noise (`6.62%–9.93%` MARD, mean `8.15%`), leaving ground-truth `plasmaGlucoseMgdl` untouched.
- **Compound sensitivity disturbances:** daily dawn resistance (`0.78×`, 04:00–09:00), afternoon/evening sensitivity (`1.18×`, 15:00–19:00), two 36-hour mild illness bouts (`0.70×`), and four 2.5-hour exercise bouts (`1.55×`), plus non-overlapping 25-min CGM gaps and 15-min compression lows (`55 mg/dL`).
- **Messy eating:** identical 180–240 g/day physical meal waves across all modes (55% single-wave fast, 45% 3-wave slow absorption, plus daily unannounced 20–35 g snacks), paired in announced modes with `±30%` carb-counting error and `-10..+25 min` announcement timing error.

## 2. Physically Grounded Control & Estimator Improvements (`:plus:closedloop:core`)

1. **Linear-range ISF probe & multi-step `V_G` meal-balance bisection (`HovorkaPersonalization.kt`):**
   - Replaced the fixed `1.0 U` free-fall calibration bolus with a scaled probe bolus `probeUnits = (45.0 / ISF).coerceIn(0.20, 1.0)`. On high-ISF lean subjects (`ISF = 118–160 mg/dL/U`), a `1.0 U` probe dropped glucose into the `< 4.5 mmol/L` `F01c`-floor compression zone, under-measuring drop and over-sensitizing `S_IT/S_ID/S_IE` (causing false hypo predictions at `230–280 mg/dL` under illness).
   - Replaced the single `0.80×` `V_G/kg` fallback step (`>= 0.105`) with a 5-step bisection in `[0.095, 0.15]` when `A_G` saturates at `0.88` with negative meal-balance residual (aligning high-`(ISF/IC)` / low-`V_G/kg` profiles such as `extreme-resistant-heavy` and `adult-08`), while preserving `1.25×` upward scaling (`0.1875`) for positive-residual profiles.
2. **Two-timescale positive disturbance observer (`HovorkaEkfEstimator.kt`, `MoveBlockedMpcSolver.kt`, `HovorkaMpcController.kt`):**
   - Added a bounded causal slow positive flux component `persistentPositiveFc` (`tau_rise = 75 min`, `tau_fall = 15 min`, max `0.015 mmol/kg/min`, active above `7.8 mmol/L`) rolled out with `persistentFcPredictionTauMinutes = 85 min` alongside transient `22 min` decay.
   - Frozen upward during active UAM and normal announced meals (`gut >= 15 mmol && G < 10.5 mmol/L`), and zeroed immediately on `SetFailureState != OK`, falling CGM (`<= -0.06 mmol/L/5m`), `UamPhase.RISING`, `UamPhase.PEAK_OR_FALLING` below `9.0 mmol/L`, or glucose `<= 5.5 mmol/L`.
3. **Cautious elevated-plateau adaptation & bounded UAM flat-peak exit (`SlowParameterAdapter.kt`, `UamDisturbanceTracker.kt`):**
   - Added a 15-min smoothed flat-ROC plateau gate (`<= 0.08 mmol/L/5m`, `>= 4` consecutive ticks, `gut < 2.0 mmol`, `9.5..16.5 mmol/L`, flux clamped to fasting cap) strictly enabled only when `SetFailureState == OK` and UAM is inactive; raised `slowAdaptationMaxDailyStepSd` from `0.35` to `0.50` (`~7.8%/day`).
   - Exited `UamPhase.PEAK_OR_FALLING` back to `INACTIVE` after 12 consecutive non-descending flat ticks (`60 min`) so sustained resistance plateaus no longer freeze `SlowParameterAdapter` indefinitely.
4. **Basal-normalized move penalty, bounded IOB scaling, and Deshpande 2023 sticky-hyper boost (`TargetTrajectory.kt`):**
   - Normalized control-move penalty by `rateRef = max(1.0, scheduledBasal / 1.5)` so high-TDD resistant subjects are not over-penalized per unit of glycaemic benefit.
   - Scaled `lowIobBoost` reference IOB by `max(1.5, min(55 / ISF, max(1.5, scheduledBasal)))` and added `stickyHyperBoost = 0.35` above `9.5 mmol/L` when `ROC >= -0.02` and active IOB deficit `> 1.0 mmol/L`.
5. **Post-meal / severe-hyper DIA-tail & bounded persistent-disturbance headroom (`MoveBlockedMpcSolver.kt`):**
   - Extended `diaTailFactor` to post-meal plateaus (`G >= 9.5 && gut < 12`) and severe hyperglycaemia (`G >= 11.0 && F_c > 0`), plus bounded persistent-flux disturbance room (`<= min(2h basal, 0.25 * maxIob)`) strictly inside `maxIobUnits`.

## 3. Realistic Messy-Life Chaos Benchmark (14 days, N = 9) — Before → After

### Summary Across All 3 Modes

| Mode | Controller | sTIR Mean | sTIR Med | sTIR Worst | pTIR Mean | pTBR<70 Mean | pTBR<54 Mean | sCV Mean | SetFail FP (`det`) |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|
| **Messy Wizard** | Hovorka MPC **Before** | 76.8% | 78.7% | 51.4% | 76.7% | 1.63% | 0.38% | 30.2% | 0 |
| **Messy Wizard** | **Hovorka MPC After** | **79.7%** (`+2.9`) | **79.6%** (`+0.9`) | **58.8%** (`+7.4`) | **79.4%** (`+2.7`) | **2.09%** | **0.34%** | **30.2%** | **0** |
| Messy Wizard | Oref1 Classic SMB | 78.5% | 78.6% | 57.1% | 78.2% | 2.72% | 0.78% | 31.9% | — |
| Messy Wizard | Oref1 dynISF | 77.9% | 77.6% | 57.4% | 77.6% | 3.52% | 1.35% | 32.0% | — |
| **Messy SMB-only** | Hovorka MPC **Before** | 68.3% | 74.2% | 33.7% | 67.9% | 1.56% | 0.36% | 31.5% | 0 |
| **Messy SMB-only** | **Hovorka MPC After** | **72.3%** (`+4.0`) | **75.8%** (`+1.6`) | **43.7%** (`+10.0`) | **71.5%** (`+3.6`) | **2.09%** | **0.51%** | **31.7%** | **0** |
| Messy SMB-only | Oref1 Classic SMB | 69.7% | 72.8% | 44.0% | 68.6% | 3.71% | 1.07% | 34.4% | — |
| Messy SMB-only | Oref1 dynISF | 68.3% | 68.8% | 43.7% | 67.6% | 4.49% | 1.90% | 34.7% | — |
| **Messy UAM FCL** | Hovorka MPC **Before** | 63.6% | 69.9% | 24.0% | 62.7% | 3.45% | 1.11% | 34.6% | 0 |
| **Messy UAM FCL** | **Hovorka MPC After** | **66.8%** (`+3.2`) | **69.1%** | **40.9%** (`+16.9`) | **65.9%** (`+3.2`) | **3.91%** | **1.18%** | **34.9%** | **0** |
| Messy UAM FCL | Oref1 Classic SMB | 66.9% | 71.5% | 42.2% | 65.9% | 4.11% | 1.29% | 36.1% | — |
| Messy UAM FCL | Oref1 dynISF | 65.8% | 66.1% | 42.0% | 65.3% | 5.49% | 2.35% | 36.5% | — |

### Key Per-Subject Chaos Highlights (Before → After vs Oref1 Classic SMB / dynISF)

| Subject | Mode | MPC Before sTIR | **MPC After sTIR** | Classic SMB | dynISF | MPC After pTBR70 / pTBR54 | Classic pTBR70 / pTBR54 |
|---|---|---:|---:|---:|---:|---:|---:|
| `extreme-lean-sensitive` | Wizard | 51.4% | **68.3%** (`+16.9`) | 67.2% | 65.1% | 1.10% / 0.15% | 4.22% / 0.83% |
| `extreme-lean-sensitive` | SMB-only | 33.7% | **58.9%** (`+25.2`) | 55.4% | 52.2% | 0.45% / 0.25% | 2.06% / 0.68% |
| `extreme-lean-sensitive` | UAM FCL | 24.0% | **51.4%** (`+27.4`) | 54.2% | 52.3% | 1.43% / 0.18% | 2.08% / 0.60% |
| `extreme-resistant-heavy` | Wizard | 63.8% | **68.4%** (`+4.6`) | 64.3% | 65.8% | 0.95% / 0.00% | 0.33% / 0.00% |
| `extreme-resistant-heavy` | SMB-only | 51.0% | **57.0%** (`+6.0`) | 53.6% | 54.5% | 2.11% / 0.25% | 1.93% / 0.00% |
| `extreme-resistant-heavy` | UAM FCL | 53.3% | **55.3%** (`+2.0`) | 50.9% | 52.6% | 2.74% / 0.78% | 2.76% / 0.33% |
| `extreme-slow-pk` | Wizard | 76.1% | **76.7%** (`+0.6`) | 78.6% | 77.6% | 2.08% / 0.00% | 3.69% / 0.13% |
| `extreme-slow-pk` | SMB-only | 70.9% | **72.6%** (`+1.7`) | 71.3% | 68.8% | 3.09% / 0.00% | 5.77% / 0.43% |
| `adult-08` | Wizard | 58.6% | **58.8%** (`+0.2`) | 57.1% | 57.4% | 7.33% / 2.18% | 10.89% / 5.02% |

## 4. 16-Scenario Extreme Stress Benchmark — Before → After

| Scenario | MPC Before sTIR / pTIR | **MPC After sTIR / pTIR** | Classic SMB sTIR / pTIR | dynISF sTIR / pTIR | MPC After pTBR70 / pTBR54 / pMin | SetFail (`det/susp`) |
|---|---:|---:|---:|---:|---:|---|
| `extreme-lean-sensitive` | 93.7 / 88.7 | **94.0 / 88.7** | 89.1 / 83.4 | 92.1 / 84.8 | 0.00 / 0.00 / 79.2 | 0/0 |
| `extreme-resistant-heavy` | 72.3 / 70.5 | **75.7 / 73.6** (`+3.4 / +3.1`) | 79.6 / 75.3 | 80.0 / 76.0 | 0.00 / 0.00 / 88.4 | 0/0 |
| `extreme-slow-pk` | 92.7 / 87.6 | **92.6 / 87.7** | 96.5 / 91.3 | 92.8 / 87.6 | 0.00 / 0.00 / 88.6 | 0/0 |
| `miscal-aggressive` | 100.0 / 100.0 | **100.0 / 100.0** | 98.7 / 97.4 | 100.0 / 100.0 | 0.00 / 0.00 / 81.4 | 0/0 |
| `miscal-timid` | 62.7 / 61.7 | **66.1 / 64.6** (`+3.4 / +2.9`) | 66.9 / 65.8 | 58.3 / 58.8 | 0.00 / 0.00 / 105.0 | 0/0 |
| `phantom-announced-meal` | 87.1 / 84.0 | **86.9 / 84.0** | 86.2 / 83.3 | 88.0 / 84.1 | 12.13 / 7.35 / 42.6 | 0/0 |
| `late-announced-meal-45m` | 100.0 / 100.0 | **100.0 / 100.0** | 100.0 / 100.0 | 100.0 / 100.0 | 0.00 / 0.00 / 82.0 | 0/0 |
| `overcounted-carbs-50pct` | 100.0 / 100.0 | **100.0 / 100.0** | 100.0 / 100.0 | 100.0 / 100.0 | 0.00 / 0.00 / 99.0 | 0/0 |
| `undercounted-carbs-50pct` | 77.7 / 73.5 | **77.7 / 74.0** | 78.4 / 75.3 | 76.2 / 73.2 | 0.00 / 0.00 / 84.1 | 0/0 |
| `pizza-delayed-absorption` | 100.0 / 100.0 | **100.0 / 100.0** | 100.0 / 100.0 | 100.0 / 100.0 | 0.00 / 0.00 / 94.3 | 0/0 |
| `stacked-unannounced-meals` | 84.6 / 77.7 | **85.1 / 77.7** | 84.1 / 76.4 | 78.4 / 73.5 | 0.00 / 0.00 / 83.9 | 0/0 |
| `postprandial-exercise-surge` | 93.8 / 91.9 | **93.5 / 91.9** | 94.4 / 92.5 | 94.7 / 93.1 | 8.09 / 2.08 / 52.8 | 0/0 |
| `steroid-sickday-resistance` | 64.2 / 66.2 | **67.6 / 68.6** (`+3.4 / +2.4`) | 68.6 / 69.9 | 66.7 / 68.3 | 0.00 / 0.00 / 100.5 | 0/28 |
| `positive-cgm-bias-25` | 99.4 / 100.0 | **99.4 / 100.0** | 99.5 / 100.0 | 98.9 / 100.0 | 0.00 / 0.00 / 80.1 | 0/0 |
| `compression-plus-90m-dropout` | 90.8 / 89.6 | **91.0 / 89.6** | 90.0 / 85.3 | 90.8 / 85.3 | 0.00 / 0.00 / 96.7 | 0/0 |
| `progressive-site-degradation` | 72.6 / 71.1 | **72.8 / 70.8** | 72.7 / 68.6 | 72.4 / 68.0 | 0.00 / 0.00 / 99.5 | 2/15 |
| **Mean Δ vs Classic SMB** | `-0.8 / -0.0 pp` | **`-0.2 / +0.4 pp`** | — | — | `-0.16 / +0.01 pp / +7.7` | — |
| **Mean Δ vs dynISF** | `+0.2 / +0.7 pp` | **`+0.8 / +1.2 pp`** | — | — | `-0.08 / -0.02 pp / +5.4` | — |

## 5. Standard 11-Subject × 14-Day Cohort (`HovorkaMpcCohortComparisonTest`) — Before → After

All Stage 4 Tier 1 and Tier 2 gates pass across all 3 modes (`0` plasma `< 54 mg/dL`, `0` false-positive `SetFailureState.DETECTED`, `0.00%` pTBR<70 across all 11 subjects in both announced modes):

| Mode | Controller | sTIR Med | sTIR Worst (`adult-08`) | pTIR Med | pTBR<70 Worst | pTBR<54 Worst | Worst `pMin` | `adult-08` Δ vs Classic |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| **Wizard** | MPC Before (`b42f605aad` / Stage 4 doc) | 99.82% | 62.3% / 63.1% | 99.80% | 0.00% | 0.00% | 70.9 | `-7.0 / -6.3 pp` |
| **Wizard** | **MPC After** | **99.82%** | **65.3%** (`+2.2..+3.0`) | **99.52%** | **0.00%** | **0.00%** | **75.5** | **`-4.0 pp`** (`pMin 83.9`) |
| Wizard | Oref1 Classic SMB | 99.20% | 69.3% | 99.30% | 0.55% | 0.00% | 67.7 | — |
| Wizard | Oref1 dynISF | 98.85% | 65.0% | 98.77% | 10.42% | 1.36% | 45.6 | — |
| **SMB-only** | MPC Before | 94.28% | 55.4% / 55.7% | 90.46% | 0.00% | 0.00% | 77.4 | `-7.4 / -7.0 pp` |
| **SMB-only** | **MPC After** | **94.08%** | **57.1%** (`+1.4..+1.7`) | **88.43%** | **0.00%** | **0.00%** | **77.6** | **`-5.7 pp`** (`pMin 96.0`) |
| SMB-only | Oref1 Classic SMB | 84.99% | 62.8% | 83.84% | 1.26% | 0.00% | 65.9 | — |
| SMB-only | Oref1 dynISF | 89.58% | 50.4% | 83.53% | 19.60% | 4.99% | 35.2 | — |
| **UAM** | MPC Before | 84.29% | 59.0% | 81.80% | 0.35% | 0.00% | 67.9 | `-2.7 pp` |
| **UAM** | **MPC After** | **83.71%** | **59.7%** (`+0.7`) | **81.65%** | **0.30%** | **0.00%** | **67.1** | **`-2.0 pp`** (`pMin 73.9`) |
| UAM | Oref1 Classic SMB | 79.87% | 61.7% | 79.42% | 1.71% | 0.00% | 64.6 | — |
| UAM | Oref1 dynISF | 81.12% | 48.0% | 78.26% | 21.81% | 8.89% | 30.8 | — |

## 6. Out-of-Process `simglucose==0.2.11` 3-Day Cross-Check — Before → After

All 9 Hovorka MPC runs pass Tier 1 (`0` plasma `< 54 mg/dL`, `<= 0.49%` pTBR<70, `8/9` runs at `0.00%` pTBR<70):

| Patient | Mode | MPC Before sTIR / pTBR70 / pMin | **MPC After sTIR / pTBR70 / pMin** | Classic SMB sTIR / pTBR70 / pMin |
|---|---|---:|---:|---:|
| `adult#001` | Announced + Wizard | 98.8% / 0.37% / 68.2 | **99.3% / 0.49% / 68.0** | 99.6% / 0.00% / 72.4 |
| `adult#001` | Announced SMB-only | 98.8% / 0.25% / 69.0 | **98.9% / 0.00% / 70.1** | 98.7% / 0.00% / 71.3 |
| `adult#001` | Unannounced UAM | 99.0% / 0.00% / 72.2 | **99.0% / 0.00% / 72.3** | 97.6% / 0.00% / 70.0 |
| `adult#002` | Announced + Wizard | 100.0% / 0.00% / 86.8 | **100.0% / 0.00% / 88.8** | 100.0% / 0.00% / 80.6 |
| `adult#002` | Announced SMB-only | 100.0% / 0.00% / 83.6 | **100.0% / 0.00% / 86.3** | 100.0% / 0.00% / 79.1 |
| `adult#002` | Unannounced UAM | 100.0% / 0.00% / 90.1 | **100.0% / 0.00% / 90.7** | 100.0% / 0.00% / 78.2 |
| `adult#003` | Announced + Wizard | 99.5% / 0.49% / 69.6 | **100.0% / 0.00% / 73.6** | 100.0% / 0.00% / 79.7 |
| `adult#003` | Announced SMB-only | 100.0% / 0.00% / 77.3 | **100.0% / 0.00% / 77.5** | 100.0% / 0.00% / 79.6 |
| `adult#003` | Unannounced UAM | 99.8% / 0.00% / 81.1 | **99.8% / 0.00% / 82.7** | 100.0% / 0.00% / 79.1 |

## 7. Remaining Honest Limitations

- **`extreme-slow-pk` (`T90 = 489 min`):** Still trails Oref1 Classic SMB by `-4.0 pp` on static Extreme Stress (`92.6%` vs `96.5%`, `pMin = 88.6` vs `76.0`) and `-1.9 pp` on Messy Wizard Chaos (`+1.3 pp` ahead on Messy SMB-only Chaos, with `-2.68 pp` lower pTBR<70) because the 2-compartment Hovorka prior keeps a conservative post-peak safety margin against very long insulin tails.
- **Unannounced UAM under severe positive CGM drift + exercise (`jacobs-ref` Chaos UAM):** When AR(1) CGM error drifts `+30–40 mg/dL` positive right before a `+55%` exercise + `+18%` evening surge on an aggressively miscalibrated (`-14%`) profile, no insulin-only controller can observe the positive sensor bias; Hovorka MPC matches Classic SMB on mean UAM pTIR (`65.9%` vs `65.9%`) with lower mean pTBR<70 (`3.91%` vs `4.11%`) and lower pTBR<54 (`1.18%` vs `1.29%`).
