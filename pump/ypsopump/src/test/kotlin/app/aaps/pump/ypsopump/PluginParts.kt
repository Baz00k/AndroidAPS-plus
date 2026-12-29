package app.aaps.pump.ypsopump

import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import java.lang.management.ManagementFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock

/** How long a test waits for something that is due at once before it fails as hung. */
const val HANG_MILLIS = 30_000L

/** Preferences that keep their strings in [stored]. */
fun preferencesIn(stored: MutableMap<String, String>): Preferences = mock {
    on { get(any<StringNonPreferenceKey>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] ?: "" }
    on { put(any<StringNonPreferenceKey>(), any<String>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] = it.arguments[1] as String }
    on { remove(any<NonPreferenceKey>()) } doAnswer { stored.remove((it.arguments[0] as NonPreferenceKey).key); Unit }
}

/** Answers every string with its resource id and arguments. */
fun resourceIds(): ResourceHelper = mock(defaultAnswer = { call ->
    if (call.method.returnType == String::class.java) call.arguments.joinToString(" ") { arg -> (arg as? Array<*>)?.joinToString(" ") ?: arg.toString() } else null
})

/** Knows the driver's coroutine of each connection attempt, so that a test can wait for its end. */
class ConnectAttempts(private val transport: YpsoBleTransport) : YpsoBleTransport by transport {

    private val last = MutableStateFlow<Job?>(null)

    @OptIn(ExperimentalCoroutinesApi::class)
    override suspend fun connect(address: String): GattConnect {
        last.value = currentCoroutineContext().job.parent
        return transport.connect(address)
    }

    /** Returns once the attempt that [start] begins has ended, connected or not. */
    suspend fun ended(start: () -> Unit) {
        val before = last.value
        start()
        withContext(Dispatchers.Default) { withTimeout(HANG_MILLIS) { last.first { it !== before }!!.join() } }
    }
}

/** Polls, as the JVM tells nobody when a thread comes to a lock another one holds. */
fun awaitAThreadBlockedOnALockHeldHere() {
    val threads = ManagementFactory.getThreadMXBean()
    val here = Thread.currentThread().id
    val deadline = System.nanoTime() + HANG_MILLIS * 1_000_000
    while (threads.getThreadInfo(threads.allThreadIds).none { it?.lockOwnerId == here }) {
        check(System.nanoTime() < deadline) { "no thread came to a lock held here" }
        Thread.yield()
    }
}

class FakeResult : PumpEnactResult {

    override var success = false
    override var enacted = false
    override var comment = ""
    override var duration = 0
    override var absolute = 0.0
    override var percent = 0
    override var isPercent = false
    override var isTempCancel = false
    override var bolusDelivered = 0.0
    override var queued = false
    override var cancelled = false
    override fun success(success: Boolean) = apply { this.success = success }
    override fun cancelled(cancelled: Boolean) = apply { this.cancelled = cancelled }
    override fun enacted(enacted: Boolean) = apply { this.enacted = enacted }
    override fun comment(comment: String) = apply { this.comment = comment }
    override fun comment(ref: TextRef) = this
    override fun duration(duration: Int) = apply { this.duration = duration }
    override fun absolute(absolute: Double) = apply { this.absolute = absolute }
    override fun percent(percent: Int) = apply { this.percent = percent }
    override fun isPercent(isPercent: Boolean) = apply { this.isPercent = isPercent }
    override fun isTempCancel(isTempCancel: Boolean) = apply { this.isTempCancel = isTempCancel }
    override fun bolusDelivered(bolusDelivered: Double) = apply { this.bolusDelivered = bolusDelivered }
    override fun queued(queued: Boolean) = apply { this.queued = queued }
}
