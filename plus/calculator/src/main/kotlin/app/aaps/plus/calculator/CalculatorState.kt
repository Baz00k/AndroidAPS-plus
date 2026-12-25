package app.aaps.plus.calculator

import androidx.compose.runtime.Immutable
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel

/** Everything the calculator draws. Glucose and targets are texts in the user's unit. Null is not known, and is shown as "--", never as 0. */
@Immutable
data class CalculatorState(
    val unit: GlucoseUnitLabel,
    /** In grams, as entered. */
    val carbs: Int,
    val maxCarbs: Int,
    /** In grams, from the settings. Can be negative. */
    val addButtons: List<Int>,
    /** In units, signed. */
    val correction: Double,
    /** The whole dose in units when the user has set it, which then takes the place of [correction]. */
    val total: Double?,
    /** How many decimals a dose needs for the pump's step. */
    val decimals: Int,
    val maxBolus: Double,
    /** What stands in a field that is being typed in, or that holds a number which cannot be used. */
    val typing: Map<TypedField, Typing>,

    val glucose: CalculatorGlucose,
    val glucoseLine: CountedLine,
    val trend: CountedLine,
    /** Null when no temporary target runs, or when there is no glucose for it to change. */
    val target: TargetLine?,
    val carbsOnBoard: CountedLine,
    val insulinOnBoard: CountedLine,
    val percentage: Int,

    /** In units: what will be given, after the limit. Null when there is no result. */
    val dose: Double?,
    /** In grams: what will be recorded with [dose]. Both come from one calculation. */
    val carbsNow: Int,
    /** The dose without the correction. */
    val suggested: Double?,
    val noResult: NoResult?,
    val recordOnly: Boolean,
    /** The most urgent first. */
    val notices: List<Notice>,
    /** Whether a tap on the button would do something, were nothing under way. */
    val canGive: Boolean,
    val preparing: Boolean,
    /** The dose has just changed without the user. */
    val highlighted: Boolean
) {

    val offer: Offer
        get() = Offer(
            dose, carbsNow, recordOnly,
            mapOf(
                CountSwitch.GLUCOSE to glucoseLine, CountSwitch.TREND to trend, CountSwitch.TARGET to target?.line,
                CountSwitch.CARBS_ON_BOARD to carbsOnBoard, CountSwitch.INSULIN_ON_BOARD to insulinOnBoard
            ).filterValues { it?.on == true }.keys
        )
}

/** What a tap agrees to. */
@Immutable
data class Offer(val dose: Double?, val carbs: Int, val recordOnly: Boolean, val counted: Set<CountSwitch>)

/**
 * [text] need not be a number yet. A new [revision] means that it was changed by something other than typing. Until it is
 * [edited], it only repeats the value and counts for nothing.
 */
@Immutable
data class Typing(val text: String, val limit: Limit? = null, val revision: Int = 0, val edited: Boolean = true)

/** Why a number cannot be used. [value] is written with [unit]. */
@Immutable
data class Limit(val value: String, val unit: LimitUnit, val kind: Kind = Kind.AT_MOST) {

    /** [NEAREST] lies on the pump's step. With [WHOLE] and [NO_NUMBER] there is no value to name. */
    enum class Kind { AT_MOST, AT_LEAST, NEAREST, WHOLE, NO_NUMBER }
}

enum class LimitUnit { GRAMS, INSULIN, MGDL, MMOL }

@Immutable
sealed interface CalculatorGlucose {

    data object None : CalculatorGlucose

    data class Current(val value: String, val ageMinutes: Int, val range: GlucoseRange) : CalculatorGlucose

    /** Too old to count, so it carries no range. [ageMinutes] is null when its time lies ahead, so nobody knows how old it is. */
    data class Old(val value: String, val ageMinutes: Int?) : CalculatorGlucose

    data class Typed(val value: String, val range: GlucoseRange, val hasCurrentReading: Boolean) : CalculatorGlucose
}

/** What counts, or could. [units] is what it adds to the dose, signed and before the percentage, also when it is off. */
@Immutable
data class CountedLine(val units: Double?, val on: Boolean) {

    /** What is not known cannot be switched on. */
    val available: Boolean get() = units != null

    companion object {

        val Unknown = CountedLine(units = null, on = false)
    }
}

@Immutable
data class TargetLine(val value: String, val line: CountedLine)

enum class CountSwitch { GLUCOSE, TREND, TARGET, CARBS_ON_BOARD, INSULIN_ON_BOARD }

@Immutable
sealed interface NoResult {

    data object NoProfile : NoResult

    data class OutOfReach(val limit: Limit) : NoResult
}

/** [reason] is upstream's text, null when the pump is not ready. */
@Immutable
data class RecordOnly(val reason: String?)

@Immutable
sealed interface Notice {

    /** Not a warning, but what follows from an entry. */
    val quiet: Boolean get() = false

    data object NotDelivered : Notice
    data object AutomaticBolus : Notice
    data object InsulinNotCounted : Notice
    data class CutFrom(val units: Double) : Notice

    /** [alone]: no carbs are entered. */
    data class CarbsNeeded(val grams: Int, val alone: Boolean) : Notice
    data class WhyNotDelivered(val reason: RecordOnly) : Notice
    data class Suggested(val units: Double) : Notice {

        override val quiet get() = true
    }
}
