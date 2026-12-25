package app.aaps.plus.calculator

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

/** No tap that was meant for something else says OK. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class DialogsTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val clock = TestTimeSource()
    private var said = 0
    private var cancelled = 0

    private fun ask(vararg lines: String = arrayOf("Bolus: 4.10 U"), fontScale: Float = 1f) {
        // A dialog takes the scale from the device, not from what is around it.
        RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            MaterialTheme {
                Confirmation(lines.map { ConfirmationLine(ConfirmationRole.BOLUS, it) }, clock.markNow() + 2.minutes, Color.Blue, onOk = { said++ }, onCancel = { cancelled++ }, clock)
            }
        }
        compose.waitForIdle()
    }

    /** What the window tells when something comes over it or goes. */
    private fun focus(has: Boolean) = compose.runOnUiThread {
        ReflectionHelpers.callInstanceMethod<Unit>(ShadowDialog.getLatestDialog().window!!.decorView.viewTreeObserver, "dispatchOnWindowFocusChange", ClassParameter.from(Boolean::class.javaPrimitiveType, has))
    }

    private fun button(text: String) = compose.onNodeWithText(text)
    private fun touch(text: String) = button(text).performTouchInput { click() }
    private fun pass(ms: Int) {
        clock += ms.milliseconds
    }

    @Test
    fun `OK counts once its window has had the focus for long enough, however it is pressed`() {
        ask()
        focus(false)
        pass(5_000)
        touch("OK")
        focus(true)
        pass(699)
        touch("OK")
        // As TalkBack and a key do.
        button("OK").performSemanticsAction(SemanticsActions.OnClick)
        assertThat(said).isEqualTo(0)
        button("Bolus: 4.10 U").assertIsDisplayed()

        pass(1)
        touch("OK")
        assertThat(said).isEqualTo(1)
    }

    @Test
    fun `a focus that was lost for no more than a moment starts the time anew`() {
        ask()
        focus(true)
        pass(10_000)
        focus(false)
        focus(true)
        pass(699)
        touch("OK")
        assertThat(said).isEqualTo(0)
        pass(1)
        touch("OK")
        assertThat(said).isEqualTo(1)
    }

    @Test
    fun `cancel counts at once`() {
        ask()
        focus(true)
        touch("Cancel")
        assertThat(cancelled).isEqualTo(1)
        assertThat(said).isEqualTo(0)
    }

    @Test
    fun `back is cancel`() {
        ask()
        focus(true)
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        compose.waitForIdle()
        assertThat(cancelled).isEqualTo(1)
    }

    @Test
    fun `a screen reader finds the title as a heading`() {
        ask()
        compose.onNode(isHeading()).assertIsDisplayed()
    }

    @Test
    fun `it closes by itself after its time`() {
        compose.mainClock.autoAdvance = false
        ask()
        compose.mainClock.advanceTimeBy(119_000)
        assertThat(cancelled).isEqualTo(0)
        compose.mainClock.advanceTimeBy(2_000)
        assertThat(cancelled).isEqualTo(1)
    }

    @Test
    fun `what is told is not closed unread either`() {
        compose.setContent { MaterialTheme { Told("Nothing was given", { said++ }, clock) } }
        compose.waitForIdle()
        focus(true)
        pass(699)
        touch("OK")
        compose.runOnUiThread { ShadowDialog.getLatestDialog().onBackPressed() }
        assertThat(said).isEqualTo(0)
        pass(1)
        touch("OK")
        assertThat(said).isEqualTo(1)
    }

    private fun assertAllCanBeRead() {
        val lines = arrayOf("Bolus: 4.00 U (110%)", "Carbs: 72 g", "Bolus constraint applied", "Bolus will be recorded only (not delivered by pump)", "Extended carbs: 18 g", "Time: 12:40", "Notes: a long meal with friends, eaten slowly")
        ask(*lines, fontScale = 2f)
        for (shown in listOf("OK", "Cancel")) button(shown).assertIsDisplayed()
        val text = compose.onNode(hasScrollAction())
        val room = text.fetchSemanticsNode().boundsInRoot.height
        assertThat(room).isAtLeast(with(compose.density) { 2 * 40f * density })
        val scroll = { text.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange] }
        assertThat(scroll().maxValue()).isGreaterThan(0f)
        repeat(10) { text.performTouchInput { swipeUp() } }
        compose.waitForIdle()
        assertThat(scroll().value()).isEqualTo(scroll().maxValue())
        for (shown in listOf("OK", "Cancel")) button(shown).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-xhdpi")
    fun `sideways with large text all lines can be reached, beside OK and Cancel`() = assertAllCanBeRead()

    @Test
    @Config(qualifiers = "w320dp-h480dp-port-xhdpi")
    fun `on a small phone too`() = assertAllCanBeRead()
}
