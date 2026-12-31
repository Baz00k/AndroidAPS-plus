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

    /** A running scene owns the target. Only a Hypo target goes beside it, and that is ended under Temporary targets. */
    val targetOpens: HomeDestination
        get() = if (scene?.canChange == true && !therapy.target.isHypo) HomeDestination.RUNNING_SCENE else HomeDestination.TEMP_TARGETS

    /** A running scene owns the profile too, but without one the user has to choose one. */
    val profileOpens: HomeDestination
        get() = if (scene?.canChange == true && therapy.profile is ProfileState.Active) HomeDestination.RUNNING_SCENE else HomeDestination.PROFILES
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

    /**
     * Too old to act on, so it carries neither range, trend nor change. [ageMinutes] is null when its time lies ahead, so nobody
     * knows how old it is.
     */
    data class Old(
        val value: String,
        override val unit: GlucoseUnitLabel,
        val ageMinutes: Int?,
        val hasCgmApp: Boolean
    ) : Glucose
}

/**
 * Where the loop expects glucose to be in [minutesAhead]. [value] is in the user's unit. [lowAt] is the clock time from which
 * glucose is expected below the low mark, also where it recovers until then. Null when it is not, or is low already.
 */
@Immutable
data class Forecast(val value: String, val minutesAhead: Int, val lowAt: String? = null)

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

/** In grams. [later] is what was entered for a time still to come, null when there is none. */
@Immutable
data class Carbs(val onBoard: Double?, val required: Int?, val later: Int? = null)

/** [minutesLeft] is null for a scene without an end. Without [canChange], as with no profile, it can only be ended. */
@Immutable
data class RunningScene(val name: String, val startedAt: Long, val minutesLeft: Int?, val canChange: Boolean = true)

/** A screen or app a button on home opens. */
enum class HomeDestination {

    INSULIN, CARBS, CALCULATOR, TEMP_TARGETS, PROFILES, LOOP_MODE, LOOP_SUGGESTION, SUPPLIES, FILL, CANNULA_CHANGE, SENSOR_CHANGE, BATTERY_CHANGE,
    PUMP, CGM_APP, GLUCOSE_SOURCE, QUICK_WIZARDS, SCENES, RUNNING_SCENE, AUTOMATIONS
}
