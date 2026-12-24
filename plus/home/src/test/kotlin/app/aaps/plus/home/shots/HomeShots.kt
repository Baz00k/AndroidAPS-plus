package app.aaps.plus.home.shots

import android.graphics.Bitmap
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.StringKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.compose.AapsTheme
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalPreferences
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Draws pictures of home for `plus/home/shots`, which passes the choices as system properties. Does nothing in a normal test run. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class HomeShots {

    @get:Rule val compose = createEmptyComposeRule()

    private class Look(val variant: String, val state: String, val dark: Boolean, val mmol: Boolean, val scale: Float, val size: String, val scheme: String) {

        /** Leaves out what is as usual. */
        val name = listOfNotNull(
            variant, state, "dark".takeIf { dark }, "mmol".takeIf { mmol }, "x$scale".takeIf { scale != 1f }, size.takeIf { it != USUAL_SIZE }, scheme.takeIf { it != "aaps" }
        ).joinToString("_")
    }

    @Test
    fun draw() {
        val dir = System.getProperty("shots.dir")
        assumeTrue(dir != null)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val variants = choice("variants", "current", homeVariants.keys)
        val states = choice("states", "all", shotStates.keys)
        val themes = choice("themes", "light", setOf("light", "dark"))
        val units = choice("units", "mgdl", setOf("mgdl", "mmol"))
        val schemes = choice("schemes", "aaps", shotSchemes.keys)
        val range = GraphRange.of(option("range", "6").toInt())
        val looks = variants.flatMap { variant -> states.flatMap { state -> themes.flatMap { theme -> units.flatMap { unit ->
            option("scales", "1").split(",").flatMap { scale -> option("sizes", USUAL_SIZE).split(",").flatMap { size ->
                schemes.map { Look(variant, state, theme == "dark", unit == "mmol", scale.toFloat(), size, it) }
            } }
        } } } }
        File(dir!!).mkdirs()
        for (look in looks) File(dir, "${look.name}.png").outputStream().use { draw(look, range).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(look: Look, range: GraphRange): Bitmap {
        val (width, height) = look.size.split("x")
        RuntimeEnvironment.setQualifiers("w${width}dp-h${height}dp-${if (look.dark) "night" else "notnight"}-420dpi")
        // Set on the device and not on LocalDensity: from Android 14 on large text grows less than small text.
        RuntimeEnvironment.setFontScale(look.scale)
        val shot = shotStates.getValue(look.state)(look.mmol)
        val graph = ShotGraph(shot.graph, GraphWindow(range).apply(shot.view), look.mmol)
        return ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { Phone(look) { homeVariants.getValue(look.variant)(shot.home, HomeCallbacks({}, {}, {}, {}, {}, {}), graph) } }
                activity.window.decorView.insetBars()
            }
            compose.waitForIdle()
            if (graph.awaited) awaitGraph(graph)
            compose.onRoot().captureToImage().asAndroidBitmap()
        }
    }

    /** A changed height makes the graph anew, so the first picture need not be the last one. */
    private fun awaitGraph(graph: ShotGraph) {
        compose.waitUntil(10_000) { graph.pictures > 0 }
        do {
            val before = graph.pictures
            Thread.sleep(25)
            compose.waitForIdle()
        } while (graph.pictures != before)
    }

    private fun View.insetBars() {
        val density = resources.displayMetrics.density
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (STATUS_BAR.value * density).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (NAVIGATION_BAR.value * density).toInt()))
            .build()
        ViewCompat.setOnApplyWindowInsetsListener(this) { _, _ -> insets }
        ViewCompat.dispatchApplyWindowInsets(this, insets)
    }

    @Composable
    private fun Phone(look: Look, screen: @Composable () -> Unit) {
        val preferences = mock<Preferences> { on { observe(StringKey.GeneralDarkMode) } doReturn MutableStateFlow(if (look.dark) "dark" else "light") }
        CompositionLocalProvider(LocalPreferences provides preferences, LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil(look.mmol)) {
            AapsTheme {
                val textStyle = LocalTextStyle.current
                MaterialTheme(colorScheme = shotSchemes.getValue(look.scheme)(look.dark), typography = MaterialTheme.typography) {
                    CompositionLocalProvider(LocalTextStyle provides textStyle) {
                        Box(Modifier.fillMaxSize()) {
                            screen()
                            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density)) { SystemBars(if (look.dark) Color.White else Color(0xFF1B1B1B)) }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SystemBars(color: Color) = Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(STATUS_BAR).padding(horizontal = 28.dp), Arrangement.SpaceBetween, Alignment.CenterVertically) {
            Text(if (option("clock", "24") == "12") "3:11" else "15:11", color = color, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                for (icon in listOf(Icons.Filled.SignalCellularAlt, Icons.Filled.Wifi, Icons.Filled.BatteryFull)) Icon(icon, null, Modifier.size(17.dp), tint = color)
            }
        }
        Canvas(Modifier.align(Alignment.BottomCenter).offset(y = (-10).dp).size(108.dp, 4.dp)) { drawRoundRect(color, cornerRadius = CornerRadius(size.height / 2)) }
    }

    private val dateUtil = mock<DateUtil> {
        on { now() } doReturn SHOT_NOW
        on { timeString(any()) } doAnswer { SimpleDateFormat(if (option("clock", "24") == "12") "hh:mm a" else "HH:mm", Locale.US).format(Date(it.arguments[0] as Long)) }
    }

    private fun profileUtil(mmol: Boolean) = mock<ProfileUtil> {
        on { units } doReturn if (mmol) GlucoseUnit.MMOL else GlucoseUnit.MGDL
        on { fromMgdlToStringInUnits(anyOrNull(), any()) } doAnswer { inUnit(it.arguments[0] as Double, mmol) }
    }

    private fun option(name: String, usual: String): String = System.getProperty("shots.$name") ?: usual

    private fun choice(name: String, usual: String, known: Set<String>): List<String> {
        val chosen = option(name, usual)
        if (chosen == "all") return known.toList()
        return chosen.split(",").onEach { require(it in known) { "Unknown $name: $it. Known: ${known.joinToString(", ")}" } }
    }

    private companion object {

        const val USUAL_SIZE = "412x915"

        // As on the emulator the present home was checked on.
        val STATUS_BAR = 52.dp
        val NAVIGATION_BAR = 24.dp
    }
}
