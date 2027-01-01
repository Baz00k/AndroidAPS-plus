package app.aaps.plus.home

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w800dp-h360dp-land")
class TwoColumnsTest {

    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<HomeDestination>()
    private lateinit var view: View
    private val tiles = listOf("insulin on board", "carbs on board", "Target", "Closed loop", "Profile", "Supplies")

    private fun show(state: HomeState, fontScale: Float = 1f) = compose.setContent {
        view = LocalView.current
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme { HomeContent(state, HomeCallbacks({}, {}, {}, {}, opened::add, {})) { Box(Modifier.fillMaxWidth().height(it.height).testTag("graph")) } }
        }
    }

    private fun place(text: String): DpRect = compose.onNodeWithContentDescription(text, substring = true).getUnclippedBoundsInRoot()

    @Test
    fun `on its side every value of upright is in sight beside the graph, with the bar under it`() {
        show(exampleHome)
        val graph = compose.onNodeWithTag("graph").getUnclippedBoundsInRoot()
        for (value in tiles + "Glucose 62" + "Forecast") {
            assertThat(place(value).right).isLessThan(graph.left)
            assertThat(place(value).bottom).isAtMost(360.dp)
        }
        val calculator = compose.onNodeWithText("Calculator").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertThat(calculator.top).isAtLeast(graph.bottom)
        assertThat(calculator.left).isAtLeast(graph.left)
    }

    @Test
    fun `a reading of unknown age says so beside the graph too`() {
        show(exampleHome.copy(glucose = Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = null, hasCgmApp = true), forecast = null))
        compose.onNodeWithContentDescription("Reading with a wrong time. It was 62 mg/dL").assertIsDisplayed()
        compose.onNodeWithText("Wrong time", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `a double tap on the calculator beside the graph opens it once`() {
        val home = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry.createUnsafe(this)
        }
        home.lifecycle.currentState = Lifecycle.State.RESUMED
        val used = mutableListOf<EntryTarget>()
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides home) {
                val use = onlyInFront<EntryTarget>({ it == EntryTarget.Launch(QuickLaunchAction.Wizard) }) {
                    used += it
                    // As when the calculator comes in over home.
                    home.lifecycle.currentState = Lifecycle.State.STARTED
                }
                MaterialTheme { HomeContent(exampleHome, HomeCallbacks({}, {}, {}, {}, opened::add, use)) { Box(Modifier.fillMaxWidth().height(it.height).testTag("graph")) } }
            }
        }
        repeat(2) { compose.onNodeWithText("Calculator").performClick() }
        assertThat(used).containsExactly(EntryTarget.Launch(QuickLaunchAction.Wizard))
    }

    @Test
    @Config(qualifiers = "w915dp-h412dp-land")
    fun `nothing lies under the camera or three buttons at the sides`() {
        show(exampleHome)
        fun px(dp: Int) = (dp * view.resources.displayMetrics.density).toInt()
        compose.runOnUiThread {
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(px(52), 0, 0, 0))
                .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, px(48), 0))
                .build()
            ViewCompat.dispatchApplyWindowInsets(view, insets)
        }
        compose.waitForIdle()
        for (value in tiles + "Glucose 62" + "Open navigation") assertThat(place(value).left).isAtLeast(52.dp)
        for (button in listOf("Calculator", "More")) assertThat(compose.onNodeWithText(button).getUnclippedBoundsInRoot().right).isAtMost((915 - 48).dp)
    }

    private val stopped = exampleHome.copy(
        scene = RunningScene("Sport", startedAt = 0, minutesLeft = 30),
        therapy = normalTherapy.copy(loop = LoopState(LoopMode.DISCONNECTED, minutesLeft = 150, lastRun = null, suggestion = null), basal = Basal.Zero)
    )

    /** The tile says the same, but never beside the menu. */
    private fun inTopRow(text: String): Boolean {
        val row = place("alert").let { it.top..it.bottom }
        return compose.onAllNodes(hasContentDescription(text, substring = true)).fetchSemanticsNodes()
            .any { with(compose.density) { it.boundsInRoot.center.y.toDp() } in row }
    }

    @Test
    fun `a stopped loop is said at the top while its tile is out of sight, before a scene`() {
        show(stopped, fontScale = 2f)
        assertThat(inTopRow("Pump disconnected, 2 h 30 min left")).isTrue()
        assertThat(inTopRow("Change or end scene Sport")).isFalse()
        compose.onAllNodes(hasContentDescription("Pump disconnected", substring = true))[0].performClick()
        assertThat(opened).containsExactly(HomeDestination.LOOP_MODE)

        compose.onNodeWithContentDescription("Supplies", substring = true).performScrollTo()
        compose.waitForIdle()
        assertThat(inTopRow("Pump disconnected")).isFalse()
        assertThat(inTopRow("Change or end scene Sport")).isTrue()
    }

    @Test
    fun `a loop that runs is not said at the top`() {
        show(exampleHome, fontScale = 2f)
        assertThat(inTopRow("Closed loop")).isFalse()
    }

    @Test
    fun `at 200 percent text what is urgent is on the screen without scrolling`() {
        val alert = Alert(NotificationId.PUMP_ERROR, "The pump did not confirm the delivery of the last bolus.", AlertUrgency.URGENT)
        show(stopped.copy(alerts = Alerts(listOf(alert), toFix = 0), carbs = Carbs(onBoard = 8.0, required = 12)), fontScale = 2f)
        for (urgent in listOf("Glucose 62", "The pump did not confirm", "12 grams of carbs required")) {
            compose.onNodeWithContentDescription(urgent, substring = true).assertIsDisplayed()
            assertThat(place(urgent).bottom).isAtMost(360.dp)
        }
        assertThat(inTopRow("Pump disconnected")).isTrue()
        compose.onNodeWithText("Calculator").assertIsDisplayed()
        compose.onNodeWithText("More").assertIsDisplayed()
    }
}
