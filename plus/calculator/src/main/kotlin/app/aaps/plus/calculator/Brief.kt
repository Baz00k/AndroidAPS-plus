package app.aaps.plus.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.core.interfaces.utils.Round
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.asDp
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.smaller

/** What changes the dose and can be out of sight when the screen is low. The first is the most urgent. */
internal enum class Spot { GLUCOSE, TREND, TARGET, CARBS_ON_BOARD, INSULIN_ON_BOARD, PERCENTAGE, MEAL, PROFILE, CORRECTION }

/** Which of those [hidden] the user has to know of: what is not at its usual value and stands neither in a notice nor on the button. */
internal fun CalculatorState.toTell(hidden: Set<Spot>): List<Spot> = Spot.entries.filter { spot ->
    spot in hidden && when (spot) {
        Spot.GLUCOSE          -> glucose !is CalculatorGlucose.Current || glucose.range != GlucoseRange.IN_RANGE || !glucoseLine.on
        Spot.TREND            -> CountSwitch.TREND in unusual
        Spot.TARGET           -> target != null
        Spot.CARBS_ON_BOARD   -> CountSwitch.CARBS_ON_BOARD in unusual
        Spot.INSULIN_ON_BOARD -> !insulinOnBoard.on && Notice.InsulinNotCounted !in notices
        Spot.PERCENTAGE       -> percentage != usualPercentage
        Spot.MEAL             -> meal != CarbsType.BREAD && notices.none { it is Notice.MoreLater }
        Spot.PROFILE          -> profile != null && !profile.isRunning
        Spot.CORRECTION       -> (total != null || !Round.isSame(correction, 0.0)) && notices.none { it is Notice.Suggested }
    }
}

/** Text without a surface, so that nobody takes it for a control. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InBrief(state: CalculatorState, spots: List<Spot>, modifier: Modifier = Modifier) = CompositionLocalProvider(LocalMany provides (state.toTell(Spot.entries.toSet()).size > MANY)) {
    FlowRow(modifier.fillMaxWidth(), Arrangement.spacedBy(if (LocalMany.current) 8.dp else 12.dp)) { for (spot in spots) InBrief(state, spot) }
}

/**
 * So many that they only fit beside the keyboard in the smallest window when they are smaller. Not by those out of sight:
 * smaller text uncovers a line, which then is not told, and larger text would cover it again without end.
 */
private val LocalMany = compositionLocalOf { false }
private const val MANY = 5

private val briefStyle: TextStyle
    @Composable get() = labelStyle.copy(fontWeight = FontWeight.Medium).let { if (LocalMany.current) it.smaller(minOf(1f, 12.dp / it.fontSize.asDp())) else it }

@Composable
private fun InBrief(state: CalculatorState, spot: Spot) {
    when (spot) {
        Spot.GLUCOSE          -> GlucoseInBrief(state)
        Spot.TREND            -> CountInBrief(stringResource(R.string.calculator_trend), state.trend, state.decimals)
        Spot.TARGET           -> state.target?.let { CountInBrief(stringResource(R.string.calculator_target, it.value), it.line, state.decimals) }
        Spot.CARBS_ON_BOARD   -> CountInBrief(stringResource(R.string.calculator_carbs_on_board), state.carbsOnBoard, state.decimals)
        Spot.INSULIN_ON_BOARD -> CountInBrief(stringResource(R.string.calculator_insulin_on_board), state.insulinOnBoard, state.decimals)
        Spot.PERCENTAGE       -> One(stringResource(R.string.calculator_percentage, state.percentage), Icons.Outlined.Tune)
        Spot.MEAL             -> One(stringResource(state.meal.label), state.meal.icon)
        Spot.PROFILE          -> One(state.profile?.name.orEmpty(), Icons.Outlined.Person)

        Spot.CORRECTION       -> {
            val units = state.total?.let { unitsText(it, state.decimals) } ?: signedUnitsText(state.correction, state.decimals)
            One("${stringResource(if (state.total != null) R.string.calculator_total else R.string.calculator_correction)} $units ${stringResource(R.string.calculator_unit_insulin)}")
        }
    }
}

@Composable
private fun CountInBrief(name: String, line: CountedLine, decimals: Int) = One(name) { CountInBrief(line, decimals) }

/** Off, the units are struck, as in their line. */
@Composable
private fun CountInBrief(line: CountedLine, decimals: Int) {
    val units = line.units?.let { "${signedUnitsText(it, decimals)} ${stringResource(R.string.calculator_unit_insulin)}" }
    Text(
        text = units ?: stringResource(R.string.calculator_unknown), style = briefStyle.copy(textDecoration = if (line.on || units == null) null else TextDecoration.LineThrough),
        color = if (line.on || units == null) Color.Unspecified else homeColors.old, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 4.dp)
    )
}

@Composable
private fun GlucoseInBrief(state: CalculatorState) {
    val name = stringResource(R.string.calculator_glucose)
    val old = state.glucose as? CalculatorGlucose.Old
    val range = state.glucose.range
    when {
        old != null                                -> One(name) { Text(old.value, style = briefStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.padding(start = 4.dp)) }
        state.glucose is CalculatorGlucose.None    -> One("$name ${stringResource(R.string.calculator_unknown)}")
        else                                       -> One("$name ${state.glucose.value} ${stringResource(state.unit.label)}", range.icon, range.color) { CountInBrief(state.glucoseLine, state.decimals) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun One(text: String, icon: ImageVector? = null, ink: Color? = null, after: @Composable () -> Unit = {}) = FlowRow(Modifier.semantics(mergeDescendants = true) { }, itemVerticalAlignment = Alignment.CenterVertically) {
    if (icon != null) Icon(icon, contentDescription = null, tint = ink ?: quietInk, modifier = Modifier.padding(end = 4.dp).size((if (ink != null) 10.dp else if (LocalMany.current) 14.dp else 18.dp) * HomeGrid.iconScale))
    Text(text, style = briefStyle, color = ink ?: Color.Unspecified)
    after()
}
