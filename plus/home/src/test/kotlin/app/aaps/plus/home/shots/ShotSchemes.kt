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
