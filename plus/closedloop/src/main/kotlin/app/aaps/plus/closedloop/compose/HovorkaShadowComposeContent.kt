package app.aaps.plus.closedloop.compose

import android.content.res.Resources
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.AapsCard
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.rollback.RollbackReport
import app.aaps.plus.closedloop.shadow.HovorkaShadowControlSurface

class HovorkaShadowComposeContent(
    private val host: HovorkaShadowControlSurface,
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
            HovorkaShadowViewModel(host = host, dateUtil = dateUtil, scope = scope, aapsLogger = aapsLogger)
        }
        LaunchedEffect(viewModel) {
            viewModel.onRefresh()
        }
        val state = viewModel.uiState.collectAsStateWithLifecycle().value
        val resources = LocalContext.current.resources
        val clearSuccess = stringResource(R.string.closedloop_shadow_clear_success)
        HovorkaShadowScreen(
            state = state,
            onRefresh = viewModel::onRefresh,
            onExportLogs = {
                viewModel.onExportLogs { path ->
                    resources.getString(R.string.closedloop_shadow_export_success, path)
                }
            },
            onClearLogs = {
                viewModel.onClearLogs(clearSuccess)
            },
            onPurgeDatabase = {
                viewModel.onPurgeDatabase { report ->
                    formatRollbackResult(resources, report)
                }
            }
        )
    }
}

internal fun formatRollbackResult(
    resources: Resources,
    report: RollbackReport
): String {
    if (report.purgedRowCount == 0L) {
        return resources.getString(
            if (report.stockCompatible) R.string.closedloop_shadow_rollback_noop
            else R.string.closedloop_shadow_rollback_noop_incompatible
        )
    }
    val quantity = if (report.purgedRowCount > Int.MAX_VALUE.toLong()) 2 else report.purgedRowCount.toInt()
    val pluralId = if (report.stockCompatible) {
        R.plurals.closedloop_shadow_rollback_success
    } else {
        R.plurals.closedloop_shadow_rollback_incompatible
    }
    return resources.getQuantityString(pluralId, quantity, report.purgedRowCount)
}

@Composable
fun HovorkaShadowScreen(
    state: HovorkaShadowScreenState,
    onRefresh: () -> Unit,
    onExportLogs: () -> Unit,
    onClearLogs: () -> Unit,
    onPurgeDatabase: () -> Unit
) {
    val none = stringResource(R.string.closedloop_value_none)
    val pluginState = state.pluginState
    var showClearConfirm by remember { mutableStateOf(false) }
    var showPurgeConfirm by remember { mutableStateOf(false) }

    PullToRefreshBox(
        isRefreshing = state.isBusy,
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
            val statusText = state.feedbackMessage ?: pluginState.statusMessage
            if (statusText != null) {
                AapsCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = statusText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(16.dp)
                    )
                }
            }

            ClosedLoopSection(title = stringResource(R.string.closedloop_shadow_section_status)) {
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_state),
                    value = stringResource(
                        if (pluginState.isActive) R.string.closedloop_shadow_state_running
                        else R.string.closedloop_shadow_state_stopped
                    )
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_label_last_run),
                    value = state.lastCycleFormatted.ifEmpty { none }
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_cycles_logged),
                    value = pluginState.cyclesLogged.toString()
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_errors),
                    value = pluginState.errorCount.toString()
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_timeouts),
                    value = pluginState.timeoutCount.toString()
                )
            }

            pluginState.lastCycle?.let { cycle ->
                ClosedLoopSection(title = stringResource(R.string.closedloop_shadow_section_latest_cycle)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_glucose),
                        value = formatGlucose(cycle.glucoseMgdl, pluginState.glucoseUnit, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_algorithm),
                        value = formatAlgorithmName(cycle.liveAlgorithm, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_tbr),
                        value = formatTempBasal(cycle.liveRateUph, cycle.liveDurationMinutes, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_smb),
                        value = formatOptionalBolus(cycle.liveSmbUnits, none)
                    )
                    val statusBase = when {
                        cycle.shadowTimedOut -> stringResource(R.string.closedloop_shadow_value_timed_out)
                        !cycle.shadowValid -> stringResource(R.string.closedloop_shadow_value_invalid)
                        else -> stringResource(R.string.closedloop_shadow_value_valid)
                    }
                    val shadowStatus = cycle.shadowError?.takeIf { it.isNotBlank() }
                        ?.let { "$statusBase ($it)" }
                        ?: statusBase
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_shadow_status),
                        value = shadowStatus
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_shadow_tbr),
                        value = formatTempBasal(cycle.shadowRateUph, cycle.shadowDurationMinutes, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_shadow_smb),
                        value = formatOptionalBolus(cycle.shadowSmbUnits, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_limiting_factor),
                        value = formatLimitingFactor(cycle.shadowLimitingFactor, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_solver_latency),
                        value = formatLatency(cycle.shadowSolverLatencyMs, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_wall_clock),
                        value = formatLatency(cycle.shadowWallClockMs, none)
                    )
                }
            }

            val archive = pluginState.archiveStats
            ClosedLoopSection(title = stringResource(R.string.closedloop_shadow_section_logs)) {
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_log_files),
                    value = archive.fileCount.toString()
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_log_size),
                    value = formatBytes(archive.totalBytes)
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_latest_file),
                    value = archive.latestFileName?.takeIf { it.isNotBlank() } ?: none
                )
                pluginState.lastExportPath?.let { path ->
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_last_export),
                        value = path
                    )
                }
                OutlinedButton(
                    onClick = onExportLogs,
                    enabled = !state.isBusy && archive.fileCount > 0,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_shadow_action_export_logs),
                        textAlign = TextAlign.Center
                    )
                }
                OutlinedButton(
                    onClick = { showClearConfirm = true },
                    enabled = !state.isBusy && archive.fileCount > 0,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_shadow_action_clear_logs),
                        textAlign = TextAlign.Center
                    )
                }
            }

            val unavailable = stringResource(R.string.closedloop_shadow_value_db_unavailable)
            val compatibilityText = when (pluginState.dbStockCompatible) {
                null -> unavailable
                true -> stringResource(R.string.closedloop_shadow_value_stock_compatible)
                false -> stringResource(R.string.closedloop_shadow_value_stock_incompatible)
            }
            val compatibilityColor = if (pluginState.dbStockCompatible == false) {
                MaterialTheme.colorScheme.error
            } else {
                null
            }
            ClosedLoopSection(title = stringResource(R.string.closedloop_shadow_section_rollback)) {
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_hovorka_rows),
                    value = pluginState.hovorkaDbRowCount?.toString() ?: unavailable
                )
                InfoRow(
                    label = stringResource(R.string.closedloop_shadow_label_rollback_status),
                    value = compatibilityText,
                    valueColor = compatibilityColor
                )
                pluginState.lastRollbackSummary?.let { summary ->
                    summary.exportedFilePath?.let { path ->
                        InfoRow(
                            label = stringResource(R.string.closedloop_shadow_label_backup_file),
                            value = path
                        )
                    }
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_purged_rows),
                        value = summary.purgedRowCount.toString()
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_remaining_rows),
                        value = summary.remainingRowsCount.toString()
                    )
                }
                Button(
                    onClick = { showPurgeConfirm = true },
                    enabled = !state.isBusy && pluginState.hovorkaDbRowCount != null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_shadow_action_purge_db),
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
    }

    if (showClearConfirm) {
        ConfirmActionDialog(
            title = stringResource(R.string.closedloop_shadow_dialog_clear_title),
            message = stringResource(R.string.closedloop_shadow_dialog_clear_message),
            onConfirm = {
                showClearConfirm = false
                onClearLogs()
            },
            onDismiss = { showClearConfirm = false }
        )
    }

    if (showPurgeConfirm) {
        ConfirmActionDialog(
            title = stringResource(R.string.closedloop_shadow_dialog_purge_title),
            message = stringResource(R.string.closedloop_shadow_dialog_purge_message),
            onConfirm = {
                showPurgeConfirm = false
                onPurgeDatabase()
            },
            onDismiss = { showPurgeConfirm = false }
        )
    }
}
