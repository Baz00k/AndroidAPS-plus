package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import app.aaps.core.ui.R as CoreUiR

/** Everything home draws. A null value is not known, and is shown as "--". */
@Immutable
data class HomeState(
    val glucose: Glucose,
    /** Null when the loop has none that holds now. */
    val forecast: Forecast?,
    /** In units. */
    val insulinOnBoard: Double?,
    val carbs: Carbs,
    val scene: RunningScene?,
    val therapy: Therapy,
    val alerts: Alerts,
    val conditions: ActionConditions,
    val actions: HomeActions,
    /** Null when the loop gave none since the app started. */
    val automaticBolus: AutomaticBolus? = null
) {

    fun availabilityOf(action: HomeAction): Availability = availabilityOf(action, conditions)

    fun availabilityOf(entry: HomeEntry): Availability {
        val byConditions = entry.needs?.let(::availabilityOf) ?: Availability.On
        return if (byConditions == Availability.On) entry.refusal ?: byConditions else byConditions
    }
}

@Immutable
sealed interface Glucose {

    val unit: GlucoseUnitLabel

    data class None(override val unit: GlucoseUnitLabel, val hasSourceScreen: Boolean) : Glucose

    data class Current(
        val value: String,
        override val unit: GlucoseUnitLabel,
        val ageMinutes: Int,
        val range: GlucoseRange,
        val trend: Trend?,
        /** Signed, in the user's unit. */
        val change: String?
    ) : Glucose

    /** Too old to act on, so it carries neither range, trend nor change. */
    data class Old(
        val value: String,
        override val unit: GlucoseUnitLabel,
        val ageMinutes: Int,
        val hasCgmApp: Boolean
    ) : Glucose
}

/**
 * Where the loop expects glucose to be in [minutesAhead]. [value] is in the user's unit. [lowAt] is the clock time from which
 * glucose is expected below the low mark, also where it recovers until then. Null when it is not, or is low already.
 */
@Immutable
data class Forecast(val value: String, val minutesAhead: Int, val lowAt: String? = null)

enum class GlucoseUnitLabel(@StringRes val label: Int) {

    MGDL(CoreUiR.string.mgdl), MMOL(CoreUiR.string.mmol)
}

enum class GlucoseRange { LOW, IN_RANGE, HIGH }

/** [degrees] turns an arrow that points right. */
enum class Trend(val degrees: Float, val fast: Boolean, @StringRes val description: Int) {

    RISING_FAST(-90f, true, CoreUiR.string.a11y_arrow_double_up),
    RISING(-90f, false, CoreUiR.string.a11y_arrow_single_up),
    RISING_SLOWLY(-45f, false, CoreUiR.string.a11y_arrow_forty_five_up),
    STEADY(0f, false, CoreUiR.string.a11y_arrow_flat),
    FALLING_SLOWLY(45f, false, CoreUiR.string.a11y_arrow_forty_five_down),
    FALLING(90f, false, CoreUiR.string.a11y_arrow_single_down),
    FALLING_FAST(90f, true, CoreUiR.string.a11y_arrow_double_down)
}

/** In grams. */
@Immutable
data class Carbs(val onBoard: Double?, val required: Int?)

/** [minutesLeft] is null for a scene without an end. */
@Immutable
data class RunningScene(val name: String, val minutesLeft: Int?)

/** A screen or app a button on home opens. */
enum class HomeDestination {

    INSULIN, CARBS, CALCULATOR, TEMP_TARGETS, PROFILES, LOOP_MODE, LOOP_SUGGESTION, SUPPLIES, FILL, CANNULA_CHANGE, SENSOR_CHANGE, BATTERY_CHANGE,
    PUMP, CGM_APP, GLUCOSE_SOURCE, QUICK_WIZARDS, SCENES, AUTOMATIONS
}
