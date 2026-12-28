@file:UseSerializers(StrictDoubleSerializer::class)

package app.aaps.plus.closedloop.sim.shadow

import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.UseSerializers

/**
 * One loop cycle: what the live algorithm commanded and what the shadow would have. [timestampMs] is epoch ms and
 * identifies the cycle.
 */
@Serializable
data class ShadowCycleRecord(
    @Required val schemaVersion: String = SCHEMA,
    val timestampMs: Long,
    val glucoseMgdl: Double? = null,
    val iobUnits: Double? = null,
    val cobGrams: Double? = null,
    val scheduledBasalUph: Double? = null,
    val live: ShadowDecisionSnapshot,
    val shadow: ShadowDecisionSnapshot
) {

    companion object {

        const val SCHEMA = "aapsplus-shadow-v1"
    }
}

/**
 * Without [rateUph] and [durationMinutes] the decision leaves the running basal alone; a duration of 0 cancels the
 * temporary basal. From [valid] on, the fields describe the shadow controller and keep their defaults for the live one.
 */
@Serializable
data class ShadowDecisionSnapshot(
    val algorithm: String,
    val rateUph: Double? = null,
    val durationMinutes: Int? = null,
    val bolusUnits: Double? = null,
    val eventualBgMgdl: Double? = null,
    val targetBgMgdl: Double? = null,
    val reason: String = "",
    // Always written, so that a line that lost it is malformed and not a valid decision.
    @Required val valid: Boolean = true,
    val limitingFactor: String = "",
    val estimatedPlasmaMgdl: Double? = null,
    val fluxCorrectionMmolPerMin: Double? = null,
    val uamPhase: String? = null,
    val pSens: Double? = null,
    val pAg: Double? = null,
    val supervisorViolations: List<String> = emptyList(),
    val setFailureState: String? = null,
    val cumulativeUnabsorbedUnits: Double? = null,
    val solverLatencyMs: Double? = null,
    val wallClockMs: Double? = null,
    @Required val timedOut: Boolean = false,
    val error: String? = null
) {

    /** Whether the loop could have acted on it. */
    val usable: Boolean get() = valid && !timedOut && error == null
}
