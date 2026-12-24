package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.steady

/**
 * Direction C. The carbs, four lines that say in words what else makes the dose, and the dose. What each line gives or takes stands at
 * its end, so the four figures add up to the button. A tap unfolds a line in its place; the carbs and the button never leave.
 */
@Composable
internal fun Summary(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val scheme = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalContentColor provides scheme.onSurface) { Column(Modifier.fillMaxSize().background(scheme.surface).statusBarsPadding().imePadding().navigationBarsPaddingUnlessTyping(state)) {
        TopBar(callbacks)
        Carbs(state, callbacks, Modifier.padding(horizontal = HomeGrid.margin))
        Spacer(Modifier.height(HomeGrid.gap))
        BoxWithConstraints(Modifier.weight(1f).padding(horizontal = HomeGrid.margin)) {
            val room = with(LocalDensity.current) { maxHeight.roundToPx() }
            val scroll = rememberScrollState()
            var above by remember { mutableIntStateOf(0) }
            var all by remember { mutableIntStateOf(0) }
            val typingBelow = state.typing != null && state.typing.field != TypedField.CARBS
            Column(Modifier.verticalScroll(scroll)) {
                Box(Modifier.onSizeChanged { all = it.height }) { SummaryLines(state, callbacks) { above = it } }
                // The line being typed in goes right under the carbs.
                if (typingBelow) Spacer(Modifier.height(with(LocalDensity.current) { (above + room - all).coerceAtLeast(0).toDp() }))
            }
            if (typingBelow) LaunchedEffect(above, all, scroll.maxValue) { scroll.scrollTo(above) }
        }
        DoseBar(state, callbacks)
    } }
}

@Composable
private fun Modifier.navigationBarsPaddingUnlessTyping(state: CalculatorState) = if (state.typing == null) navigationBarsPadding() else this

@Composable
private fun TopBar(callbacks: CalculatorCallbacks) = Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, "Close") }
    Text("Calculator", style = figureStyle.copy(fontSize = largeText(22, 0.5f)), modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() })
    IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, "Calculator settings", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun Carbs(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val typing = state.typing?.takeIf { it.field == TypedField.CARBS }
    val error = typing?.error
    val shape = MaterialTheme.shapes.large
    val edge = when {
        error != null  -> scheme.error
        typing != null -> scheme.primary
        else           -> Color.Transparent
    }
    val number = MaterialTheme.typography.displayLarge.steady.copy(fontSize = largeText(57, 0.4f), lineHeight = 1.em, fontWeight = FontWeight.Medium, letterSpacing = (-0.03).em)
    val field = @Composable {
        Column {
            Text(if (error == null) "Carbs" else "Carbs · $error", style = labelStyle.copy(fontWeight = if (error == null) FontWeight.Normal else FontWeight.Medium), color = if (error == null) scheme.onSurfaceVariant else scheme.error)
            Row {
                Text(typing?.text ?: state.carbs.toString(), style = number, color = if (state.carbs == 0) homeColors.old else scheme.onSurface, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                if (typing != null) Caret(number, edge, Modifier.align(Alignment.CenterVertically))
                Text("g", style = figureStyle, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 6.dp).alignByBaseline())
            }
        }
    }
    val buttons = @Composable {
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (grams in state.addButtons) SoftButton(if (grams < 0) "−${-grams} g" else "+$grams g", Modifier.width(if (isBigText) 88.dp else 56.dp)) { callbacks.onAddCarbs(grams) }
        }
    }
    Box(modifier.fillMaxWidth().background(scheme.surfaceContainer, shape).border(2.dp, edge, shape).padding(start = HomeGrid.tilePadding, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
        if (isBigText) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            field()
            // Typing in another field needs the room.
            if (state.typing == null || typing != null) buttons()
        }
        else Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) { field() }
            buttons()
        }
    }
}

@Composable
internal fun Caret(style: TextStyle, color: Color, modifier: Modifier = Modifier) =
    Box(modifier.padding(start = 2.dp).width(2.dp).height(with(LocalDensity.current) { style.fontSize.toDp() } * 0.9f).background(color))

// ---- the dose

@Composable
private fun DoseBar(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(
    Modifier.padding(horizontal = HomeGrid.margin, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)
) {
    notice(state)?.let { (icon, title, text) -> Notice(icon, title, text) }
    val scheme = MaterialTheme.colorScheme
    val on = state.canGive
    val busy = state.preparing
    val (verb, amount) = buttonText(state)
    Surface(
        onClick = callbacks.onDose,
        enabled = on,
        shape = MaterialTheme.shapes.large,
        color = if (on || busy) scheme.primary else scheme.surfaceContainer,
        contentColor = if (on || busy) scheme.onPrimary else scheme.onSurfaceVariant,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.heightIn(min = 72.dp).padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.Center, Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator({ 0.7f }, Modifier.padding(end = 16.dp).size(28.dp), color = scheme.onPrimary, trackColor = Color.Transparent, strokeWidth = 3.dp)
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (verb != null) Text(verb, style = if (amount == null) nameStyle.copy(fontWeight = FontWeight.Medium) else labelStyle, textAlign = TextAlign.Center)
                if (amount != null) Text(amount, style = MaterialTheme.typography.headlineMedium.steady.copy(fontSize = largeText(28, 0.4f), fontWeight = FontWeight.Medium), textAlign = TextAlign.Center)
            }
        }
    }
}

@Composable
private fun buttonText(state: CalculatorState): Pair<String?, String?> {
    val dateUtil = LocalDateUtil.current
    if (state.noResult == NoResult.CARBS_OVER_LIMIT) return "No dose: too many carbs" to null
    if (state.noResult == NoResult.NO_PROFILE) return "No dose: no active profile" to null
    val dose = state.dose ?: return "No dose" to null
    val grams = listOfNotNull(state.carbsNow.takeIf { it > 0 }, state.laterCarbs?.grams).joinToString(" + ").takeIf { it.isNotEmpty() }?.let { "$it g" }
    if (dose == 0.0 && grams == null) return "No insulin needed" to null
    val amount = listOfNotNull(units(dose).takeIf { dose > 0 }, grams).joinToString(" · ")
    val later = state.carbTime > 0 && grams != null
    val verb = when {
        state.preparing                             -> "Preparing"
        dose == 0.0                                 -> "No insulin, record carbs"
        state.recordOnly != null                    -> "Record only"
        later                                       -> "Give now, meal at ${dateUtil.timeString(state.now + state.carbTime * 60_000L)}"
        else                                        -> "Give"
    }
    val suggested = if (state.correction != 0.0 && !state.preparing) " · suggested ${units(suggested(state))}" else ""
    return verb + suggested to amount
}

private fun notice(state: CalculatorState): Triple<ImageVector, String, String>? = when {
    state.recordOnly != null -> Triple(Icons.Outlined.WarningAmber, "Recorded only, not delivered", state.recordOnly.text)
    state.automaticBolus != null -> Triple(Icons.Outlined.Info, "Wait for the automatic bolus", "${units(state.automaticBolus)} is being given")
    state.limitedBy is DoseLimit.MaxBolus -> Triple(Icons.Outlined.WarningAmber, "Cut to your limit of ${units(state.limitedBy.units)}", "Calculated ${units(state.total)}")
    state.missingCarbs != null -> Triple(Icons.Outlined.WarningAmber, "${state.missingCarbs} g ${if (state.carbs > 0) "more " else ""}carbs needed", if ((state.glucose as? CalculatorGlucose.Sensor)?.range == GlucoseRange.LOW) "Glucose is low" else "More insulin on board than needed now")
    else -> null
}

@Composable
private fun Notice(icon: ImageVector, title: String, text: String) {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().background(scheme.surfaceContainerHighest, MaterialTheme.shapes.large).padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp * HomeGrid.iconScale), tint = homeColors.warning)
        Column {
            Text(title.replace(" U", "\u00a0U"), style = nameStyle.copy(fontWeight = FontWeight.Medium), color = scheme.onSurface)
            Text(text, style = labelStyle, color = scheme.onSurfaceVariant)
        }
    }
}

/** On a tile, for a small step. */
@Composable
internal fun SoftButton(text: String, modifier: Modifier = Modifier, spoken: String = text, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(modifier.heightIn(min = 48.dp).background(scheme.surfaceBright, RoundedCornerShape(12.dp)).clickable(onClickLabel = spoken, onClick = onClick), contentAlignment = Alignment.Center) {
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), color = scheme.primary, maxLines = 1, softWrap = false)
    }
}
