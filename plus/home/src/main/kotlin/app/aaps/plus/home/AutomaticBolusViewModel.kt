package app.aaps.plus.home

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.BS
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.queue.CommandQueue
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
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flowOf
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
    private val persistenceLayer: PersistenceLayer
) : ViewModel() {

    private class Record(val id: Long, val amount: Double)

    /** [before] is the newest record from before the bolus, null when that is not known. */
    private class Followed(val bolus: AutomaticBolus?, val before: Record?, val stops: Int)

    private val stops = MutableStateFlow(0)

    private val records: Flow<Record> = persistenceLayer.observeChanges(BS::class).map { }.onStart { emit(Unit) }
        .map { persistenceLayer.getNewestBolusOfType(BS.Type.SMB)?.let { Record(it.id, it.amount) } ?: Record(id = 0, amount = 0.0) }

    private val newestRecord: StateFlow<Record?> = records.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    // Eagerly: what is known of a running bolus must outlive a look at another app.
    val bolus: StateFlow<AutomaticBolus?> = combine(bolusProgressData.state, commandQueue.smbBeingDelivered, stops, ::Triple)
        .runningFold(null as Followed?) { last, (progress, delivering, stops) ->
            val bolus = last?.bolus.next(progress, delivering, stopAsked = stops > 0) { bolusProgressData.ch.fromPump(it.delivered, it.isPriming) }
            val before = when {
                // A bolus that already runs may have its record already.
                last == null                                                                               -> null
                last.bolus == null || last.bolus is AutomaticBolus.Ended && bolus !is AutomaticBolus.Ended -> newestRecord.value
                else                                                                                       -> last.before
            }
            Followed(bolus, before, stops)
        }
        .filterNotNull()
        .onEach { if (it.bolus is AutomaticBolus.Ended) stops.value = 0 }
        .distinctUntilChanged { old, new -> old.bolus == new.bolus && old.stops == new.stops }
        .transformLatest { followed ->
            when (val bolus = followed.bolus) {
                is AutomaticBolus.Ended           -> emitAll(recorded(bolus, followed.before))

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

    // By id, not by time: a pump may date the record by its own clock. A record keeps its id when it is corrected.
    private fun recorded(ended: AutomaticBolus.Ended, before: Record?): Flow<AutomaticBolus> =
        if (before == null) flowOf(ended)
        else records.map { newest -> ended.copy(recorded = newest.takeIf { it.id > before.id }?.amount) }

    private companion object {

        const val PROGRESS_LOST_AFTER_MS = 1_000L
        const val STOP_AGAIN_AFTER_MS = 1_000L
    }
}
