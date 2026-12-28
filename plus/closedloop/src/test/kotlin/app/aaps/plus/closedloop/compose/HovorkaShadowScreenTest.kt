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
import app.aaps.plus.closedloop.R
import app.aaps.plus.closedloop.rollback.RollbackReport
import app.aaps.plus.closedloop.shadow.HovorkaShadowControlSurface
import app.aaps.plus.closedloop.shadow.HovorkaShadowUiState
import app.aaps.plus.closedloop.shadow.ShadowArchiveStats
import com.google.common.truth.Truth.assertThat
import java.io.File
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
class HovorkaShadowScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private lateinit var context: Context
    private lateinit var exportLabel: String
    private lateinit var clearLabel: String
    private lateinit var purgeLabel: String

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        exportLabel = context.getString(R.string.closedloop_shadow_action_export_logs)
        clearLabel = context.getString(R.string.closedloop_shadow_action_clear_logs)
        purgeLabel = context.getString(R.string.closedloop_shadow_action_purge_db)
    }

    private fun setScreen(
        state: HovorkaShadowScreenState,
        onRefresh: () -> Unit = {},
        onExportLogs: () -> Unit = {},
        onClearLogs: () -> Unit = {},
        onPurgeDatabase: () -> Unit = {}
    ) {
        compose.setContent {
            MaterialTheme {
                HovorkaShadowScreen(
                    state = state,
                    onRefresh = onRefresh,
                    onExportLogs = onExportLogs,
                    onClearLogs = onClearLogs,
                    onPurgeDatabase = onPurgeDatabase
                )
            }
        }
    }

    private fun assertTextShown(text: String) {
        compose.onNodeWithText(text).performScrollTo().assertIsDisplayed()
    }

    private fun pairedCycle() = HovorkaShadowUiState.PairedCycleSummary(
        glucoseMgdl = 180.1559,
        liveAlgorithm = "Oref1",
        liveRateUph = 1.85,
        liveDurationMinutes = 30,
        liveSmbUnits = 0.35,
        shadowRateUph = 0.75,
        shadowDurationMinutes = 15,
        shadowSmbUnits = 0.15,
        shadowValid = true,
        shadowTimedOut = false,
        shadowError = null,
        shadowLimitingFactor = "MAX_SAFE_BASAL",
        shadowSolverLatencyMs = 1.4,
        shadowWallClockMs = 2.2
    )

    private fun populatedState() = HovorkaShadowScreenState(
        pluginState = HovorkaShadowUiState(
            isActive = true,
            glucoseUnit = GlucoseUnit.MGDL,
            cyclesLogged = 12L,
            errorCount = 1L,
            timeoutCount = 2L,
            lastCycleTimeMs = 1_700_000_000_000L,
            lastCycle = pairedCycle(),
            archiveStats = ShadowArchiveStats(
                fileCount = 3,
                totalBytes = 2048L,
                latestFileName = "shadow-2026-12-28.ndjson"
            ),
            hovorkaDbRowCount = 42L,
            dbStockCompatible = false,
            lastExportPath = "/tmp/last-export.ndjson"
        ),
        lastCycleFormatted = "2026-12-28 12:00"
    )

    @Test
    fun emptyState_rendersStatusAndRollbackCards_andDisablesLogActions() {
        setScreen(HovorkaShadowScreenState())

        assertTextShown(context.getString(R.string.closedloop_shadow_section_status))
        assertTextShown(context.getString(R.string.closedloop_shadow_section_logs))
        assertTextShown(context.getString(R.string.closedloop_shadow_section_rollback))
        assertTextShown(context.getString(R.string.closedloop_shadow_state_stopped))
        compose.onNodeWithText(context.getString(R.string.closedloop_shadow_section_latest_cycle))
            .assertDoesNotExist()

        compose.onNodeWithText(exportLabel).performScrollTo().assertIsNotEnabled()
        compose.onNodeWithText(clearLabel).performScrollTo().assertIsNotEnabled()

        val unavailable = context.getString(R.string.closedloop_shadow_value_db_unavailable)
        compose.onAllNodesWithText(unavailable).assertCountEquals(2)
        compose.onNodeWithText(purgeLabel).performScrollTo().assertIsNotEnabled()
    }

    @Test
    fun populatedState_rendersPairedCycleLiveVsShadowAndLogs() {
        setScreen(populatedState())

        assertTextShown(context.getString(R.string.closedloop_shadow_state_running))
        assertTextShown("2026-12-28 12:00")
        assertTextShown("180 mg/dL")
        assertTextShown("Oref1")
        assertTextShown("1.85 U/h, 30 min")
        assertTextShown("0.35 U")
        assertTextShown(context.getString(R.string.closedloop_shadow_value_valid))
        assertTextShown("0.75 U/h, 15 min")
        assertTextShown("0.15 U")
        assertTextShown("MAX_SAFE_BASAL")
        assertTextShown("1.4 ms")
        assertTextShown("2.2 ms")

        assertTextShown("3")
        assertTextShown("2.0 KB")
        assertTextShown("shadow-2026-12-28.ndjson")
        assertTextShown("/tmp/last-export.ndjson")
        assertTextShown("42")
        assertTextShown(context.getString(R.string.closedloop_shadow_value_stock_incompatible))
    }

    @Test
    fun glucose_rendersInMmolPerLiter_whenUnitIsMmol() {
        val base = populatedState()
        setScreen(
            base.copy(
                pluginState = base.pluginState.copy(
                    glucoseUnit = GlucoseUnit.MMOL
                )
            )
        )

        assertTextShown("10.0 mmol/L")
        compose.onNodeWithText("180 mg/dL").assertDoesNotExist()
    }

    @Test
    fun glucose_rendersInMgPerDl_whenUnitIsMgdl() {
        val base = populatedState()
        setScreen(
            base.copy(
                pluginState = base.pluginState.copy(
                    glucoseUnit = GlucoseUnit.MGDL,
                    lastCycle = base.pluginState.lastCycle!!.copy(glucoseMgdl = 180.1559)
                )
            )
        )

        assertTextShown("180 mg/dL")
        compose.onNodeWithText("10.0 mmol/L").assertDoesNotExist()
    }

    @Test
    fun invalidShadowDecision_showsErrorInStatus() {
        val base = populatedState()
        setScreen(
            base.copy(
                pluginState = base.pluginState.copy(
                    lastCycle = base.pluginState.lastCycle!!.copy(
                        shadowValid = false,
                        shadowError = "solver failed"
                    )
                )
            )
        )

        assertTextShown("Invalid (solver failed)")
    }

    @Test
    fun exportButton_invokesOnExportLogs() {
        var exports = 0
        setScreen(populatedState(), onExportLogs = { exports++ })

        compose.onNodeWithText(exportLabel).performScrollTo().assertIsEnabled().performClick()

        assertThat(exports).isEqualTo(1)
    }

    @Test
    fun clearLogsButton_requiresConfirmation() {
        var clears = 0
        setScreen(populatedState(), onClearLogs = { clears++ })
        val dialogTitle = context.getString(R.string.closedloop_shadow_dialog_clear_title)
        val confirmLabel = context.getString(R.string.closedloop_dialog_confirm)
        val cancelLabel = context.getString(R.string.closedloop_dialog_cancel)

        compose.onNodeWithText(clearLabel).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(dialogTitle).assertIsDisplayed()
        assertThat(clears).isEqualTo(0)

        compose.onNodeWithText(cancelLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(clears).isEqualTo(0)

        compose.onNodeWithText(clearLabel).performScrollTo().performClick()
        compose.onNodeWithText(confirmLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(clears).isEqualTo(1)
    }

    @Test
    fun purgeRowsButton_requiresConfirmation_andShowsRollbackSummary() {
        var purges = 0
        val base = populatedState()
        val state = base.copy(
            pluginState = base.pluginState.copy(
                lastRollbackSummary = HovorkaShadowUiState.RollbackUiSummary(
                    exportedFilePath = "/tmp/rollback.ndjson",
                    purgedRowCount = 41L,
                    remainingRowsCount = 7L,
                    stockCompatible = true
                )
            )
        )
        setScreen(state, onPurgeDatabase = { purges++ })
        val dialogTitle = context.getString(R.string.closedloop_shadow_dialog_purge_title)
        val confirmLabel = context.getString(R.string.closedloop_dialog_confirm)
        val cancelLabel = context.getString(R.string.closedloop_dialog_cancel)

        assertTextShown("/tmp/rollback.ndjson")
        assertTextShown("41")
        assertTextShown("7")

        compose.onNodeWithText(purgeLabel).performScrollTo().assertIsEnabled().performClick()
        compose.onNodeWithText(dialogTitle).assertIsDisplayed()
        assertThat(purges).isEqualTo(0)

        compose.onNodeWithText(cancelLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(purges).isEqualTo(0)

        compose.onNodeWithText(purgeLabel).performScrollTo().performClick()
        compose.onNodeWithText(confirmLabel).performClick()
        compose.onNodeWithText(dialogTitle).assertDoesNotExist()
        assertThat(purges).isEqualTo(1)
    }

    @Test
    fun viewModel_reflectsHostStateUpdates_andFormatsLastCycleTime() {
        val host = FakeShadowControlSurface(
            HovorkaShadowUiState(
                lastCycleTimeMs = 1_700_000_000_000L,
                cyclesLogged = 4L
            )
        )
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), plainScope())

        val initial = awaitState(viewModel) { it.pluginState == host.state.value }
        assertThat(initial.pluginState.cyclesLogged).isEqualTo(4L)
        assertThat(initial.lastCycleFormatted).isEqualTo("2026-12-28 12:00")

        val updated = HovorkaShadowUiState(
            lastCycleTimeMs = 1_700_000_060_000L,
            cyclesLogged = 5L
        )
        host.state.value = updated

        val next = awaitState(viewModel) { it.pluginState == updated }
        assertThat(next.pluginState.cyclesLogged).isEqualTo(5L)
        assertThat(next.lastCycleFormatted).isEqualTo("2026-12-28 12:01")
    }

    @Test
    fun viewModel_onRefresh_invokesHost_clearsBusy_andIgnoresConcurrentCalls() {
        val host = FakeShadowControlSurface()
        val gate = CompletableDeferred<Unit>()
        host.refreshGate = gate
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), plainScope())

        viewModel.onRefresh()

        assertThat(host.refreshCalls).isEqualTo(1)
        val busyState = awaitState(viewModel) { it.isBusy }
        assertThat(busyState.isBusy).isTrue()

        viewModel.onRefresh()
        assertThat(host.refreshCalls).isEqualTo(1)

        gate.complete(Unit)

        val settled = awaitState(viewModel) { !it.isBusy }
        assertThat(settled.isBusy).isFalse()
    }

    @Test
    fun viewModel_onExportLogs_setsFormattedFeedback() {
        val host = FakeShadowControlSurface()
        val file = File("/tmp/shadow-export.ndjson")
        host.exportFile = file
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), plainScope())

        viewModel.onExportLogs { path -> "Exported shadow logs to $path" }

        val settled = awaitState(viewModel) { !it.isBusy && it.feedbackMessage != null }
        assertThat(host.exportCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage)
            .isEqualTo("Exported shadow logs to ${file.absolutePath}")
    }

    @Test
    fun viewModel_onClearLogs_setsFeedback() {
        val host = FakeShadowControlSurface()
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), plainScope())

        viewModel.onClearLogs("Cleared all shadow logs.")

        val settled = awaitState(viewModel) { !it.isBusy && it.feedbackMessage != null }
        assertThat(host.clearCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("Cleared all shadow logs.")
    }

    @Test
    fun viewModel_onPurgeDatabase_setsFormattedFeedback() {
        val host = FakeShadowControlSurface()
        host.rollbackReport = RollbackReport(
            exportedFile = File("/tmp/rollback.ndjson"),
            purgedRowCount = 5L,
            remainingRowsCount = 0L,
            remainingAlgorithms = setOf("AMA"),
            stockCompatible = true
        )
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), plainScope())

        viewModel.onPurgeDatabase { report -> "Purged ${report.purgedRowCount} rows" }

        val settled = awaitState(viewModel) { !it.isBusy && it.feedbackMessage != null }
        assertThat(host.purgeCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("Purged 5 rows")
    }

    @Test
    fun viewModel_onRefresh_surfacesError_clearsBusy_andKeepsScopeActive() {
        val host = FakeShadowControlSurface()
        host.refreshError = IllegalStateException("refresh boom")
        val scope = plainScope()
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), scope)

        viewModel.onRefresh()

        val settled = awaitState(viewModel) {
            !it.isBusy && it.feedbackMessage == "refresh boom"
        }
        assertThat(host.refreshCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("refresh boom")
        assertScopeRemainsActive(scope)
    }

    @Test
    fun viewModel_onExportLogs_surfacesError_clearsBusy_andKeepsScopeActive() {
        val host = FakeShadowControlSurface()
        host.exportError = IllegalStateException("export boom")
        val scope = plainScope()
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), scope)

        viewModel.onExportLogs { "unused" }

        val settled = awaitState(viewModel) {
            !it.isBusy && it.feedbackMessage == "export boom"
        }
        assertThat(host.exportCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("export boom")
        assertScopeRemainsActive(scope)
    }

    @Test
    fun viewModel_onClearLogs_surfacesError_clearsBusy_andKeepsScopeActive() {
        val host = FakeShadowControlSurface()
        host.clearError = IllegalStateException("clear boom")
        val scope = plainScope()
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), scope)

        viewModel.onClearLogs("should not be shown")

        val settled = awaitState(viewModel) {
            !it.isBusy && it.feedbackMessage == "clear boom"
        }
        assertThat(host.clearCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("clear boom")
        assertScopeRemainsActive(scope)
    }

    @Test
    fun viewModel_onPurgeDatabase_surfacesError_clearsBusy_andKeepsScopeActive() {
        val host = FakeShadowControlSurface()
        host.purgeError = IllegalStateException("purge boom")
        val scope = plainScope()
        val viewModel = HovorkaShadowViewModel(host, dateUtil(), scope)

        viewModel.onPurgeDatabase { "unused" }

        val settled = awaitState(viewModel) {
            !it.isBusy && it.feedbackMessage == "purge boom"
        }
        assertThat(host.purgeCalls).isEqualTo(1)
        assertThat(settled.feedbackMessage).isEqualTo("purge boom")
        assertScopeRemainsActive(scope)
    }

    private fun assertScopeRemainsActive(scope: CoroutineScope) {
        assertThat(scope.isActive).isTrue()
        var ranAfterFailure = false
        scope.launch { ranAfterFailure = true }
        assertThat(ranAfterFailure).isTrue()
    }

    private fun awaitState(
        viewModel: HovorkaShadowViewModel,
        timeoutMs: Long = 5_000,
        predicate: (HovorkaShadowScreenState) -> Boolean
    ): HovorkaShadowScreenState = runBlocking {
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

    private class FakeShadowControlSurface(
        initial: HovorkaShadowUiState = HovorkaShadowUiState()
    ) : HovorkaShadowControlSurface {

        val state = MutableStateFlow(initial)
        override val uiState: StateFlow<HovorkaShadowUiState> = state
        var refreshCalls = 0
        var exportCalls = 0
        var clearCalls = 0
        var purgeCalls = 0
        var refreshGate: CompletableDeferred<Unit>? = null
        var refreshError: Throwable? = null
        var exportError: Throwable? = null
        var clearError: Throwable? = null
        var purgeError: Throwable? = null
        var exportFile: File = File("/tmp/shadow-export.ndjson")
        var rollbackReport: RollbackReport = RollbackReport(
            exportedFile = File("/tmp/rollback.ndjson"),
            purgedRowCount = 0L,
            remainingRowsCount = 0L,
            remainingAlgorithms = emptySet(),
            stockCompatible = true
        )

        override suspend fun refreshStats() {
            refreshCalls++
            refreshGate?.await()
            refreshError?.let { throw it }
        }

        override suspend fun exportLogs(): File {
            exportCalls++
            exportError?.let { throw it }
            return exportFile
        }

        override suspend fun clearLogs() {
            clearCalls++
            clearError?.let { throw it }
        }

        override suspend fun purgeHovorkaDatabaseRows(): RollbackReport {
            purgeCalls++
            purgeError?.let { throw it }
            return rollbackReport
        }
    }
}
