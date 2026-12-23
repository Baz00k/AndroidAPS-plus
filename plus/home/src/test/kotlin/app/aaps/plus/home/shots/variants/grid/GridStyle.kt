package app.aaps.plus.home.shots.variants.grid

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em

/** The one grid of the screen. The glucose, the tiles and a bar of two buttons share its two equal columns. */
internal object GridSize {

    val margin = 16.dp
    val gap = 8.dp
    val tilePadding = 12.dp
    val tileInset: Dp @Composable @ReadOnlyComposable get() = if (isShort) 8.dp else 10.dp

    /** The mark is centered on the line of the value, as far from the end of the tile as from its bottom. */
    val markInset = 10.dp
    val mark: Dp @Composable @ReadOnlyComposable get() = 28.dp * iconScale
    val icon: Dp @Composable @ReadOnlyComposable get() = 24.dp * iconScale

    /** Icons grow with the text, but less. */
    val iconScale: Float @Composable @ReadOnlyComposable get() = 1 + (LocalDensity.current.fontScale - 1).coerceAtLeast(0f) * 0.4f
}

/** Meanings that must not follow the wallpaper. All else is a role of the color scheme. */
internal class ClinicalColors(val low: Color, val high: Color, val warning: Color, val critical: Color, val insulin: Color, val insulinFill: Color, val carbs: Color)

private val Light = ClinicalColors(
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    warning = Color(0xFF9A5B00),
    critical = Color(0xFFB3261E),
    insulin = Color(0xFF3B6EA8),
    insulinFill = Color(0xFFD2E1F2),
    carbs = Color(0xFF8F4E00)
)

private val Dark = ClinicalColors(
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    warning = Color(0xFFFFB95C),
    critical = Color(0xFFFF8A80),
    insulin = Color(0xFF8FB8E8),
    insulinFill = Color(0xFF263E58),
    carbs = Color(0xFFFFB95C)
)

/** AAPS has its own dark mode setting, so the theme is asked, not the system. */
internal val clinicalColors: ClinicalColors
    @Composable @ReadOnlyComposable
    get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Dark else Light

/**
 * Digits of equal width, so that a value does not move when it changes. The line height follows the size: on its own it would
 * grow less than the text when the user enlarges that, and cut it.
 */
internal val TextStyle.steady: TextStyle get() = copy(fontFeatureSettings = "tnum", lineHeight = (lineHeight.value / fontSize.value).em)

/** Of a [steady] style. */
internal val TextStyle.lineDp: Dp
    @Composable @ReadOnlyComposable
    get() = fontSize.asDp() * lineHeight.value

/** On a short screen the space around the values goes to the graph. */
internal val isShort: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalWindowInfo.current.containerDpSize.height < 840.dp

/** From here on a tile takes the whole width. */
internal val isLargeText: Boolean
    @Composable @ReadOnlyComposable
    get() = LocalDensity.current.fontScale >= 1.6f

@Composable
@ReadOnlyComposable
internal fun TextUnit.asDp(): Dp = with(LocalDensity.current) { toDp() }
