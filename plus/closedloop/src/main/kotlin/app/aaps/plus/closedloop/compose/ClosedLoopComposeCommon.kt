package app.aaps.plus.closedloop.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.ui.compose.AapsCard
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.core.HovorkaUnits
import app.aaps.plus.closedloop.core.uam.UamPhase
import kotlin.math.abs
import kotlin.math.pow

private val FORMAT_INT = NumberFormat.withDecimalsHalfUp(0)
private val FORMAT_DEC_1 = NumberFormat.withDecimalsHalfUp(1)
private val FORMAT_DEC_2 = NumberFormat.withDecimalsHalfUp(2)
private val FORMAT_DEC_4 = NumberFormat.withDecimalsHalfUp(4)

@Composable
internal fun ClosedLoopSection(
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
internal fun InfoRow(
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
internal fun ConfirmActionDialog(
    title: String,
    message: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text(stringResource(R.string.closedloop_dialog_confirm))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(stringResource(R.string.closedloop_dialog_cancel))
            }
        }
    )
}

@Composable
internal fun formatGlucose(glucoseMgdl: Double?, unit: GlucoseUnit, none: String): String {
    if (glucoseMgdl == null || !glucoseMgdl.isFinite()) return none
    return if (unit == GlucoseUnit.MMOL) {
        stringResource(
            R.string.closedloop_format_value_unit,
            formatNumber(HovorkaUnits.mgdlToMmol(glucoseMgdl), FORMAT_DEC_1),
            stringResource(R.string.closedloop_unit_mmol)
        )
    } else {
        stringResource(
            R.string.closedloop_format_value_unit,
            formatNumber(glucoseMgdl, FORMAT_INT),
            stringResource(R.string.closedloop_unit_mgdl)
        )
    }
}

@Composable
internal fun formatTempBasal(rateUph: Double?, durationMinutes: Int?, none: String): String {
    val cancelTbr = stringResource(R.string.closedloop_value_cancel_tbr)
    return when {
        rateUph == null && durationMinutes == null -> none
        durationMinutes == 0 -> cancelTbr
        rateUph == 0.0 && durationMinutes == null -> cancelTbr
        rateUph != null && durationMinutes != null -> stringResource(
            R.string.closedloop_format_rate_duration,
            formatNumber(rateUph, FORMAT_DEC_2),
            durationMinutes
        )
        rateUph != null -> stringResource(
            R.string.closedloop_format_rate,
            formatNumber(rateUph, FORMAT_DEC_2)
        )
        durationMinutes != null -> stringResource(R.string.closedloop_format_minutes, durationMinutes)
        else -> none
    }
}

@Composable
internal fun formatUnits(value: Double): String =
    stringResource(R.string.closedloop_format_units, formatNumber(value, FORMAT_DEC_2))

@Composable
internal fun formatOptionalBolus(units: Double?, none: String): String =
    units?.takeIf { it.isFinite() && it > 0.0 }?.let { formatUnits(it) } ?: none

@Composable
internal fun formatLatency(latencyMs: Double?, none: String, fallback: Boolean = false): String {
    if (latencyMs == null || !latencyMs.isFinite()) return none
    val base = stringResource(R.string.closedloop_format_ms, formatNumber(latencyMs, FORMAT_DEC_1))
    return if (fallback) stringResource(R.string.closedloop_value_solver_fallback, base) else base
}

@Composable
internal fun formatFluxCorrection(mmolPerMin: Double): String =
    stringResource(R.string.closedloop_format_flux, formatNumber(mmolPerMin, FORMAT_DEC_4))

@Composable
internal fun formatUamPhase(phase: UamPhase, confidence: Double): String {
    val label = when (phase) {
        UamPhase.INACTIVE -> stringResource(R.string.closedloop_uam_phase_inactive)
        UamPhase.RISING -> stringResource(R.string.closedloop_uam_phase_rising)
        UamPhase.PEAK_OR_FALLING -> stringResource(R.string.closedloop_uam_phase_peak_or_falling)
    }
    return stringResource(
        R.string.closedloop_format_uam_phase,
        label,
        formatNumber(confidence * 100.0, FORMAT_INT)
    )
}

@Composable
internal fun formatAdaptation(pSens: Double, pAg: Double): String =
    stringResource(
        R.string.closedloop_format_adaptation,
        formatNumber(pSens, FORMAT_DEC_2),
        formatNumber(pAg, FORMAT_DEC_2)
    )

@Composable
internal fun formatBytes(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes < 1024L -> stringResource(R.string.closedloop_format_bytes_b, safeBytes)
        safeBytes < 1024L * 1024L -> stringResource(
            R.string.closedloop_format_bytes_kb,
            formatNumber(safeBytes / 1024.0, FORMAT_DEC_1)
        )
        safeBytes < 1024L * 1024L * 1024L -> stringResource(
            R.string.closedloop_format_bytes_mb,
            formatNumber(safeBytes / (1024.0 * 1024.0), FORMAT_DEC_1)
        )
        else -> stringResource(
            R.string.closedloop_format_bytes_gb,
            formatNumber(safeBytes / (1024.0 * 1024.0 * 1024.0), FORMAT_DEC_1)
        )
    }
}

private fun formatNumber(value: Double, format: NumberFormat): String {
    if (!value.isFinite()) return value.toString()
    val zeroThreshold = 0.5 / 10.0.pow(format.minFractionDigits)
    val normalized = if (abs(value) < zeroThreshold) 0.0 else value
    return format.format(normalized)
}

internal fun formatAlgorithmName(algorithm: String, none: String): String = when (algorithm.trim()) {
    "" -> none
    "AMA" -> "OpenAPS AMA"
    "SMB" -> "OpenAPS SMB"
    "AUTO_ISF" -> "OpenAPS AutoISF"
    "HOVORKA_MPC" -> "Hovorka MPC"
    else -> algorithm
}

internal fun formatLimitingFactor(token: String, none: String): String =
    token.trim().takeIf { it.isNotEmpty() }?.let(::humanizeStatusToken) ?: none

internal fun formatViolations(tokens: List<String>, none: String): String =
    tokens.takeIf { it.isNotEmpty() }?.joinToString(", ", transform = ::humanizeStatusToken) ?: none

private val KNOWN_STATUS_LABELS = mapOf(
    "OK" to "OK",
    "SMB" to "SMB",
    "TBR" to "Temp basal",
    "LGS" to "LGS",
    "LGS_VIOLATION" to "LGS limit",
    "MAX_SAFE_BASAL" to "Max safe basal",
    "MAX_SAFE_BASAL_EXCEEDED" to "Max safe basal",
    "SET_FAILURE_CAP" to "Set failure cap",
    "JOINT_EXPOSURE" to "Joint IOB exposure",
    "JOINT_EXPOSURE_EXCEEDED" to "Joint IOB exposure",
    "HYPO_SUSPEND" to "Hard hypo suspend",
    "HARD_HYPO_SUSPEND" to "Hard hypo suspend",
    "PLGS_SUSPEND" to "Predictive low suspend",
    "PREDICTIVE_LOW_SUSPEND" to "Predictive low suspend",
    "HYPO_FLOOR" to "Hypo floor",
    "HYPO_FLOOR_BASAL_CAP" to "Hypo floor",
    "STALE_CGM_SUSPEND" to "Stale CGM suspend",
    "STALE_CGM_BASAL_CAP" to "Stale CGM basal cap",
    "MAX_BOLUS" to "Max bolus",
    "MAX_BOLUS_EXCEEDED" to "Max bolus",
    "MAX_SMB_BASAL_MINUTES" to "Max SMB basal minutes",
    "MAX_SMB_BASAL_MINUTES_EXCEEDED" to "Max SMB basal minutes",
    "SMB_INTERVAL_GATE" to "SMB interval gate",
    "ET5604_LOCKOUT" to "Inter-bolus lockout",
    "MIN_INTER_BOLUS_LOCKOUT" to "Inter-bolus lockout",
    "SMB_DISALLOWED" to "SMB disallowed",
    "TEMP_BASAL_FALLBACK" to "Temp basal fallback",
    "TEMP_BASAL_FALLBACK_SMB" to "Temp basal fallback",
    "SOLVER_FALLBACK" to "Solver fallback",
    "SOLVER_FALLBACK_SMB" to "Solver fallback",
    "NON_FINITE_COMMAND" to "Invalid command",
    "NON_FINITE_OR_INVALID_COMMAND" to "Invalid command",
    "QUANTIZATION" to "Pump step rounding",
    "QUANTIZATION_NON_CONFORMANT" to "Pump step rounding"
)

private val SCREAMING_SNAKE = Regex("[A-Z0-9]+(?:_[A-Z0-9]+)+")

private fun humanizeStatusToken(token: String): String {
    val trimmed = token.trim()
    KNOWN_STATUS_LABELS[trimmed]?.let { return it }
    if (!SCREAMING_SNAKE.matches(trimmed)) return trimmed
    return trimmed.lowercase().replace('_', ' ').replaceFirstChar { it.uppercaseChar() }
}
