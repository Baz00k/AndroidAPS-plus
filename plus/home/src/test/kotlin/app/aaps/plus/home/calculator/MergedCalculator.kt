package app.aaps.plus.home.calculator

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.BreakfastDining
import androidx.compose.material.icons.outlined.Cake
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.LocalPizza
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.FirstBaseline
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.core.ui.compose.bottomBarSafeArea
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.HomeIcons
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.largeText
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.steady
import kotlin.math.abs
import kotlin.math.roundToInt

/** Only for a pair of pictures: − and + stay, switched off, while there is no glucose to start from. */
internal val LocalStepsWithoutGlucose = staticCompositionLocalOf { false }

/** A short screen gives up space around the lines, so that glucose stays in sight above the keyboard. */
private val isShortScreen: Boolean @Composable get() = LocalConfiguration.current.screenHeightDp < 840

/** The calculator of round 3: capsules to enter, switches for what counts, four tiles for the options. */
@Composable
internal fun Merged(state: CalculatorState, callbacks: CalculatorCallbacks, receipt: Boolean = false) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column {
        Bar(callbacks)
        val scroll = rememberScrollState()
        val notice = notice(state)
        val tight = notice != null && state.typing != null
        val page = MaterialTheme.colorScheme.surface
        Column(
            Modifier.weight(1f).drawWithContent {
                drawContent()
                val fade = (if (tight) 12.dp else 28.dp).toPx()
                if (scroll.maxValue - scroll.value > 4.dp.toPx()) drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.5f to page, startY = size.height - fade, endY = size.height), Offset(0f, size.height - fade))
            }.verticalScroll(scroll).padding(horizontal = HomeGrid.margin),
            verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 8.dp else 16.dp)
        ) {
            Enter(state, callbacks)
            Counts(state, callbacks)
            Options(state, callbacks)
        }
        Column(Modifier.bottomBarSafeArea().padding(horizontal = HomeGrid.margin).padding(bottom = 8.dp)) {
            if (notice != null) Notice(notice, if (isShortScreen) 24.dp else if (tight) 28.dp else 36.dp)
            DoseButton(state, callbacks, Modifier.padding(top = if (notice == null) 8.dp else 0.dp))
        }
    }
    MergedEditor(state, callbacks)
    if (receipt) Receipt(state)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(callbacks: CalculatorCallbacks) = TopAppBar(
    title = { Text("Calculator", style = figureStyle.copy(fontSize = largeText(22, 0.5f)), maxLines = 1) },
    navigationIcon = { IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") } },
    actions = {
        IconButton({}) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = "Show the sum") }
        IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
    },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
)

private fun CalculatorState.typed(field: TypedField): String? = typing?.takeIf { it.field == field }?.text?.replace('-', '−')?.let { if (field == TypedField.CORRECTION && it.firstOrNull()?.isDigit() == true) "+$it" else it }

private fun CalculatorState.input(field: TypedField): Input = when {
    typing?.field != field  -> Input.RESTING
    typing.error != null    -> Input.WRONG
    else                    -> Input.TYPED
}

@Composable
private fun Enter(state: CalculatorState, callbacks: CalculatorCallbacks) = Card {
    val height = if (isShortScreen) 52.dp else 56.dp
    val carbs = state.input(TypedField.CARBS)
    EnterLine("Carbs", carbs, height, helps = {
        for (grams in state.addButtons) HelpButton(if (grams < 0) "−${-grams}" else "+$grams", Modifier.weight(1f), spoken = if (grams < 0) "Take off ${-grams} grams" else "Add $grams grams", enabled = if (grams < 0) state.carbs > 0 else state.carbs < state.maxCarbs) { callbacks.onAddCarbs(grams) }
    }) {
        Capsule(
            Value(state.typed(TypedField.CARBS) ?: "${state.carbs}", "g"), if (state.carbs == 0) Standing.USUAL else Standing.SET, "Carbs, ${state.carbs} grams", it, carbs, figureStyle,
            canLess = state.carbs > 0, canMore = state.carbs < state.maxCarbs
        )
    }
    CorrectionLine(state, callbacks, height)
    EatLine(state, callbacks, height)
}

/** While it is typed, the whole dose can be typed instead. What that differs from the suggested one is the correction. */
@Composable
private fun CorrectionLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val dose = state.input(TypedField.DOSE)
    val correction = state.input(TypedField.CORRECTION)
    if (dose != Input.RESTING) EnterLine("Total dose", dose, height, helps = {
        HelpButton(units(state.suggested), Modifier.weight(1f), Icons.AutoMirrored.Filled.Undo, "Back to the suggested ${units(state.suggested)}") { callbacks.onCorrection("0") }
    }) { Capsule(Value(state.typed(TypedField.DOSE).orEmpty(), "U"), Standing.SET, "Total dose", it, dose) }
    else EnterLine("Correction", correction, height, helps = if (correction == Input.RESTING) null else ({
        HelpButton("Total dose", Modifier.weight(1f)) {}
    })) {
        val none = state.correction == 0.0
        Capsule(
            Value(state.typed(TypedField.CORRECTION) ?: if (none) "0" else signedUnits(state.correction).removeSuffix(" U"), "U"), if (none) Standing.USUAL else Standing.CHANGED, "Correction, ${signedUnits(state.correction)}", it, correction,
            canLess = state.correction > -state.maxBolus, canMore = state.correction < state.maxBolus && correction != Input.WRONG, bare = true
        ) { callbacks.onOpen(CalculatorEditor.CORRECTION) }
    }
}

@Composable
private fun EatLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val time = state.carbTime
    val input = state.input(TypedField.CARB_TIME)
    EnterLine("Eat", input, height, mark = {
        if (time > 0) Bell(state.reminder, callbacks.onReminder)
    }, helps = if (input == Input.RESTING) null else ({
        for (minutes in listOf(0, 15, 20, 30)) HelpButton(if (minutes == 0) "Now" else "$minutes", Modifier.weight(1f), spoken = if (minutes == 0) "Now" else "In $minutes minutes") { callbacks.onCarbTime(minutes) }
    })) {
        val value = when {
            input != Input.RESTING -> Value(state.typed(TypedField.CARB_TIME).orEmpty(), "min", before = "in", words = true)
            time == 0              -> Value("Now")
            time > 0               -> Value("$time", "min", before = "in", words = true)
            else                   -> Value("${-time}", "min ago", words = true)
        }
        Capsule(value, if (time == 0) Standing.USUAL else Standing.CHANGED, "Eat, ${value.before} ${value.number} ${value.unit}", it, input, canLess = time > -60, canMore = time < 60, bare = true, onType = { callbacks.onOpen(CalculatorEditor.CARB_TIME) }) { step -> callbacks.onCarbTime(time + 5 * step) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bell(on: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconToggleButton(
        on, onChange,
        colors = IconButtonDefaults.iconToggleButtonColors(containerColor = scheme.surfaceBright, contentColor = quietInk, checkedContainerColor = scheme.primaryContainer, checkedContentColor = scheme.onPrimaryContainer)
    ) { Icon(if (on) Icons.Filled.Notifications else Icons.Outlined.NotificationsOff, contentDescription = "Remind me to eat") }
}

@Composable
private fun Counts(state: CalculatorState, callbacks: CalculatorCallbacks) = Card {
    val glucose = state.glucose
    val fresh = glucose is CalculatorGlucose.Sensor && !glucose.old
    if (fresh || glucose is CalculatorGlucose.Typed && state.sensorIsFresh) GlucoseInLine(state, callbacks) else GlucoseOpened(state, callbacks)
    CountLine("Trend", state, CalculatorSwitch.TREND, callbacks)
    // Without glucose there is nothing for a target to change.
    if (state.target.source is TargetSource.Temporary && state.switch(CalculatorSwitch.GLUCOSE).position !is SwitchPosition.Unavailable)
        CountLine("Target ${state.target.value}", state, CalculatorSwitch.TEMPORARY_TARGET, callbacks)
    CountLine("Carbs on board", state, CalculatorSwitch.CARBS_ON_BOARD, callbacks)
    CountLine("Insulin on board", state, CalculatorSwitch.INSULIN_ON_BOARD, callbacks)
}

/** The state does not keep the reading behind a typed value. Its trend is known only while there is one. */
private val CalculatorState.sensorIsFresh: Boolean get() = switch(CalculatorSwitch.TREND).position !is SwitchPosition.Unavailable

/** The units of a running target are inside those of glucose. The lines show each on its own, so that they add up and a switch changes only its line. */
internal fun CalculatorState.counted(which: CalculatorSwitch): SwitchState {
    val switch = switch(which)
    val target = switch(CalculatorSwitch.TEMPORARY_TARGET).takeIf { it.isOn }?.units ?: 0.0
    return if (which == CalculatorSwitch.GLUCOSE) switch.copy(units = switch.units?.minus(target)) else switch
}

/** A line that is off keeps its units, struck: they are what the dose lacks. */
@Composable
private fun CountUnits(switch: SwitchState) = Row {
    val value = Value(signedUnits(switch.units).removeSuffix(" U"), "U")
    when (val position = switch.position) {
        SwitchPosition.On             -> ValueText(value, Standing.READ)
        SwitchPosition.Off            -> ValueText(value, Standing.USUAL, number = homeColors.old, struck = true)
        is SwitchPosition.Unavailable -> if (position.reason != SwitchReason.OLD_GLUCOSE && position.reason != SwitchReason.NO_GLUCOSE) ValueText(Value("--"), Standing.USUAL)
    }
}

@Composable
private fun CountLine(name: String, state: CalculatorState, which: CalculatorSwitch, callbacks: CalculatorCallbacks) {
    val switch = state.switch(which)
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isBigText) Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(name, style = nameStyle)
            CountUnits(switch)
        } else {
            Text(name, style = nameStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            CountUnits(switch)
        }
        Box(Modifier.padding(start = 12.dp)) { SwitchOf(name, state, which, callbacks) }
    }
}

@Composable
private fun SwitchOf(name: String, state: CalculatorState, which: CalculatorSwitch, callbacks: CalculatorCallbacks) {
    val switch = state.switch(which)
    val reason = (switch.position as? SwitchPosition.Unavailable)?.reason
    CountSwitch(switch.isOn, reason == null, "$name, ${if (switch.isOn) signedUnits(state.counted(which).units) else reason?.text ?: "not counted"}") { callbacks.onSwitch(which, it) }
}

/** The value stands under the capsules. It gives way to long units, then drops its own unit, and with large text it has a line of its own. */
@Composable
private fun GlucoseInLine(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val big = isBigText
    Layout(content = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("Glucose", style = nameStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
            val age = (state.glucose as? CalculatorGlucose.Sensor)?.ageMinutes ?: 0
            if (age >= AGING_MINUTES) Text("$age min", style = labelStyle, color = quietInk, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp).alignByBaseline())
        }
        GlucoseField(state, callbacks)
        GlucoseField(state, callbacks, withUnit = false)
        CountUnits(state.counted(CalculatorSwitch.GLUCOSE))
        SwitchOf("Glucose", state, CalculatorSwitch.GLUCOSE, callbacks)
    }) { children, constraints ->
        val loose = Constraints(maxWidth = constraints.maxWidth)
        val (name, long, short, units, switch) = children.map { it.measure(loose) }
        val gap = 8.dp.roundToPx()
        val unitsStart = constraints.maxWidth - switch.width - 12.dp.roundToPx() - units.width
        val wanted = constraints.maxWidth - capsuleWidth(constraints.maxWidth.toDp()).roundToPx()
        val end = unitsStart - (if (units.width == 0) 0 else gap)
        val field = if (big || end - long.width >= name.width + gap) long else short
        val fieldStart = minOf(wanted, end - field.width)
        val own = big || fieldStart < name.width + gap
        val line = maxOf(52.dp.roundToPx(), name.height)
        val base = (line - name.height) / 2 + name[FirstBaseline]
        val height = if (own) line + maxOf(field.height, units.height) + 12.dp.roundToPx() else line
        layout(constraints.maxWidth, height) {
            name.placeRelative(0, base - name[FirstBaseline])
            switch.placeRelative(constraints.maxWidth - switch.width, (line - switch.height) / 2)
            if (own) {
                field.placeRelative(if (big) 0 else wanted, line)
                val y = if (big) line + field[FirstBaseline] - units.baseline() else base - units.baseline()
                units.placeRelative(if (big) field.width + 12.dp.roundToPx() else unitsStart, y)
            } else {
                field.placeRelative(fieldStart, base - field[FirstBaseline])
                units.placeRelative(unitsStart, base - units.baseline())
            }
        }
    }
}

private fun androidx.compose.ui.layout.Placeable.baseline(): Int = this[FirstBaseline].takeIf { it != androidx.compose.ui.layout.AlignmentLine.Unspecified } ?: 0

@Composable
private fun GlucoseField(state: CalculatorState, callbacks: CalculatorCallbacks, withUnit: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val (value, range, byHand) = when (val glucose = state.glucose) {
        is CalculatorGlucose.Sensor -> Triple(glucose.value, glucose.range, false)
        is CalculatorGlucose.Typed  -> Triple(glucose.value, glucose.range, true)
        CalculatorGlucose.None      -> Triple("", GlucoseRange.IN_RANGE, false)
    }
    val typed = state.typed(TypedField.GLUCOSE)
    val ink = range.color
    Row(
        Modifier.minimumInteractiveComponentSize().heightIn(min = 40.dp).background(if (byHand && typed == null) scheme.primaryContainer else scheme.surfaceBright, CircleShape)
            .then(if (typed == null) Modifier else Modifier.border(2.dp, scheme.primary, CircleShape))
            .clip(CircleShape).clickable(onClickLabel = "Type") { callbacks.onOpen(CalculatorEditor.GLUCOSE) }.padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        range.mark?.let { Icon(it, contentDescription = if (range == GlucoseRange.LOW) "Low" else "High", tint = ink ?: LocalContentColor.current, modifier = Modifier.padding(end = 4.dp).size(10.dp * HomeGrid.iconScale)) }
        Row { ValueText(Value(typed ?: value, if (withUnit) stringResource(state.unit.label) else ""), if (byHand) Standing.CHANGED else Standing.READ, number = ink, caret = typed != null) }
    }
}

private val GlucoseRange.color: Color?
    @Composable get() = when (this) {
        GlucoseRange.LOW      -> homeColors.low
        GlucoseRange.IN_RANGE -> null
        GlucoseRange.HIGH     -> homeColors.high
    }

private val GlucoseRange.mark: ImageVector?
    get() = when (this) {
        GlucoseRange.LOW      -> HomeIcons.TriangleDown
        GlucoseRange.IN_RANGE -> null
        GlucoseRange.HIGH     -> HomeIcons.TriangleUp
    }

/** Without a fresh reading the entry is open by itself, and stays so after a value was typed. */
@Composable
private fun GlucoseOpened(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val unit = stringResource(state.unit.label)
    val old = state.glucose as? CalculatorGlucose.Sensor
    val byHand = state.glucose as? CalculatorGlucose.Typed
    val switch = state.counted(CalculatorSwitch.GLUCOSE)
    val input = state.input(TypedField.GLUCOSE)
    val before: @Composable () -> Unit = {
        if (old != null) Row(verticalAlignment = Alignment.CenterVertically) {
            Text(old.value, style = nameStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.padding(end = 8.dp).semantics { contentDescription = "Old value ${old.value}" })
            Age("${old.ageMinutes} min ago")
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        if (isBigText) Column(Modifier.weight(1f).padding(bottom = 8.dp)) {
            Text("Glucose", style = nameStyle)
            before()
            CountUnits(switch)
        } else {
            Text("Glucose", style = nameStyle, modifier = Modifier.padding(end = 12.dp))
            Box(Modifier.weight(1f)) { before() }
            CountUnits(switch)
        }
        Box(Modifier.padding(start = 12.dp)) { SwitchOf("Glucose", state, CalculatorSwitch.GLUCOSE, callbacks) }
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
        val wide = if (isBigText) Modifier.fillMaxWidth() else Modifier.size(capsuleWidth(maxWidth), 48.dp)
        val value = state.typed(TypedField.GLUCOSE) ?: byHand?.value.orEmpty()
        val ask = value.isEmpty() && input == Input.RESTING
        val steps = value.isNotEmpty() || LocalStepsWithoutGlucose.current
        Box(Modifier.padding(bottom = 4.dp)) {
            Capsule(
                if (ask) Value("Enter $unit") else Value(value, unit), if (byHand != null) Standing.CHANGED else Standing.USUAL, if (ask) "Enter glucose, $unit" else "Glucose, $value $unit", wide, input,
                canLess = value.isNotEmpty(), canMore = value.isNotEmpty(), onType = { callbacks.onOpen(CalculatorEditor.GLUCOSE) }, onStep = if (steps) ({}) else null
            )
        }
    }
}

/** As beside an old glucose on home. */
@Composable
private fun Age(text: String) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 6.dp, end = 10.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp * HomeGrid.iconScale))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

internal val CarbsType.word: String
    get() = when (this) {
        CarbsType.BREAD -> "Bread"
        CarbsType.CAKE  -> "Cake"
        CarbsType.PIZZA -> "Pizza"
    }

internal val CarbsType.icon: ImageVector
    get() = when (this) {
        CarbsType.BREAD -> Icons.Outlined.BreakfastDining
        CarbsType.CAKE  -> Icons.Outlined.Cake
        CarbsType.PIZZA -> Icons.Outlined.LocalPizza
    }

@Composable
private fun Options(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val colors = homeColors
    val short = isShortScreen
    fun look(changed: Boolean) = if (changed) TileLook.CHANGED else TileLook.USUAL
    val tiles = listOf<@Composable (Modifier) -> Unit>(
        { OptionSquare(Icons.Outlined.Tune, "Dose ${state.percentage} %", look(state.percentage != state.usualPercentage), "Percentage, ${state.percentage} %", colors.act, colors.onAct, it) { callbacks.onOpen(CalculatorEditor.PERCENTAGE) } },
        { OptionSquare(state.meal.icon, state.meal.word, look(state.meal != CarbsType.BREAD), "Meal type, ${state.meal.word}", colors.act, colors.onAct, it) { callbacks.onOpen(CalculatorEditor.MEAL) } },
        {
            OptionSquare(Icons.Outlined.Person, state.profile ?: "No profile", if (state.profile == null) TileLook.URGENT else look(state.profile != state.activeProfile), "Profile, ${state.profile ?: "none active"}", colors.act, colors.onAct, it) {
                callbacks.onOpen(CalculatorEditor.PROFILE)
            }
        },
        { OptionSquare(Icons.Outlined.Edit, state.notes.ifEmpty { "Note" }, look(state.notes.isNotEmpty()), if (state.notes.isEmpty()) "Add a note" else "Note, ${state.notes}", colors.act, colors.onAct, it) { callbacks.onOpen(CalculatorEditor.NOTES) } }
    )
    Column(verticalArrangement = Arrangement.spacedBy(HomeGrid.gap)) {
        for (row in tiles.chunked(if (isBigText) 1 else 2)) Row(horizontalArrangement = Arrangement.spacedBy(HomeGrid.gap)) { for (tile in row) tile(Modifier.weight(1f).heightIn(min = if (short) 48.dp else 56.dp)) }
    }
}

private class NoticeText(val parts: List<String>, val warns: Boolean)

/** In the order of what is worst to miss, and at most two. While the total is typed, the button under it already says what is suggested. */
private fun notice(state: CalculatorState): NoticeText? {
    val insulin = state.switch(CalculatorSwitch.INSULIN_ON_BOARD)
    val warnings = listOfNotNull(
        "Not delivered".takeIf { state.recordOnly != null },
        "Automatic bolus running".takeIf { state.automaticBolus != null },
        "Insulin on board not counted".takeIf { insulin.position == SwitchPosition.Off },
        state.limitedBy?.let { "Cut from ${units(state.total)}" },
        state.missingCarbs?.let { if (state.carbs > 0) "$it g more carbs" else "$it g carbs needed" },
        state.recordOnly?.text
    )
    val facts = listOfNotNull(
        state.laterCarbs?.let { "${it.grams} g more in ${it.delayMinutes / 60} to ${it.delayMinutes / 60 + it.hours} h" },
        state.suggested?.takeIf { state.correction != 0.0 && state.typing?.field != TypedField.DOSE }?.let { "Suggested ${units(it)}" }
    )
    val parts = (warnings + facts).take(2).map { it.replace(' ', '\u00a0') }
    return if (parts.isEmpty()) null else NoticeText(parts, warnings.isNotEmpty())
}

/** One line in the free space above the button, so that nothing else moves. */
@Composable
private fun Notice(notice: NoticeText, height: Dp) = Row(
    Modifier.heightIn(min = height).padding(horizontal = HomeGrid.tilePadding), Arrangement.spacedBy(8.dp), Alignment.CenterVertically
) {
    if (notice.warns) Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp * HomeGrid.iconScale))
    Text(notice.parts.joinToString(if (isBigText) "\n" else " · "), modifier = Modifier.padding(vertical = 2.dp), style = if (notice.warns) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle, color = if (notice.warns) Color.Unspecified else quietInk)
}

@Composable
private fun DoseButton(state: CalculatorState, callbacks: CalculatorCallbacks, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val record = state.recordOnly != null
    val amounts = buildList {
        state.dose?.takeIf { it > 0 }?.let { add(units(it).removeSuffix(" U") to "U") }
        if (state.carbsNow > 0) add("${state.carbsNow}" to "g")
        if (isEmpty()) add("0" to "U")
    }
    val word = state.typing?.error ?: state.noResult?.let { if (it == NoResult.NO_PROFILE) "No profile" else "At most ${state.maxCarbs} g" }
    val enabled = (state.canGive || state.preparing) && word == null
    val doseStyle = MaterialTheme.typography.headlineSmall.steady.copy(fontWeight = FontWeight.Medium, fontSize = largeText(24, 0.3f))
    val unitStyle = nameStyle.copy(fontWeight = FontWeight.Medium, fontSize = largeText(16, 0.5f))
    Button(
        onClick = { if (!state.preparing) callbacks.onDose() },
        enabled = enabled,
        shape = MaterialTheme.shapes.large,
        border = if (record && enabled) BorderStroke(2.dp, scheme.outline) else null,
        colors = ButtonDefaults.buttonColors(
            containerColor = if (record) scheme.surface else scheme.primary, contentColor = if (record) scheme.onSurface else scheme.onPrimary,
            disabledContainerColor = scheme.surfaceContainerHighest, disabledContentColor = scheme.onSurfaceVariant
        ),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp)
    ) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            if (word != null) Text(word, style = unitStyle)
            else Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (record && isBigText) Text("Record only", style = unitStyle)
                Row {
                    if (record && !isBigText) Text("Record only", style = unitStyle, maxLines = 1, softWrap = false, modifier = Modifier.padding(end = 8.dp).alignByBaseline())
                    amounts.forEachIndexed { index, (number, unit) ->
                        if (index > 0) Text("·", style = doseStyle, modifier = Modifier.padding(horizontal = if (isBigText) 6.dp else 12.dp).alignByBaseline())
                        Text(number, style = doseStyle, maxLines = 1, softWrap = false, modifier = Modifier.alignByBaseline())
                        Text(" $unit", style = unitStyle, modifier = Modifier.alignByBaseline())
                    }
                }
            }
            if (state.preparing) CircularProgressIndicator({ 0.7f }, Modifier.align(Alignment.CenterEnd).padding(end = 8.dp).size(20.dp), color = LocalContentColor.current, strokeWidth = 2.dp, trackColor = Color.Transparent)
        }
    }
}

/** What it would be without a correction. Null while there is no result or the sum is below 0, when a correction does not simply add to it. */
internal val CalculatorState.suggested: Double?
    get() = sum?.let { it - correction }?.takeIf { it > 0 }?.let { minOf((it / pumpStep).roundToInt() * pumpStep, maxBolus) }

internal fun near(a: Double, b: Double): Boolean = abs(a - b) < 0.005

/** From this age on a reading that still counts says how old it is. */
private const val AGING_MINUTES = 5
