package app.aaps.plus.closedloop

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.core.uam.UamPhase
import kotlinx.coroutines.flow.StateFlow

@Immutable
data class HovorkaMpcUiState(
    val statusMessage: String? = null,
    val lastRunTimeMs: Long? = null,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MGDL,
    val decision: DecisionState? = null,
    val estimator: EstimatorState? = null,
    val safety: SafetyState? = null,
    val setFailure: SetFailureUiState = SetFailureUiState()
) {

    @Immutable
    data class DecisionState(
        val rateUph: Double?,
        val durationMinutes: Int?,
        val smbUnits: Double?,
        val eventualBgMgdl: Double?,
        val targetBgMgdl: Double?,
        val limitingFactor: String,
        val reason: String,
        val solverElapsedMs: Double?,
        val solverUsedFallback: Boolean
    )

    @Immutable
    data class EstimatorState(
        val estimatedPlasmaBgMgdl: Double,
        val fluxCorrectionMmolPerMin: Double,
        val uamPhase: UamPhase,
        val uamConfidence: Double,
        val pSens: Double,
        val pAg: Double
    )

    @Immutable
    data class SafetyState(
        val overridden: Boolean,
        val violations: List<String>,
        val maxIobUnits: Double,
        val lgsActive: Boolean,
        val smbAllowed: Boolean,
        val tempBasalFallback: Boolean
    )

    @Immutable
    data class SetFailureUiState(
        val state: SetFailureState = SetFailureState.OK,
        val cumulativeUnabsorbedUnits: Double = 0.0,
        val reason: String = "OK"
    )
}

interface HovorkaMpcControlSurface {

    val uiState: StateFlow<HovorkaMpcUiState>

    suspend fun invoke(initiator: String, tempBasalFallback: Boolean)

    suspend fun markInfusionSetChanged()
}
