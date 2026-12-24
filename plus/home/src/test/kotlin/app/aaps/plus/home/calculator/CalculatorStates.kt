package app.aaps.plus.home.calculator

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.Target
import app.aaps.plus.home.TargetSource
import app.aaps.plus.home.calculator.CalculatorSwitch.CARBS_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.GLUCOSE
import app.aaps.plus.home.calculator.CalculatorSwitch.INSULIN_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.TEMPORARY_TARGET
import app.aaps.plus.home.calculator.CalculatorSwitch.TREND
import app.aaps.plus.home.shots.SHOT_NOW
import app.aaps.plus.home.shots.inUnit
import app.aaps.plus.home.shots.rangeOf
import app.aaps.plus.home.shots.signed
import app.aaps.plus.home.shots.trendOf
import java.util.Locale
import kotlin.math.roundToInt
import app.aaps.core.ui.R as CoreUiR

/** The names are those of `--states`, in the order they are drawn. */
internal val calculatorStates: Map<String, (mmol: Boolean) -> CalculatorState> = mapOf(
    "opened" to { mmol -> calculator(mmol, Entry()) },
    "typing" to { mmol -> calculator(mmol, Entry(carbs = 60, typing = Typing(TypedField.CARBS, "60"))) },
    "meal" to { mmol -> calculator(mmol, meal) },
    "correction" to { mmol -> calculator(mmol, Entry(glucose = 240.0, change = 1.0, bolusIob = 0.6, basalIob = -0.2, carbsOnBoard = 0.0)) },
    "correction-typing" to { mmol ->
        calculator(mmol, Entry(carbs = 45, correction = -1.5, typing = Typing(TypedField.CORRECTION, "-1.5"), editor = CalculatorEditor.CORRECTION))
    },
    "prebolus" to { mmol -> calculator(mmol, Entry(glucose = 168.0, change = 3.0, carbs = 50, carbTime = 20, reminder = true, bolusIob = 0.6, basalIob = -0.2, carbsOnBoard = 0.0)) },
    "low" to { mmol -> calculator(mmol, Entry(glucose = 62.0, change = -6.0, carbs = 15, bolusIob = 2.3, basalIob = -0.5, carbsOnBoard = 5.0)) },
    "missing-carbs" to { mmol -> calculator(mmol, Entry(bolusIob = 5.6, basalIob = -0.3, carbsOnBoard = 10.0)) },
    "old" to { mmol -> calculator(mmol, Entry(glucose = 148.0, ageMinutes = 12, carbs = 45, change = null, carbsOnBoard = null)) },
    "no-glucose" to { mmol -> calculator(mmol, Entry(glucose = null, change = null, carbs = 30, carbsOnBoard = null)) },
    "typed-glucose" to { mmol -> calculator(mmol, Entry(glucose = 155.0, typed = true, change = null, carbs = 30, carbsOnBoard = null)) },
    "temp-target" to { mmol -> calculator(mmol, Entry(glucose = 152.0, change = 2.0, carbs = 40, temporaryTarget = 140.0)) },
    "switched-off" to { mmol -> calculator(mmol, Entry(carbs = 45, off = setOf(TREND, INSULIN_ON_BOARD, CARBS_ON_BOARD))) },
    "changed" to { mmol ->
        calculator(mmol, Entry(carbs = 60, percentage = 80, meal = CarbsType.PIZZA, profile = weekend, notes = "Pizza at Luigi's", correction = 0.5, carbTime = 10, reminder = true))
    },
    "changed-typing" to { mmol ->
        calculator(mmol, Entry(carbs = 60, percentage = 80, meal = CarbsType.PIZZA, profile = weekend, correction = 0.5, off = setOf(TREND), typing = Typing(TypedField.CARBS, "60")))
    },
    "low-typing" to { mmol ->
        calculator(mmol, Entry(glucose = 62.0, change = -6.0, carbs = 15, bolusIob = 2.3, basalIob = -0.5, carbsOnBoard = 5.0, off = setOf(INSULIN_ON_BOARD, CARBS_ON_BOARD), typing = Typing(TypedField.CARBS, "15")))
    },
    "old-typing" to { mmol ->
        calculator(mmol, Entry(glucose = 148.0, ageMinutes = 12, carbs = 95, correction = 2.0, change = null, carbsOnBoard = null, percentage = 120, typing = Typing(TypedField.CORRECTION, "2"))).copy(recordOnly = RecordOnly.PUMP_DISCONNECTED)
    },
    "limited" to { mmol -> calculator(mmol, Entry(glucose = 236.0, change = 4.0, carbs = 95, bolusIob = 0.6, basalIob = -0.2, carbsOnBoard = 0.0)) },
    "carbs-over-limit" to { mmol ->
        calculator(mmol, Entry(carbs = 120, typing = Typing(TypedField.CARBS, "120", error = "At most $MAX_CARBS g"))).withoutResult(NoResult.CARBS_OVER_LIMIT)
    },
    "record-only" to { mmol -> calculator(mmol, meal).copy(recordOnly = RecordOnly.PUMP_DISCONNECTED) },
    "auto-bolus" to { mmol -> calculator(mmol, meal).copy(automaticBolus = 0.4) },
    "preparing" to { mmol -> calculator(mmol, meal).copy(preparing = true) },
    "no-profile" to { mmol ->
        val state = calculator(mmol, Entry(carbs = 45)).withoutResult(NoResult.NO_PROFILE)
        state.copy(
            profile = null,
            activeProfile = null,
            target = Target(null, TargetSource.Profile),
            isf = null,
            ic = null,
            insulinOnBoard = null,
            carbsOnBoard = null,
            switches = CalculatorSwitch.entries.associateWith { SwitchState(SwitchPosition.Unavailable(if (it == TEMPORARY_TARGET) SwitchReason.NO_TEMPORARY_TARGET else SwitchReason.NO_PROFILE), null) }
        )
    },
    "dose-typing" to { mmol -> calculator(mmol, meal.copy(correction = -2.5, typing = Typing(TypedField.DOSE, "4.00"))) },
    "dose-set" to { mmol -> calculator(mmol, meal.copy(correction = -2.5)) },
    "correction-over-limit" to { mmol ->
        calculator(mmol, Entry(carbs = 45, typing = Typing(TypedField.CORRECTION, "45", error = "At most ${MAX_BOLUS.toInt()} U")))
    },
    "time-typing" to { mmol ->
        calculator(mmol, Entry(glucose = 168.0, change = 3.0, carbs = 50, carbTime = 20, reminder = true, bolusIob = 0.6, basalIob = -0.2, carbsOnBoard = 0.0, typing = Typing(TypedField.CARB_TIME, "20")))
    },
    "glucose-typing" to { mmol ->
        calculator(mmol, Entry(glucose = 155.0, typed = true, change = null, carbs = 45, carbsOnBoard = null, typing = Typing(TypedField.GLUCOSE, if (mmol) "8.6" else "155")))
    },
    "aging" to { mmol -> calculator(mmol, meal.copy(ageMinutes = 7)) },
    "old-everything" to { mmol ->
        calculator(mmol, Entry(glucose = 148.0, ageMinutes = 12, carbs = 95, correction = 2.0, change = null, carbsOnBoard = null, temporaryTarget = 140.0)).copy(recordOnly = RecordOnly.PUMP_DISCONNECTED)
    },
    "temp-target-low" to { mmol -> calculator(mmol, Entry(glucose = 62.0, change = -6.0, carbs = 15, bolusIob = 2.3, basalIob = -0.5, carbsOnBoard = 5.0, temporaryTarget = 140.0)) },
    "low-no-insulin" to { mmol ->
        calculator(mmol, Entry(glucose = 62.0, change = -6.0, carbs = 15, bolusIob = 2.3, basalIob = -0.5, carbsOnBoard = 5.0, off = setOf(INSULIN_ON_BOARD, CARBS_ON_BOARD)))
    },
    "bell-off" to { mmol -> calculator(mmol, Entry(glucose = 168.0, change = 3.0, carbs = 50, carbTime = 20, bolusIob = 0.6, basalIob = -0.2, carbsOnBoard = 0.0)) },
    "carbs-later" to { mmol -> calculator(mmol, meal.copy(meal = CarbsType.PIZZA)) },
    "correction-set" to { mmol -> calculator(mmol, meal.copy(correction = 1.0)) },
    "target-off" to { mmol -> calculator(mmol, Entry(glucose = 152.0, change = 2.0, carbs = 40, temporaryTarget = 140.0, off = setOf(TEMPORARY_TARGET))) },
    "widest" to { mmol -> calculator(mmol, meal.copy(glucose = 250.0, profile = ShotProfile("Everyday", isf = 11.2, ic = 10.0))) },
    "widest-aging" to { mmol -> calculator(mmol, meal.copy(glucose = 250.0, ageMinutes = 7, profile = ShotProfile("Everyday", isf = 11.2, ic = 10.0))) }
)

/** The made-up person has an ISF of 50 mg/dL (2.8 mmol/L), an IC of 10 g and a target of 100 to 110, as on the pictures of home. */
internal class ShotProfile(val name: String, val isf: Double, val ic: Double)

private val everyday = ShotProfile("Everyday", isf = 50.0, ic = 10.0)
private val weekend = ShotProfile("Weekend sport", isf = 60.0, ic = 12.0)
private val meal = Entry(carbs = 60)

/** Glucose, [change] and [temporaryTarget] are in mg/dL. */
internal data class Entry(
    val glucose: Double? = 124.0,
    val ageMinutes: Int = 1,
    val typed: Boolean = false,
    /** In 5 minutes, null when not known. */
    val change: Double? = 4.0,
    val carbs: Int = 0,
    val correction: Double = 0.0,
    val carbTime: Int = 0,
    val reminder: Boolean = false,
    val meal: CarbsType = CarbsType.BREAD,
    val percentage: Int = 100,
    val profile: ShotProfile = everyday,
    val notes: String = "",
    val bolusIob: Double = 1.5,
    val basalIob: Double = -0.3,
    val carbsOnBoard: Double? = 12.0,
    val temporaryTarget: Double? = null,
    val off: Set<CalculatorSwitch> = emptySet(),
    val typing: Typing? = null,
    val editor: CalculatorEditor? = null
)

internal fun calculator(mmol: Boolean, entry: Entry): CalculatorState {
    val old = !entry.typed && entry.ageMinutes >= OLD_MINUTES
    val unavailable = buildMap {
        if (entry.glucose == null) put(GLUCOSE, SwitchReason.NO_GLUCOSE) else if (old) put(GLUCOSE, SwitchReason.OLD_GLUCOSE)
        if (entry.temporaryTarget == null) put(TEMPORARY_TARGET, SwitchReason.NO_TEMPORARY_TARGET)
        if (entry.change == null) put(TREND, SwitchReason.TREND_UNKNOWN)
        if (entry.carbsOnBoard == null) put(CARBS_ON_BOARD, SwitchReason.CARBS_ON_BOARD_UNKNOWN)
    }
    // A typed value has the digits of the user's unit.
    val glucose = if (entry.typed && mmol) (entry.glucose!! * Constants.MGDL_TO_MMOLL * 10).roundToInt() / 10.0 / Constants.MGDL_TO_MMOLL else entry.glucose
    val carbsNow = entry.meal.carbsNow(entry.carbs)
    val input = CalculationInput(
        glucose = glucose,
        targetLow = TARGET_LOW,
        targetHigh = TARGET_HIGH,
        temporaryTarget = entry.temporaryTarget,
        isf = entry.profile.isf,
        ic = entry.profile.ic,
        change = entry.change,
        carbs = carbsNow,
        carbsOnBoard = entry.carbsOnBoard,
        bolusIob = entry.bolusIob,
        basalIob = entry.basalIob,
        percentage = entry.percentage,
        correction = entry.correction,
        pumpStep = PUMP_STEP,
        maxBolus = MAX_BOLUS
    )
    val possible = CalculatorSwitch.entries.toSet() - unavailable.keys
    val result = calculate(input, possible - entry.off, mmol).data
    val withAll = calculate(input, possible, mmol).data
    val withUsualTarget = calculate(input, possible - TEMPORARY_TARGET, mmol).data
    val afterPercentage = (result.insulinFromBG + result.insulinFromTrend + result.insulinFromCarbs + result.insulinFromCOB) * entry.percentage / 100
    val sum = afterPercentage - result.insulinFromBolusIOB - result.insulinFromBasalIOB + result.insulinFromCorrection
    val limited = result.insulinAfterConstraints < result.calculatedTotalInsulin
    return CalculatorState(
        now = SHOT_NOW,
        unit = if (mmol) GlucoseUnitLabel.MMOL else GlucoseUnitLabel.MGDL,
        pumpStep = PUMP_STEP,
        maxBolus = MAX_BOLUS,
        maxCarbs = MAX_CARBS,
        carbs = entry.carbs,
        addButtons = listOf(5, 10, 20),
        correction = entry.correction,
        carbTime = entry.carbTime,
        reminder = entry.reminder,
        meal = entry.meal,
        carbsNow = carbsNow,
        laterCarbs = entry.meal.eCarbs(entry.carbs).takeIf { it > 0 }?.let { LaterCarbs(it, entry.meal.eCarbsDelayMinutes, entry.meal.eCarbsDurationHours) },
        percentage = entry.percentage,
        usualPercentage = 100,
        profile = entry.profile.name,
        activeProfile = everyday.name,
        profiles = listOf(everyday.name, weekend.name, "Sick day"),
        notes = entry.notes,
        glucose = when {
            glucose == null -> CalculatorGlucose.None
            entry.typed     -> CalculatorGlucose.Typed(inUnit(glucose, mmol), rangeOf(glucose))
            else            -> CalculatorGlucose.Sensor(
                value = inUnit(glucose, mmol),
                ageMinutes = entry.ageMinutes,
                range = rangeOf(glucose),
                old = old,
                trend = entry.change?.let(::trendOf),
                change = entry.change?.let { signed(it, mmol) }
            )
        },
        target = if (entry.temporaryTarget == null) Target("${inUnit(TARGET_LOW, mmol)}–${inUnit(TARGET_HIGH, mmol)}", TargetSource.Profile)
        else Target(inUnit(entry.temporaryTarget, mmol), TargetSource.Temporary(CoreUiR.string.activity, scene = null, minutesLeft = 39)),
        isf = inUnit(entry.profile.isf, mmol),
        ic = String.format(Locale.US, "%.0f", entry.profile.ic),
        insulinOnBoard = entry.bolusIob + entry.basalIob,
        carbsOnBoard = entry.carbsOnBoard,
        switches = CalculatorSwitch.entries.associateWith { switch ->
            val units = when (switch) {
                TREND            -> withAll.insulinFromTrend
                CARBS_ON_BOARD   -> withAll.insulinFromCOB
                TEMPORARY_TARGET -> withAll.insulinFromBG - withUsualTarget.insulinFromBG
                INSULIN_ON_BOARD -> -(withAll.insulinFromBolusIOB + withAll.insulinFromBasalIOB)
                GLUCOSE          -> (if (TEMPORARY_TARGET in entry.off) withUsualTarget else withAll).insulinFromBG
            }
            val reason = unavailable[switch]
            if (reason != null) SwitchState(SwitchPosition.Unavailable(reason), null) else SwitchState(if (switch in entry.off) SwitchPosition.Off else SwitchPosition.On, units)
        },
        carbsPart = result.insulinFromCarbs,
        subtotal = afterPercentage * 100 / entry.percentage,
        afterPercentage = afterPercentage,
        sum = sum,
        total = result.calculatedTotalInsulin,
        missingCarbs = result.carbsEquivalent.toInt().takeIf { it > 0 },
        dose = result.insulinAfterConstraints,
        limitedBy = if (limited) DoseLimit.MaxBolus(MAX_BOLUS) else null,
        noResult = null,
        recordOnly = null,
        automaticBolus = null,
        preparing = false,
        editor = entry.editor,
        typing = entry.typing
    )
}

private fun CalculatorState.withoutResult(reason: NoResult) = copy(
    carbsPart = null, subtotal = null, afterPercentage = null, sum = null, total = null, missingCarbs = null, dose = null, limitedBy = null, noResult = reason
)

/** From this age on upstream does not count a reading. */
private const val OLD_MINUTES = 9
private const val TARGET_LOW = 100.0
private const val TARGET_HIGH = 110.0
private const val PUMP_STEP = 0.05
private const val MAX_BOLUS = 10.0
private const val MAX_CARBS = 100
