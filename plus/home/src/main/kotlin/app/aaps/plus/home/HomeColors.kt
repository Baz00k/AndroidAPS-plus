package app.aaps.plus.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Colors of home that are not a role of the theme. [act] fills only what must be done now; [low] and [high] color only
 * the glucose number and its arrow.
 */
data class HomeColors(
    val page: Color,
    val card: Color,
    val cardEdge: Color,
    val old: Color,
    val low: Color,
    val high: Color,
    val insulin: Color,
    val onInsulin: Color,
    /** A bolus that runs: what was given, and what is left. */
    val given: Color,
    val toGive: Color,
    val carbs: Color,
    val onCarbs: Color,
    val act: Color,
    val onAct: Color,
    /** Icons of what needs attention: soon, and now. */
    val warning: Color,
    val critical: Color
)

private val LightHomeColors = HomeColors(
    page = Color(0xFFF3EDF7),
    card = Color(0xFFFFFFFF),
    cardEdge = Color(0xFFDAD3DF),
    old = Color(0xFF6F6974),
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    insulin = Color(0xFFDCE8FB),
    onInsulin = Color(0xFF0B4A94),
    given = Color(0xFF0B57B0),
    toGive = Color(0xFFA9C8F5),
    carbs = Color(0xFFF3E7DA),
    onCarbs = Color(0xFF7A4200),
    act = Color(0xFFB3261E),
    onAct = Color(0xFFFFFFFF),
    warning = Color(0xFF9A5B00),
    critical = Color(0xFFB3261E)
)

private val DarkHomeColors = HomeColors(
    page = Color(0xFF141218),
    card = Color(0xFF2B2930),
    cardEdge = Color(0xFF3D3943),
    old = Color(0xFF938F99),
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    insulin = Color(0xFF203A5C),
    onInsulin = Color(0xFFB9D5FF),
    given = Color(0xFF9CC4FF),
    toGive = Color(0xFF2F5C94),
    carbs = Color(0xFF42382C),
    onCarbs = Color(0xFFFFCB8A),
    act = Color(0xFFCC3A31),
    onAct = Color(0xFFFFFFFF),
    warning = Color(0xFFFFB95C),
    critical = Color(0xFFFFB4AB)
)

/** AAPS has its own dark mode setting, so the theme is asked, not the system. */
val homeColors: HomeColors
    @Composable @ReadOnlyComposable
    get() = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) DarkHomeColors else LightHomeColors
