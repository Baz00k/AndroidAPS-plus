package app.aaps.plus.home

import android.os.Process
import android.os.SystemClock
import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.extensions.round
import app.aaps.ui.compose.navigation.ElementAvailability
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn

data class PumpFacts(val initialized: Boolean, val suspended: Boolean, val reservoirEmpty: Boolean = false)

/**
 * What upstream's view models do not publish the way home needs it: their COB is 0 while it is not known, their carbs
 * required come up to 150 s after the loop asked and stay when its run is late, their insulin on board waits for the
 * graph's calculation, and they keep the state of the pump to themselves.
 */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class HomeViewModel(
    private val cache: OverviewDataCache,
    private val iobCobCalculator: IobCobCalculator,
    private val loop: Loop,
    private val persistenceLayer: PersistenceLayer,
    private val activePlugin: ActivePlugin,
    private val elementAvailability: ElementAvailability,
    private val dateUtil: DateUtil,
    private val rxBus: RxBus
) : ViewModel() {

    private fun every(ms: Long) = flow {
        while (true) {
            emit(Unit)
            delay(ms)
        }
    }

    /** Null until it is calculated. */
    val insulin: StateFlow<InsulinParts?> = merge(
        every(INSULIN_REFRESH_MS),
        cache.iobGraphFlow,
        persistenceLayer.observeChanges(BS::class),
        persistenceLayer.observeChanges(TB::class),
        persistenceLayer.observeChanges(EB::class)
    )
        .conflate()
        .map { readInsulin() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    // The loop sends EventLoopUpdateGui as soon as it has decided, before it talks to the pump.
    val carbs: StateFlow<Carbs> = merge(
        every(REFRESH_MS),
        rxBus.toFlow(EventLoopUpdateGui::class),
        cache.cobGraphFlow,
        cache.predictionsFlow,
        persistenceLayer.observeChanges(CA::class)
    ).map { readCarbs() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), Carbs(onBoard = null, required = null))

    val pump: StateFlow<PumpFacts> = merge(
        every(REFRESH_MS),
        rxBus.toFlow(EventInitializationChanged::class),
        rxBus.toFlow(EventPumpStatusChanged::class),
        cache.runningModeFlow
    ).map { readPump() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), readPump())

    /** The app of the current glucose source, null when it has none AAPS can open. */
    fun cgmApp(): ElementType? = listOf(ElementType.CGM_DEX, ElementType.CGM_XDRIP).firstOrNull(elementAvailability::isAvailable)

    /** Rounded before they are added, as upstream does. */
    private suspend fun readInsulin() = InsulinParts(
        bolus = iobCobCalculator.calculateIobFromBolus().round().iob,
        basal = iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended().round().basaliob
    )

    private suspend fun readCarbs() = Carbs(onBoard = iobCobCalculator.getCobInfo("Home").displayCob, required = carbsRequired())

    private suspend fun carbsRequired(): Int? {
        val lastRun = loop.currentRun(dateUtil.now()) ?: return null
        val required = lastRun.constraintsProcessed?.carbsReq?.takeIf { it > 0 } ?: return null
        val lastCarbs = persistenceLayer.getNewestCarbs()?.timestamp ?: 0L
        return required.takeIf { lastCarbs < lastRun.lastAPSRun }
    }

    private fun readPump(): PumpFacts {
        val pump = activePlugin.activePump
        val initialized = pump.isInitialized()
        return PumpFacts(
            initialized = initialized,
            suspended = pump.isSuspended(),
            // Many drivers start at 0 instead of null, and some restore "ready" and the time of the last connection from the previous run.
            reservoirEmpty = initialized && pump.lastDataTime.value >= appStartTime() && pump.reservoirLevel.value?.let { it.cU <= 0 } == true
        )
    }

    private fun appStartTime() = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - Process.getStartElapsedRealtime())

    private companion object {

        const val REFRESH_MS = 30_000L
        const val INSULIN_REFRESH_MS = 150_000L
        const val STOP_AFTER_MS = 5_000L
    }
}
