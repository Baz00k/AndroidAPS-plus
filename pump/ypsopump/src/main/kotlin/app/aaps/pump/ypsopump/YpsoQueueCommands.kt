package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.link.KeyCheck

/**
 * The queue hands a custom command to whichever pump is active and takes no answer for success, so for this and the
 * commands below only the outcome kept in the command counts.
 */
class YpsoVerifyKey(override val statusDescription: String, val offer: Long) : CustomCommand {

    @Volatile var outcome: KeyCheck? = null
        internal set
}

class YpsoReachForRemoval(override val statusDescription: String) : CustomCommand {

    @Volatile var reached = false
        internal set
}

/** A custom command whose history reads write records: a pump removal waits while one runs. */
sealed interface YpsoRecordingCommand : CustomCommand

class YpsoReadHistory(override val statusDescription: String) : YpsoRecordingCommand {

    @Volatile var outcome: HistoryOutcome? = null
        internal set
}

class YpsoReadSchedule(override val statusDescription: String) : CustomCommand {

    @Volatile var outcome: ScheduleRead? = null
        internal set
}

sealed class YpsoSetClock(val part: ClockPart) : YpsoRecordingCommand {

    @Volatile var outcome: ClockSetOutcome? = null
        internal set
}

class YpsoSetTime(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)

class YpsoSetDate(override val statusDescription: String) : YpsoSetClock(ClockPart.DATE)

class YpsoFollowDst(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)
