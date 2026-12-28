package app.aaps.plus.closedloop.compose

import android.content.Context
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plus.closedloop.HovorkaMpcControlSurface
import app.aaps.plus.closedloop.HovorkaMpcUiState
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.core.uam.UamPhase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w320dp-h640dp")
class HovorkaMpcScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var noRunMessage: String
    private lateinit var refreshLabel: String
    private lateinit var setChangedLabel: String

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        noRunMessage = context.getString(R.string.closedloop_status_no_run)
        refreshLabel = context.getString(R.string.closedloop_action_refresh)
        setChangedLabel = context.getString(R.string.closedloop_action_set_changed)
    }

    private fun setScreen(
        state: HovorkaMpcScreenState,
        onRefresh: () -> Unit = {},
        onInfusionSetChanged: () -> Unit = {}
    ) {
        compose.setContent {
            MaterialTheme {
                HovorkaMpcScreen(
                    state = state,
                    onRefresh = onRefresh,
                    onInfusionSetChanged = onInfusionSetChanged
                )
            }
        }
    }

    private fun assertTextShown(text: String) {
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun decision() = HovorkaMpcUiState.DecisionState(
        rateUph = 1.85,
        durationMinutes = 30,
        smbUnits = 0.35,
        eventualBgMgdl = 132.0,
        targetBgMgdl = 110.0,
        limitingFactor = "MAX_SAFE_BASAL",
        reason = "Correcting a rise",
        solverElapsedMs = 1.4,
        solverUsedFallback = true
    )

    private fun populatedState() = HovorkaMpcScreenState(
        pluginState = HovorkaMpcUiState(
            lastRunTimeMs = 1_700_000_000_000L,
            decision = decision(),
            estimator = HovorkaMpcUiState.EstimatorState(
                estimatedPlasmaBgMgdl = 186.0,
                fluxCorrectionMmolPerMin = 0.0123,
                uamPhase = UamPhase.RISING,
                uamConfidence = 0.72,
                pSens = -0.31,
                pAg = 0.12
            ),
            safety = HovorkaMpcUiState.SafetyState(
                overridden = true,
                violations = listOf("SET_FAILURE_CAP", "JOINT_EXPOSURE_EXCEEDED"),
                maxIobUnits = 7.0,
                lgsActive = false,
                smbAllowed = false,
                tempBasalFallback = true
            ),
            setFailure = HovorkaMpcUiState.SetFailureUiState(
                state = SetFailureState.DETECTED,
                cumulativeUnabsorbedUnits = 2.4,
                reason = "Glucose has not moved under insulin"
            )
        ),
        lastRunFormatted = "2026-12-28 12:00"
    )

    @Test
    fun emptyState_showsNoRunMessage() {
        setScreen(HovorkaMpcScreenState())

        compose.onNodeWithText(noRunMessage).assertIsDisplayed()
        compose.onNodeWithText(context.getString(R.string.closedloop_section_decision)).assertDoesNotExist()
    }

    @Test
    fun emptyState_withStatusMessage_showsThatMessage() {
        setScreen(
            HovorkaMpcScreenState(
                pluginState = HovorkaMpcUiState(statusMessage = "No glucose data available")
            )
        )

        compose.onNodeWithText("No glucose data available").assertIsDisplayed()
    }

    @Test
    fun populatedState_showsDecisionEstimatorSafetyAndSetFailure() {
        setScreen(populatedState())

        assertTextShown("2026-12-28 12:00")
        assertTextShown("1.85 U/h, 30 min")
        assertTextShown("0.35 U")
        assertTextShown("MAX_SAFE_BASAL")
        assertTextShown("Correcting a rise")
        assertTextShown("1.4 ms (fallback)")

        assertTextShown("186 mg/dL")
        assertTextShown("0.0123 mmol/min")
        assertTextShown("RISING (72%)")
        assertTextShown("pSens -0.31 / pAg 0.12")

        assertTextShown("Overridden")
        assertTextShown("SET_FAILURE_CAP, JOINT_EXPOSURE_EXCEEDED")
        assertTextShown("7.00 U")
        assertTextShown("No")
        assertTextShown("No (temp basal fallback)")

        assertTextShown(context.getString(R.string.closedloop_set_state_detected))
        assertTextShown("2.40 U")
        assertTextShown("Glucose has not moved under insulin")
    }

    @Test
    fun statusMessage_withPreviousDecision_isShown() {
        val base = populatedState()
        setScreen(base.copy(pluginState = base.pluginState.copy(statusMessage = "Cycle skipped: no new glucose")))

        assertTextShown("Cycle skipped: no new glucose")
        assertTextShown("1.85 U/h, 30 min")
    }

    @Test
    fun refreshButton_invokesOnRefresh_andIsDisabledWhileRefreshing() {
        var refreshed = 0
        setScreen(populatedState(), onRefresh = { refreshed++ })

        compose.onNodeWithText(refreshLabel).assertIsEnabled().performClick()
        assertThat(refreshed).isEqualTo(1)
    }

    @Test
    fun refreshButton_isDisabledWhileRefreshing() {
        setScreen(populatedState().copy(isRefreshing = true))

        compose.onNodeWithText(refreshLabel).assertIsNotEnabled()
    }

    @Test
    fun infusionSetChanged_singleButton_requiresConfirmation() {
        var changed = 0
        setScreen(populatedState(), onInfusionSetChanged = { changed++ })
        val dialogTitle = context.getString(R.string.closedloop_dialog_set_changed_title)
        val confirmLabel = context.getString(R.string.closedloop_dialog_confirm)
        val cancelLabel = context.getString(R.string.closedloop_dialog_cancel)

        compose.onAllNodesWithText(setChangedLabel).assertCountEquals(1)

        compose.onNodeWithText(setChangedLabel).performScrollTo().performClick()
        compose.onNodeWithText(dialogTitle).assertIsDisplayed()
        assertThat(changed).isEqualTo(0)

        compose.onNodeWithText(cancelLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(changed).isEqualTo(0)

        compose.onNodeWithText(setChangedLabel).performScrollTo().performClick()
        compose.onNodeWithText(confirmLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(changed).isEqualTo(1)
    }

    @Test
    fun plasmaBg_rendersInMmolPerLiter_whenUnitIsMmol() {
        val base = populatedState()
        setScreen(
            base.copy(
                pluginState = base.pluginState.copy(
                    glucoseUnit = GlucoseUnit.MMOL,
                    estimator = base.pluginState.estimator!!.copy(estimatedPlasmaBgMgdl = 180.1559)
                )
            )
        )

        assertTextShown("10.0 mmol/L")
        compose.onNodeWithText("180 mg/dL").assertDoesNotExist()
    }

    @Test
    fun plasmaBg_rendersInMgPerDl_whenUnitIsMgdl() {
        val base = populatedState()
        setScreen(
            base.copy(
                pluginState = base.pluginState.copy(
                    glucoseUnit = GlucoseUnit.MGDL,
                    estimator = base.pluginState.estimator!!.copy(estimatedPlasmaBgMgdl = 180.1559)
                )
            )
        )

        assertTextShown("180 mg/dL")
        compose.onNodeWithText("10.0 mmol/L").assertDoesNotExist()
    }

    @Test
    fun viewModel_reflectsHostStateUpdates_andFormatsLastRunTime() {
        val host = FakeControlSurface(
            HovorkaMpcUiState(
                lastRunTimeMs = 1_700_000_000_000L,
                decision = decision()
            )
        )
        val viewModel = HovorkaMpcViewModel(host, dateUtil(), plainScope())

        val initial = awaitState(viewModel) { it.pluginState == host.state.value }
        assertThat(initial.pluginState.decision).isEqualTo(decision())
        assertThat(initial.lastRunFormatted).isEqualTo("2026-12-28 12:00")

        val updated = HovorkaMpcUiState(
            lastRunTimeMs = 1_700_000_060_000L,
            decision = decision().copy(rateUph = 0.5)
        )
        host.state.value = updated

        val next = awaitState(viewModel) { it.pluginState == updated }
        assertThat(next.pluginState.decision?.rateUph).isEqualTo(0.5)
        assertThat(next.lastRunFormatted).isEqualTo("2026-12-28 12:01")
    }

    @Test
    fun viewModel_onRefresh_invokesHost_andClearsRefreshing() {
        val host = FakeControlSurface()
        val gate = CompletableDeferred<Unit>()
        host.invokeGate = gate
        val viewModel = HovorkaMpcViewModel(host, dateUtil(), plainScope())

        viewModel.onRefresh()

        assertThat(host.invokeCalls).containsExactly("UI" to false)
        awaitState(viewModel) { it.isRefreshing }

        gate.complete(Unit)

        val settled = awaitState(viewModel) { !it.isRefreshing }
        assertThat(settled.isRefreshing).isFalse()
    }

    @Test
    fun viewModel_onRefresh_clearsRefreshing_whenHostInvokeThrows() {
        val host = FakeControlSurface()
        host.invokeError = IllegalStateException("boom")
        val scope = plainScope()
        val viewModel = HovorkaMpcViewModel(host, dateUtil(), scope)

        viewModel.onRefresh()

        val settled = awaitState(viewModel) { !it.isRefreshing && it.pluginState.statusMessage == "boom" }
        assertThat(settled.isRefreshing).isFalse()
        assertThat(settled.pluginState.statusMessage).isEqualTo("boom")
        assertThat(host.invokeCalls).containsExactly("UI" to false)
        assertThat(scope.isActive).isTrue()
        var ranAfterFailure = false
        scope.launch { ranAfterFailure = true }
        assertThat(ranAfterFailure).isTrue()
    }

    @Test
    fun viewModel_onInfusionSetChanged_invokesHost() {
        val host = FakeControlSurface()
        val viewModel = HovorkaMpcViewModel(host, dateUtil(), plainScope())

        viewModel.onInfusionSetChanged()

        assertThat(host.markInfusionSetChangedCalls).isEqualTo(1)
    }

    @Test
    fun viewModel_onInfusionSetChanged_surfacesError_andKeepsScopeActive() {
        val host = FakeControlSurface()
        host.markInfusionSetChangedError = IllegalStateException("reset failed")
        val scope = plainScope()
        val viewModel = HovorkaMpcViewModel(host, dateUtil(), scope)

        viewModel.onInfusionSetChanged()

        val settled = awaitState(viewModel) { it.pluginState.statusMessage == "reset failed" }
        assertThat(settled.pluginState.statusMessage).isEqualTo("reset failed")
        assertThat(host.markInfusionSetChangedCalls).isEqualTo(1)
        assertThat(scope.isActive).isTrue()
        var ranAfterFailure = false
        scope.launch { ranAfterFailure = true }
        assertThat(ranAfterFailure).isTrue()
    }

    private fun awaitState(
        viewModel: HovorkaMpcViewModel,
        timeoutMs: Long = 5_000,
        predicate: (HovorkaMpcScreenState) -> Boolean
    ): HovorkaMpcScreenState = runBlocking {
        withTimeout(timeoutMs) {
            viewModel.uiState.first(predicate)
        }
    }

    private fun plainScope() = CoroutineScope(Job() + Dispatchers.Unconfined)

    private fun dateUtil(): DateUtil = mock<DateUtil>().also { dateUtil ->
        whenever(dateUtil.dateAndTimeString(any())).thenAnswer { invocation ->
            when (invocation.getArgument<Long>(0)) {
                1_700_000_000_000L -> "2026-12-28 12:00"
                1_700_000_060_000L -> "2026-12-28 12:01"
                else -> ""
            }
        }
    }

    private class FakeControlSurface(
        initial: HovorkaMpcUiState = HovorkaMpcUiState()
    ) : HovorkaMpcControlSurface {

        val state = MutableStateFlow(initial)
        override val uiState: StateFlow<HovorkaMpcUiState> = state
        val invokeCalls = mutableListOf<Pair<String, Boolean>>()
        var markInfusionSetChangedCalls = 0
        var invokeGate: CompletableDeferred<Unit>? = null
        var invokeError: Throwable? = null
        var markInfusionSetChangedError: Throwable? = null

        override suspend fun invoke(initiator: String, tempBasalFallback: Boolean) {
            invokeCalls += initiator to tempBasalFallback
            invokeGate?.await()
            invokeError?.let { throw it }
        }

        override suspend fun markInfusionSetChanged() {
            markInfusionSetChangedCalls++
            markInfusionSetChangedError?.let { throw it }
        }
    }
}
