package app.aaps.plus.home.graph

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.buildTargetLine
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plus.home.HomeIntKey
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

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
class HomeGraphViewModel(
    private val cache: OverviewDataCache,
    private val loop: Loop,
    private val persistenceLayer: PersistenceLayer,
    private val profileFunction: ProfileFunction,
    private val profileUtil: ProfileUtil,
    private val preferences: Preferences,
    private val dateUtil: DateUtil
) : ViewModel() {

    init {
        preferences.registerPreferences(HomeIntKey.entries)
    }

    /** The picture last shown. Coming back to home draws it in the first frame. */
    var scene: GraphScene? = null

    val storedRange: GraphRange get() = GraphRange.of(preferences.get(HomeIntKey.GraphHours))

    fun storeRange(range: GraphRange) = preferences.put(HomeIntKey.GraphHours, range.hours)

    private fun every(ms: Long) = flow {
        while (true) {
            emit(Unit)
            delay(ms)
        }
    }

    // Upstream publishes the middle of the target only, so its flows just say when to read again.
    private val target: StateFlow<List<TargetSpan>> = merge(every(TARGET_REFRESH_MS), cache.targetLineFlow, cache.tempTargetFlow, cache.profileFlow)
        .conflate()
        .map { readTarget() }
        .flowOn(Dispatchers.IO)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), emptyList())

    /** Null until it is known for the first time. */
    val data: StateFlow<GraphData?> = merge(
        every(REFRESH_MS),
        cache.bgReadingsFlow,
        cache.bucketedDataFlow,
        cache.predictionsFlow,
        cache.basalGraphFlow,
        cache.treatmentGraphFlow,
        cache.iobGraphFlow,
        cache.cobGraphFlow,
        preferences.observe(UnitDoubleKey.OverviewLowMark),
        preferences.observe(UnitDoubleKey.OverviewHighMark),
        target
    )
        .conflate()
        .map { readData() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    private fun readData(): GraphData = graphData(
        now = dateUtil.now(),
        lowMark = preferences.get(UnitDoubleKey.OverviewLowMark),
        highMark = preferences.get(UnitDoubleKey.OverviewHighMark),
        toMgdl = profileUtil::convertToMgdlDetect,
        readings = cache.bgReadingsFlow.value,
        buckets = cache.bucketedDataFlow.value,
        // From the loop itself: upstream's graph flow leaves out what is forecast below 40 mg/dL.
        forecast = loop.lastRun?.constraintsProcessed?.let { result -> result.predictions()?.let { LoopForecast(result.date, it) } },
        target = target.value,
        basal = cache.basalGraphFlow.value,
        treatments = cache.treatmentGraphFlow.value,
        insulinOnBoard = cache.iobGraphFlow.value.iob,
        carbsOnBoard = cache.cobGraphFlow.value.cob
    )

    private suspend fun readTarget(): List<TargetSpan> {
        val now = dateUtil.now()
        val end = now + AHEAD_MS
        val start = now - GraphData.HISTORY_MS
        val switches = persistenceLayer.getEffectiveProfileSwitchesFromTimeToTime(start, end, true).map { it.timestamp }.filter { it > start }
        val profiles = (listOf(start) + switches).mapNotNull { time -> profileFunction.getProfile(time)?.let { time to it } }
        val from = profiles.firstOrNull()?.first ?: return emptyList()
        fun profileAt(time: Long) = profiles.last { it.first <= time }.second
        val temporary = (persistenceLayer.getTemporaryTargetsActiveAt(from) + persistenceLayer.getTemporaryTargetDataFromTime(from, true)).distinctBy { it.id }
        val low = buildTargetLine(from, end, temporary.map { it.copy(highTarget = it.lowTarget) }, { profileAt(it).getTargetLowMgdl(it) }, { it })
        val high = buildTargetLine(from, end, temporary.map { it.copy(lowTarget = it.highTarget) }, { profileAt(it).getTargetHighMgdl(it) }, { it })
        val lows = Steps(low.map { GraphPoint(it.timestamp, it.value) }, end)
        val highs = Steps(high.map { GraphPoint(it.timestamp, it.value) }, end)
        return (low + high).map { it.timestamp }.distinct().sorted().zipWithNext { a, b -> TargetSpan(a, b, lows.at(a) ?: 0.0, highs.at(a) ?: 0.0) }
    }

    val mmol: Boolean get() = profileUtil.units == GlucoseUnit.MMOL

    private companion object {

        const val REFRESH_MS = 30_000L
        const val STOP_AFTER_MS = 5_000L
        val TARGET_REFRESH_MS = T.mins(30).msecs()

        /** Longer than any view reaches ahead, by more than the time to the next reading of the target. */
        val AHEAD_MS = T.hours(5).msecs()
    }
}
