package app.aaps.plus.home.shots.variants.open

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Four columns of the content's width. Figures and time ranges take one, a chip two or all four. */
internal object Grid {

    val margin = 16.dp
    val gap = 8.dp

    /** Between groups. The touch targets around chips and ranges add 4 dp to it. */
    val group = 12.dp
    val chip = 40.dp
    val dose = 56.dp
    val touch = 48.dp

    /** Below this width icons beside a text give way. */
    val narrow = 390.dp
}

/** An icon grows with the text beside it, but less. */
@Composable
@ReadOnlyComposable
internal fun growing(size: Dp): Dp = size * (1 + (LocalDensity.current.fontScale - 1) * 0.5f)

/** Digits of equal width, so that a value does not move when it changes. */
internal object Type {

    val value: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleLarge.tabular()
    val text: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyMedium.tabular()
    val strong: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.labelLarge.tabular()

    /** Only in the bar and the graph. */
    val small: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.labelMedium.tabular()

    private fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")
}

/** Colors with a fixed meaning. They stay as they are whatever the wallpaper; all others come from the color scheme. */
internal class ClinicalColors(
    val low: Color,
    val high: Color,
    val warning: Color,
    val warningContainer: Color,
    val onWarningContainer: Color,
    val insulin: Color,
    val insulinFill: Color,
    val carbs: Color,
    val carbsFill: Color
)

private val Light = ClinicalColors(
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    warning = Color(0xFF9A5B00),
    warningContainer = Color(0xFFFFE8C7),
    onWarningContainer = Color(0xFF5C3700),
    insulin = Color(0xFF0B57B0),
    insulinFill = Color(0xFFD3E3FD),
    carbs = Color(0xFF8F4E00),
    carbsFill = Color(0xFFF7E0C4)
)

private val Dark = ClinicalColors(
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    warning = Color(0xFFFFB95C),
    warningContainer = Color(0xFF4F3A14),
    onWarningContainer = Color(0xFFFFDDB0),
    insulin = Color(0xFF9CC4FF),
    insulinFill = Color(0xFF263F60),
    carbs = Color(0xFFE8B27A),
    carbsFill = Color(0xFF553A1B)
)

/** The faintest gray that text may have, in every scheme: `outline` alone stays below 4.5:1 on a tinted surface. */
internal val quietest: Color
    @Composable @ReadOnlyComposable get() = lerp(MaterialTheme.colorScheme.outline, MaterialTheme.colorScheme.onSurfaceVariant, 0.5f)

/** AAPS has its own dark mode setting, so the theme is asked, not the system. */
internal val clinical: ClinicalColors
    @Composable @ReadOnlyComposable get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Dark else Light
