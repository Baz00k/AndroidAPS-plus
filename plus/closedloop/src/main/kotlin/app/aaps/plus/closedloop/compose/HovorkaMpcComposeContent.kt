package app.aaps.plus.closedloop.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plus.closedloop.HovorkaMpcControlSurface
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.core.safety.SetFailureState

class HovorkaMpcComposeContent(
    private val host: HovorkaMpcControlSurface,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger? = null
) : ComposablePluginContent {

    @Composable
    override fun Render(
        setToolbarConfig: (ToolbarConfig) -> Unit,
        onNavigateBack: () -> Unit,
        onSettings: (() -> Unit)?
    ) {
        val scope = rememberCoroutineScope()
        val viewModel = remember(host, dateUtil, scope, aapsLogger) {
            HovorkaMpcViewModel(host = host, dateUtil = dateUtil, scope = scope, aapsLogger = aapsLogger)
        }
        val state = viewModel.uiState.collectAsStateWithLifecycle().value
        HovorkaMpcScreen(
            state = state,
            onRefresh = viewModel::onRefresh
        )
    }
}

@Composable
fun HovorkaMpcScreen(
    state: HovorkaMpcScreenState,
    onRefresh: () -> Unit
) {
    val none = stringResource(R.string.closedloop_value_none)
    val yes = stringResource(R.string.closedloop_value_yes)
    val no = stringResource(R.string.closedloop_value_no)

    PullToRefreshBox(
        isRefreshing = state.isRefreshing,
        onRefresh = onRefresh,
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val pluginState = state.pluginState
            val decision = pluginState.decision
            val bannerText = pluginState.statusMessage
                ?: if (decision == null) stringResource(R.string.closedloop_status_no_run) else null

            if (bannerText != null) {
                AapsCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = bannerText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            if (decision != null) {
                ClosedLoopSection(title = stringResource(R.string.closedloop_section_decision)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_last_run),
                        value = state.lastRunFormatted.ifEmpty { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_tbr),
                        value = formatTempBasal(decision.rateUph, decision.durationMinutes, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_smb),
                        value = formatOptionalBolus(decision.smbUnits, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_limiting_factor),
                        value = formatLimitingFactor(decision.limitingFactor, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_reason),
                        value = decision.reason.ifBlank { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_solver_latency),
                        value = formatLatency(
                            latencyMs = decision.solverElapsedMs,
                            none = none,
                            fallback = decision.solverUsedFallback
                        )
                    )
                }
            }

            pluginState.estimator?.let { estimator ->
                ClosedLoopSection(title = stringResource(R.string.closedloop_section_estimator)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_est_bg),
                        value = formatGlucose(estimator.estimatedPlasmaBgMgdl, pluginState.glucoseUnit, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_fc),
                        value = formatFluxCorrection(estimator.fluxCorrectionMmolPerMin)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_uam_phase),
                        value = formatUamPhase(estimator.uamPhase, estimator.uamConfidence)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_deviates),
                        value = formatAdaptation(estimator.pSens, estimator.pAg)
                    )
                }
            }

            pluginState.safety?.let { safety ->
                ClosedLoopSection(title = stringResource(R.string.closedloop_section_safety)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_safety_status),
                        value = stringResource(
                            if (safety.overridden) R.string.closedloop_value_overridden
                            else R.string.closedloop_value_ok
                        )
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_violations),
                        value = formatViolations(safety.violations, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_max_iob),
                        value = formatUnits(safety.maxIobUnits)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_lgs),
                        value = if (safety.lgsActive) yes else no
                    )
                    val base = if (safety.smbAllowed) yes else no
                    val smbPermitted = if (safety.tempBasalFallback) {
                        stringResource(R.string.closedloop_value_smb_fallback, base)
                    } else {
                        base
                    }
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_smb_allowed),
                        value = smbPermitted
                    )
                }
            }

            val setFailure = pluginState.setFailure
            ClosedLoopSection(title = stringResource(R.string.closedloop_section_set_failure)) {
                val setStateText = when (setFailure.state) {
                    SetFailureState.OK -> stringResource(R.string.closedloop_set_state_ok)
                    SetFailureState.SUSPECTED -> stringResource(R.string.closedloop_set_state_suspected)
                    SetFailureState.DETECTED -> stringResource(R.string.closedloop_set_state_detected)
                }
                val setStateColor = when (setFailure.state) {
                    SetFailureState.OK -> MaterialTheme.colorScheme.onSurface
                    SetFailureState.SUSPECTED -> MaterialTheme.colorScheme.tertiary
                    SetFailureState.DETECTED -> MaterialTheme.colorScheme.error
                }
                InfoRow(
                    label = stringResource(R.string.closedloop_label_set_state),
                    value = setStateText,
                    valueColor = setStateColor
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_label_unabsorbed),
                    value = formatUnits(setFailure.cumulativeUnabsorbedUnits)
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_label_reason),
                    value = setFailure.reason.ifBlank { none }
                )
                if (setFailure.state != SetFailureState.OK) {
                    Text(
                        text = stringResource(R.string.closedloop_set_failure_guidance),
                        style = MaterialTheme.typography.bodySmall,
                        color = setStateColor,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }
    }
}
