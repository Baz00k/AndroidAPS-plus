package app.aaps.plus.home

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.TB
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.ProfileDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetState
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.rx.events.EventNewOpenLoopNotification
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.objects.extensions.convertedToAbsolute
import app.aaps.core.objects.profile.ProfileSealed
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transformLatest

/** The facts behind the target, loop and profile cards. Upstream's view models publish them as finished texts, without the basal rate. */
@OptIn(ExperimentalCoroutinesApi::class)
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class TherapyViewModel(
    private val cache: OverviewDataCache,
    private val loop: Loop,
    private val persistenceLayer: PersistenceLayer,
    private val processedTbrEbData: ProcessedTbrEbData,
    private val profileFunction: ProfileFunction,
    private val dateUtil: DateUtil,
    rxBus: RxBus
) : ViewModel() {

    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(REFRESH_MS)
        }
    }

    private val basal = merge(
        ticker,
        persistenceLayer.observeChanges(TB::class),
        persistenceLayer.observeChanges(EB::class),
        cache.profileFlow
    ).map { readBasal() }

    private val loopRun = merge(
        ticker,
        rxBus.toFlow(EventLoopUpdateGui::class),
        rxBus.toFlow(EventNewOpenLoopNotification::class)
    ).map { readLoopRun() }

    val facts: StateFlow<TherapyFacts> = combine(
        cache.tempTargetFlow.keptCurrent(cache::refreshTempTarget) { it.timestamp to it.duration }.map { it?.let { data -> readTarget(data) } },
        cache.runningModeFlow.keptCurrent(cache::refreshRunningMode) { it.timestamp to it.duration },
        cache.profileFlow.keptCurrent(cache::refreshProfile) { it.timestamp to it.duration }.map { it?.let { data -> readProfile(data) } },
        basal,
        loopRun,
        ::TherapyFacts
    ).stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), TherapyFacts())

    /** Upstream reads these again when the database changes, but not when a record ends or the profile goes to its next hour. */
    private fun <T> StateFlow<T?>.keptCurrent(refresh: () -> Unit, time: (T) -> Pair<Long, Long>): Flow<T?> = transformLatest { data ->
        emit(data)
        if (data == null) return@transformLatest
        val (timestamp, duration) = time(data)
        fun left() = if (hasEnd(duration)) timestamp + duration - dateUtil.now() else REFRESH_MS
        // It ended while nobody looked. Only once, as the same record can come back.
        if (left() <= 0) refresh()
        while (true) {
            val left = left()
            delay(if (left in 1 until REFRESH_MS) left else REFRESH_MS)
            refresh()
        }
    }

    private suspend fun readBasal(): BasalFacts? {
        val now = dateUtil.now()
        val profile = profileFunction.getProfile()
        val temporary = processedTbrEbData.getTempBasalIncludingConvertedExtended(now)
        val rate = when {
            temporary == null                             -> profile?.getBasal(now)
            profile != null                               -> temporary.convertedToAbsolute(now, profile)
            temporary.isAbsolute || temporary.rate == 0.0 -> temporary.rate
            else                                          -> null
        } ?: return null
        return BasalFacts(rate, profile?.getBasal(now), temporary != null)
    }

    /** Upstream's flow does not say which record it shows, and the newest one can be another by now. */
    private suspend fun readTarget(data: TempTargetDisplayData): TargetFacts {
        val record = if (data.state == TempTargetState.ACTIVE) persistenceLayer.getTemporaryTargetActiveAt(dateUtil.now()) else null
        return TargetFacts(data, record?.takeIf { it.timestamp == data.timestamp }?.id)
    }

    private suspend fun readProfile(data: ProfileDisplayData): ProfileFacts {
        if (!data.isLoaded) return ProfileFacts.None
        val timeShift = (profileFunction.getProfile() as? ProfileSealed.EPS)?.value?.originalTimeshift ?: 0L
        return ProfileFacts.Running(profileFunction.getOriginalProfileName(), data.percentage, timeShift, data.timestamp, data.duration)
    }

    private fun readLoopRun(): LoopRunFacts? = loop.lastRun?.let { LoopRunFacts(it.lastAPSRun, suggestion(it.constraintsProcessed)) }

    private fun suggestion(result: APSResult?): Suggestion = when {
        result == null || !result.isTempBasalRequested || result.usePercent -> Suggestion.Other
        result.rate == 0.0 && result.duration == 0                          -> Suggestion.EndTemporaryBasal
        else                                                                -> Suggestion.Rate(result.rate, result.duration)
    }

    private companion object {

        const val REFRESH_MS = 30_000L
        const val STOP_AFTER_MS = 5_000L
    }
}
