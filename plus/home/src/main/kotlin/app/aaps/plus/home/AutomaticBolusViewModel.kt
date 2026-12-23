package app.aaps.plus.home

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BS
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.utils.DateUtil
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** Follows the bolus of the loop from the queue until its record. */
@OptIn(ExperimentalCoroutinesApi::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class AutomaticBolusViewModel(
    private val bolusProgressData: BolusProgressData,
    private val commandQueue: CommandQueue,
    private val persistenceLayer: PersistenceLayer,
    private val dateUtil: DateUtil
) : ViewModel() {

    private class Followed(val bolus: AutomaticBolus?, val since: Long, val stops: Int)

    private val stops = MutableStateFlow(0)

    // Eagerly: what is known of a running bolus must outlive a look at another app.
    val bolus: StateFlow<AutomaticBolus?> = combine(bolusProgressData.state, commandQueue.smbBeingDelivered, stops, ::Triple)
        .runningFold(Followed(null, 0L, 0)) { last, (progress, delivering, stops) ->
            val bolus = last.bolus.next(progress, delivering, stopAsked = stops > 0) { bolusProgressData.ch.fromPump(it.delivered, it.isPriming) }
            val begins = last.bolus == null || last.bolus is AutomaticBolus.Ended && bolus !is AutomaticBolus.Ended
            Followed(bolus, if (begins) dateUtil.now() else last.since, stops)
        }
        .onEach { if (it.bolus is AutomaticBolus.Ended) stops.value = 0 }
        .distinctUntilChanged { old, new -> old.bolus == new.bolus && old.stops == new.stops }
        .transformLatest { followed ->
            when (val bolus = followed.bolus) {
                is AutomaticBolus.Ended           -> emitAll(recorded(bolus, followed.since))

                // At the end of every bolus the progress goes a moment before the queue is done with it.
                is AutomaticBolus.ProgressUnknown -> {
                    delay(PROGRESS_LOST_AFTER_MS)
                    emit(bolus)
                }

                is AutomaticBolus.StopSent        -> {
                    emit(bolus)
                    delay(STOP_AGAIN_AFTER_MS)
                    emit(bolus.copy(again = true))
                }

                else                              -> emit(bolus)
            }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun stop() {
        commandQueue.cancelAllBoluses(null)
        // After the call, which takes the progress away: a progress that is there later is of a new bolus.
        if (commandQueue.smbBeingDelivered.value) stops.value++
    }

    private fun recorded(ended: AutomaticBolus.Ended, since: Long): Flow<AutomaticBolus> =
        persistenceLayer.observeChanges(BS::class).map { }.onStart { emit(Unit) }.map {
            val record = persistenceLayer.getNewestBolusOfType(BS.Type.SMB)?.takeIf { it.timestamp >= since - RECORD_BEFORE_MS }
            ended.copy(recorded = record?.amount)
        }

    private companion object {

        const val PROGRESS_LOST_AFTER_MS = 1_000L
        const val STOP_AGAIN_AFTER_MS = 1_000L

        /** Pumps may date the record at the loop's decision, shortly before the queue announces the bolus. Two automatic boluses are a minute apart at least. */
        val RECORD_BEFORE_MS = T.secs(30).msecs()
    }
}
