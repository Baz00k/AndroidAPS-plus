package app.aaps.plus.calculator

import androidx.compose.foundation.ScrollState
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
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import app.aaps.plus.home.smaller
import app.aaps.plus.home.labelSizes
import app.aaps.plus.home.fitting
import androidx.compose.ui.text.TextStyle
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.CarbsType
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
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.max
import app.aaps.core.ui.compose.stringResource as upstreamString
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Immutable
class CalculatorCallbacks(
    val onClose: () -> Unit = {},
    val onType: (TypedField, String) -> Unit = { _, _ -> },
    /** What is being typed at this moment. The state on the screen comes later. */
    val typed: (TypedField) -> Typing? = { null },
    val onLeave: (TypedField) -> Unit = {},
    /** Up or down by one step. */
    val onStep: (TypedField, Int) -> Unit = { _, _ -> },
    val onAddCarbs: (Int) -> Unit = {},
    val onTypeTotal: () -> Unit = {},
    val onBackToSuggested: () -> Unit = {},
    val onSwitch: (CountSwitch, Boolean) -> Unit = { _, _ -> },
    val onDose: (CalculatorState) -> Unit = {},
    /** In minutes from now. */
    val onCarbTime: (Int) -> Unit = {},
    val onReminder: (Boolean) -> Unit = {},
    val onPercentage: (Int) -> Unit = {},
    val onMeal: (CarbsType) -> Unit = {},
    val onProfile: (ProfileOption) -> Unit = {},
    val onNote: (String) -> Unit = {},
    val onSettingsClosed: () -> Unit = {},
    /** The button may lie elsewhere now than a moment ago. */
    val onLaidOut: () -> Unit = {}
)

/** A short screen gives up space around the lines, so that glucose stays in sight above the keyboard. */
private val isShortScreen: Boolean @Composable get() = LocalConfiguration.current.screenHeightDp < 840

/** Null [state]: not read yet. [settings] is what the cog opens. */
@Composable
internal fun CalculatorContent(state: CalculatorState?, callbacks: CalculatorCallbacks, settings: @Composable () -> Unit = {}) = Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) { WithoutFullScreenEntry { FittingText {
    var sheet by rememberSaveable { mutableStateOf<CalculatorSheet?>(null) }
    val open: (CalculatorSheet) -> Unit = { sheet = it }
    val inUse = rememberSaveable(saver = FieldInUse.Saver) { FieldInUse() }
    KeepKeyboard(inUse)
    NoPushingUp()
    OnKeyboardMoved(callbacks.onLaidOut)
    val sideways = isSideways
    inUse.KeepField(sideways)
    CompositionLocalProvider(LocalFieldInUse provides inUse) { if (sideways) Sideways(state, callbacks, open) else Upright(state, callbacks, open) }
    LaunchedEffect(sideways, state != null) {
        if (state != null) {
            withFrameNanos { }
            callbacks.onLaidOut()
        }
    }
    val inSheet = rememberSaveable(sheet, saver = FieldInUse.Saver) { FieldInUse() }
    if (state != null) sheet?.let {
        if (it.hasContents(state)) CompositionLocalProvider(LocalFieldInUse provides inSheet) { CalculatorSheets(it, state, callbacks, settings) { sheet = null } }
        else LaunchedEffect(it) { sheet = null }
    }
} } }

/** In a window of 220 dp, the narrowest of a divided screen, values with larger text would be cut. From 320 dp on, 200 % fits. */
@Composable
private fun FittingText(content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides Density(density.density, minOf(density.fontScale, LocalWindowInfo.current.containerDpSize.width / 160.dp)), content)
}

@Composable
private fun Upright(state: CalculatorState?, callbacks: CalculatorCallbacks, open: (CalculatorSheet) -> Unit) {
    // Half of a divided screen can be as low.
    val low = isLow
    if (low) NoStatusBar()
    val besideKeyboard = low && isKeyboardOpen
    val sides = remember { Sides(mostText = 1.15f) }
    sides.typed = LocalFieldInUse.current.field.takeIf { besideKeyboard }
    sides.isBig = isBigText
    // Its switch gives way to the field.
    sides.under = if (state != null && sides.typed == TypedField.GLUCOSE && state.glucoseLine.units != null && !state.glucoseLine.on) ({ InBrief(state, listOf(Spot.GLUCOSE)) }) else null
    Column(Modifier.windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal))) {
        if (!besideKeyboard) Bar(callbacks, state, open)
        if (state != null) CompositionLocalProvider(LocalSides provides if (low) sides else null) { Lines(state, callbacks, open, low, besideKeyboard) }
    }
}

/** The dose is measured first, then the notice. What is told in brief leaves the typed field its room, and the lines take the rest. */
@Composable
private fun ColumnScope.Lines(state: CalculatorState, callbacks: CalculatorCallbacks, open: (CalculatorSheet) -> Unit, low: Boolean, besideKeyboard: Boolean) {
    val tight = state.notices.isNotEmpty() && state.typing.isNotEmpty()
    val fade = if (besideKeyboard) 0.dp else if (tight) 12.dp else 28.dp
    val scroll = rememberScrollState()
    val lines = remember { Lines() }
    val covered = with(LocalDensity.current) { fade.roundToPx() }
    val spots by remember(state, scroll, lines, covered) { derivedStateOf { lines.told(state, scroll, covered / 2) } }
    val isTyping = isKeyboardOpen && LocalFieldInUse.current.field != null
    // With large text four warnings would leave the typed field no room.
    val cramped = low || isShortScreen && isTyping
    Layout(contents = listOf(
        { CompositionLocalProvider(LocalLines provides lines) { Entries(state, callbacks, open, fade, scroll, Modifier) } },
        { if (spots.isNotEmpty()) Box(Modifier.fading(rememberScrollState())) { Restrained { InBrief(state, spots, Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 4.dp)) } } },
        {
            Box(if (low) Modifier.fading(rememberScrollState()) else Modifier) {
                Restrained(cramped) { NoticeLine(state.notices, state.decimals, state.suggestedHighlighted, if (isShortScreen) 24.dp else if (tight) 28.dp else 36.dp, fits = cramped) }
            }
        },
        { RestrainedDose(besideKeyboard, state.recordOnly) { DoseButton(state, { callbacks.onDose(state) }, Modifier.padding(top = if (state.notices.isEmpty()) 8.dp else 0.dp), if (low) lowDoseHeight else 56.dp) } }
    ), Modifier.weight(1f).bottomBarSafeArea().padding(bottom = if (besideKeyboard) 4.dp else 8.dp)) { (entries, briefs, notices, doses), constraints ->
        val margin = HomeGrid.margin.roundToPx()
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        fun below(most: Int) = Constraints(minWidth = 0, maxWidth = max(0, width - 2 * margin), maxHeight = max(0, most))
        val dose = doses.single().measure(below(height))
        val notice = notices.single().measure(below(height - dose.height))
        val room = max(0, height - dose.height - notice.height)
        val field = if (low) LOW_LINE.roundToPx() else lines.field.run { last - first } + covered
        // Less than a line of it says nothing.
        val forBrief = (if (isTyping) room - field else room / 2).takeIf { it >= BRIEF_LINE.roundToPx() } ?: 0
        val brief = briefs.singleOrNull()?.measure(below(forBrief))
        lines.brief = brief?.height ?: 0
        val rest = entries.single().measure(Constraints.fixed(width, room - lines.brief))
        layout(width, height) {
            rest.placeRelative(0, 0)
            brief?.placeRelative(margin, rest.height)
            notice.placeRelative(margin, room)
            dose.placeRelative(margin, height - dose.height)
        }
    }
}

private val LOW_LINE = 50.dp
private val BRIEF_LINE = 20.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Bar(callbacks: CalculatorCallbacks, state: CalculatorState?, open: (CalculatorSheet) -> Unit) = TopAppBar(
    title = { Text(stringResource(R.string.calculator_title), style = figureStyle.copy(fontSize = largeText(22, 0.5f)), maxLines = 1, modifier = Modifier.semantics { heading() }) },
    navigationIcon = { IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = upstreamString(CoreUiStrings.close)) } },
    actions = {
        IconButton({ open(CalculatorSheet.SUM) }, enabled = state?.receipt != null && !state.isLocked) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = stringResource(R.string.calculator_a11y_sum)) }
        IconButton({ open(CalculatorSheet.SETTINGS) }, enabled = state?.isLocked != true) { Icon(Icons.Outlined.Settings, contentDescription = upstreamString(CoreUiStrings.settings)) }
    },
    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.surface)
)

@Composable
private fun Entries(state: CalculatorState, callbacks: CalculatorCallbacks, open: (CalculatorSheet) -> Unit, fade: Dp, scroll: ScrollState, modifier: Modifier) {
    val page = MaterialTheme.colorScheme.surface
    val sides = LocalSides.current
    val typed = sides?.typed
    val line = with(LocalDensity.current) { LOW_LINE.roundToPx() }
    // Where not even one line fits, its middle.
    if (typed != null) LaunchedEffect(typed, sides.typedTop, scroll.viewportSize) { scroll.scrollTo(sides.typedTop + max(0, line - scroll.viewportSize) / 2) }
    val lines = LocalLines.current ?: return
    if (sides == null && isKeyboardOpen && LocalFieldInUse.current.field != null) {
        val rest = rememberKeyboardRest()
        val under = with(LocalDensity.current) { fade.roundToPx() }
        val line = lines.typed
        val field = lines.field
        // Where it was left. Somewhere else the user has scrolled, and what is then told in brief must not take them back.
        val left = remember(line, field, scroll.viewportSize + lines.brief, under) { intArrayOf(NOWHERE) }
        LaunchedEffect(left, scroll.viewportSize) {
            rest()
            if (line.isEmpty() || left[0] != NOWHERE && left[0] != scroll.value) return@LaunchedEffect
            left[0] = NOWHERE
            fun showing(range: IntRange) = max(0, range.last + under - scroll.viewportSize)
            val top = max(line.first, minOf(field.first, showing(field)))
            try {
                scroll.animateScrollTo(scroll.value.coerceIn(minOf(top, showing(line)), top))
                left[0] = scroll.value
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
                left[0] = INTERRUPTED
            }
        }
    }
    Column(
        modifier.drawWithContent {
            drawContent()
            val height = fade.toPx()
            if (height > 0 && scroll.maxValue - scroll.value > 4.dp.toPx())
                drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.5f to page, startY = size.height - height, endY = size.height), Offset(0f, size.height - height))
        }.locked(state.isLocked).verticalScroll(scroll).clearFocusOnTap(LocalFocusManager.current).onPlaced {
            sides?.content = it
            lines.content = it
        }.padding(horizontal = HomeGrid.margin),
        verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 8.dp else 16.dp)
    ) {
        EnterCard(state, callbacks, if (isShortScreen) 52.dp else 56.dp)
        CountsCard(state, callbacks)
        OptionTiles(state, if (isShortScreen) 48.dp else 56.dp, open)
    }
}

private const val NOWHERE = -1
private const val INTERRUPTED = -2

/** Takes no touch: the second tap of a double tap in a dialog falls on what lies under it. */
internal fun Modifier.locked(isLocked: Boolean): Modifier = if (!isLocked) this else pointerInput(Unit) {
    awaitPointerEventScope { while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() } }
}

@Composable
internal fun LineCard(content: @Composable ColumnScope.() -> Unit) = Surface(
    shape = MaterialTheme.shapes.large,
    color = MaterialTheme.colorScheme.surfaceContainer,
    contentColor = MaterialTheme.colorScheme.onSurface,
    modifier = Modifier.fillMaxWidth()
) { Column(Modifier.padding(horizontal = HomeGrid.tilePadding, vertical = 8.dp), content = content) }

@Composable
internal fun EnterCard(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) = LineCard {
    CarbsLine(state, callbacks, height)
    CorrectionLine(state, callbacks, height)
    EatLine(state, callbacks, height)
}

@Composable
private fun CarbsLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val name = stringResource(R.string.calculator_carbs)
    val typing = state.typing[TypedField.CARBS]
    val unit = stringResource(R.string.calculator_unit_carbs)
    val tooMany = typing?.isWrong == true || state.carbs > state.maxCarbs
    EnterLine(TypedField.CARBS, name, inputOf(typing, tooMany), height, widestField(TypedField.CARBS, unit, style = figureStyle), fieldWidth(typing.textOr("${state.carbs}"), unit, figureStyle), helps = {
        for (grams in state.addButtons) HelpButton(
            text = if (grams < 0) "$MINUS${-grams}" else "+$grams",
            spoken = if (grams < 0) pluralStringResource(R.plurals.calculator_a11y_take_off, -grams, -grams) else pluralStringResource(R.plurals.calculator_a11y_add, grams, grams),
            enabled = !typing.isRefused && if (grams < 0) state.carbs > 0 else state.carbs < state.maxCarbs,
            modifier = Modifier.weight(1f)
        ) { callbacks.onAddCarbs(grams) }
    }) {
        Stepper(
            field = TypedField.CARBS, value = "${state.carbs}", unit = unit, name = name,
            spokenUnit = pluralStringResource(R.plurals.calculator_a11y_grams, numberOf(typing.textOr("${state.carbs}"))?.toInt() ?: 0), typing = typing, wrong = tooMany,
            standing = if (state.carbs == 0) Standing.USUAL else Standing.SET, callbacks = callbacks, modifier = it, style = figureStyle, minHeight = 48.dp,
            canLess = typing.canLess && (typing.isRefused || state.carbs > 0), canMore = typing.canMore && (typing.isRefused || state.carbs < state.maxCarbs)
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
    val wrong = typing?.isWrong == true
    val focus = rememberFieldFocus()
    val none = Round.isSame(state.correction, 0.0)
    val suggested = state.suggested?.let { unitsText(it, state.decimals) } ?: stringResource(R.string.calculator_unknown)
    val dose = state.total ?: state.dose ?: state.suggested
    val value = when {
        state.total != null -> unitsText(state.total, state.decimals)
        // An empty field counts what stands in it.
        whole               -> state.dose?.let { unitsText(it, state.decimals) } ?: suggested
        none                -> "0"
        else                -> signedUnitsText(state.correction, state.decimals)
    }
    EnterLine(field, name, inputOf(typing, wrong, focus.has), height, widestField(TypedField.CORRECTION, unit, state.decimals), fieldWidth(typing.textOr(value), unit), Modifier.at(Spot.CORRECTION), helps = when {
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
            value = value,
            unit = unit, name = name, spokenUnit = stringResource(R.string.calculator_a11y_units), typing = typing, wrong = wrong,
            standing = if (state.total != null || !whole && !none) Standing.CHANGED else if (whole) Standing.SET else Standing.USUAL,
            callbacks = callbacks, modifier = it, focus = focus, decimals = state.decimals,
            canLess = typing.canLess && if (typing.isRefused) true else if (whole) dose != null && dose > 0 else state.correction > -state.mostUnits,
            canMore = typing.canMore && if (typing.isRefused) true else if (whole) dose != null && dose < state.mostUnits else state.correction < state.mostUnits
        )
    }
}

/** Typed minutes are from now, with a minus for before. At rest that is said in words. */
@Composable
private fun EatLine(state: CalculatorState, callbacks: CalculatorCallbacks, height: Dp) {
    val name = stringResource(R.string.calculator_eat)
    val now = stringResource(R.string.calculator_now)
    val time = state.carbTime
    val typing = state.typing[TypedField.CARB_TIME]
    val wrong = typing?.isWrong == true
    val focus = rememberFieldFocus()
    val typed = focus.has || typing != null
    val before = if (typed) typing?.text?.startsWith(MINUS) ?: (time < 0) else time < 0
    val unit = stringResource(if (before && !typed) R.string.calculator_minutes_before else R.string.calculator_unit_minutes)
    val into = if (before) "" else stringResource(R.string.calculator_in)
    val shown = fieldWidth(if (time == 0 && typing?.text.isNullOrEmpty()) now else "$into ${typing.textOr("${abs(time)}")} $unit")
    // At rest "in 20 min" and "20 min before", of which the latter is the longer.
    val widest = widestField(TypedField.CARB_TIME, stringResource(R.string.calculator_minutes_before), words = "")
    EnterLine(TypedField.CARB_TIME, name, inputOf(typing, wrong, focus.has), height, widest, shown, mark = if (time > 0) ({ Bell(state.reminder, callbacks.onReminder) }) else null, helps = if (!focus.has && !wrong) null else ({
        for (minutes in listOf(0, 15, 20, 30)) HelpButton(
            text = if (minutes == 0) now else "$minutes",
            spoken = if (minutes == 0) now else stringResource(R.string.calculator_a11y_in_minutes, minutes),
            modifier = Modifier.weight(1f)
        ) { callbacks.onCarbTime(minutes) }
    })) {
        Stepper(
            field = TypedField.CARB_TIME, value = if (time == 0) "" else if (time < 0 && typed) "$MINUS${-time}" else "${abs(time)}",
            unit = unit, name = name, spokenUnit = "",
            typing = typing, wrong = wrong, standing = if (time == 0) Standing.USUAL else Standing.CHANGED, callbacks = callbacks, modifier = it, focus = focus,
            canLess = typing.canLess && (typing.isRefused || time > -60), canMore = typing.canMore && (typing.isRefused || time < 60), ask = now.takeIf { time == 0 && typing?.text.isNullOrEmpty() },
            spoken = "$name, " + when {
                typing.isRefused -> typing.textOr("")
                time == 0 -> now
                time > 0  -> stringResource(R.string.calculator_a11y_in_minutes, time)
                else      -> stringResource(R.string.calculator_a11y_minutes_before, -time)
            },
            before = into, words = true
        )
    }
}

@Composable
private fun Bell(on: Boolean, onChange: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    IconToggleButton(
        on, onChange,
        colors = IconButtonDefaults.iconToggleButtonColors(containerColor = scheme.surfaceContainerHighest, contentColor = quietInk, checkedContainerColor = scheme.primaryContainer, checkedContentColor = scheme.onPrimaryContainer)
    ) { Icon(if (on) Icons.Filled.Notifications else Icons.Outlined.NotificationsOff, contentDescription = stringResource(R.string.calculator_a11y_reminder)) }
}

/** In the free space above the button, two to a line. [fits]: rather smaller than on a third line. */
@Composable
internal fun NoticeLine(notices: List<Notice>, decimals: Int, lit: Boolean, height: Dp, fits: Boolean = false) {
    val big = isBigText
    val shine = SpanStyle(background = MaterialTheme.colorScheme.primaryContainer, color = MaterialTheme.colorScheme.onPrimaryContainer)
    // Broken between two, not within one.
    val texts = notices.map { notice -> notice.text(decimals).let { if (big) it else it.replace(' ', '\u00a0') } to (lit && notice is Notice.Suggested) }
    val text = buildAnnotatedString {
        texts.forEachIndexed { index, (text, lit) ->
            if (index > 0) append(if (big || index % 2 == 0) "\n" else " · ")
            if (lit) withStyle(shine) { append(text) } else append(text)
        }
    }
    val warns = notices.any { !it.quiet }
    Row(
        Modifier.semantics { liveRegion = LiveRegionMode.Polite }.heightIn(min = if (notices.isEmpty()) 0.dp else height).padding(horizontal = HomeGrid.tilePadding),
        Arrangement.spacedBy(8.dp), Alignment.CenterVertically
    ) {
        if (warns) Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = homeColors.warning, modifier = Modifier.size(20.dp * HomeGrid.iconScale))
        val style = if (warns) labelStyle.copy(fontWeight = FontWeight.Medium) else labelStyle
        val said: @Composable (TextStyle) -> Unit = { Text(text = text, style = it, color = if (warns) Color.Unspecified else quietInk, modifier = Modifier.padding(vertical = 2.dp)) }
        if (notices.isNotEmpty()) if (fits) BoxWithConstraints { said(fitting(labelSizes.map(style::smaller), maxWidth) { size -> listOf(text.text.lines().maxBy { it.length } to size) }) } else said(style)
    }
}

@Composable
private fun Notice.text(decimals: Int): String = when (this) {
    is Notice.Dropped         -> stringResource(if (record) R.string.calculator_dropped_record else R.string.calculator_dropped)
    Notice.NotDelivered       -> stringResource(R.string.calculator_not_delivered)
    Notice.AutomaticBolus     -> stringResource(R.string.calculator_automatic_bolus)
    Notice.InsulinNotCounted  -> stringResource(R.string.calculator_insulin_not_counted)
    is Notice.CutFrom         -> stringResource(R.string.calculator_cut_from, unitsText(units, decimals))
    is Notice.CarbsNeeded     -> stringResource(if (alone) R.string.calculator_carbs_needed else R.string.calculator_more_carbs, grams)
    is Notice.WhyNotDelivered -> reason.reason ?: stringResource(R.string.calculator_pump_not_ready)
    is Notice.MoreLater       -> stringResource(R.string.calculator_more_later, carbs.grams, carbs.span())
    is Notice.Suggested       -> stringResource(R.string.calculator_suggested, unitsText(units, decimals))
}
