package app.aaps.plus.home

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.plus.home.graph.GraphChoices
import app.aaps.plus.home.graph.LaneKind
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction.StaticAction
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
class HomeActionsTest {

    @get:Rule val compose = createComposeRule()

    private val used = mutableListOf<EntryTarget>()
    private val opened = mutableListOf<HomeDestination>()
    private var state by mutableStateOf(exampleHome)
    private var sheet by mutableStateOf<String?>(null)
    private var graph by mutableStateOf(GraphChoices())

    private fun show(state: HomeState, fontScale: Float = 1f, sheet: String? = null) {
        this.state = state
        this.sheet = sheet
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme {
                    HomeContent(
                        state = this.state,
                        callbacks = HomeCallbacks({}, {}, {}, { this.sheet = "more" }, opened::add, used::add),
                        sheets = { use ->
                            when (this.sheet) {
                                "more"      -> MoreSheet(this.state, emptyList(), use, onCustomize = {}, onDismiss = { this.sheet = null })
                                "customize" -> CustomizeSheet(this.state, { this.state = this.state.withBar(it) }, graph, { graph = it }, onDismiss = {})
                            }
                        }
                    ) {}
                }
            }
        }
    }

    private fun HomeState.withBar(bar: List<String>) = copy(actions = HomeActions(actions.entries, bar))

    private val disconnected = exampleHome.copy(conditions = exampleHome.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP))

    @Test
    fun `an action opens the same from more and from the bar`() {
        show(exampleHome.withBar(listOf("temp_basal")))
        compose.onNodeWithContentDescription("Temporary basal").performClick()
        compose.onNodeWithText("More").performClick()
        compose.onNodeWithText("Temporary basal").performScrollTo().performClick()
        val tempBasal = EntryTarget.Launch(StaticAction(ElementType.TEMP_BASAL))
        assertThat(used).containsExactly(tempBasal, tempBasal)
    }

    @Test
    fun `an action that is off says why and offers the remedy, from the bar`() {
        show(disconnected.withBar(listOf("temp_basal")))
        compose.onNodeWithContentDescription("Temporary basal").performClick()
        assertSaysWhyAndReconnects()
    }

    @Test
    fun `an action that is off says why and offers the remedy, from more`() {
        show(disconnected, sheet = "more")
        compose.onNodeWithText("Temporary basal").performScrollTo().performClick()
        assertSaysWhyAndReconnects()
    }

    private fun assertSaysWhyAndReconnects() {
        compose.onNodeWithText("Temporary basal needs a connected pump").assertIsDisplayed()
        assertThat(used).isEmpty()
        compose.onNodeWithText("Reconnect").performClick()
        compose.waitForIdle()
        assertThat(opened).containsExactly(HomeDestination.LOOP_MODE)
    }

    @Test
    fun `the bar judges a tap by what is true now, not by what was true when it was drawn`() {
        show(disconnected.withBar(listOf("temp_basal")))
        state = exampleHome.withBar(listOf("temp_basal"))
        compose.onNodeWithContentDescription("Temporary basal").performClick()
        assertThat(used).containsExactly(EntryTarget.Launch(StaticAction(ElementType.TEMP_BASAL)))

        used.clear()
        state = disconnected.withBar(listOf("temp_basal"))
        compose.onNodeWithContentDescription("Temporary basal").performClick()
        assertSaysWhyAndReconnects()
    }

    @Test
    fun `more judges a tap by what is true now, not by what was true when it opened`() {
        show(exampleHome, sheet = "more")
        compose.onNodeWithText("Temporary basal").performScrollTo()
        state = disconnected
        compose.onNodeWithText("Temporary basal").performClick()
        assertSaysWhyAndReconnects()
    }

    @Test
    fun `customize adds, moves and removes at once`() {
        show(exampleHome, sheet = "customize")
        compose.onNode(hasText("Note") and isToggleable()).performScrollTo().performClick()
        assertThat(state.actions.bar.map { it.key }).containsExactly("bolus_wizard", "note").inOrder()
        compose.onNodeWithContentDescription("Move Note earlier").performScrollTo().performClick()
        assertThat(state.actions.bar.map { it.key }).containsExactly("note", "bolus_wizard").inOrder()
        compose.onNode(hasContentDescription("Calculator") and isToggleable()).performScrollTo().performClick()
        assertThat(state.actions.bar.map { it.key }).containsExactly("note")
    }

    @Test
    fun `at 200 percent text a graph is added, moved and removed without scrolling past the actions`() {
        show(exampleHome, fontScale = 2f, sheet = "customize")
        compose.onNodeWithText("Graph").performClick()
        compose.onNode(hasText("Other forecasts") and isToggleable()).assertIsDisplayed().performClick()
        assertThat(graph.otherForecasts).isTrue()
        compose.onNode(hasText("Sensitivity") and isToggleable()).performScrollTo().performClick()
        assertThat(graph.lanes).containsExactly(LaneKind.IOB, LaneKind.SENSITIVITY).inOrder()
        compose.onNodeWithContentDescription("Move Sensitivity up").performScrollTo().performClick()
        assertThat(graph.lanes).containsExactly(LaneKind.SENSITIVITY, LaneKind.IOB).inOrder()
        compose.onNode(hasContentDescription("Insulin on board") and isToggleable()).performScrollTo().performClick()
        assertThat(graph.lanes).containsExactly(LaneKind.SENSITIVITY)
    }

    @Test
    fun `a full bar takes no fifth action`() {
        show(exampleHome.withBar(listOf("bolus_wizard", "note", "fill", "carbs")), sheet = "customize")
        compose.onNode(hasText("Exercise") and isToggleable()).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun `insulin in the bar is only logged while the pump is disconnected`() {
        show(disconnected.withBar(listOf("insulin", "carbs", "note")))
        compose.onAllNodesWithContentDescription("Log insulin").onLast().assertIsDisplayed()
    }

    @Test
    fun `parts of insulin on board that are not known are not zero`() {
        var parts by mutableStateOf<InsulinParts?>(InsulinParts(bolus = 1.62, basal = -0.2))
        compose.setContent { MaterialTheme { InsulinPartsList(parts) } }
        compose.onNodeWithText("From basal").assert(hasText("-0.20 U"))
        compose.onNodeWithText("Total").assert(hasText("1.42 U"))
        parts = null
        compose.onNodeWithText("Total").assert(hasText("--"))
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp")
    fun `on a small phone at 200 percent text a full bar and more are on the screen`() {
        show(exampleHome.withBar(listOf("bolus_wizard", "temp_basal", "announcement", "carbs")), fontScale = 2f)
        for (name in listOf("Calculator", "Temporary basal", "Announcement")) compose.onNodeWithContentDescription(name).assertIsDisplayed()
        compose.onNodeWithText("More").assertIsDisplayed()
    }

    /** A text below the edge of the sheet is not there for a screen reader, but its button already is. */
    @Test
    fun `a tile of more has its name on the button itself`() {
        show(disconnected, sheet = "more")
        compose.onNode(hasText("Note") and hasClickAction(), useUnmergedTree = true).assertExists()
        compose.onNode(hasText("Temporary basal") and hasStateDescription("Pump disconnected") and hasClickAction(), useUnmergedTree = true).assertExists()
    }

    @Test
    fun `a screen reader stops once at an action or a graph that is not chosen`() {
        show(exampleHome, sheet = "customize")
        compose.onAllNodes(hasText("Loop mode") or hasContentDescription("Loop mode")).assertCountEquals(1)
        compose.onNodeWithText("Loop mode").assert(hasText("Also on its card") and isToggleable())
        compose.onNodeWithText("Graph").performClick()
        compose.onAllNodes(hasText("Sensitivity") or hasContentDescription("Sensitivity")).assertCountEquals(1)
    }
}
