package app.aaps.plus.closedloop.sim.shadow

/** 2024-06-15T00:00Z */
internal const val START = 1_718_409_600_000L
internal const val MINUTE = 60_000L

internal fun live(rate: Double? = 1.0, minutes: Int? = rate?.let { 30 }, smb: Double? = null, reason: String = "") =
    ShadowDecisionSnapshot("SMB", rateUph = rate, durationMinutes = minutes, bolusUnits = smb, reason = reason)

internal fun shadow(rate: Double? = 1.0, minutes: Int? = rate?.let { 30 }, smb: Double? = null, reason: String = "") =
    ShadowDecisionSnapshot("HOVORKA_MPC", rateUph = rate, durationMinutes = minutes, bolusUnits = smb, reason = reason)

/** The [cycle]th of a loop that runs every 5 min. */
internal fun record(cycle: Int, live: ShadowDecisionSnapshot = live(), shadow: ShadowDecisionSnapshot = shadow(), scheduled: Double? = 1.0, glucose: Double? = 120.0) =
    ShadowCycleRecord(timestampMs = START + cycle * 5 * MINUTE, glucoseMgdl = glucose, scheduledBasalUph = scheduled, live = live, shadow = shadow)

internal fun ndjson(vararg records: ShadowCycleRecord) = StringBuilder().also { ShadowLogCodec.write(records.asSequence(), it) }.toString()

internal val FULL = ShadowCycleRecord(
    timestampMs = START, glucoseMgdl = 143.5, iobUnits = -0.25, cobGrams = 12.0, scheduledBasalUph = 0.85,
    live = ShadowDecisionSnapshot("SMB", 1.2, 30, 0.1, 118.0, 100.0, "COB: 12, | \"quoted\"\nżółw"),
    shadow = ShadowDecisionSnapshot(
        "HOVORKA_MPC", 0.0, 30, 0.0, 95.0, 100.0, "suspended", valid = false, limitingFactor = "HYPO_SUSPEND", estimatedPlasmaMgdl = 139.0, fluxCorrectionMmolPerMin = -1.5e-3,
        uamPhase = "RISING", pSens = 0.1, pAg = -0.2, supervisorViolations = listOf("HARD_HYPO_SUSPEND", "SMB_DISALLOWED"), setFailureState = "SUSPECTED", cumulativeUnabsorbedUnits = 1.75,
        solverLatencyMs = 12.5, wallClockMs = 20.0, timedOut = true, error = "timeout"
    )
)
