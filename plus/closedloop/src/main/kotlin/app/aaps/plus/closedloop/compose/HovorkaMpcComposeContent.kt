package app.aaps.plus.closedloop.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plus.closedloop.HovorkaMpcControlSurface
import app.aaps.plus.closedloop.HovorkaMpcUiState
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.safety.SetFailureState
import java.util.Locale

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
            onRefresh = viewModel::onRefresh,
            onInfusionSetChanged = viewModel::onInfusionSetChanged
        )
    }
}

@Composable
fun HovorkaMpcScreen(
    state: HovorkaMpcScreenState,
    onRefresh: () -> Unit,
    onInfusionSetChanged: () -> Unit
) {
    val none = stringResource(R.string.closedloop_value_none)
    val yes = stringResource(R.string.closedloop_value_yes)
    val no = stringResource(R.string.closedloop_value_no)
    var showSetChangedConfirm by remember { mutableStateOf(false) }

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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !state.isRefreshing
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_action_refresh),
                        textAlign = TextAlign.Center
                    )
                }
            }

            val pluginState = state.pluginState
            val decision = pluginState.decision
            val statusMessage = pluginState.statusMessage

            if (decision == null) {
                AapsCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = statusMessage ?: stringResource(R.string.closedloop_status_no_run),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            } else if (statusMessage != null) {
                AapsCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = statusMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            if (decision != null) {
                Section(title = stringResource(R.string.closedloop_section_decision)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_last_run),
                        value = state.lastRunFormatted.ifEmpty { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_tbr),
                        value = tempBasalText(decision, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_smb),
                        value = decision.smbUnits?.takeIf { it > 0.0 }?.let(::unitsText) ?: none
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_limiting_factor),
                        value = decision.limitingFactor.ifBlank { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_reason),
                        value = decision.reason.ifBlank { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_solver_latency),
                        value = solverText(decision, none)
                    )
                }
            }

            pluginState.estimator?.let { estimator ->
                Section(title = stringResource(R.string.closedloop_section_estimator)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_est_bg),
                        value = if (pluginState.glucoseUnit == GlucoseUnit.MMOL) {
                            String.format(
                                Locale.US,
                                "%.1f %s",
                                HovorkaUnits.mgdlToMmol(estimator.estimatedPlasmaBgMgdl),
                                stringResource(R.string.closedloop_unit_mmol)
                            )
                        } else {
                            String.format(
                                Locale.US,
                                "%.0f %s",
                                estimator.estimatedPlasmaBgMgdl,
                                stringResource(R.string.closedloop_unit_mgdl)
                            )
                        }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_fc),
                        value = String.format(Locale.US, "%.4f mmol/min", estimator.fluxCorrectionMmolPerMin)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_uam_phase),
                        value = String.format(
                            Locale.US,
                            "%s (%.0f%%)",
                            estimator.uamPhase.name,
                            estimator.uamConfidence * 100.0
                        )
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_deviates),
                        value = String.format(Locale.US, "pSens %.2f / pAg %.2f", estimator.pSens, estimator.pAg)
                    )
                }
            }

            pluginState.safety?.let { safety ->
                Section(title = stringResource(R.string.closedloop_section_safety)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_safety_status),
                        value = stringResource(
                            if (safety.overridden) R.string.closedloop_value_overridden
                            else R.string.closedloop_value_ok
                        )
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_violations),
                        value = safety.violations.takeIf { it.isNotEmpty() }?.joinToString(", ") ?: none
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_max_iob),
                        value = unitsText(safety.maxIobUnits)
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
            Section(title = stringResource(R.string.closedloop_section_set_failure)) {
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
                    value = unitsText(setFailure.cumulativeUnabsorbedUnits)
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_label_reason),
                    value = setFailure.reason.ifBlank { none }
                )
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = { showSetChangedConfirm = true },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_action_set_changed),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showSetChangedConfirm) {
        AlertDialog(
            onDismissRequest = { showSetChangedConfirm = false },
            title = { Text(stringResource(R.string.closedloop_dialog_set_changed_title)) },
            text = { Text(stringResource(R.string.closedloop_dialog_set_changed_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showSetChangedConfirm = false
                        onInfusionSetChanged()
                    }
                ) {
                    Text(stringResource(R.string.closedloop_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showSetChangedConfirm = false }) {
                    Text(stringResource(R.string.closedloop_dialog_cancel))
                }
            }
        )
    }
}

@Composable
private fun Section(
    title: String,
    content: @Composable ColumnScope.() -> Unit
) {
    AapsCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() }
            )
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 8.dp),
                color = MaterialTheme.colorScheme.outlineVariant
            )
            Column(
                verticalArrangement = Arrangement.spacedBy(6.dp),
                content = content
            )
        }
    }
}

@Composable
private fun InfoRow(
    label: String,
    value: String,
    valueColor: Color? = null
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = value,
            style = MaterialTheme.typography.bodySmall,
            color = valueColor ?: MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1.3f)
        )
    }
}

@Composable
private fun tempBasalText(decision: HovorkaMpcUiState.DecisionState, none: String): String {
    val rate = decision.rateUph
    val duration = decision.durationMinutes
    val cancelTbr = stringResource(R.string.closedloop_value_cancel_tbr)
    return when {
        rate == null && duration == null -> none
        duration == 0 -> cancelTbr
        rate == 0.0 && duration == null -> cancelTbr
        rate != null && duration != null -> String.format(Locale.US, "%.2f U/h, %d min", rate, duration)
        rate != null -> String.format(Locale.US, "%.2f U/h", rate)
        duration != null -> String.format(Locale.US, "%d min", duration)
        else -> none
    }
}

private fun unitsText(value: Double): String = String.format(Locale.US, "%.2f U", value)

@Composable
private fun solverText(decision: HovorkaMpcUiState.DecisionState, none: String): String {
    val elapsed = decision.solverElapsedMs ?: return none
    val base = String.format(Locale.US, "%.1f ms", elapsed)
    return if (decision.solverUsedFallback) stringResource(R.string.closedloop_value_solver_fallback, base) else base
}
