package app.aaps.plus.home

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.sp
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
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
class TherapyCardsTest {

    @get:Rule val compose = createComposeRule()

    private val opened = mutableListOf<HomeDestination>()

    private fun show(therapy: Therapy) = compose.setContent {
        MaterialTheme { TherapyCards(therapy, width = 379.dp, narrow = false, onOpen = opened::add) }
    }

    private fun card(text: String) = compose.onNode(hasClickAction() and hasContentDescription(text, substring = true))

    @Test
    fun `every running mode fits two lines, also with a long duration`() {
        val running = listOf(LoopMode.CLOSED, LoopMode.LOW_SUSPEND, LoopMode.OPEN)
        val examples = LoopMode.entries.map { LoopState(it, minutesLeft = 9 * 60 + 59, lastRun = null, suggestion = null) to Basal.Zero } +
            running.map { LoopState(it, null, LastRun.Late(59), null) to Basal.Rate(10.55, BasalChange.INCREASED) } +
            running.map { LoopState(it, null, LastRun.NotYet, null) to Basal.Unknown } +
            running.map { LoopState(it, null, LastRun.NotYet, null, pumpReady = false) to Basal.Unknown } +
            (LoopState(LoopMode.OPEN, null, null, Suggestion.Rate(0.45, 30)) to Basal.Rate(1.0, change = null))
        var width by mutableStateOf(0.dp)
        var fontScale by mutableStateOf(1f)
        var loop by mutableStateOf(normalTherapy.loop)
        var basal by mutableStateOf(normalTherapy.basal)
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme { Box(Modifier.testTag("loop").width(width)) { LoopText(loop, basal, width) } }
            }
        }
        fun height() = compose.onNodeWithTag("loop").getUnclippedBoundsInRoot().height
        // What the card leaves its text on phones of 360 and 411 dp, beside the target and alone.
        for ((scale, widths) in mapOf(1f to listOf(180.dp, 198.dp), 1.15f to listOf(304.dp, 355.dp), 1.3f to listOf(304.dp, 355.dp), 2f to listOf(304.dp, 355.dp))) for (room in widths) {
            width = room
            fontScale = scale
            loop = normalTherapy.loop
            basal = normalTherapy.basal
            compose.waitForIdle()
            val twoLines = height()
            for ((example, itsBasal) in examples) {
                // Here a suggestion takes a third line: at 12 sp it is still too long, and smaller it must not be.
                if (example.suggestion != null && scale == 2f && room == 304.dp) continue
                loop = example
                basal = itsBasal
                compose.waitForIdle()
                // A bold 0 % is a little higher than a plain rate.
                assertWithMessage("$loop, $basal in $room at $scale").that(height().value).isLessThan(twoLines.value * 1.2f)
            }
        }
    }

    @Test
    fun `a basal of zero is written as 0 percent`() {
        compose.setContent { MaterialTheme { LoopText(normalTherapy.loop, Basal.Zero, 198.dp) } }
        compose.onNodeWithText("0 %").assertIsDisplayed()
    }

    @Test
    fun `the loop card says that the pump is not ready instead of a basal`() {
        show(normalTherapy.copy(loop = normalTherapy.loop.copy(pumpReady = false), basal = Basal.Unknown))
        card("Closed loop, Pump not ready").assertIsDisplayed()
        compose.onNodeWithText("Pump not ready", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Basal", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `a long time left of a target is drawn also on a small phone`() {
        val target = Target("7.8", TargetSource.Temporary(CoreUiR.string.activity, scene = null, TimeLeft(105, 1f)))
        compose.setContent {
            MaterialTheme { Row(Modifier.width(91.dp).height(IntrinsicSize.Min).clipToBounds()) { Box(Modifier.weight(1f)) { TargetText(target, 91.dp, wide = false) } } }
        }
        compose.onNodeWithText("1 h 45 min").assertIsDisplayed()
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
                    TherapyCards(normalTherapy.copy(supplies = supplies), width = 379.dp, narrow = false, onOpen = {})
                    SuppliesList(supplies, { Availability.On }, {})
                }
            }
        }
        card("Supplies, Reservoir empty").assertIsDisplayed()
        compose.onNodeWithText("Reservoir empty").assertIsDisplayed()
    }

    @Test
    fun `an amount tells its card about the line of its label`() {
        var fontScale by mutableStateOf(1f)
        var amount by mutableStateOf("3.72")
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
                MaterialTheme {
                    Column(Modifier.width(136.dp)) {
                        for (tag in listOf("alone", "in a card")) Box(Modifier.testTag(tag).then(if (tag == "alone") Modifier else Modifier.height(IntrinsicSize.Min))) {
                            Amount(amount, "U", "on board", "", 26.sp, room = 136.dp, narrow = true)
                        }
                    }
                }
            }
        }
        for (scale in listOf(1f, 1.3f, 2f)) for (text in listOf("3.72", "10.55")) {
            fontScale = scale
            amount = text
            compose.waitForIdle()
            fun height(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().height
            assertWithMessage("$text at $scale").that(height("in a card")).isEqualTo(height("alone"))
        }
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
