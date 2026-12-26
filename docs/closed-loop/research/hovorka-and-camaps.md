# Hovorka model and the Cambridge / CamAPS algorithm: what is published

Literature foundation for a prospective fully closed-loop controller. Companion to
`docs/closed-loop/inherited/SPEC.md`; this document verifies, corrects and extends that spec rather than
repeating it. Retrieval date for every source below: **2026-12-26**.

## 0. Conventions and provenance

- **PUBLIC** = stated in the cited source. **INFERENCE** = reasoning of this document, not of any source.
- Units are given for every equation and parameter. Historical parameter sets below are **population priors or
  simulator sampling distributions**. None is a patient default, a dose limit or a startup value.
- Where only an abstract was reachable, the entry says so and no claim is made about the body text.
- Three primary documents were downloaded and converted locally; SHA-256 recorded so a later reader can
  confirm the same bytes:

| Document | URL | SHA-256 |
|---|---|---|
| Hovorka 2004, IOP typeset, 16 pp | [stat.yale.edu mirror](http://www.stat.yale.edu/~jtc5/diabetes/NonlinearModelPredictiveControl_Hovorka_04.pdf) | `8009f009ef7b826ee143fd656d33626f8ea1b075b7ba93636f027bd6d80c1bda` |
| CamAPS FX User Instructions (mmol/L, commercial), 114 pp | [camdiab.user.manual S3](https://s3-eu-west-1.amazonaws.com/camdiab.user.manual/user_manual_fx_mmoll_commercial.pdf) | `b9654d8c341d5112502e571a550778b5ccd45f497d0d6f2543f3c8ea112d3353` |
| CamAPS FX Summary of Safety and Clinical Performance, RevL, 45 pp | [camdiab.user.manual S3](https://s3.eu-west-1.amazonaws.com/camdiab.user.manual/APCam-FX\(FX\)-D47_SSP_EN.pdf) | `ba4dd8f83b40d0dd1ee846c11ebf6ce503c5f84e1541069238f4aed89587f8e6` |

The Hovorka 2004 file is a third-party mirror of the publisher's typeset article (header `Physiol. Meas. 25
(2004) 905–920`, `PII: S0967-3334(04)80244-2`, DOI [10.1088/0967-3334/25/4/010](https://doi.org/10.1088/0967-3334/25/4/010)).
It is **not** publisher-hosted; SPEC.md's ledger entry `SRC-PUB-MATH-0006` recorded this paper as
`ABSTRACT-AND-METADATA-ONLY`. That status can now be upgraded, with the provenance caveat that the copy is a
university-hosted mirror rather than an authorised reproduction. Page numbers below refer to the printed
pagination 905–920.

---

## 1. The Hovorka model against the primary text

### 1.1 What Hovorka 2004 actually prints

Equation numbers are the paper's own. `G = Q1/V_G` and `y(t) = G(t)`.

```text
(1)  dQ1/dt = −[F01c/(V_G·G) + x1]·Q1 + k12·Q2 − F_R + U_G + EGP0·[1 − x3]
     dQ2/dt = x1·Q1 − [k12 + x2]·Q2

(2)  F01c = F01                 if G ≥ 4.5 mmol/L
          = F01·G/4.5           otherwise

(3)  F_R  = 0.003·(G − 9)·V_G   if G ≥ 9 mmol/L
          = 0                   otherwise

(4)  U_G(t) = D_G·A_G·t·e^(−t/t_maxG) / t_maxG²

(5)  dS1/dt = u(t) − S1/t_maxI
     dS2/dt = S1/t_maxI − S2/t_maxI          U_I = S2/t_maxI

(6)  dI/dt  = U_I/V_I − k_e·I

(7)  dx_i/dt = −k_ai·x_i + k_bi·I,   i = 1,2,3
```

Units, from the paper's tables and dimensional closure: `Q1,Q2` mmol; `G` mmol/L; `V_G` L; `F01c, F_R, U_G,
EGP` mmol/min; `D_G` mmol; `A_G` dimensionless; `t_maxG, t_maxI` min; `S1,S2` mU; `u, U_I` mU/min; `I` mU/L;
`V_I` L; `k_e, k12, k_ai` min⁻¹; `x1,x2` min⁻¹; `x3` dimensionless; `k_b1,k_b2` L·mU⁻¹·min⁻², `k_b3`
L·mU⁻¹·min⁻¹. (PUBLIC for the equations and tabulated units; the per-symbol unit closure is INFERENCE where
the paper does not print a unit, which it does not for `k_bi`.)

### 1.2 SPEC.md's two inferred corrections are both confirmed by the primary text

| SPEC.md claim | Status after reading Hovorka 2004 |
|---|---|
| `CLM-PUB-MATH-0016` — EGP is suppression, `EGP0(1 − x3)`, and Wilinska 2010's `[1 + x3]` is a typo | **Confirmed, now PUBLIC.** Eq (1) p. 907 prints `EGP0[1 − x3(t)]`. Upgrade from INFERENCE. |
| `CLM-PUB-MATH-0017` — Pompa's `EGP0 = 0.161·BoW` is a dropped-zero misprint for `0.0161·BoW` | **Confirmed, now PUBLIC.** Table 2 p. 909 prints `EGP0 … 0.0161 mmol kg⁻¹ min⁻¹`. Upgrade from INFERENCE. |
| `CLM-PUB-MATH-0011` — Wilinska 2010's plasma-insulin equation is misprinted; intended `dI/dt = S2/(t_maxI·V_I) − k_e·I` | **Confirmed, now PUBLIC.** Eqs (5)–(6) p. 908 give `U_I = S2/t_maxI` and `dI/dt = U_I/V_I − k_e·I`. |
| `CLM-PUB-MATH-0015` — ambiguity over whether `k_bi` are rates or `S_i·k_ai`; SPEC adopts `dx_i/dt = −k_ai·x_i + k_bi·I`, `S_i = k_bi/k_ai` | **Confirmed, now PUBLIC.** Eq (7) p. 908 is exactly SPEC's form; Table 2 footnote b prints `*S_IT^f = k_b1/k_a1`, `*S_ID^f = k_b2/k_a2`, `*S_IE^f = k_b3/k_a3`. Wilinska 2010's table is the deviant restatement, not the primary. |

Note that `CLM-PUB-MATH-REVIEW-0003` (no publisher erratum recorded for Pompa 2021 or Wilinska 2010) still
stands. The corrections above are confirmed *against the primary source*, not issued by those publishers.

### 1.3 Where SPEC.md's restatement differs from the primary text

Four substantive differences, none of them errors in SPEC.md but all of them provenance facts an implementer
needs.

1. **The EGP floor is not in the primary.** SPEC.md writes `EGP = max(EGP0·(1 − x3), 0)`. Hovorka 2004 eq (1)
   prints no clamp. The `if EGP ≥ 0, else 0` guard appears in the Wilinska 2010 simulator restatement
   (`SRC-PUB-MATH-0007`). PUBLIC. Consequence: the clamp is a **later modelling choice**, and the value of
   `x3` at which it binds is `x3 = 1`, i.e. `I = 1/S_IE = 19.2 mU/L` at equilibrium using the Table 2 prior
   mean `S_IE = 520×10⁻⁴ (mU/L)⁻¹`. That is an ordinary postprandial insulin level, so the clamp is reachable
   in normal operation, not an edge case. (INFERENCE, arithmetic.)

2. **The non-insulin-dependent flux term is printed in a numerically fragile form.** Eq (1) writes
   `−[F01c/(V_G·G) + x1]·Q1`. Since `G = Q1/V_G`, the first part equals `F01c` identically, which is SPEC.md's
   `−F01c`. The two are algebraically the same; the printed form evaluates `0/0` as `Q1 → 0`. PUBLIC for the
   equality, INFERENCE for the numerical remark. Prefer SPEC.md's form.

3. **Gut absorption is published as a closed-form impulse response, not an ODE chain.** Eq (4) is
   `U_G(t) = D_G·A_G·t·e^(−t/t_maxG)/t_maxG²`, the response to a single meal of `D_G` mmol taken at `t = 0`.
   SPEC.md's `dD1/dt = A_G·D − D1/t_maxG`, `dD2/dt = (D1 − D2)/t_maxG`, `U_G = D2/t_maxG` is the equivalent
   state-space realisation and is what the later restatements print. They agree exactly for an impulse input;
   the ODE form additionally accepts an arbitrary ingestion-rate input and multiple overlapping meals, which
   eq (4) does not without explicit superposition. PUBLIC (both forms), INFERENCE (equivalence and the
   superposition remark).

4. **The 2004 model contains none of the simulator variants.** No dual-channel Wilinska 2005 insulin
   absorption, no `F01c = (F01/0.85)·G/(G+1)`, no `F_R = R_cl·(G − R_thr)·V_G`, no per-kg gut-appearance
   ceiling. Those enter via Wilinska 2010 and Paoletti and are alternatives, exactly as SPEC.md §Basis A
   already warns. PUBLIC.

### 1.4 Published parameter values — primary source

**Table 1, "Model constants"** (p. 909). These are fixed, not estimated.

| Symbol | Quantity | Value | Attributed to |
|---|---|---|---|
| `k12` | transfer rate | 0.066 min⁻¹ | Hovorka 2002 |
| `k_a1` | deactivation rate | 0.006 min⁻¹ | Hovorka 2002 |
| `k_a2` | deactivation rate | 0.06 min⁻¹ | Hovorka 2002 |
| `k_a3` | deactivation rate | 0.03 min⁻¹ | Hovorka 2002 |
| `k_e` | insulin elimination from plasma | 0.138 min⁻¹ | Hovorka 1993 |
| `V_I` | insulin distribution volume | 0.12 L·kg⁻¹ | Hovorka 1993 |
| `V_G` | glucose distribution volume | 0.16 L·kg⁻¹ | Hovorka 2002 |
| `A_G` | carbohydrate bioavailability | 0.8 (unitless) | Livesey 1998 |
| `t_maxG` | time-to-maximum of CHO absorption | 40 min | Livesey 1998 |

**Table 2, "Model parameters"** (p. 909). The paper labels these "Mean value of the parameter for the purpose
of Bayesian parameter estimation" — i.e. **prior means, not defaults**. Its cited source, Hovorka et al. 2002
(*Am J Physiol Endocrinol Metab* 282:E992–E1007, Table 1), publishes individual estimates, SEs, and pairwise
correlations (`r = 0.82, 0.58, 0.50`) for 6 **healthy lean non-diabetic males** — which is why Table 2's
sensitivities (`51.2e-4`, `8.2e-4`, `520e-4`) are ~2–3× higher than Wilinska 2010's T1D population means
(`18.41e-4`, `5.05e-4`, `190e-4` in `equations.jsonl`).

| Symbol | Quantity | Value |
|---|---|---|
| `*S_IT^f` | insulin sensitivity of distribution/transport | 51.2×10⁻⁴ min⁻¹ per mU·L⁻¹ |
| `*S_ID^f` | insulin sensitivity of disposal | 8.2×10⁻⁴ min⁻¹ per mU·L⁻¹ |
| `*S_IE^f` | insulin sensitivity of EGP | 520×10⁻⁴ per mU·L⁻¹ |
| `EGP0` | EGP extrapolated to zero insulin | 0.0161 mmol·kg⁻¹·min⁻¹ |
| `F01` | non-insulin-dependent glucose flux | 0.0097 mmol·kg⁻¹·min⁻¹ |
| `t_maxI` | time-to-maximum SC absorption, short-acting | 55 min |

All PUBLIC. Note `V_I`, `V_G`, `EGP0` and `F01` are **per kilogram** and must be multiplied by body weight;
SPEC.md states `V_I, V_G` in L, which is the post-multiplication unit. This confirms the independent
corroboration already in the ledger from Freil 2024 (`SRC-PUB-MATH-REVIEW-0001`): that table matches the
primary exactly on `EGP0 = 0.0161·BW`, `F01 = 0.0097·BW`, `V_G = 0.16·BW`, `k12 = 0.066`, `k_a1..3 =
0.006/0.06/0.03`.

`t_maxI = 55 min` is for Lispro. The Cambridge group's own later PK work gives `t_max ≈ 60 min` for aspart
with inter-subject CV 33% and intra-subject CV 27% (ledger `SRC-PUB-MATH-0020`, `SRC-PUB-MATH-0034`) — i.e.
the single most control-relevant parameter varies by about a third between people and by about a quarter
within one person.

### 1.5 A new internal inconsistency in the primary source

**INFERENCE, arithmetic.** Figure 7 (p. 915) traces the six estimated parameters during a clinical experiment.
Its caption states units "`EGP0` and `F01` (µmol kg⁻¹ min⁻¹)". The plotted ranges are approximately 135–165
for `EGP0` and 94–110 for `F01`. Table 2 gives prior means of 0.0161 and 0.0097 mmol·kg⁻¹·min⁻¹, i.e. **16.1
and 9.7 µmol·kg⁻¹·min⁻¹**. The figure is therefore a factor of ten larger than the table under its own stated
units. The body text on the same page says these parameters "depart not more than 15% from the population
mean", which is satisfied only if the figure's axes are read as 10⁻¹ µmol·kg⁻¹·min⁻¹ (centres ≈ 150 and ≈ 100
against means of 161 and 97). This is a plausible origin of the dropped-zero chain that reaches Pompa 2021 as
`0.161·BoW`. No erratum is recorded for Hovorka 2004 either — this is a reader's reconciliation, not a
publisher correction. Do not treat Figure 7's axis values as parameter values.

### 1.6 Scope of the 2004 model and controller — a constraint on reuse

Three statements from the primary text bear directly on whether this is a foundation for an unannounced-meal
controller. All PUBLIC.

- The stated aim is control "during fasting conditions, such as during overnight fast", combined with
  "open loop characteristics during meals (specifying manually meal related insulin bolus)" (p. 906).
- In every simulation and clinical experiment, "the information about the meal content in terms of grams of
  CHO, and the size of the prandial bolus were presented to the controller", which used eqs (4) and (5) to
  generate gut and insulin appearance rates (p. 917). Control commenced "normally three hours or earlier
  following meal ingestion".
- Validation was 15 experiments in 10 subjects over 8–10 h, with **intravenous** glucose sampling every
  15 min and SC Lispro by pump (p. 913).

The model's predictive accuracy was quantified only on data starting 240 min after food ingestion
"to avoid the effect of glucose absorption" (p. 916): RMSE grew by 0.2 mmol/L per 15 min of prediction
horizon; Clarke error grid for 15–60 min horizons gave 95% zone A / 5% zone B (n = 1674), and for horizons up
to 240 min gave 66% A / 33% B / 1% C / 0.1% E (n = 5256). **The published predictive accuracy of this model
was never measured across a meal.** (PUBLIC for the figures; the final sentence is INFERENCE from the stated
exclusion.)

The paper also states the plant's core difficulty in the terms that bound any insulin-only controller: "a long
time delay of over 90 min between insulin delivery and its peak action" (p. 917).

---

## 2. The Cambridge control algorithm as published

SPEC.md states that published Cambridge descriptions "do not provide exact cost/weights/priors/model
mixing/learning rules". **That is too strong for the 2004 version and correct for every version since.** The
2004 paper publishes the objective, the horizon, the target trajectory numerically, and the estimator
objective. What it withholds is the single tuning constant, the prior covariance, the window-selection rule
and the whole safety layer.

### 2.1 Published numerically (Hovorka 2004) — PUBLIC

**Control objective, eq (9), p. 913:**

```text
arg min       Σ_{i=1..N} [ŷ(t+i|t) − y(t+i)]²  +  (1/k_agr)·Σ_{i=1..N} [u(t+i) − u(t+i−1)]²
0 ≤ u(t+1)…u(t+N) ≤ 4
```

- `ŷ` is predicted glucose, `y(t+i)` the target trajectory, both mmol/L; `u` is insulin infusion rate in U/h.
- The second term is **move suppression on Δu**, not a penalty on `u` itself. Contrast Basis B
  (Copp–Gondhalekar–Hespanha), whose cost penalises `u²` directly. These are different regularisations with
  different steady-state behaviour.
- **Prediction horizon `N` = 4 h**, chosen as "the duration of action of subcutaneously injected short-acting
  insulin Lispro". At the 15-min step that is 16 samples.
- **Control horizon = N.** The paper optimises `u(t+1)…u(t+N)` and applies only the first element; the rest are
  discarded. There is no shorter control horizon and no terminal/blocking structure.
- `0 ≤ u ≤ 4 U/h`, attributed to "technical limitations of insulin pumps". **This is a pump constraint of
  2004, not a therapy cap** — the same category of fact as Basis B's `u_MAX = 25 U`.
- `k_agr`, the "aggressiveness constant balancing the contribution of the two components", has **no published
  value**. Only its selection criterion is published: a value was chosen that gave hypoglycaemia
  (glucose < 3.3 mmol/L) "in less than 5% out of 36 simulated cases" with "a mean fasting glucose of around
  6 mmol/L".
- Units: the first sum is (mmol/L)², the second (U/h)², so `k_agr` carries (U/h)²/(mmol/L)². Any change of
  glucose unit or sample period rescales it.

**Target trajectory, §3.3 and Figure 4, p. 912** — the asymmetric target, published with numbers:

```text
target glucose          = 6 mmol/L
start point             = measured y(t), else model estimate ŷ(t|p1…p6)
G > 8 mmol/L            → linear decline at 2 mmol/L per hour
6 < G ≤ 8 mmol/L        → linear decline at 1 mmol/L per hour
G < 6 mmol/L            → exponential rise toward target, halftime 15 min
```

The paper's rationale: the descending limb is "set to a conservative value … to reduce the risk of
undershoot", while below target "a faster exponential normalization … reflecting the need to recover faster
from low glucose values". This is the published asymmetry SPEC.md refers to, and the numbers above are the
only ones in the public record for it.

**Bayesian parameter estimation, §3.2, eq (8), p. 911–912:**

```text
arg min            Σ_{i=1..N_W} w_{t−i}·[ŷ(t−i|p1…p6) − y(t−i)]²  +  Σ_{k=1..6} p_k²
−2.5 ≤ p1…p6 ≤ 2.5
```

- Six standardised parameters `p_k ~ N(0,1)`, box-constrained to **±2.5 standard deviations**. This is the
  published form of "bounded adaptation": a hard box on the standardised prior deviate, not a rate limit.
- `w_i` is "reciprocal to the square of the measurement error (coefficient of variation of 2–9% depending on
  the source of glucose sample)".
- The prior is **multivariate log-normal** over `*S_IT^f, *S_ID^f, *S_IE^f, F01, EGP0`, obtained from the
  Hovorka 2002 IVGTT study and re-expressed as a lower-triangular transform of five independent `N(0,1)`
  deviates:
  ```text
  ln(*S_IT^f) = a11·p1 + b1
  ln(*S_ID^f) = a12·p1 + a22·p2 + b2
  ln(*S_IE^f) = a13·p1 + a23·p2 + a33·p3 + b3
  ln(F01)     = a14·p1 + a24·p2 + a34·p3 + a44·p4 + b4
  ln(EGP0)    = a15·p1 + a25·p2 + a35·p3 + a45·p4 + a55·p5 + b5
  ```
  `t_maxI` is the sixth parameter, with a log-normal prior from literature, similarly standardised.
  Because the transform is on `ln(·)`, every sampled parameter is strictly positive by construction. This
  **resolves the ambiguity flagged in SPEC.md** ("the printed exponential/lognormal transform must be
  resolved before sampling") in favour of the log-normal reading, for the controller prior. It does not
  resolve it for Wilinska 2010 Table 2, which is a separate virtual-population sampling distribution and
  still prints a Gaussian `R_cl` admitting negative clearance (`CLM-PUB-MATH-REVIEW-0010` stands).
- **Learning window lengths are 2, 4 or 12 h**, and "a running internal assessment of predictive accuracy
  determines which learning window … is to be used". The assessment itself is not described.

**Solver and timing, §3.6, p. 913:** Marquardt algorithm for both eq (8) and eq (9), iterations capped
arbitrarily at 50, convergence "normally … within 5 to 30 iterations". Runtime < 5 s on a 400 MHz x86 PC and
< 45 s on a PocketPC. Sampling and control every 15 min, with the computed rate "administered as a constant
insulin infusion over the 15 min window". The controller is structured as parameter optimizer → target
projector → dose optimizer, plus safety schemes 1–4 (Figure 3).

### 2.2 Explicitly withheld, in the primary source's own words

> "Four safety schemes are implemented, which override the model-based calculations of the insulin infusion
> rate. The description of these is beyond the scope of the present paper." (§3.5, p. 913)

PUBLIC. The discussion adds only that they exist "with the aim of preventing serious hypoglycemia events
resulting from insulin overdosing" (p. 918). Figure 3 shows them positioned between the dose optimizer and
the pump, with inputs labelled "Calculated Basal Dose", "Basal Dose" and "Minimum Dose", and two switches in
the delivery path. **The override layer of the Cambridge algorithm has never been published, in 2004 or
since.** The ledger's own search audit (`SRC-PUB-MATH-0035`) independently found no open full statement.

### 2.3 Later versions — qualitative only

Everything after 2004 is described in trial papers in prose, with version numbers but no equations. From the
ledger, plus this review:

| Version | Where described | What is stated |
|---|---|---|
| v0.02.02 | Wilinska 2009, [PMC2769888](https://pmc.ncbi.nlm.nih.gov/articles/PMC2769888/) | Kalman filter, competing models, ~2.5 h horizon, target trajectory, safety checks |
| v0.02.04–0.02.18 | Hovorka 2011, [PMC3077739](https://pmc.ncbi.nlm.nih.gov/articles/PMC3077739/) | insulin suspension at ≤ 4.3 mmol/L |
| v0.3.46 | Tauschmann 2018, [PMC6182127](https://pmc.ncbi.nlm.nih.gov/articles/PMC6182127/); Bally 2017, [PMC5379244](https://pmc.ncbi.nlm.nih.gov/articles/PMC5379244/) | 10-min cycle; treat-to-target 5.8–7.3 mmol/L; "enhanced adaptation … identification of the time of day when insulin needs are consistently lower or higher" |
| v0.3.71 (CamAPS FX / HX) | Boughton 2021, [PMC8363503](https://pmc.ncbi.nlm.nih.gov/articles/PMC8363503/); Daly 2023, [PMC9873557](https://pmc.ncbi.nlm.nih.gov/articles/PMC9873557/); Royston 2025, [PMC7617696](https://pmc.ncbi.nlm.nih.gov/articles/PMC7617696/) | 8–12 min cycle, target 5.8 (4.4–11.0) mmol/L; used in both commercial CamAPS FX HCL and CamAPS HX FCL |

**Verification gap, stated plainly:** I could not independently re-verify the Wilinska 2009 control-algorithm
description this session. PMC serves a CAPTCHA interstitial to automated clients, the article is not in the
PMC open-access subset (`pmc-prop-open-access no`), Europe PMC's `fullTextXML` and `getPdf` endpoints return
errors for it, and the SAGE site returns HTTP 403. The NCBI `efetch` route returns the abstract only. The
row above is SPEC.md's prior extraction, carried forward unverified by me.

The model-mixing / "competing models" mechanism, the Kalman filter's state and noise covariances, the
mapping from estimated parameters to the mixing weights, the time-of-day adaptation's representation,
cadence and bounds, and the relationship between the 2004 `k_agr` and later aggressiveness tuning are all
**absent from the public record in every version**.

---

## 3. CamAPS FX specifics (manufacturer and regulatory documents)

The ledger contains no manufacturer source at all. Everything in this section is new.

### 3.1 Regulatory identity and intended purpose

From the Summary of Safety and Clinical Performance, doc `APCam-FX(FX)-D47-RevL`, issued 2026-05-20, notified
body **BSI** ([PDF](https://s3.eu-west-1.amazonaws.com/camdiab.user.manual/APCam-FX\(FX\)-D47_SSP_EN.pdf)),
and the User Instructions. All PUBLIC.

> "CamAPS FX is a mobile app intended for managing glucose levels in people with type 1 diabetes, aged 1 year
> and older, using a hybrid closed-loop approach (automated basal insulin delivery with manual bolusing for
> meals) or fully closed loop approach (automated basal insulin delivery without the need for manual bolusing
> for meals)."

Target population table, SSCP §2.2:

| Field | Value |
|---|---|
| Age, hybrid closed loop | 1 year and older |
| **Age, fully closed loop** | **13 years and older** |
| Weight | 10 kg – 300 kg |
| Total daily insulin | 5 U/day – 350 U/day |

The fully-closed-loop mode is branded **CamAPS Liberty**. The SSCP revision history shows it was added to the
Intended Use at RevH, **2025-10-06**; CamDiab announced it at ATTD in March 2026 and announced commercial
launch with mylife Diabetes Care on 1 September 2026
([press release](https://camdiab.com/press-releases/liberty-260310),
[launch](https://camdiab.com/press-releases/liberty-launch)). It is a selectable mode, not a replacement for
hybrid operation, and is not indicated in pregnancy or under 13.

**SSCP §3.2 "Control algorithm" contains no mathematics whatsoever.** Its entire technical content is that
development "was initiated in 2006 at the University of Cambridge" and that the FX variant has been evaluated
in people with T1D aged 1 year and older. The EU regulatory summary therefore adds nothing to the algorithm's
public specification. This is worth recording because it closes off the "regulatory summaries" avenue named
in the research brief.

### 3.2 Initialization — what the app asks for

From User Instructions, "Entering Weight and Total Daily Insulin Dose" (p. 28–29). PUBLIC.

- Body weight, kg, **allowed range 10–300 kg in 1 kg increments**. Changeable later via Settings.
- Total daily insulin dose, "an average of TDD over the past 5 days", **allowed range 5–350 U in 1 U
  increments**.

User Instructions §10 ("Technical Information — How does it work?", p. 70) explicitly states the qualitative
mapping (matching `CLM-PUB-MATH-0022` from Wilinska 2009): body weight is used to approximate glucose and
insulin concentrations within the body, and TDD is an initial indicator of insulin sensitivity, further refined
by analysing CGM data, previously administered insulin infusion and boluses, and meal intake. PUBLIC. SSCP §4.4
(p. 11) and Field Safety Notice **ET4929** (Aug 2023) further state that an overestimated TDD causes elevated
hypoglycaemia risk for **24–72 h** (peaking day 1), with CamAPS FX gradually adapting and correcting the
overestimated TDD within **3–4 days**. The exact mathematical formula remains unpublished.

Note the structural point for our purposes: these two scalars are exactly the personalization inputs SPEC.md's
integration contract flags as having no established source in AAPS ("No body-weight source is established by
this package").

### 3.3 Target

Default **5.8 mmol/L** in Auto mode. A personal target can be enabled and set **in 30-minute steps** across
the day (User Instructions, "Setting up a Personal Glucose Target", p. 59; bolus calculator target range
4.4–11.0 mmol/L on p. 63). The Auto-mode Personal Glucose Target range is **4.4–11.0 mmol/L in 0.1 mmol/L
increments** (CamDiab/mylife specifications; Fattah et al., *JDST* 2024,
[DOI](https://doi.org/10.1177/19322968221145184)). Pregnancy uses a different target range; the app distinguishes
the pregnancy hypoglycaemia threshold (< 3.5 mmol/L) from the non-pregnancy one (< 3.9 mmol/L).

### 3.4 Meal announcement: a contradiction in the manufacturer's own documents

- The glossary defines hybrid closed loop as "closed loop modulates basal insulin and the user is required to
  bolus for meals manually".
- The Intended Purpose covers operation "without the need for manual bolusing for meals".
- A Warning in the same manual states: "When using the CamAPS FX app it is important that all boluses and
  meals are recorded within system, as to ensure these are taken into consideration by the Control Algorithm.
  Failure to record all meal/boluses could result in under/over delivery of insulin during Auto mode."

**Flagged contradiction, not resolved here.** The most likely reading is that the warning is scoped to hybrid
operation and the Liberty mode relaxes it, but the document does not say so, and the warning is not qualified
by mode. PUBLIC for all three quotes; the reconciliation would be INFERENCE and I decline to make it.

### 3.5 Boost and Ease-off

The **only published numeric specification** of Boost is in a peer-reviewed secondary analysis, not in the
manual: activation "increases automated insulin delivery by approximately 35%, while remaining
glucose-responsive" (Ware et al., *J Diabetes Sci Technol* 2024,
[PMC11307210](https://pmc.ncbi.nlm.nih.gov/articles/PMC11307210/),
[DOI](https://doi.org/10.1177/19322968221141924)). PUBLIC.

The User Instructions describe both modes qualitatively only:

| | Boost | Ease-off |
|---|---|---|
| Effect, as stated | "provides extra insulin"; "makes CamAPS FX more responsive"; still targets personal glucose, reducing or stopping insulin to prevent lows | "reduces the amount of insulin delivered"; "the algorithm targets a slightly higher glucose level. It uses more cautious settings, such as sensitivity factors" |
| Duration range | 0–12 h | 0–24 h |
| Scheduling | immediate or planned start | immediate or planned start |
| Published side effect | use beyond 9 h "can increase time spent below the target range … to over 4%" | use beyond 9 h "can increase time spent above the target range (>10.0 mmol/L) to over 30%" |
| Blocked when | `Block` setting is On | `Block` setting is On |

No percentage is given for Ease-off anywhere I could find — neither the manual, the SSCP, nor the Boost
papers quantify it. The phrase "more cautious settings, such as sensitivity factors" is the closest the
public record comes to describing the mechanism, and it does not say which quantity moves or by how much.

Real-world usage data, 7,464 users over 12 months (Royston et al., *Diabetes Technol Ther* 2025,
[PMC7617696](https://pmc.ncbi.nlm.nih.gov/articles/PMC7617696/),
[DOI](https://doi.org/10.1089/dia.2024.0298)): Boost started at mean glucose 229 ± 51 mg/dL, Ease-off at
114 ± 29 mg/dL; time < 70 mg/dL during Boost periods was median 0.0% (IQR 0.0–0.5) versus 2.1% (1.2–3.4)
during non-Boost periods; time > 180 mg/dL during Ease-off was 15 ± 14% versus 25 ± 12%; no severe
hypoglycaemia or DKA attributed to either. The earlier 76-participant analysis found time > 300 mg/dL was
1.39 percentage points **higher** on Boost days (95% CI 1.01–1.77, p < 0.001) with no difference in time
< 70 or < 54 mg/dL. Both sets of numbers are confounded by indication — these modes are activated on days
that are already going badly — and neither paper claims otherwise.

### 3.6 Field safety corrective actions

SSCP §4.4 records **five FSCAs since commercialisation in March 2020**. Three concern unintended repeated
bolus delivery: refs **ET3773** (Feb–Mar 2022, Dana) and **ET4339** (Oct 2022, YpsoPump) were repeated-bolus
events caused by **interrupted pump communication** after a bolus instruction (estimated ≤ 1:250,000); ref
**ET5604** (Oct–Dec 2023, completed 2023-12-15) was a **double bolus-countdown** bug (OS re-initiating the
countdown within a 1 s window, estimated ~1:30,000,000), mitigated by blocking duplicate countdowns, adding a
**1-minute minimum inter-bolus lock-out**, and recalling all previous app versions. One (**ET4929**, Aug 2023)
followed user error around re-initialisation with an overestimated TDD (elevated hypo risk for 24–72 h,
adapting out within 3–4 days); one (**ET8374**) concerned OS-compatibility information in the IFU. PUBLIC.

This is directly relevant to SPEC.md's delivery-boundary and partial-enactment requirements: the commercial,
notified-body-approved implementation of this algorithm shipped a duplicate-bolus defect class **twice**.

---

## 4. Clinical outcomes as a benchmark

This is the decision-relevant section. The reference metrics are the 2019 ATTD consensus
(Battelino et al., *Diabetes Care* 2019, [PMC6973648](https://pmc.ncbi.nlm.nih.gov/articles/PMC6973648/),
[DOI](https://doi.org/10.2337/dci19-0028)): for non-pregnant type 1 or type 2 diabetes, **TIR 3.9–10.0 mmol/L
> 70%**, TBR < 3.9 mmol/L **< 4%**, TBR < 3.0 mmol/L **< 1%**, TAR > 10.0 mmol/L < 25%, TAR > 13.9 mmol/L
< 5%, CV ≤ 36%. The same paper maps TIR to HbA1c: **TIR 70% ≈ HbA1c 7.0%, TIR 80% ≈ HbA1c 6.5%**.

### 4.1 With meal announcement (hybrid)

| System / trial | Population | TIR 3.9–10.0 | TBR < 3.9 | HbA1c | Source |
|---|---|---|---|---|---|
| CamAPS FX, APCam11, 12 wk RCT | T1D ≥ 6 yr, HbA1c 7.5–10% | **65 ± 8%** vs SAP 54 ± 9% | **median 2.6% (1.9–3.6)** vs 3.9% (1.7–5.3), p = 0.013 | 7.4 ± 0.6% vs 7.7 ± 0.5% | Tauschmann *Lancet* 2018 ([PMC6182127](https://pmc.ncbi.nlm.nih.gov/articles/PMC6182127/)) / SSCP §5.1.2 |
| Cambridge HCL, well-controlled adults, 4 wk RCT | T1D adults, baseline HbA1c < 7.5% | **76.2 ± 6.4%** vs SAP 65.6 ± 8.1% | reduced vs control | — | Bally *Lancet Diabetes Endocrinol* 2017 ([PMC5379244](https://pmc.ncbi.nlm.nih.gov/articles/PMC5379244/)) |
| CamAPS FX, KidsAP02 | T1D, very young children | **71.6 ± 5.9%** vs SAP 62.9 ± 9.0% | 4.9% (3.3–6.7) | 6.6 ± 0.6% | Ware *NEJM* 2022 / manual App. D Table 4 |
| CamAPS FX, real-world | T1D, N = 35,714 | median **69.6%** overall (**76.1%** in ≥ 65 yr) | — | — | Boughton *Metabologia* 2026 |
| AndroidAPS / oref1, CREATE, 24 wk RCT | T1D children & adults | **71.2%** overall (**74.5%** adults) | — | — | Burnside *NEJM* 2022 |
| oref1 / open-source AID, CLOSE IT HCL arm | T1D adults 18–70 | **69 ± 13%** (run-in 70 ± 9%) | not in abstract | ~6.8% (secondary report) | [DOI](https://doi.org/10.1177/15209156261423558), [EuropePMC](https://europepmc.org/article/MED/41681122) |
| MiniMed 780G, real-world EMEA | T1D, N = 101,629 (optimal subgroup N = 6,531 = 6.4%) | **72.3%** overall (**78.8%** optimal: GT 100 mg/dL + AIT 2 h ≥ 95%) | 2.0% overall (2.2% optimal) | — | Choudhary *DTT* 2024 ([DOI](https://doi.org/10.1089/dia.2023.0433)) |
| MiniMed 780G, single-centre real-world | T1D adults, n = 38 | 52.0 ± 14.2 → **73.4 ± 11.0%** | 2.0 → 1.0% | GMI 7.7 → 6.9% | [PMC13074138](https://pmc.ncbi.nlm.nih.gov/articles/PMC13074138/) |
| Omnipod 5, single-centre real-world (pivotal adults: 73.9%) | T1D adults, n = 94 | 51.9 ± 16.5 → **67.5 ± 11.4%** | 1.5 → 1.0% | GMI 7.6 → 7.1% | same |
| Tandem Control-IQ, single-centre real-world (pivotal adults: 71%) | T1D adults, n = 81 | 59.3 ± 16.1 → **67.0 ± 14.4%** | 1.0 → 1.0% | GMI 7.3 → 7.1% | same |
| iLet bionic pancreas (qualitative announcement only) | T1D ≥ 6 yr, 13 wk RCT, n = 219 | 51 ± 19 → **65 ± 9%** vs SC 54 ± 17% | 1.8% (1.1–2.9) | 7.9 → 7.3% | [NEJM 2022](https://doi.org/10.1056/NEJMoa2205225), Table 2 |

The single-centre real-world comparison (`PMC13074138`) is observational, non-randomised, with significant
baseline imbalance and different CGMs between arms; its authors state this "precludes confident inference of
superiority between systems based on CGM-derived outcomes". In the large EMEA 780G registry (Choudhary et al.,
*DTT* 2024, N = 101,629), the optimal-settings subgroup reaching 78.8% TIR is a self-selected 6.4% of users
(GT 100 mg/dL, AIT 2 h ≥ 95% of time), not a system-level mean.

### 4.2 Without meal announcement (fully closed loop)

| System / trial | Population | TIR 3.9–10.0 | TBR < 3.9 | Other | Source |
|---|---|---|---|---|---|
| **oref1 / open-source AID, CLOSE IT FCL arm** | T1D adults, established on AID, run-in TIR 69 ± 11% | **66 ± 8%**; adjusted difference vs HCL −2.2 pp (95% CI −6.2 to 1.7) | not in abstract | 73 randomised, 12-wk phase (primary endpoint: final 14 days); protocol allowed rescue bolus if symptomatic or >15.0 mmol/L for ≥1 h | [DOI](https://doi.org/10.1177/15209156261423558) (abstract), protocol [PMC10882371](https://pmc.ncbi.nlm.nih.gov/articles/PMC10882371/) |
| CamAPS HX + Lyumjev (ultra-rapid lispro), CLEAR | T1D adults, n = 26, HbA1c 9.2 ± 1.1% | **50.0 ± 9.6%** vs pump+CGM 36.2 ± 12.2% | 0.88% (0.51–1.55) | mean glucose 10.7 ± 1.1 mmol/L; TAR > 10.0 = 49.0 ± 9.9% | [Diabetes Care 2023](https://doi.org/10.2337/dc23-0728) — **abstract only, paywalled** |
| CamAPS HX + Fiasp, adolescents | T1D 13–19 yr, median HbA1c 8.9% | **45.2 ± 7.2%** vs pump+CGM 32.3 ± 12.8% | median 2.78% | median time > 13.9 mmol/L 28.7%; median glucose 11.1 (IQR 11.0–12.1) mmol/L | Kadiyala [DTT 2025](https://doi.org/10.1089/dia.2025.0062) |
| CamAPS HX, T1D vs T2D adults, pooled (same CLEAR T1D cohort + Daly 2023 T2D) | 52 adults (26 T1D + 26 T2D), 8 wk | — | T1D 0.86% (0.54–1.46) | **T1D time > 16.7 mmol/L median 9.3% (6.9–11.8)** vs T2D 1.8% | [PMC11571715](https://pmc.ncbi.nlm.nih.gov/articles/PMC11571715/) |
| Inreda bi-hormonal FCL (reference only — glucagon-assisted) | T1D adults | **86.6% TIR** | — | Bi-hormonal (insulin + glucagon); unavailable to insulin-only AAPS | Blauw *Diabetes Care* 2021 |

CamAPS HX fully closed loop in type 2 diabetes (dialysis cohort, Boughton 2021; outpatient, Daly 2023) is
already in the ledger as `SRC-PUB-MATH-0015/0016`; outcomes there are better than in type 1, and the pooled
analysis above quantifies why — far less marked hyperglycaemia, because residual endogenous insulin and
slower glucose excursions make the unannounced-meal problem easier. **Type 2 results do not transfer.**

### 4.3 The answer to the question, stated plainly

**Is ≥ 70% TIR with no carb entry at all reachable?** On published evidence: **not demonstrated, and only
marginally approached under one specific set of conditions.**

- The single result that comes close is CLOSE IT's fully-closed-loop arm at **66 ± 8%**, and it carries three
  qualifications that matter. It used **oref1 — the algorithm this project intends to replace** — not a
  Hovorka/MPC controller. Its participants had already reached 69–70% TIR *with* meal announcement during a
  12-week run-in, i.e. the cohort was pre-selected for AID success, and the primary endpoint covered only the
  final 14 days of each 12-week phase. And the open-access protocol (Wilkinson et al., *BMJ Open* 2024,
  [PMC10882371](https://pmc.ncbi.nlm.nih.gov/articles/PMC10882371/)) explicitly permitted manual rescue boluses
  if symptomatic or sensor glucose exceeded 15.0 mmol/L (270 mg/dL) for ≥ 1 hour, so the arm is not a strict
  zero-intervention condition. The honest reading of CLOSE IT is **not** "66% is achievable from nothing", it is
  "in people who already achieve ~70%, removing meal announcement costs about 3 percentage points".
- Every Cambridge fully-closed-loop result in type 1 diabetes lands at **45–50% TIR**, even with ultra-rapid
  insulins (Lyumjev in CLEAR, Fiasp in adolescents). Those cohorts started from HbA1c 8.9–9.2% and improved
  substantially, but did not approach 70%.
- No published insulin-only fully-closed-loop type 1 trial reports a group mean at or above 70%.

**Is ≥ 80% TIR with carb entry reachable?** On published evidence: **not as an unselected group mean.** 80% is
above the overall mean of every published AID system, commercial or open-source: CamAPS FX 65% (APCam11),
69.6% real-world median (76.1% in ≥ 65 yr), 71.6% (very young children), and 76.2% (Bally 2017, well-controlled
adults); AndroidAPS/oref1 71.2% overall / 74.5% adults (CREATE) and 69% (CLOSE IT); iLet 65%; Control-IQ 71%
(pivotal adults); Omnipod 5 73.9% (pivotal adults); MiniMed 780G 72.3% overall and 78.8% in the self-selected
6.4% optimal-settings subgroup (Choudhary 2024). It corresponds to HbA1c ≈ 6.5% by the ATTD mapping.

**What the published record suggests the binding constraint is.** Both qualitative substudies of Cambridge
fully-closed-loop use report the same complaint from participants: dissatisfaction with "the algorithm's slow
response to postprandial glucose spikes"
([adolescents](https://doi.org/10.1016/j.diabres.2025.113078)) and varied postprandial experience
([adults, PMC10979660](https://pmc.ncbi.nlm.nih.gov/articles/PMC10979660/)). That is consistent with
Hovorka 2004's own statement of "a long time delay of over 90 min between insulin delivery and its peak
action", and with the 9.3% median time above 16.7 mmol/L measured during fully closed loop in type 1 adults.
**INFERENCE:** the gap between 50% and 70% TIR without announcement is dominated by postprandial excursion
area, which is set by subcutaneous insulin pharmacokinetics and by how early a controller can detect an
unannounced rise — not primarily by the choice of model or optimiser. A better estimator does not shorten
`t_maxI`.

A middle option exists in the literature and should be on the table: simplified or qualitative meal
announcement. The iLet reaches 65% TIR on body-weight-only initialization with purely qualitative
announcements ("usual for me" / "more" / "less"), at a mean of 3.0 ± 1.2 announcements per day. The SMASH trial ([PMC11732900](https://pmc.ncbi.nlm.nih.gov/articles/PMC11732900/)) studied simplified
announcement with hybrid closed loop in youth (69.9 ± 12.4% TIR with simplified announcement vs 70.7 ± 13.0%
with carb counting, non-inferior). These cost the user far less than carbohydrate counting while retaining
feed-forward.

**A safety counterweight that does not show up in TIR.** In the iLet pivotal trial, adverse events were
244 in 126 of 219 bionic-pancreas participants versus 10 in 8 of 107 standard-care participants, including
**214 episodes of hyperglycaemia with or without ketosis versus 2**, most attributed to infusion-set failure
(note an open-label reporting asymmetry: 160 of the 214 events were coded "related to trial device", which is
not applicable in standard care with no trial device and MDI users); severe hypoglycaemia ran at 17.7 versus
10.8 events per 100 participant-years (p = 0.39, not significant).
Removing the user from the dosing loop removes the user from the *detection* loop as well. Any
unannounced-meal design has to carry its own occlusion/set-failure detection, because the human cross-check
that a bolus "didn't work" disappears with the bolus.

---

## 5. Alternatives as a base

**Copp–Gondhalekar–Hespanha min-max MPC/MHE (SPEC.md Basis B).** Credible as a formulation, weak as a base.
Its strengths are that it is fully published — realisation, cost, horizons, weights, constraints — and that
simultaneous MPC and moving-horizon estimation is a principled answer to CGM-only observability. Its
weaknesses for us are that the plant is a third-order linear transfer function personalised only by `u_TDI`,
the costed horizon is 45 minutes, the disturbance is insulin-equivalent and non-negative so it cannot
represent an unexplained fall, and the published `u_MAX = 25 U` is a data guard. It has no clinical
validation. SPEC.md already records the saddle-point and observer caveats. Best use: a published,
citable comparison formulation and a source of structure for the estimator, not the shipping controller.

**Hovorka / Cambridge NMPC.** The strongest base on clinical evidence by a wide margin — a decade of RCTs
across ages 1 to 80+, pregnancy, type 2 and dialysis, and the only algorithm with a CE-marked fully
closed-loop mode. The model and the 2004 controller objective, horizon, target trajectory and estimator
objective are all public (§2.1). The problem is §2.2 and §2.3: the safety override layer was never published,
and everything after 2004 — Kalman filter, competing models, model mixing, time-of-day adaptation,
aggressiveness tuning — is prose only. Building on this base means **reimplementing roughly the 2004 design
and inventing the entire safety layer and the whole adaptation mechanism ourselves**, with no reference
behaviour to check against. The clinical results quoted in §4 belong to the unpublished parts as much as to
the published ones.

**PID with insulin feedback (Medtronic lineage, Steil).** Not a credible base for an unannounced-meal
controller. PID acts on current error and its derivative and has no forward model, so it cannot anticipate
insulin already in the subcutaneous depot; insulin feedback was added precisely to suppress the resulting
stacking. Reported small-n Medtronic data (n = 4) show PID+IFB at mean glucose ~153 mg/dL, 70% TIR, 2% hypo
versus PID alone at 133 mg/dL, 73% TIR, 9% hypo — the trade is explicit. Its commercial descendants pair it with meal announcement: 670G was PID+IFB basal-only, and 780G added the
MD-Logic-derived fuzzy-logic auto-correction layer. Useful as evidence that explicit
insulin-exposure feedback is necessary whatever the controller; not useful as a structure. Review context:
[Endocrine Reviews 2019](https://pmc.ncbi.nlm.nih.gov/articles/PMC6821212/).

**Fuzzy logic (MD-Logic / DreaMed GlucoSitter).** Encodes clinician heuristics as rules. Credible as a
*supervisory* layer and as a source of rule structure for mode switching, not as the dosing core, because its
behaviour is defined by a rule base that we would have to author and could not verify against any published
rule set — the rule bases are not public. Reported outcomes are from small inpatient studies. For our
purposes it is strictly worse than MPC on the thing that matters: there is no prediction to constrain.

**Bi-hormonal (El-Khatib / Damiano / Russell; iLet with dasiglucagon).** The most interesting result in the
literature for an unannounced-meal design, and unavailable to us. Glucagon lets the controller dose insulin
more aggressively because it has a rescue actuator, which is exactly what relaxes the postprandial constraint
identified in §4.3. We cannot use it: AAPS drives insulin-only pumps, and a second hormone changes the
hardware, the regulatory picture and the risk model entirely. What *is* transferable is the insulin-only
iLet's architecture — body-weight-only initialization, autonomous continuous adaptation, qualitative meal
announcement, no user-initiated correction at all — and its measured outcome of 65% TIR (§4.1).

**Zone MPC (Gondhalekar / Doyle, already `SRC-PUB-MATH-0005`).** Worth re-reading as a serious candidate
rather than only as Basis B's cited source. It publishes a diurnal (time-of-day) zone, asymmetric costs, an
explicit IOB constraint, input constraints and pump discretization carry-over — i.e. it publishes the exact
pieces the Cambridge line withholds. Its plant is the same linear control-relevant model as Basis B. A
plausible hybrid is a Hovorka-structured predictor with a zone-MPC-style asymmetric cost and published IOB
constraint, rather than reconstructing an unpublished Cambridge objective.

---

## 6. Safety literature for MPC-based delivery

**Insulin-on-board as a hard constraint in the optimisation.** The canonical reference is Ellingsen et al.,
*J Diabetes Sci Technol* 2009 ([PMC2769860](https://pmc.ncbi.nlm.nih.gov/articles/PMC2769860/)), already in
the ledger as `SRC-PUB-MATH-REVIEW-0003`. IOB enters as a dynamic constraint built from the clinical
correction factor and I:C ratio against estimated insulin-action decay curves, sampled 5-minutely over 8 h,
with 6/7/8 h curves selected by glucose. The reported effect is large: hypoglycaemic events in 50% of
simulations without the constraint versus 10% with it. The ledger correctly notes the action curves are
shown only as a figure and cannot be recovered. **The design lesson is structural and reusable even though
the curves are not: the exposure limit belongs inside the optimiser as a constraint on the decision
variable, not only as a post-hoc clamp on the result.** This is a sharper statement than SPEC.md's current
"separately defined exposure/safety supervisor is still allowed and required", and the two are compatible —
constraint inside, supervisor outside.

**Time-varying IOB limits.** "Dynamic insulin on board" (*J Diabetes Sci Technol* 2013,
[PMC3879757](https://pmc.ncbi.nlm.nih.gov/articles/PMC3879757/)) adjusts the IOB bound by circadian insulin
sensitivity, reporting fewer hypoglycaemic episodes than static IOB in simulation under
insulin-sensitivity and meal-misestimate perturbations. Relevant because our adaptation design must decide
whether learned time-of-day sensitivity feeds the safety limit as well as the dosing decision. Letting
learned parameters loosen a safety bound is a coupling that needs an explicit, bounded, tested decision —
not a default.

**Asymmetric and state-dependent cost weighting instead of hard switches.** "Glucose Rate-of-Change and
Insulin-on-Board Jointly Weighted Zone MPC" (Deshpande, Doyle & Dassau, *IEEE Trans Control Syst Technol* 2023,
[PMC10958373](https://pmc.ncbi.nlm.nih.gov/articles/PMC10958373/)) weights the upper-zone hyperglycaemia penalty
by a joint function of predicted glucose rate-of-change and IOB: specifically addressing prolonged
hyperglycaemia by **increasing** the penalty when glucose ROC and IOB are **jointly low** (glucose stuck above
zone with little active insulin), while aggressively reducing it on negative rate-of-change. Reported in-silico
result for an induced-resistance, no-feedforward-bolus scenario — i.e. close to our unannounced-meal case — is
53.5% vs 48.9% TIR with no added hypoglycaemia. This is a strong reference for both resolving sticky
hyperglycaemia and backing off cleanly when a rise stops.

**Modular safety supervision as an architecture.** Patek / Kovatchev's three-layer modular architecture
(*IEEE Trans Biomed Eng* 2012, [PMC4607512](https://pmc.ncbi.nlm.nih.gov/articles/PMC4607512/)) separates a
sensor/pump interface module, a **continuous safety module** whose only job is hypoglycaemia prevention, and
a real-time control module that modifies basal rate. The explicit design claim is that this separation allows
stepwise regulatory approval and lets the safety layer be verified independently of the controller. It is the
closest published match to SPEC.md's own boundary discipline, and it is the right citation for why the
supervisor must not share state or objectives with the optimiser. The same architecture was clinically
exercised against the Cambridge algorithm in a three-way crossover
([Luijf 2013, PMC3836152](https://pmc.ncbi.nlm.nih.gov/articles/PMC3836152/)).

**What Luijf 2013 actually found, as a caution.** In that 23-hour inpatient study with meals and exercise,
time in target was 62.6% for open loop, 59.2% for the Pavia/Padova algorithm with the UVa/UCSB Safety
Supervision Module, and 58.3% for the Cambridge algorithm — **closed loop did not beat patient
self-management on time in target** — while time < 3.9 mmol/L fell roughly threefold, 6.4% to 2.1% and 2.0%.
The ledger records this as "intentional detuning of the CAM algorithm for safety". The result to carry
forward is that the clinically meaningful win from these controllers, in the conditions where they have been
measured head-to-head against an attentive human, was hypoglycaemia reduction rather than TIR.

**Published hypoglycaemia suspension thresholds.** The only numeric Cambridge safety rule in the public
record is insulin suspension at ≤ 4.3 mmol/L (Hovorka 2011, ledger `SRC-PUB-MATH-0012`). Predictive
low-glucose suspend is a separately validated product class and the obvious reference behaviour for a
fallback that must work when the optimiser is unavailable or distrusted.

**Formal safety guarantees.** "Glycemic Safety Tube: A Provably Safe Control Framework for Artificial
Pancreas Systems under Parametric Uncertainty" ([arXiv:2605.10490](https://arxiv.org/abs/2605.10490), 11 May
2026) claims safety-bound enforcement by design with feasibility conditions under bounded meal disturbances
and estimation errors. It is a **preprint, not peer-reviewed**, and it is model-free, so it is not a direct
input to a Hovorka-based design. Recorded as a pointer, relied on for nothing. Its framing is a useful
reminder that "the solver returned a feasible point" is not a safety property — the same point SPEC.md makes
about saddle-point assumptions and sampled Hessian diagnostics.

---

## 7. What is missing from the public record

Design choices we must make ourselves, because nothing is published. Each needs an independently justified
decision and its own tests.

**From the Cambridge line specifically:**

1. **The entire safety override layer.** Safety schemes 1–4 are named in Hovorka 2004 and explicitly declared
   out of scope; no later paper, the SSCP, or the user manual describes them. We do not know what they
   override, in what order, on what inputs, or how they interact with the optimiser's output.
2. **`k_agr`.** The single constant balancing tracking against move suppression has never been given a value.
   Only its 2004 selection criterion is public.
3. **The exact prior covariance transform.** Table 2 gives six prior *means*, and Hovorka 2002 Table 1 gives
   individual estimates, SEs, and pairwise correlations for 6 healthy lean non-diabetic males (whose
   sensitivities are ~2–3× higher than Wilinska 2010's T1D means). The exact transformed `a_ij`, `b_i` matrix
   and any inflation/regularisation used in the ±2.5 box constraint are not published, so we must build and
   justify our own T1D prior covariance.
4. **The learning-window selection rule.** "A running internal assessment of predictive accuracy" chooses
   among 2, 4 and 12 h. The assessment, its statistic and its switching hysteresis are not described.
5. **Everything in versions after 2004.** The Kalman filter's state vector, process and measurement noise
   covariances; what the "competing models" are and how their outputs are mixed; the bioavailability /
   flux-mismatch update; how the 2.5 h horizon of v0.02.02 relates to the 4 h horizon of 2004; the 8–12 min
   variable cycle of v0.3.71 and what varies it.
6. **Time-of-day adaptation.** Bally 2017's "identification of the time of day when insulin needs are
   consistently lower or higher" is the entire public specification. Representation, bin width, learning
   rate, bounds, forgetting, and interaction with the hard adaptation box are all unspecified.
7. **Ease-off.** The manual says it uses "more cautious settings, such as sensitivity factors" and targets "a
   slightly higher glucose level". No quantity, no magnitude, no target offset is published anywhere, in
   contrast to Boost's ~35%.
8. **The exact mathematical formula from body weight and TDD.** User Instructions p. 70 confirms qualitatively
   that BW approximates glucose/insulin concentrations and TDD sets initial insulin sensitivity, and FSCA ET4929
   confirms an overestimated TDD causes 24–72 h hypo risk and adapts out within 3–4 days. The exact formula and
   prior weight decay remain unpublished.
9. **The unannounced-meal mechanism itself.** CamAPS HX / Liberty is described as "a more proactive version
   of the CamAPS algorithm". Whether that is a different cost, a different target trajectory, a meal-detector,
   an unexplained-flux state, or just retuning is not public. **This is the single most consequential gap:
   the specific thing we want to build is the specific thing that has never been described.**

**Independent of Cambridge:**

10. **Validated behaviour across a meal.** Hovorka 2004's published predictive accuracy deliberately excludes
    the 240 min after ingestion. We have no published RMSE or error-grid figures for this model's predictions
    through an unannounced meal, which is precisely the regime our controller must operate in.
11. **Identifiability and timescale separation from CGM alone.** SPEC.md flags confounding among
    {meal appearance, insulin sensitivity, sensor bias, EGP} at 5-minute CGM cadence. Structural/practical
    identifiability studies (from Hovorka 2004 §2.5 onward) point to explicit **timescale separation** as the
    standard control-engineering resolution: fast decaying disturbance/meal-flux estimation (minutes–hours, e.g.
    augmented-state disturbance observers / MHE / UKF / EKF as in Paoletti 2017 `SRC-PUB-MATH-0009`, Boiroux /
    Jørgensen, or decoupled meal detection + switching MPC) decoupled from slow bounded sensitivity/diurnal
    adaptation (multi-day, matching CamAPS FX's 3–4 day TDD timescale or weekly run-to-run adaptation as in
    IDCL4 `PMC9422791`).
12. **Startup from unknown state.** No source describes how the Cambridge estimator is initialised at first
    use, after a gap, or after process restart, nor what it does with a partially filled learning window.
13. **Numerical failure behaviour on a phone, 5-min non-smoothness, and move blocking.** Hovorka 2004's timing
    figures are for a 400 MHz PC and a PocketPC with a 50-iteration cap. Beyond `F01c/(V_G·G)`, gradient/SQP/LM
    solvers face three piecewise kinks (`G = 4.5`, `G = 9.0`, `x3 = 1` EGP clamp) that warrant smooth variants
    (e.g. Wilinska 2010's Michaelis–Menten `F01c`), and running Eq. (9) at 5-min cadence over 4 h triples the
    optimisation dimension (`N = 48` vs `16`), requiring explicit move blocking / control-horizon design and a
    documented non-convergence fallback.
14. **Interstitial CGM lag, ultra-rapid insulin PK/PD, and AAPS `(TBR, SMB)` actuation mapping.** Hovorka 2004
    validated on 15-min IV plasma glucose with Lispro (`t_maxI = 55 min`, `k_a1 = 0.006 min⁻¹`, >8 h action
    tail) and commanded a single constant rate `u ∈ [0, 4] U/h` over 15 min. Stage 3 must explicitly model
    5-min interstitial lag (`dC/dt = k_a_int·(G − C)`) and compression lows, map modern ultra-rapid insulin
    profiles (Fiasp/Lyumjev via Freil 2024 `SRC-PUB-MATH-REVIEW-0001` or AAPS DIA), and specify how a
    continuous MPC trajectory maps onto AAPS's 30-min TBR plus discrete quantised SMB impulses.
15. **Outcome data linking any of this to our targets.** No published trial of any insulin-only fully closed-loop
    type 1 system reports a group-mean TIR at or above 70%, and no published AID system reports an unselected
    group-mean TIR at or above 80% (though well-controlled/selected cohorts reach 76.2–78.8%). Whatever we
    build, there is no published unselected-cohort precedent for the aims.

---

## Appendix: source index

Primary model and algorithm: Hovorka 2004 [DOI](https://doi.org/10.1088/0967-3334/25/4/010) ·
[mirror PDF](http://www.stat.yale.edu/~jtc5/diabetes/NonlinearModelPredictiveControl_Hovorka_04.pdf).

Manufacturer / regulatory: [CamAPS FX User Instructions](https://s3-eu-west-1.amazonaws.com/camdiab.user.manual/user_manual_fx_mmoll_commercial.pdf) ·
[SSCP RevL](https://s3.eu-west-1.amazonaws.com/camdiab.user.manual/APCam-FX\(FX\)-D47_SSP_EN.pdf) ·
[CamAPS Liberty announcement](https://camdiab.com/press-releases/liberty-260310) ·
[Liberty launch](https://camdiab.com/press-releases/liberty-launch).

Fully closed loop: [CLOSE IT](https://doi.org/10.1177/15209156261423558) (paywalled; abstract via
[Europe PMC](https://europepmc.org/article/MED/41681122)) · [CLEAR](https://doi.org/10.2337/dc23-0728)
(paywalled) · [adolescent FCL](https://doi.org/10.1089/dia.2025.0062) ·
[T1D vs T2D hypo/hyper](https://pmc.ncbi.nlm.nih.gov/articles/PMC11571715/) ·
[adult lived experience](https://pmc.ncbi.nlm.nih.gov/articles/PMC10979660/) ·
[adolescent lived experience](https://doi.org/10.1016/j.diabres.2025.113078) ·
[SMASH](https://pmc.ncbi.nlm.nih.gov/articles/PMC11732900/).

Comparators: [iLet pivotal, NEJM 2022](https://doi.org/10.1056/NEJMoa2205225) ·
[iLet meta-analysis](https://pmc.ncbi.nlm.nih.gov/articles/PMC12568523/) ·
[780G / Control-IQ / Omnipod 5 real-world](https://pmc.ncbi.nlm.nih.gov/articles/PMC13074138/) ·
[ATTD consensus targets](https://doi.org/10.2337/dci19-0028).

Boost / Ease-off: [35% figure](https://doi.org/10.1177/19322968221141924) ·
[real-world safety](https://doi.org/10.1089/dia.2024.0298) ·
[ultra-rapid insulin](https://pmc.ncbi.nlm.nih.gov/articles/PMC11571611/).

Safety: [IOB constraint](https://pmc.ncbi.nlm.nih.gov/articles/PMC2769860/) ·
[dynamic IOB](https://pmc.ncbi.nlm.nih.gov/articles/PMC3879757/) ·
[ROC+IOB weighted zone MPC](https://pmc.ncbi.nlm.nih.gov/articles/PMC10958373/) ·
[modular architecture](https://pmc.ncbi.nlm.nih.gov/articles/PMC4607512/) ·
[Luijf three-way crossover](https://pmc.ncbi.nlm.nih.gov/articles/PMC3836152/) ·
[safety tube preprint](https://arxiv.org/abs/2605.10490).

Context: [Endocrine Reviews 2019 algorithm review](https://pmc.ncbi.nlm.nih.gov/articles/PMC6821212/) ·
[MPC design from clinical experience](https://pmc.ncbi.nlm.nih.gov/articles/PMC3876325/).
