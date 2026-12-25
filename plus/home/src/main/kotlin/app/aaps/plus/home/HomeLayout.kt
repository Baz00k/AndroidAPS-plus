package app.aaps.plus.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp

/** The one grid of home: the glucose, the tiles, the range choice and the bar share its margins and its two equal columns. */
internal object HomeGrid {

    val margin = 16.dp
    val gap = 8.dp
    val tilePadding = 12.dp
    val tileInset: Dp @Composable @ReadOnlyComposable get() = if (isShort) 8.dp else 10.dp

    /** The round mark at the end of a tile. */
    val mark: Dp @Composable @ReadOnlyComposable get() = 28.dp * iconScale

    /** Icons grow with the text, but less. */
    val iconScale: Float @Composable @ReadOnlyComposable get() = 1 + (LocalDensity.current.fontScale - 1).coerceAtLeast(0f) * 0.4f
}

/**
 * Whether the values and the graph stand beside each other in a window of this size without the bars and the camera. It has
 * to be low or very wide: in a tall one of middle width the graph has more room under the values.
 */
internal fun isTwoColumns(width: Dp, height: Dp): Boolean = width >= 580.dp && (height < 480.dp || width >= 840.dp)

/** From this text size on, a tile takes the whole width. */
private const val BIG_TEXT_SCALE = 1.6f

internal val isBigText: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalDensity.current.fontScale >= BIG_TEXT_SCALE

/** On a short screen the space around the values goes to the graph. */
private val isShort: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalWindowInfo.current.containerDpSize.height < 840.dp

/** [size] in sp for text that is large already. It takes only [share] of the text size the user set. */
@Composable
@ReadOnlyComposable
internal fun largeText(size: Int, share: Float): TextUnit = with(LocalDensity.current) { (size * (1 + (fontScale - 1) * share)).dp.toSp() }

/** For names, units and other words on home. */
internal val labelStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.typography.bodyMedium.steady

/** For values. */
internal val figureStyle: TextStyle
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.typography.titleLarge.steady

/** Shares of [labelStyle] for a line that is too long, down to 11 dp, the smallest text of Material at 100 %. */
internal val labelSizes: List<Float>
    @Composable @ReadOnlyComposable
    get() = (11.dp / labelStyle.fontSize.asDp()).coerceAtMost(1f).let { smallest -> List(6) { 1 - (1 - smallest) * it / 5 } }

/**
 * Digits of equal width, so that a value does not move when it changes. The line height follows the size: on its own it
 * would grow less than the text when the user enlarges that, and cut it.
 */
internal val TextStyle.steady: TextStyle get() = copy(fontFeatureSettings = "tnum", lineHeight = (lineHeight.value / fontSize.value).em)

/** The height of a line of a [steady] style. */
internal val TextStyle.lineDp: Dp
    @Composable @ReadOnlyComposable
    get() = fontSize.asDp() * lineHeight.value

internal fun TextStyle.smaller(share: Float): TextStyle = if (share == 1f) this else copy(fontSize = fontSize * share, letterSpacing = 0.sp)

@Composable
@ReadOnlyComposable
internal fun TextUnit.asDp(): Dp = with(LocalDensity.current) { toDp() }

/** The first of [looks] whose [parts] fit [room] side by side with what else it has [aside], or else [otherwise]. */
@Composable
internal fun <T> fitting(looks: List<T>, room: Dp, aside: (T) -> Dp = { 0.dp }, otherwise: T = looks.last(), parts: (T) -> List<Pair<String, TextStyle>>): T {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun width(look: T) = parts(look).sumOf { (text, style) -> measurer.measure(text, style, softWrap = false, maxLines = 1).size.width }
    return looks.firstOrNull { width(it) <= with(density) { (room - aside(it)).roundToPx() } } ?: otherwise
}

/** For the graph. Digits of equal width, so that a value does not move when it changes. */
internal fun homeText(size: TextUnit, weight: FontWeight = FontWeight.Normal) = TextStyle(
    fontSize = size,
    fontWeight = weight,
    lineHeight = 1.15.em,
    lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    fontFeatureSettings = "tnum"
)
