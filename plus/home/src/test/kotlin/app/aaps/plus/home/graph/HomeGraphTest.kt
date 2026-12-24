package app.aaps.plus.home.graph

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.aaps.plus.home.HomeCallbacks
import app.aaps.plus.home.HomeContent
import app.aaps.plus.home.exampleHome
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import com.google.common.truth.Truth.assertThat
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class HomeGraphTest {

    @get:Rule val compose = createComposeRule()

    private val now = 1_800_000_000_000L
    private fun min(minutes: Int) = now + T.mins(minutes.toLong()).msecs()

    /** Says a time as minutes from now. */
    private val dateUtil = mock<DateUtil> { on { timeString(any()) } doAnswer { "t${((it.arguments[0] as Long) - now) / 60_000}" } }
    private val profileUtil = mock<ProfileUtil> {
        on { units } doReturn GlucoseUnit.MGDL
        on { fromMgdlToStringInUnits(anyOrNull(), any()) } doAnswer { "%.0f".format(it.arguments[0] as Double) }
    }

    private val readings = (-300..-1 step 5).map { GraphPoint(min(it), if (it == -200) 64.0 else 120.0) }
    private var data: GraphData? by mutableStateOf(
        GraphData(
            now, lowMark = 72.0, highMark = 180.0, glucose = listOf(readings),
            forecast = listOf(GraphPoint(min(60), 60.0), GraphPoint(min(120), 39.0)),
            basal = Steps(listOf(GraphPoint(min(-600), 0.8)), now),
            boluses = listOf(Bolus(min(-100), 2.5, automatic = false)), carbs = listOf(CarbEntry(min(-100), 30.0))
        )
    )
    private val window = GraphWindow(GraphRange.H6)
    private var onHome by mutableStateOf(true)
    private var interactions = 0
    private var opened = 0
    private val stored = mutableListOf<GraphRange>()
    private var scene: GraphScene? = null

    private fun show() {
        compose.setContent {
            CompositionLocalProvider(LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil) {
                MaterialTheme { if (onHome) HomeGraph(data, window, mmol = false, room = 400.dp, firstScene = scene, onScene = { scene = it }, onRange = stored::add, onInteraction = { interactions++ }, onInsulinOnBoard = { opened++ }) }
            }
        }
        compose.waitUntil { scene != null }
    }

    private val graph get() = compose.onNodeWithContentDescription("Glucose graph from", substring = true)

    @Test
    fun `a screen reader hears what the graph shows`() {
        show()
        compose.onNodeWithContentDescription(
            "Glucose graph from t-360 to t0. Lowest 64 at t-200, highest 120 at t-300, last 120 at t-5. Forecast <40 at t120. Boluses 2.50 units. Carbs 30 grams."
        ).assertIsDisplayed()
    }

    @Test
    fun `coming back to home shows the last picture before anything is worked out again`() {
        show()
        compose.runOnIdle { onHome = false }
        compose.waitForIdle()
        compose.runOnIdle {
            data = null
            onHome = true
        }
        compose.waitForIdle()
        graph.assertIsDisplayed()
    }

    @Test
    fun `a chosen range is kept and counts as using the scale`() {
        show()
        compose.onNodeWithContentDescription("Show 12 hours").performClick().assertIsSelected()
        assertThat(stored).containsExactly(GraphRange.H12)
        assertThat(interactions).isEqualTo(1)
    }

    @Test
    fun `a screen reader hears each range once`() {
        show()
        compose.onAllNodesWithText("12 h", substring = true).assertCountEquals(0)
    }

    @Test
    fun `dragged back it stays there when a reading comes, until the user goes back to now`() {
        show()
        graph.performTouchInput { swipeRight(startX = left + 10f, endX = right - 100f, durationMillis = 600) }
        compose.waitForIdle()
        assertThat(interactions).isEqualTo(1)
        val start = window.start(now)
        assertThat(start).isLessThan(min(-360))

        val later = min(5)
        compose.runOnIdle { data = data!!.copy(now = later, glucose = listOf(readings + GraphPoint(later, 130.0))) }
        compose.waitForIdle()
        compose.waitUntil { scene?.spec?.data?.now == later }
        assertThat(window.start(later)).isEqualTo(start)

        compose.onNodeWithText("Back to now").performClick()
        assertThat(window.start(later)).isEqualTo(later - GraphRange.H6.past)
    }

    @Test
    @Config(qualifiers = "w360dp-h726dp", fontScale = 2f)
    fun `at large text on a small phone, back to now and the title below it each get their own taps`() {
        data = data!!.copy(lanes = listOf(insulin))
        show()
        graph.performTouchInput { swipeRight(startX = left + 10f, endX = right - 100f, durationMillis = 600) }
        val button = compose.onNodeWithText("Back to now").assertHeightIsAtLeast(48.dp)
        val title = scene!!.lanes.first().link!!
        val top = graph.fetchSemanticsNode().positionInRoot.y
        compose.onRoot().performTouchInput { click(Offset(16.dp.toPx() + title.right - 1f, top + title.center.y)) }
        assertThat(opened).isEqualTo(1)
        assertThat(window.live).isFalse()

        button.performTouchInput { click(Offset(center.x, 1f)) }
        assertThat(window.live).isTrue()
        assertThat(opened).isEqualTo(1)
        button.assertDoesNotExist()
    }

    @Test
    fun `holding the graph reads out that moment`() {
        show()
        val layout = scene!!.layout
        // 260 of the 540 minutes in view: 100 minutes ago.
        graph.performTouchInput { down(Offset(layout.plotWidth * 260 / 540, layout.plotTop + 50f)); advanceEventTime(1_000); move() }
        compose.waitForIdle()
        for (part in listOf("t-100", "Glucose 120", "IOB --", "COB --", "Basal 0.80 U/h", "Bolus 2.50 U", "Carbs 30 g")) compose.onNodeWithText(part).assertIsDisplayed()
        graph.performTouchInput { up() }
        compose.waitForIdle()
        compose.onNodeWithText("Glucose 120").assertDoesNotExist()
    }

    @Test
    fun `the forecast over the tiles stays the same when the graph shows another time`() {
        compose.setContent {
            CompositionLocalProvider(LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil) {
                MaterialTheme {
                    HomeContent(exampleHome, HomeCallbacks({}, {}, {}, {}, {}, {})) { room ->
                        HomeGraph(data, window, mmol = false, room = room, firstScene = null, onScene = { scene = it }, onRange = {}, onInteraction = {})
                    }
                }
            }
        }
        compose.waitUntil { scene != null }
        val figure = compose.onNodeWithContentDescription("Forecast <40 mg/dL in 3 h").assertIsDisplayed()
        // It reaches 90 min ahead, less than the forecast.
        compose.onNodeWithContentDescription("Show 3 hours").performClick()
        figure.assertIsDisplayed()
        graph.performTouchInput { swipeRight(startX = left + 10f, endX = right - 100f, durationMillis = 600) }
        compose.onNodeWithText("Back to now").assertIsDisplayed()
        figure.assertIsDisplayed()
    }

    private val insulin = Lane(LaneKind.IOB, listOf(readings.map { GraphPoint(it.time, if (it.time == min(-100)) 3.0 else -0.004) }))

    @Test
    fun `lanes are heard with their values, and one without data as not known`() {
        data = data!!.copy(lanes = listOf(insulin, Lane(LaneKind.SENSITIVITY, emptyList())))
        show()
        compose.onNodeWithContentDescription("Insulin on board 0.00 U, lowest 0.00 U, highest 3.00 U. Sensitivity not known.", substring = true).assertIsDisplayed()
    }

    @Test
    fun `the title of insulin on board opens its details, holding or dragging there does not`() {
        data = data!!.copy(lanes = listOf(insulin))
        show()
        val title = compose.onNodeWithContentDescription("Insulin on board, details")
        title.assertHeightIsAtLeast(48.dp).performClick()
        assertThat(opened).isEqualTo(1)

        title.performTouchInput { down(center); advanceEventTime(1_000); move() }
        compose.waitForIdle()
        assertThat(window.inspected).isNotNull()
        title.performTouchInput { up() }
        compose.waitForIdle()
        assertThat(window.inspected).isNull()

        title.performTouchInput { swipeRight(startX = 10f, endX = 500f, durationMillis = 600) }
        compose.waitForIdle()
        assertThat(window.live).isFalse()
        assertThat(opened).isEqualTo(1)
    }

    @Test
    fun `more lanes leave the glucose graph large enough to read`() {
        show()
        val alone = scene!!.layout.plotHeight
        compose.runOnIdle { data = data!!.copy(lanes = LaneKind.entries.map { Lane(it, emptyList()) }) }
        compose.waitForIdle()
        compose.waitUntil { scene?.lanes?.size == LaneKind.entries.size }
        val smallest = with(compose.density) { 170.dp.toPx() }
        assertThat(scene!!.layout.plotHeight).isLessThan(alone)
        assertThat(scene!!.layout.plotHeight).isAtLeast(smallest)
    }

    /** What lies on the first screen of a phone, whose system bars take about 74 of its height. */
    private fun assertVisible(bottomOf: (GraphScene) -> Float) {
        data = data!!.copy(lanes = listOf(insulin))
        compose.setContent {
            CompositionLocalProvider(LocalDateUtil provides dateUtil, LocalProfileUtil provides profileUtil) {
                MaterialTheme {
                    HomeContent(exampleHome, HomeCallbacks({}, {}, {}, {}, {}, {})) { room ->
                        HomeGraph(data, window, mmol = false, room = room, firstScene = null, onScene = { scene = it }, onRange = {}, onInteraction = {})
                    }
                }
            }
        }
        compose.waitUntil { scene != null }
        compose.waitForIdle()
        val top = graph.fetchSemanticsNode().positionInRoot.y
        assertThat(top + bottomOf(scene!!)).isAtMost(compose.onNodeWithText("More").fetchSemanticsNode().boundsInRoot.top)
    }

    @Test
    @Config(qualifiers = "w360dp-h726dp")
    fun `a small phone shows the times and the title of the first lane without scrolling`() = assertVisible { it.lanes.first().link!!.bottom }

    @Test
    @Config(qualifiers = "w360dp-h666dp")
    fun `a shorter one still shows the times`() = assertVisible { it.layout.axis + with(compose.density) { 6.dp.toPx() + 12.sp.toPx() } }
}
