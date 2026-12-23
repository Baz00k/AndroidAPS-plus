package app.aaps.plus.home.graph

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.buildTargetLine
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plus.home.HomeBooleanKey
import app.aaps.plus.home.HomeIntKey
import app.aaps.plus.home.HomeStringKey
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn

@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
@OptIn(ExperimentalCoroutinesApi::class)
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
        preferences.registerPreferences(HomeStringKey.entries)
        preferences.registerPreferences(HomeBooleanKey.entries)
    }

    private val storedLanes = preferences.observe(HomeStringKey.GraphLanes)
    private val storedForecasts = preferences.observe(HomeBooleanKey.OtherForecasts)

    val choices: StateFlow<GraphChoices> = combine(storedLanes, storedForecasts) { lanes, others -> GraphChoices(lanesFromJson(lanes), others) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, GraphChoices(lanesFromJson(storedLanes.value), storedForecasts.value))

    fun choose(choices: GraphChoices) {
        preferences.put(HomeStringKey.GraphLanes, lanesToJson(choices.lanes))
        preferences.put(HomeBooleanKey.OtherForecasts, choices.otherForecasts)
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
        target,
        choices.flatMapLatest { chosen -> (chosen.lanes.map(::changesOf) + flowOf(chosen)).merge() }
    )
        .conflate()
        .map { readData() }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), null)

    private fun changesOf(lane: LaneKind): Flow<Any> = when (lane) {
        LaneKind.IOB             -> cache.iobGraphFlow
        LaneKind.COB             -> cache.cobGraphFlow
        LaneKind.SENSITIVITY     -> cache.ratioGraphFlow
        LaneKind.DEVIATIONS      -> cache.deviationsGraphFlow
        LaneKind.INSULIN_EFFECT  -> cache.bgiGraphFlow
        LaneKind.ACTIVITY        -> cache.activityGraphFlow
        LaneKind.TOTAL_INSULIN   -> cache.absIobGraphFlow
        LaneKind.ISF             -> cache.varSensGraphFlow
        LaneKind.DEVIATION_SLOPE -> cache.devSlopeGraphFlow
        LaneKind.HEART_RATE      -> cache.heartRateGraphFlow
        LaneKind.STEPS           -> cache.stepsGraphFlow
    }

    private suspend fun readLane(lane: LaneKind): LaneSource {
        fun line(points: List<GraphDataPoint>, change: (Double) -> Double = { it }) = LaneSource(lane, listOf(points.map { GraphPoint(it.timestamp, change(it.value)) }))
        return when (lane) {
            LaneKind.IOB             -> line(cache.iobGraphFlow.value.iob)
            LaneKind.COB             -> line(cache.cobGraphFlow.value.cob)
            // Upstream stores how many percent it is above or below 100.
            LaneKind.SENSITIVITY     -> line(cache.ratioGraphFlow.value.ratio) { 100 + it }
            LaneKind.DEVIATIONS      -> LaneSource(lane, listOf(cache.deviationsGraphFlow.value.deviations.map { GraphPoint(it.timestamp, it.value) }))
            // Upstream's graph turns it over, so that a fall is above zero.
            LaneKind.INSULIN_EFFECT  -> line(cache.bgiGraphFlow.value.bgi) { 0.0 - it }
            LaneKind.ACTIVITY        -> line(cache.activityGraphFlow.value.activity) { it * MINUTES_PER_HOUR }
            LaneKind.TOTAL_INSULIN   -> line(cache.absIobGraphFlow.value.absIob)

            // Upstream's flow keeps the unit it was filled in, which a value does not tell: 30 mg/dL or 30 mmol/L.
            LaneKind.ISF             -> dateUtil.now().let { now ->
                LaneSource(lane, listOf(persistenceLayer.getVariableSensitivities(now - GraphData.HISTORY_MS, now).filter { it.valueMgdl > 0 }.map { GraphPoint(it.timestamp, it.valueMgdl) }.sortedBy { it.time }))
            }

            LaneKind.DEVIATION_SLOPE -> cache.devSlopeGraphFlow.value.let { slopes ->
                val unknown = slopes.dsMin.filter { it.value >= UNKNOWN_SLOPE }.map { it.timestamp }.toSet()
                fun known(points: List<GraphDataPoint>) = points.filter { it.timestamp !in unknown }.map { GraphPoint(it.timestamp, it.value) }
                LaneSource(lane, listOf(known(slopes.dsMin)), second = known(slopes.dsMax))
            }

            LaneKind.HEART_RATE      -> LaneSource(lane, cache.heartRateGraphFlow.value.segments.map { segment -> segment.map { GraphPoint(it.timestamp, it.value) } })
            LaneKind.STEPS           -> line(cache.stepsGraphFlow.value.steps)
        }
    }

    private suspend fun readData(): GraphData = graphData(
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
        carbsOnBoard = cache.cobGraphFlow.value.cob,
        withOtherForecasts = choices.value.otherForecasts,
        lanes = choices.value.lanes.map { readLane(it) }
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
        const val MINUTES_PER_HOUR = 60

        /** What the calculation starts from when it has no hour of data to find a slope in. */
        const val UNKNOWN_SLOPE = 999.0
        val TARGET_REFRESH_MS = T.mins(30).msecs()

        /** Longer than any view reaches ahead, by more than the time to the next reading of the target. */
        val AHEAD_MS = T.hours(5).msecs()
    }
}
