package app.aaps.plus.home

import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.overview.SmbState
import app.aaps.core.interfaces.overview.graph.RunningModeDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetState
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.ui.compose.overview.statusLights.StatusItem
import app.aaps.ui.compose.overview.statusLights.StatusUiState
import kotlin.math.abs
import app.aaps.core.ui.R as CoreUiR

/** What [TherapyViewModel] reads. Null is not known yet. */
data class TherapyFacts(
    val target: TargetFacts? = null,
    val runningMode: RunningModeDisplayData? = null,
    val profile: ProfileFacts? = null,
    val basal: BasalFacts? = null,
    val loopRun: LoopRunFacts? = null
)

/** [recordId] is of the temporary target that [shown] is about, null when there is none. */
data class TargetFacts(val shown: TempTargetDisplayData, val recordId: Long? = null)

sealed interface ProfileFacts {

    data object None : ProfileFacts

    /** Times in ms, [duration] is 0 without an end. */
    data class Running(val name: String, val percent: Int, val timeShift: Long, val timestamp: Long, val duration: Long) : ProfileFacts
}

/** In U/h. [profileRate] is null without a profile. */
data class BasalFacts(val rate: Double, val profileRate: Double?, val temporary: Boolean)

data class LoopRunFacts(val time: Long, val request: Suggestion)

@Suppress("LongParameterList")
fun therapy(
    now: Long,
    facts: TherapyFacts,
    pump: PumpFacts,
    suggestionWaits: Boolean,
    smbState: SmbState,
    activeScene: ActiveSceneState?,
    supplies: StatusUiState
): Therapy {
    val running = facts.runningMode?.takeUnless { end(now, it.timestamp, it.duration) is End.Passed }
    val stopped = pump.suspended || running?.mode == BASAL_STOPS_IN
    val loop = loop(now, running, facts.loopRun, suggestionWaits, smbState, pumpReady = pump.initialized || stopped)
    return Therapy(
        target = target(now, facts.target, activeScene),
        loop = loop,
        basal = if (loop.pumpReady) basal(facts.basal, stopped) else Basal.Unknown,
        profile = profile(now, facts.profile),
        supplies = supplies(supplies, pump)
    )
}

/** The records of AAPS keep the profile's basal while the pump is suspended. */
internal val BASAL_STOPS_IN = RM.Mode.SUSPENDED_BY_PUMP

private fun target(now: Long, facts: TargetFacts?, activeScene: ActiveSceneState?): Target {
    val data = facts?.shown
    val value = data?.targetRangeText?.takeIf { it.isNotEmpty() }?.replace(" - ", "–")
    return when (data?.state) {
        TempTargetState.ACTIVE     -> {
            val end = end(now, data.timestamp, data.duration)
            if (end is End.Passed) Target(null, TargetSource.Profile)
            else Target(
                value,
                TargetSource.Temporary(
                    reason = reasonText(data.reason),
                    scene = activeScene
                        ?.takeIf { data.reason != TT.Reason.HYPOGLYCEMIA && it.isRunning(now) && facts.recordId != null && it.scopedRecords.ttId == facts.recordId }
                        ?.scene?.name,
                    minutesLeft = (end as? End.In)?.minutes
                )
            )
        }

        TempTargetState.ADJUSTED   -> Target(value, TargetSource.Loop)
        TempTargetState.NONE, null -> Target(value, TargetSource.Profile)
    }
}

private fun reasonText(reason: TT.Reason?): Int = when (reason) {
    TT.Reason.HYPOGLYCEMIA    -> CoreUiR.string.hypo
    TT.Reason.ACTIVITY        -> CoreUiR.string.activity
    TT.Reason.EATING_SOON     -> CoreUiR.string.eatingsoon
    TT.Reason.AUTOMATION      -> CoreUiR.string.automation
    TT.Reason.WEAR            -> CoreUiR.string.wear
    TT.Reason.CUSTOM, null    -> CoreUiR.string.custom
}

private fun loop(now: Long, running: RunningModeDisplayData?, run: LoopRunFacts?, suggestionWaits: Boolean, smbState: SmbState, pumpReady: Boolean): LoopState {
    val mode = running?.let { loopMode(it.mode) } ?: LoopMode.UNKNOWN
    val lastRun = when {
        mode != LoopMode.CLOSED && mode != LoopMode.LOW_SUSPEND && mode != LoopMode.OPEN -> null
        run == null                                                                     -> LastRun.NotYet
        isLate(run.time, now)                                                           -> LastRun.Late(T.msecs(now - run.time).mins().toInt())
        else                                                                            -> null
    }
    return LoopState(
        mode = mode,
        minutesLeft = running?.let { end(now, it.timestamp, it.duration) as? End.In }?.minutes,
        lastRun = lastRun,
        // Upstream refuses to accept a suggestion that is older than an old reading, or while the pump is not ready.
        suggestion = run?.request?.takeIf { suggestionWaits && pumpReady && mode == LoopMode.OPEN && lastRun == null },
        pumpReady = pumpReady,
        smb = if (mode == LoopMode.CLOSED && pumpReady && lastRun == null) smb(smbState) else null
    )
}

private fun smb(state: SmbState): Smb? = when (state) {
    SmbState.ON      -> Smb.ALLOWED
    SmbState.BLOCKED -> Smb.NOT_ALLOWED
    SmbState.OFF     -> null
}

private fun loopMode(mode: RM.Mode): LoopMode = when (mode) {
    RM.Mode.CLOSED_LOOP       -> LoopMode.CLOSED
    RM.Mode.CLOSED_LOOP_LGS   -> LoopMode.LOW_SUSPEND
    RM.Mode.OPEN_LOOP         -> LoopMode.OPEN
    RM.Mode.DISABLED_LOOP     -> LoopMode.DISABLED
    RM.Mode.SUPER_BOLUS       -> LoopMode.SUPER_BOLUS
    RM.Mode.DISCONNECTED_PUMP -> LoopMode.DISCONNECTED
    RM.Mode.SUSPENDED_BY_USER -> LoopMode.SUSPENDED_BY_USER
    RM.Mode.SUSPENDED_BY_PUMP -> LoopMode.SUSPENDED_BY_PUMP
    RM.Mode.SUSPENDED_BY_DST  -> LoopMode.SUSPENDED_BY_CLOCK_CHANGE
    // A command, never the mode that runs.
    RM.Mode.RESUME            -> LoopMode.UNKNOWN
}

private fun basal(facts: BasalFacts?, stopped: Boolean): Basal = when {
    stopped                                         -> Basal.Zero
    facts == null                                   -> Basal.Unknown
    facts.temporary && facts.rate < SMALLEST_RATE   -> Basal.Zero
    !facts.temporary || facts.profileRate == null   -> Basal.Rate(facts.rate, change = null)
    abs(facts.rate - facts.profileRate) < SAME_RATE -> Basal.Rate(facts.rate, change = null)
    facts.rate > facts.profileRate                  -> Basal.Rate(facts.rate, BasalChange.INCREASED)
    else                                            -> Basal.Rate(facts.rate, BasalChange.REDUCED)
}

private fun profile(now: Long, facts: ProfileFacts?): ProfileState = when (facts) {
    null                    -> ProfileState.Unknown
    ProfileFacts.None       -> ProfileState.None

    // A profile runs on after its end until upstream has switched the pump to the next one.
    is ProfileFacts.Running -> ProfileState.Active(
        name = facts.name,
        percent = facts.percent,
        shiftHours = T.msecs(facts.timeShift).hours().toInt(),
        minutesLeft = (end(now, facts.timestamp, facts.duration) as? End.In)?.minutes
    )
}

private fun supplies(status: StatusUiState, pump: PumpFacts): List<Supply> {
    val patch = status.isPatchPump
    fun refill(change: SupplyChange) = when {
        patch                                  -> SupplyChange.PATCH_PUMP
        // Upstream's showFill is also false for a pump that can be filled but is not ready.
        pump.initialized && !status.showFill -> null
        else                                   -> change
    }
    return listOfNotNull(
        // Upstream's status gives no level for an empty reservoir, like for one that is not known.
        (if (pump.reservoirEmpty) Supply(SupplyKind.RESERVOIR, value = null, SupplyLevel.CRITICAL, empty = true)
        else Supply(SupplyKind.RESERVOIR, status.insulinStatus?.level).rated(level = status.insulinStatus?.levelStatus)).copy(change = refill(SupplyChange.FILL)),
        status.cannulaStatus?.let {
            Supply(if (patch) SupplyKind.PATCH_PUMP else SupplyKind.CANNULA, age = it.knownAge).rated(age = it.ageStatus).copy(change = refill(SupplyChange.CANNULA), delivered = it.level)
        },
        status.sensorStatus?.let { Supply(SupplyKind.SENSOR, age = it.knownAge, change = SupplyChange.SENSOR).rated(age = it.ageStatus) },
        status.sensorStatus?.takeIf { it.level != null }?.let { Supply(SupplyKind.SENSOR_BATTERY, it.level).rated(level = it.levelStatus) },
        status.insulinStatus?.takeIf { it.compactAge }?.let {
            Supply(SupplyKind.INSULIN, age = it.knownAge).rated(age = it.ageStatus).copy(change = refill(SupplyChange.INSULIN))
        },
        status.batteryStatus?.let {
            Supply(
                kind = SupplyKind.PUMP_BATTERY,
                value = it.level,
                age = it.knownAge,
                change = SupplyChange.PUMP_BATTERY.takeIf { status.showPumpBatteryChange }
            ).rated(level = it.levelStatus, age = it.ageStatus)
        }
    ).sortedBy { it.level }
}

/** Takes the worse of how much is left and how old it is, by the limits the user set upstream. */
private fun Supply.rated(level: StatusLevel? = null, age: StatusLevel? = null): Supply = when {
    level == StatusLevel.CRITICAL -> copy(level = SupplyLevel.CRITICAL, note = R.string.home_almost_empty)
    age == StatusLevel.CRITICAL   -> copy(level = SupplyLevel.CRITICAL, note = R.string.home_overdue)
    level == StatusLevel.WARNING  -> copy(level = SupplyLevel.WARNING, note = R.string.home_running_low)
    age == StatusLevel.WARNING    -> copy(level = SupplyLevel.WARNING, note = R.string.home_due_soon)
    else                          -> this
}

/** Upstream writes "-" for a change that was never logged. */
private val StatusItem.knownAge: String? get() = age.takeIf { it != "-" }

private sealed interface End {

    data object Never : End

    /** The record is over and the one that follows was not read yet. */
    data object Passed : End

    /** A started minute counts as one. */
    data class In(val ms: Long) : End {

        val minutes: Int get() = T.msecs(ms + T.mins(1).msecs() - 1).mins().toInt()
    }
}

private fun end(now: Long, timestamp: Long, duration: Long): End {
    if (!hasEnd(duration)) return End.Never
    // The clock ticks every 30 s, so a record can have started after now.
    val left = (timestamp + duration - now).coerceAtMost(duration)
    return if (left <= 0) End.Passed else End.In(left)
}

/** Upstream writes a very long duration, up to [Long.MAX_VALUE], for "until it is changed". */
internal fun hasEnd(duration: Long): Boolean = duration > 0 && duration < T.days(30).msecs()

private const val SMALLEST_RATE = 0.005
private const val SAME_RATE = 0.01
