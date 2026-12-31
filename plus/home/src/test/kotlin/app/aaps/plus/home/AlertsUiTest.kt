package app.aaps.plus.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.icons.Pump
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w360dp-h740dp")
class AlertsUiTest {

    @get:Rule val compose = createComposeRule()

    private val happened = mutableListOf<String>()

    private fun node(text: String) = compose.onNodeWithContentDescription(text, substring = true)

    @Test
    fun `a long urgent alert at 200 percent text beside a scene leaves all three usable and moves nothing`() {
        val scene = RunningScene("A scene with a long name", startedAt = 0, minutesLeft = 105)
        var state by mutableStateOf(exampleHome.copy(scene = scene))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                MaterialTheme { HomeContent(state, HomeCallbacks({ happened += "menu" }, { happened += "scene" }, { happened += "alerts" }, {}, {}, {})) {} }
            }
        }
        val places = listOf("Glucose 62", "Closed loop", "Supplies")
        val before = places.map { node(it).getUnclippedBoundsInRoot() }
        state = state.copy(alerts = Alerts(List(12) { Alert(NotificationId.PUMP_ERROR, "The pump did not confirm the delivery of the last bolus. ".repeat(4), AlertUrgency.URGENT) }, toFix = 1))
        compose.waitForIdle()
        assertThat(places.map { node(it).getUnclippedBoundsInRoot() }).isEqualTo(before)

        for (name in listOf("Open navigation", "Change or end scene", "12 alerts")) {
            val button = node(name).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertThat((button.right - button.left).value).isAtLeast(40f)
            assertThat(button.right).isAtMost(360.dp)
            node(name).performClick()
        }
        assertThat(happened).containsExactly("menu", "scene", "alerts").inOrder()
    }

    private val stopped = exampleHome.copy(
        glucose = Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = 40, hasCgmApp = false),
        therapy = normalTherapy.copy(loop = normalTherapy.loop.copy(mode = LoopMode.SUSPENDED_BY_PUMP), supplies = listOf(Supply(SupplyKind.RESERVOIR, null, SupplyLevel.CRITICAL, empty = true)))
    )
    private var overlay by mutableStateOf(0.dp)

    private fun showAlert(id: NotificationId, fontScale: Float = 1f) = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme {
                HomeContent(
                    stopped.copy(alerts = Alerts(listOf(Alert(id, URGENT_TEXT, AlertUrgency.URGENT)), toFix = 0)),
                    HomeCallbacks({}, {}, {}, {}, {}, {}),
                    overlay = { Box(Modifier.fillMaxWidth().height(overlay)) }
                ) { Box(Modifier.fillMaxWidth().height(1200.dp).testTag("graph")) }
            }
        }
    }

    private fun assertSpelledOut(spelledOut: Boolean) = compose.onAllNodesWithText(URGENT_TEXT, useUnmergedTree = true).assertCountEquals(if (spelledOut) 1 else 0)

    private fun scrollBy(distance: Dp) {
        compose.onNode(hasScrollAction()).performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, with(compose.density) { distance.toPx() }) }
        compose.waitForIdle()
    }

    @Test
    fun `an urgent alert is written out as soon as its tile scrolls out of sight, and no longer when it is back`() {
        showAlert(NotificationId.PUMP_SUSPENDED)
        assertSpelledOut(false)
        val loop = node("Pump suspended").getUnclippedBoundsInRoot()
        val top = node("insulin on board").getUnclippedBoundsInRoot().top
        scrollBy(loop.top - top - 2.dp)
        assertSpelledOut(false)
        scrollBy(6.dp)
        assertSpelledOut(true)
        scrollBy(-loop.bottom)
        assertSpelledOut(false)
    }

    @Test
    fun `each tile counts by its own place`() {
        showAlert(NotificationId.EQUIL_ALARM_INSULIN)
        val top = node("insulin on board").getUnclippedBoundsInRoot().top
        // The loop is gone then, the supplies under it are not.
        scrollBy(node("Pump suspended").getUnclippedBoundsInRoot().bottom - top)
        assertSpelledOut(false)
        scrollBy(20.dp)
        assertSpelledOut(true)
    }

    @Test
    @Config(qualifiers = "w411dp-h440dp")
    fun `in split screen an alert about glucose is written out when the glucose scrolls away`() {
        showAlert(NotificationId.BG_READINGS_MISSED)
        assertSpelledOut(false)
        scrollBy(40.dp)
        assertSpelledOut(true)
        scrollBy((-40).dp)
        assertSpelledOut(false)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `a tile under the end of the screen or under a banner is out of sight`() {
        showAlert(NotificationId.PUMP_SUSPENDED)
        assertSpelledOut(false)
        overlay = 400.dp
        compose.waitForIdle()
        assertSpelledOut(true)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `at 200 percent text an alert is written out until its tile is scrolled to`() {
        showAlert(NotificationId.EQUIL_ALARM_INSULIN, fontScale = 2f)
        assertSpelledOut(true)
        node("Supplies").performScrollTo()
        compose.waitForIdle()
        assertSpelledOut(false)
    }

    @Test
    fun `with something to fix and no alert the bell says so and opens the sheet`() {
        compose.setContent {
            MaterialTheme { HomeContent(exampleHome.copy(alerts = Alerts(emptyList(), toFix = 1)), HomeCallbacks({}, {}, { happened += "alerts" }, {}, {}, {})) {} }
        }
        compose.onNodeWithContentDescription("No alerts, 1 thing to fix").performClick()
        assertThat(happened).containsExactly("alerts")
    }

    private fun showList(notifications: List<AapsNotification>, toFix: List<ToFix> = emptyList()) {
        val dates = mock<DateUtil> { on { timeString(any<Long>()) } doReturn "15:11" }
        compose.setContent {
            CompositionLocalProvider(LocalDateUtil provides dates) {
                MaterialTheme { Column { AlertsList(notifications, toFix, { happened += "dismiss ${it.instanceKey}" }, { happened += "opened ${it.instanceKey}" }, { happened += "leave" }) } }
            }
        }
    }

    @Test
    fun `of two cards with the same id only the one dismissed goes`() {
        fun message(key: Int) = AapsNotification(NotificationId.AUTOMATION_MESSAGE, key, "Message $key", NotificationLevel.IMPORTANT, date = 0)
        showList(listOf(message(10_001), message(10_002)))
        compose.onAllNodesWithText("Dismiss")[1].performClick()
        assertThat(happened).containsExactly("dismiss 10002")
    }

    @Test
    fun `an alert with an action runs it, and cannot be dismissed without it`() {
        val snooze = NotificationAction(CoreUiStrings.snooze) { happened += "snooze" }
        showList(listOf(AapsNotification(NotificationId.NS_ALARM, 7, "High", NotificationLevel.URGENT, actions = listOf(snooze))))
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        compose.onNodeWithText("Snooze").performClick()
        assertThat(happened).containsExactly("snooze", "opened 7", "dismiss 7").inOrder()
    }

    @Test
    fun `what is to fix cannot be dismissed, only opened`() {
        showList(emptyList(), listOf(ToFix("Virtual pump", "Not ready", Pump) { happened += "pump" }))
        compose.onNodeWithText("Dismiss").assertDoesNotExist()
        compose.onNodeWithText("Open").performClick()
        assertThat(happened).containsExactly("leave", "pump").inOrder()
    }

    private companion object {

        const val URGENT_TEXT = "Something is wrong"
    }
}
