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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import app.aaps.core.data.model.RM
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
            listOf(LoopState(LoopMode.CLOSED, null, null, null, smb = Smb.NOT_ALLOWED) to Basal.Rate(10.55, BasalChange.INCREASED)) +
            listOf(Suggestion.Rate(10.45, 90), Suggestion.EndTemporaryBasal, Suggestion.Other).map { LoopState(LoopMode.OPEN, null, null, it) to Basal.Rate(1.0, change = null) }
        val normal = exampleHome.copy(insulinOnBoard = 12.42)
        val temporary = Target("5.5–6.1", TargetSource.Temporary(CoreUiR.string.eatingsoon, scene = null, minutesLeft = 105))
        val states = loops.map { (loop, basal) -> normal.copy(therapy = normalTherapy.copy(loop = loop, basal = basal)) } + listOf(
            normal.copy(conditions = normal.conditions.copy(runningMode = RM.Mode.DISCONNECTED_PUMP)),
            normal.copy(automaticBolus = AutomaticBolus.Running(10.4, given = 0.15, complete = false)),
            normal.copy(automaticBolus = AutomaticBolus.StopSent(0.4)),
            normal.copy(automaticBolus = AutomaticBolus.ProgressUnknown(null)),
            normal.copy(carbs = Carbs(onBoard = 108.0, required = 112)),
            normal.copy(carbs = Carbs(onBoard = 108.0, required = null, later = 120)),
            normal.copy(carbs = Carbs(onBoard = null, required = null, later = 120)),
            normal.copy(therapy = normalTherapy.copy(target = temporary, profile = ProfileState.None)),
            normal.copy(therapy = normalTherapy.copy(target = temporary.copy(source = TargetSource.Temporary(CoreUiR.string.custom, scene = "Sport", minutesLeft = 105)))),
            normal.copy(therapy = normalTherapy.copy(target = Target("99–110", TargetSource.Loop), supplies = listOf(Supply(SupplyKind.PUMP_BATTERY, "64%", SupplyLevel.CRITICAL, age = "13d4h"), Supply(SupplyKind.SENSOR_BATTERY, "4%", SupplyLevel.WARNING)))),
            normal.copy(therapy = normalTherapy.copy(supplies = listOf(Supply(SupplyKind.PUMP_BATTERY, level = SupplyLevel.CRITICAL, age = "13d4h"), Supply(SupplyKind.CANNULA, level = SupplyLevel.WARNING, age = "3d4h"))))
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
        var scene by mutableStateOf<String?>("Sport")
        compose.setContent {
            val target = Target("140", TargetSource.Temporary(CoreUiR.string.custom, scene, minutesLeft = 45))
            MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(target = target)), {}, {}, {}) }
        }
        card("Temporary target 140, set by scene Sport, 45 min left").assertIsDisplayed()
        shows("Scene target")
        hides("Custom")
        scene = null
        card("Temporary target 140, Custom, 45 min left").assertIsDisplayed()
        shows("Custom target")
    }

    @Test
    fun `while a scene runs the target and the profile say and open the scene`() {
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(scene = RunningScene("Sport", startedAt = 0, minutesLeft = 30)), {}, {}, opened::add) } }
        for (tile in listOf("Target 105", "Profile Everyday")) {
            assertThat(card(tile).fetchSemanticsNode().config[SemanticsActions.OnClick].label).isEqualTo("change the scene")
            card(tile).performClick()
        }
        assertThat(opened).containsExactly(HomeDestination.RUNNING_SCENE, HomeDestination.RUNNING_SCENE)
    }

    @Test
    fun `the supplies card names what needs attention`() {
        show(
            normalTherapy.copy(
                supplies = listOf(
                    Supply(SupplyKind.CANNULA, level = SupplyLevel.CRITICAL, note = R.string.home_overdue, age = "3d4h"),
                    Supply(SupplyKind.RESERVOIR, "32 U", SupplyLevel.WARNING, R.string.home_running_low)
                )
            )
        )
        card("Supplies, Cannula 3d4h, Overdue, Reservoir 32 U, Low").assertIsDisplayed()
    }

    private fun shows(text: String) = compose.onNodeWithText(text, useUnmergedTree = true).assertIsDisplayed()

    private fun hides(text: String) = compose.onNodeWithText(text, useUnmergedTree = true, substring = true).assertDoesNotExist()

    @Test
    fun `on the supplies tile an age says old, and a battery shows its charge alone`() {
        var supplies by mutableStateOf(emptyList<Supply>())
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(supplies = supplies)), {}, {}, {}) } }
        for (kind in listOf(SupplyKind.CANNULA, SupplyKind.SENSOR, SupplyKind.INSULIN)) {
            supplies = listOf(Supply(kind, level = SupplyLevel.WARNING, age = "2d2h"))
            shows("2d2h")
            shows(" old")
        }
        supplies = listOf(Supply(SupplyKind.PUMP_BATTERY, "50%", SupplyLevel.WARNING, age = "9d"))
        shows("50%")
        hides("9d")
        hides(" old")
        card("Pump battery 50%, 9d").assertIsDisplayed()
        supplies = listOf(Supply(SupplyKind.RESERVOIR, "50 U", SupplyLevel.WARNING))
        shows("50")
        hides(" old")
    }

    @Test
    fun `carbs that are required have the name and the value, with what is on board beside or only heard`() {
        var width by mutableStateOf(379.dp)
        var carbs by mutableStateOf(Carbs(onBoard = 11.0, required = 12))
        compose.setContent { MaterialTheme { Box(Modifier.width(width)) { HomeTiles(exampleHome.copy(carbs = carbs), {}, {}, {}) } } }
        shows("Carbs required")
        shows("12")
        shows(" g · 11 on board")
        hides("Carbs on board")
        card("12 grams of carbs required, 11 grams of carbs on board").assertIsDisplayed()

        width = 230.dp
        shows("12")
        hides("11 on board")
        card("12 grams of carbs required, 11 grams of carbs on board").assertIsDisplayed()

        width = 379.dp
        carbs = Carbs(onBoard = null, required = 12)
        shows(" g · -- on board")
        carbs = Carbs(onBoard = 11.0, required = null)
        shows("Carbs on board")
        hides("required")
    }

    @Test
    fun `carbs entered for later stand beside those on board while there is room, and are always heard`() {
        var width by mutableStateOf(379.dp)
        var carbs by mutableStateOf(Carbs(onBoard = 0.0, required = null, later = 50))
        compose.setContent { MaterialTheme { Box(Modifier.width(width)) { HomeTiles(exampleHome.copy(carbs = carbs), {}, {}, {}) } } }
        shows(" g · 50 g later")
        card("0 grams of carbs on board, 50 grams entered for later").assertIsDisplayed()

        width = 230.dp
        shows(" g")
        hides("later")
        card("0 grams of carbs on board, 50 grams entered for later").assertIsDisplayed()

        width = 379.dp
        carbs = Carbs(onBoard = null, required = null, later = 50)
        shows("--")
        shows(" · 50 g later")
        card("Carbs on board not known, 50 grams entered for later").assertIsDisplayed()

        carbs = Carbs(onBoard = 0.0, required = 12, later = 50)
        shows("Carbs required")
        shows(" g · 0 on board")
        hides("later")
        card("12 grams of carbs required, 0 grams of carbs on board, 50 grams entered for later").assertIsDisplayed()
    }

    @Test
    fun `an icon stands before the loop's name only when something is not as usual`() {
        var loop by mutableStateOf(LoopState(LoopMode.CLOSED, null, null, null))
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(loop = loop)), {}, {}, {}) } }
        fun hasIcon(state: LoopState): Boolean {
            loop = state
            compose.waitForIdle()
            val tile = compose.onNode(SemanticsMatcher("changes the loop mode") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "change the loop mode" }).fetchSemanticsNode().boundsInRoot
            val name = compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true).fetchSemanticsNodes()
                .map { it.boundsInRoot }.filter { tile.contains(it.center) }.minBy { it.top }
            return name.left - tile.left > with(compose.density) { 20.dp.toPx() }
        }
        for (mode in LoopMode.entries) assertWithMessage("$mode").that(hasIcon(LoopState(mode, null, null, null))).isEqualTo(mode != LoopMode.CLOSED)
        assertThat(hasIcon(LoopState(LoopMode.CLOSED, null, LastRun.Late(20), null))).isTrue()
        assertThat(hasIcon(LoopState(LoopMode.CLOSED, null, LastRun.NotYet, null))).isTrue()
        assertThat(hasIcon(LoopState(LoopMode.CLOSED, null, null, null, pumpReady = false))).isTrue()
    }

    @Test
    fun `SMB is heard after the mode`() {
        var loop by mutableStateOf(LoopState(LoopMode.CLOSED, null, null, null, smb = Smb.ALLOWED))
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(loop = loop)), {}, {}, {}) } }
        card("Closed loop, SMB allowed, Basal").assertIsDisplayed()
        loop = loop.copy(smb = Smb.NOT_ALLOWED)
        card("Closed loop, SMB not allowed, Basal").assertIsDisplayed()
    }

    private fun loopName() = listOf("Closed loop", "Closed").first { compose.onAllNodesWithText(it, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }

    /** How much is inked of the place behind the loop's name, and of its middle. */
    private fun markInk(): Pair<Float, Float> {
        compose.waitForIdle()
        val name = compose.onNodeWithText(loopName(), useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        val (gap, size) = with(compose.density) { 4.dp.toPx() to 11.dp.toPx() }
        val corner = Offset(name.right + gap, name.center.y - size / 2)
        val background = pixels[(name.right + gap / 2).toInt(), corner.y.toInt()]
        fun ink(places: ClosedFloatingPointRange<Float>): Float {
            val steps = List(20) { places.start + (places.endInclusive - places.start) * it / 20 }
            return steps.sumOf { x -> steps.count { y -> pixels[(corner.x + size * x).toInt(), (corner.y + size * y).toInt()] != background } } / 400f
        }
        return ink(0f..1f) to ink(0.47f..0.53f)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    fun `the triangle after the loop's name is filled only when SMB is allowed`() {
        var smb by mutableStateOf<Smb?>(null)
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(loop = LoopState(LoopMode.CLOSED, null, null, null, smb = smb))), {}, {}, {}) } }
        assertThat(markInk()).isEqualTo(0f to 0f)
        smb = Smb.ALLOWED
        assertThat(markInk().second).isEqualTo(1f)
        smb = Smb.NOT_ALLOWED
        val (all, middle) = markInk()
        assertThat(all).isGreaterThan(0.2f)
        assertThat(middle).isEqualTo(0f)
    }

    @Test
    @Config(qualifiers = "w411dp-h914dp-xxhdpi")
    fun `in a narrow window the triangle shortens the loop's name before it goes`() {
        var width by mutableStateOf(264.dp)
        var fontScale by mutableStateOf(1f)
        var loop by mutableStateOf(LoopState(LoopMode.CLOSED, minutesLeft = 45, lastRun = null, suggestion = null))
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme { Box(Modifier.width(width)) { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(loop = loop)), {}, {}, {}, columns = 2) } }
            }
        }
        assertThat(loopName()).isEqualTo("Closed loop")
        loop = loop.copy(smb = Smb.ALLOWED)
        assertThat(markInk().second).isEqualTo(1f)
        assertThat(loopName()).isEqualTo("Closed")

        width = 200.dp
        fontScale = 2f
        assertThat(markInk().second).isLessThan(1f)
        assertThat(loopName()).isEqualTo("Closed")
    }

    @Test
    fun `only the name of a temporary target has the strong ink`() {
        var target by mutableStateOf(Target("140", TargetSource.Temporary(CoreUiR.string.activity, scene = null, minutesLeft = 45)))
        compose.setContent { MaterialTheme { HomeTiles(exampleHome.copy(therapy = normalTherapy.copy(target = target)), {}, {}, {}) } }
        fun weight(name: String): FontWeight? {
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(name, useUnmergedTree = true, substring = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            return layouts.single().layoutInput.style.fontWeight
        }
        assertThat(weight("Activity target")).isEqualTo(FontWeight.Medium)
        target = Target("105", TargetSource.Loop)
        assertThat(weight("Target, by loop")).isNotEqualTo(FontWeight.Medium)
        target = Target("105", TargetSource.Profile)
        assertThat(weight("Target")).isNotEqualTo(FontWeight.Medium)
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
        val supplies = listOf(Supply(SupplyKind.CANNULA, age = "2d2h", delivered = "60 U"))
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
