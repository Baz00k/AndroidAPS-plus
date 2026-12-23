package app.aaps.plus.home

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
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
        val scene = RunningScene("A scene with a long name", minutesLeft = 105)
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

        for (name in listOf("Open navigation", "End scene", "12 alerts")) {
            val button = node(name).assertIsDisplayed().getUnclippedBoundsInRoot()
            assertThat((button.right - button.left).value).isAtLeast(40f)
            assertThat(button.right).isAtMost(360.dp)
            node(name).performClick()
        }
        assertThat(happened).containsExactly("menu", "scene", "alerts").inOrder()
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
}
