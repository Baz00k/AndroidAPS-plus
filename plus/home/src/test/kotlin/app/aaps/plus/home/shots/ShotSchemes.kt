package app.aaps.plus.home.shots

import android.annotation.SuppressLint
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import com.google.android.material.color.utilities.DynamicColor
import com.google.android.material.color.utilities.DynamicScheme
import com.google.android.material.color.utilities.Hct
import com.google.android.material.color.utilities.MaterialDynamicColors
import com.google.android.material.color.utilities.SchemeNeutral
import com.google.android.material.color.utilities.SchemeTonalSpot

/** The names are those of `--schemes`. The colors named after a wallpaper are what Android makes of one with that main color. */
@SuppressLint("RestrictedApi")
internal val shotSchemes: Map<String, (dark: Boolean) -> ColorScheme> = mapOf(
    // As in AapsTheme.
    "aaps" to { dark -> if (dark) darkColorScheme(secondaryContainer = Color(0xFF635F6A)) else lightColorScheme() },
    "cool" to { dark -> if (dark) coolDark else coolLight },
    "neutral" to { dark -> SchemeNeutral(Hct.fromInt(0xFF6750A4.toInt()), dark, 0.0).toCompose() },
    "blue" to { dark -> wallpaper(0xFF1B6EF3, dark) },
    "green" to { dark -> wallpaper(0xFF4C8C2B, dark) },
    "red" to { dark -> wallpaper(0xFFC0442B, dark) }
)

/** Tonal spot is the style Android uses until the user chooses another. */
@SuppressLint("RestrictedApi")
private fun wallpaper(color: Long, dark: Boolean): ColorScheme = SchemeTonalSpot(Hct.fromInt(color.toInt()), dark, 0.0).toCompose()

@SuppressLint("RestrictedApi")
private fun DynamicScheme.toCompose(): ColorScheme {
    val roles = MaterialDynamicColors()
    fun color(role: DynamicColor) = Color(role.getArgb(this))
    return lightColorScheme(
        primary = color(roles.primary()),
        onPrimary = color(roles.onPrimary()),
        primaryContainer = color(roles.primaryContainer()),
        onPrimaryContainer = color(roles.onPrimaryContainer()),
        inversePrimary = color(roles.inversePrimary()),
        secondary = color(roles.secondary()),
        onSecondary = color(roles.onSecondary()),
        secondaryContainer = color(roles.secondaryContainer()),
        onSecondaryContainer = color(roles.onSecondaryContainer()),
        tertiary = color(roles.tertiary()),
        onTertiary = color(roles.onTertiary()),
        tertiaryContainer = color(roles.tertiaryContainer()),
        onTertiaryContainer = color(roles.onTertiaryContainer()),
        background = color(roles.background()),
        onBackground = color(roles.onBackground()),
        surface = color(roles.surface()),
        onSurface = color(roles.onSurface()),
        surfaceVariant = color(roles.surfaceVariant()),
        onSurfaceVariant = color(roles.onSurfaceVariant()),
        surfaceTint = color(roles.surfaceTint()),
        inverseSurface = color(roles.inverseSurface()),
        inverseOnSurface = color(roles.inverseOnSurface()),
        error = color(roles.error()),
        onError = color(roles.onError()),
        errorContainer = color(roles.errorContainer()),
        onErrorContainer = color(roles.onErrorContainer()),
        outline = color(roles.outline()),
        outlineVariant = color(roles.outlineVariant()),
        scrim = color(roles.scrim()),
        surfaceBright = color(roles.surfaceBright()),
        surfaceDim = color(roles.surfaceDim()),
        surfaceContainer = color(roles.surfaceContainer()),
        surfaceContainerHigh = color(roles.surfaceContainerHigh()),
        surfaceContainerHighest = color(roles.surfaceContainerHighest()),
        surfaceContainerLow = color(roles.surfaceContainerLow()),
        surfaceContainerLowest = color(roles.surfaceContainerLowest())
    )
}

/** White and cool gray, as Google's own apps look without a wallpaper's colors. */
private val coolLight = lightColorScheme(
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD3E3FD),
    onPrimaryContainer = Color(0xFF0842A0),
    secondary = Color(0xFF00639B),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFC2E7FF),
    onSecondaryContainer = Color(0xFF004A77),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF1F1F1F),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1F1F1F),
    surfaceVariant = Color(0xFFE1E3E1),
    onSurfaceVariant = Color(0xFF444746),
    surfaceTint = Color(0xFF0B57D0),
    outline = Color(0xFF747775),
    outlineVariant = Color(0xFFC4C7C5),
    error = Color(0xFFB3261E),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFF9DEDC),
    onErrorContainer = Color(0xFF8C1D18),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFD3DBE5),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF8FAFD),
    surfaceContainer = Color(0xFFF0F4F9),
    surfaceContainerHigh = Color(0xFFE9EEF6),
    surfaceContainerHighest = Color(0xFFDDE3EA)
)

private val coolDark = darkColorScheme(
    primary = Color(0xFFA8C7FA),
    onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0),
    onPrimaryContainer = Color(0xFFD3E3FD),
    secondary = Color(0xFF7FCFFF),
    onSecondary = Color(0xFF003355),
    secondaryContainer = Color(0xFF004A77),
    onSecondaryContainer = Color(0xFFC2E7FF),
    background = Color(0xFF131314),
    onBackground = Color(0xFFE3E3E3),
    surface = Color(0xFF131314),
    onSurface = Color(0xFFE3E3E3),
    surfaceVariant = Color(0xFF444746),
    onSurfaceVariant = Color(0xFFC4C7C5),
    surfaceTint = Color(0xFFA8C7FA),
    outline = Color(0xFF8E918F),
    outlineVariant = Color(0xFF444746),
    error = Color(0xFFF2B8B5),
    onError = Color(0xFF601410),
    errorContainer = Color(0xFF8C1D18),
    onErrorContainer = Color(0xFFF9DEDC),
    surfaceBright = Color(0xFF37393B),
    surfaceDim = Color(0xFF131314),
    surfaceContainerLowest = Color(0xFF0E0E0E),
    surfaceContainerLow = Color(0xFF1B1B1B),
    surfaceContainer = Color(0xFF1E1F20),
    surfaceContainerHigh = Color(0xFF282A2C),
    surfaceContainerHighest = Color(0xFF333537)
)
