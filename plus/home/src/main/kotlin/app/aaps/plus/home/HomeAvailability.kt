package app.aaps.plus.home

import android.content.res.Resources
import androidx.annotation.StringRes
import app.aaps.core.data.model.RM
import app.aaps.core.objects.runningMode.PumpCommandGate
import app.aaps.core.objects.runningMode.PumpCommandGate.CommandKind

/**
 * What the user can do from home. [TREATMENT] is insulin and carbs on one screen, [CANCEL_RUNNING] ends a temporary
 * basal or an extended bolus, [LOG_ENTRY] stands for every entry that only writes to the log.
 */
enum class HomeAction {

    INSULIN, CARBS, CALCULATOR, TREATMENT, QUICK_WIZARD_WITH_INSULIN, TEMP_BASAL, EXTENDED_BOLUS, CANCEL_RUNNING, FILL, TEMP_TARGET, PROFILE, SCENE,
    AUTOMATION, LOG_ENTRY, TREATMENTS_LIST
}

/** What the availability of an action depends on. [runningMode] is null while it is not known. */
data class ActionConditions(
    val profileActive: Boolean,
    val runningMode: RM.Mode?,
    val pumpInitialized: Boolean,
    val pumpSuspended: Boolean
)

sealed interface Availability {

    data object On : Availability

    /** The screen opens, and stores the dose without sending it to the pump. */
    data object RecordOnly : Availability

    data class Off(val reason: OffReason) : Availability

    /** Off for a reason only upstream knows, such as a limit. [why] is upstream's text. */
    data class Refused(val why: String, @StringRes val remedyLabel: Int, val remedy: HomeDestination) : Availability
}

/** Why an action is off and where the user can change that. [message] takes the name of the action, [short] fits under it. */
enum class OffReason(@StringRes val message: Int, @StringRes val short: Int, @StringRes val remedyLabel: Int, val remedy: HomeDestination) {

    NO_PROFILE(R.string.home_off_no_profile, R.string.home_off_short_no_profile, R.string.home_choose_profile, HomeDestination.PROFILES),
    PUMP_DISCONNECTED(R.string.home_off_pump_disconnected, R.string.home_off_short_pump_disconnected, R.string.home_reconnect, HomeDestination.LOOP_MODE),
    PUMP_SUSPENDED(R.string.home_off_pump_suspended, R.string.home_off_short_pump_suspended, R.string.home_pump, HomeDestination.PUMP),
    PUMP_NOT_READY(R.string.home_off_pump_not_ready, R.string.home_off_short_pump_not_ready, R.string.home_pump, HomeDestination.PUMP),
    CLOCK_CHANGE(R.string.home_off_clock_change, R.string.home_off_short_clock_change, R.string.home_loop_mode, HomeDestination.LOOP_MODE),
    SUPER_BOLUS(R.string.home_off_super_bolus, R.string.home_off_short_super_bolus, R.string.home_loop_mode, HomeDestination.LOOP_MODE),
    LOOP_SUSPENDED(R.string.home_off_loop_suspended, R.string.home_off_short_loop_suspended, R.string.home_loop_mode, HomeDestination.LOOP_MODE),
    NO_GLUCOSE(R.string.home_off_no_glucose, R.string.home_off_short_no_glucose, R.string.home_glucose_source, HomeDestination.GLUCOSE_SOURCE),
    CGM_APP_MISSING(R.string.home_off_not_installed, R.string.home_off_short_not_installed, R.string.home_glucose_source, HomeDestination.GLUCOSE_SOURCE),
    OUTSIDE_HOURS(R.string.home_off_outside_hours, R.string.home_off_short_outside_hours, R.string.home_quick_wizards, HomeDestination.QUICK_WIZARDS),
    CONDITIONS_NOT_MET(R.string.home_off_conditions_not_met, R.string.home_off_short_conditions_not_met, R.string.home_automations, HomeDestination.AUTOMATIONS)
}

/** Why something is off: in a few words, as a sentence, and where to change it. */
class WhyOff(val short: String, val sentence: String, val remedyLabel: String, val remedy: HomeDestination)

fun Availability.whyOff(name: String, resources: Resources): WhyOff? = when (this) {
    Availability.On,
    Availability.RecordOnly -> null

    is Availability.Off     -> WhyOff(resources.getString(reason.short), resources.getString(reason.message, name), resources.getString(reason.remedyLabel), reason.remedy)
    is Availability.Refused -> WhyOff(why, resources.getString(R.string.home_off_refused, name, why), resources.getString(remedyLabel), remedy)
}

/** The one place that decides whether [action] can be used. Upstream's navigation checks only the protection. */
fun availabilityOf(action: HomeAction, conditions: ActionConditions): Availability = when (action) {
    HomeAction.INSULIN,
    HomeAction.TREATMENT                 -> conditions.manualDose()

    HomeAction.CALCULATOR                -> if (conditions.profileActive) conditions.manualDose() else Availability.Off(OffReason.NO_PROFILE)
    HomeAction.QUICK_WIZARD_WITH_INSULIN -> if (conditions.profileActive) conditions.pumpCommand(CommandKind.BOLUS) else Availability.Off(OffReason.NO_PROFILE)
    HomeAction.TEMP_BASAL                -> conditions.pumpCommand(CommandKind.TEMP_BASAL_NONZERO)
    HomeAction.EXTENDED_BOLUS            -> conditions.pumpCommand(CommandKind.EXTENDED_BOLUS)
    HomeAction.CANCEL_RUNNING            -> conditions.pumpCommand(CommandKind.CANCEL_TEMP_BASAL)
    HomeAction.FILL                      -> if (conditions.pumpInitialized) Availability.On else Availability.Off(OffReason.PUMP_NOT_READY)

    HomeAction.SCENE,
    HomeAction.AUTOMATION                -> conditions.runningLoop()

    HomeAction.TREATMENTS_LIST           -> if (conditions.profileActive) Availability.On else Availability.Off(OffReason.NO_PROFILE)

    HomeAction.CARBS,
    HomeAction.TEMP_TARGET,
    HomeAction.PROFILE,
    HomeAction.LOG_ENTRY                 -> Availability.On
}

/**
 * Must match the record-only gate of upstream's insulin and calculator screens. They do not ask whether the pump
 * is suspended, only for the running mode: "Log insulin" on a screen that then delivers would double a pen dose.
 */
private fun ActionConditions.manualDose(): Availability = if (refusal(CommandKind.BOLUS) == null) Availability.On else Availability.RecordOnly

/** Upstream starts no scene and no automation while its loop is held, for whatever reason. */
private fun ActionConditions.runningLoop(): Availability {
    val reason = when {
        !pumpInitialized || runningMode == null    -> OffReason.PUMP_NOT_READY
        !profileActive                             -> OffReason.NO_PROFILE
        runningMode == RM.Mode.SUSPENDED_BY_USER   -> OffReason.LOOP_SUSPENDED
        runningMode == RM.Mode.DISCONNECTED_PUMP   -> OffReason.PUMP_DISCONNECTED
        runningMode == RM.Mode.SUSPENDED_BY_PUMP   -> OffReason.PUMP_SUSPENDED
        runningMode == RM.Mode.SUSPENDED_BY_DST    -> OffReason.CLOCK_CHANGE
        runningMode == RM.Mode.SUPER_BOLUS         -> OffReason.SUPER_BOLUS
        else                                       -> null
    }
    return if (reason == null) Availability.On else Availability.Off(reason)
}

private fun ActionConditions.pumpCommand(kind: CommandKind): Availability {
    val reason = refusal(kind) ?: if (pumpSuspended) OffReason.PUMP_SUSPENDED else null
    return if (reason == null) Availability.On else Availability.Off(reason)
}

private fun ActionConditions.refusal(kind: CommandKind): OffReason? {
    if (!pumpInitialized || runningMode == null) return OffReason.PUMP_NOT_READY
    return when (val decision = PumpCommandGate.check(runningMode, kind)) {
        PumpCommandGate.Decision.Allow     -> null
        is PumpCommandGate.Decision.Reject -> when (decision.reason) {
            PumpCommandGate.Reason.PUMP_DISCONNECTED       -> OffReason.PUMP_DISCONNECTED
            PumpCommandGate.Reason.PUMP_REPORTED_SUSPENDED -> OffReason.PUMP_SUSPENDED
            PumpCommandGate.Reason.LOOP_SUSPENDED_DST      -> OffReason.CLOCK_CHANGE
            PumpCommandGate.Reason.SUPER_BOLUS_ACTIVE      -> OffReason.SUPER_BOLUS
        }
    }
}
