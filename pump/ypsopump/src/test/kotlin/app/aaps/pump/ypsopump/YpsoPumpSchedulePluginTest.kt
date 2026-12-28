package app.aaps.pump.ypsopump

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.plugin.EnforcedState
import app.aaps.core.interfaces.notifications.NotificationAction
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_VALUE
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.atLeastOnce
import org.mockito.kotlin.eq
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyBlocking
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoPumpSchedulePluginTest {

    private val rig = PluginRig(RuntimeEnvironment.getApplication(), A, FILE)
    private val other = YpsoPumpEmulator(random = Random(42))

    init {
        repeat(24) { hour -> rig.pump.setHourlyRateOnPump(BasalProgram.B, hour, B[hour] / 100.0) }
        rig.plugin.pluginDescription.enforce(EnforcedState.Disabled) { deselected }
    }

    /** Another pump was selected and this plugin's stop has not run yet. */
    @Volatile private var deselected = false

    @After
    fun tearDown() = rig.close()

    private fun paired(): Unit = run {
        rig.pair()
        assertThat(rig.runQueue()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.status()).containsExactly("YpsoReadHistory")
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
    }

    private fun at(millis: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

    /** A profile switch AAPS asks for, with no queue behind it; the history read it queues is left out. */
    private fun ask(rates: List<Int>): PumpEnactResult = runBlocking { rig.plugin.setNewBasalProfile(rig.profile(rates)) }.also { rig.clearQueue() }

    @Test
    fun `pairing queues one history read and one schedule read, which confirms the pump's program`() {
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(0.0)
        rig.pair()
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()

        rig.runQueue()

        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
        assertThat(rig.plugin.deliveredBasal()!!.map { it.value }).isEqualTo(A.map { it / 100.0 })
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(A[rig.pumpHour()] / 100.0)
    }

    @Test
    fun `a start with a paired pump reads its status first, so that it is usable before the long schedule read`() {
        paired()
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()

        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)

        assertThat(rig.queuedNames()).isEmpty()
        verifyBlocking(rig.commandQueue, atLeastOnce()) { readStatus(any()) }
        assertThat(rig.status()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
    }

    @Test
    fun `a program switch on the pump reaches the schedule through the status, history and schedule commands`() {
        paired()
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()

        runBlocking { rig.plugin.getPumpStatus("test") }
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory")
        val history = rig.take(YpsoReadHistory::class)
        rig.plugin.executeCustomCommand(history)
        assertThat(history.outcome).isInstanceOf(HistoryOutcome.Read::class.java)
        assertThat(rig.queuedNames()).containsExactly("YpsoReadSchedule")
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(A[rig.pumpHour()] / 100.0)

        assertThat(rig.runQueue()).containsExactly("YpsoReadSchedule")

        assertThat(rig.plugin.isThisProfileSet(rig.profile(B))).isTrue()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(B[rig.pumpHour()] / 100.0)
    }

    @Test
    fun `a pump restart and a rate the schedule cannot explain each queue one schedule read, and a clock change on the pump none`() {
        paired()
        val hour = rig.pumpHour()
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, 3.0)).isTrue()
        assertThat(rig.status()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(3.0)
        assertThat(rig.status()).containsExactly("YpsoReadHistory")

        assertThat(rig.pump.setClockOnPump(at(rig.phone).plusSeconds(40))).isTrue()
        assertThat(rig.status()).containsExactly("YpsoReadHistory")

        rig.emulator.reboot()
        assertThat(rig.status()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.driver.basal.schedule?.confirmed).isTrue()
        assertThat(rig.status()).containsExactly("YpsoReadHistory")
    }

    @Test
    fun `a read lost to the link keeps the schedule unconfirmed, with no profile set and the rate last read`() {
        paired()
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        runBlocking { rig.plugin.getPumpStatus("test") }
        val history = rig.take(YpsoReadHistory::class)
        rig.plugin.executeCustomCommand(history)
        val base = rig.radio.readsOf(SETTING_VALUE)
        rig.radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 5) rig.emulator.breakLink() }

        val command = rig.take(YpsoReadSchedule::class)
        assertThat(rig.plugin.executeCustomCommand(command)!!.success).isFalse()

        assertThat(command.outcome).isInstanceOf(ScheduleRead.AnswerLost::class.java)
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(B))).isFalse()
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(A[rig.pumpHour()] / 100.0)
        assertThat(rig.plugin.deliveredBasal()).isNull()
        assertThat(rig.queuedNames()).isEmpty()
        assertThat(runBlocking { rig.plugin.setNewBasalProfile(rig.profile(B)) }.comment).isEqualTo("${R.string.ypsopump_basal_not_confirmed}")
        assertThat(rig.queuedNames()).isEmpty()
    }

    @Test
    fun `a pump clock off by more than five minutes is told to the user, the profile is set by the pump's hours, and the rate is the pump's hour's`() {
        val drift = 3 * 3_600_000L
        assertThat(rig.pump.driftClock(drift)).isTrue()
        rig.pair()
        rig.runQueue()

        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
        val hour = at(rig.phone + drift).hour
        assertThat(hour).isNotEqualTo(rig.pumpHour())
        assertThat(rig.plugin.baseBasalRate.cU).isEqualTo(A[hour] / 100.0)
        verify(rig.notificationManager).post(eq(NotificationId.PUMP_WARNING), any<String>(), eq(NotificationLevel.NORMAL), eq(0), anyOrNull<AlarmSound>(), any<List<NotificationAction>>(), anyOrNull<() -> Boolean>())
        assertThat(runBlocking { rig.plugin.setNewBasalProfile(rig.profile(A)) }.comment).isEqualTo("${R.string.ypsopump_no_basal_program}")
    }

    /** A profile that differs from the pump's program in one hour away from the pump's own, so no status read can show it. */
    private fun mismatchAwayFromNow(): Pair<Int, List<Int>> {
        val hour = (rig.pumpHour() + 12) % 24
        return hour to A.mapIndexed { h, rate -> if (h == hour) rate + 10 else rate }
    }

    @Test
    fun `reading the basal program from the pump screen queues a read the interval would not make yet`() {
        paired()
        val (_, other) = mismatchAwayFromNow()
        assertThat(ask(other).success).isFalse()
        val values = rig.radio.readsOf(SETTING_VALUE)
        assertThat(ask(other).success).isFalse()
        assertThat(rig.status()).containsExactly("YpsoReadHistory")
        assertThat(rig.radio.readsOf(SETTING_VALUE)).isEqualTo(values)

        rig.plugin.readScheduleNow()

        assertThat(rig.queuedNames()).containsExactly("YpsoReadSchedule")
        val command = rig.take(YpsoReadSchedule::class)
        assertThat(rig.plugin.executeCustomCommand(command)!!.success).isTrue()
        assertThat(command.outcome).isInstanceOf(ScheduleRead.Read::class.java)
        assertThat(rig.radio.readsOf(SETTING_VALUE)).isGreaterThan(values)
    }

    @Test
    fun `a schedule read queued before a stop, a removal or the pairing of another pump reads nothing`() {
        val interruptions = mapOf<String, suspend () -> Unit>(
            "stop" to { rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false) },
            "removal" to {
                rig.emulator.adapter.removeBond(rig.pump.address)
                rig.plugin.removePump().join()
            },
            "other pump" to { assertThat(rig.plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name)).isTrue() }
        )
        for ((name, interrupt) in interruptions) {
            rig.pump.switchProgramOnPump(BasalProgram.A)
            paired()
            val command = queuedAfterProgramSwitch()
            runBlocking { interrupt() }
            val reads = rig.radio.readsOf(SETTING_VALUE)

            assertWithMessage(name).that(rig.plugin.executeCustomCommand(command)!!.success).isFalse()

            assertWithMessage(name).that(command.outcome).isInstanceOf(ScheduleRead.NotRead::class.java)
            assertWithMessage("$name: settings read").that(rig.radio.readsOf(SETTING_VALUE)).isEqualTo(reads)
            assertWithMessage("$name: schedule").that(rig.plugin.driver.basal.schedule).isNull()
            rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
            runBlocking { rig.plugin.removePump().join() }
            rig.clearQueue()
        }
    }

    private fun queuedAfterProgramSwitch(): YpsoReadSchedule {
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        runBlocking { rig.plugin.getPumpStatus("test") }
        rig.plugin.executeCustomCommand(rig.take(YpsoReadHistory::class))
        return rig.take(YpsoReadSchedule::class)
    }

    @Test
    fun `a schedule read that ran before the key was verified does not delay the read the verified key queues`() {
        runBlocking {
            rig.emulator.adapter.createBond(rig.pump.address)
            assertThat(rig.plugin.pairPump(YpsoIdentity(rig.pump.serial, rig.pump.address), rig.pump.name)).isTrue()
            val early = YpsoReadSchedule("early")
            assertThat(rig.plugin.executeCustomCommand(early)!!.success).isFalse()
            assertThat(early.outcome).isEqualTo(ScheduleRead.NotRead("no usable key"))
            rig.plugin.offerKey(rig.pump.key)
            rig.connect()
            assertThat(rig.plugin.verifyOfferedKey().success).isTrue()
        }

        assertThat(rig.runQueue()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
    }

    @Test
    fun `a new key reads the schedule at once after a read the old key was refused for`() {
        paired()
        rig.pump.expireKey()
        rig.plugin.readScheduleNow()
        rig.runQueue()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isFalse()

        rig.plugin.offerKey(rig.pump.exchangeKey())
        runBlocking {
            if (!rig.plugin.isConnected()) rig.connect()
            assertThat(rig.plugin.verifyOfferedKey().success).isTrue()
        }

        assertThat(rig.runQueue()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(A))).isTrue()
    }

    @Test
    fun `a schedule read during which another pump is selected ends for this pump, and its stop forgets it`() {
        paired()
        val command = queuedAfterProgramSwitch()
        val base = rig.radio.readsOf(SETTING_VALUE)
        rig.radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 5) deselected = true }

        rig.plugin.executeCustomCommand(command)

        assertThat(command.outcome).isInstanceOf(ScheduleRead.Read::class.java)
        assertThat(rig.plugin.isThisProfileSet(rig.profile(B))).isTrue()
        runBlocking { rig.plugin.onStop() }
        assertThat(rig.plugin.driver.basal.schedule).isNull()
        assertThat(rig.plugin.isThisProfileSet(rig.profile(B))).isFalse()
    }

    private companion object {

        const val FILE = "ypso_schedule_plugin_test.db"
        val A = List(24) { 50 + 2 * it }
        val B = List(24) { 40 + it }
    }
}
