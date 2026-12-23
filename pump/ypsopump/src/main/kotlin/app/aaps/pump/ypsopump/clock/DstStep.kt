package app.aaps.pump.ypsopump.clock

import app.aaps.pump.ypsopump.history.YpsoHistorySync
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * The pump does not follow daylight saving or a new time zone: whether its clock still shows the phone's time from
 * before the latest change of the zone's offset. A change older than a day is left to the user.
 */
sealed interface DstStep {

    data object NotDue : DstStep

    /**
     * A time write leaves the pump's date as it is, so a write now could put the pump on another date than the phone.
     */
    data class Waiting(val transition: Instant) : DstStep

    data class Due(val transition: Instant) : DstStep

    companion object {

        val MAX_AGE: Duration = Duration.ofHours(24)

        /**
         * Chosen: the pump's clock is known to well within this, so neither clock crosses midnight before a write
         * lands.
         */
        private val MIDNIGHT_MARGIN: Duration = Duration.ofMinutes(5)

        fun of(pump: LocalDateTime, phoneMillis: Long, zone: ZoneId): DstStep {
            val at = Instant.ofEpochMilli(phoneMillis)
            // previousTransition takes the one strictly before its argument: the nanosecond counts the transition's own
            // instant.
            val transition = zone.rules.previousTransition(at.plusNanos(1)) ?: return NotDue
            if (Duration.between(transition.instant, at) > MAX_AGE) return NotDue
            if (YpsoHistorySync.isClockOff(Duration.between(LocalDateTime.ofInstant(at, transition.offsetBefore), pump).toMillis())) return NotDue
            val phone = LocalDateTime.ofInstant(at, zone)
            if (!YpsoHistorySync.isClockOff(Duration.between(phone, pump).toMillis())) return NotDue
            val sameDay = pump.toLocalDate() == phone.toLocalDate() && !nearMidnight(pump) && !nearMidnight(phone)
            return if (sameDay) Due(transition.instant) else Waiting(transition.instant)
        }

        private fun nearMidnight(clock: LocalDateTime): Boolean {
            val time = clock.toLocalTime()
            return time < LocalTime.MIDNIGHT.plus(MIDNIGHT_MARGIN) || time > LocalTime.MIDNIGHT.minus(MIDNIGHT_MARGIN)
        }
    }
}

/** In memory only: a restart of AAPS forgets them. A write counts when it goes out, whatever its answer. */
class DstAttempts {

    private val sent = mutableMapOf<Instant, Int>()
    private val withheld = mutableSetOf<Instant>()

    @Synchronized fun mayWrite(transition: Instant): Boolean = (sent[transition] ?: 0) < MAX_WRITES

    @Synchronized fun take(transition: Instant): Boolean {
        if (!mayWrite(transition)) return false
        sent[transition] = (sent[transition] ?: 0) + 1
        return true
    }

    /** An attempt for [transition] ended with nothing sent: the user is told the clock is off instead. */
    @Synchronized fun withheld(transition: Instant) {
        withheld += transition
    }

    /** A set may still come, so the notification that the clock is off waits for it. */
    @Synchronized fun defers(transition: Instant): Boolean = mayWrite(transition) && transition !in withheld

    companion object {

        /** Chosen: bounds every retry, one after a lost answer included. */
        const val MAX_WRITES = 3
    }
}
