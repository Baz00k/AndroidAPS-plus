package app.aaps.pump.ypsopump.clock

import kotlinx.coroutines.delay
import java.time.ZoneId

/** Each part as the test sets it; otherwise the JVM's own time and zone, and real waits. */
class FakePhoneTime(
    var now: () -> Long = System::currentTimeMillis,
    var elapsed: () -> Long = { System.nanoTime() / 1_000_000 },
    var zone: () -> ZoneId = ZoneId::systemDefault,
    var pause: suspend (Long) -> Unit = { delay(it) }
) : PhoneTime {

    override fun now(): Long = now.invoke()
    override fun elapsed(): Long = elapsed.invoke()
    override fun zone(): ZoneId = zone.invoke()
    override suspend fun pause(millis: Long) = pause.invoke(millis)
}
