package app.aaps.plus.closedloop.compose

import androidx.compose.runtime.Immutable
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plus.closedloop.rollback.RollbackReport
import app.aaps.plus.closedloop.shadow.HovorkaShadowControlSurface
import app.aaps.plus.closedloop.shadow.HovorkaShadowUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class HovorkaShadowScreenState(
    val pluginState: HovorkaShadowUiState = HovorkaShadowUiState(),
    val lastCycleFormatted: String = "",
    val isBusy: Boolean = false,
    val feedbackMessage: String? = null
)

class HovorkaShadowViewModel(
    private val host: HovorkaShadowControlSurface,
    private val dateUtil: DateUtil,
    private val scope: CoroutineScope,
    private val aapsLogger: AAPSLogger? = null
) {

    private val isBusy = MutableStateFlow(false)
    private val feedbackMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<HovorkaShadowScreenState> =
        combine(host.uiState, isBusy, feedbackMessage) { pluginState, busy, feedback ->
            screenState(pluginState, busy, feedback)
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = screenState(host.uiState.value, busy = false, feedback = null)
        )

    fun onRefresh() {
        launchAction("refresh") {
            host.refreshStats()
        }
    }

    fun onExportLogs(formatSuccess: (String) -> String) {
        launchAction("log export") {
            val file = host.exportLogs()
            feedbackMessage.value = formatSuccess(file.absolutePath)
        }
    }

    fun onClearLogs(successMessage: String) {
        launchAction("log clear") {
            host.clearLogs()
            feedbackMessage.value = successMessage
        }
    }

    fun onPurgeDatabase(formatResult: (RollbackReport) -> String) {
        launchAction("database rollback") {
            val report = host.purgeHovorkaDatabaseRows()
            feedbackMessage.value = formatResult(report)
        }
    }

    private fun launchAction(logLabel: String, action: suspend () -> Unit) {
        if (!isBusy.compareAndSet(expect = false, update = true)) return
        feedbackMessage.value = null
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger?.error(LTag.APS, "HovorkaShadow $logLabel failed", e)
                feedbackMessage.value = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            } finally {
                isBusy.value = false
            }
        }
    }

    private fun screenState(
        pluginState: HovorkaShadowUiState,
        busy: Boolean,
        feedback: String?
    ) = HovorkaShadowScreenState(
        pluginState = pluginState,
        lastCycleFormatted = pluginState.lastCycleTimeMs?.let { dateUtil.dateAndTimeString(it) }.orEmpty(),
        isBusy = busy,
        feedbackMessage = feedback
    )
}
