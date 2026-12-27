#!/usr/bin/env python3
"""
Out-of-process NDJSON-over-stdio bridge for simglucose T1DPatient cross-checks.

Usage (never vendor simglucose or vpatient_params.csv into this repository):
    uv run --python 3.11 --with "setuptools<81" --with "simglucose==0.2.11" \\
        python plus/closedloop/sim/tools/simglucose_stdio_plant.py --patient adult#001 --seed 1

Provenance & operational notes (see docs/closed-loop/research/harness-options.md §4):
  - simglucose code is MIT-licensed, but its embedded UVA/Padova S2008 parameter cohort
    provenance is unresolved (CLM-PUB-MATH-0071/0072). This script reads parameters only from
    the external installed package at runtime and never writes or vendors them.
  - Requires Python <= 3.11 (distutils) and setuptools < 81 (pkg_resources).
  - Bypasses simglucose's InsulinPump actuator (which quantises in pmol/min instead of U)
    and feeds harness-quantised delivery directly into T1DPatient in U/min.

Protocol (newline-delimited JSON on stdin/stdout; diagnostics on stderr):
  Startup -> stdout:
    {"type":"ready","patient":"adult#001","bwKg":...,"basalUph":...,"cr":...,"cf":...,"tdi":...,
     "plasmaGlucoseMgdl":...,"interstitialGlucoseMgdl":...}
  Request <- stdin:
    {"type":"step","timeMs":...,"basalRateUph":...,"bolusUnits":...,"mealGrams":...}
    {"type":"close"}
  Response -> stdout:
    {"type":"state","timeMs":...,"plasmaGlucoseMgdl":...,"interstitialGlucoseMgdl":...,"activeCarbGrams":...}
"""

from __future__ import annotations

import argparse
import json
import sys
import warnings

warnings.filterwarnings("ignore", category=UserWarning)


def load_quest_metadata(patient_name: str) -> dict[str, float | None]:
    try:
        import pandas as pd
        from simglucose.controller.basal_bolus_ctrller import CONTROL_QUEST

        quest = pd.read_csv(CONTROL_QUEST)
        row = quest[quest["Name"] == patient_name]
        if len(row) == 1:
            return {
                "cr": float(row["CR"].iloc[0]),
                "cf": float(row["CF"].iloc[0]),
                "tdi": float(row["TDI"].iloc[0]),
            }
    except Exception as exc:  # pragma: no cover - defensive fallback
        print(f"warning: could not read Quest.csv for {patient_name}: {exc}", file=sys.stderr)
    return {"cr": None, "cf": None, "tdi": None}


def current_glucoses(patient) -> tuple[float, float, float]:
    vg = float(patient._params.Vg)
    plasma_mgdl = float(patient.state[3]) / vg
    interstitial_mgdl = float(patient.state[12]) / vg
    active_carb_g = float(patient.state[0] + patient.state[1] + patient.state[2]) / 1000.0 + float(
        patient.planned_meal
    )
    return plasma_mgdl, interstitial_mgdl, max(0.0, active_carb_g)


def main() -> int:
    parser = argparse.ArgumentParser(description="NDJSON stdio bridge for simglucose T1DPatient")
    parser.add_argument("--patient", required=True, help="simglucose patient name, e.g. adult#001")
    parser.add_argument("--seed", type=int, default=1, help="deterministic patient RNG seed")
    parser.add_argument(
        "--random-init-bg",
        action="store_true",
        help="enable random initial BG (default false for exact fasting steady-state start)",
    )
    args = parser.parse_args()

    from simglucose.patient.t1dpatient import Action, T1DPatient

    patient = T1DPatient.withName(
        args.patient,
        random_init_bg=args.random_init_bg,
        seed=args.seed,
    )
    bw_kg = float(patient._params.BW)
    # u2ss is pmol/(kg*min); 6000 pmol = 1 U -> u2ss * BW / 6000 U/min -> * 60 = U/h.
    basal_uph = float(patient._params.u2ss) * bw_kg / 100.0
    quest = load_quest_metadata(args.patient)
    plasma_mgdl, interstitial_mgdl, active_carb_g = current_glucoses(patient)

    ready_msg = {
        "type": "ready",
        "patient": args.patient,
        "bwKg": bw_kg,
        "basalUph": basal_uph,
        "cr": quest["cr"],
        "cf": quest["cf"],
        "tdi": quest["tdi"],
        "plasmaGlucoseMgdl": plasma_mgdl,
        "interstitialGlucoseMgdl": interstitial_mgdl,
        "activeCarbGrams": active_carb_g,
    }
    sys.stdout.write(json.dumps(ready_msg) + "\n")
    sys.stdout.flush()

    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue
        req = json.loads(line)
        msg_type = req.get("type")
        if msg_type == "close":
            return 0
        if msg_type != "step":
            raise ValueError(f"Unsupported request type: {msg_type}")

        basal_uph_in = float(req.get("basalRateUph", 0.0))
        bolus_u_in = float(req.get("bolusUnits", 0.0))
        meal_g_in = float(req.get("mealGrams", 0.0))
        time_ms = int(req.get("timeMs", 0))

        # Direct U/min delivery into T1DPatient (1-minute step); bypasses simglucose pump actuator.
        insulin_u_per_min = basal_uph_in / 60.0 + bolus_u_in
        patient.step(Action(insulin=insulin_u_per_min, CHO=meal_g_in))

        plasma_mgdl, interstitial_mgdl, active_carb_g = current_glucoses(patient)
        resp = {
            "type": "state",
            "timeMs": time_ms,
            "plasmaGlucoseMgdl": plasma_mgdl,
            "interstitialGlucoseMgdl": interstitial_mgdl,
            "activeCarbGrams": active_carb_g,
        }
        sys.stdout.write(json.dumps(resp) + "\n")
        sys.stdout.flush()

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
