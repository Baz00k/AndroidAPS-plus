package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.link.KeyCheck

/**
 * Queued so the command queue opens the link: the pump answers under the offered key, or it is not installed. The queue
 * hands a custom command to whichever pump is active and reads no answer as success, so only [outcome] counts.
 */
class YpsoVerifyKey(override val statusDescription: String, val offer: Long) : CustomCommand {

    @Volatile var outcome: KeyCheck? = null
        internal set
}

/** Queued before a removal: the pump is reached if a status read succeeds. Only [reached] counts, as for [YpsoVerifyKey]. */
class YpsoReachForRemoval(override val statusDescription: String) : CustomCommand {

    @Volatile var reached = false
        internal set
}

/** A custom command whose history reads write records: a pump removal waits while one runs. */
sealed interface YpsoRecordingCommand : CustomCommand

/** Queued by a status read: one read of the pump's history and its import into AAPS. The queue takes one at a time. */
class YpsoReadHistory(override val statusDescription: String) : YpsoRecordingCommand {

    @Volatile var outcome: HistoryOutcome? = null
        internal set
}

/** Queued when the driver wants the pump's basal schedule read: one read of the active program and its rates. */
class YpsoReadSchedule(override val statusDescription: String) : CustomCommand {

    @Volatile var outcome: ScheduleRead? = null
        internal set
}

/** Sets the pump's clock to the phone's, the time or the date. Only [outcome] counts, as for [YpsoVerifyKey]. */
sealed class YpsoSetClock(val part: ClockPart) : YpsoRecordingCommand {

    @Volatile var outcome: ClockSetOutcome? = null
        internal set
}

class YpsoSetTime(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)

class YpsoSetDate(override val statusDescription: String) : YpsoSetClock(ClockPart.DATE)

/** Queued by a read that finds the pump on the phone's time from before a change of the phone's local time. */
class YpsoFollowDst(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)
