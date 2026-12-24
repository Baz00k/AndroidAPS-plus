package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.SheetGap
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.Trend
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.fitting
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.smaller
import kotlin.math.roundToInt

/** [onOpenPlaced] is told how many pixels are above the open line. */
@Composable
internal fun SummaryLines(state: CalculatorState, callbacks: CalculatorCallbacks, onOpenPlaced: (Int) -> Unit) {
    val open = when (state.editor) {
        CalculatorEditor.CARB_TIME, CalculatorEditor.MEAL                               -> 0
        CalculatorEditor.GLUCOSE                                                        -> 1
        CalculatorEditor.CORRECTION                                                     -> 2
        CalculatorEditor.PERCENTAGE, CalculatorEditor.PROFILE, CalculatorEditor.NOTES -> 3
        null                                                                            -> -1
    }
    fun placed(line: Int) = if (line == open) Modifier.onPlaced { onOpenPlaced(it.positionInParent().y.roundToInt()) } else Modifier
    fun tap(line: Int, editor: CalculatorEditor) = { callbacks.onOpen(if (line == open) null else editor) }
    Column(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large), verticalArrangement = Arrangement.spacedBy(SheetGap)) {
        MealLine(state, callbacks, open == 0, placed(0), tap(0, CalculatorEditor.CARB_TIME))
        CountsLine(state, callbacks, open == 1, placed(1), tap(1, CalculatorEditor.GLUCOSE))
        CorrectionLine(state, callbacks, open == 2, placed(2), tap(2, CalculatorEditor.CORRECTION))
        RestLine(state, callbacks, open == 3, placed(3), tap(3, CalculatorEditor.PERCENTAGE))
    }
}

/** What it is, in words, what it gives to the dose or takes from it, and [details] under both. */
@Composable
private fun Line(
    title: @Composable () -> Unit, part: String, details: List<AnnotatedString>, open: Boolean, modifier: Modifier, onClick: () -> Unit, content: @Composable () -> Unit
) {
    val scheme = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), RoundedCornerShape(4.dp), scheme.surfaceContainer, scheme.onSurface) {
        Column {
            Column(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(start = HomeGrid.tilePadding, end = 8.dp, top = 8.dp, bottom = 8.dp)) {
                Row {
                    Box(Modifier.weight(1f)) { title() }
                    Text(part, style = nameStyle, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp, end = 4.dp))
                    Icon(if (open) Icons.Filled.KeyboardArrowUp else Icons.Filled.KeyboardArrowDown, null, Modifier.size(20.dp * HomeGrid.iconScale), tint = scheme.onSurfaceVariant)
                }
                for (detail in details) Detail(detail)
            }
            if (open) Column(Modifier.padding(start = HomeGrid.tilePadding, end = HomeGrid.tilePadding, top = 4.dp, bottom = 12.dp), Arrangement.spacedBy(8.dp)) { content() }
        }
    }
}

/** A little smaller before it takes another line, but never at big text. */
@Composable
private fun Detail(text: AnnotatedString) = BoxWithConstraints {
    val strong = labelStyle.copy(fontWeight = FontWeight.Medium)
    val usual = labelStyle
    val share = if (isBigText) 1f else fitting(listOf(1f, 0.96f, 0.92f), maxWidth, otherwise = 1f) { listOf(text.text to (if (text.spanStyles.isEmpty()) usual else strong).smaller(it)) }
    Text(text, style = labelStyle.smaller(share), color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun Title(text: String) = Text(text, style = nameStyle)

// ---- meal

@Composable
private fun MealLine(state: CalculatorState, callbacks: CalculatorCallbacks, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val dateUtil = LocalDateUtil.current
    val at = dateUtil.timeString(state.now + state.carbTime * 60_000L)
    val time = when {
        state.carbTime > 0 -> "Meal in ${state.carbTime} min, at $at"
        state.carbTime < 0 -> "Meal ${-state.carbTime} min ago, at $at"
        else               -> "Meal now"
    }
    val meal = "Like ${state.meal.word.lowercase()}, " + mealText(state)
    val details = listOfNotNull(if (state.carbTime > 0) (if (state.reminder) strong("Reminder on") else plain("No reminder")) else null, if (state.meal == CarbsType.BREAD) plain(meal) else strong(meal))
    Line({ Title(time) }, if (state.carbs == 0) "" else signedUnits(state.carbsPart), listOf(join(details)), open, modifier, onClick) {
        Stepper(if (state.carbTime == 0) "Now" else signedMinutes(state.carbTime), "5 min") { callbacks.onCarbTime(state.carbTime + it * 5) }
        Choice(listOf(-15, 0, 10, 20, 30), state.carbTime, { if (it == 0) "Now" else if (it < 0) "−${-it} min" else "$it min" }, callbacks.onCarbTime)
        SwitchLine("Remind me to eat", if (state.carbTime > 0) "At $at" else "For a meal later than now", null, state.reminder, state.carbTime > 0, callbacks.onReminder)
        Choice(CarbsType.entries, state.meal, { it.word }, callbacks.onMeal)
        Text(
            when (state.meal) {
                CarbsType.BREAD -> "Bread: all carbs work at once."
                CarbsType.CAKE  -> "Cake: a small part of the carbs works later, over 2 h."
                CarbsType.PIZZA -> "Pizza and other fatty food: a part of the carbs works later, over 3 h."
            }, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

private fun mealText(state: CalculatorState) = state.laterCarbs?.let { "${state.carbsNow} g now and ${it.grams} g later" } ?: if (state.meal == CarbsType.BREAD) "all carbs at once" else "a part later"

private val CarbsType.word get() = when (this) {
    CarbsType.BREAD -> "Bread"
    CarbsType.CAKE  -> "Cake"
    CarbsType.PIZZA -> "Pizza"
}

// ---- what counts

@Composable
private fun CountsLine(state: CalculatorState, callbacks: CalculatorCallbacks, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val glucose = state.glucose
    val unit = stringResource(state.unit.label)
    val target = (if (state.target.source is TargetSource.Temporary) "Temporary target " else "Target ") + (state.target.value ?: "--")
    val targetText = if (state.target.source is TargetSource.Temporary) strong(target) else plain(target)
    val trend = if (state.switch(CalculatorSwitch.TREND).position == SwitchPosition.Off) null else plain("Trend\u00a0" + ((glucose as? CalculatorGlucose.Sensor)?.trend?.let(::word) ?: "--"))
    val first = when (glucose) {
        CalculatorGlucose.None      -> listOf(strong("No reading, not counted"), targetText)
        is CalculatorGlucose.Typed  -> listOf(strong("Typed by you"), targetText)
        is CalculatorGlucose.Sensor -> listOfNotNull(if (glucose.old) strong("Not counted") else null, trend, if (glucose.old) null else plain("${glucose.ageMinutes} min ago"), targetText)
    }
    val board = listOf(CalculatorSwitch.INSULIN_ON_BOARD, CalculatorSwitch.CARBS_ON_BOARD).filter { state.switch(it).position != SwitchPosition.Off }.map { plain("${it.label} ${signedUnits(state.switch(it).units)}".unbroken) }
    val off = CalculatorSwitch.entries.filter { state.switch(it).position == SwitchPosition.Off }
    val details = listOfNotNull(join(first), if (board.isEmpty() || open) null else join(board), if (off.isEmpty()) null else strong("Switched off: " + off.joinToString(", ") { it.label.lowercase() }))
    Line({ GlucoseTitle(glucose, unit) }, signedUnits(counted(state)), if (isBigText && state.typing?.field == TypedField.GLUCOSE) emptyList() else details, open, modifier, onClick) {
        val typing = state.typing?.takeIf { it.field == TypedField.GLUCOSE }
        val typed = typing?.text ?: (glucose as? CalculatorGlucose.Typed)?.value
        FieldLine(if (typed != null) "Typed glucose" else if (isBigText) "Type it" else "Type glucose instead", typed ?: "--", unit, typing != null) { }
        Column { for (which in CalculatorSwitch.entries) {
            val its = state.switch(which)
            val position = its.position
            val old = position == SwitchPosition.Unavailable(SwitchReason.OLD_GLUCOSE)
            val about = when (which) {
                CalculatorSwitch.TREND            -> (glucose as? CalculatorGlucose.Sensor)?.change?.let { "$it in 5 min" }
                CalculatorSwitch.CARBS_ON_BOARD   -> state.carbsOnBoard?.let { "${it.roundToInt()} g" }
                CalculatorSwitch.TEMPORARY_TARGET -> state.target.value
                CalculatorSwitch.INSULIN_ON_BOARD -> units(state.insulinOnBoard)
                CalculatorSwitch.GLUCOSE          -> when (glucose) {
                    CalculatorGlucose.None      -> null
                    is CalculatorGlucose.Typed  -> "${glucose.value} $unit, typed"
                    is CalculatorGlucose.Sensor -> "${glucose.value} $unit"
                }
            }
            val text = when (position) {
                SwitchPosition.On             -> about
                SwitchPosition.Off            -> "$about, would be ${signedUnits(its.units)}"
                is SwitchPosition.Unavailable -> when (position.reason) {
                    SwitchReason.OLD_GLUCOSE                                          -> "${(glucose as? CalculatorGlucose.Sensor)?.ageMinutes} min old. Switch on to use it anyway"
                    SwitchReason.TREND_UNKNOWN, SwitchReason.CARBS_ON_BOARD_UNKNOWN -> "Unknown"
                    else                                                              -> position.reason.text
                }
            }
            val part = when (position) {
                SwitchPosition.On             -> signedUnits(its.units)
                SwitchPosition.Off            -> "Off"
                is SwitchPosition.Unavailable -> if (which == CalculatorSwitch.TEMPORARY_TARGET) "" else "--"
            }
            SwitchLine(which.label, text, part, its.isOn, position !is SwitchPosition.Unavailable || old) { callbacks.onSwitch(which, it) }
        } }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GlucoseTitle(glucose: CalculatorGlucose, unit: String) {
    val scheme = MaterialTheme.colorScheme
    val value = when (glucose) {
        CalculatorGlucose.None      -> null
        is CalculatorGlucose.Typed  -> glucose.value
        is CalculatorGlucose.Sensor -> glucose.value
    }
    val old = (glucose as? CalculatorGlucose.Sensor)?.takeIf { it.old }
    val range = when (glucose) {
        CalculatorGlucose.None      -> null
        is CalculatorGlucose.Typed  -> glucose.range
        is CalculatorGlucose.Sensor -> glucose.range.takeIf { !glucose.old }
    }
    val (color, word) = when (range) {
        GlucoseRange.LOW  -> homeColors.low to "▼ Low"
        GlucoseRange.HIGH -> homeColors.high to "▲ High"
        else              -> scheme.onSurface to null
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
        Text(buildAnnotatedString {
            append("Glucose ")
            withStyle(if (old != null) SpanStyle(homeColors.old, textDecoration = TextDecoration.LineThrough) else SpanStyle(color, fontWeight = if (word == null) null else FontWeight.Medium)) { append(value ?: "--") }
            append("\u00a0" + unit.replace("/", "/\u2060"))
        }, style = nameStyle)
        if (word != null) Text(word, style = nameStyle.copy(fontWeight = FontWeight.Medium), color = color)
        if (old != null) Surface(shape = CircleShape, color = scheme.inverseSurface, contentColor = scheme.inverseOnSurface) {
            Row(Modifier.padding(start = 4.dp, end = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
                Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp * HomeGrid.iconScale))
                Text("${old.ageMinutes} min ago", style = labelStyle.copy(fontWeight = FontWeight.Medium))
            }
        }
    }
}

private fun word(trend: Trend) = trend.name.lowercase().replace('_', ' ')

/** Everything but the entered carbs, the percentage and the correction. The units of a temporary target are inside those of glucose. */
private fun counted(state: CalculatorState): Double? {
    if (state.noResult == NoResult.NO_PROFILE) return null
    return CalculatorSwitch.entries.filter { it != CalculatorSwitch.TEMPORARY_TARGET && state.switch(it).isOn }.sumOf { state.switch(it).units ?: 0.0 }
}

// ---- correction

/** The dose without the change by hand. */
internal fun suggested(state: CalculatorState): Double? = state.sum?.let { ((it - state.correction) / state.pumpStep).roundToInt() * state.pumpStep }?.coerceIn(0.0, state.maxBolus)

@Composable
private fun CorrectionLine(state: CalculatorState, callbacks: CalculatorCallbacks, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val changed = state.correction != 0.0
    val detail = if (changed && !open) strong("Suggested ${units(suggested(state))}, changed by you") else plain("Change the dose by hand")
    Line({ Title("Correction") }, if (changed) signedUnits(state.correction) else "None", if (open && isBigText) emptyList() else listOf(detail), open, modifier, onClick) {
        val typing = state.typing
        val correction = typing?.text?.takeIf { typing.field == TypedField.CORRECTION }?.replace('-', '−') ?: signedUnits(state.correction).removeSuffix(" U")
        val dose = typing?.text?.takeIf { typing.field == TypedField.DOSE } ?: units(state.dose).removeSuffix(" U")
        val typingCorrection = typing?.field == TypedField.CORRECTION
        val typingDose = typing?.field == TypedField.DOSE
        if (isBigText) {
            // The one being typed in comes first, because the keyboard leaves room for little more.
            if (typingDose) FieldLine("Your dose", dose, "U", true) { }
            FieldLine("Correction", correction, "U", typingCorrection) { }
            if (!typingDose) FieldLine("Your dose", dose, "U", false) { }
            Text("Suggested ${units(suggested(state))}", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                Text("Suggested", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(units(suggested(state)), style = figureStyle)
            }
            Field("Correction", correction, "U", typingCorrection, Modifier.weight(1f)) { }
            Field("Your dose", dose, "U", typingDose, Modifier.weight(1f)) { }
        }
        for (row in listOf("−1", "−0.5", "−0.1", "+0.1", "+0.5", "+1").chunked(if (isBigText) 3 else 6)) Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (step in row) SoftButton("$step U", Modifier.weight(1f)) { }
        }
    }
}

// ---- percentage, profile, notes

@Composable
private fun RestLine(state: CalculatorState, callbacks: CalculatorCallbacks, open: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val usual = state.percentage == 100
    val part = if (usual || state.subtotal == null) "" else signedUnits(state.afterPercentage!! - state.subtotal)
    val profile = state.profile?.let { "Profile $it" } ?: "No active profile"
    val details = join(listOf(if (state.profile == state.activeProfile) plain(profile) else strong(profile), if (state.notes.isEmpty()) plain("No notes") else strong(state.notes)))
    Line({ Title("Percentage ${state.percentage} %") }, part, listOf(details), open, modifier, onClick) {
        Stepper("${state.percentage} %", "5 %") { callbacks.onPercentage(state.percentage + it * 5) }
        Choice(listOf(50, 80, 100, 120, 150), state.percentage, { "$it %" }, callbacks.onPercentage)
        Text("Of glucose, trend and carbs. Insulin on board and the correction stay whole.", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Box {
            FieldLine("Profile", state.profile ?: "--", "", false, menu = true) { callbacks.onOpen(CalculatorEditor.PROFILE) }
            DropdownMenu(state.editor == CalculatorEditor.PROFILE, { callbacks.onOpen(CalculatorEditor.PERCENTAGE) }, containerColor = MaterialTheme.colorScheme.surfaceContainerHighest) {
                for (name in state.profiles) DropdownMenuItem(
                    { Column { Text(name, style = nameStyle); if (name == state.activeProfile) Text("Active", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
                    { callbacks.onProfile(name) }, trailingIcon = { if (name == state.profile) Icon(Icons.Filled.Check, "Chosen") }
                )
            }
        }
        Text("1 U covers ${state.ic ?: "--"} g or lowers glucose by ${state.isf ?: "--"} ${stringResource(state.unit.label)}", style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FieldLine("Notes", state.notes.ifEmpty { "None" }, "", false) { callbacks.onOpen(CalculatorEditor.NOTES) }
    }
}

// ---- parts

@Composable
private fun Field(name: String, value: String, unit: String, typing: Boolean, modifier: Modifier, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.clip(shape).background(scheme.surfaceBright).border(if (typing) 2.dp else 1.dp, if (typing) scheme.primary else scheme.outline, shape).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(name, style = labelStyle, color = scheme.onSurfaceVariant)
            Row {
                Text(value, style = figureStyle, modifier = Modifier.alignByBaseline())
                if (typing) Caret(figureStyle, scheme.primary, Modifier.align(Alignment.CenterVertically))
                if (unit.isNotEmpty()) Text(unit, style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp).alignByBaseline())
            }
        }
    }
}

/** The same in one line. */
@Composable
private fun FieldLine(name: String, value: String, unit: String, typing: Boolean, menu: Boolean = false, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(12.dp)
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape).background(scheme.surfaceBright).border(if (typing) 2.dp else 1.dp, if (typing) scheme.primary else scheme.outline, shape).clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(name, style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.padding(end = 12.dp))
        Text(value, style = nameStyle, textAlign = TextAlign.End, modifier = Modifier.weight(1f))
        if (typing) Caret(figureStyle, scheme.primary)
        if (unit.isNotEmpty()) Text(unit, maxLines = 1, softWrap = false, style = labelStyle, color = scheme.onSurfaceVariant, modifier = Modifier.padding(start = 4.dp))
        if (menu) Icon(Icons.Filled.ArrowDropDown, null, tint = scheme.onSurfaceVariant)
    }
}

@Composable
private fun SwitchLine(name: String, about: String?, part: String?, on: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) = Row(
    Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically
) {
    val scheme = MaterialTheme.colorScheme
    Column(Modifier.weight(1f)) {
        Text(name, style = nameStyle)
        if (about != null) Text(about, style = labelStyle, color = scheme.onSurfaceVariant)
    }
    if (part != null) Text(part, style = nameStyle, maxLines = 1, softWrap = false, modifier = Modifier.padding(horizontal = 12.dp))
    Switch(on, onChange, enabled = enabled, thumbContent = if (on) ({ Icon(Icons.Filled.Check, null, Modifier.size(16.dp)) }) else null)
}

@Composable
private fun Stepper(value: String, step: String, onStep: (Int) -> Unit) = Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
    SoftButton("− $step", Modifier.width(if (isBigText) 112.dp else 80.dp)) { onStep(-1) }
    Text(value.unbroken, style = if (isBigText) nameStyle else figureStyle, textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
    SoftButton("+ $step", Modifier.width(if (isBigText) 112.dp else 80.dp)) { onStep(1) }
}

/** Material's connected buttons, of which this version of the library has none. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> Choice(all: List<T>, chosen: T, name: (T) -> String, onChoose: (T) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FlowRow(Modifier.fillMaxWidth(), Arrangement.spacedBy(2.dp), maxItemsInEachRow = if (isBigText) 2 else all.size) {
        all.forEachIndexed { index, item ->
            val on = item == chosen
            val shape = if (on) CircleShape else RoundedCornerShape(
                topStart = if (index == 0) 20.dp else 8.dp, bottomStart = if (index == 0) 20.dp else 8.dp, topEnd = if (index == all.lastIndex) 20.dp else 8.dp, bottomEnd = if (index == all.lastIndex) 20.dp else 8.dp
            )
            Box(Modifier.weight(1f).clickable { onChoose(item) }.heightIn(min = 48.dp).padding(vertical = 4.dp).background(if (on) scheme.secondary else scheme.surfaceBright, shape).heightIn(min = 40.dp), contentAlignment = Alignment.Center) {
                Text(name(item), style = labelStyle.copy(fontWeight = FontWeight.Medium), color = if (on) scheme.onSecondary else scheme.onSurface, textAlign = TextAlign.Center, maxLines = 1)
            }
        }
    }
}

private val String.unbroken get() = replace(' ', '\u00a0')

private fun plain(text: String) = AnnotatedString(text)

/** For what is not as usual. */
@Composable
private fun strong(text: String) = AnnotatedString(text, SpanStyle(MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.Medium))

private fun join(parts: List<AnnotatedString>): AnnotatedString = buildAnnotatedString {
    parts.forEachIndexed { index, part -> if (index > 0) append("\u00a0· "); append(part) }
}
