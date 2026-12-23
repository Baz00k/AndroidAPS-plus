package app.aaps.plus.home

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.ui.compose.main.MainUiState
import app.aaps.ui.compose.overview.chips.IobUiState
import kotlin.math.roundToInt

/** The only code that reads what upstream's view models publish. */
@Suppress("LongParameterList")
fun homeState(
    now: Long,
    units: GlucoseUnit,
    bgInfo: BgInfoData?,
    iob: IobUiState,
    carbs: Carbs,
    therapy: Therapy,
    pump: PumpFacts,
    actions: HomeActions,
    main: MainUiState,
    activeScene: ActiveSceneState?,
    sceneExpired: Boolean,
    notifications: List<AapsNotification>,
    hasCgmApp: Boolean,
    hasSourceScreen: Boolean,
    moreNeedsAttention: Boolean
): HomeState = HomeState(
    glucose = glucose(now, if (units == GlucoseUnit.MMOL) GlucoseUnitLabel.MMOL else GlucoseUnitLabel.MGDL, bgInfo, hasCgmApp, hasSourceScreen),
    // Without a profile upstream leaves the temporary basals out of the sum, which would show too little.
    insulinOnBoard = iob.iobTotal.takeIf { iob.text.isNotEmpty() && main.isProfileLoaded }?.withoutNegativeZero(),
    carbs = carbs,
    scene = activeScene?.takeUnless { sceneExpired }?.let { scene ->
        // The clock ticks every 30 s, so a scene can have started after now.
        RunningScene(scene.scene.name, scene.remainingMs(maxOf(now, scene.activatedAt))?.let { T.msecs(it + T.mins(1).msecs() - 1).mins().toInt() })
    },
    alerts = Alerts(notifications.size, urgent = notifications.any { it.level == NotificationLevel.URGENT }),
    therapy = therapy,
    conditions = ActionConditions(
        profileActive = main.isProfileLoaded,
        runningMode = main.runningMode,
        pumpInitialized = pump.initialized,
        pumpSuspended = pump.suspended
    ),
    actions = actions,
    moreNeedsAttention = moreNeedsAttention
)

private fun BgInfoData.ageMinutes(now: Long): Long = T.msecs((now - timestamp).coerceAtLeast(0)).mins()

internal fun BgInfoData.isOld(now: Long): Boolean = isOutdated || ageMinutes(now) >= Constants.OLD_BG_MINUTES

private fun glucose(now: Long, unit: GlucoseUnitLabel, bgInfo: BgInfoData?, hasCgmApp: Boolean, hasSourceScreen: Boolean): Glucose {
    if (bgInfo == null) return Glucose.None(unit, hasSourceScreen)
    val age = bgInfo.ageMinutes(now)
    if (bgInfo.isOld(now)) return Glucose.Old(bgInfo.bgText, unit, age.toInt(), hasCgmApp)
    return Glucose.Current(
        value = bgInfo.bgText,
        unit = unit,
        ageMinutes = age.toInt(),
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

/** Upstream signs a change that rounds to zero ("+0"). */
private fun signedChange(text: String): String =
    if (text.any { it.isDigit() && it.digitToInt() != 0 }) text.replace('-', MINUS) else text.trimStart('+', '-', MINUS)

internal fun Double.withoutNegativeZero(): Double = if ((this * 100).roundToInt() == 0) 0.0 else this

private const val MINUS = '\u2212'
