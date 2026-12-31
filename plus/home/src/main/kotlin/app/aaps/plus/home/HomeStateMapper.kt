package app.aaps.plus.home

import app.aaps.core.data.iob.CobInfo
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.plus.home.graph.FORECAST_STEP_MS
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.forecastText
import app.aaps.ui.compose.main.MainUiState
import kotlin.math.roundToInt

/** The only code that reads what upstream's view models publish. */
@Suppress("LongParameterList")
fun homeState(
    now: Long,
    units: GlucoseUnit,
    bgInfo: BgInfoData?,
    graph: GraphData?,
    fromMgdl: (Double) -> String,
    clock: (time: Long) -> String,
    insulin: InsulinParts?,
    carbs: Carbs,
    therapy: Therapy,
    pump: PumpFacts,
    actions: HomeActions,
    main: MainUiState,
    scene: RunningScene?,
    notifications: List<AapsNotification>,
    hasCgmApp: Boolean,
    hasSourceScreen: Boolean,
    toFix: Int,
    automaticBolus: AutomaticBolus? = null
): HomeState = HomeState(
    forecast = graph?.let { forecast(now, bgInfo?.takeIf { shown -> shown.isIn(units) }, it, fromMgdl, clock) },
    glucose = glucose(now, if (units == GlucoseUnit.MMOL) GlucoseUnitLabel.MMOL else GlucoseUnitLabel.MGDL, bgInfo?.takeIf { it.isIn(units) }, hasCgmApp, hasSourceScreen),
    // Without a profile upstream leaves the temporary basals out of the sum, which would show too little.
    insulinOnBoard = insulin?.total?.takeIf { main.isProfileLoaded }?.withoutNegativeZero(),
    carbs = carbs,
    scene = scene,
    alerts = alerts(notifications, toFix),
    therapy = therapy,
    conditions = ActionConditions(
        profileActive = main.isProfileLoaded,
        runningMode = main.runningMode,
        pumpInitialized = pump.initialized,
        pumpSuspended = pump.suspended
    ),
    actions = actions,
    automaticBolus = automaticBolus
)

/** Carbs entered for later are known also while those on board are not. */
fun carbs(info: CobInfo, required: Int?) = Carbs(onBoard = info.displayCob, required = required, later = info.futureCarbs.roundToInt().takeIf { it > 0 })

/** [hasCard] is whether upstream has the values of a scene to change, which it has not without a profile. */
fun runningScene(now: Long, activeScene: ActiveSceneState?, hasCard: Boolean): RunningScene? = activeScene?.takeIf { it.isRunning(now) }?.let { scene ->
    // The clock ticks every 30 s, so a scene can have started after now.
    val minutesLeft = scene.remainingMs(maxOf(now, scene.activatedAt))?.let { T.msecs(it + T.mins(1).msecs() - 1).mins().toInt() }
    RunningScene(scene.scene.name, scene.activatedAt, minutesLeft, canChange = hasCard)
}

/**
 * After the user changed the unit, upstream's texts are in the old one until it has made them again. It writes mmol/L with
 * one decimal and mg/dL with none.
 */
private fun BgInfoData.isIn(units: GlucoseUnit): Boolean = bgText.all { it.isDigit() } == (units == GlucoseUnit.MGDL)

internal fun BgInfoData.isOld(now: Long): Boolean = isOutdated || isOldAge(readingAgeMinutes(timestamp, now))

private fun glucose(now: Long, unit: GlucoseUnitLabel, bgInfo: BgInfoData?, hasCgmApp: Boolean, hasSourceScreen: Boolean): Glucose {
    if (bgInfo == null) return Glucose.None(unit, hasSourceScreen)
    val age = readingAgeMinutes(bgInfo.timestamp, now)
    if (age == null || bgInfo.isOld(now)) return Glucose.Old(bgInfo.bgText, unit, age, hasCgmApp)
    return Glucose.Current(
        value = bgInfo.bgText,
        unit = unit,
        ageMinutes = age,
        range = when (bgInfo.bgRange) {
            BgRange.LOW      -> GlucoseRange.LOW
            BgRange.IN_RANGE -> GlucoseRange.IN_RANGE
            BgRange.HIGH     -> GlucoseRange.HIGH
        },
        trend = when (bgInfo.trendArrow) {
            TrendArrow.TRIPLE_UP,
            TrendArrow.DOUBLE_UP       -> Trend.RISING_FAST

            TrendArrow.SINGLE_UP       -> Trend.RISING
            TrendArrow.FORTY_FIVE_UP   -> Trend.RISING_SLOWLY
            TrendArrow.FLAT            -> Trend.STEADY
            TrendArrow.FORTY_FIVE_DOWN -> Trend.FALLING_SLOWLY
            TrendArrow.SINGLE_DOWN     -> Trend.FALLING

            TrendArrow.DOUBLE_DOWN,
            TrendArrow.TRIPLE_DOWN     -> Trend.FALLING_FAST

            TrendArrow.NONE, null      -> null
        },
        change = bgInfo.deltaText?.let(::signedChange)
    )
}

/**
 * The last point at most 3 h ahead, whatever part of the forecast the graph shows. The [graph] was read a little earlier, so
 * the age of its forecast and that of the reading are asked again. The first point has the time of the loop's run.
 */
private fun forecast(now: Long, bgInfo: BgInfoData?, graph: GraphData, fromMgdl: (Double) -> String, clock: (Long) -> String): Forecast? {
    val run = graph.forecast.firstOrNull() ?: return null
    if (bgInfo == null || bgInfo.isOld(now) || isLate(run.time, now)) return null
    val ahead = graph.forecast.filter { it.time > now && it.time <= now + FORECAST_REACH_MS }
    val last = ahead.lastOrNull() ?: return null
    // Counted in whole steps of the forecast, so that the time does not change with every minute since the run.
    val steps = (last.time - now + FORECAST_STEP_MS - 1) / FORECAST_STEP_MS
    return Forecast(
        value = forecastText(last.value, fromMgdl),
        minutesAhead = T.msecs(steps * FORECAST_STEP_MS).mins().toInt(),
        lowAt = ahead.firstOrNull { it.value < graph.lowMark }?.takeIf { bgInfo.bgRange != BgRange.LOW }?.let { clock(it.time) }
    )
}

/** Upstream signs a change that rounds to zero ("+0"). */
private fun signedChange(text: String): String =
    if (text.any { it.isDigit() && it.digitToInt() != 0 }) text.replace('-', MINUS) else text.trimStart('+', '-', MINUS)

internal fun Double.withoutNegativeZero(): Double = if ((this * 100).roundToInt() == 0) 0.0 else this

private val FORECAST_REACH_MS = T.hours(3).msecs()
private const val MINUS = '\u2212'
