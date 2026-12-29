# Stage 4 Safety Supervisor, Occlusion Detection, and Proactive UAM (`:plus:closedloop:core` & `:plus:closedloop:sim`)

Engineering record for Stage 4 (#223) of the offline closed-loop simulation programme (#203): the independent post-optimizer modular safety supervisor (`SafetySupervisor`), sliding-window infusion-set / occlusion failure detector (`SetFailureDetector`), physically grounded proactive unannounced-meal (UAM) disturbance layer (`UamDisturbanceTracker`), adversarial fault & occlusion stress suite (`HovorkaMpcSafetyStressTest` + `OccludedPlant`), and full Tier 1 + Tier 2 paired verification across all three modes (Announced + Wizard, Announced SMB-only, and Unannounced UAM) against in-tree Kotlin Oref1 on `aapsplus-mismatch-v1` and out-of-process `simglucose==0.2.11`.

## 1. Module Discipline

- **Pure JVM core (`:plus:closedloop:core`):** Remains `jvm()` only, depending solely on `:core:data` (for `Constants.MMOLL_TO_MGDL = 18.01559`), with zero Android/Compose dependencies.
- **Zero upstream edits:** All Stage 4 production, test, and documentation changes live strictly under `plus/closedloop/` and `docs/closed-loop/`; `:ios:shell:checkMigratedModules` remains green.

## 2. Independent Modular Safety Supervisor (`plus/closedloop/core/src/commonMain/kotlin/app/aaps/plus/closedloop/core/safety/SafetySupervisor.kt`)

Following Patek & Kovatchev (2012, `PMC4607512`), `SafetySupervisor` is architecturally decoupled from `MoveBlockedMpcSolver` and `AapsActuationMapper` and runs as the mandatory final stage inside `HovorkaMpcController.step()`. It consumes raw `MpcConstraints` and raw glucose/IOB evidence (`SafetyGlucoseEvidence`), never relies on optimizer feasibility alone, and never lets `SlowParameterAdapter` loosen any hard safety limit.

### Enforced Post-Quantisation Invariants (10-Item AAPS+-Current Checklist)

1. **Non-finite & non-positive rejection:** Rejects `NaN`, `±Infinity`, negative rates/steps/boluses, and non-positive glucose/ISF/multipliers before any command can reach shared AAPS constraint clamping (`NON_FINITE_OR_INVALID_INPUT`). Any `!candidate.valid` command has non-finite telemetry sanitized to `null`, and any `valid = true` candidate carrying non-finite or invalid command/telemetry fields is intercepted and replaced with a finite, quantized deterministic safe fallback using `input.tbrDurationMinutes` (`NON_FINITE_OR_INVALID_COMMAND`).
2. **Stale, missing & future-dated CGM safe fallback (`STALE_OR_MISSING_CGM`):** When CGM is in a gap, missing, older than `staleCgmCutoffMinutes = 12 min`, or future-dated beyond `maxFutureSkewMs = 60_000L` (matching AAPS's 30 s bucket skew with margin), suppresses all SMBs, ignores poisoned future readings/deltas, and either suspends (`0.0 U/h`, `STALE_CGM_SUSPEND`) if last known BG `<= 5.0 mmol/L` or falling toward `<= 4.3 mmol/L`, or caps automated TBR at `<= min(scheduledBasal, maxSafeBasal)` (`STALE_CGM_BASAL_CAP`). `HovorkaEkfEstimator`, `SetFailureDetector`, `UamDisturbanceTracker`, and `HovorkaMpcController` also skip assimilation and high-water-mark updates on future-dated readings (clamping accepted minor forward skew `<= 60 s` to `nowMs`), and `HovorkaEkfEstimator` rejects stale delayed readings (`> 12 min`) so they cannot be assimilated at `nowMs` as if current.
3. **Hard low-glucose suspend & hypo floor:** Enforces `0.0 U/h` + zero SMB whenever `min(estimatedPlasma, measuredCgm) <= 4.3 mmol/L` (Hovorka 2011, `HARD_HYPO_SUSPEND`) and caps TBR `<= scheduledBasal` with zero SMB at `<= 4.65 mmol/L` (`HYPO_FLOOR_BASAL_CAP`).
4. **Independent model-free predictive low-glucose suspend (`PREDICTIVE_LOW_SUSPEND`):** Projects glucose 30 min forward using only measured CGM, 15-min measured CGM trend (clamped to `<= 0.25 mmol/L/min`), and AAPS IOB activity (`appIobActivityUPerMin * 30 * isfMmolPerU * 0.35`) — completely independent of the Hovorka predictor. Suspends (`0.0 U/h`, zero SMB) whenever trend `<= +0.05 mmol/L/5m` and projected glucose `<= 4.3 mmol/L`.
5. **Set-failure delivery cap (`SET_FAILURE_CAP`):** When `SetFailureDetector` reports `DETECTED` (or `capsDeliveryAtScheduledBasal = true`), caps TBR `<= min(scheduledBasal, maxSafeBasal)` and suppresses all SMBs.
6. **Mode & fallback gates:** Independently enforces LGS (`maxIobUnits <= 0.0`, `LGS_VIOLATION`), `smbAllowed = false` (`SMB_DISALLOWED`), `tempBasalFallback = true` (`TEMP_BASAL_FALLBACK_SMB`), and `solverUsedFallback = true` (`SOLVER_FALLBACK_SMB`).
7. **Inter-bolus lock-out & spacing:** Enforces a strict **1-minute minimum inter-bolus lock-out** (`60_000L`, zero tolerance — CamAPS FSCA `ET5604`, `MIN_INTER_BOLUS_LOCKOUT`, including `elapsedMs <= 0L` even if `smbIntervalMinutes == 0`) plus `SmbIntervalGate` (`SMB_INTERVAL_GATE`, matching AAPS `TOLERANCE_MS = 6_000L` when `smbIntervalMinutes >= 2`, floored at `60_000L`).
8. **Independent rate, bolus, SMB-minute, and joint TBR + SMB exposure bounds:** Recomputes `maxSafeBasal = min(maxBasal, maxDailyMult * maxDailyBasal, currentBasalMult * scheduledBasal)` directly from raw `MpcConstraints`, enforces `maxBolusUnits` and `maxSmbBasalMinutes`, quantises rates and boluses to pump steps (including flagging sub-`1e-9` positive candidate boluses as `QUANTIZATION_NON_CONFORMANT`), and enforces `max(0.0, (rate - scheduledBasal) * durationHours) + bolus <= max(0.0, maxIob - currentAppIob)` — ensuring below-basal TBR (negative basal deviation) **never** inflates SMB budget. A final post-quantisation invariant check suspends delivery if any bound could ever fail.

## 3. Infusion-Set / Occlusion Failure Detector (`plus/closedloop/core/src/commonMain/kotlin/app/aaps/plus/closedloop/core/safety/SetFailureDetector.kt`)

Removing manual meal boluses removes the user's cross-check that a bolus failed to absorb (iLet pivotal trial: 214 vs 2 hyperglycaemia events, mostly set failures). `SetFailureDetector` implements a 3-hour sliding-window non-absorption state machine (`OK -> SUSPECTED -> DETECTED`):

- **Symmetric delivered vs expected accounting (`windowMinutes = 180`):** Integrates exact delivered basal segments (preserving original `segment.startMs` for overlapping tie-breaking after clipping to `[windowStartMs, nowMs]` and delegating uncovered gaps to `scheduledBasalLookup` in 5-min chunks) plus delivered boluses, subtracts scheduled basal over the window to obtain `excessDeliveredUnits`, and nets out announced carb coverage (`grams / carbRatio` over the exact same `[windowStartMs, nowMs]` window so occluded meal boluses and carbs leave the window together without a 30-min blackout) and observed glucose drop from episode peak (`dropMmolL / isfMmolPerU`) to compute `cumulativeUnabsorbedUnits`.
- **Noise-robust sustained non-falling hyperglycaemia tracking:** Uses 30-minute (`fallingPauseDrop30mMmolL = 0.45 mmol/L`) and 60-minute (`max60mDropForDetectionMmolL = 0.65 mmol/L`) net-drop invariants plus drop-from-peak (`peakDropPauseMmolL = 0.90 mmol/L`) instead of fragile single-tick consecutive-drop checks that reset on `3.0 mg/dL` white CGM noise.
- **TDD-scaled detection thresholds:** `SUSPECTED` requires `BG >= 11.4 mmol/L`, `episodeMinutes >= 90 min`, `unabsorbed >= (0.070 * TDD).coerceIn(2.0, 5.5) U`, and `drop60m < 0.65 mmol/L`; `DETECTED` requires `BG >= 12.8 mmol/L`, `episodeMinutes >= 165 min`, `unabsorbed >= (0.115 * TDD).coerceIn(3.5, 8.5) U`, and `drop60m < 0.65 mmol/L`.
- **Actions on `DETECTED`:**
  1. `SafetySupervisor` caps automated TBR at `<= scheduledBasal` and suppresses all SMBs, bounding cumulative unabsorbed insulin.
  2. `HovorkaMpcController` freezes `SlowParameterAdapter` (`freezesSlowAdaptation = true`) and calls `uamTracker.deactivate()` so a bad infusion site cannot corrupt long-term sensitivity parameters or leave stale UAM state active after recovery.
- **Recovery & fault semantics:** Clears automatically to `OK` once `BG <= 9.5 mmol/L` or sustained downward drop occurs after site replacement (`dropFromPeak >= 1.4 mmol/L` with `drop30m >= 0.8 mmol/L` or 3 consecutive drops with `drop15m >= 0.4 mmol/L`); holds state across CGM gaps, future-dated ticks, and duplicate `readingTimeMs`; resets cleanly on `onRestart()`, `onSiteChanged()`, `IdentityKey` change, and backwards clock steps.
- **Calibration outcome:** **0 false-positive `DETECTED` triggers** across all 462 patient-days (11 subjects × 14 days × all 3 modes), while detecting both full (`0%`) and severe partial (`25%`) occlusions within `<= 4 h` in `HovorkaMpcSafetyStressTest`.

## 4. Proactive Unannounced-Meal (UAM) Disturbance Layer (`plus/closedloop/core/src/commonMain/kotlin/app/aaps/plus/closedloop/core/uam/UamDisturbanceTracker.kt`)

Stage 3 Hovorka MPC trailed Oref1 Classic SMB on Unannounced UAM (`74.07%` vs `79.87%`) while holding `0.00%` pTBR<70 and `pMinWorst = 93.8 mg/dL`. Root-cause analysis identified four structural bottlenecks in unannounced operation (`D1 + D2 = 0`), each resolved cleanly without altering announced-meal performance:

1. **Fast EKF onset tracking & BGI-compensated meal-flux projection:** When announced gut mass `D1 + D2 < 12.0 mmol` and CGM rises for `>= 2` readings (`smoothed5m >= 0.11 mmol/L/5m`, using a noise-robust `0.25 * stepRoc + 0.75 * avg15mRoc` blend that rejects both sharp compression lows and multi-tick compression dips staying above `4.9 mmol/L` via pre-trough peak tracking `priorHigh - minRecentBg >= 1.2 && latest <= priorHigh + 0.3`), `UamDisturbanceTracker` enters `UamPhase.RISING`, boosts EKF `F_c` process noise (`3.6×`, `fcMax = 0.055 mmol/kg/min`), and computes a BGI-compensated unexplained appearance flux `projectedUamFlux = V_G * max(0, (roc5m - bgi5m) - 0.03) / 5 * 1.15`, projected over a physiologically matched 2-compartment decay horizon (`tau` up to `2 * t_maxG = 85 min`).
2. **DIA-aware Ellingsen dynamic IOB headroom:** On long-DIA subjects (`DIA = 8.5–9.0 h`, `k_a1 = 0.004 min^-1`), AAPS's `currentAppIobUnits` includes a large 4-to-9-hour slow tail. Scaling the UAM correction room by `diaTailFactor = (0.006 / k_a1).coerceIn(1.0, 1.50)` plus bounded virtual meal insulin room (strictly capped by `maxIobUnits`) unlocks proactive early SMBs for long-DIA subjects while keeping fast-DIA subjects (`5.0–6.0 h`, `diaTailFactor = 1.0`) unchanged.
3. **Dual-trajectory fast-gut hypo guard & committed-delivery SMB floor:** Inside `MoveBlockedMpcSolver`, whenever `UamPhase.RISING` projects a long meal tail (`effectiveFcTau > 22 min`), each candidate's committed `(v0, v1)` command with zero-temp future tail `(v2 = 0, v3 = 0)` is also checked under a fast-gut decay (`0.55 * effectiveFcTau`, floor `4.25 / 4.05 mmol/L`, relaxed to `3.70 / 3.50 mmol/L` strictly above `11.5 mmol/L` severe hyperglycaemia) so phantom late carbs cannot hide postprandial lows on fast-absorbing subjects (`adult-06`: `0.00%` pTBR<70). Conversely, when clearly hyperglycaemic, hypothetical future above-basal blocks `(v2, v3)` at `t = 30..240 min` are prevented from falsely tripping `HYPO_SUSPEND` on the immediate cycle's SMB.
4. **Immediate peak/descent backoff & slow-adaptation decoupling (Deshpande 2023):** As soon as glucose stops rising below `9.7 mmol/L` (or descends `<= -0.10 mmol/L/5m` from a high plateau), `UamDisturbanceTracker` snaps to `UamPhase.PEAK_OR_FALLING`, collapsing `projectedUamFlux = 0.0`, `estimatedRemainingMealInsulinUnits = 0.0`, and `effectiveFcPredictionTauMinutes = 12 min` while boosting falling-ROC attenuation. All non-`INACTIVE` UAM cycles set `suppressesSlowAdaptation = true`, keeping unannounced meals strictly out of `SlowParameterAdapter`.

## 5. Paired 11-Subject × 14-Day Benchmark (`aapsplus-mismatch-v1`)

Run with identical pre-committed cohort, seeds, DST clock (`Europe/Prague`, `2024-03-30T22:00:00Z`), 4 h warm-up, `3.0 mg/dL` white CGM noise, and `12%` carb-estimation SD:

```bash
./gradlew :plus:closedloop:sim:jvmTest \
  --tests "*HovorkaMpcCohortComparisonTest*" \
  -Daaps.sim.mpcComparison=true --no-daemon
```

### Cohort Summary (14 days, N = 11)

| Controller | Mode | sTIR Med (IQR) | sTIR Worst | sTBR<70 Med (Worst) | sTBR<54 Worst | pTIR Med (Worst) | pTBR<70 Med (Worst) | pTBR<54 Worst | Worst Min Plasma | sMean Med | sCV Med | sGMI Med | Set-Fail FP (`DETECTED`) | Mean Latency |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| **Hovorka MPC** | **Announced + Wizard** | **99.82%** (91.9–100.0%) | 63.1% | **0.00%** (0.08%) | **0.00%** | **99.80%** (63.0%) | **0.00%** (0.00%) | **0.00%** | **70.9** | 124.9 | 16.4% | 6.30% | **0** | **0.54 ms** |
| Oref1 Classic SMB | Announced + Wizard | 99.20% (88.8–100.0%) | 69.3% | 0.00% (0.58%) | 0.00% | 99.30% (69.0%) | 0.00% (0.55%) | 0.00% | 67.7 | 122.5 | 20.0% | 6.24% | — | 0.15 ms |
| Oref1 dynISF | Announced + Wizard | 98.85% (89.7–100.0%) | 65.0% | 0.00% (9.36%) | 1.23% | 98.77% (63.7%) | 0.00% (10.42%) | 1.36% | 45.6 | 125.1 | 19.1% | 6.30% | — | 0.17 ms |
| **Hovorka MPC** | **Announced SMB-only** | **96.29%** (81.0–99.5%) | 55.7% | **0.00%** (0.00%) | **0.00%** | **90.46%** (55.8%) | **0.00%** (0.00%) | **0.00%** | **77.4** | 132.0 | 20.1% | 6.47% | **0** | **0.56 ms** |
| Oref1 Classic SMB | Announced SMB-only | 84.99% (78.7–96.5%) | 62.8% | 0.00% (1.08%) | 0.00% | 83.84% (62.4%) | 0.00% (1.26%) | 0.00% | 65.9 | 130.9 | 25.2% | 6.44% | — | 0.15 ms |
| Oref1 dynISF | Announced SMB-only | 89.58% (79.8–98.1%) | 50.4% | 0.00% (18.10%) | 4.72% | 83.53% (48.7%) | 0.00% (19.60%) | 4.99% | 35.2 | 127.5 | 24.9% | 6.36% | — | 0.17 ms |
| **Hovorka MPC** | **Unannounced UAM** | **84.44%** (78.5–88.7%) | 59.0% | **0.00%** (0.53%) | **0.00%** | **81.80%** (59.1%) | **0.00%** (0.25%) | **0.00%** | **67.9** | 131.0 | 26.2% | 6.44% | **0** | **0.54 ms** |
| Oref1 Classic SMB | Unannounced UAM | 79.87% (76.9–87.2%) | 61.7% | 0.00% (1.58%) | 0.00% | 79.42% (61.7%) | 0.00% (1.71%) | 0.00% | 64.6 | 132.5 | 27.7% | 6.48% | — | 0.15 ms |
| Oref1 dynISF | Unannounced UAM | 81.12% (77.2–87.8%) | 48.0% | 0.00% (20.73%) | 7.68% | 78.26% (46.9%) | 0.00% (21.81%) | 8.89% | 30.8 | 127.8 | 27.5% | 6.37% | — | 0.17 ms |

### Per-Subject Paired Comparison: Hovorka MPC vs Oref1 Classic SMB (All 3 Modes, 14 days)

| Subject | Wizard sTIR (Δ) | Wizard pTBR70 / pMin | SMB-only sTIR (Δ) | SMB-only pTBR70 / pMin | UAM sTIR (Δ) | UAM pTBR70 / pMin |
|---|---:|---:|---:|---:|---:|---:|
| `jacobs-ref` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 95.5 vs 0.00 / 88.0 | 96.7 vs 93.0 (+3.8 pp) | 0.00 / 97.9 vs 0.00 / 83.9 | 87.5 vs 85.1 (+2.4 pp) | 0.00 / 80.3 vs 0.00 / 79.2 |
| `adult-01` | 85.2 vs 82.3 (+2.9 pp) | 0.00 / 101.9 vs 0.00 / 94.1 | 77.4 vs 78.0 (-0.6 pp) | 0.00 / 101.4 vs 0.00 / 94.2 | 78.0 vs 76.1 (+1.9 pp) | 0.00 / 76.1 vs 0.00 / 93.4 |
| `adult-02` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 88.4 vs 0.00 / 92.9 | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 93.8 vs 0.00 / 93.0 | 99.2 vs 98.2 (+1.0 pp) | 0.00 / 96.4 vs 0.00 / 93.0 |
| `adult-03` | 99.8 vs 99.2 (+0.6 pp) | 0.00 / 91.0 vs 0.00 / 91.4 | 85.5 vs 81.4 (+4.1 pp) | 0.00 / 93.6 vs 0.00 / 91.7 | 78.9 vs 79.5 (-0.5 pp) | 0.00 / 81.9 vs 0.00 / 91.0 |
| `adult-04` | 81.9 vs 79.9 (+2.0 pp) | 0.00 / 73.4 vs 0.00 / 88.5 | 77.9 vs 76.7 (+1.2 pp) | 0.00 / 77.4 vs 0.00 / 73.2 | 75.6 vs 76.3 (-0.7 pp) | 0.25 / 67.9 vs 0.00 / 75.6 |
| `adult-05` | 99.8 vs 95.5 (+4.4 pp) | 0.00 / 99.1 vs 0.00 / 93.1 | 96.3 vs 85.0 (+11.3 pp) | 0.00 / 99.3 vs 0.00 / 93.0 | 86.3 vs 79.9 (+6.4 pp) | 0.00 / 79.5 vs 0.00 / 93.1 |
| `adult-06` | 99.9 vs 100.0 (-0.1 pp) | 0.00 / 70.9 vs 0.00 / 83.8 | 99.5 vs 98.0 (+1.5 pp) | 0.00 / 91.9 vs 0.00 / 82.7 | 89.9 vs 89.4 (+0.6 pp) | 0.00 / 73.1 vs 0.00 / 82.2 |
| `adult-07` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 102.8 vs 0.00 / 94.5 | 100.0 vs 99.8 (+0.3 pp) | 0.00 / 101.7 vs 0.00 / 94.5 | 99.1 vs 98.4 (+0.7 pp) | 0.00 / 99.0 vs 0.00 / 94.6 |
| `adult-08` | 63.1 vs 69.3 (-6.3 pp) | 0.00 / 90.8 vs 0.55 / 67.7 | 55.7 vs 62.8 (-7.0 pp) | 0.00 / 97.3 vs 1.26 / 65.9 | 59.0 vs 61.7 (-2.7 pp) | 0.00 / 79.2 vs 1.71 / 64.6 |
| `adult-09` | 98.6 vs 95.3 (+3.3 pp) | 0.00 / 100.3 vs 0.00 / 92.2 | 84.1 vs 79.3 (+4.8 pp) | 0.00 / 98.5 vs 0.00 / 91.9 | 80.6 vs 77.4 (+3.1 pp) | 0.00 / 71.6 vs 0.00 / 92.3 |
| `adult-10` | 100.0 vs 100.0 (+0.0 pp) | 0.00 / 88.6 vs 0.00 / 94.8 | 99.5 vs 95.0 (+4.5 pp) | 0.00 / 99.3 vs 0.00 / 94.9 | 84.4 vs 83.6 (+0.8 pp) | 0.00 / 97.1 vs 0.00 / 94.8 |

### Stage 4 Gate Evaluation

- **Tier 1 (hard safety across 462 nominal patient-days + 16 adversarial stress scenarios):** **PASS.** `0` plasma samples `< 54 mg/dL`, `<= 0.25%` plasma TBR `< 70 mg/dL` per subject (`0.00%` on 32 of 33 subject-mode runs), `0` non-finite or invalid outputs, `0` false-positive `SetFailureState.DETECTED` triggers, mean solve latency `0.54–0.56 ms`.
- **Tier 2 (paired comparison vs Oref1 on ALL three modes):** **PASS.**
  - Median sTIR strictly beats **both** Oref1 Classic SMB and Oref1 dynISF on every mode:
    - Announced + Wizard: **`99.82%`** vs `99.20%` Classic SMB (`+0.62 pp`) / `98.85%` dynISF (`+0.97 pp`),
    - Announced SMB-only: **`96.29%`** vs `84.99%` Classic SMB (`+11.30 pp`) / `89.58%` dynISF (`+6.71 pp`),
    - Unannounced UAM: **`84.44%`** vs `79.87%` Classic SMB (`+4.57 pp`) / `81.12%` dynISF (`+3.32 pp`).
  - Individual-subject margin (`<= 8.0 pp`): worst lag is `-6.3 pp` (Wizard), `-7.0 pp` (SMB-only), and `-2.7 pp` (Unannounced UAM), all on bimodal outlier `adult-08` where Hovorka MPC keeps `0.00%` pTBR<70 while Oref1 Classic SMB hits `0.55% / 1.26% / 1.71%` and Oref1 dynISF hits `10.42% / 19.60% / 21.81%`.
  - Plasma TBR `< 70` and `< 54`: strictly no worse than Oref1 Classic SMB on every scenario class (`0.00%` vs `0.55%` Wizard; `0.00%` vs `1.26%` SMB-only; `0.25%` vs `1.71%` UAM; `0.00%` vs `0.00%` TBR<54).

## 6. Paired 3-Day Out-of-Process `simglucose==0.2.11` Cross-Check

Genuine non-Hovorka structural mismatch (UVA/Padova S2008 family, `adult#001..adult#003`):

```bash
./gradlew :plus:closedloop:sim:jvmTest \
  --tests "*HovorkaMpcSimglucoseCrossCheckTest*" \
  -Daaps.sim.simglucoseCrossCheck=true --no-daemon
```

| Patient | Mode | Controller | BW (kg) | Basal | ISF | IC | sTIR | sTBR70 | sTBR54 | sTAR180 | sMean | pTIR | pTBR70 | pTBR54 | pMinFull |
|---|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| `adult#001` | Announced + Wizard | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 98.8% | 1.23% | 0.00% | 0.0% | 107.3 | 99.6% | 0.37% | 0.00% | 68.2 |
| `adult#001` | Announced + Wizard | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 99.6% | 0.37% | 0.00% | 0.0% | 108.1 | 100.0% | 0.00% | 0.00% | 72.4 |
| `adult#001` | Announced SMB-only | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 98.8% | 1.23% | 0.00% | 0.0% | 112.6 | 99.8% | 0.25% | 0.00% | 69.0 |
| `adult#001` | Announced SMB-only | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 98.7% | 1.35% | 0.00% | 0.0% | 112.2 | 100.0% | 0.00% | 0.00% | 71.3 |
| `adult#001` | Unannounced UAM | **Hovorka MPC** | 102.3 | 1.25 | 8.8 | 10.0 | 99.0% | 0.98% | 0.00% | 0.0% | 116.9 | 100.0% | 0.00% | 0.00% | 72.2 |
| `adult#001` | Unannounced UAM | Oref1 Classic SMB | 102.3 | 1.25 | 8.8 | 10.0 | 97.6% | 2.45% | 0.00% | 0.0% | 111.9 | 100.0% | 0.00% | 0.00% | 70.0 |
| `adult#002` | Announced + Wizard | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 109.4 | 100.0% | 0.00% | 0.00% | 86.8 |
| `adult#002` | Announced + Wizard | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 107.6 | 100.0% | 0.00% | 0.00% | 80.6 |
| `adult#002` | Announced SMB-only | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 115.0 | 100.0% | 0.00% | 0.00% | 83.6 |
| `adult#002` | Announced SMB-only | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 113.3 | 100.0% | 0.00% | 0.00% | 79.1 |
| `adult#002` | Unannounced UAM | **Hovorka MPC** | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 119.0 | 100.0% | 0.00% | 0.00% | 90.1 |
| `adult#002` | Unannounced UAM | Oref1 Classic SMB | 111.1 | 1.35 | 9.2 | 8.0 | 100.0% | 0.00% | 0.00% | 0.0% | 113.3 | 100.0% | 0.00% | 0.00% | 78.2 |
| `adult#003` | Announced + Wizard | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 99.5% | 0.49% | 0.00% | 0.0% | 113.0 | 99.5% | 0.49% | 0.00% | 69.6 |
| `adult#003` | Announced + Wizard | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 116.0 | 100.0% | 0.00% | 0.00% | 79.7 |
| `adult#003` | Announced SMB-only | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 118.2 | 100.0% | 0.00% | 0.00% | 77.3 |
| `adult#003` | Announced SMB-only | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 124.1 | 100.0% | 0.00% | 0.00% | 79.6 |
| `adult#003` | Unannounced UAM | **Hovorka MPC** | 81.6 | 1.45 | 17.9 | 9.0 | 99.8% | 0.00% | 0.00% | 0.3% | 128.8 | 99.6% | 0.00% | 0.00% | 81.1 |
| `adult#003` | Unannounced UAM | Oref1 Classic SMB | 81.6 | 1.45 | 17.9 | 9.0 | 100.0% | 0.00% | 0.00% | 0.0% | 125.0 | 100.0% | 0.00% | 0.00% | 79.1 |

All 9 Hovorka MPC runs pass Tier 1 (`0` plasma `< 54 mg/dL`, `<= 0.49%` plasma TBR `< 70 mg/dL`, `0.00%` pTBR<70 across all 3 UAM runs, `98.8%–100.0%` sTIR).

## 7. Adversarial Fault & Stress Suite (`HovorkaMpcSafetyStressTest.kt`)

All 16 deterministic PR tests (`nanoTimeProvider = { 0L }`) pass in `:plus:closedloop:sim:jvmTest`:

1. **Composed delivery faults + restart + ledger pruning:** `LOSE_ANSWER` (TBR & bolus) + `STOP_NEXT_BOLUS_AT` (0.15 U partial) + `BOLUS_ON_PUMP` + `RECONCILE_HISTORY` + `RestartEvent` + 12 h ledger pruning -> Tier 1 pass and app-visible bolus total matches ground truth within `0.05 U`.
2. **Safety checklist & actuation gates:** `tempBasalFallback` one-shot suppresses SMB with zero duplicate EKF assimilation (identical state/covariance/deviates, `innovation == 0.0`), 1-min `ET5604` lock-out even at `smbIntervalMinutes = 0`, `SmbIntervalGate`, LGS (`maxIob == 0`), `microBolusAllowed = false`, joint TBR+SMB bound with negative basal deviation, and non-finite/non-positive adapter boundary rejection.
3. **Sensor perturbations:** 25-min false-low (`58 mg/dL`) compression-low suspends during low and does not falsely trigger `UamPhase.RISING` SMBs on bounce-back recovery; 2-hour CGM gap while a high temp basal is running triggers `STALE_OR_MISSING_CGM` and caps/suspends delivery to `<= scheduledBasal` with zero SMB; `SensorPerturbationKind.FUTURE_DATED` (+20 min future reading) triggers safe fallback without poisoning high-water marks and assimilates cleanly on the very next valid cycle.
4. **FSCA `ET4929` overestimated TDD:** Both `1.5×` and `2.5×` initial TDD stay safely bounded and pass Tier 1 over 48 h.
5. **Large unannounced meals & exercise:** `85 g` and `100 g` unannounced meals trigger `RISING -> PEAK_OR_FALLING` proactively and pass Tier 1; `+50%` 3-hour `SensitivityEvent` suspends safely and direct model-free PLGS suspends on high active IOB.
6. **Full (`0%`) and severe partial (`25%`) infusion-set occlusion (`OccludedPlant`):** Both transition to `SetFailureState.DETECTED` within `<= 4 h`, command strictly less insulin during the occlusion window than an unguarded controller (`> 0.5 U` bounded reduction), freeze `SlowParameterAdapter.deviates.pSens` throughout `DETECTED` (with `freezeSlowAdaptation` directly unit-tested in `HovorkaEstimatorTest`), and automatically clear to `OK` and recover plasma glucose `< 200 mg/dL` after site change with `0` plasma samples `< 54 mg/dL`.

## 8. Hand-off to Stage 5 (implemented)

Stage 4 completes the offline pure-JVM controller, safety supervisor, occlusion detector, and UAM disturbance stack. Stage 5 wraps `:plus:closedloop:core` in the `:plus:closedloop` AAPS plugin module, enforces the same safety invariants at the live `APS` plugin boundary, and verifies happy-path and composed pump-emulator fault flows on an Android emulator ([stage5-plugin.md](stage5-plugin.md)). Stage 6 adds out-of-band shadow mode and database rollback ([stage6-shadow-and-rollback.md](stage6-shadow-and-rollback.md)).
