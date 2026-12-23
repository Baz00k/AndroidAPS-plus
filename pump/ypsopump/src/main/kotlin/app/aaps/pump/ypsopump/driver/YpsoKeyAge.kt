package app.aaps.pump.ypsopump.driver

/** An estimate for the user, read by no delivery path: how long a key lasts is not known for certain. */
object YpsoKeyAge {

    private const val DAY_MILLIS = 24 * 60 * 60_000L
    const val LIFETIME_MILLIS = 28 * DAY_MILLIS
    const val NOTICE_MILLIS = 3 * DAY_MILLIS

    fun endsAt(createdAt: Long): Long = createdAt + LIFETIME_MILLIS

    fun reminderDue(createdAt: Long, now: Long): Boolean = now >= endsAt(createdAt) - NOTICE_MILLIS
}
