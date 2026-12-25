package app.aaps.plus.calculator

import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TestTimeSource

/** One calculator can come in while another still goes out. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class OwnWindowTest {

    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val open = mutableStateListOf<Int>()
    private lateinit var view: View

    private fun show(asked: @Composable () -> Unit) = compose.setContent {
        view = LocalView.current
        if (1 in open) asked()
        if (2 in open) asked()
    }

    private fun <T> check(read: () -> T, asked: T) {
        val before = read()
        assertThat(before).isNotEqualTo(asked)
        for (last in listOf(1, 2)) {
            for (now in listOf(listOf(3 - last), listOf(1, 2), listOf(last))) {
                compose.runOnIdle {
                    open.clear()
                    open.addAll(now)
                }
                compose.waitForIdle()
                assertThat(read()).isEqualTo(asked)
            }
            compose.runOnIdle { open.clear() }
            compose.waitForIdle()
            assertThat(read()).isEqualTo(before)
        }
    }

    @Test
    fun `the window is not pushed up until the last calculator is gone`() {
        val window = compose.activity.window
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        show { NoPushingUp() }
        check({ window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_ADJUST }, WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING)
    }

    @Test
    fun `a calculator that outlived its process is known, a turned one is not`() {
        val restoring = StateRestorationTester(compose)
        var process = "one"
        var isFromAnother: Boolean? = null
        restoring.setContent { isFromAnother = isFromAnotherProcess(process) }
        compose.runOnIdle { assertThat(isFromAnother).isFalse() }

        restoring.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertThat(isFromAnother).isFalse() }

        process = "two"
        restoring.emulateSavedInstanceStateRestore()
        compose.runOnIdle { assertThat(isFromAnother).isTrue() }
    }

    @Test
    fun `the confirmation closes by itself after its time, once`() {
        var cancelled = 0
        var given = 0
        val clock = TestTimeSource()
        compose.mainClock.autoAdvance = false
        compose.setContent { Confirmation(listOf(ConfirmationLine(ConfirmationRole.BOLUS, "Bolus: 4.10 U")), clock.markNow() + 2.minutes, onOk = { given++ }, onCancel = { cancelled++ }) }
        compose.mainClock.advanceTimeBy(119_000)
        compose.onNodeWithText("Bolus: 4.10 U").assertIsDisplayed()
        assertThat(cancelled).isEqualTo(0)
        compose.onNodeWithText("OK").performClick()
        assertThat(given).isEqualTo(1)
        compose.mainClock.advanceTimeBy(2_000)
        assertThat(cancelled).isEqualTo(1)
    }

    @Test
    fun `the status bar comes back with the last calculator`() {
        show { NoStatusBar() }
        compose.waitForIdle()
        val bars = WindowCompat.getInsetsController(compose.activity.window, view)
        bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_DEFAULT
        check({ bars.systemBarsBehavior }, WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
    }

    @Test
    @Config(qualifiers = "w400dp-h360dp")
    fun `a low window hides the status bar upright too`() {
        compose.setContent {
            view = LocalView.current
            CalculatorContent(exampleState, CalculatorCallbacks())
        }
        compose.waitForIdle()
        assertThat(WindowCompat.getInsetsController(compose.activity.window, view).systemBarsBehavior).isEqualTo(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE)
    }
}
