package app.aaps.plus.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.RM
import com.google.common.truth.Truth.assertThat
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
class HomeTilesTest {

    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<HomeDestination>()

    private fun show(therapy: Therapy) = compose.setContent {
        MaterialTheme { HomeTiles(exampleHome.copy(therapy = therapy), onAction = {}, onInsulinOnBoard = {}, onOpen = opened::add) }
    }

    private fun card(text: String) = compose.onNode(hasClickAction() and hasContentDescription(text, substring = true))

    @Test
    fun `no state cuts a word or a figure, on a small phone and at large text`() {
        val running = listOf(LoopMode.CLOSED, LoopMode.LOW_SUSPEND, LoopMode.OPEN)
        val loops = LoopMode.entries.map { LoopState(it, minutesLeft = 9 * 60 + 59, lastRun = null, suggestion = null) to Basal.Zero } +
            running.map { LoopState(it, null, LastRun.Late(59), null) to Basal.Rate(10.55, BasalChange.INCREASED) } +
            running.map { LoopState(it, null, LastRun.NotYet, null, pumpReady = false) to Basal.Unknown } +
            listOf(Suggestion.Rate(10.45, 90), Suggestion.EndTemporaryBasal, Suggestion.Other).map { LoopState(LoopMode.OPEN, null, null, it) to Basal.Rate(1.0, change = null) }
        val normal = exampleHome.copy(insulinOnBoard = 12.42)
        val temporary = Target("5.5–6.1", TargetSource.Temporary(CoreUiR.string.eatingsoon, scene = null, TimeLeft(105, 1f)))
        val states = loops.map { (loop, basal) -> normal.copy(therapy = normalTherapy.copy(loop = loop, basal = basal)) } + listOf(
            normal.copy(conditions = normal.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP)),
            normal.copy(automaticBolus = AutomaticBolus.Running(10.4, given = 0.15, complete = false)),
            normal.copy(automaticBolus = AutomaticBolus.StopSent(0.4)),
            normal.copy(automaticBolus = AutomaticBolus.ProgressUnknown(null)),
            normal.copy(carbs = Carbs(onBoard = 108.0, required = 112)),
            normal.copy(therapy = normalTherapy.copy(target = temporary, profile = ProfileState.None)),
            normal.copy(therapy = normalTherapy.copy(target = Target("99–110", TargetSource.Loop), supplies = listOf(Supply(SupplyKind.PUMP_BATTERY, "64%, 13d4h", SupplyLevel.CRITICAL), Supply(SupplyKind.SENSOR_BATTERY, "4%", SupplyLevel.WARNING))))
        )
        var width by mutableStateOf(328.dp)
        var fontScale by mutableStateOf(1f)
        var state by mutableStateOf(normal)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme { Box(Modifier.width(width).verticalScroll(rememberScrollState())) { HomeTiles(state, {}, {}, {}) } }
            }
        }
        val cut = listOf(1f to 328.dp, 1f to 379.dp, 1.3f to 328.dp, 1.3f to 379.dp, 1.5f to 328.dp, 2f to 328.dp).flatMap { (scale, room) ->
            states.flatMap { example ->
                width = room
                fontScale = scale
                state = example
                compose.waitForIdle()
                compose.cutTexts().map { "$it in $room at $scale" }
            }
        }
        assertThat(cut).isEmpty()
    }

    @Test
    fun `an unknown loop says so and is not called closed`() {
        show(unknownTherapy)
        compose.onNodeWithContentDescription("Loop mode not known, Basal not known").assertIsDisplayed()
        compose.onNodeWithContentDescription("Target not known").assertIsDisplayed()
        compose.onNodeWithContentDescription("Profile not known").assertIsDisplayed()
    }

    @Test
    fun `each card opens its own screen`() {
        show(normalTherapy)
        card("Target 105").performClick()
        card("Closed loop").performClick()
        card("Profile Everyday").performClick()
        card("Supplies, Reservoir 148 U").performClick()
        assertThat(opened).containsExactly(HomeDestination.TEMP_TARGETS, HomeDestination.LOOP_MODE, HomeDestination.PROFILES, HomeDestination.SUPPLIES).inOrder()
    }

    @Test
    fun `a screen reader hears what a tap on each tile does`() {
        var state by mutableStateOf(exampleHome)
        compose.setContent { MaterialTheme { HomeTiles(state, {}, {}, {}) } }
        fun action(tile: String) = card(tile).fetchSemanticsNode().config[SemanticsActions.OnClick].label
        assertThat(listOf("insulin on board", "carbs on board", "Target 105", "Closed loop", "Profile Everyday", "Supplies").map(::action))
            .containsExactly("give insulin", "enter carbs", "change the target", "change the loop mode", "change the profile", "see the supplies").inOrder()

        state = exampleHome.copy(
            conditions = exampleHome.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP),
            therapy = normalTherapy.copy(loop = LoopState(LoopMode.OPEN, null, null, Suggestion.EndTemporaryBasal))
        )
        assertThat(listOf("insulin on board", "Suggestion to review").map(::action)).containsExactly("log insulin", "review the suggestion").inOrder()
    }

    @Test
    fun `a suggestion says the change and its duration, and opens its review`() {
        show(normalTherapy.copy(loop = LoopState(LoopMode.OPEN, null, null, Suggestion.Rate(0.45, 30))))
        card("Suggestion to review: 1.00 → 0.45 U/h, 30 min").performClick()
        assertThat(opened).containsExactly(HomeDestination.LOOP_SUGGESTION)
    }

    @Test
    fun `no profile opens the profiles`() {
        show(normalTherapy.copy(profile = ProfileState.None))
        card("No profile, choose one").performClick()
        assertThat(opened).containsExactly(HomeDestination.PROFILES)
    }

    @Test
    fun `a target set by a scene says which, why and how long`() {
        show(normalTherapy.copy(target = Target("140", TargetSource.Temporary(CoreUiR.string.activity, "Sport", TimeLeft(45, 0.5f)))))
        card("Temporary target 140, Activity, set by scene Sport, 45 min left").assertIsDisplayed()
    }

    @Test
    fun `the supplies card names what needs attention`() {
        show(
            normalTherapy.copy(
                supplies = listOf(
                    Supply(SupplyKind.CANNULA, "3d4h", SupplyLevel.CRITICAL, R.string.home_overdue),
                    Supply(SupplyKind.RESERVOIR, "32 U", SupplyLevel.WARNING, R.string.home_running_low)
                )
            )
        )
        card("Supplies, Cannula 3d4h, Overdue, Reservoir 32 U, Low").assertIsDisplayed()
    }

    @Test
    fun `an empty reservoir says so on the card and in the sheet`() {
        val supplies = listOf(Supply(SupplyKind.RESERVOIR, null, SupplyLevel.CRITICAL, empty = true))
        compose.setContent {
            MaterialTheme {
                Column {
                    HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(supplies = supplies)), {}, {}, {})
                    SuppliesList(supplies, { Availability.On }, {})
                }
            }
        }
        card("Supplies, Reservoir empty").assertIsDisplayed()
        compose.onNodeWithText("Reservoir empty").assertIsDisplayed()
    }

    @Test
    fun `a pump that is not ready cannot be filled, and the sheet leads to it`() {
        val conditions = ActionConditions(profileActive = true, runningMode = null, pumpInitialized = false, pumpSuspended = false)
        compose.setContent { MaterialTheme { SuppliesList(normalTherapy.supplies, { availabilityOf(it, conditions) }, opened::add) } }
        compose.onNodeWithText("Fill needs the pump to be ready").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pump, Reservoir").performClick()
        assertThat(opened).containsExactly(HomeDestination.PUMP)
    }

    @Test
    fun `the supplies sheet says how much insulin a cannula has delivered`() {
        val supplies = listOf(Supply(SupplyKind.CANNULA, "2d2h", delivered = "60 U"))
        compose.setContent { MaterialTheme { SuppliesList(supplies, { Availability.On }, {}) } }
        compose.onNodeWithText("60 U delivered since the change").assertIsDisplayed()
    }

    @Test
    fun `the supplies sheet can be closed like every other sheet`() {
        var closed = false
        compose.setContent { MaterialTheme { SuppliesSheet(normalTherapy.supplies, { Availability.On }, {}, onDismiss = { closed = true }) } }
        compose.onNodeWithContentDescription("Close").performClick()
        assertThat(closed).isTrue()
    }
}

/** Texts that lose a part of their first line. */
internal fun ComposeContentTestRule.cutTexts(): List<String> =
    onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes().mapNotNull { node ->
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        layouts.single().takeIf { it.isLineEllipsized(0) || it.getLineRight(0) > node.size.width + 1 }?.layoutInput?.text?.text
    }
