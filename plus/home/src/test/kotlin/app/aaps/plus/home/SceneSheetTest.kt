package app.aaps.plus.home

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.scenes.SceneChange
import app.aaps.core.ui.compose.LocalConfig
import app.aaps.ui.compose.scenesSheet.SceneCardState
import app.aaps.ui.compose.scenesSheet.SceneValues
import app.aaps.ui.compose.scenesSheet.ScenesViewModel
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import app.aaps.core.interfaces.configuration.Config as AapsConfig

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class SceneSheetTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val start = 1_800_000_000_000L
    private val sport = SceneCardState(
        ongoing = false, name = "Sport", iconKey = "star", units = GlucoseUnit.MGDL, startTargetMgdl = 100.0,
        base = SceneValues(endsAt = start + 3_600_000, percentage = 80, targetMgdl = 140.0, smb = false)
    )
    private val ongoing = sport.copy(ongoing = true, name = "Ongoing", base = sport.base.copy(endsAt = null))
    private val scenesViewModel = mock<ScenesViewModel> {
        on { formatTarget(any()) } doAnswer { "${it.getArgument<Double>(0).toInt()} mg/dL" }
        on { formatTime(any()) } doReturn "18:00"
        on { now() } doReturn start
    }
    private val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    private val applied = mutableListOf<SceneChange>()
    private var ended = 0
    private var refreshed = 0
    private var askedToEnd = 0
    private var card by mutableStateOf<SceneCardState?>(sport)
    private var startedAt by mutableStateOf<Long?>(start)
    private lateinit var stay: HomeStayViewModel

    @After
    fun close() = scenario.close()

    private fun show() {
        scenario.onActivity { activity ->
            stay = ViewModelProvider(activity, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeStayViewModel(activity, mock()) as T
            })[HomeStayViewModel::class.java]
            activity.setContent { CompositionLocalProvider(LocalConfig provides mock<AapsConfig>()) {
                MaterialTheme { SceneSheet(stay, card, startedAt, scenesViewModel, applied::add, { ended++ }, {}) }
            } }
        }
        compose.waitForIdle()
    }

    private fun open() {
        tap(startedAt?.let { RunningScene("Sport", it, minutesLeft = 60) })
        compose.waitForIdle()
    }

    private fun tap(scene: RunningScene?) = stay.openScene(scene, refreshCard = { refreshed++ }, askToEnd = { askedToEnd++ })

    private fun isOpen() = stay.sheet == HomeSheet.SCENE

    @Test
    fun `a tap opens the sheet, and asks to end a scene that has no card`() {
        show()
        tap(RunningScene("Sport", start, minutesLeft = 60, canChange = false))
        assertThat(isOpen()).isFalse()
        assertThat(askedToEnd).isEqualTo(1)

        for (scene in listOf(RunningScene("Sport", start, minutesLeft = 60), null)) {
            stay.sheet = null
            tap(scene)
            assertThat(isOpen()).isTrue()
            assertThat(stay.sceneOnSheet).isEqualTo(scene?.startedAt)
        }
        assertThat(refreshed).isEqualTo(2)
        assertThat(askedToEnd).isEqualTo(1)
    }

    @Test
    fun `it changes and ends the running scene`() {
        show()
        open()
        compose.onNodeWithContentDescription("increment Target by 10 mg/dL").performClick()
        compose.onNodeWithText("Apply").performClick()
        compose.waitForIdle()
        assertThat(applied).containsExactly(SceneChange(targetMgdl = 150.0))
        assertThat(isOpen()).isFalse()

        open()
        compose.onNodeWithText("End Scene").performClick()
        compose.waitForIdle()
        assertThat(ended).isEqualTo(1)
        assertThat(isOpen()).isFalse()
    }

    @Test
    fun `it closes when the scene ends and does not turn into the start of another`() {
        show()
        open()
        // Upstream's card can be there before home knows of the end.
        card = ongoing
        compose.waitForIdle()
        compose.onNodeWithText("Ongoing").assertDoesNotExist()
        startedAt = null
        compose.waitForIdle()
        assertThat(isOpen()).isFalse()
        compose.onNodeWithText("Ongoing").assertDoesNotExist()
    }

    @Test
    fun `it closes when another scene follows at once`() {
        show()
        open()
        startedAt = start + 1
        compose.waitForIdle()
        assertThat(isOpen()).isFalse()
    }

    @Test
    fun `the start of an ongoing scene closes when a scene begins, and without a profile`() {
        card = ongoing
        startedAt = null
        show()
        open()
        compose.onNodeWithText("Ongoing").assertIsDisplayed()
        startedAt = start
        compose.waitForIdle()
        assertThat(isOpen()).isFalse()

        startedAt = null
        open()
        assertThat(isOpen()).isTrue()
        card = null
        compose.waitForIdle()
        assertThat(isOpen()).isFalse()
    }

    @Test
    fun `it stays open when the phone is turned, and applies nothing`() {
        show()
        open()
        compose.onNodeWithContentDescription("increment Target by 10 mg/dL").performClick()
        scenario.recreate()
        show()
        assertThat(isOpen()).isTrue()
        compose.onNodeWithText("140 mg/dL").assertIsDisplayed()
        compose.onNodeWithText("Apply").assertIsNotEnabled()
        assertThat(applied).isEmpty()
    }

    @Test
    fun `the end is seen when it comes and not with the next tick of the clock`() {
        var clock = start
        var end by mutableStateOf<Long?>(start + 60_000)
        var over = false
        scenario.onActivity { it.setContent { over = isOver(end) { clock } } }
        compose.waitForIdle()
        assertThat(over).isFalse()
        clock = start + 60_000
        compose.mainClock.advanceTimeBy(60_001)
        compose.waitForIdle()
        assertThat(over).isTrue()

        end = start + 120_000
        compose.waitForIdle()
        assertThat(over).isFalse()
    }
}
