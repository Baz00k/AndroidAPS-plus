package app.aaps.plus.home.shots

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.core.app.ActivityScenario
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.TimeZone

/** Draws pictures of home for `plus/home/shots`, which passes the choices as system properties. Does nothing in a normal test run. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class HomeShots {

    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun draw() {
        val dir = System.getProperty("shots.dir")
        assumeTrue(dir != null)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val range = GraphRange.of(option("range", "6").toInt())
        val looks = chosenLooks(homeVariants.keys, shotStates.keys)
        File(dir!!).mkdirs()
        for (look in looks) File(dir, "${look.name}.png").outputStream().use { draw(look, range).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(look: Look, range: GraphRange): Bitmap {
        setDevice(look)
        val shot = shotStates.getValue(look.state)(look.mmol)
        val graph = ShotGraph(shot.graph, GraphWindow(range), look.mmol)
        return ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent { Phone(look) { homeVariants.getValue(look.variant)(shot.home, HomeCallbacks({}, {}, {}, {}, {}, {}), graph) } }
                activity.window.decorView.insetBars(look.phone)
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
}
