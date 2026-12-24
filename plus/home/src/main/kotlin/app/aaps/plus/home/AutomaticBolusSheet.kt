package app.aaps.plus.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp

/** The bolus over the parts of the insulin on board. */
@Composable
internal fun AutomaticBolusDetails(bolus: AutomaticBolus, onStop: () -> Unit) {
    val ended = bolus is AutomaticBolus.Ended
    SheetHeading(stringResource(if (ended) R.string.home_automatic_bolus_ended else R.string.home_automatic_bolus))
    SheetGroup {
        SheetItem {
            Column(Modifier.padding(HomeGrid.tilePadding), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!ended) {
                    if (isBigText) {
                        Progress(bolus, Modifier.fillMaxWidth())
                        StopButton(bolus, onStop, Modifier.fillMaxWidth())
                    } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Progress(bolus, Modifier.weight(1f))
                        StopButton(bolus, onStop, Modifier.widthIn(min = 136.dp))
                    }
                }
                // Read out when it changes, which the given amount does too often.
                Text(bolus.note(), style = labelStyle, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}

@Composable
private fun Progress(bolus: AutomaticBolus, modifier: Modifier) {
    val total = bolus.amount?.let(::units)
    val given = (bolus as? AutomaticBolus.Running)?.given?.let(::units)
    val quiet = labelStyle.toSpanStyle().copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val spoken = when {
        total == null -> stringResource(R.string.home_automatic_bolus_unknown)
        given == null -> stringResource(R.string.home_automatic_bolus_units, total)
        else          -> stringResource(R.string.home_a11y_bolus_given, given, total)
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            text = buildAnnotatedString {
                append(given ?: stringResource(R.string.home_unknown))
                if (total != null) withStyle(quiet) { append(" " + stringResource(R.string.home_bolus_of, total)) }
            },
            style = figureStyle,
            modifier = Modifier.semantics { contentDescription = spoken }
        )
        bolus.share?.let { ProgressLine(it, Modifier.height(6.dp)) }
    }
}

@Composable
private fun StopButton(bolus: AutomaticBolus, onStop: () -> Unit, modifier: Modifier) {
    val stopSent = bolus as? AutomaticBolus.StopSent
    val sent = stopSent?.again == false
    val spoken = stringResource(if (sent) R.string.home_stop_sent else if (stopSent != null) R.string.home_a11y_stop_bolus_again else R.string.home_a11y_stop_bolus)
    Button(
        onClick = onStop,
        enabled = !sent && (bolus as? AutomaticBolus.Running)?.complete != true,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.buttonColors(
            containerColor = homeColors.act,
            contentColor = homeColors.onAct,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        ),
        modifier = modifier.heightIn(min = 64.dp)
    ) {
        Row(
            modifier = Modifier.clearAndSetSemantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!sent) Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(24.dp * HomeGrid.iconScale))
            Text(stringResource(if (sent) R.string.home_stop_sent else if (stopSent != null) R.string.home_stop_again else R.string.home_stop), style = MaterialTheme.typography.titleMedium.steady)
        }
    }
}

@Composable
private fun ProgressLine(share: Float, modifier: Modifier) {
    Box(modifier.fillMaxWidth().clip(CircleShape).background(MaterialTheme.colorScheme.outlineVariant)) {
        Spacer(Modifier.fillMaxWidth(share).fillMaxHeight().background(MaterialTheme.colorScheme.primary))
    }
}

/** Null when it is not known. */
internal val AutomaticBolus.share: Float?
    get() = when (this) {
        is AutomaticBolus.Waiting -> 0f
        is AutomaticBolus.Running -> if (amount > 0) (given / amount).toFloat().coerceIn(0f, 1f) else null
        else                      -> null
    }

@Composable
internal fun AutomaticBolus.spokenState(): String? = when (this) {
    is AutomaticBolus.Waiting         -> stringResource(R.string.home_bolus_waiting)
    is AutomaticBolus.Running         -> stringResource(R.string.home_a11y_bolus_given, units(given), units(amount))
    is AutomaticBolus.StopSent        -> stringResource(R.string.home_stop_sent)
    is AutomaticBolus.ProgressUnknown -> stringResource(R.string.home_automatic_bolus_unknown)
    is AutomaticBolus.Ended           -> null
}

@Composable
private fun AutomaticBolus.note(): String = when (this) {
    is AutomaticBolus.Waiting         -> stringResource(R.string.home_bolus_waiting)
    is AutomaticBolus.Running         -> stringResource(R.string.home_bolus_not_counted)
    is AutomaticBolus.StopSent        -> stringResource(R.string.home_bolus_stop_sent)
    is AutomaticBolus.ProgressUnknown -> stringResource(R.string.home_automatic_bolus_unknown) + ". " + stringResource(R.string.home_bolus_progress_unknown)

    is AutomaticBolus.Ended           -> {
        val recorded = recorded
        val amount = amount
        when {
            recorded == null -> stringResource(R.string.home_bolus_record_unknown)
            amount == null   -> stringResource(R.string.home_bolus_recorded, units(recorded))
            else             -> stringResource(R.string.home_bolus_recorded_of, units(recorded), units(amount))
        }
    }
}
