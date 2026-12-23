package app.aaps.plus.home

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The amount on board with the bolus under it, no higher than the amount with its label. */
@Composable
internal fun ColumnScope.AutomaticBolusValue(onBoard: String?, bolus: AutomaticBolus, spokenOnBoard: String, room: Dp) {
    val big = isBigText
    val valueStyle = homeText(largeText(22, 0.6f), FontWeight.Medium)
    val labelStyle = homeText(14.sp)
    val lineStyle = homeText(12.sp)
    val label = stringResource(R.string.home_on_board)
    val unit = stringResource(R.string.home_unit_insulin)
    val amount = buildAnnotatedString {
        append(onBoard ?: stringResource(R.string.home_unknown))
        if (onBoard != null) withStyle(SpanStyle(fontSize = 0.7.em, fontWeight = FontWeight.Normal)) { append("\u00A0$unit") }
    }
    val units = bolus.amount?.let(::units)
    val long = when (bolus) {
        is AutomaticBolus.StopSent        -> stringResource(R.string.home_stop_sent)
        is AutomaticBolus.ProgressUnknown -> stringResource(R.string.home_automatic_bolus_unknown)
        else                              -> stringResource(R.string.home_automatic_bolus_units, units.orEmpty())
    }
    val short = when (bolus) {
        is AutomaticBolus.Waiting, is AutomaticBolus.Running -> stringResource(R.string.home_automatic_bolus_units_short, units.orEmpty())
        else                                                 -> long
    }
    val measurer = rememberTextMeasurer()
    val chevron = with(LocalDensity.current) { 14.sp.toDp() }
    val density = LocalDensity.current
    val labelFits = !big && with(density) { measurer.measure(amount, valueStyle).size.width + 6.dp.toPx() + measurer.measure(label, labelStyle).size.width <= room.toPx() }
    val longFits = with(density) { measurer.measure(long, lineStyle).size.width + chevron.toPx() <= room.toPx() }
    val spoken = listOfNotNull(
        spokenOnBoard,
        units?.let { stringResource(R.string.home_automatic_bolus_units, it) } ?: stringResource(R.string.home_automatic_bolus),
        bolus.spokenState(),
        stringResource(R.string.home_a11y_automatic_bolus_details)
    ).joinToString(". ")

    Column(Modifier.weight(1f).clearAndSetSemantics { contentDescription = spoken }, verticalArrangement = if (big) Arrangement.Top else Arrangement.Center) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(amount, style = valueStyle, maxLines = 1, modifier = Modifier.alignByBaseline())
            if (labelFits) Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.alignByBaseline())
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(if (longFits) long else short, style = lineStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (big) 2 else 1, modifier = Modifier.weight(1f, fill = false))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(chevron))
        }
    }
    bolus.share?.let { ProgressLine(it, Modifier.height(3.dp)) }
}

/** The bolus over the parts of the insulin on board. */
@Composable
internal fun AutomaticBolusDetails(bolus: AutomaticBolus, onStop: () -> Unit) {
    val ended = bolus is AutomaticBolus.Ended
    SheetHeading(stringResource(if (ended) R.string.home_automatic_bolus_ended else R.string.home_automatic_bolus))
    Column(Modifier.padding(horizontal = 4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
        Text(bolus.note(), style = homeText(14.sp), modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun Progress(bolus: AutomaticBolus, modifier: Modifier) {
    val total = bolus.amount?.let(::units)
    val given = (bolus as? AutomaticBolus.Running)?.given?.let(::units)
    val quiet = SpanStyle(fontSize = 14.sp, fontWeight = FontWeight.Normal, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
            style = homeText(largeText(22, 0.6f), FontWeight.Medium),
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
        shape = RoundedCornerShape(16.dp),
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
            if (!sent) Icon(Icons.Filled.Stop, contentDescription = null, modifier = Modifier.size(24.dp))
            Text(stringResource(if (sent) R.string.home_stop_sent else if (stopSent != null) R.string.home_stop_again else R.string.home_stop), style = homeText(largeText(18, 0.8f), FontWeight.Medium))
        }
    }
}

@Composable
private fun ProgressLine(share: Float, modifier: Modifier) {
    Box(modifier.fillMaxWidth().clip(CircleShape).background(homeColors.toGive)) {
        Spacer(Modifier.fillMaxWidth(share).fillMaxHeight().background(homeColors.given))
    }
}

/** Null when there is no line to draw. */
private val AutomaticBolus.share: Float?
    get() = when (this) {
        is AutomaticBolus.Waiting -> 0f
        is AutomaticBolus.Running -> (given / amount).toFloat().coerceIn(0f, 1f)
        else                      -> null
    }

@Composable
private fun AutomaticBolus.spokenState(): String? = when (this) {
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
