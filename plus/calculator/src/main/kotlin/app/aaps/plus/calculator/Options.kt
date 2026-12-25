package app.aaps.plus.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.coerceIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.outlined.BreakfastDining
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LocalPizza
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.ItemIcon
import app.aaps.plus.home.ItemRow
import app.aaps.plus.home.ItemText
import app.aaps.plus.home.SheetFrame
import app.aaps.plus.home.SheetGroup
import app.aaps.plus.home.SheetItem
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.smaller
import kotlinx.coroutines.flow.drop

internal enum class CalculatorSheet { SUM, SETTINGS, PERCENTAGE, MEAL, PROFILE, NOTE }

private enum class TileLook { USUAL, CHANGED, URGENT }

private class OptionTile(val spot: Spot?, val icon: ImageVector, val text: String, val look: TileLook, val spoken: String, val sheet: CalculatorSheet, val enabled: Boolean = true)

/** What is not there leaves no gap. */
@Composable
internal fun OptionTiles(state: CalculatorState, height: Dp, open: (CalculatorSheet) -> Unit) {
    fun look(changed: Boolean) = if (changed) TileLook.CHANGED else TileLook.USUAL
    val meal = stringResource(state.meal.label)
    val noProfile = stringResource(R.string.calculator_no_profile)
    val tiles = listOfNotNull(
        OptionTile(
            Spot.PERCENTAGE, Icons.Outlined.Tune, stringResource(R.string.calculator_percentage, state.percentage), look(state.percentage != state.usualPercentage),
            stringResource(R.string.calculator_a11y_percentage, state.percentage), CalculatorSheet.PERCENTAGE
        ),
        OptionTile(Spot.MEAL, state.meal.icon, meal, look(state.meal != CarbsType.BREAD), stringResource(R.string.calculator_a11y_meal, meal), CalculatorSheet.MEAL),
        state.profiles?.let {
            val name = state.profile?.name ?: noProfile
            OptionTile(
                Spot.PROFILE, Icons.Outlined.Person, name, if (state.profile == null) TileLook.URGENT else look(!state.profile.isRunning),
                stringResource(R.string.calculator_a11y_profile, name), CalculatorSheet.PROFILE,
                enabled = it.isNotEmpty()
            )
        },
        state.note?.let {
            OptionTile(
                null, Icons.Outlined.Edit, it.ifEmpty { stringResource(R.string.calculator_note) }, look(it.isNotEmpty()),
                if (it.isEmpty()) stringResource(R.string.calculator_a11y_add_note) else stringResource(R.string.calculator_a11y_note, it), CalculatorSheet.NOTE
            )
        }
    )
    Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        for (row in tiles.chunked(if (isBigText) 1 else 2)) Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            for (tile in row) OptionButton(tile, Modifier.weight(1f).heightIn(min = height).let { if (tile.spot == null) it else it.at(tile.spot) }) { open(tile.sheet) }
        }
    }
}

@Composable
private fun OptionButton(tile: OptionTile, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val (color, ink) = when (tile.look) {
        TileLook.USUAL   -> scheme.surfaceContainerHigh to scheme.onSurface
        TileLook.CHANGED -> scheme.primaryContainer to scheme.onPrimaryContainer
        TileLook.URGENT  -> homeColors.act to homeColors.onAct
    }
    val quiet = if (tile.look == TileLook.USUAL) scheme.onSurfaceVariant else ink
    val isChoice = tile.sheet != CalculatorSheet.NOTE && tile.enabled
    FilledTonalButton(
        onClick = onClick,
        enabled = tile.enabled,
        shape = MaterialTheme.shapes.large,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = color, contentColor = ink, disabledContainerColor = color, disabledContentColor = ink),
        contentPadding = PaddingValues(start = HomeGrid.tilePadding, end = if (isChoice) 4.dp else HomeGrid.tilePadding, top = 4.dp, bottom = 4.dp),
        modifier = modifier
    ) {
        Row(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = tile.spoken }, verticalAlignment = Alignment.CenterVertically) {
            Icon(tile.icon, contentDescription = null, tint = quiet, modifier = Modifier.padding(end = 8.dp).size(24.dp * HomeGrid.iconScale))
            val style = if (tile.look == TileLook.USUAL) nameStyle else nameStyle.copy(fontWeight = FontWeight.Medium)
            BoxWithConstraints(Modifier.weight(1f)) {
                Text(tile.text, style = fitting(listOf(1f, 0.94f, 0.88f).map(style::smaller), maxWidth) { listOf(tile.text to it) }, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            if (isChoice) Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = quiet, modifier = Modifier.size(24.dp))
        }
    }
}

/** What it shows can be gone when the calculator comes back. */
internal fun CalculatorSheet.hasContents(state: CalculatorState): Boolean = when (this) {
    CalculatorSheet.SUM                                                        -> state.receipt != null
    CalculatorSheet.PROFILE                                                    -> !state.profiles.isNullOrEmpty()
    CalculatorSheet.NOTE                                                       -> state.note != null
    CalculatorSheet.SETTINGS, CalculatorSheet.PERCENTAGE, CalculatorSheet.MEAL -> true
}

@Composable
internal fun CalculatorSheets(sheet: CalculatorSheet, state: CalculatorState, callbacks: CalculatorCallbacks, settings: @Composable () -> Unit, close: () -> Unit) {
    when (sheet) {
        CalculatorSheet.SUM        -> if (state.receipt != null) ReceiptSheet(state, state.receipt, close)
        CalculatorSheet.PERCENTAGE -> PercentageSheet(state, callbacks) {
            callbacks.onLeave(TypedField.PERCENTAGE)
            close()
        }

        CalculatorSheet.MEAL       -> CalculatorSheet(stringResource(R.string.calculator_meal), close) {
            SheetGroup {
                for (meal in CarbsType.entries) Choice(meal.icon, stringResource(meal.label), split(meal, state.carbs, state.carbTime), meal == state.meal) {
                    callbacks.onMeal(meal)
                    close()
                }
            }
        }

        CalculatorSheet.PROFILE    -> CalculatorSheet(stringResource(R.string.calculator_profile), close) {
            SheetGroup {
                for (option in state.profiles.orEmpty()) Choice(
                    Icons.Outlined.Person, option.name, stringResource(if (option.isRunning) R.string.calculator_profile_running else R.string.calculator_profile_stored), option.index == state.profile?.index
                ) {
                    callbacks.onProfile(option)
                    close()
                }
            }
        }

        CalculatorSheet.NOTE       -> NoteSheet(state.note.orEmpty(), callbacks.onNote, close)
        CalculatorSheet.SETTINGS   -> SettingsSheet(settings) {
            callbacks.onSettingsClosed()
            close()
        }
    }
}

@Composable
internal fun CalculatorSheet(title: String, close: () -> Unit, headerAction: @Composable RowScope.() -> Unit = {}, content: @Composable ColumnScope.() -> Unit) = SheetFrame(title, close, headerAction, hasHandle = !isLow) {
    InSheet()
    content()
}

/** A sheet is a window of its own. */
@Composable
private fun InSheet() {
    KeepKeyboard(LocalFieldInUse.current)
    NoPushingUp()
    if (isLow) NoStatusBar()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(settings: @Composable () -> Unit, close: () -> Unit) =
    ModalBottomSheet(close, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = MaterialTheme.colorScheme.surface) {
        InSheet()
        settings()
    }

@Composable
private fun PercentageSheet(state: CalculatorState, callbacks: CalculatorCallbacks, close: () -> Unit) {
    val low = isLow
    val limit = state.typing[TypedField.PERCENTAGE]?.limit
    val said: @Composable (Modifier) -> Unit = {
        if (limit != null) Text(if (limit.value.isEmpty()) limit.text() else stringResource(R.string.calculator_percentage_range, LEAST_PERCENTAGE, MOST_PERCENTAGE), style = labelStyle, color = MaterialTheme.colorScheme.error, modifier = it)
    }
    CalculatorSheet(stringResource(R.string.calculator_percentage_name), close, {
        // Under the field it would lie behind the keyboard.
        if (low && limit != null) said(Modifier) else DoseInTitle(state.takeIf { limit == null })
    }) { PercentageChoice(state, callbacks, close) { if (!low) said(Modifier.align(Alignment.CenterHorizontally)) } }
}

/** The sheet covers the button. Null while no dose follows from what is typed. */
@Composable
private fun DoseInTitle(state: CalculatorState?) {
    val spoken = state?.takeIf { it.dose != null }?.let { spokenDose(it) }
    val units = state?.dose?.let { "${unitsText(it, state.decimals)} ${stringResource(R.string.calculator_unit_insulin)}" } ?: stringResource(R.string.calculator_unknown)
    Text(units, style = nameStyle, color = quietInk, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 8.dp).semantics {
        liveRegion = LiveRegionMode.Polite
        if (spoken != null) contentDescription = spoken
    })
}

@Composable
private fun PercentageChoice(state: CalculatorState, callbacks: CalculatorCallbacks, close: () -> Unit, flaw: @Composable ColumnScope.() -> Unit) {
    val name = stringResource(R.string.calculator_percentage_name)
    val typing = state.typing[TypedField.PERCENTAGE]
    val limit = typing?.limit
    val wrong = limit != null
    Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        Stepper(
            field = TypedField.PERCENTAGE, value = "${state.percentage}", unit = stringResource(R.string.calculator_unit_percent), name = name, spokenUnit = stringResource(R.string.calculator_unit_percent),
            typing = typing, wrong = wrong, standing = Standing.SET, callbacks = callbacks, canLess = typing.canLess && (typing.isRefused || state.percentage > LEAST_PERCENTAGE), canMore = typing.canMore && (typing.isRefused || state.percentage < MOST_PERCENTAGE),
            modifier = Modifier.fillMaxWidth(), style = figureStyle, minHeight = 48.dp
        )
        flaw()
        Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
            for (percent in listOf(50, 80, 100, 120, 150)) HelpButton("$percent", stringResource(R.string.calculator_a11y_percent, percent), Modifier.weight(1f)) {
                callbacks.onPercentage(percent)
                close()
            }
        }
    }
}

@Composable
private fun NoteSheet(note: String, onNote: (String) -> Unit, close: () -> Unit) = CalculatorSheet(stringResource(R.string.calculator_note), close) {
    val name = stringResource(R.string.calculator_note)
    val scheme = MaterialTheme.colorScheme
    val inUse = LocalFieldInUse.current
    val text = remember { TextFieldState(note, if (inUse.restored) inUse.selection.coerceIn(0, note.length) else TextRange(note.length)) }
    val withKeyboard = remember { !inUse.restored || inUse.keyboard }
    val tell by rememberUpdatedState(onNote)
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(text) { snapshotFlow { text.text.toString() }.drop(1).collect { tell(it) } }
    LaunchedEffect(text) { snapshotFlow { text.selection }.collect { inUse.selection = it } }
    OutlinedTextField(
        text, Modifier.fillMaxWidth().focusRequester(focus).semantics { contentDescription = name }, textStyle = nameStyle, shape = MaterialTheme.shapes.large, keyboardOptions = KeyboardOptions(showKeyboardOnFocus = withKeyboard),
        colors = OutlinedTextFieldDefaults.colors(unfocusedContainerColor = scheme.surfaceContainerLowest, focusedContainerColor = scheme.surfaceContainerLowest, unfocusedBorderColor = quietEdge)
    )
}

@Composable
private fun Choice(icon: ImageVector, name: String, detail: String?, chosen: Boolean, onClick: () -> Unit) = SheetItem(Modifier.semantics { selected = chosen }, onClick = onClick) {
    ItemRow {
        ItemIcon(icon)
        ItemText(name, detail, Modifier.weight(1f))
        RadioButton(chosen, onClick = null)
    }
}

/** What becomes of the entered carbs, or of 100 % while there are none. */
@Composable
private fun split(meal: CarbsType, entered: Int, carbTime: Int): String? {
    val whole = if (entered > 0) entered else 100
    val later = meal.eCarbs(whole).takeIf { it > 0 } ?: return null
    val unit = stringResource(if (entered > 0) R.string.calculator_unit_carbs else R.string.calculator_unit_percent)
    val from = meal.eCarbsDelayMinutes + carbTime
    return stringResource(R.string.calculator_split, meal.carbsNow(whole), later, unit, CarbsLater(later, from, from + meal.eCarbsDurationHours * 60).span())
}

/** "in 1 to 4 h", or "in 1:20 to 4:20 h" when it is not in whole hours. */
@Composable
internal fun CarbsLater.span(): String {
    fun time(minutes: Int) = if (from % 60 == 0) "${minutes / 60}" else "${minutes / 60}:${"${minutes % 60}".padStart(2, '0')}"
    return if (from <= 0) stringResource(R.string.calculator_span_from_now, time(to)) else stringResource(R.string.calculator_span, time(from), time(to))
}

internal val CarbsType.label: Int
    get() = when (this) {
        CarbsType.BREAD -> R.string.calculator_bread
        CarbsType.CAKE  -> R.string.calculator_cake
        CarbsType.PIZZA -> R.string.calculator_pizza
    }

internal val CarbsType.icon: ImageVector
    get() = when (this) {
        CarbsType.BREAD -> Icons.Outlined.BreakfastDining
        CarbsType.CAKE  -> Icons.Outlined.Cake
        CarbsType.PIZZA -> Icons.Outlined.LocalPizza
    }

private val LEAST_PERCENTAGE = Constants.WIZARD_PERCENTAGE_RANGE.start.toInt()
private val MOST_PERCENTAGE = Constants.WIZARD_PERCENTAGE_RANGE.endInclusive.toInt()
