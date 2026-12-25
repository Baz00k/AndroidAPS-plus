package app.aaps.plus.calculator

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.utils.Round
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.bottomBarSafeArea
import app.aaps.core.ui.compose.clearFocusOnTap
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle
import app.aaps.core.ui.compose.stringResource as upstreamString

@Immutable
class CalculatorCallbacks(
    val onClose: () -> Unit = {},
    val onType: (TypedField, String) -> Unit = { _, _ -> },
    val onLeave: (TypedField) -> Unit = {},
    /** Up or down by one step. */
    val onStep: (TypedField, Int) -> Unit = { _, _ -> },
    val onAddCarbs: (Int) -> Unit = {},
    val onTypeTotal: () -> Unit = {},
    val onBackToSuggested: () -> Unit = {},
    val onSwitch: (CountSwitch, Boolean) -> Unit = { _, _ -> },
    val onDose: (CalculatorState) -> Unit = {}
)

/** A short screen gives up space around the lines, so that glucose stays in sight above the keyboard. */
private val isShortScreen: Boolean @Composable get() = LocalConfiguration.current.screenHeightDp < 840

/** Null [state]: not read yet. */
@Composable
internal fun CalculatorContent(state: CalculatorState?, callbacks: CalculatorCallbacks) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column(Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        Bar(callbacks)
        if (state != null) {
            val tight = state.notices.isNotEmpty() && state.typing.isNotEmpty()
            Entries(state, callbacks, fade = if (tight) 12.dp else 28.dp, Modifier.weight(1f))
            Column(Modifier.bottomBarSafeArea().padding(horizontal = HomeGrid.margin).padding(bottom = 8.dp)) {
                NoticeLine(state.notices, state.decimals, if (isShortScreen) 24.dp else if (tight) 28.dp else 36.dp)
                DoseButton(state, { callbacks.onDose(state) }, Modifier.padding(top = if (state.notices.isEmpty()) 8.dp else 0.dp))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(callbacks: CalculatorCallbacks) = TopAppBar(
    title = { Text(stringResource(R.string.calculator_title), style = figureStyle.copy(fontSize = largeText(22, 0.5f)), maxLines = 1, modifier = Modifier.semantics { heading() }) },
    navigationIcon = { IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = upstreamString(CoreUiStrings.close)) } },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
)

@Composable
private fun Entries(state: CalculatorState, callbacks: CalculatorCallbacks, fade: Dp, modifier: Modifier) {
    val scroll = rememberScrollState()
    val page = MaterialTheme.colorScheme.surface
    Column(
        modifier.drawWithContent {
            drawContent()
            val height = fade.toPx()
            if (scroll.maxValue - scroll.value > 4.dp.toPx())
                drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.5f to page, startY = size.height - height, endY = size.height), Offset(0f, size.height - height))
        }.verticalScroll(scroll).clearFocusOnTap(LocalFocusManager.current).padding(horizontal = HomeGrid.margin),
        verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 8.dp else 16.dp)
    ) {
        EnterCard(state, callbacks)
        CountsCard(state, callbacks)
        if (state.percentage != 100) Percentage(state.percentage)
    }
}

@Composable
internal fun LineCard(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.fillMaxWidth()
) { Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), content = content) }

@Composable
private fun EnterCard(state: CalculatorState, callbacks: CalculatorCallbacks) = LineCard {
    val height = if (isShortScreen) 52.dp else 56.dp
    CarbsLine(state, callbacks, height)
    CorrectionLine(state, callbacks, height)
}

@Composable
private fun CarbsLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val name = stringResource(R.string.calculator_carbs)
    val typing = state.typing[TypedField.CARBS]
    val tooMany = typing?.limit != null || state.carbs > state.maxCarbs
    EnterLine(name, inputOf(typing, tooMany), height, helps = {
        for (grams in state.addButtons) HelpButton(
            text = if (grams < 0) "$MINUS${-grams}" else "+$grams",
            spoken = if (grams < 0) stringResource(R.string.calculator_a11y_take_off, -grams) else stringResource(R.string.calculator_a11y_add, grams),
            enabled = if (grams < 0) state.carbs > 0 else state.carbs < state.maxCarbs,
            modifier = Modifier.weight(1f)
        ) { callbacks.onAddCarbs(grams) }
    }) {
        Stepper(
            field = TypedField.CARBS, value = "${state.carbs}", unit = stringResource(R.string.calculator_unit_carbs), name = name,
            spokenUnit = stringResource(R.string.calculator_a11y_grams), typing = typing, wrong = tooMany,
            standing = if (state.carbs == 0) Standing.USUAL else Standing.SET, callbacks = callbacks, modifier = it, style = figureStyle, minHeight = 48.dp,
            canLess = state.carbs > 0, canMore = typing.canMore && state.carbs < state.maxCarbs
        )
    }
}

/** The whole dose can be typed instead, in the same field, and then stays there. */
@Composable
private fun CorrectionLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val whole = state.total != null || TypedField.DOSE in state.typing
    val field = if (whole) TypedField.DOSE else TypedField.CORRECTION
    val typing = state.typing[field]
    val name = stringResource(if (whole) R.string.calculator_total else R.string.calculator_correction)
    val unit = stringResource(R.string.calculator_unit_insulin)
    val wrong = typing?.limit != null
    val focus = rememberFieldFocus()
    val none = Round.isSame(state.correction, 0.0)
    val suggested = state.suggested?.let { unitsText(it, state.decimals) } ?: stringResource(R.string.calculator_unknown)
    val dose = state.total ?: state.dose ?: state.suggested
    EnterLine(name, inputOf(typing, wrong, focus.has), height, helps = when {
        !focus.has && !wrong && typing == null -> null
        whole                                  -> ({ HelpButton("$suggested $unit", stringResource(R.string.calculator_a11y_back_to, suggested), Modifier.weight(1f), Icons.AutoMirrored.Filled.Undo, enabled = state.suggested != null, onClick = callbacks.onBackToSuggested) })
        else                                   -> ({
            HelpButton(stringResource(R.string.calculator_total), stringResource(R.string.calculator_total), Modifier.weight(1f), enabled = state.noResult !is NoResult.NoProfile) {
                callbacks.onTypeTotal()
                focus.requester.requestFocus()
            }
        })
    }) {
        Stepper(
            field = field,
            value = when {
                state.total != null -> unitsText(state.total, state.decimals)
                whole               -> suggested
                none                -> "0"
                else                -> signedUnitsText(state.correction, state.decimals)
            },
            unit = unit, name = name, spokenUnit = stringResource(R.string.calculator_a11y_units), typing = typing, wrong = wrong,
            standing = if (state.total != null || !whole && !none) Standing.CHANGED else if (whole) Standing.SET else Standing.USUAL,
            callbacks = callbacks, modifier = it, focus = focus, decimals = state.decimals,
            canLess = typing.canLess && if (whole) dose != null && dose > 0 else state.correction > -state.maxBolus,
            canMore = typing.canMore && if (whole) dose != null && dose < state.maxBolus else state.correction < state.maxBolus
        )
    }
}

/** Upstream starts with the percentage of the settings. It cannot be changed here yet, but it changes the dose. */
@Composable
private fun Percentage(percentage: Int) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.primaryContainer,
    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
    modifier = Modifier.fillMaxWidth()
) {
    Row(Modifier.heightIn(min = 48.dp).padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(24.dp * HomeGrid.iconScale))
        Text(stringResource(R.string.calculator_percentage, percentage), style = nameStyle.copy(fontWeight = FontWeight.Medium))
    }
}

/** In the free space above the button, two to a line. */
@Composable
private fun NoticeLine(notices: List<Notice>, decimals: Int, height: Dp) {
    val texts = notices.map { it.text(decimals) }
    val warns = notices.any { !it.quiet }
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }.heightIn(min = if (notices.isEmpty()) 0.dp else height).padding(horizontal = HomeGrid.tilePadding),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically
    ) {
        if (warns) Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp * HomeGrid.iconScale))
        if (texts.isNotEmpty()) Text(
            // Broken between two, not within one.
            text = if (isBigText) texts.joinToString("\n") else texts.chunked(2).joinToString("\n") { line -> line.joinToString(" · ") { it.replace(' ', '\u00a0') } },
            style = if (warns) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle,
            color = if (warns) Color.Unspecified else quietInk,
            modifier = Modifier.padding(vertical = 2.dp)
        )
    }
}

@Composable
private fun Notice.text(decimals: Int): String = when (this) {
    Notice.NotDelivered       -> stringResource(R.string.calculator_not_delivered)
    Notice.AutomaticBolus     -> stringResource(R.string.calculator_automatic_bolus)
    Notice.InsulinNotCounted  -> stringResource(R.string.calculator_insulin_not_counted)
    is Notice.CutFrom         -> stringResource(R.string.calculator_cut_from, unitsText(units, decimals))
    is Notice.CarbsNeeded     -> stringResource(if (alone) R.string.calculator_carbs_needed else R.string.calculator_more_carbs, grams)
    is Notice.WhyNotDelivered -> reason.reason ?: stringResource(R.string.calculator_pump_not_ready)
    is Notice.Suggested       -> stringResource(R.string.calculator_suggested, unitsText(units, decimals))
}
