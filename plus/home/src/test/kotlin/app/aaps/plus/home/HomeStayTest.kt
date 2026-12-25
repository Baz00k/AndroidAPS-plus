package app.aaps.plus.home

import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.test.core.app.ActivityScenario
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.plus.home.graph.GraphRange
import app.aaps.plus.home.graph.GraphWindow
import app.aaps.plus.home.graph.HomeGraph
import app.aaps.plus.home.graph.HomeGraphViewModel
import app.aaps.ui.compose.manageSheet.ManageViewModel
import app.aaps.ui.compose.manageSheet.ManageViewModel.SideEffect
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w411dp-h914dp")
class HomeStayTest {

    @get:Rule val compose = createEmptyComposeRule()

    private val uiInteraction = mock<UiInteraction>()
    private val cancels = MutableSharedFlow<SideEffect>(extraBufferCapacity = 5)
    private val manageViewModel = mock<ManageViewModel> { on { sideEffect } doReturn cancels }
    private val question = SideEffect.ShowConfirmation(ElementType.TEMP_BASAL, bolusId = 7, lines = emptyList(), label = "Cancel temporary basal")
    private val scenario = ActivityScenario.launch(ComponentActivity::class.java)
    private lateinit var stay: HomeStayViewModel
    private var onHome by mutableStateOf(true)

    @After
    fun close() = scenario.close()

    private fun show(content: @Composable () -> Unit) {
        scenario.onActivity { activity ->
            stay = ViewModelProvider(activity, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeStayViewModel(activity, uiInteraction) as T
            })[HomeStayViewModel::class.java]
            activity.setContent { MaterialTheme { if (onHome) content() } }
        }
        compose.waitForIdle()
    }

    private fun showHome() = show {
        CancelQuestion(stay, manageViewModel)
        if (stay.sheet == HomeSheet.SUPPLIES) Text("Supplies sheet")
    }

    private fun ask() {
        assertThat(cancels.tryEmit(question)).isTrue()
        compose.waitForIdle()
    }

    @Test
    fun `an open sheet stays open when the phone is turned, and not when home is left`() {
        showHome()
        stay.sheet = HomeSheet.SUPPLIES
        scenario.recreate()
        showHome()
        compose.onNodeWithText("Supplies sheet").assertIsDisplayed()

        onHome = false
        compose.waitForIdle()
        onHome = true
        compose.waitForIdle()
        compose.onNodeWithText("Supplies sheet").assertDoesNotExist()
    }

    @Test
    fun `a question to cancel stays open when the phone is turned, and one yes cancels once`() {
        showHome()
        ask()
        scenario.recreate()
        verify(manageViewModel, never()).commitCancel(any(), any(), any())
        showHome()
        compose.onNodeWithText("OK").performClick()
        compose.waitForIdle()
        scenario.recreate()
        showHome()
        compose.onNodeWithText("OK").assertDoesNotExist()
        verify(manageViewModel, times(1)).commitCancel(7L, ElementType.TEMP_BASAL, "Cancel temporary basal")
    }

    @Test
    fun `a question to cancel is gone after home was left, and none opens while the user is elsewhere`() {
        showHome()
        ask()
        onHome = false
        compose.waitForIdle()
        ask()
        onHome = true
        compose.waitForIdle()
        compose.onNodeWithText("OK").assertDoesNotExist()
        verify(manageViewModel, never()).commitCancel(any(), any(), any())
    }

    @Test
    fun `a cancel that fails while the phone is turned still sounds the alarm, once`() {
        showHome()
        scenario.recreate()
        assertThat(cancels.tryEmit(SideEffect.ShowError(ElementType.EXTENDED_BOLUS, "Pump did not answer"))).isTrue()
        showHome()
        verify(uiInteraction, times(1)).runAlarm("Pump did not answer", "Extended bolus delivery error", AlarmSound.BOLUS_ERROR)
    }

    /** As upstream's activity does, which asks for the alerts whenever it resumes. */
    private fun showAlertsOnResume() = show {
        var autoShow by remember { mutableStateOf(false) }
        LifecycleResumeEffect(Unit) {
            autoShow = true
            onPauseOrDispose {}
        }
        AlertsSheetRules(stay.sheet, { stay.sheet = it }, hasAlerts = true, hasToFix = false, autoShow, { stay.cameBack }) { autoShow = false }
    }

    @Test
    fun `turning the phone opens no alerts, starting and coming back do`() {
        showAlertsOnResume()
        assertThat(stay.sheet).isEqualTo(HomeSheet.ALERTS)

        stay.sheet = null
        repeat(2) {
            ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
            scenario.recreate()
            showAlertsOnResume()
            assertThat(stay.sheet).isNull()
        }

        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        compose.waitForIdle()
        assertThat(stay.sheet).isEqualTo(HomeSheet.ALERTS)
    }

    @Test
    fun `coming back to a phone on its side opens the alerts though the screen is turned right after it came back`() {
        show {}
        ShadowSystemClock.advanceBy(Duration.ofSeconds(10))
        scenario.recreate()
        show {}
        scenario.moveToState(Lifecycle.State.CREATED)
        scenario.moveToState(Lifecycle.State.RESUMED)
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        scenario.recreate()
        showAlertsOnResume()
        assertThat(stay.sheet).isEqualTo(HomeSheet.ALERTS)
    }

    @Test
    fun `the graph stays where it was dragged when the phone is turned, and is at now after home was left or the app was away`() {
        val now = 1_800_000_000_000L
        val window = GraphWindow(GraphRange.H6)
        val graph = mock<HomeGraphViewModel> {
            on { data } doReturn MutableStateFlow(null)
            on { this.window } doReturn window
        }
        val content = @Composable { CompositionLocalProvider(LocalDateUtil provides mock<DateUtil>(), LocalProfileUtil provides mock<ProfileUtil> { on { units } doReturn GlucoseUnit.MGDL }) { HomeGraph(graph, GraphRoom(300.dp, besideValues = false), {}, {}) } }
        fun drag() = window.moveBy(-3_600_000, now)

        show(content)
        drag()
        scenario.recreate()
        show(content)
        assertThat(window.live).isFalse()

        scenario.moveToState(Lifecycle.State.CREATED)
        assertThat(window.live).isTrue()
        scenario.moveToState(Lifecycle.State.RESUMED)

        drag()
        onHome = false
        compose.waitForIdle()
        assertThat(window.live).isTrue()
    }

    @Test
    fun `who saw an automatic bolus run is told its end after a turn`() {
        var bolus by mutableStateOf<AutomaticBolus>(AutomaticBolus.Running(0.4, given = 0.15, complete = false))
        val content = @Composable { InsulinSheet(InsulinParts(bolus = 1.5, basal = 0.0), bolus, onStop = {}, onDismiss = {}) }
        show(content)
        scenario.recreate()
        bolus = AutomaticBolus.Ended(0.4, recorded = 0.4)
        show(content)
        compose.onNodeWithText("Automatic bolus ended").assertIsDisplayed()
    }
}
