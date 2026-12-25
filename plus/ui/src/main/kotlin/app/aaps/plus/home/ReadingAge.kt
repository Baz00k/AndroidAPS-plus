package app.aaps.plus.home

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.time.T

/**
 * In whole minutes, or null when its time lies too far ahead, so nobody knows how old it is: after the clock was set back, a
 * reading from before stays the newest however old it gets. Upstream's loop refuses it from the same limit on.
 */
fun readingAgeMinutes(timestamp: Long, now: Long): Int? =
    if (timestamp - now > T.mins(MOST_AHEAD_MINUTES).msecs()) null else T.msecs((now - timestamp).coerceAtLeast(0)).mins().toInt()

fun isOldAge(minutes: Int?): Boolean = minutes == null || minutes >= Constants.OLD_BG_MINUTES

private const val MOST_AHEAD_MINUTES = 5L
