package app.aaps.plus.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.aaps.core.ui.R as CoreUiR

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
    fun `a reading of unknown age says that its time is wrong and nothing about where it goes`() {
        show(home.copy(glucose = Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = null, hasCgmApp = true), forecast = null))
        compose.onNodeWithContentDescription("Reading with a wrong time. It was 62 mg/dL").assertIsDisplayed()
        compose.onNodeWithText("Wrong time", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Forecast not known").assertIsDisplayed()
    }

    @Test
    fun `values that are not known are not zero`() {
        show(home.copy(insulinOnBoard = null, carbs = Carbs(null, null)))
        compose.onNodeWithContentDescription("Insulin on board not known").assertIsDisplayed()
        compose.onNodeWithContentDescription("Carbs on board not known").assertIsDisplayed()
        compose.onAllNodesWithText("--", useUnmergedTree = true).assertCountEquals(2)
    }

    @Test
    fun `each dose button opens its own screen`() {
        show(home)
        compose.onNodeWithContentDescription("Insulin").performClick()
        compose.onNodeWithContentDescription("Carbs").performClick()
        compose.onNodeWithText("Calculator").performClick()
        assertThat(opened).containsExactly(HomeDestination.INSULIN, HomeDestination.CARBS).inOrder()
        assertThat(used).containsExactly(EntryTarget.Launch(QuickLaunchAction.Wizard))
    }

    @Test
    fun `insulin is only logged while the pump is disconnected`() {
        show(home.copy(conditions = home.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP)))
        compose.onNodeWithContentDescription("Log insulin").performClick()
        assertThat(opened).containsExactly(HomeDestination.INSULIN)
    }

    @Test
    fun `the forecast is said with its unit and its time, or as not known`() {
        var forecast by mutableStateOf<Forecast?>(Forecast("93", minutesAhead = 180))
        compose.setContent { MaterialTheme { HomeContent(home.copy(forecast = forecast), HomeCallbacks({}, {}, {}, {}, {}, {})) {} } }
        compose.onNodeWithContentDescription("Forecast 93 mg/dL in 3 h").assertIsDisplayed()
        forecast = null
        compose.onNodeWithContentDescription("Forecast not known").assertIsDisplayed()
    }

    private fun lowMarkHasItsPlace() {
        var fontScale by mutableStateOf(1f)
        var glucose by mutableStateOf("104")
        var forecast by mutableStateOf(Forecast("98", minutesAhead = 180, lowAt = "10:50 PM"))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                val current = Glucose.Current(glucose, GlucoseUnitLabel.MMOL, ageMinutes = 1, GlucoseRange.IN_RANGE, Trend.FALLING, change = "−0.2")
                MaterialTheme { GlucoseHeader(current, forecast, {}, Modifier.padding(horizontal = HomeGrid.margin)) }
            }
        }
        for (scale in listOf(1f, 1.3f, 1.6f, 2f)) for (number in listOf("5.8", "104", "13.8")) for ((value, minutes, time) in listOf(Triple("13.3", 180, "3 h"), Triple("<2.2", 110, "1 h 50 min"))) {
            fontScale = scale
            glucose = number
            forecast = Forecast(value, minutes, lowAt = "10:50 PM")
            compose.onNodeWithContentDescription("Forecast $value mmol/L in $time, low from 10:50 PM").assertIsDisplayed()
            compose.onNode(hasText(" Low 10:50 PM") or hasText(" Low"), useUnmergedTree = true).assertIsDisplayed()
            assertWithMessage("$number, then $value in $time at $scale").that(compose.cutTexts()).isEmpty()
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `a low before the end of the forecast is told on a small phone, and at least as a word where its time has no room`() = lowMarkHasItsPlace()

    @Test
    fun `a low before the end of the forecast is told on a usual phone, and at least as a word where its time has no room`() = lowMarkHasItsPlace()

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

    private val noProfile = home.copy(therapy = normalTherapy.copy(profile = ProfileState.None))

    /** The tile says the same, but never beside the menu. */
    private fun chips(): Int {
        val row = compose.onNodeWithContentDescription("No alerts").fetchSemanticsNode().boundsInRoot
        return compose.onAllNodes(hasContentDescription("No profile, choose one")).fetchSemanticsNodes().count { it.boundsInRoot.center.y in row.top..row.bottom }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `in one column no profile is said at the top until its tile is in sight, and again when it is not, and no tile moves`() {
        var state by mutableStateOf(home)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MaterialTheme { HomeContent(state, HomeCallbacks({}, {}, { alertsOpened++ }, {}, opened::add, used::add)) { Box(Modifier.fillMaxWidth().height(900.dp)) } }
            }
        }
        fun top() = compose.onNodeWithContentDescription("Target", substring = true).getUnclippedBoundsInRoot().top
        val before = top()
        state = noProfile
        compose.waitForIdle()
        assertThat(chips()).isEqualTo(1)
        assertThat(top()).isEqualTo(before)
        compose.onNodeWithContentDescription("No alerts").assertIsDisplayed()

        compose.onNodeWithContentDescription("Supplies", substring = true).performScrollTo()
        compose.waitForIdle()
        assertThat(chips()).isEqualTo(0)

        compose.onNodeWithContentDescription("units of insulin on board", substring = true).performScrollTo()
        compose.waitForIdle()
        assertThat(chips()).isEqualTo(1)
        compose.onAllNodes(hasContentDescription("No profile, choose one"))[0].performClick()
        assertThat(opened).containsExactly(HomeDestination.PROFILES)
    }

    @Test
    fun `in two columns no profile is said by its tile alone`() {
        compose.setContent {
            MaterialTheme { HomeContent(noProfile, HomeCallbacks({}, {}, {}, {}, {}, {})) { Box(Modifier.fillMaxWidth().height(1500.dp)) { Box(Modifier.align(Alignment.BottomStart).size(20.dp).testTag("end")) } } }
        }
        compose.onNodeWithTag("end").performScrollTo()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("No profile, choose one").assertIsNotDisplayed()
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
                    target = Target("140", TargetSource.Temporary(CoreUiR.string.activity, scene = null, minutesLeft = 45)),
                    loop = LoopState(LoopMode.DISCONNECTED, minutesLeft = 150, lastRun = null, suggestion = null),
                    basal = Basal.Zero
                )
            ),
            fontScale = 2f
        )
        compose.onNodeWithContentDescription("1 alert", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Glucose 62", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("12 grams of carbs required", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Pump disconnected, 2 h 30 min left, Basal 0 percent, no insulin").performScrollTo().assertIsFullyDisplayed()
        compose.onNodeWithText("Calculator").assertIsDisplayed()
        compose.onNodeWithText("More").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `the tiles stay where they are when glucose leaves its range or gets old`() {
        var fontScale by mutableStateOf(1f)
        var glucose by mutableStateOf<Glucose>(home.glucose)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme { HomeContent(home.copy(glucose = glucose), HomeCallbacks({}, {}, {}, {}, {}, {})) {} }
            }
        }
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 2f)) {
            val places = listOf(
                Glucose.Current("236", GlucoseUnitLabel.MGDL, ageMinutes = 8, GlucoseRange.IN_RANGE, Trend.RISING, change = "+11"),
                Glucose.Current("236", GlucoseUnitLabel.MGDL, ageMinutes = 8, GlucoseRange.HIGH, Trend.RISING, change = "+11"),
                Glucose.Old("236", GlucoseUnitLabel.MGDL, ageMinutes = 23, hasCgmApp = true),
                Glucose.Old("236", GlucoseUnitLabel.MGDL, ageMinutes = null, hasCgmApp = true)
            ).map { shown ->
                fontScale = scale
                glucose = shown
                compose.waitForIdle()
                compose.onNodeWithContentDescription("Target", substring = true).getUnclippedBoundsInRoot().top.value
            }
            assertWithMessage("at $scale").that(places.distinct()).hasSize(1)
        }
    }

    @Test
    fun `the graph gets the room the tiles leave of the first screen, and leaves the end to its first lane`() {
        compose.setContent {
            MaterialTheme { HomeContent(home, HomeCallbacks({}, {}, {}, {}, {}, {})) { room -> Box(Modifier.fillMaxWidth().height(room.height).testTag("graph")) } }
        }
        val graph = compose.onNodeWithTag("graph").getUnclippedBoundsInRoot()
        val tiles = compose.onNodeWithContentDescription("Supplies", substring = true).getUnclippedBoundsInRoot()
        val calculator = compose.onNodeWithText("Calculator").getUnclippedBoundsInRoot()
        assertThat(graph.top.value).isWithin(1f).of(tiles.bottom.value + 8)
        // A lane is 68 dp high, and the bar has 8 dp over its buttons.
        assertThat((calculator.top - graph.bottom).value).isWithin(1f).of(76f)
    }

    /** assertIsDisplayed is content with a part. */
    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertIsFullyDisplayed() {
        assertIsDisplayed()
        with(fetchSemanticsNode()) { assertThat(boundsInRoot.height).isEqualTo(size.height.toFloat()) }
    }
}
