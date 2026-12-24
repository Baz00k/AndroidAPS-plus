package app.aaps.plus.home.calculator

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.core.ui.compose.bottomBarSafeArea
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.figureStyle
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.labelStyle
import app.aaps.plus.home.nameStyle
import app.aaps.plus.home.steady

/** Take D of the second round: three steppers, one switch per line, the options as chips. */
@Composable
internal fun Chips(state: CalculatorState, callbacks: CalculatorCallbacks) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
    Column {
        Bar(callbacks)
        Column(
            Modifier.weight(1f).fadingEnd(state.typing != null).verticalScroll(rememberScrollState()).padding(horizontal = HomeGrid.margin),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Enter(state, callbacks)
            Counts(state, callbacks)
            if (LocalTrial.current != "low") Options(state, callbacks)
        }
        if (LocalTrial.current == "low" && state.typing == null) Box(Modifier.padding(horizontal = HomeGrid.margin, vertical = 8.dp)) { Options(state, callbacks) }
        DoseButton(state, callbacks)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(callbacks: CalculatorCallbacks) = TopAppBar(
    title = { Text("Calculator", style = figureStyle) },
    navigationIcon = { IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") } },
    actions = {
        IconButton({}) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = "Sum") }
        IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
    },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
)

@Composable
private fun Enter(state: CalculatorState, callbacks: CalculatorCallbacks) = ChipsGroup {
    fun typed(field: TypedField) = state.typing?.takeIf { it.field == field }?.text?.replace("-", "−")
    GroupRow {
        Row {
            RowName("Carbs", Modifier.weight(1f).alignByBaseline())
            Stepper(Amount(typed(TypedField.CARBS) ?: "${state.carbs}", "g", usual = state.carbs == 0), "carbs", typed = typed(TypedField.CARBS) != null, style = strongStyle, canLess = state.carbs > 0, modifier = Modifier.alignByBaseline())
        }
    }
    Row(Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 12.dp), Arrangement.End) {
        Row(Modifier.width(StepperWidth), Arrangement.spacedBy(HomeGrid.gap)) {
            for (grams in state.addButtons) AddButton(grams, Modifier.weight(1f)) { callbacks.onAddCarbs(grams) }
        }
    }
    GroupRow {
        RowName("Correction", Modifier.weight(1f))
        val number = if (state.correction == 0.0) "0" else signedUnits(state.correction).removeSuffix(" U")
        Stepper(Amount(typed(TypedField.CORRECTION) ?: number, "U", usual = state.correction == 0.0), "correction", typed = typed(TypedField.CORRECTION) != null)
    }
    GroupRow {
        RowName("Eat", Modifier.weight(1f))
        if (state.carbTime > 0) IconToggleButton(state.reminder, callbacks.onReminder, Modifier.padding(end = 4.dp)) {
            Icon(
                if (state.reminder) Icons.Filled.Notifications else Icons.Outlined.Notifications,
                contentDescription = "Reminder",
                tint = if (state.reminder) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        val time = state.carbTime
        Stepper(if (time == 0) Amount("Now", usual = true) else if (time > 0) Amount("$time", "min", before = "in") else Amount("${-time}", "min ago"), "time")
    }
}

@Composable
private fun Counts(state: CalculatorState, callbacks: CalculatorCallbacks) = ChipsGroup {
    GlucoseRows(state, callbacks)
    CountsRow("Trend", state, CalculatorSwitch.TREND, callbacks)
    (state.target.source as? TargetSource.Temporary)?.let { CountsRow("Target ${state.target.value}", state, CalculatorSwitch.TEMPORARY_TARGET, callbacks) }
    CountsRow("Carbs on board", state, CalculatorSwitch.CARBS_ON_BOARD, callbacks)
    CountsRow("Insulin on board", state, CalculatorSwitch.INSULIN_ON_BOARD, callbacks)
}

@Composable
private fun CountsRow(name: String, state: CalculatorState, which: CalculatorSwitch, callbacks: CalculatorCallbacks) = GroupRow {
    RowName(name)
    Counted(state, which, callbacks)
}

/** With the keyboard open the list goes on behind the dose. */
private fun Modifier.fadingEnd(on: Boolean): Modifier = if (!on) this else graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val height = 24.dp.toPx()
    drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Transparent), size.height - height, size.height), Offset(0f, size.height - height), blendMode = BlendMode.DstIn)
}

/** Without a value that counts, the field takes a line of its own and has the size of the other steppers. */
@Composable
private fun GlucoseRows(state: CalculatorState, callbacks: CalculatorCallbacks) {
    val glucose = state.glucose
    val unit = stringResource(state.unit.label)
    val old = glucose as? CalculatorGlucose.Sensor
    val value = when (glucose) {
        CalculatorGlucose.None      -> null
        is CalculatorGlucose.Sensor -> glucose.value.takeUnless { glucose.old }
        is CalculatorGlucose.Typed  -> glucose.value
    }
    GroupRow {
        RowName("Glucose", if (value != null) Modifier.weight(1f) else Modifier)
        if (value != null) Row(Modifier.width(StepperWidth), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.height(40.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceBright).clickable { callbacks.onOpen(CalculatorEditor.GLUCOSE) }.padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) { Row(Modifier.offset(y = (-0.5).dp)) { AmountText(Amount(value, unit), if (glucose is CalculatorGlucose.Typed) amountStyle else nameStyle) } }
            Counted(state, CalculatorSwitch.GLUCOSE, callbacks)
        } else {
            if (old != null) {
                Text(old.value, style = nameStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.padding(start = 12.dp, end = 8.dp))
                Age("${old.ageMinutes} min ago")
            }
            Counted(state, CalculatorSwitch.GLUCOSE, callbacks)
        }
    }
    if (value == null) Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), Arrangement.End) { Stepper(Amount("", unit), "glucose") }
}

@Composable
private fun Age(text: String) = Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
    Row(Modifier.padding(start = 6.dp, end = 10.dp, top = 2.dp, bottom = 2.dp), Arrangement.spacedBy(4.dp), Alignment.CenterVertically) {
        Icon(Icons.Outlined.Schedule, contentDescription = null, modifier = Modifier.size(16.dp))
        Text(text, style = labelStyle.copy(fontWeight = FontWeight.Medium), maxLines = 1)
    }
}

@Composable
private fun Options(state: CalculatorState, callbacks: CalculatorCallbacks) = Filling {
    val meal = when (state.meal) {
        CarbsType.BREAD -> "Bread"
        CarbsType.PIZZA -> "Pizza"
        else            -> "Cake"
    }
    OptionChip("${state.percentage} %", state.percentage != state.usualPercentage) { callbacks.onOpen(CalculatorEditor.PERCENTAGE) }
    OptionChip(meal, state.meal != CarbsType.BREAD) { callbacks.onOpen(CalculatorEditor.MEAL) }
    OptionChip(state.profile ?: "--", state.profile != state.activeProfile, Icons.Outlined.Person) { callbacks.onOpen(CalculatorEditor.PROFILE) }
    OptionChip(null, state.notes.isNotEmpty(), Icons.Outlined.Edit) { callbacks.onOpen(CalculatorEditor.NOTES) }
}

@Composable
private fun OptionChip(text: String?, changed: Boolean, icon: ImageVector? = null, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    FilterChip(
        selected = changed,
        onClick = onClick,
        shape = CircleShape,
        border = null,
        colors = FilterChipDefaults.filterChipColors(containerColor = scheme.surfaceContainer, labelColor = scheme.onSurface),
        modifier = Modifier.height(40.dp),
        label = {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) {
                if (icon != null) Icon(icon, contentDescription = if (text == null) "Notes" else "Profile", modifier = Modifier.size(20.dp))
                if (text != null) Text(text, style = if (changed) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            }
        }
    )
}

/** One row over the whole width: each child as wide as it is, and an equal share of what is left. */
@Composable
private fun Filling(content: @Composable () -> Unit) = Layout(content, Modifier.fillMaxWidth()) { children, constraints ->
    val gap = HomeGrid.gap.roundToPx()
    val room = constraints.maxWidth - gap * (children.size - 1)
    val wanted = children.map { it.maxIntrinsicWidth(Constraints.Infinity) }
    val spare = room - wanted.sum()
    fun share(index: Int) = spare * (index + 1) / children.size - spare * index / children.size
    val placed = children.mapIndexed { index, child -> child.measure(Constraints.fixedWidth(wanted[index] + share(index))) }
    layout(constraints.maxWidth, placed.maxOf { it.height }) {
        var x = 0
        for (child in placed) {
            child.placeRelative(x, 0)
            x += child.width + gap
        }
    }
}

@Composable
private fun DoseButton(state: CalculatorState, callbacks: CalculatorCallbacks) = Button(
    onClick = callbacks.onDose,
    enabled = state.canGive,
    shape = MaterialTheme.shapes.large,
    modifier = Modifier.bottomBarSafeArea().padding(horizontal = HomeGrid.margin, vertical = 8.dp).fillMaxWidth().height(56.dp)
) {
    val doseStyle = MaterialTheme.typography.headlineSmall.steady.copy(fontWeight = FontWeight.Medium)
    val later = state.laterCarbs?.let { " + ${it.grams}" }.orEmpty()
    val parts = listOfNotNull(
        state.dose?.takeIf { it > 0 }?.let { units(it).removeSuffix(" U") to "U" },
        (state.carbsNow.toString() + later to "g").takeIf { state.carbsNow > 0 }
    )
    Row {
        parts.forEachIndexed { index, (number, unit) ->
            if (index > 0) Text("·", style = doseStyle, modifier = Modifier.padding(horizontal = 12.dp).alignByBaseline())
            Text(number, style = doseStyle, modifier = Modifier.alignByBaseline())
            Text(" $unit", style = nameStyle, modifier = Modifier.alignByBaseline())
        }
    }
}
