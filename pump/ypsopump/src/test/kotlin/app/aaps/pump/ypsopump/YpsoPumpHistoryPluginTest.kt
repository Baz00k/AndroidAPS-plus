package app.aaps.pump.ypsopump

import kotlinx.coroutines.test.runTest
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.history.FakeAaps
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.ScanFrom
import app.aaps.pump.ypsopump.history.pumpId
import app.aaps.pump.ypsopump.history.rowCount
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.argThat
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.random.Random

/** A queued [YpsoReadHistory] waits, as on the real queue until the status command has ended; the test then runs it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoPumpHistoryPluginTest {

    private val rig = PluginRig(RuntimeEnvironment.getApplication(), List(24) { 80 }, FILE)
    private val other = YpsoPumpEmulator(random = Random(32))

    @After
    fun tearDown() = rig.close()

    private fun queuedHistoryRead(): YpsoReadHistory {
        rig.command { getPumpStatus("test") }
        return rig.take(YpsoReadHistory::class)
    }

    /** The status command, and the history command it queued, run as the queue runs them. */
    private fun statusAndHistory(): HistoryOutcome {
        val command = queuedHistoryRead()
        assertThat(rig.plugin.executeCustomCommand(command)!!.success).isEqualTo(command.outcome is HistoryOutcome.Read)
        return command.outcome!!
    }

    /** A standard bolus on the pump's menu, the phone's time moved on by seconds until it ended; the time it began. */
    private fun bolusOnPump(units: Double): Long {
        val at = rig.phone
        assertThat(rig.pump.bolusOnPump(units)).isTrue()
        repeat(MAX_BOLUS_SECONDS) {
            if (!rig.pump.state(linkUp = true).bolusRunning) return at
            rig.phone += 1_000
        }
        error("the bolus never ended")
    }

    @Test
    fun `a status read queues one history read before it ends, and none while one is queued`() = runBlocking<Unit> {
        rig.pair()
        rig.plugin.getPumpStatus("test")
        assertThat(rig.queuedNames().count { it == "YpsoReadHistory" }).isEqualTo(1)

        rig.plugin.getPumpStatus("test")
        assertThat(rig.queuedNames().count { it == "YpsoReadHistory" }).isEqualTo(1)
        verify(rig.commandQueue, times(1)).customCommand(argThat { this is YpsoReadHistory })
    }

    @Test
    fun `history longer than one read takes comes in read after read, and then nothing more is queued`() {
        rig.pair()
        statusAndHistory()
        bolusOnPump(1.5)
        repeat(ROWS_AWAY / 2) {
            rig.phone += 60_000
            assertThat(rig.pump.suspendOnPump(true)).isTrue()
            assertThat(rig.pump.suspendOnPump(false)).isTrue()
        }

        var reads = 0
        do {
            rig.clearQueue()
            assertThat(statusAndHistory()).isInstanceOf(HistoryOutcome.Read::class.java)
            reads++
        } while ("Status" in rig.queuedNames())

        assertThat(reads).isEqualTo(3)
        assertThat(rig.aaps.boluses.values.single().amount).isEqualTo(1.5)
        assertThat(rig.aaps.basals).hasSize(ROWS_AWAY / 2)
    }

    @Test
    fun `a square bolus AAPS does not take and a pump clock off reach the user as notifications`() {
        rig.pair()
        statusAndHistory()
        assertThat(rig.pump.driftClock(10 * 60_000L)).isTrue()
        rig.aaps.registeredFrom = Long.MAX_VALUE
        assertThat(rig.pump.squareBolusOnPump(1.0, 30)).isTrue()

        statusAndHistory()

        verify(rig.notificationManager).post(eq(NotificationId.PUMP_SYNC_ERROR), any<String>(), eq(NotificationLevel.IMPORTANT), eq(0), anyOrNull<AlarmSound>(), any<List<NotificationAction>>(), anyOrNull<() -> Boolean>())
        verify(rig.notificationManager).post(eq(NotificationId.PUMP_WARNING), any<String>(), eq(NotificationLevel.NORMAL), eq(0), anyOrNull<AlarmSound>(), any<List<NotificationAction>>(), anyOrNull<() -> Boolean>())
    }

    @Test
    fun `a square bolus running on the pump is in AAPS as programmed, and its end corrects that record`() {
        rig.pair()
        statusAndHistory()
        val at = rig.phone
        assertThat(rig.pump.squareBolusOnPump(1.0, 30)).isTrue()
        statusAndHistory()
        val square = rig.aaps.extended.getValue(runningRowId())
        assertExtended(square, at, 1.0, 30)

        rig.phone += 30 * 60_000L + 1_000L
        statusAndHistory()
        assertThat(rig.aaps.extended.values.single()).isSameInstanceAs(square)
        assertExtended(square, at, 1.0, 30)

        val cutAt = rig.phone
        assertThat(rig.pump.squareBolusOnPump(1.2, 60)).isTrue()
        statusAndHistory()
        val cut = rig.aaps.extended.getValue(runningRowId())
        assertExtended(cut, cutAt, 1.2, 60)
        rig.phone += 20 * 60_000L
        assertThat(rig.pump.suspendOnPump(true)).isTrue()
        statusAndHistory()
        assertThat(rig.aaps.extended.values).containsExactly(square, cut).inOrder()
        assertExtended(cut, cutAt, 0.43, 20)
        verify(rig.notificationManager, never()).post(eq(NotificationId.PUMP_SYNC_ERROR), any<String>(), any(), any(), anyOrNull<AlarmSound>(), any<List<NotificationAction>>(), anyOrNull<() -> Boolean>())
    }

    @Test
    fun `a combination bolus running on the pump is in AAPS as programmed, and its end corrects those records`() {
        rig.pair()
        statusAndHistory()
        val at = rig.phone
        assertThat(rig.pump.combinationBolusOnPump(1.0, 0.4, 15)).isTrue()
        statusAndHistory()
        val id = runningRowId()
        assertBolus(rig.aaps.boluses.getValue(id), at, 0.4)
        assertExtended(rig.aaps.extended.getValue(id), at, 0.6, 15)

        rig.phone += 15 * 60_000L + 1_000L
        statusAndHistory()
        assertThat(rig.aaps.boluses.keys).containsExactly(id)
        assertThat(rig.aaps.extended.keys).containsExactly(id)
        assertBolus(rig.aaps.boluses.getValue(id), at, 0.4)
        assertExtended(rig.aaps.extended.getValue(id), at, 0.6, 15)

        val cutAt = rig.phone
        assertThat(rig.pump.combinationBolusOnPump(2.0, 0.5, 30)).isTrue()
        statusAndHistory()
        val cut = runningRowId()
        assertBolus(rig.aaps.boluses.getValue(cut), cutAt, 0.5)
        assertExtended(rig.aaps.extended.getValue(cut), cutAt, 1.5, 30)
        rig.phone += 10 * 60_000L
        assertThat(rig.pump.suspendOnPump(true)).isTrue()
        statusAndHistory()
        assertThat(rig.aaps.boluses.keys).containsExactly(id, cut).inOrder()
        assertThat(rig.aaps.extended.keys).containsExactly(id, cut).inOrder()
        assertBolus(rig.aaps.boluses.getValue(cut), cutAt, 0.5)
        assertExtended(rig.aaps.extended.getValue(cut), cutAt, 0.45, 10)
    }

    private fun assertLastBolus(at: Long, units: Double, of: YpsoPumpPlugin = rig.plugin) {
        assertThat(of.lastBolusAmount.value?.cU).isEqualTo(units)
        assertThat(of.lastBolusTime.value!! - at).isIn(-1_000L..1_000L)
    }

    @Test
    fun `the last bolus is a combination's immediate part once it is given, not a square bolus, and is known again after a start`() {
        rig.pair()
        statusAndHistory()
        assertThat(rig.plugin.lastBolusTime.value).isNull()
        assertThat(rig.plugin.lastBolusAmount.value).isNull()
        bolusOnPump(1.5)
        statusAndHistory()
        val at = rig.phone
        assertThat(rig.pump.combinationBolusOnPump(2.0, 0.5, 30)).isTrue()
        statusAndHistory()
        assertLastBolus(at, 0.5)
        rig.phone += 10 * 60_000L
        assertThat(rig.pump.suspendOnPump(true)).isTrue()
        assertThat(rig.pump.suspendOnPump(false)).isTrue()
        assertThat(rig.pump.squareBolusOnPump(1.0, 15)).isTrue()
        rig.phone += 16 * 60_000L
        statusAndHistory()
        assertLastBolus(at, 0.5)

        val restarted = rig.newPlugin()
        restarted.setPluginEnabledBlocking(PluginType.PUMP, true)
        assertLastBolus(at, 0.5, restarted)
    }

    @Test
    fun `a combination cut short in its immediate part corrects the last bolus to what it gave`() {
        rig.pair()
        statusAndHistory()
        val at = rig.phone
        assertThat(rig.pump.combinationBolusOnPump(6.0, 5.0, 30)).isTrue()
        rig.phone += 2_000
        statusAndHistory()
        assertLastBolus(at, 5.0)
        assertThat(rig.pump.suspendOnPump(true)).isTrue()
        statusAndHistory()

        val given = rig.aaps.boluses.values.single().amount
        assertThat(given).isGreaterThan(0.0)
        assertThat(given).isLessThan(5.0)
        assertLastBolus(at, given)
    }

    /** The pump id of the newest square or combination bolus row the ledger holds, running or finished. */
    private fun runningRowId(): Long = rig.ledger.newestOfTypes(rig.pump.serial, listOf(1, 3, 17, 18))!!.key.pumpId

    private fun assertExtended(record: FakeAaps.Extended, at: Long, units: Double, minutes: Int) {
        assertThat(record.amount).isWithin(1e-9).of(units)
        assertThat(record.duration).isEqualTo(minutes * 60_000L)
        assertThat(record.timestamp - at).isIn(-1_000L..1_000L)
    }

    private fun assertBolus(record: FakeAaps.Bolus, at: Long, units: Double) {
        assertThat(record.amount).isWithin(1e-9).of(units)
        assertThat(record.timestamp - at).isIn(-1_000L..1_000L)
    }

    @Test
    fun `a removed pump takes its history along, and paired again it anchors afresh and imports nothing older`() {
        rig.pair()
        statusAndHistory()
        bolusOnPump(1.0)
        statusAndHistory()
        assertThat(rig.ledger.next(rig.pump.serial)).isNotEqualTo(ScanFrom.Newest)
        bolusOnPump(2.0)
        // Status shows a bolus delivering for a moment after its end.
        rig.phone += 1_000

        runBlocking { rig.plugin.removePump().join() }
        assertThat(rig.ledger.next(rig.pump.serial)).isEqualTo(ScanFrom.Newest)
        assertThat(rig.database.rowCount(rig.pump.serial)).isEqualTo(0)
        assertThat(rig.plugin.lastBolusTime.value).isNull()

        rig.pair()
        statusAndHistory()
        statusAndHistory()
        assertThat(rig.aaps.boluses.values.map { it.amount }).containsExactly(1.0)
    }

    @Volatile private var historyRunning = false

    /** A history read runs from now on; each time the queue is asked whether one runs is sent. Asked twice, the asker is in its wait. */
    private fun runningAsked(): Channel<Unit> {
        historyRunning = true
        return Channel<Unit>(Channel.UNLIMITED).also { asked -> rig.runningCommand = { command -> command == YpsoRecordingCommand::class && historyRunning.also { asked.trySend(Unit) } } }
    }

    @Test
    fun `a removal waits for a running history read, and takes back what the history said`() = runBlocking<Unit> {
        rig.pair()
        statusAndHistory()
        rig.aaps.registeredFrom = Long.MAX_VALUE
        assertThat(rig.pump.squareBolusOnPump(1.0, 30)).isTrue()
        statusAndHistory()
        val asked = runningAsked()

        val removal = rig.plugin.removePump()
        withTimeout(HANG_MILLIS) { repeat(2) { asked.receive() } }
        assertThat(rig.plugin.identity).isNotNull()
        assertThat(rig.ledger.next(rig.pump.serial)).isNotEqualTo(ScanFrom.Newest)

        historyRunning = false
        removal.join()
        assertThat(rig.plugin.identity).isNull()
        assertThat(rig.stored).doesNotContainKey(YpsoStringNonKey.Name.key)
        assertThat(rig.ledger.next(rig.pump.serial)).isEqualTo(ScanFrom.Newest)
        verify(rig.notificationManager).dismiss(NotificationId.PUMP_SYNC_ERROR)
    }

    @Test
    fun `a pairing in place of the pump waits for its running history read`() = runTest {
        rig.pair()
        statusAndHistory()
        val asked = runningAsked()

        val pairing = launch { rig.plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name) }
        repeat(2) { asked.receive() }
        assertThat(rig.plugin.identity?.serial).isEqualTo(rig.pump.serial)
        assertThat(rig.ledger.next(rig.pump.serial)).isNotEqualTo(ScanFrom.Newest)

        historyRunning = false
        pairing.join()
        assertThat(rig.plugin.identity?.serial).isEqualTo(other.serial)
        assertThat(rig.ledger.next(rig.pump.serial)).isEqualTo(ScanFrom.Newest)
    }

    // [command] starts right after the first check found no history read running, and is held at its first record for
    // AAPS until the pump has been forgotten and the plugin either checks the queue again or tells AAPS of a new pump:
    // the latest it can be let go in either order.
    private inner class ReadStartingBehindTheCheck(command: YpsoReadHistory) {

        private val held = CompletableDeferred<Unit>()
        private val forgotten = CompletableDeferred<Unit>()
        private var checks = 0
        lateinit var read: Job

        init {
            rig.aaps.beforeCall = {
                held.complete(Unit)
                forgotten.await()
            }
            rig.aaps.afterNewPump = { forgotten.complete(Unit) }
            rig.runningCommand = { asked ->
                if (asked != YpsoRecordingCommand::class) false
                else if (checks++ == 0) {
                    historyRunning = true
                    read = CoroutineScope(Dispatchers.Default).launch {
                        try {
                            rig.plugin.executeCustomCommand(command)
                        } finally {
                            historyRunning = false
                        }
                    }
                    runBlocking { withTimeout(HANG_MILLIS) { held.await() } }
                    false
                } else {
                    if (rig.plugin.identity?.serial != rig.pump.serial) forgotten.complete(Unit)
                    historyRunning
                }
            }
        }
    }

    @Test
    fun `a history read that starts as a removal or a pairing in place of the pump passes its wait leaves AAPS with no record of the pump that went after the change`() = runBlocking<Unit> {
        val changes = mapOf<String, suspend () -> Unit>(
            "removal" to { rig.plugin.removePump().join() },
            "pairing" to { assertThat(rig.plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name)).isTrue() }
        )
        for ((name, change) in changes) {
            rig.pair()
            statusAndHistory()
            rig.aaps.journal.clear()
            bolusOnPump(1.0)
            val late = ReadStartingBehindTheCheck(queuedHistoryRead())

            change()
            late.read.join()

            assertWithMessage(name).that(rig.plugin.identity?.serial).isNotEqualTo(rig.pump.serial)
            assertWithMessage(name).that(rig.aaps.registeredSerial).isNotEqualTo(rig.pump.serial)
            assertWithMessage(name).that(rig.aaps.serialsSinceNewPump()).doesNotContain(rig.pump.serial)
            assertWithMessage(name).that(rig.aaps.journal).contains(FakeAaps.NEW_PUMP)
        }
    }

    @Test
    fun `a pump paired in place of another takes the other's history along, and what it told the user`() {
        rig.pair()
        statusAndHistory()
        bolusOnPump(1.0)
        statusAndHistory()
        assertThat(rig.plugin.lastBolusTime.value).isNotNull()
        rig.aaps.registeredFrom = Long.MAX_VALUE
        assertThat(rig.pump.squareBolusOnPump(1.0, 30)).isTrue()
        statusAndHistory()
        assertThat(rig.ledger.next(rig.pump.serial)).isNotEqualTo(ScanFrom.Newest)

        runBlocking { assertThat(rig.plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name)).isTrue() }

        assertThat(rig.ledger.next(rig.pump.serial)).isEqualTo(ScanFrom.Newest)
        assertThat(rig.database.rowCount(rig.pump.serial)).isEqualTo(0)
        assertThat(rig.plugin.lastBolusTime.value).isNull()
        verify(rig.notificationManager).dismiss(NotificationId.PUMP_SYNC_ERROR)
    }

    @Test
    fun `a history read queued before the plugin stopped reads nothing`() = runBlocking<Unit> {
        rig.pair()
        statusAndHistory()
        bolusOnPump(1.0)
        rig.plugin.getPumpStatus("test")
        val command = rig.take(YpsoReadHistory::class)

        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(rig.plugin.executeCustomCommand(command)!!.success).isFalse()

        assertThat(command.outcome).isInstanceOf(HistoryOutcome.NotRead::class.java)
        assertThat(rig.aaps.boluses).isEmpty()
    }

    private companion object {

        const val FILE = "ypso_history_plugin_test.db"
        const val ROWS_AWAY = 250
        const val MAX_BOLUS_SECONDS = 60
    }
}
