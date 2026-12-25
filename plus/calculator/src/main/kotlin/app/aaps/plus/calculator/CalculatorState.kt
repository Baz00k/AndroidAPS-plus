package app.aaps.plus.calculator

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel

/** Everything the calculator draws. Glucose and targets are texts in the user's unit. Null is not known, and is shown as "--", never as 0. */
@Immutable
data class CalculatorState(
    val unit: GlucoseUnitLabel,
    /** In grams, as entered, before the meal type splits them. */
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
    /** What the pump can give of it: [maxBolus] need not lie on its step. */
    val mostUnits: Double,
    /** What stands in a field that is being typed in, or that holds a number which cannot be used. */
    val typing: Map<TypedField, Typing>,

    val glucose: CalculatorGlucose,
    val glucoseLine: CountedLine,
    val trend: CountedLine,
    /** Null when no temporary target runs, or when there is no glucose for it to change. */
    val target: TargetLine?,
    val carbsOnBoard: CountedLine,
    val insulinOnBoard: CountedLine,
    /** Of trend and carbs on board: what counts otherwise than when the calculator was opened, also because it is not known. */
    val unusual: Set<CountSwitch>,
    val percentage: Int,

    /** In minutes from now, negative for already eaten. */
    val carbTime: Int,
    /** Whether to remind the user to eat. Counts only while [carbTime] lies ahead. */
    val reminder: Boolean,
    /** What the percentage was before the user touched it. */
    val usualPercentage: Int,
    val meal: CarbsType,
    /** The one the dose is worked out with. */
    val profile: ProfileOption?,
    /** Null in simple mode. */
    val profiles: List<ProfileOption>?,
    /** Null when notes are switched off and none came along. */
    val note: String?,

    /** In units: what will be given, after the limit. Null when there is no result. */
    val dose: Double?,
    /** In grams: what will be recorded with [dose]. Both come from one calculation. */
    val carbsNow: Int,
    /** What the meal type leaves for later. It changes nothing in [dose]. */
    val carbsLater: CarbsLater?,
    /** The dose without the correction, before any limit cuts it. */
    val suggested: Double?,
    /** The same, but below 0 when carbs are missing. */
    val suggestedUncut: Double?,
    val noResult: NoResult?,
    val recordOnly: Boolean,
    /** The most urgent first. */
    val notices: List<Notice>,
    /** Whether a tap on the button would do something, were nothing under way. */
    val canGive: Boolean,
    val preparing: Boolean,
    /** The user has answered for these very entries. */
    val isLocked: Boolean,
    /** The dose has just changed without the user. */
    val highlighted: Boolean,
    /** So has the suggested one, while a [total] stands beside it. */
    val suggestedHighlighted: Boolean,
    /** Null without a result. */
    val receipt: Receipt?
) {

    val offer: Offer
        get() = Offer(
            dose, carbsNow, carbsLater, carbTime, profile, recordOnly, suggestedUncut.takeIf { total != null },
            mapOf(
                CountSwitch.GLUCOSE to glucoseLine, CountSwitch.TREND to trend, CountSwitch.TARGET to target?.line,
                CountSwitch.CARBS_ON_BOARD to carbsOnBoard, CountSwitch.INSULIN_ON_BOARD to insulinOnBoard
            ).filterValues { it?.on == true }.keys
        )
}

/** What a tap agrees to. */
@Immutable
data class Offer(
    val dose: Double?,
    val carbs: Int,
    val carbsLater: CarbsLater?,
    val carbTime: Int,
    val profile: ProfileOption?,
    val recordOnly: Boolean,
    /** Only beside a total, which stays when this moves, also below 0. It lies on the pump's step, so another one is at least a step away. */
    val suggested: Double?,
    val counted: Set<CountSwitch>
) {

    internal fun changesFrom(before: Offer) = Highlight(dose = copy(suggested = before.suggested) != before, suggested = suggested != before.suggested)
}

/** What has just changed without the user. */
internal data class Highlight(val dose: Boolean = false, val suggested: Boolean = false)

/** [from] and [to] are in minutes from now. */
@Immutable
data class CarbsLater(val grams: Int, val from: Int, val to: Int)

/** [index] is upstream's: 0 is the running profile with its percentage and time shift, the others are as stored. */
@Immutable
data class ProfileOption(val index: Int, val name: String) {

    val isRunning: Boolean get() = index == 0
}

/** [text] need not be a number yet. Until it is [edited], it only repeats the value and counts for nothing. */
@Immutable
data class Typing(val text: String, val limit: Limit? = null, val edited: Boolean = true) {

    /** A sign alone is on the way to a number. It gives no dose, but is no mistake either. */
    val isWrong: Boolean get() = limit != null && limit.kind != Limit.Kind.UNFINISHED
}

/** Why a number cannot be used. [value] is written with [unit]. */
@Immutable
data class Limit(val value: String, val unit: LimitUnit, val kind: Kind = Kind.AT_MOST) {

    /** [NEAREST] lies on the pump's step. [DECIMALS] names how many there can be. After them comes what has no value to name. */
    enum class Kind { AT_MOST, AT_LEAST, NEAREST, DECIMALS, WHOLE, NO_NUMBER, UNFINISHED }
}

enum class LimitUnit { GRAMS, INSULIN, MGDL, MMOL, MINUTES, PERCENT }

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

    /** What the user had tapped was dropped before the OK, because the screen was turned or left. */
    data class Dropped(val record: Boolean) : Notice
    data object NotDelivered : Notice
    data object AutomaticBolus : Notice
    data object InsulinNotCounted : Notice
    data class CutFrom(val units: Double) : Notice

    /** [alone]: no carbs are entered. */
    data class CarbsNeeded(val grams: Int, val alone: Boolean) : Notice
    data class WhyNotDelivered(val reason: RecordOnly) : Notice
    data class MoreLater(val carbs: CarbsLater) : Notice {

        override val quiet get() = true
    }

    data class Suggested(val units: Double) : Notice {

        override val quiet get() = true
    }
}
