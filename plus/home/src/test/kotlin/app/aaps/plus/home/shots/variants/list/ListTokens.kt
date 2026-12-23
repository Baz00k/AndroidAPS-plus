package app.aaps.plus.home.shots.variants.list

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The grid of the screen. Everything starts at [MARGIN] and ends at it; text in a row starts at [ROW_PADDING] further in. */
internal val MARGIN = 16.dp
internal val ROW_PADDING = 16.dp
internal val ICON = 24.dp
internal val ICON_GAP = 12.dp

/** Between the rows of the group and between the time ranges. */
internal val INNER_GAP = 2.dp
internal val DOSE_ROW = 56.dp
internal val STATE_ROW = 48.dp

/** The colors that keep their meaning in every scheme. All others are roles of the scheme. */
internal class ClinicalColors(val low: Color, val high: Color, val warning: Color, val insulin: Color, val insulinFill: Color)

private val Light = ClinicalColors(
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    warning = Color(0xFF9A5B00),
    insulin = Color(0xFF0B57B0),
    insulinFill = Color(0xFFC9DDF8)
)

private val Dark = ClinicalColors(
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    warning = Color(0xFFFFB95C),
    insulin = Color(0xFF9CC4FF),
    insulinFill = Color(0xFF274872)
)

internal val clinicalColors: ClinicalColors
    @Composable @ReadOnlyComposable
    get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) Dark else Light

/** The three text styles beside the glucose number. */
internal val valueText: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleLarge.steady()
internal val labelText: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyLarge.steady().copy(letterSpacing = 0.sp)
internal val quietText: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyMedium.steady()

/** Digits of equal width, so that a value does not move when it changes. */
private fun TextStyle.steady() = copy(fontFeatureSettings = "tnum")
