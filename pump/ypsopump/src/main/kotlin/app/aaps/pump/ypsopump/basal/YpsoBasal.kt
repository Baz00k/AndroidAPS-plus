package app.aaps.pump.ypsopump.basal

import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.HistoryRow
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.SystemStatus
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import java.time.Duration
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.ceil

/** [confirmed]: read whole, and nothing since shows that the pump changed it. */
data class HeldSchedule(val schedule: PumpSchedule, val confirmed: Boolean)

/**
 * The pump gives its rates by its own clock, so the hours compared are the pump's: a pump clock that is off is told to
 * the user and changes nothing here.
 */
sealed interface ProfileCheck {

    data object Set : ProfileCheck

    data object NotRead : ProfileCheck

    /** A schedule is held, but the pump may have changed it since. */
    data object NotConfirmed : ProfileCheck

    /** [wanted]: the rate to set for each hour that differs, by the pump's clock, in centi-units per hour. */
    data class Differs(val program: BasalProgram, val wanted: Map<Int, Int>) : ProfileCheck

    /** The pump cannot hold the profile's basal, so no schedule read from it can match. */
    data class Unfit(val reason: UnfitProfile) : ProfileCheck
}

/** Rates are in U/h of the pump's insulin. */
sealed interface UnfitProfile {

    data object NotFromMidnight : UnfitProfile

    /** The rate changes at these seconds of the day, which are not full hours. */
    data class OffTheHour(val secondsOfDay: List<Int>) : UnfitProfile

    /** Rates below 0 or above the highest the driver reads from the pump. */
    data class OutOfRange(val rates: List<Double>) : UnfitProfile
}

/** Everything here is read from the pump, in pump units. The AAPS profile is only compared with it. */
class YpsoBasal(private val rebootCounter: () -> Long?, private val phoneTime: PhoneTime) {

    private val lock = Any()
    private var held: HeldSchedule? = null

    /** Since the last whole read the pump showed another rate than the one held, or a change of rates or program. */
    private var changeSeen = false

    private var clock: PumpClockReading? = null
    private var triggers = 0L
    private var wantedFlag = true
    private var doubted: Pair<BasalProgram, List<Int>>? = null
    private val unexplained = mutableSetOf<Triple<Int, Long, Long>>()
    private var triedUnder: Long? = null
    private var failures = 0
    private var failedAt = 0L
    private var recheckOf: Triple<BasalProgram, List<Int>, List<Double>>? = null
    private var rechecks = 0
    private var recheckedAt = 0L
    private var lastRequested: Long? = null
    private var requestedAt = 0L

    fun reset() = synchronized(lock) {
        held = null
        changeSeen = false
        clock = null
        doubted = null
        unexplained.clear()
        triedUnder = null
        failures = 0
        recheckOf = null
        rechecks = 0
        recheckedAt = 0
        want()
    }

    /** A schedule read under another reboot counter than the pump's is no longer confirmed. */
    val schedule: HeldSchedule? get() = synchronized(lock) { current() }

    private fun current(): HeldSchedule? = held?.let { if (it.confirmed && restartedSince(it)) it.copy(confirmed = false) else it }

    private fun restartedSince(held: HeldSchedule): Boolean = held.schedule.rebootCounter != rebootCounter()

    /** A restart wants one read; a read that fails after it is retried as any failed read is. */
    val wanted: Boolean
        get() = synchronized(lock) {
            wantedFlag || (held?.let(::restartedSince) == true && triedUnder != rebootCounter()) || (failures > 0 && phoneTime.now() - failedAt >= waitBefore(failures - 1))
        }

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
                changeSeen = false
                seen(read.schedule.clock)
                if (triggers == began) wantedFlag = false
                triedUnder = read.schedule.rebootCounter
                failures = 0
            }

            ScheduleRead.Abandoned  -> Unit
            else                    -> {
                held = held?.copy(confirmed = false)
                if (read is ScheduleRead.ChangedDuringRead) changeSeen = true
                if (triggers == began) wantedFlag = false
                triedUnder = rebootCounter()
                failures++
                failedAt = phoneTime.now()
            }
        }
    }

    /**
     * The user going back to a profile makes a new switch of it, while core repeats a refused request with the same
     * one.
     */
    fun requested(profileSwitch: Long?) = synchronized(lock) {
        if (profileSwitch != lastRequested) {
            lastRequested = profileSwitch
            requestedAt = phoneTime.now()
        }
    }

    // True when a read is due, and then counted as done. The user may have typed the rates on the pump's menu, which
    // writes no row that is known. The count starts again when a read gives other rates or another program, or another
    // profile is asked for: either says the user is at work on the basal.
    fun recheckDue(profile: List<Pair<Int, Double>>): Boolean = synchronized(lock) {
        val confirmed = current()?.takeIf { it.confirmed }?.schedule ?: return false
        val asked = (hourly(profile) as? Hourly.Rates)?.centi ?: return false
        val content = Triple(confirmed.program, confirmed.rates, asked)
        if (content != recheckOf) {
            recheckOf = content
            rechecks = 0
        }
        val since = maxOf(confirmed.readAt, recheckedAt)
        if (since >= requestedAt && phoneTime.now() - since < waitBefore(rechecks)) return false
        rechecks++
        recheckedAt = phoneTime.now()
        true
    }

    /** For want of a key: what is held is no longer confirmed, and a read stays wanted. */
    fun notTried() = synchronized(lock) { doubt() }

    /**
     * [rowsLost]: the pump wrote rows that were never read, a program change perhaps among them. A clock change on the
     * pump wants no read: [clock] is read after it, and the rates stay what they were.
     */
    fun scanned(newRows: List<HistoryRow>, clock: PumpClockReading, rowsLost: Boolean = false) = synchronized(lock) {
        seen(clock)
        val changed = newRows.any { it.type == PROGRAM_CHANGED }
        if (changed) changeSeen = true
        if (rowsLost || changed) doubt()
    }

    private fun seen(reading: PumpClockReading) {
        if (clock?.let { it.elapsedMillis > reading.elapsedMillis } != true) clock = reading
    }

    /**
     * A read that gives back the same schedule is not repeated for the same rate and percent in the same hour; another
     * rate in that hour is new, and doubts the schedule again.
     */
    fun statusRead(status: SystemStatus): Unit = synchronized(lock) {
        val now = current() ?: return
        val wall = pumpWallClock() ?: return
        if (status.mode != PumpMode.RUNNING) return
        if ((status.reservoir as? Reservoir.Level)?.let { it.centiUnits > 0 } != true) return
        if (hoursAround(wall).any { explains(now.schedule.rates[it], status.tempBasalPercent, status.basalCentiUnitsPerHour) }) return
        changeSeen = true
        if (!now.confirmed) return
        val content = now.schedule.program to now.schedule.rates
        if (doubted != content) {
            doubted = content
            unexplained.clear()
        }
        if (unexplained.add(Triple(wall.hour, status.tempBasalPercent, status.basalCentiUnitsPerHour))) doubt()
    }

    /** How the pump rounds the scaled rate to whole centi-units is not known, so both neighbours are accepted. */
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

    /** The clock was set, or may have been: no reading is held until the next history or schedule read gives one. */
    fun clockChanged() = synchronized(lock) { clock = null }

    fun clockReading(): PumpClockReading? = synchronized(lock) { clock }

    fun pumpWallClock(): LocalDateTime? = synchronized(lock) { clock?.carriedTo(phoneTime.elapsed()) }

    fun pumpHour(): Int? = pumpWallClock()?.hour

    /** Confirmed or not, in centi-units per hour. */
    fun lastRate(pumpHour: Int): Int? = synchronized(lock) { held?.schedule?.rates?.getOrNull(pumpHour) }

    /** [profile] is seconds from midnight and rate, in U/h of the pump's insulin. */
    fun check(profile: List<Pair<Int, Double>>): ProfileCheck = synchronized(lock) { compare(profile, usable = current()?.confirmed == true) }

    /** As [check], but rates that could not be read again still count, unless the pump showed that they changed. */
    fun checkLastRead(profile: List<Pair<Int, Double>>): ProfileCheck = synchronized(lock) { compare(profile, usable = current()?.confirmed == true || !changeSeen) }

    private fun compare(profile: List<Pair<Int, Double>>, usable: Boolean): ProfileCheck {
        val asked = when (val hourly = hourly(profile)) {
            is Hourly.Rates -> hourly.centi
            is Hourly.Unfit -> return ProfileCheck.Unfit(hourly.reason)
        }
        val now = current() ?: return ProfileCheck.NotRead
        if (!usable) return ProfileCheck.NotConfirmed
        val differs = asked.map(::pumpRate).withIndex().filter { (hour, rate) -> now.schedule.rates[hour] != rate }.associate { (hour, rate) -> hour to rate }
        if (differs.isNotEmpty()) return ProfileCheck.Differs(now.schedule.program, differs)
        return ProfileCheck.Set
    }

    private sealed interface Hourly {

        class Rates(val centi: List<Double>) : Hourly

        class Unfit(val reason: UnfitProfile) : Hourly
    }

    private fun hourly(profile: List<Pair<Int, Double>>): Hourly {
        val values = profile.sortedBy { it.first }
        if (values.firstOrNull()?.first != 0) return Hourly.Unfit(UnfitProfile.NotFromMidnight)
        val offHour = values.zipWithNext().filter { (before, block) -> block.first % HOUR_SECONDS != 0 && abs(block.second - before.second) > REPRESENTATION_SLACK }
        if (offHour.isNotEmpty()) return Hourly.Unfit(UnfitProfile.OffTheHour(offHour.map { it.second.first }))
        val rates = values.map { it.second }.distinct()
        val outOfRange = rates.filter { it < -REPRESENTATION_SLACK || it * CENTI > HIGHEST_CENTI }
        if (outOfRange.isNotEmpty()) return Hourly.Unfit(UnfitProfile.OutOfRange(outOfRange))
        return Hourly.Rates((0 until YpsoScheduleReader.HOURS).map { hour -> values.last { it.first <= hour * HOUR_SECONDS }.second * CENTI })
    }

    companion object {

        private const val PROGRAM_CHANGED = 6
        private const val HOUR_SECONDS = 3600
        private const val HOUR_MILLIS = HOUR_SECONDS * 1000L
        private const val CENTI = 100.0

        /**
         * What a double adds to a rate typed in U/h: 0.35 is 35.00000000000001 centi-units. Far below the pump's steps.
         */
        const val REPRESENTATION_SLACK = 1e-6

        private const val SLACK_CENTI = CENTI * REPRESENTATION_SLACK

        /** Chosen: a rate that rounds to the highest the driver reads is taken as that one. */
        private const val HIGHEST_CENTI = YpsoLimits.HOURLY_RATE_MAX_CENTI_UNITS_PER_HOUR + 0.5 + SLACK_CENTI

        /**
         * The rate the pump's menu takes that is nearest to the profile's, both in centi-units per hour, and the lower
         * of two as near. A rate above 0 never becomes 0, which would be no basal.
         */
        fun pumpRate(profileRate: Double): Int {
            if (profileRate <= SLACK_CENTI) return 0
            val step = when {
                profileRate <= 100  -> 1
                profileRate <= 200  -> 2
                profileRate <= 1500 -> 10
                else                -> 50
            }
            return maxOf(LOWEST_RATE, step * ceil((profileRate - SLACK_CENTI) / step - 0.5).toInt())
        }

        /** The menu's lowest rate above 0. */
        private const val LOWEST_RATE = 2

        // Chosen: how long after the last read a failed read is retried, and a schedule that differs is read again. The
        // first three come at AAPS's 5-minute keepalive, while the user is most likely at the pump's menu. A state left
        // alone costs at most about one read an hour.
        val READ_AGAIN_MINUTES = listOf(5L, 5L, 5L, 10L, 20L, 40L, 60L)

        /**
         * Chosen: keepalive runs about every 5 minutes, and a read ends some seconds after the request that queued it.
         */
        const val READ_AGAIN_SLACK_MILLIS = 60_000L

        /** [n] counts from 0. */
        fun waitBefore(n: Int): Long = READ_AGAIN_MINUTES[minOf(n, READ_AGAIN_MINUTES.size - 1)] * 60_000L - READ_AGAIN_SLACK_MILLIS

        /**
         * Chosen: a status read this close to a full hour of the pump's clock may be of either hour. It covers the
         * clock reading's age and drift (tens of seconds were seen).
         */
        const val HOUR_MARGIN_MILLIS = 2 * 60_000L
    }
}
