package app.aaps.plus.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import com.google.common.truth.Truth.assertThat
import app.aaps.core.ui.R as CoreUiR
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class HomeContentTest {

    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<HomeDestination>()
    private var alertsOpened = 0

    private val used = mutableListOf<EntryTarget>()
    private val home = exampleHome

    private fun show(state: HomeState, fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme { HomeContent(state, HomeCallbacks({}, {}, { alertsOpened++ }, {}, opened::add, used::add)) {} }
        }
    }

    @Test
    fun `a low reading says so in words`() {
        show(home)
        compose.onNodeWithContentDescription("Glucose 62 mg/dL, Low, falling, change −8, 4 min ago").assertIsDisplayed()
    }

    @Test
    fun `an old reading says its age and nothing about where it goes`() {
        show(home.copy(glucose = Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = 23, hasCgmApp = true)))
        compose.onNodeWithContentDescription("Old reading, 23 min ago. It was 62 mg/dL").assertIsDisplayed()
    }

    @Test
    fun `values that are not known are not zero`() {
        show(home.copy(insulinOnBoard = null, carbs = Carbs(null, null)))
        compose.onNodeWithContentDescription("Insulin on board not known", substring = true, useUnmergedTree = true).assertTextIs("--")
        compose.onNodeWithContentDescription("Carbs on board not known", substring = true, useUnmergedTree = true).assertTextIs("--")
    }

    @Test
    fun `each dose button opens its own screen`() {
        show(home)
        compose.onNodeWithText("Insulin", substring = true).performClick()
        compose.onNodeWithText("Carbs", substring = true).performClick()
        compose.onNodeWithText("Calculator").performClick()
        assertThat(opened).containsExactly(HomeDestination.INSULIN, HomeDestination.CARBS).inOrder()
        assertThat(used).containsExactly(EntryTarget.Launch(QuickLaunchAction.Wizard))
    }

    @Test
    fun `insulin is only logged while the pump is disconnected`() {
        show(home.copy(conditions = home.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP)))
        compose.onNodeWithText("Log insulin", substring = true).performClick()
        assertThat(opened).containsExactly(HomeDestination.INSULIN)
    }

    @Test
    fun `without a profile the calculator says why and leads to the profiles`() {
        show(home.copy(conditions = home.conditions.copy(profileActive = false)))
        compose.onNodeWithText("Calculator").performClick()
        compose.onNodeWithText("Calculator needs an active profile").assertIsDisplayed()
        assertThat(used).isEmpty()
        compose.onNodeWithText("Choose profile").performClick()
        compose.waitForIdle()
        assertThat(opened).containsExactly(HomeDestination.PROFILES)
    }

    @Test
    fun `the bell opens the alerts`() {
        show(home.copy(alerts = Alerts(List(2) { Alert(NotificationId.CARBS_REQUIRED, "", AlertUrgency.WARNING) }, toFix = 0)))
        compose.onNodeWithContentDescription("2 alerts", substring = true).performClick()
        assertThat(alertsOpened).isEqualTo(1)
    }

    @Test
    fun `the bell without alerts says so and opens nothing`() {
        show(home)
        compose.onNodeWithContentDescription("No alerts").performClick()
        compose.onNodeWithText("No alerts").assertIsDisplayed()
        assertThat(alertsOpened).isEqualTo(0)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `on a small phone at 200 percent text everything to act on is on the screen`() {
        show(
            home.copy(
                carbs = Carbs(onBoard = 8.0, required = 12),
                alerts = Alerts(listOf(Alert(NotificationId.BOLUS_DELIVERY_FAILED, "Bolus failed", AlertUrgency.URGENT)), toFix = 0),
                therapy = normalTherapy.copy(
                    target = Target("140", TargetSource.Temporary(CoreUiR.string.activity, scene = null, TimeLeft(45, 0.5f))),
                    loop = LoopState(LoopMode.DISCONNECTED, minutesLeft = 150, lastRun = null, suggestion = null),
                    basal = Basal.Zero
                )
            ),
            fontScale = 2f
        )
        compose.onNodeWithContentDescription("1 alert", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Glucose 62", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("12 grams of carbs required", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pump disconnected, 2 h 30 min left, Basal 0 percent, no insulin").assertIsFullyDisplayed()
        compose.onNodeWithText("Calculator").assertIsDisplayed()
        compose.onNodeWithText("More").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `the cards stay where they are when glucose leaves its range`() {
        var fontScale by mutableStateOf(1f)
        var glucose by mutableStateOf<Glucose>(home.glucose)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme { HomeContent(home.copy(glucose = glucose), HomeCallbacks({}, {}, {}, {}, {}, {})) {} }
            }
        }
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
            val places = listOf(GlucoseRange.IN_RANGE, GlucoseRange.HIGH).map { range ->
                fontScale = scale
                glucose = Glucose.Current("236", GlucoseUnitLabel.MGDL, ageMinutes = 8, range, Trend.RISING, change = "+11")
                compose.waitForIdle()
                compose.onNodeWithContentDescription("Target", substring = true).getUnclippedBoundsInRoot().top.value
            }
            // A line of text is as high as whole pixels, here of 1 dp.
            assertWithMessage("at $scale").that(places[1]).isWithin(1f).of(places[0])
        }
    }

    @Test
    fun `the graph gets the room the cards leave of the first screen, and leaves the end to its first lane`() {
        compose.setContent {
            MaterialTheme { HomeContent(home, HomeCallbacks({}, {}, {}, {}, {}, {})) { room -> Box(Modifier.fillMaxWidth().height(room).testTag("graph")) } }
        }
        val graph = compose.onNodeWithTag("graph").getUnclippedBoundsInRoot()
        val cards = compose.onNodeWithContentDescription("Supplies", substring = true).getUnclippedBoundsInRoot()
        val calculator = compose.onNodeWithText("Calculator").getUnclippedBoundsInRoot()
        assertThat(graph.top.value).isWithin(1f).of(cards.bottom.value)
        // A lane is 68 dp high, and the bar has 8 dp over its buttons.
        assertThat((calculator.top - graph.bottom).value).isWithin(1f).of(76f)
    }

    /** assertIsDisplayed is content with a part. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertIsFullyDisplayed() {
        assertIsDisplayed()
        with(fetchSemanticsNode()) { assertThat(boundsInRoot.height).isEqualTo(size.height.toFloat()) }
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertTextIs(text: String) =
        assertThat(fetchSemanticsNode().config.getOrNull(SemanticsProperties.Text)?.joinToString("")).isEqualTo(text)
}
