package app.aaps.plus.closedloop.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.rollback.RollbackReport
import app.aaps.plus.closedloop.shadow.HovorkaShadowControlSurface
import app.aaps.plus.closedloop.shadow.HovorkaShadowUiState
import java.util.Locale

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

private fun formatRollbackResult(
    resources: android.content.res.Resources,
    report: RollbackReport
): String = when {
    !report.stockCompatible -> resources.getString(
        R.string.closedloop_shadow_rollback_incompatible,
        report.purgedRowCount
    )
    report.purgedRowCount == 0L -> resources.getString(R.string.closedloop_shadow_rollback_noop)
    else -> resources.getString(
        R.string.closedloop_shadow_rollback_success,
        report.purgedRowCount
    )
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
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onRefresh,
                    enabled = !state.isBusy
                ) {
                    Text(
                        text = stringResource(R.string.closedloop_action_refresh),
                        textAlign = TextAlign.Center
                    )
                }
            }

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

            Section(title = stringResource(R.string.closedloop_shadow_section_status)) {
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
                Section(title = stringResource(R.string.closedloop_shadow_section_latest_cycle)) {
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_glucose),
                        value = glucoseText(cycle.glucoseMgdl, pluginState.glucoseUnit, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_algorithm),
                        value = cycle.liveAlgorithm.ifBlank { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_tbr),
                        value = tempBasalText(cycle.liveRateUph, cycle.liveDurationMinutes, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_live_smb),
                        value = smbUnitsText(cycle.liveSmbUnits) ?: none
                    )
                    val validLabel = stringResource(R.string.closedloop_shadow_value_valid)
                    val timedOutLabel = stringResource(R.string.closedloop_shadow_value_timed_out)
                    val invalidLabel = stringResource(R.string.closedloop_shadow_value_invalid)
                    val statusBase = when {
                        cycle.shadowTimedOut -> timedOutLabel
                        !cycle.shadowValid -> invalidLabel
                        else -> validLabel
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
                        value = tempBasalText(cycle.shadowRateUph, cycle.shadowDurationMinutes, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_shadow_smb),
                        value = smbUnitsText(cycle.shadowSmbUnits) ?: none
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_limiting_factor),
                        value = cycle.shadowLimitingFactor.ifBlank { none }
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_label_solver_latency),
                        value = latencyText(cycle.shadowSolverLatencyMs, none)
                    )
                    InfoRow(
                        label = stringResource(R.string.closedloop_shadow_label_wall_clock),
                        value = latencyText(cycle.shadowWallClockMs, none)
                    )
                }
            }

            val archive = pluginState.archiveStats
            Section(title = stringResource(R.string.closedloop_shadow_section_logs)) {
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
            Section(title = stringResource(R.string.closedloop_shadow_section_rollback)) {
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
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            title = { Text(stringResource(R.string.closedloop_shadow_dialog_clear_title)) },
            text = { Text(stringResource(R.string.closedloop_shadow_dialog_clear_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearLogs()
                    }
                ) {
                    Text(stringResource(R.string.closedloop_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text(stringResource(R.string.closedloop_dialog_cancel))
                }
            }
        )
    }

    if (showPurgeConfirm) {
        AlertDialog(
            onDismissRequest = { showPurgeConfirm = false },
            title = { Text(stringResource(R.string.closedloop_shadow_dialog_purge_title)) },
            text = { Text(stringResource(R.string.closedloop_shadow_dialog_purge_message)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        showPurgeConfirm = false
                        onPurgeDatabase()
                    }
                ) {
                    Text(stringResource(R.string.closedloop_dialog_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showPurgeConfirm = false }) {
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
private fun glucoseText(glucoseMgdl: Double?, unit: GlucoseUnit, none: String): String {
    if (glucoseMgdl == null) return none
    return if (unit == GlucoseUnit.MMOL) {
        String.format(
            Locale.US,
            "%.1f %s",
            HovorkaUnits.mgdlToMmol(glucoseMgdl),
            stringResource(R.string.closedloop_unit_mmol)
        )
    } else {
        String.format(
            Locale.US,
            "%.0f %s",
            glucoseMgdl,
            stringResource(R.string.closedloop_unit_mgdl)
        )
    }
}

@Composable
private fun tempBasalText(rateUph: Double?, durationMinutes: Int?, none: String): String {
    val cancelTbr = stringResource(R.string.closedloop_value_cancel_tbr)
    return when {
        rateUph == null && durationMinutes == null -> none
        durationMinutes == 0 -> cancelTbr
        rateUph == 0.0 && durationMinutes == null -> cancelTbr
        rateUph != null && durationMinutes != null -> String.format(Locale.US, "%.2f U/h, %d min", rateUph, durationMinutes)
        rateUph != null -> String.format(Locale.US, "%.2f U/h", rateUph)
        durationMinutes != null -> String.format(Locale.US, "%d min", durationMinutes)
        else -> none
    }
}

private fun smbUnitsText(units: Double?): String? =
    units?.takeIf { it > 0.0 }?.let { String.format(Locale.US, "%.2f U", it) }

private fun latencyText(latencyMs: Double?, none: String): String =
    latencyMs?.let { String.format(Locale.US, "%.1f ms", it) } ?: none

private fun formatBytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes < 1024L -> "$safeBytes B"
        safeBytes < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", safeBytes / 1024.0)
        safeBytes < 1024L * 1024L * 1024L -> String.format(
            Locale.US,
            "%.1f MB",
            safeBytes / (1024.0 * 1024.0)
        )
        else -> String.format(
            Locale.US,
            "%.1f GB",
            safeBytes / (1024.0 * 1024.0 * 1024.0)
        )
    }
}
