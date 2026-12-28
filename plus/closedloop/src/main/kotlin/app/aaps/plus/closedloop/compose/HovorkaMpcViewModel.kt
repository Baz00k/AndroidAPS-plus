package app.aaps.plus.closedloop.compose

import androidx.compose.runtime.Immutable
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.plus.closedloop.HovorkaMpcControlSurface
import app.aaps.plus.closedloop.HovorkaMpcUiState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@Immutable
data class HovorkaMpcScreenState(
    val pluginState: HovorkaMpcUiState = HovorkaMpcUiState(),
    val lastRunFormatted: String = "",
    val isRefreshing: Boolean = false
)

class HovorkaMpcViewModel(
    private val host: HovorkaMpcControlSurface,
    private val dateUtil: DateUtil,
    private val scope: CoroutineScope,
    private val aapsLogger: AAPSLogger? = null
) {

    private val isRefreshing = MutableStateFlow(false)
    private val errorMessage = MutableStateFlow<String?>(null)

    val uiState: StateFlow<HovorkaMpcScreenState> =
        combine(host.uiState, isRefreshing, errorMessage) { pluginState, refreshing, error ->
            val effectiveState = if (error != null) pluginState.copy(statusMessage = error) else pluginState
            screenState(effectiveState, refreshing)
        }.stateIn(
            scope = scope,
            started = SharingStarted.Eagerly,
            initialValue = screenState(host.uiState.value, refreshing = false)
        )

    fun onRefresh() {
        if (!isRefreshing.compareAndSet(expect = false, update = true)) return
        errorMessage.value = null
        scope.launch {
            try {
                host.invoke("UI", false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger?.error(LTag.APS, "HovorkaMpc UI refresh failed", e)
                errorMessage.value = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            } finally {
                isRefreshing.value = false
            }
        }
    }

    fun onInfusionSetChanged() {
        errorMessage.value = null
        scope.launch {
            try {
                host.markInfusionSetChanged()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger?.error(LTag.APS, "HovorkaMpc infusion set reset failed", e)
                errorMessage.value = e.message?.takeIf { it.isNotBlank() } ?: e.javaClass.simpleName
            }
        }
    }

    private fun screenState(pluginState: HovorkaMpcUiState, refreshing: Boolean) =
        HovorkaMpcScreenState(
            pluginState = pluginState,
            lastRunFormatted = pluginState.lastRunTimeMs?.let { dateUtil.dateAndTimeString(it) }.orEmpty(),
            isRefreshing = refreshing
        )
}
