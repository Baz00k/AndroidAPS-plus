package app.aaps.pump.ypsopump.clock

import android.os.SystemClock
import kotlinx.coroutines.delay
import java.time.ZoneId

/** Injected so that a test runs the driver in virtual time. */
interface PhoneTime {

    /** The user can set this clock, so it can jump either way. */
    fun now(): Long

    /** Time since boot, deep sleep included, which a change of the phone's clock does not move. */
    fun elapsed(): Long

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
