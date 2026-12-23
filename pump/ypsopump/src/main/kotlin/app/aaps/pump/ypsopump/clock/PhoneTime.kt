package app.aaps.pump.ypsopump.clock

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.time.ZoneId

/** The phone's time as the driver uses it, and its waits on it: a test runs both in virtual time. */
interface PhoneTime {

    /** The phone's clock, which the user can set. */
    fun now(): Long

    /** Time since boot, deep sleep included, which a change of the phone's clock does not move. */
    fun elapsed(): Long

    /** The phone's time zone, read at each use. */
    fun zone(): ZoneId

    /** A wait on the queue's thread, where custom commands run in `runBlocking`. */
    suspend fun pause(millis: Long)
}

class SystemPhoneTime : PhoneTime {

    override fun now(): Long = System.currentTimeMillis()
    override fun elapsed(): Long = SystemClock.elapsedRealtime()
    override fun zone(): ZoneId = ZoneId.systemDefault()
    override suspend fun pause(millis: Long) = delay(millis)
}
