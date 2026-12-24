package app.aaps.plus.home.calculator

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
import app.aaps.core.ui.compose.bottomBarSafeArea
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.homeColors
import app.aaps.plus.home.labelStyle

/** On its side a phone has width and no height: what the user enters stands left, what is counted and what comes of it right. */
@Composable
internal fun MergedSideways(state: CalculatorState, callbacks: CalculatorCallbacks) {
    Row(Modifier.windowInsetsPadding(WindowInsets.displayCutout).statusBarsPadding().bottomBarSafeArea().padding(end = HomeGrid.margin)) {
        Rail(state.typing != null, callbacks)
        val entries = rememberScrollState()
        val counts = rememberScrollState()
        Row(Modifier.weight(1f), Arrangement.spacedBy(if (isLow) 8.dp else 12.dp)) {
            Entries(state, callbacks, entries, Modifier.weight(1f))
            Outcome(state, callbacks, entries, counts, Modifier.weight(1f))
        }
    }
}

/** While something is typed only the way out stays: the rest would not fit above the keyboard. */
@Composable
private fun Rail(typing: Boolean, callbacks: CalculatorCallbacks) = Column(Modifier.padding(horizontal = 4.dp)) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = "Close") }
    if (!typing) {
        IconButton({}) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = "Show the sum") }
        IconButton(callbacks.onSettings) { Icon(Icons.Outlined.Settings, contentDescription = "Settings") }
    }
}

/** What is typed stands first, whatever it is, and the rest follows by scrolling. */
@Composable
private fun Entries(state: CalculatorState, callbacks: CalculatorCallbacks, scroll: ScrollState, modifier: Modifier) {
    var typed by remember { mutableIntStateOf(0) }
    LaunchedEffect(typed) { scroll.scrollTo(typed) }
    Column(modifier.fading(scroll).verticalScroll(scroll), Arrangement.spacedBy(if (isLow) 4.dp else 8.dp)) {
        if (state.typing?.field == TypedField.GLUCOSE) Card(if (isLow) 4.dp else 8.dp) { GlucoseLine(state, callbacks) }
        EnterCard(state, callbacks) { typed = it }
        OptionTiles(state, callbacks)
    }
}

@Composable
private fun Outcome(state: CalculatorState, callbacks: CalculatorCallbacks, entries: ScrollState, counts: ScrollState, modifier: Modifier) = Column(modifier) {
    val notice = noticeOf(state)
    val typing = state.typing != null
    if (typing) Box(Modifier.weight(1f), Alignment.BottomStart) { Restrained { InBrief(briefly(state, options = true, lines = true)) } }
    else {
        Column(Modifier.weight(1f).fading(counts).verticalScroll(counts)) { CountsCard(state, callbacks) }
        val away = briefly(state, options = entries.hides, lines = counts.hides)
        if (away.isNotEmpty()) Restrained { InBrief(away) }
    }
    if (notice != null) Restrained { NoticeLine(notice, if (typing || isLow) 24.dp else 36.dp) }
    val dose: @Composable () -> Unit = { MergedDose(state, callbacks, Modifier.padding(top = if (notice == null) (if (isLow) 4.dp else 8.dp) else 0.dp, bottom = if (isLow) 0.dp else 8.dp)) }
    // Higher, it would push itself or what is said above it out from between keyboard and status bar.
    if (typing && (state.recordOnly != null || isLow && notice != null)) Restrained(dose) else dose()
}

/** What stands above the dose grows less with the text, so that it never pushes the dose out. */
@Composable
private fun Restrained(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, if (isLow) 1.15f else 1.3f)), content)
}

private val ScrollState.hides: Boolean get() = maxValue != Int.MAX_VALUE && maxValue - value > 60

private class Brief(val icon: ImageVector?, val text: String, val gone: String = "", val ink: Color? = null)

/** What changes the dose, is out of sight and is not in the notice, as it looks in its place. */
@Composable
private fun briefly(state: CalculatorState, options: Boolean, lines: Boolean): List<Brief> = buildList {
    val typed = state.typing?.field
    val said = noticeOf(state)?.parts.orEmpty().joinToString()
    val glucose = if (typed == null || typed == TypedField.GLUCOSE) null else glucoseInBrief(state)
    val usual = glucose != null && glucose.ink == null && glucose.gone.isEmpty()
    if (glucose != null && !usual) add(glucose)
    if (lines) for ((which, name) in listOf(
        CalculatorSwitch.GLUCOSE to "Glucose", CalculatorSwitch.TREND to "Trend", CalculatorSwitch.TEMPORARY_TARGET to "Target ${state.target.value}", CalculatorSwitch.CARBS_ON_BOARD to "Carbs on board", CalculatorSwitch.INSULIN_ON_BOARD to "Insulin on board"
    )) if (state.switch(which).position == SwitchPosition.Off) { if ("$name not counted" !in said) add(Brief(null, name, signedUnits(state.counted(which).units))) }
    else if (which == CalculatorSwitch.TEMPORARY_TARGET && state.target.source is TargetSource.Temporary && state.switch(which).isOn) add(Brief(null, name))
    if (options) {
        if (state.percentage != state.usualPercentage) add(Brief(Icons.Outlined.Tune, "Dose ${state.percentage} %"))
        if (state.meal != CarbsType.BREAD && "more in" !in said) add(Brief(state.meal.icon, state.meal.word))
        if (state.profile != state.activeProfile) add(Brief(Icons.Outlined.Person, state.profile ?: "No profile"))
    }
    if (typed != null && typed != TypedField.CORRECTION && typed != TypedField.DOSE && state.correction != 0.0 && "Suggested" !in said) add(Brief(null, "Correction ${signedUnits(state.correction)}"))
    // Last, because it is the first to go when there is no room.
    if (glucose != null && usual) add(glucose)
}

@Composable
private fun glucoseInBrief(state: CalculatorState): Brief {
    val units = state.counted(CalculatorSwitch.GLUCOSE).takeIf { it.isOn }?.let { " ${signedUnits(it.units)}" }.orEmpty()
    fun counted(value: String, unit: String, range: GlucoseRange, ink: Color?) = Brief(range.mark, "Glucose $value $unit$units", ink = ink)
    val unit = stringResource(state.unit.label)
    return when (val glucose = state.glucose) {
        is CalculatorGlucose.Sensor -> if (glucose.old) Brief(null, "Glucose", glucose.value) else counted(glucose.value, unit, glucose.range, glucose.range.color)
        is CalculatorGlucose.Typed  -> counted(glucose.value, unit, glucose.range, glucose.range.color)
        CalculatorGlucose.None      -> Brief(null, "Glucose", "--")
    }
}

/** Text without a surface, so that nobody takes it for a control. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InBrief(what: List<Brief>) {
    val scroll = rememberScrollState()
    FlowRow(Modifier.fillMaxWidth().fading(scroll, 6.dp).verticalScroll(scroll).padding(start = HomeGrid.tilePadding), Arrangement.spacedBy(12.dp)) {
        val style = labelStyle.copy(fontWeight = FontWeight.Medium)
        for (one in what) Row(verticalAlignment = Alignment.CenterVertically) {
            if (one.icon != null) Icon(one.icon, contentDescription = null, modifier = Modifier.padding(end = 4.dp).size((if (one.ink != null) 10.dp else 18.dp) * HomeGrid.iconScale), tint = one.ink ?: quietInk)
            Text(one.text, style = style, color = one.ink ?: Color.Unspecified)
            if (one.gone.isNotEmpty()) Text(one.gone, style = labelStyle.copy(textDecoration = TextDecoration.LineThrough), color = homeColors.old, modifier = Modifier.padding(start = 4.dp))
        }
    }
}

/** Shows at either end that a list goes on. */
@Composable
private fun Modifier.fading(scroll: ScrollState, height: Dp = 20.dp): Modifier {
    val page = MaterialTheme.colorScheme.surface
    return clipToBounds().drawWithContent {
        drawContent()
        val fade = minOf(height.toPx(), size.height)
        if (fade <= 0f) return@drawWithContent
        val some = 4.dp.toPx()
        if (scroll.maxValue - scroll.value > some) drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.8f to page, startY = size.height - fade, endY = size.height), Offset(0f, size.height - fade))
        if (scroll.value > some) drawRect(Brush.verticalGradient(0.2f to page, 1f to page.copy(alpha = 0f), startY = 0f, endY = fade / 2), Offset.Zero, Size(size.width, fade / 2))
    }
}
