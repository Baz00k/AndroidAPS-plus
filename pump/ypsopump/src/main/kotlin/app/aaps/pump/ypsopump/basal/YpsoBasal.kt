package app.aaps.pump.ypsopump.basal

import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs

/** The schedule the driver holds. [confirmed]: read whole, and nothing since shows that the pump changed it. */
data class HeldSchedule(val schedule: PumpSchedule, val confirmed: Boolean)

/** Whether the pump runs an AAPS profile, and if not, why the driver cannot say so. */
sealed interface ProfileCheck {

    data object Set : ProfileCheck

    /** No schedule was read from this pump since the driver started. */
    data object NotRead : ProfileCheck

    /** A schedule is held, but the pump may have changed it since. */
    data object NotConfirmed : ProfileCheck

    /** The pump's [program] gives other rates than the profile in [hours] of its clock. */
    data class Differs(val program: BasalProgram, val hours: List<Int>) : ProfileCheck

    /** The rates agree, but the pump gives them by a clock [minutesAhead] of the phone's, or behind when negative. */
    data class ClockOff(val minutesAhead: Long) : ProfileCheck
}

/**
 * The basal schedule read from the pump, in pump units, and the pump clock it runs by. Nothing here is taken from the
 * AAPS profile, which is only compared with it. A schedule read is [wanted] from the start, and again when the pump
 * restarted, history shows a program change or a clock change, or a status read shows a rate the held schedule does not
 * explain.
 */
class YpsoBasal(private val rebootCounter: () -> Long?, private val zone: () -> ZoneId = ZoneId::systemDefault) {

    private val lock = Any()
    private var held: HeldSchedule? = null
    private var clock: PumpClockReading? = null
    private var triggers = 0L
    private var wantedFlag = true
    private var doubted: Pair<BasalProgram, List<Int>>? = null
    private val unexplained = mutableSetOf<Triple<Int, Long, Long>>()

    /** A new start, or another pump: nothing held is still known. */
    fun reset() = synchronized(lock) {
        held = null
        clock = null
        doubted = null
        unexplained.clear()
        want()
    }

    /** As held now; a schedule read under another reboot counter than the pump's is no longer confirmed. */
    val schedule: HeldSchedule? get() = synchronized(lock) { current() }

    private fun current(): HeldSchedule? = held?.let { if (it.confirmed && restartedSince(it)) it.copy(confirmed = false) else it }

    private fun restartedSince(held: HeldSchedule): Boolean = held.schedule.rebootCounter != rebootCounter()

    val wanted: Boolean get() = synchronized(lock) { wantedFlag || held?.let(::restartedSince) == true }

    fun want() = synchronized(lock) {
        triggers++
        wantedFlag = true
    }

    private fun doubt() {
        held = held?.copy(confirmed = false)
        want()
    }

    /** Taken when a read begins; a trigger after it keeps a read [wanted] after this one ends. */
    fun begin(): Long = synchronized(lock) { triggers }

    fun finished(read: ScheduleRead, began: Long) = synchronized(lock) {
        when (read) {
            is ScheduleRead.Read    -> {
                held = HeldSchedule(read.schedule, confirmed = true)
                seen(read.schedule.clock)
                if (triggers == began) wantedFlag = false
            }

            ScheduleRead.Abandoned  -> Unit
            else                    -> {
                held = held?.copy(confirmed = false)
                wantedFlag = true
            }
        }
    }

    /**
     * Rows of the pump's history seen for the first time, and the clock read with them. A row a later scan reads again
     * says nothing new. [rowsLost]: the pump wrote rows that were never read, a program change perhaps among them.
     */
    fun scanned(newRows: List<HistoryRow>, clock: PumpClockReading, rowsLost: Boolean = false) = synchronized(lock) {
        seen(clock)
        when {
            rowsLost || newRows.any { it.type == PROGRAM_CHANGED }    -> doubt()
            newRows.any { it.type == DATE_SET || it.type == TIME_SET } -> want()
        }
    }

    private fun seen(reading: PumpClockReading) {
        if (clock?.let { it.phoneMillis > reading.phoneMillis } != true) clock = reading
    }

    /**
     * A status read at phone time [at]. A rate the confirmed schedule cannot explain at the pump's hour doubts the
     * schedule and wants a read. A read that gives back the same schedule is not repeated for the same rate and
     * percent in the same hour; another rate in that hour is new, and doubts again.
     */
    fun statusRead(status: SystemStatus, at: Long) = synchronized(lock) {
        val confirmed = current()?.takeIf { it.confirmed }?.schedule ?: return
        val wall = pumpWallClock(at) ?: return
        if (status.mode != PumpMode.RUNNING) return
        if ((status.reservoir as? Reservoir.Level)?.let { it.centiUnits > 0 } != true) return
        if (hoursAround(wall).any { explains(confirmed.rates[it], status.tempBasalPercent, status.basalCentiUnitsPerHour) }) return
        val content = confirmed.program to confirmed.rates
        if (doubted != content) {
            doubted = content
            unexplained.clear()
        }
        if (unexplained.add(Triple(wall.hour, status.tempBasalPercent, status.basalCentiUnitsPerHour))) doubt()
    }

    /** The pump gives the scheduled rate scaled by the temporary percent, rounded to whole centi-units by a rule not recorded. */
    private fun explains(rate: Int, percent: Long, shown: Long): Boolean {
        val scaled = rate * percent
        return shown in scaled / 100..(scaled + 99) / 100
    }

    private fun hoursAround(wall: LocalDateTime): Set<Int> {
        val intoHour = Duration.ofMinutes(wall.minute.toLong()).plusSeconds(wall.second.toLong()).plusNanos(wall.nano.toLong()).toMillis()
        return buildSet {
            add(wall.hour)
            if (intoHour < HOUR_MARGIN_MILLIS) add((wall.hour + 23) % 24)
            if (HOUR_MILLIS - intoHour < HOUR_MARGIN_MILLIS) add((wall.hour + 1) % 24)
        }
    }

    /** The pump's wall clock at phone time [at], from the newest clock reading; null before any. */
    fun pumpWallClock(at: Long): LocalDateTime? = synchronized(lock) {
        clock?.let { it.pumpWallClock.plus(Duration.ofMillis(at - it.phoneMillis)) }
    }

    fun pumpHour(at: Long): Int? = pumpWallClock(at)?.hour

    /** The question for a percent temporary basal: the rate at [pumpHour] in centi-units per hour, or null unless confirmed. */
    fun confirmedRate(pumpHour: Int): Int? = synchronized(lock) { current()?.takeIf { it.confirmed }?.schedule?.rates?.getOrNull(pumpHour) }

    /** [profile] is the profile's rates in U/h of the pump's insulin, as seconds from midnight and rate. */
    fun check(profile: List<Pair<Int, Double>>): ProfileCheck = synchronized(lock) {
        val now = current() ?: return ProfileCheck.NotRead
        if (!now.confirmed) return ProfileCheck.NotConfirmed
        val differs = differingHours(now.schedule.rates, profile)
        if (differs.isNotEmpty()) return ProfileCheck.Differs(now.schedule.program, differs)
        val reading = clock ?: return ProfileCheck.NotConfirmed
        val ahead = Duration.between(LocalDateTime.ofInstant(Instant.ofEpochMilli(reading.phoneMillis), zone()), reading.pumpWallClock).toMillis()
        if (abs(ahead) > YpsoHistorySync.CLOCK_OFF_MILLIS) return ProfileCheck.ClockOff(Math.round(ahead / 60_000.0))
        ProfileCheck.Set
    }

    private fun differingHours(rates: List<Int>, profile: List<Pair<Int, Double>>): List<Int> {
        val values = profile.sortedBy { it.first }
        return (0 until YpsoScheduleReader.HOURS).filter { hour ->
            val from = hour * HOUR_SECONDS
            val to = from + HOUR_SECONDS
            val covering = values.filterIndexed { i, (start, _) -> start < to && (values.getOrNull(i + 1)?.first ?: DAY_SECONDS) > from }
            covering.isEmpty() || covering.any { (_, rate) -> abs(rate - rates[hour] / 100.0) > RATE_TOLERANCE }
        }
    }

    companion object {

        private const val PROGRAM_CHANGED = 6
        private const val DATE_SET = 12
        private const val TIME_SET = 13
        private const val HOUR_SECONDS = 3600
        private const val DAY_SECONDS = 24 * HOUR_SECONDS
        private const val HOUR_MILLIS = HOUR_SECONDS * 1000L

        /** Chosen: half the pump's 0.01 U/h step, so a profile rate the pump cannot hold matches the pump rate nearest it. */
        const val RATE_TOLERANCE = 0.005 + 1e-9

        /**
         * Chosen: a status read this close to a full hour of the pump's clock may be of either hour. It covers the
         * clock reading's age and drift (tens of seconds were seen) and the time between the read and its phone time.
         */
        const val HOUR_MARGIN_MILLIS = 2 * 60_000L
    }
}

/** What the user is told about the pump's basal program, as a notification. */
interface YpsoBasalAlerts {

    /** The pump's [program] differs from the AAPS profile in [hours] of the pump's clock. */
    fun differs(program: BasalProgram, hours: List<Int>)

    fun matches()
}

/** Posts a mismatch once for each cause and takes it back once a confirmed schedule matches, or nothing is held. */
class MismatchBoard(private val alerts: YpsoBasalAlerts) {

    private var shown: ProfileCheck.Differs? = null

    @Synchronized fun review(check: ProfileCheck) {
        when (check) {
            is ProfileCheck.Differs                                        -> if (check != shown) {
                alerts.differs(check.program, check.hours)
                shown = check
            }

            ProfileCheck.Set, ProfileCheck.NotRead, is ProfileCheck.ClockOff -> reset()
            ProfileCheck.NotConfirmed                                      -> Unit
        }
    }

    @Synchronized fun reset() {
        if (shown != null) alerts.matches()
        shown = null
    }
}
