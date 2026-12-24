package app.aaps.plus.home.calculator

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import app.aaps.plus.home.shots.Look
import app.aaps.plus.home.shots.Phone
import app.aaps.plus.home.shots.chosenLooks
import app.aaps.plus.home.shots.insetBars
import app.aaps.plus.home.shots.insetOtherWindows
import app.aaps.plus.home.shots.picture
import app.aaps.plus.home.shots.setDevice
import java.io.File
import java.util.TimeZone
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Draws pictures of the calculator for `plus/home/calc-shots`, as `HomeShots` does of home. Does nothing in a normal test run. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-420dpi")
class CalculatorShots {

    @get:Rule val compose = createEmptyComposeRule()

    @Test
    fun draw() {
        val dir = System.getProperty("shots.dir")
        assumeTrue(dir != null)
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
        val looks = chosenLooks(calculatorVariants.keys, calculatorStates.keys).filter { it.state !in calculatorVariants.getValue(it.variant).skips }
        require(looks.isNotEmpty()) { "The chosen variants cannot show the chosen states." }
        File(dir!!).mkdirs()
        for (look in looks) File(dir, "${look.name}.png").outputStream().use { draw(look).compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun draw(look: Look): Bitmap {
        setDevice(look)
        val state = calculatorStates.getValue(look.state)(look.mmol)
        val variant = calculatorVariants.getValue(look.variant)
        val keyboard = if (state.typing == null) 0.dp else keyboardHeight(look.width, look.height)
        return ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    Phone(look, over = { if (state.typing != null) ShotKeyboard(look.dark, keyboard, Modifier.align(Alignment.BottomCenter)) }) {
                        variant.draw(state, CalculatorCallbacks())
                    }
                }
                activity.window.decorView.insetBars(look.phone, keyboard)
            }
            compose.waitForIdle()
            variant.touch(compose, state)
            compose.waitForIdle()
            compose.insetOtherWindows(look.phone, keyboard)
            compose.picture(keyboard)
        }
    }
}
