package app.aaps.plus.home.shots

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.plus.home.ActionConditions
import app.aaps.plus.home.Alert
import app.aaps.plus.home.AlertUrgency
import app.aaps.plus.home.Alerts
import app.aaps.plus.home.AutomaticBolus
import app.aaps.plus.home.Basal
import app.aaps.plus.home.BasalChange
import app.aaps.plus.home.Carbs
import app.aaps.plus.home.Glucose
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.HomeActions
import app.aaps.plus.home.HomeState
import app.aaps.plus.home.LastRun
import app.aaps.plus.home.LoopMode
import app.aaps.plus.home.LoopState
import app.aaps.plus.home.ProfileState
import app.aaps.plus.home.R
import app.aaps.plus.home.RunningScene
import app.aaps.plus.home.Suggestion
import app.aaps.plus.home.Supply
import app.aaps.plus.home.SupplyChange
import app.aaps.plus.home.SupplyKind
import app.aaps.plus.home.SupplyLevel
import app.aaps.plus.home.Target
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.Therapy
import app.aaps.plus.home.TimeLeft
import app.aaps.plus.home.Trend
import app.aaps.plus.home.exampleActions
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.Lane
import app.aaps.plus.home.graph.LaneKind
import app.aaps.plus.home.graph.Steps
import app.aaps.plus.home.graph.TargetSpan
import java.util.Locale
import kotlin.math.abs
import app.aaps.core.ui.R as CoreUiR

/** One picture's content: [home] for the cards and [graph] for the graph, both of the same day. */
internal class Shot(val home: HomeState, val graph: GraphData)

private val quietLunch = Meal(-161, 42.0, 3.8)
private val calmDay = DayPlan(quietLunch, glucose = 124, change = 0)
private val mealDay = DayPlan(Meal(-62, 62.0, 2.5), glucose = 212, change = 9, rule = after(-32, LoopRule.HIGH_BASAL))

/** The names are those of `--states`, in the order they are drawn. */
internal val shotStates: Map<String, (mmol: Boolean) -> Shot> = mapOf(
    "calm" to { mmol -> shot(mmol, simulate(calmDay)) },
    "meal" to { mmol -> shot(mmol, simulate(mealDay)) },
    "low" to { mmol -> shot(mmol, simulate(DayPlan(Meal(-148, 40.0, 4.6), glucose = 62, change = -8, exercise = 1.5, rule = after(-37, LoopRule.NO_BASAL)))) },
    "target" to { mmol ->
        val activity = DayPlan(quietLunch, glucose = 131, change = -2, rule = { if (it > -21) LoopRule.NO_BASAL else LoopRule.CLOSED })
        shot(mmol, simulate(activity), temporary = TemporaryTarget(140.0, from = -21, minutes = 60))
    },
    "old" to { mmol ->
        shot(mmol, simulate(DayPlan(quietLunch, glucose = 124, change = 0, lastReading = -23, rule = after(-23, LoopRule.PROFILE_ONLY)))) { copy(carbs = Carbs(null, null), therapy = therapy.copy(loop = therapy.loop.copy(lastRun = LastRun.Late(22)))) }
    },
    "suspended" to { mmol ->
        shot(mmol, simulate(calmDay.with(after(-15, LoopRule.PROFILE_ONLY))), forecast = false) { inMode(LoopMode.SUSPENDED_BY_USER, RM.Mode.SUSPENDED_BY_USER, minutesLeft = 45) }
    },
    "disconnected" to { mmol ->
        shot(mmol, simulate(calmDay.with(after(-30, LoopRule.NO_BASAL))), forecast = false) { inMode(LoopMode.DISCONNECTED, RM.Mode.DISCONNECTED_PUMP, minutesLeft = 30) }
    },
    "pump-not-ready" to { mmol ->
        shot(mmol, simulate(calmDay), forecast = false) {
            copy(
                therapy = therapy.copy(loop = therapy.loop.copy(pumpReady = false), basal = Basal.Unknown),
                conditions = conditions.copy(pumpInitialized = false),
                alerts = alerts.copy(toFix = 1)
            )
        }
    },
    "no-profile" to { mmol ->
        val day = shot(mmol, simulate(calmDay.with { LoopRule.PROFILE_ONLY }), forecast = false) {
            copy(
                insulinOnBoard = null,
                carbs = Carbs(null, null),
                therapy = therapy.copy(target = Target(null, TargetSource.Profile), loop = therapy.loop.copy(lastRun = LastRun.NotYet), basal = Basal.Unknown, profile = ProfileState.None),
                conditions = conditions.copy(profileActive = false)
            )
        }
        Shot(day.home, day.graph.copy(target = emptyList(), basal = Steps.None, profileBasal = Steps.None, carbsOnBoard = emptyList(), insulinOnBoard = emptyList(), lanes = listOf(Lane(LaneKind.IOB, emptyList()))))
    },
    "no-glucose" to { mmol ->
        val day = shot(mmol, simulate(calmDay.with { LoopRule.PROFILE_ONLY }), forecast = false) {
            copy(glucose = Glucose.None(glucose.unit, hasSourceScreen = true), carbs = Carbs(null, null), therapy = therapy.copy(loop = therapy.loop.copy(lastRun = LastRun.NotYet)))
        }
        Shot(day.home, day.graph.copy(glucose = emptyList(), old = true, carbsOnBoard = emptyList()))
    },
    "open-loop" to { mmol ->
        shot(mmol, simulate(calmDay.with { LoopRule.PROFILE_ONLY })) {
            inMode(LoopMode.OPEN, RM.Mode.OPEN_LOOP, minutesLeft = null).let { it.copy(therapy = it.therapy.copy(loop = it.therapy.loop.copy(suggestion = Suggestion.Rate(0.45, 30)))) }
        }
    },
    "bolus" to { mmol -> shot(mmol, simulate(mealDay)) { copy(automaticBolus = AutomaticBolus.Running(0.5, given = 0.2, complete = false)) } },
    "supplies" to { mmol ->
        shot(mmol, simulate(calmDay)) {
            copy(
                therapy = therapy.copy(
                    supplies = listOf(
                        Supply(SupplyKind.RESERVOIR, "12 U", SupplyLevel.CRITICAL, R.string.home_almost_empty, SupplyChange.FILL),
                        Supply(SupplyKind.CANNULA, "3d4h", SupplyLevel.CRITICAL, R.string.home_overdue, SupplyChange.CANNULA),
                        Supply(SupplyKind.SENSOR, "9d20h", SupplyLevel.WARNING, R.string.home_due_soon, SupplyChange.SENSOR),
                        Supply(SupplyKind.PUMP_BATTERY, "64%", change = SupplyChange.PUMP_BATTERY)
                    )
                )
            )
        }
    },
    "long-names" to { mmol ->
        shot(mmol, simulate(calmDay)) {
            inMode(LoopMode.LOW_SUSPEND, RM.Mode.CLOSED_LOOP_LGS, minutesLeft = null).let {
                it.copy(
                    therapy = it.therapy.copy(
                        target = Target("${inUnit(99.0, mmol)}–${inUnit(110.0, mmol)}", TargetSource.Loop),
                        profile = ProfileState.Active("Weekend with long hiking tours", percent = 120, shiftHours = 0, minutesLeft = 320)
                    )
                )
            }
        }
    },
    "super-bolus" to { mmol ->
        shot(mmol, simulate(calmDay.with(after(-15, LoopRule.NO_BASAL)))) {
            inMode(LoopMode.SUPER_BOLUS, RM.Mode.SUPER_BOLUS, minutesLeft = 105).let {
                it.copy(therapy = it.therapy.copy(profile = ProfileState.Active("Weekend sport", percent = 120, shiftHours = 0, minutesLeft = null)))
            }
        }
    },
    "everything" to { mmol ->
        shot(mmol, simulate(mealDay), temporary = TemporaryTarget(140.0, from = -35, minutes = 60, scene = "Exercise")) {
            copy(
                scene = RunningScene("Exercise", minutesLeft = 25),
                automaticBolus = AutomaticBolus.Running(0.5, given = 0.2, complete = false),
                therapy = therapy.copy(
                    profile = ProfileState.Active("Weekend sport", percent = 120, shiftHours = 0, minutesLeft = 120),
                    supplies = listOf(
                        Supply(SupplyKind.RESERVOIR, "12 U", SupplyLevel.CRITICAL, R.string.home_almost_empty, SupplyChange.FILL),
                        Supply(SupplyKind.CANNULA, "2d16h", SupplyLevel.WARNING, R.string.home_due_soon, SupplyChange.CANNULA),
                        Supply(SupplyKind.SENSOR, "8d20h", SupplyLevel.WARNING, R.string.home_due_soon, SupplyChange.SENSOR)
                    )
                ),
                alerts = Alerts(
                    listOf(
                        Alert(NotificationId.PUMP_UNREACHABLE, "Pump unreachable", AlertUrgency.URGENT),
                        Alert(NotificationId.PUMP_WARNING, "Pump battery low", AlertUrgency.WARNING),
                        Alert(NotificationId.SENSOR_CHANGE_DETECTED, "Sensor change detected", AlertUrgency.INFO)
                    ),
                    toFix = 1
                ),
                actions = HomeActions(actions.entries, listOf("bolus_wizard", "treatment", "temp_target_management", "calibration"))
            )
        }
    }
)

private class TemporaryTarget(val mgdl: Double, val from: Int, val minutes: Int, val scene: String? = null)

private fun after(minute: Int, rule: LoopRule): (Int) -> LoopRule = { if (it > minute) rule else LoopRule.CLOSED }

private fun DayPlan.with(rule: (Int) -> LoopRule) = DayPlan(lunch, glucose, change, lastReading, exercise, target, rule)

private fun HomeState.inMode(mode: LoopMode, running: RM.Mode, minutesLeft: Int?) =
    copy(therapy = therapy.copy(loop = therapy.loop.copy(mode = mode, minutesLeft = minutesLeft)), conditions = conditions.copy(runningMode = running))

private fun shot(mmol: Boolean, day: ShotDay, temporary: TemporaryTarget? = null, forecast: Boolean = true, change: HomeState.() -> HomeState = { this }): Shot {
    val last = day.glucose.last()
    val delta = last.value - day.glucose[day.glucose.size - 2].value
    val age = ((SHOT_NOW - last.time) / 60_000).toInt()
    val old = age >= 9
    val unit = if (mmol) GlucoseUnitLabel.MMOL else GlucoseUnitLabel.MGDL
    val rate = day.basal.points.last().value
    val normal = day.profileBasal.points.last().value
    val home = HomeState(
        glucose = if (old) Glucose.Old(inUnit(last.value, mmol), unit, age, hasCgmApp = true) else Glucose.Current(
            value = inUnit(last.value, mmol),
            unit = unit,
            ageMinutes = age,
            range = if (last.value < LOW) GlucoseRange.LOW else if (last.value > HIGH) GlucoseRange.HIGH else GlucoseRange.IN_RANGE,
            trend = when {
                delta >= 15  -> Trend.RISING_FAST
                delta >= 8   -> Trend.RISING
                delta >= 5   -> Trend.RISING_SLOWLY
                delta <= -15 -> Trend.FALLING_FAST
                delta <= -8  -> Trend.FALLING
                delta <= -5  -> Trend.FALLING_SLOWLY
                else         -> Trend.STEADY
            },
            change = signed(delta, mmol)
        ),
        insulinOnBoard = day.insulinOnBoard.last().value,
        carbs = Carbs(day.carbsOnBoard.last().value, day.carbsRequired),
        scene = null,
        therapy = Therapy(
            target = if (temporary == null) Target("${inUnit(100.0, mmol)}–${inUnit(110.0, mmol)}", TargetSource.Profile) else {
                val left = temporary.from + temporary.minutes
                Target(inUnit(temporary.mgdl, mmol), TargetSource.Temporary(CoreUiR.string.activity, temporary.scene, TimeLeft(left, left / temporary.minutes.toFloat())))
            },
            loop = LoopState(LoopMode.CLOSED, minutesLeft = null, lastRun = null, suggestion = null),
            basal = if (rate == 0.0) Basal.Zero else Basal.Rate(rate, if (rate > normal) BasalChange.INCREASED else if (rate < normal) BasalChange.REDUCED else null),
            profile = ProfileState.Active("Everyday", percent = 100, shiftHours = 0, minutesLeft = null),
            supplies = listOf(
                Supply(SupplyKind.RESERVOIR, "148 U", change = SupplyChange.FILL),
                Supply(SupplyKind.CANNULA, "1d2h", change = SupplyChange.CANNULA),
                Supply(SupplyKind.SENSOR, "3d5h", change = SupplyChange.SENSOR)
            )
        ),
        alerts = Alerts(emptyList(), toFix = 0),
        conditions = ActionConditions(profileActive = true, runningMode = RM.Mode.CLOSED_LOOP, pumpInitialized = true, pumpSuspended = false),
        actions = exampleActions
    )
    val graph = GraphData(
        now = SHOT_NOW,
        lowMark = LOW,
        highMark = HIGH,
        glucose = listOf(day.glucose),
        old = old,
        forecast = if (forecast && !old) day.forecast else emptyList(),
        target = targetSpans(temporary),
        basal = day.basal,
        profileBasal = day.profileBasal,
        boluses = day.boluses,
        carbs = day.carbs,
        insulinOnBoard = day.insulinOnBoard,
        carbsOnBoard = day.carbsOnBoard.filter { !old || it.time <= last.time },
        lanes = listOf(Lane(LaneKind.IOB, listOf(day.insulinOnBoard)))
    )
    return Shot(home.change(), graph)
}

private fun targetSpans(temporary: TemporaryTarget?): List<TargetSpan> {
    fun usual(from: Int, to: Int) = TargetSpan(at(from), at(to), 100.0, 110.0)
    if (temporary == null) return listOf(usual(-1440, 180))
    val end = temporary.from + temporary.minutes
    return listOf(usual(-1440, temporary.from), TargetSpan(at(temporary.from), at(end), temporary.mgdl, temporary.mgdl), usual(end, 180))
}

internal fun inUnit(mgdl: Double, mmol: Boolean): String = String.format(Locale.US, if (mmol) "%.1f" else "%.0f", if (mmol) mgdl * Constants.MGDL_TO_MMOLL else mgdl)

private fun signed(mgdl: Double, mmol: Boolean): String {
    val size = inUnit(abs(mgdl), mmol)
    return when {
        size.none { it in '1'..'9' } -> size
        mgdl > 0                     -> "+$size"
        else                         -> "−$size"
    }
}

private const val LOW = 72.0
private const val HIGH = 180.0
