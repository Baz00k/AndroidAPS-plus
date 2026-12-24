package app.aaps.plus.home.calculator

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.CarbsType
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.Target
import app.aaps.plus.home.Trend
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Everything a calculator draws. Texts of glucose, target and ISF are in the user's unit. A null value is not known, and is
 * shown as "--", never as 0.
 */
@Immutable
data class CalculatorState(
    val now: Long,
    val unit: GlucoseUnitLabel,
    /** In units, for the correction and the dose. */
    val pumpStep: Double,
    val maxBolus: Double,
    val maxCarbs: Int,

    /** In grams, as entered. What the meal type makes of them is [carbsNow] and [laterCarbs]. */
    val carbs: Int,
    /** In grams, from the settings. Can be negative. */
    val addButtons: List<Int>,
    /** In units, signed. */
    val correction: Double,
    /** In minutes from now, negative when already eaten. */
    val carbTime: Int,
    val reminder: Boolean,
    val meal: CarbsType,
    val carbsNow: Int,
    val laterCarbs: LaterCarbs?,
    val percentage: Int,
    /** What the slider starts at. */
    val usualPercentage: Int,
    /** Null when none is active. */
    val profile: String?,
    val activeProfile: String?,
    val profiles: List<String>,
    val notes: String,

    val glucose: CalculatorGlucose,
    val target: Target,
    val isf: String?,
    /** In grams for a unit. */
    val ic: String?,
    /** Bolus and basal together, in units. */
    val insulinOnBoard: Double?,
    /** In grams. */
    val carbsOnBoard: Double?,

    val switches: Map<CalculatorSwitch, SwitchState>,
    /** The part of the entered carbs, in units. */
    val carbsPart: Double?,
    /** Glucose, trend, carbs and carbs on board, before [percentage]. */
    val subtotal: Double?,
    val afterPercentage: Double?,
    /** After insulin on board and correction, below 0 when carbs are missing. Neither rounded nor limited. */
    val sum: Double?,
    /** [sum] in steps of the pump and never below 0, but not limited. */
    val total: Double?,
    /** In grams, null when none are missing. */
    val missingCarbs: Int?,
    /** What the button says and what will be given, after the limit. Null when there is no result. */
    val dose: Double?,
    /** What cut [total] down to [dose]. */
    val limitedBy: DoseLimit?,
    val noResult: NoResult?,

    val recordOnly: RecordOnly?,
    /** Units of the automatic bolus that is running. The dose has to wait for it. */
    val automaticBolus: Double?,
    /** The button was tapped, the confirmation is not there yet. */
    val preparing: Boolean,

    /** What was opened by a tap. Carbs need no opening. */
    val editor: CalculatorEditor?,
    /** Null when the keyboard is closed. */
    val typing: Typing?
) {

    /** The button does something when tapped. */
    val canGive: Boolean get() = dose != null && (dose > 0 || carbsNow > 0 || laterCarbs != null) && !preparing && (automaticBolus == null || dose == 0.0)

    fun switch(which: CalculatorSwitch): SwitchState = switches.getValue(which)
}

@Immutable
sealed interface CalculatorGlucose {

    data object None : CalculatorGlucose

    data class Sensor(
        val value: String,
        val ageMinutes: Int,
        val range: GlucoseRange,
        /** Too old to count. [trend] and [change] are null then. */
        val old: Boolean,
        val trend: Trend?,
        /** In 5 minutes, signed, in the user's unit. */
        val change: String?
    ) : CalculatorGlucose

    data class Typed(val value: String, val range: GlucoseRange) : CalculatorGlucose
}

/** In the order in which they are used most. */
enum class CalculatorSwitch(val label: String) {

    TREND("Trend"), CARBS_ON_BOARD("Carbs on board"), TEMPORARY_TARGET("Temporary target"), INSULIN_ON_BOARD("Insulin on board"), GLUCOSE("Glucose")
}

/**
 * [units] is what it adds to the dose, signed and before the percentage. When it is off, that is what it would add. The units of the
 * temporary target are the difference it makes to those of glucose, which contain them while it is on: do not add them up.
 */
@Immutable
data class SwitchState(val position: SwitchPosition, val units: Double?) {

    val isOn: Boolean get() = position == SwitchPosition.On
}

@Immutable
sealed interface SwitchPosition {

    data object On : SwitchPosition
    data object Off : SwitchPosition

    /** It counts for nothing. */
    data class Unavailable(val reason: SwitchReason) : SwitchPosition
}

enum class SwitchReason(val text: String) {

    /** The only one a tap may overrule. */
    OLD_GLUCOSE("Glucose is too old"),
    NO_GLUCOSE("No glucose"),
    NO_TEMPORARY_TARGET("None running"),
    TREND_UNKNOWN("Trend unknown"),
    CARBS_ON_BOARD_UNKNOWN("Carbs on board unknown"),
    NO_PROFILE("No profile")
}

@Immutable
data class LaterCarbs(val grams: Int, val delayMinutes: Int, val hours: Int)

@Immutable
sealed interface DoseLimit {

    data class MaxBolus(val units: Double) : DoseLimit
}

enum class NoResult(val text: String) {

    NO_PROFILE("No active profile"),
    CARBS_OVER_LIMIT("Too many carbs")
}

enum class RecordOnly(val text: String) {

    PUMP_DISCONNECTED("Pump disconnected"),
    PUMP_NOT_READY("Pump not ready")
}

enum class CalculatorEditor { CORRECTION, CARB_TIME, MEAL, GLUCOSE, PERCENTAGE, PROFILE, NOTES }

/** [text] is what stands in the field, which need not be a number yet. */
@Immutable
data class Typing(val field: TypedField, val text: String, val error: String? = null)

/** [DOSE] is the whole dose by hand. What it differs from the suggested one becomes the correction. */
enum class TypedField { CARBS, CORRECTION, DOSE, GLUCOSE, PERCENTAGE, CARB_TIME }

class CalculatorCallbacks(
    val onClose: () -> Unit = {},
    val onSettings: () -> Unit = {},
    val onCarbs: (String) -> Unit = {},
    val onAddCarbs: (Int) -> Unit = {},
    val onCorrection: (String) -> Unit = {},
    val onCarbTime: (Int) -> Unit = {},
    val onReminder: (Boolean) -> Unit = {},
    val onMeal: (CarbsType) -> Unit = {},
    val onPercentage: (Int) -> Unit = {},
    val onProfile: (String) -> Unit = {},
    val onNotes: (String) -> Unit = {},
    val onGlucose: (String) -> Unit = {},
    val onSwitch: (CalculatorSwitch, Boolean) -> Unit = { _, _ -> },
    val onOpen: (CalculatorEditor?) -> Unit = {},
    val onDose: () -> Unit = {}
)

/** "3.25 U". */
fun units(value: Double?): String = if (value == null) "--" else "${twoDecimals(value, plus = "")} U"

/** "+0.30 U" and "−1.20 U", without a sign when it rounds to zero. */
fun signedUnits(value: Double?): String = if (value == null) "--" else "${twoDecimals(value, plus = "+")} U"

fun signedMinutes(minutes: Int): String = if (minutes < 0) "−${-minutes} min" else "+$minutes min"

private fun twoDecimals(value: Double, plus: String): String {
    val sign = if ((value * 100).roundToInt() == 0) "" else if (value < 0) "−" else plus
    return sign + String.format(Locale.US, "%.2f", abs(value))
}
