package app.aaps.pump.ypsopump.driver

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** An estimate for the user, read by no delivery path: how long a key lasts is not known for certain. */
object YpsoKeyAge {

    private const val DAY_MILLIS = 24 * 60 * 60_000L
    const val LIFETIME_MILLIS = 28 * DAY_MILLIS
    const val NOTICE_MILLIS = 3 * DAY_MILLIS

    /** Chosen: the user is awake by then, and has the day left to get a new key. */
    private val TIME_OF_SET_DAY: LocalTime = LocalTime.of(9, 0)

    fun endsAt(createdAt: Long): Long = createdAt + LIFETIME_MILLIS

    /** The day the user set goes before the one that follows from the key's date. Null when neither is known. */
    fun reminderAt(createdAt: Long?, setDay: LocalDate?, zone: ZoneId): Long? =
        setDay?.atTime(TIME_OF_SET_DAY)?.atZone(zone)?.toInstant()?.toEpochMilli()
            ?: createdAt?.let { endsAt(it) - NOTICE_MILLIS }
}
