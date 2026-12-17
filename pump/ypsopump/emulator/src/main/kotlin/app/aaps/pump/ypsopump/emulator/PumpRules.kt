package app.aaps.pump.ypsopump.emulator

import app.aaps.core.interfaces.pump.emulator.EmulatorSpeed
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.NotifiedState
import app.aaps.pump.ypsopump.protocol.PumpMode
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

/** What the pump does on its own and on each order, acting on [d]. The caller holds the pump's lock. */
internal class PumpRules(private val d: PumpData) {

    fun pumpMillis(at: Long): Long = d.pumpAtAnchor + (at - d.phoneAtAnchor)

    fun pumpSeconds(at: Long): Long = Math.floorDiv(pumpMillis(at), 1000L)

    fun pumpClock(at: Long): LocalDateTime = HistoryRow.PUMP_EPOCH.plus(pumpMillis(at), ChronoUnit.MILLIS)

    private fun setPumpClock(at: Long, wall: LocalDateTime) {
        d.pumpAtAnchor = Duration.between(HistoryRow.PUMP_EPOCH, wall).toMillis()
        d.phoneAtAnchor = at
    }

    /** At [at] on the phone clock, the phone time at which the pump clock next reaches a full hour. */
    private fun nextPumpHourAt(at: Long): Long {
        val pump = pumpMillis(at)
        return at + (Math.floorDiv(pump, MS_PER_HOUR) + 1) * MS_PER_HOUR - pump
    }

    fun settle(now: Long) {
        while (d.settledAt < now) {
            val from = d.settledAt
            val to = minOf(now, nextBoundaryAfter(from))
            deliverBasal(from, to)
            d.settledAt = to
            endWhatIsDue(to)
        }
    }

    private fun nextBoundaryAfter(at: Long): Long =
        listOfNotNull(d.fast?.endsAt, d.slow?.endsAt, d.tempBasal?.endsAt, nextPumpHourAt(at)).filter { it > at }.min()

    private fun endWhatIsDue(at: Long) {
        d.fast?.takeIf { it.endsAt <= at }?.let { finishBolus(it, it.endsAt) }
        d.slow?.takeIf { it.endsAt <= at }?.let { finishBolus(it, it.endsAt) }
        d.tempBasal?.takeIf { it.endsAt <= at }?.let { endTempBasal(it, it.endsAt) }
        val day = pumpClock(at).toLocalDate()
        if (day.toEpochDay() > d.pumpDay) {
            append(at, DAILY_TOTAL, stamp = secondsOf(day.atStartOfDay()))
            d.pumpDay = day.toEpochDay()
        }
    }

    private fun deliverBasal(from: Long, to: Long) {
        val level = d.reservoir ?: return
        if (d.mode != PumpMode.RUNNING) return
        val perHour = scheduledRate(from) * (d.tempBasal?.percent ?: 100) / 100.0
        d.reservoir = max(0.0, level - perHour * (to - from) / MS_PER_HOUR)
    }

    fun scheduledRate(at: Long): Int = d.program(d.activeProgram)[pumpClock(at).hour]

    /** Centi-units, with what running boluses have given so far. */
    fun reservoirNow(at: Long): Long? = d.reservoir?.let { level ->
        max(0.0, floor(level - (d.fast?.given(at) ?: 0) - (d.slow?.given(at) ?: 0))).toLong()
    }

    private fun secondsOf(wall: LocalDateTime): Long = Duration.between(HistoryRow.PUMP_EPOCH, wall).seconds

    fun append(at: Long, type: Int, value1: Int = 0, value2: Int = 0, value3: Int = 0, stamp: Long = pumpSeconds(at)): Long {
        val sequence = d.nextSequence++
        d.history += HistoryEntry(stamp, type, value1, value2, value3, sequence)
        if (d.history.size > PumpLimits.EVENT_RING_SIZE) d.history.removeAt(0)
        return sequence
    }

    private fun rewrite(sequence: Long, type: Int, value1: Int, value2: Int = 0, value3: Int = 0) {
        d.history.lastOrNull { it.sequence == sequence }?.apply {
            this.type = type
            this.value1 = value1
            this.value2 = value2
            this.value3 = value3
        }
    }

    /** Index 0 is the newest row. */
    fun row(index: Int): HistoryEntry? = d.history.getOrNull(d.history.size - 1 - index)

    /** A standard bolus starts while a square bolus runs; a combination bolus occupies the slow block. */
    fun canStartBolus(kind: BolusKind, centiUnits: Int, at: Long): Boolean {
        val level = reservoirNow(at) ?: return false
        if (d.mode != PumpMode.RUNNING || level < centiUnits) return false
        val slow = d.slow
        return if (kind == BolusKind.STANDARD) d.fast == null && (slow == null || slow.kind == BolusKind.SQUARE)
        else d.fast == null && slow == null
    }

    /** The caller checked [canStartBolus]. */
    fun startBolus(at: Long, kind: BolusKind, total: Int, immediate: Int, minutes: Int, notifies: Boolean) {
        val running = when (kind) {
            BolusKind.STANDARD    -> STANDARD_RUNNING
            BolusKind.SQUARE      -> SQUARE_RUNNING
            BolusKind.COMBINATION -> COMBINATION_RUNNING
        }
        val sequence = append(at, running)
        val bolus = RunningBolus(sequence, kind, total, immediate, minutes, at, msPerUnit(), notifies)
        if (kind == BolusKind.STANDARD) d.fast = bolus else d.slow = bolus
        if (notifies) notify(at, bolus, NotifiedState.STARTED)
    }

    private fun msPerUnit(): Long = when (d.speed) {
        EmulatorSpeed.REAL -> REAL_MS_PER_UNIT
        EmulatorSpeed.FAST -> FAST_MS_PER_UNIT
    }

    /** False when the block delivers nothing. */
    fun cancelBolus(at: Long, block: BolusBlock): Boolean {
        val bolus = (if (block == BolusBlock.FAST) d.fast else d.slow) ?: return false
        finishBolus(bolus, at)
        return true
    }

    private fun finishBolus(bolus: RunningBolus, at: Long) {
        val given = bolus.given(at)
        d.reservoir = d.reservoir?.let { max(0.0, it - given) }
        when (bolus.kind) {
            BolusKind.STANDARD    -> rewrite(bolus.sequence, STANDARD_DONE, given)
            BolusKind.SQUARE      -> rewrite(bolus.sequence, SQUARE_DONE, given, bolus.elapsedMinutes(at))
            BolusKind.COMBINATION -> rewrite(bolus.sequence, COMBINATION_DONE, given, bolus.immediateGiven(at), bolus.elapsedMinutes(at))
        }
        if (bolus === d.fast) d.fast = null
        if (bolus === d.slow) d.slow = null
        if (bolus.kind == BolusKind.STANDARD) d.delivered += given / CENTI.toDouble()
        if (bolus.notifies) notify(at + END_NOTIFICATION_DELAY_MS, bolus, NotifiedState.ENDED)
    }

    private fun notify(dueAt: Long, bolus: RunningBolus, state: NotifiedState) {
        val fast = bolus.kind == BolusKind.STANDARD
        val value = Bodies.notification(
            fastState = if (fast) state.wire else NotifiedState.IDLE.wire,
            fastSequence = if (fast) bolus.sequence else 0,
            slowState = if (fast) NotifiedState.IDLE.wire else state.wire,
            slowSequence = if (fast) 0 else bolus.sequence,
            counter = d.notificationCounter
        )
        d.notificationCounter = (d.notificationCounter + 1) and 0xFF
        d.outbox += Notification(dueAt, value)
    }

    fun tempBasal(at: Long, percent: Long, minutes: Long): Int {
        if (minutes == 0L) {
            stopTempBasalByCommand(at)
            return ACCEPTED
        }
        val minuteRange = PumpLimits.TEMP_BASAL_MIN_MINUTES.toLong()..PumpLimits.TEMP_BASAL_MAX_MINUTES
        if (percent > PumpLimits.TEMP_BASAL_MAX_PERCENT || minutes !in minuteRange) return VALUE_INVALID
        if (d.mode == PumpMode.STOPPED) return PUMP_STOPPED
        if (percent == 100L) {
            stopTempBasalByCommand(at)
            return ACCEPTED
        }
        if (d.tempBasal != null) return TEMP_BASAL_RUNNING
        val sequence = append(at, TEMP_BASAL_STARTED, percent.toInt(), minutes.toInt())
        lagInStatus(at)
        d.tempBasal = TempBasal(sequence, percent.toInt(), minutes.toInt(), at)
        return ACCEPTED
    }

    /** When status shows a cancel on the menu is not recorded: chosen, at once, as a Stop shows. */
    fun cancelTempBasalOnMenu(at: Long): Boolean {
        val running = d.tempBasal ?: return false
        d.statusLag.clear()
        endTempBasal(running, at)
        return true
    }

    private fun stopTempBasalByCommand(at: Long) {
        val running = d.tempBasal ?: return
        lagInStatus(at)
        endTempBasal(running, at)
    }

    private fun lagInStatus(at: Long) {
        d.statusLag.removeAll { it.at <= at - STATUS_LAG_MS }
        d.statusLag += LaggedChange(at, d.tempBasal)
    }

    /** As it was [STATUS_LAG_MS] ago for a change over Bluetooth; a Stop and an expiry show at once. */
    private fun tempBasalInStatus(at: Long): TempBasal? {
        if (d.mode != PumpMode.RUNNING) return null
        val lagged = d.statusLag.firstOrNull { it.at > at - STATUS_LAG_MS }
        val shown = if (lagged != null) lagged.before else d.tempBasal
        return shown?.takeIf { it.endsAt > at }
    }

    private fun endTempBasal(running: TempBasal, at: Long) {
        rewrite(running.sequence, TEMP_BASAL_ENDED, running.percent, running.elapsedMinutes(at))
        d.tempBasal = null
    }

    fun stop(at: Long) {
        if (d.mode == PumpMode.STOPPED) return
        d.fast?.let { finishBolus(it, at) }
        d.slow?.let { finishBolus(it, at) }
        d.tempBasal?.let { endTempBasal(it, at) }
        d.statusLag.clear()
        append(at, STOP_OR_RUN, PumpMode.STOPPED.wire)
        d.mode = PumpMode.STOPPED
    }

    /** False when the pump does not know its insulin level: it then stays in Stop. */
    fun run(at: Long): Boolean {
        if (d.reservoir == null) return false
        if (d.mode == PumpMode.RUNNING) return true
        append(at, STOP_OR_RUN, PumpMode.RUNNING.wire)
        d.mode = PumpMode.RUNNING
        return true
    }

    fun driftClock(offsetMs: Long) {
        d.pumpAtAnchor += offsetMs
    }

    fun setTime(at: Long, time: LocalTime) {
        val old = pumpClock(at)
        if (old.toLocalTime().truncatedTo(ChronoUnit.SECONDS) != time.truncatedTo(ChronoUnit.SECONDS))
            append(at, TIME_SET, time.hour, time.minute, time.second)
        setPumpClock(at, LocalDateTime.of(old.toLocalDate(), time))
    }

    fun setDate(at: Long, date: LocalDate) {
        val old = pumpClock(at)
        if (old.toLocalDate() == date) return
        append(at, DATE_SET, date.dayOfMonth, date.monthValue, date.year - 2000)
        setPumpClock(at, LocalDateTime.of(date, old.toLocalTime()))
        d.pumpDay = date.toEpochDay()
    }

    fun programBasal(at: Long, rates: IntArray) {
        val other = if (d.activeProgram == BasalProgram.A) BasalProgram.B else BasalProgram.A
        when {
            rates.contentEquals(d.program(d.activeProgram))               -> Unit
            rates.contentEquals(d.program(other)) && d.tempBasal == null -> switchProgram(at, other)
            else                                                         -> rates.copyInto(d.program(d.activeProgram))
        }
    }

    /** False while a temporary basal runs. A switch to the program already active writes nothing. */
    fun switchProgram(at: Long, program: BasalProgram): Boolean {
        if (d.tempBasal != null) return false
        if (program == d.activeProgram) return true
        d.activeProgram = program
        append(at, PROGRAM_CHANGED, program.wire.toInt())
        return true
    }

    fun systemStatus(at: Long): ByteArray {
        val running = d.mode == PumpMode.RUNNING
        val shown = tempBasalInStatus(at)
        val percent = shown?.percent ?: 100
        return Bodies.systemStatus(
            mode = d.mode.wire,
            reservoir = reservoirNow(at) ?: Bodies.LEVEL_UNKNOWN,
            batteryBars = d.batteryBars,
            basal = if (running) (scheduledRate(at) * percent / 100.0).roundToLong() else 0,
            percent = percent.toLong(),
            remaining = shown?.let { max(0L, it.endsAt - at) / MS_PER_MINUTE } ?: 0
        )
    }

    fun bolusStatus(at: Long): ByteArray {
        val idle = Bodies.Block(0, 0, 0, 0)
        val fast = d.fast?.let { Bodies.Block(DELIVERING, it.sequence, it.given(at).toLong(), it.total.toLong()) } ?: idle
        val slow = d.slow
        val combination = slow?.kind == BolusKind.COMBINATION
        return Bodies.bolusStatus(
            fast = fast,
            slow = slow?.let {
                Bodies.Block(if (combination) DELIVERING_COMBINATION else DELIVERING, it.sequence, it.given(at).toLong(), it.total.toLong())
            } ?: idle,
            immediateInjected = if (combination) slow.immediateGiven(at).toLong() else 0,
            immediateTotal = if (combination) slow.immediate.toLong() else 0,
            minutesElapsed = slow?.elapsedMinutes(at)?.toLong() ?: 0,
            minutesProgrammed = slow?.minutes?.toLong() ?: 0
        )
    }

    companion object {

        const val ACCEPTED = 0
        const val VALUE_INVALID = 130
        const val TEMP_BASAL_RUNNING = 134
        const val PUMP_STOPPED = 135

        const val SQUARE_RUNNING = 1
        const val STANDARD_DONE = 2
        const val SQUARE_DONE = 3
        const val PRIMING_FINISHED = 4
        const val PROGRAM_CHANGED = 6
        const val TEMP_BASAL_STARTED = 9
        const val TEMP_BASAL_ENDED = 10
        const val DATE_SET = 12
        const val TIME_SET = 13
        const val STOP_OR_RUN = 14
        const val REWIND_FINISHED = 16
        const val COMBINATION_RUNNING = 17
        const val COMBINATION_DONE = 18
        const val STANDARD_RUNNING = 19
        const val DAILY_TOTAL = 23

        private const val DELIVERING = 1
        private const val DELIVERING_COMBINATION = 3

        const val REAL_MS_PER_UNIT = 1_000L

        // 2 U, the scenarios' bolus that is stopped or loses its link, still runs for a second.
        const val FAST_MS_PER_UNIT = 500L

        const val END_NOTIFICATION_DELAY_MS = 1_000L
        const val STATUS_LAG_MS = 1_000L
        private const val MS_PER_HOUR = 60 * MS_PER_MINUTE
    }
}
