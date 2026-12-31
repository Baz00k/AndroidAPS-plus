package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import app.aaps.core.ui.R as CoreUiR

/** What the target, loop, profile and supplies tiles show. */
@Immutable
data class Therapy(
    val target: Target,
    val loop: LoopState,
    val basal: Basal,
    val profile: ProfileState,
    val supplies: List<Supply>
)

/** [value] is in the user's unit, null when not known. */
@Immutable
data class Target(val value: String?, val source: TargetSource) {

    val isHypo: Boolean get() = (source as? TargetSource.Temporary)?.reason == CoreUiR.string.hypo
}

@Immutable
sealed interface TargetSource {

    data object Profile : TargetSource

    /** The loop aims at another value than the profile. */
    data object Loop : TargetSource

    /** [scene] is the name of the running scene that set it, which then says more than the [reason]. [minutesLeft] is null when it has no end. */
    data class Temporary(@param:StringRes val reason: Int, val scene: String?, val minutesLeft: Int?) : TargetSource
}

/**
 * [minutesLeft] is null for a mode without an end, [lastRun] when there is nothing to say about it. Without [pumpReady]
 * nothing the loop decides reaches the pump, and what the pump gives is not known. [smb] is null where there is none.
 */
@Immutable
data class LoopState(val mode: LoopMode, val minutesLeft: Int?, val lastRun: LastRun?, val suggestion: Suggestion?, val pumpReady: Boolean = true, val smb: Smb? = null) {

    val needsAttention: Boolean get() = mode.stopped || !pumpReady || lastRun is LastRun.Late

    /** Closed, on time and with a pump that is ready. Everything else has a mark, also a mode nobody knows. */
    val isUsual: Boolean get() = mode == LoopMode.CLOSED && lastRun == null && pumpReady
}

/** [short] is for the least room, [spoken] is the whole name. [stopped] is a loop that does not work, or may not. */
enum class LoopMode(@param:StringRes val label: Int, @param:StringRes val spoken: Int, val stopped: Boolean, @param:StringRes val short: Int = label) {

    CLOSED(R.string.home_loop_closed, R.string.home_loop_closed, false, R.string.home_loop_closed_short),
    LOW_SUSPEND(R.string.home_loop_low_suspend, R.string.home_a11y_loop_low_suspend, false, R.string.home_loop_low_suspend_short),
    OPEN(R.string.home_loop_open, R.string.home_loop_open, false, R.string.home_loop_open_short),
    DISABLED(R.string.home_loop_disabled, R.string.home_loop_disabled, true),
    SUPER_BOLUS(R.string.home_loop_super_bolus, R.string.home_loop_super_bolus, false),
    DISCONNECTED(R.string.home_loop_disconnected, R.string.home_a11y_loop_disconnected, true),
    SUSPENDED_BY_USER(R.string.home_loop_suspended, R.string.home_a11y_loop_suspended, true),
    SUSPENDED_BY_PUMP(R.string.home_loop_pump_suspended, R.string.home_loop_pump_suspended, true),
    SUSPENDED_BY_CLOCK_CHANGE(R.string.home_loop_clock_change, R.string.home_a11y_loop_clock_change, true),
    UNKNOWN(R.string.home_loop_unknown, R.string.home_a11y_loop_unknown, true)
}

/** Whether the last run of the loop could give an automatic bolus. */
enum class Smb(@param:StringRes val spoken: Int) {

    ALLOWED(R.string.home_a11y_smb_allowed),
    NOT_ALLOWED(R.string.home_a11y_smb_not_allowed)
}

@Immutable
sealed interface LastRun {

    data class Late(val minutesAgo: Int) : LastRun

    /** Upstream keeps the last run in memory only, so this is so after every start of the app. */
    data object NotYet : LastRun
}

/** What an open loop asks the user to accept. */
@Immutable
sealed interface Suggestion {

    /** In U/h. */
    data class Rate(val unitsPerHour: Double, val minutes: Int) : Suggestion

    data object EndTemporaryBasal : Suggestion

    data object Other : Suggestion
}

@Immutable
sealed interface Basal {

    data object Unknown : Basal

    /** Nothing is delivered: a temporary basal of 0, or a suspended pump. */
    data object Zero : Basal

    /** [change] is null when it is what the profile asks for. */
    data class Rate(val unitsPerHour: Double, val change: BasalChange?) : Basal
}

enum class BasalChange { INCREASED, REDUCED }

@Immutable
sealed interface ProfileState {

    data object Unknown : ProfileState

    data object None : ProfileState

    /** [percent] and [shiftHours] are what a profile switch changed, [minutesLeft] is null for one without an end. */
    data class Active(val name: String, val percent: Int, val shiftHours: Int, val minutesLeft: Int?) : ProfileState {

        val changed: Boolean get() = percent != 100 || shiftHours != 0 || minutesLeft != null
    }
}

/**
 * [value] is how much is left, null when not known or [empty], and [age] the time since the last change. [note] says what is wrong when [level] is not [SupplyLevel.OK],
 * [delivered] is the insulin given since the last change.
 */
@Immutable
data class Supply(
    val kind: SupplyKind,
    val value: String? = null,
    val level: SupplyLevel = SupplyLevel.OK,
    @param:StringRes val note: Int? = null,
    val change: SupplyChange? = null,
    val empty: Boolean = false,
    val delivered: String? = null,
    val age: String? = null
)

enum class SupplyKind(@param:StringRes val label: Int) {

    RESERVOIR(R.string.home_reservoir),
    CANNULA(CoreUiR.string.cannula),
    PATCH_PUMP(CoreUiR.string.patch_pump),
    SENSOR(CoreUiR.string.sensor_label),
    SENSOR_BATTERY(R.string.home_sensor_battery),
    INSULIN(CoreUiR.string.insulin_label),
    PUMP_BATTERY(CoreUiR.string.pb_label)
}

/** From the worst to the best. */
enum class SupplyLevel { CRITICAL, WARNING, OK }

/** How a supply is changed: [action] decides whether that can be done now. */
enum class SupplyChange(val destination: HomeDestination, val action: HomeAction, @param:StringRes val label: Int) {

    FILL(HomeDestination.FILL, HomeAction.FILL, R.string.home_fill),
    INSULIN(HomeDestination.FILL, HomeAction.FILL, R.string.home_change),
    CANNULA(HomeDestination.CANNULA_CHANGE, HomeAction.FILL, R.string.home_change),
    SENSOR(HomeDestination.SENSOR_CHANGE, HomeAction.LOG_ENTRY, R.string.home_change),
    PUMP_BATTERY(HomeDestination.BATTERY_CHANGE, HomeAction.LOG_ENTRY, R.string.home_change),

    /** A patch pump is changed on its own screen. */
    PATCH_PUMP(HomeDestination.PUMP, HomeAction.LOG_ENTRY, R.string.home_pump)
}
