package app.aaps.plus.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Colors that are not a role of the theme. [act] fills only what must be done now, and is solid in the dark theme too;
 * [low] and [high] color only the glucose number and its arrow.
 */
data class HomeColors(
    val old: Color,
    val low: Color,
    val high: Color,
    val act: Color,
    val onAct: Color,
    /** Icons of what needs attention: soon, and now. */
    val warning: Color,
    val critical: Color
)

private val LightHomeColors = HomeColors(
    old = Color(0xFF6F6974),
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    act = Color(0xFFB3261E),
    onAct = Color(0xFFFFFFFF),
    warning = Color(0xFF9A5B00),
    critical = Color(0xFFB3261E)
)

private val DarkHomeColors = HomeColors(
    old = Color(0xFF938F99),
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    act = Color(0xFFCC3A31),
    onAct = Color(0xFFFFFFFF),
    warning = Color(0xFFFFB95C),
    critical = Color(0xFFFFB4AB)
)

/** AAPS has its own dark mode setting, so the theme is asked, not the system. */
val homeColors: HomeColors
    @Composable @ReadOnlyComposable
    get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkHomeColors else LightHomeColors
