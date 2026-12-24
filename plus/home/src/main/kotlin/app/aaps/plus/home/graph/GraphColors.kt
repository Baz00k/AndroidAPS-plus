package app.aaps.plus.home.graph

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

data class GraphColors(
    /** What the graph lies on: the page of home. */
    val page: Color = Color.Unspecified,
    val ink: Color,
    val quietInk: Color,
    val axis: Color,
    val grid: Color,
    val limit: Color,
    val target: Color,
    val glucose: Color,
    val low: Color,
    val high: Color,
    val forecast: Color,
    val insulin: Color,
    val insulinFill: Color,
    val carbs: Color,
    val carbsFill: Color,
    /** For what is not glucose, insulin or carbs. */
    val other: Color,
    val link: Color
)

private val LightGraphColors = GraphColors(
    ink = Color(0xFF1D1B20),
    quietInk = Color(0xFF49454F),
    axis = Color(0xFF79747E),
    grid = Color(0xFFDAD3DF),
    limit = Color(0xFF8C8692),
    target = Color(0xFFD3CADD),
    glucose = Color(0xFF1D1B20),
    low = Color(0xFFB3261E),
    high = Color(0xFFA85200),
    forecast = Color(0xFF6750A4),
    insulin = Color(0xFF0B57B0),
    insulinFill = Color(0xFFA9C8F5),
    carbs = Color(0xFF8F4E00),
    carbsFill = Color(0xFFF2C48F),
    other = Color(0xFF5F5B66),
    link = Color(0xFF6750A4)
)

private val DarkGraphColors = GraphColors(
    ink = Color(0xFFE6E0E9),
    quietInk = Color(0xFFCAC4D0),
    axis = Color(0xFF938F99),
    grid = Color(0xFF35313B),
    limit = Color(0xFF6F6A76),
    target = Color(0xFF3D3747),
    glucose = Color(0xFFF1EBF4),
    low = Color(0xFFFF8A80),
    high = Color(0xFFFFB95C),
    forecast = Color(0xFFC5AFFF),
    insulin = Color(0xFF9CC4FF),
    insulinFill = Color(0xFF2F5C94),
    carbs = Color(0xFFFFB95C),
    carbsFill = Color(0xFF7D5113),
    other = Color(0xFFB9B3C0),
    link = Color(0xFFD0BCFF)
)

/** AAPS has its own dark mode setting, so the theme is asked, not the system. */
val graphColors: GraphColors
    @Composable @ReadOnlyComposable
    get() = MaterialTheme.colorScheme.surface.let { page -> (if (page.luminance() < 0.5f) DarkGraphColors else LightGraphColors).copy(page = page) }
