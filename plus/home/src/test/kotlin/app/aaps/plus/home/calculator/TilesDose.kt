package app.aaps.plus.home.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.smaller
import app.aaps.plus.home.steady

private class Notice(val title: String, val more: String, val warns: Boolean = true)

/** At most what the user must know before the tap, the most important first. */
private fun notices(state: CalculatorState): List<Notice> = listOfNotNull(
    state.recordOnly?.let { Notice("Recorded only, not delivered", it.text) },
    state.automaticBolus?.let { Notice("Automatic bolus running, ${units(it)}", "You can go on when it is done") },
    state.limitedBy?.let { Notice("Cut to your limit of ${units(state.maxBolus)}", "The sum is ${units(state.total)}") },
    state.missingCarbs?.let { Notice(if (state.carbs > 0) "$it g more carbs needed" else "$it g of carbs needed", "The sum is ${units(state.sum)}") },
    when ((state.switch(CalculatorSwitch.GLUCOSE).position as? SwitchPosition.Unavailable)?.reason) {
        SwitchReason.OLD_GLUCOSE -> Notice("Dose without glucose", "The last reading is too old")
        SwitchReason.NO_GLUCOSE  -> Notice("Dose without glucose", "There is no reading")
        else                     -> null
    },
    if (state.correction == 0.0 || state.editor == CalculatorEditor.CORRECTION) null else Notice("Suggested ${units(state.suggested)}", "Changed by hand: ${signedUnits(state.correction)}", warns = false)
)

/** What is not as usual in the tiles that lie under the keyboard. */
private fun hiddenChanges(state: CalculatorState): String? = buildList {
    if (state.percentage != state.usualPercentage && state.editor != CalculatorEditor.PERCENTAGE) add("${state.percentage} %")
    if (state.laterCarbs != null) add(state.meal.words)
    if (state.profile != state.activeProfile && state.profile != null) add(state.profile)
    if (state.switch(CalculatorSwitch.TEMPORARY_TARGET).isOn) add("target ${state.target.value}")
    if (state.switch(CalculatorSwitch.INSULIN_ON_BOARD).position == SwitchPosition.Off) add("insulin on board off")
}.takeIf { it.isNotEmpty() }?.joinToString(", ")

@Composable
internal fun DoseArea(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(
    modifier = Modifier.padding(horizontal = HomeGrid.margin, vertical = HomeGrid.gap), verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)
) {
    for (notice in notices(state)) if (state.typing == null) NoticeLine(notice) else ShortNotice(notice)
    if (state.typing != null) hiddenChanges(state)?.let {
        Text("Also set: $it", style = labelStyle.copy(fontWeight = FontWeight.Medium), modifier = Modifier.padding(horizontal = HomeGrid.tilePadding))
    }
    DoseButton(state, callbacks)
}

/** Above the keyboard there is room for one line. */
@Composable
private fun ShortNotice(notice: Notice) = Row(Modifier.fillMaxWidth().padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    if (notice.warns) Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp * HomeGrid.iconScale))
    Text(notice.title, style = labelStyle.copy(fontWeight = FontWeight.Medium), modifier = Modifier.alignByBaseline())
    if (!isBigText) Text(notice.more, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = Modifier.alignByBaseline())
}

@Composable
private fun NoticeLine(notice: Notice) = Row(Modifier.fillMaxWidth().padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(HomeGrid.tilePadding), Alignment.CenterVertically) {
    if (notice.warns) Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(24.dp * HomeGrid.iconScale))
    Column {
        Text(notice.title, style = labelStyle.copy(fontSize = largeText(16, 1f), fontWeight = FontWeight.Medium))
        Text(notice.more, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun DoseButton(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink) = when {
        state.preparing           -> scheme.primary to scheme.onPrimary
        !state.canGive            -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
        state.recordOnly != null  -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else                      -> scheme.primary to scheme.onPrimary
    }
    val large = MaterialTheme.typography.headlineLarge.steady.copy(fontSize = largeText(32, 0.4f), lineHeight = 1.15.em, fontWeight = FontWeight.Medium)
    Surface(callbacks.onDose, Modifier.fillMaxWidth(), enabled = state.canGive, shape = MaterialTheme.shapes.large, color = color, contentColor = ink) {
        Row(Modifier.heightIn(min = 72.dp).padding(horizontal = HomeGrid.tilePadding, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            @Composable fun Amount(label: String, value: String, unit: String, modifier: Modifier) = BoxWithConstraints(modifier) {
                val shares = List(10) { 1 - it * 0.05f }
                val name = labelStyle.copy(fontSize = largeText(14, 0.6f))
                val small = MaterialTheme.typography.titleMedium.steady.copy(fontSize = largeText(16, 0.4f))
                val nameStyle = fitting(shares.map { name.smaller(it) }, maxWidth) { listOf(label to it) }
                val share = fitting(shares, maxWidth) { listOf(value to large.smaller(it), " $unit" to small.smaller(it)) }
                Column {
                Text(label, style = nameStyle, maxLines = 1, softWrap = false)
                Row {
                    Text(value, style = large.smaller(share), maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                    Text(" $unit", style = small.smaller(share), maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                }
                }
            }
            val none = state.noResult
            if (none != null) {
                Column(Modifier.weight(1f)) {
                    Text("No dose", style = labelStyle)
                    Text(none.text, style = MaterialTheme.typography.titleLarge.steady)
                }
            } else {
                val carbs = state.carbsNow > 0 || state.laterCarbs != null
                Amount(
                    label = when {
                        state.preparing          -> "Preparing…"
                        state.dose == 0.0        -> "No insulin"
                        state.recordOnly != null -> "Record only"
                        else                     -> "Give now"
                    },
                    value = if (state.dose == 0.0) "0" else units(state.dose).removeSuffix(" U"), unit = "U", modifier = Modifier.weight(1f)
                )
                Row(Modifier.weight(1f).padding(start = HomeGrid.gap / 2 + HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (carbs) Amount(
                            label = if (state.carbTime == 0) "Carbs now" else if (state.carbTime > 0) "Carbs in ${state.carbTime} min" else "Carbs ${-state.carbTime} min ago",
                            value = state.carbsNow.toString() + (state.laterCarbs?.let { "+${it.grams}" }.orEmpty()), unit = "g", modifier = Modifier
                        )
                    }
                    if (state.preparing) CircularProgressIndicator(progress = { 0.7f }, trackColor = color, color = ink, strokeWidth = 3.dp, modifier = Modifier.size(28.dp))
                    else if (state.canGive) Icon(Icons.AutoMirrored.Filled.ArrowForward, contentDescription = null, modifier = Modifier.size(24.dp))
                }
            }
        }
    }
}
