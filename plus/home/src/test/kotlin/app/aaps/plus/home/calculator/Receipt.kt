package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle

/**
 * Direction A: the sum is the screen. Every line has its amount at one edge, and the lines add up to the dose. One line is
 * open for typing; while the keyboard is there, the others fold to a printed strip.
 */
@Composable
internal fun Receipt(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val scheme = MaterialTheme.colorScheme
    Surface(color = scheme.surface, contentColor = scheme.onSurface, modifier = Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
            Bar(callbacks)
            Column(
                modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = HomeGrid.margin),
                verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)
            ) {
                val typing = state.typing
                if (typing == null || typing.field == TypedField.CARBS) CarbsEntry(state, callbacks) else OpenEntry(state, callbacks)
                if (typing != null) Strip(state, callbacks) else {
                    Lines(state, callbacks)
                    Paper {
                        ByHand(state, callbacks)
                        Pair(
                            first = { Option("Profile", state.profile ?: "None, tap to choose", state.profile != state.activeProfile || state.profile == null, false, it) { callbacks.onOpen(CalculatorEditor.PROFILE) } },
                            second = { Option("Notes", state.notes.ifEmpty { "None" }, state.notes.isNotEmpty(), false, it) { callbacks.onOpen(CalculatorEditor.NOTES) } }
                        )
                    }
                }
            }
            Foot(state, callbacks)
        }
    }
    EditorSheet(state, callbacks)
}

@Composable
private fun Bar(callbacks: CalculatorCallbacks) = Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, "Close") }
    Text("Calculator", style = figureStyle.copy(fontSize = largeText(22, 0.4f)), modifier = Modifier.weight(1f).padding(start = 4.dp))
    IconButton(callbacks.onSettings) { Icon(Icons.Filled.Settings, "Calculator settings", tint = MaterialTheme.colorScheme.onSurfaceVariant) }
}

@Composable
private fun CarbsEntry(state: CalculatorState, callbacks: CalculatorCallbacks) = Paper {
    val typing = state.typing
    Row(Modifier.padding(start = HomeGrid.tilePadding, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Carbs", style = nameStyle, modifier = Modifier.padding(end = 12.dp))
        NumberField(
            typing?.text ?: state.carbs.takeIf { it != 0 }?.toString(), "g", typing != null, typing?.error != null,
            onClick = { callbacks.onCarbs(state.carbs.toString()) }, modifier = Modifier.weight(1f)
        )
        AmountText(state.carbsPart, Amount.COUNTS, Modifier.padding(start = 12.dp))
        Spacer(Modifier.width(BoxColumn))
    }
    if (typing?.error != null) Text("${typing.error}. This is your limit in the settings.", style = labelStyle, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(start = 12.dp, top = 4.dp, end = 12.dp))
    Spacer(Modifier.height(4.dp))
    Chips { for (grams in state.addButtons) Chip("${if (grams < 0) "−${-grams}" else "+$grams"} g") { callbacks.onAddCarbs(grams) } }
    Pair(
        first = {
            Option("When to eat", timeWords(state.carbTime) + if (state.reminder) " · reminder" else "", state.carbTime != 0, state.editor == CalculatorEditor.CARB_TIME, it) { callbacks.onOpen(CalculatorEditor.CARB_TIME) }
            if (isBigText && state.editor == CalculatorEditor.CARB_TIME) TimeEditor(state, callbacks)
        },
        second = {
            Option("Meal type", state.meal.words + (state.laterCarbs?.let { later -> ", ${later.grams} g later" } ?: ""), state.meal != CarbsType.BREAD, state.editor == CalculatorEditor.MEAL, it) { callbacks.onOpen(CalculatorEditor.MEAL) }
        }
    )
    when (state.editor) {
        CalculatorEditor.CARB_TIME -> if (!isBigText) TimeEditor(state, callbacks)
        CalculatorEditor.MEAL      -> MealEditor(state, callbacks)
        else                       -> Unit
    }
}

@Composable
private fun Lines(state: CalculatorState, callbacks: CalculatorCallbacks) = Paper {
    GlucoseLine(state, callbacks)
    SwitchLine(state, callbacks, CalculatorSwitch.TEMPORARY_TARGET, state.targetWords())
    val sensor = state.glucose as? CalculatorGlucose.Sensor
    SwitchLine(state, callbacks, CalculatorSwitch.TREND, if (sensor?.trend == null) "Unknown" else "${sensor.trend.words}, ${sensor.change} in 5 min")
    SwitchLine(state, callbacks, CalculatorSwitch.CARBS_ON_BOARD, state.carbsOnBoard?.let { "${plain(it)} g still being digested" } ?: "Unknown")
    SwitchLine(state, callbacks, CalculatorSwitch.INSULIN_ON_BOARD, state.insulinOnBoard?.let { "${units(it)} still working" } ?: "Unknown")
}

@Composable
private fun ByHand(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val open = state.editor == CalculatorEditor.PERCENTAGE
    Line({ callbacks.onOpen(CalculatorEditor.PERCENTAGE) }, { if (state.percentage != 100) AmountText(state.percentageUnits, Amount.COUNTS) }) {
        Name("Percentage", opens = true, open = open)
        if (state.percentage == 100) Detail("100 % of food and glucose") else Detail("${state.percentage} % of ${units(state.subtotal)}", strong = true)
    }
    if (open) PercentageEditor(state, callbacks)
    Line({ callbacks.onOpen(CalculatorEditor.CORRECTION) }, { if (state.correction != 0.0) AmountText(state.correction, Amount.COUNTS) }) {
        Name("Correction", opens = true)
        if (state.correction == 0.0) Detail("None · add or take off by hand") else Detail("Suggested dose ${units(state.suggested)}", strong = true)
    }
}

@Composable
private fun SwitchLine(state: CalculatorState, callbacks: CalculatorCallbacks, which: CalculatorSwitch, detail: String) {
    val switch = state.switch(which)
    val known = switch.position !is SwitchPosition.Unavailable
    val none = (switch.position as? SwitchPosition.Unavailable)?.reason == SwitchReason.NO_TEMPORARY_TARGET
    Line(
        onClick = { callbacks.onSwitch(which, !switch.isOn) },
        enabled = known,
        amount = { if (!none) AmountText(switch.units, if (switch.isOn) Amount.COUNTS else Amount.OFF) },
        box = { if (!none) Tick(switch.isOn, known) { callbacks.onSwitch(which, it) } }
    ) {
        Name(which.label)
        Detail(if (switch.position == SwitchPosition.Off) "Not counted · $detail" else detail)
    }
}

@Composable
private fun GlucoseLine(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val switch = state.switch(CalculatorSwitch.GLUCOSE)
    val glucose = state.glucose
    val old = glucose is CalculatorGlucose.Sensor && glucose.old
    Line(
        onClick = { callbacks.onOpen(CalculatorEditor.GLUCOSE) },
        amount = { AmountText(state.glucoseUnits, if (switch.isOn) Amount.COUNTS else Amount.OFF) },
        box = { Tick(switch.isOn, old || switch.position !is SwitchPosition.Unavailable) { callbacks.onSwitch(CalculatorSwitch.GLUCOSE, it) } }
    ) {
        Name(if (old) "Glucose · too old" else "Glucose", opens = true)
        GlucoseWords(state)
    }
}

@Composable
private fun GlucoseWords(state: CalculatorState) {
    val quiet = MaterialTheme.colorScheme.onSurfaceVariant
    val unit = stringResource(state.unit.label)
    when (val glucose = state.glucose) {
        CalculatorGlucose.None      -> Detail("-- · tap to type a value")
        is CalculatorGlucose.Typed  -> Text(reading(glucose.value, glucose.range, " $unit · typed by you"), style = labelStyle, color = quiet)
        is CalculatorGlucose.Sensor -> if (!glucose.old) Text(reading(glucose.value, glucose.range, " $unit · ${glucose.ageMinutes} min ago"), style = labelStyle, color = quiet)
        else FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            Text(buildAnnotatedString {
                withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, fontWeight = FontWeight.Medium, color = homeColors.old, fontSize = nameStyle.fontSize)) { append(glucose.value) }
                append(" $unit")
            }, style = labelStyle, color = quiet)
            Age(glucose.ageMinutes)
        }
    }
}

@Composable
private fun Age(minutes: Int) = Surface(
    shape = CircleShape,
    color = MaterialTheme.colorScheme.inverseSurface,
    contentColor = MaterialTheme.colorScheme.inverseOnSurface
) {
    Row(Modifier.padding(start = 6.dp, end = 10.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp * HomeGrid.iconScale))
        Text("$minutes min ago", style = labelStyle.copy(fontWeight = FontWeight.Medium))
    }
}

@Composable
private fun reading(value: String, range: GlucoseRange, rest: String, large: Boolean = true) = buildAnnotatedString {
    val color = when (range) {
        GlucoseRange.LOW      -> homeColors.low
        GlucoseRange.HIGH     -> homeColors.high
        GlucoseRange.IN_RANGE -> MaterialTheme.colorScheme.onSurface
    }
    withStyle(SpanStyle(color = color, fontWeight = FontWeight.Medium, fontSize = if (large) nameStyle.fontSize else TextUnit.Unspecified)) { append(value) }
    append(rest)
    val word = when (range) {
        GlucoseRange.LOW      -> "▼ Low"
        GlucoseRange.HIGH     -> "▲ High"
        GlucoseRange.IN_RANGE -> null
    }
    if (word != null) {
        append(" · ")
        withStyle(SpanStyle(color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium)) { append(word) }
    }
}

/** What the lines are while the keyboard takes their room: to read, not to tap. What counts for nothing as usual is left out. */
@Composable
private fun Strip(state: CalculatorState, callbacks: CalculatorCallbacks) = Paper {
    @Composable
    fun Printed(name: AnnotatedString, value: Double?, amount: Amount = Amount.COUNTS) = Row(Modifier.fillMaxWidth().padding(start = HomeGrid.tilePadding, end = BoxColumn, top = 4.dp, bottom = 4.dp)) {
        Text(name, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
        AmountText(value, amount, style = labelStyle)
    }
    Spacer(Modifier.height(7.dp))
    val unit = stringResource(state.unit.label)
    val field = state.typing?.field
    if (field != TypedField.CARBS) Printed(AnnotatedString("Carbs  ${state.carbs} g"), state.carbsPart)
    for (which in listOf(CalculatorSwitch.GLUCOSE, CalculatorSwitch.TEMPORARY_TARGET, CalculatorSwitch.TREND, CalculatorSwitch.CARBS_ON_BOARD, CalculatorSwitch.INSULIN_ON_BOARD)) {
        val switch = state.switch(which)
        if ((switch.position as? SwitchPosition.Unavailable)?.reason == SwitchReason.NO_TEMPORARY_TARGET) continue
        val off = if (switch.position == SwitchPosition.Off) ", not counted" else ""
        Printed(buildAnnotatedString {
            append(which.label)
            if (which == CalculatorSwitch.GLUCOSE) {
                append("  ")
                when (val glucose = state.glucose) {
                    is CalculatorGlucose.Sensor -> if (glucose.old) {
                        withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(glucose.value) }
                        append(" $unit · ${glucose.ageMinutes} min ago, too old")
                    } else append(reading(glucose.value, glucose.range, " $unit", large = false))
                    is CalculatorGlucose.Typed  -> append(reading(glucose.value, glucose.range, " $unit", large = false))
                    CalculatorGlucose.None      -> append("--")
                }
            }
            append(off)
        }, if (which == CalculatorSwitch.GLUCOSE) state.glucoseUnits else switch.units, if (switch.isOn) Amount.COUNTS else Amount.OFF)
    }
    if (state.percentage != 100) Printed(AnnotatedString("Percentage  ${state.percentage} %"), state.percentageUnits)
    if (state.correction != 0.0 && field != TypedField.CORRECTION) Printed(AnnotatedString("Correction"), state.correction)
    // Tapped, it takes the keyboard away.
    Surface(onClick = { callbacks.onOpen(null) }, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.primary, modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 48.dp).padding(horizontal = HomeGrid.tilePadding), verticalAlignment = Alignment.CenterVertically) { Name("All options", opens = true, style = labelStyle.copy(fontWeight = FontWeight.Medium)) }
    }
}

@Composable
private fun Foot(state: CalculatorState, callbacks: CalculatorCallbacks) = Column(
    Modifier.fillMaxWidth().padding(start = HomeGrid.margin, end = HomeGrid.margin, top = 8.dp, bottom = 8.dp),
    verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)
) {
    if (state.limitedBy is DoseLimit.MaxBolus) Notice(Icons.Outlined.WarningAmber, "Cut from ${units(state.total)} to your limit, ${plain(state.limitedBy.units)} U", null)
    if (state.missingCarbs != null) Notice(Icons.Outlined.WarningAmber, "${state.missingCarbs} g carbs ${if (state.carbs > 0) "still " else ""}missing", "To balance the insulin on board")
    if (state.noResult == null && state.switch(CalculatorSwitch.GLUCOSE).position is SwitchPosition.Unavailable) Notice(Icons.Outlined.Info, "Glucose is not counted", if (state.glucose is CalculatorGlucose.Sensor) "Too old. Tap Glucose to type a new value" else "Tap Glucose to type a value")
    if (state.recordOnly != null) Notice(Icons.Outlined.WarningAmber, "Recorded only, not delivered", state.recordOnly.text, inverse = true)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        DoseButton(state, callbacks, Modifier.weight(1f))
        if (state.dose != null) Surface(onClick = { callbacks.onOpen(CalculatorEditor.DOSE) }, shape = MaterialTheme.shapes.large, color = Color.Transparent, contentColor = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.width(80.dp)) {
            Column(Modifier.heightIn(min = 64.dp), Arrangement.Center, Alignment.CenterHorizontally) {
                Icon(Icons.Filled.Edit, null, Modifier.size(24.dp))
                Text("Set dose", style = MaterialTheme.typography.labelMedium.copy(fontSize = largeText(12, 0.15f)), maxLines = 1)
            }
        }
    }
}

@Composable
private fun Notice(icon: ImageVector, title: String, detail: String?, inverse: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Surface(
        shape = MaterialTheme.shapes.large,
        color = if (inverse) scheme.inverseSurface else scheme.surfaceContainer,
        contentColor = if (inverse) scheme.inverseOnSurface else scheme.onSurface,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Icon(icon, null, Modifier.size(24.dp), tint = if (inverse || icon == Icons.Outlined.Info) androidx.compose.material3.LocalContentColor.current else homeColors.warning)
            Column {
                Text(title, style = labelStyle.copy(fontWeight = FontWeight.Medium))
                if (detail != null) Text(detail, style = labelStyle)
            }
        }
    }
}

@Composable
private fun DoseButton(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val dose = state.dose
    val carbs = state.carbsWords()
    val waits = state.automaticBolus != null && dose != null && dose > 0
    val (title, detail) = when {
        dose == null       -> "No dose" to state.noResult?.text
        waits              -> "Wait to give ${units(dose)}" to "An automatic bolus is running"
        state.preparing    -> "Preparing ${units(dose)}" to carbs
        dose > 0           -> (if (state.recordOnly != null) "Record ${units(dose)}" else "Give ${units(dose)}") to (carbs?.let { "and record $it" })
        carbs != null      -> "Record $carbs" to "No insulin"
        else               -> "No insulin needed" to null
    }
    val busy = state.preparing || waits
    val on = state.canGive
    Surface(
        onClick = callbacks.onDose,
        enabled = on,
        shape = MaterialTheme.shapes.large,
        color = if (on || state.preparing) scheme.primary else scheme.surfaceContainerHighest,
        contentColor = if (on || state.preparing) scheme.onPrimary else scheme.onSurfaceVariant,
        modifier = modifier
    ) {
        Row(Modifier.heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 6.dp), Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
            if (busy) CircularProgressIndicator(progress = { 0.7f }, color = androidx.compose.material3.LocalContentColor.current, trackColor = Color.Transparent, strokeWidth = 3.dp, modifier = Modifier.size(24.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = largeText(if (on || busy) 24 else 20, 0.4f), fontWeight = FontWeight.Medium, fontFeatureSettings = "tnum"), textAlign = TextAlign.Center)
                if (detail != null) Text(detail, style = labelStyle.copy(fontSize = largeText(14, 0.5f)), textAlign = TextAlign.Center)
            }
        }
    }
}
