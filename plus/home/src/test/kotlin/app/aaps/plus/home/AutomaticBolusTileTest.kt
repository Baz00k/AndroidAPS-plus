package app.aaps.plus.home

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.interfaces.notifications.NotificationId
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class AutomaticBolusTileTest {

    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<HomeDestination>()
    private val used = mutableListOf<EntryTarget>()
    private var alertsOpened = 0
    private var stops = 0
    private var bolus by mutableStateOf<AutomaticBolus?>(null)
    private var alerts by mutableStateOf(Alerts(emptyList(), toFix = 0))
    private var fontScale by mutableStateOf(1f)

    private fun showHome() = compose.setContent {
        CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
            MaterialTheme {
                val home = exampleHome.copy(insulinOnBoard = 12.42, automaticBolus = bolus, alerts = alerts)
                HomeContent(home, HomeCallbacks({}, {}, { alertsOpened++ }, {}, opened::add, used::add)) {}
            }
        }
    }

    private fun showDetails() = compose.setContent { MaterialTheme { Column { InsulinDetails(InsulinParts(bolus = 1.5, basal = -0.1), bolus, onStop = { stops++ }) } } }

    @Test
    fun `the tile says that a bolus runs, leads to Stop and still opens the insulin screen`() {
        bolus = AutomaticBolus.Running(0.4, given = 0.15, complete = false)
        showHome()
        compose.onNodeWithContentDescription("Automatic bolus 0.40 U. 0.15 of 0.40 units given. Details and stop").performClick()
        assertThat(used).containsExactly(EntryTarget.InsulinOnBoard)
        assertThat(opened).isEmpty()
        compose.onNodeWithContentDescription("12.42 units of insulin on board").performClick()
        assertThat(opened).containsExactly(HomeDestination.INSULIN)
    }

    @Test
    fun `a bolus of nothing has no share to draw`() {
        bolus = AutomaticBolus.Running(0.0, given = 0.0, complete = false)
        showDetails()
        compose.onNodeWithContentDescription("0.00 of 0.00 units given").assertIsDisplayed()
        assertThat(bolus!!.share).isNull()
    }

    @Test
    fun `the details are a button only while a bolus runs`() {
        showHome()
        fun tapEnd() = compose.onNodeWithContentDescription("12.42 units of insulin on board").performTouchInput { click(centerRight - Offset(20f, 0f)) }
        for (idle in listOf(null, AutomaticBolus.Ended(0.4, recorded = 0.4))) {
            opened.clear()
            bolus = idle
            tapEnd()
            assertThat(opened).containsExactly(HomeDestination.INSULIN)
            assertThat(used).isEmpty()
        }

        opened.clear()
        bolus = AutomaticBolus.Running(0.4, given = 0.15, complete = false)
        tapEnd()
        assertThat(used).containsExactly(EntryTarget.InsulinOnBoard)
        assertThat(opened).isEmpty()
        compose.onNodeWithContentDescription("Details and stop", substring = true).assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `an urgent alert during a bolus at 200 percent text leaves both usable and moves nothing`() {
        fontScale = 2f
        bolus = AutomaticBolus.Running(0.4, given = 0.15, complete = false)
        showHome()
        fun card() = compose.onNodeWithContentDescription("Details and stop", substring = true)
        val before = card().getUnclippedBoundsInRoot()
        alerts = Alerts(listOf(Alert(NotificationId.PUMP_ERROR, "The pump did not confirm the delivery of the last bolus.", AlertUrgency.URGENT)), toFix = 0)
        assertThat(card().getUnclippedBoundsInRoot()).isEqualTo(before)
        card().assertIsDisplayed().performClick()
        assertThat(used).containsExactly(EntryTarget.InsulinOnBoard)
        compose.onNodeWithContentDescription("The pump did not confirm", substring = true).assertIsDisplayed().performClick()
        assertThat(alertsOpened).isEqualTo(1)
    }

    @Test
    fun `the end of a bolus is told in the details it was seen in, and not in ones opened later`() {
        bolus = AutomaticBolus.Ended(0.4, recorded = 0.2)
        showDetails()
        compose.onNodeWithText("Automatic bolus ended").assertDoesNotExist()
        compose.onNodeWithText("From boluses").assertIsDisplayed()

        bolus = AutomaticBolus.Running(0.4, given = 0.15, complete = false)
        compose.onNodeWithText("From boluses").assertIsDisplayed()
        bolus = AutomaticBolus.Ended(0.4, recorded = 0.2)
        compose.onNodeWithText("Automatic bolus ended").assertIsDisplayed()
        compose.onNodeWithText("From boluses").assertIsDisplayed()
    }

    @Test
    fun `a bolus moves nothing at any text size`() {
        showHome()
        for (scale in listOf(1f, 1.3f, 1.6f, 2f)) {
            bolus = null
            fontScale = scale
            fun cards() = compose.onNodeWithContentDescription("Supplies", substring = true).getUnclippedBoundsInRoot()
            val before = cards()
            for (state in listOf(AutomaticBolus.Waiting(0.4), AutomaticBolus.Running(0.4, 0.15, false), AutomaticBolus.StopSent(0.4), AutomaticBolus.ProgressUnknown(null))) {
                bolus = state
                assertThat(cards()).isEqualTo(before)
            }
        }
    }

    @Test
    fun `Stop is one tap in the details, and can be tapped before the pump has started`() {
        bolus = AutomaticBolus.Waiting(0.4)
        showDetails()
        compose.onNodeWithContentDescription("Stop bolus", useUnmergedTree = true).performClick()
        bolus = AutomaticBolus.ProgressUnknown(0.4)
        compose.onNodeWithContentDescription("Stop bolus", useUnmergedTree = true).performClick()
        assertThat(stops).isEqualTo(2)
    }

    @Test
    fun `a stop that was sent does not claim that the bolus stopped`() {
        bolus = AutomaticBolus.StopSent(0.4)
        showDetails()
        compose.onNodeWithContentDescription("Stop sent").assertIsNotEnabled()
        compose.onNodeWithText("-- of 0.40 U").assertIsDisplayed()
        compose.onNodeWithText("Stop sent, not confirmed. The pump may still be giving insulin.", substring = true).assertIsDisplayed()

        bolus = AutomaticBolus.StopSent(0.4, again = true)
        compose.onNodeWithText("Stop sent, not confirmed.", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop bolus again", useUnmergedTree = true).performClick()
        assertThat(stops).isEqualTo(1)

        bolus = AutomaticBolus.Ended(0.4, recorded = 0.2)
        compose.onNodeWithText("AAPS recorded 0.20 of 0.40 U.").assertIsDisplayed()
        bolus = AutomaticBolus.Ended(0.4, recorded = null)
        compose.onNodeWithText("AAPS cannot tell yet how much it gave. Check the pump before you give more insulin.").assertIsDisplayed()
        compose.onNodeWithContentDescription("Stop", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a screen reader reads both buttons of the insulin tile before the carbs`() {
        bolus = AutomaticBolus.Running(0.4, given = 0.15, complete = false)
        showHome()
        val buttons = listOf("12.42 units of insulin on board", "Automatic bolus 0.40 U").map { compose.onNodeWithContentDescription(it, substring = true).fetchSemanticsNode().parent }
        assertThat(buttons[0]?.id).isEqualTo(buttons[1]?.id)
        assertThat(buttons[0]?.config?.getOrNull(SemanticsProperties.IsTraversalGroup)).isTrue()
    }
}
