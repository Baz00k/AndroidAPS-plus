package app.aaps.plus.calculator

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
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
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.clearFocusOnTap
import app.aaps.plus.home.HomeGrid
import app.aaps.plus.home.isBigText
import app.aaps.plus.home.isTwoColumns
import kotlin.math.max
import app.aaps.core.ui.compose.stringResource as upstreamString

/** By the size of the window without the bars and the camera, as home does it. */
internal val isSideways: Boolean
    @Composable get() {
        val window = LocalWindowInfo.current.containerDpSize
        val taken = WindowInsets.displayCutout.union(WindowInsets.navigationBars)
        val density = LocalDensity.current
        val direction = LocalLayoutDirection.current
        return with(density) { isTwoColumns(window.width - (taken.getLeft(this, direction) + taken.getRight(this, direction)).toDp(), window.height - WindowInsets.navigationBars.getBottom(this).toDp()) }
    }

/** So low that the status bar gives its room to the calculator. */
internal val isLow: Boolean @Composable get() = LocalWindowInfo.current.containerDpSize.height < 480.dp

private val isVeryLow: Boolean @Composable get() = LocalWindowInfo.current.containerDpSize.height < 400.dp

internal val lowDoseHeight: Dp @Composable get() = if (isVeryLow) 48.dp else 56.dp

/**
 * What the lines have to know of the sides they stand in. Null when everything stands under each other, unless that is so low
 * that the typed line needs all of the room, and its text no more than [mostText].
 */
@Stable
internal class Sides(val mostText: Float = 1.5f) {

    /** Beside the keyboard. */
    var typed by mutableStateOf<TypedField?>(null)
    var isBig by mutableStateOf(false)

    /** Takes the place of what helps with the typed field. */
    var under by mutableStateOf<(@Composable () -> Unit)?>(null)
    val hidden = mutableStateMapOf<Spot, Boolean>()
    var content: LayoutCoordinates? = null
    var typedTop by mutableIntStateOf(0)
}

internal val LocalSides = compositionLocalOf<Sides?> { null }

/** Tells whether it can be read where it stands. */
@Composable
internal fun Modifier.at(spot: Spot): Modifier {
    LocalLines.current?.let { lines -> return onGloballyPositioned { lines.place(spot, it) } }
    val sides = LocalSides.current ?: return this
    return onGloballyPositioned { sides.hidden[spot] = it.boundsInWindow().height < it.size.height * MOST_OF_A_LINE }
}

/** Where the lines stand in [content], which scrolls, when everything stands under each other. */
@Stable
internal class Lines {

    var content: LayoutCoordinates? = null

    /** Of the typed line with its help, and of the field in it. */
    var typed by mutableStateOf(IntRange.EMPTY)
    var field by mutableStateOf(IntRange.EMPTY)
    private val spots = mutableStateMapOf<Spot, IntRange>()

    /** The height that what is told takes from the lines. */
    var brief by mutableIntStateOf(0)

    fun rangeOf(line: LayoutCoordinates): IntRange? = content?.takeIf { it.isAttached }?.localPositionOf(line, Offset.Zero)?.y?.toInt()?.let { it..it + line.size.height }

    fun place(spot: Spot, line: LayoutCoordinates) {
        spots[spot] = rangeOf(line) ?: return
    }

    /**
     * Nothing is told while nothing would be out of sight without it: what is told takes room itself, and would otherwise stay
     * for a line that it hides alone. [fade] covers the last line while more follows.
     */
    fun told(state: CalculatorState, scroll: ScrollState, fade: Int): List<Spot> {
        val height = scroll.viewportSize + scroll.maxValue
        val without = scroll.viewportSize + brief
        val alone = hidden(minOf(scroll.value, max(0, height - without)), without, height, fade)
        return if (state.toTell(alone).isEmpty()) emptyList() else state.toTell(alone + hidden(scroll.value, scroll.viewportSize, height, fade))
    }

    private fun hidden(top: Int, room: Int, height: Int, fade: Int): Set<Spot> {
        val bottom = top + room - if (height > top + room) fade else 0
        return spots.filterValues { minOf(it.last, bottom) - maxOf(it.first, top) < (it.last - it.first) * MOST_OF_A_LINE }.keys
    }
}

internal val LocalLines = compositionLocalOf<Lines?> { null }

/** Comes to the top while [field] is typed in, or into view where everything stands under each other. */
@Composable
internal fun Modifier.typedLine(field: TypedField): Modifier {
    val sides = LocalSides.current
    if (sides == null) {
        val lines = LocalLines.current.takeIf { LocalFieldInUse.current.field == field } ?: return this
        return onPlaced { line -> lines.rangeOf(line)?.let { lines.typed = it } }
    }
    return if (sides.typed == field) onPlaced { line -> sides.content?.let { sides.typedTop = it.localPositionOf(line, Offset.Zero).y.toInt() } } else this
}

/** The field itself, for where not all of its line has room. */
@Composable
internal fun Modifier.typedField(field: TypedField): Modifier {
    val lines = LocalLines.current.takeIf { LocalFieldInUse.current.field == field } ?: return this
    return onPlaced { line -> lines.rangeOf(line)?.let { lines.field = it } }
}

/** A phone on its side has width and no height: what the user enters stands left, what is counted and what comes of it right. */
@Composable
internal fun Sideways(state: CalculatorState?, callbacks: CalculatorCallbacks, open: (CalculatorSheet) -> Unit) {
    val low = isLow
    if (low) NoStatusBar()
    val inUse = LocalFieldInUse.current
    val typed = inUse.field.takeIf { isKeyboardOpen }
    val sides = remember { Sides() }
    sides.typed = typed
    sides.isBig = isBigText
    val around = WindowInsets.displayCutout.union(WindowInsets.navigationBars).union(WindowInsets.ime)
    // Not by the bar when it is hidden: another window or a swipe shows it for a moment, and nothing may move then.
    Row(Modifier.fillMaxSize().windowInsetsPadding(if (low) around else around.union(WindowInsets.statusBars)).padding(end = HomeGrid.margin)) {
        Rail(callbacks, typed != null, state, open)
        if (state != null) CompositionLocalProvider(LocalSides provides sides) { Both(state, callbacks, sides, typed, open) }
    }
}

/** While something is typed only the way out stays: the rest would not fit above the keyboard. */
@Composable
private fun Rail(callbacks: CalculatorCallbacks, typing: Boolean, state: CalculatorState?, open: (CalculatorSheet) -> Unit) = Column(Modifier.padding(horizontal = 4.dp)) {
    IconButton(callbacks.onClose) { Icon(Icons.Filled.Close, contentDescription = upstreamString(CoreUiStrings.close)) }
    if (!typing) {
        IconButton({ open(CalculatorSheet.SUM) }, enabled = state?.receipt != null && !state.isLocked) { Icon(Icons.AutoMirrored.Outlined.ReceiptLong, contentDescription = stringResource(R.string.calculator_a11y_sum)) }
        IconButton({ open(CalculatorSheet.SETTINGS) }, enabled = state?.isLocked != true) { Icon(Icons.Outlined.Settings, contentDescription = upstreamString(CoreUiStrings.settings)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Both(state: CalculatorState, callbacks: CalculatorCallbacks, sides: Sides, typed: TypedField?, open: (CalculatorSheet) -> Unit) {
    val veryLow = isVeryLow
    val lineHeight = if (veryLow) 48.dp else 52.dp
    val hidden = if (typed == null) sides.hidden.filterValues { it }.keys else Spot.entries.toSet() - typed.spots(state)
    val told = state.toTell(hidden)
    // Once it stands under the field it stays there until another one is typed in, or it would jump while a number is typed.
    var under by remember(typed) { mutableStateOf(false) }
    val brief: @Composable () -> Unit = { Restrained { InBrief(state, told, Modifier.padding(start = HomeGrid.tilePadding)) } }
    sides.under = if (under && told.isNotEmpty()) ({ Restrained { InBrief(state, told, Modifier.padding(bottom = 4.dp)) } }) else null
    val entries = rememberScrollState()
    val counts = rememberScrollState()
    val space = with(LocalDensity.current) { 4.dp.roundToPx() }
    LaunchedEffect(typed, sides.typedTop) { if (typed != null) (if (typed == TypedField.GLUCOSE) counts else entries).scrollTo(sides.typedTop - space) }
    val ime = WindowInsets.ime
    val imeTarget = WindowInsets.imeAnimationTarget
    val bars = WindowInsets.navigationBars
    // A side without a place is not composed at all: Compose crashes when something in it has changed before it gets one again.
    Layout(contents = listOf(
        {
            if (typed != TypedField.GLUCOSE) Pane(entries, sides, typed != null && typed != TypedField.GLUCOSE) {
                EnterCard(state, callbacks, lineHeight)
                OptionTiles(state, if (veryLow) 48.dp else 56.dp, open)
            }
        },
        { if (typed == null || typed == TypedField.GLUCOSE) Pane(counts, sides, typed == TypedField.GLUCOSE) { CountsCard(state, callbacks, lineHeight.coerceAtMost(48.dp)) } },
        { Box { if (!under && told.isNotEmpty()) brief() } },
        { Box(Modifier.fading(rememberScrollState())) { Restrained { NoticeLine(state.notices, state.decimals, state.suggestedHighlighted, if (typed != null || veryLow) 24.dp else 36.dp, fits = true) } } },
        {
            RestrainedDose(typed != null, state.recordOnly) { DoseButton(state, { callbacks.onDose(state) }, Modifier.padding(top = 4.dp, bottom = if (veryLow) 4.dp else 8.dp), lowDoseHeight) }
        }
    ), Modifier.fillMaxSize().locked(state.isLocked)) { (entriesPane, countsPane, briefs, notices, doses), constraints ->
        val gap = (if (veryLow) 8.dp else 12.dp).roundToPx()
        val width = max(0, constraints.maxWidth - gap) / 2
        val height = constraints.maxHeight
        fun side(most: Int) = Constraints(minWidth = width, maxWidth = width, maxHeight = max(0, most))
        val dose = doses.single().measure(side(height))
        val notice = notices.single().measure(side(height - dose.height))
        val room = height - dose.height - notice.height
        // While the keyboard is on its way, by where it will stand.
        val taken = bars.getBottom(this)
        val settled = height + max(ime.getBottom(this), taken) - max(imeTarget.getBottom(this), taken)
        val wanted = briefs.single().maxIntrinsicHeight(width)
        if (typed != null && !under && wanted > settled - dose.height - max(notice.height, NOTICE_LINES.roundToPx())) under = true
        val brief = briefs.single().measure(side(if (typed != null) room else room / 2))
        val whole = Constraints.fixed(width, height)
        val left = if (typed == TypedField.GLUCOSE) countsPane.single().measure(whole) else entriesPane.single().measure(whole)
        val right = if (typed == null) countsPane.single().measure(Constraints.fixed(width, max(0, room - brief.height))) else null
        layout(constraints.maxWidth, height) {
            left.placeRelative(0, 0)
            right?.placeRelative(width + gap, 0)
            brief.placeRelative(width + gap, room - brief.height)
            notice.placeRelative(width + gap, room)
            dose.placeRelative(width + gap, height - dose.height)
        }
    }
}

/** What can be seen of the dose's causes in the line that is typed. The field looks the same when its glucose does not count. */
private fun TypedField.spots(state: CalculatorState): Set<Spot> = when (this) {
    TypedField.CORRECTION, TypedField.DOSE -> setOf(Spot.CORRECTION)
    TypedField.GLUCOSE                     -> if (state.glucoseLine.units != null && !state.glucoseLine.on) emptySet() else setOf(Spot.GLUCOSE)
    TypedField.PERCENTAGE                  -> setOf(Spot.PERCENTAGE)
    TypedField.CARBS, TypedField.CARB_TIME -> emptySet()
}

@Composable
private fun Pane(scroll: ScrollState, sides: Sides, typed: Boolean, content: @Composable () -> Unit) = Column(
    Modifier.semantics { isTraversalGroup = true }.fading(scroll, above = !typed).clearFocusOnTap(LocalFocusManager.current).onPlaced { if (typed) sides.content = it }.padding(vertical = 4.dp),
    Arrangement.spacedBy(if (isVeryLow) 4.dp else 8.dp)
) { content() }

/** What stands above the dose grows less with the text, so that it never pushes the dose out. */
@Composable
internal fun Restrained(isRestrained: Boolean = true, content: @Composable () -> Unit) {
    val density = LocalDensity.current
    CompositionLocalProvider(LocalDensity provides if (isRestrained) Density(density.density, minOf(density.fontScale, if (isVeryLow) 1.15f else 1.3f)) else density, content)
}

/** Higher, it would push the warnings out from under the edge of the screen. */
@Composable
internal fun RestrainedDose(besideKeyboard: Boolean, record: Boolean, dose: @Composable () -> Unit) = Restrained(besideKeyboard && (isVeryLow || record), dose)

/** Scrolls, and shows at either end that it goes on. */
@Composable
internal fun Modifier.fading(scroll: ScrollState, above: Boolean = true, page: Color = MaterialTheme.colorScheme.surface): Modifier {
    return fillMaxWidth().clipToBounds().drawWithContent {
        drawContent()
        val fade = minOf(20.dp.toPx(), size.height)
        val some = 4.dp.toPx()
        if (scroll.maxValue - scroll.value > some) drawRect(Brush.verticalGradient(0f to page.copy(alpha = 0f), 0.8f to page, startY = size.height - fade, endY = size.height), Offset(0f, size.height - fade))
        if (above && scroll.value > some) drawRect(Brush.verticalGradient(0.2f to page, 1f to page.copy(alpha = 0f), startY = 0f, endY = fade / 2), Offset.Zero, Size(size.width, fade / 2))
    }.verticalScroll(scroll)
}

/** Two lines. */
private val NOTICE_LINES = 44.dp
private const val MOST_OF_A_LINE = 0.75f
