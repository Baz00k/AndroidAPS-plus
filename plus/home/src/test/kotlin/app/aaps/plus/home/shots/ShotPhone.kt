package app.aaps.plus.home.shots

import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.SignalCellularAlt
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.LocalProfileUtil
import kotlinx.coroutines.flow.MutableStateFlow
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** What one picture shows, by the names of the options. */
internal class Look(val variant: String, val state: String, val dark: Boolean, val mmol: Boolean, val scale: Float, val size: String, val scheme: String) {

    val width = size.substringBefore("x").toInt()
    val height = size.substringAfter("x").toInt()

    /** Leaves out what is as usual. */
    val name = listOfNotNull(
        variant, state, "dark".takeIf { dark }, "mmol".takeIf { mmol }, "x$scale".takeIf { scale != 1f }, size.takeIf { it != USUAL_SIZE }, scheme.takeIf { it != "aaps" }
    ).joinToString("_")
}

/** Every combination of the lists the user chose. */
internal fun chosenLooks(variants: Set<String>, states: Set<String>): List<Look> {
    val chosenStates = choice("states", "all", states)
    val themes = choice("themes", "light", setOf("light", "dark"))
    val units = choice("units", "mgdl", setOf("mgdl", "mmol"))
    val schemes = choice("schemes", "aaps", shotSchemes.keys)
    return choice("variants", "current", variants).flatMap { variant -> chosenStates.flatMap { state -> themes.flatMap { theme -> units.flatMap { unit ->
        option("scales", "1").split(",").flatMap { scale -> option("sizes", USUAL_SIZE).split(",").flatMap { size ->
            schemes.map { Look(variant, state, theme == "dark", unit == "mmol", scale.toFloat(), size, it) }
        } }
    } } } }
}

/** Makes the device look as [look] says. Call it before the activity starts. */
internal fun setDevice(look: Look) {
    RuntimeEnvironment.setQualifiers("w${look.width}dp-h${look.height}dp-${if (look.dark) "night" else "notnight"}-420dpi")
    // Set on the device and not on LocalDensity: from Android 14 on large text grows less than small text.
    RuntimeEnvironment.setFontScale(look.scale)
}

/** Gives a window the bars of the phone, and a keyboard of the height [keyboard] when there is one. */
internal fun View.insetBars(keyboard: Dp = 0.dp) {
    val density = resources.displayMetrics.density
    val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (STATUS_BAR.value * density).toInt(), 0, 0))
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (NAVIGATION_BAR.value * density).toInt()))
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, (keyboard.value * density).toInt()))
        .setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0.dp)
        .build()
    ViewCompat.setOnApplyWindowInsetsListener(this) { _, _ -> insets }
    ViewCompat.dispatchApplyWindowInsets(this, insets)
}

/** The theme and what upstream's screens ask for, with [screen] under [over] and the system bars. */
@Composable
internal fun Phone(look: Look, over: @Composable BoxScope.() -> Unit = {}, screen: @Composable () -> Unit) {
    val preferences = remember { mock<Preferences> { on { observe(StringKey.GeneralDarkMode) } doReturn MutableStateFlow(if (look.dark) "dark" else "light") } }
    val dateUtil = remember { dateUtil() }
    val profileUtil = remember { profileUtil(look.mmol) }
    CompositionLocalProvider(LocalPreferences provides preferences, LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil) {
        AapsTheme {
            val textStyle = LocalTextStyle.current
            MaterialTheme(colorScheme = shotSchemes.getValue(look.scheme)(look.dark), typography = MaterialTheme.typography) {
                CompositionLocalProvider(LocalTextStyle provides textStyle) {
                    Box(Modifier.fillMaxSize()) {
                        screen()
                        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density)) {
                            over()
                            SystemBars(if (look.dark) Color.White else Color(0xFF1B1B1B))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun SystemBars(color: Color) = Box(Modifier.fillMaxSize()) {
    Row(Modifier.fillMaxWidth().height(STATUS_BAR).padding(horizontal = 28.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
        Text(if (option("clock", "24") == "12") "3:11" else "15:11", color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (icon in listOf(Icons.Filled.SignalCellularAlt, Icons.Filled.Wifi, Icons.Filled.BatteryFull)) Icon(icon, null, Modifier.size(17.dp), tint = color)
        }
    }
    Canvas(Modifier.align(Alignment.BottomCenter).offset(y = (-10).dp).size(108.dp, 4.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(size.height / 2)) }
}

private fun dateUtil() = mock<DateUtil> {
    on { now() } doReturn SHOT_NOW
    on { timeString(any()) } doAnswer { SimpleDateFormat(if (option("clock", "24") == "12") "hh:mm a" else "HH:mm", Locale.US).format(Date(it.arguments[0] as Long)) }
}

internal fun profileUtil(mmol: Boolean) = mock<ProfileUtil> {
    on { units } doReturn if (mmol) GlucoseUnit.MMOL else GlucoseUnit.MGDL
    on { fromMgdlToStringInUnits(anyOrNull(), any()) } doAnswer { inUnit(it.arguments[0] as Double, mmol) }
    on { fromMgdlToUnits(any(), any()) } doAnswer { (it.arguments[0] as Double) * if (mmol) Constants.MGDL_TO_MMOLL else 1.0 }
}

internal fun option(name: String, usual: String): String = System.getProperty("shots.$name") ?: usual

internal fun choice(name: String, usual: String, known: Set<String>): List<String> {
    val chosen = option(name, usual)
    if (chosen == "all") return known.toList()
    return chosen.split(",").onEach { require(it in known) { "Unknown $name: $it. Known: ${known.joinToString(", ")}" } }
}

internal const val USUAL_SIZE = "412x915"

// As on the emulator the present home was checked on.
internal val STATUS_BAR = 52.dp
internal val NAVIGATION_BAR = 24.dp
