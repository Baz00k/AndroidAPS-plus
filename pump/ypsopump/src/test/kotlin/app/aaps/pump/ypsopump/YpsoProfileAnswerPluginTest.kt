package app.aaps.pump.ypsopump

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_STATUS
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.math.abs
import kotlin.random.Random

// [keepAlive] does for this pump what `KeepAliveWorker.checkPump` does every 5 minutes, and [request] what
// `EventProfileChangeRequested` leads to. History and schedule commands wait until the test runs them in the queue's
// order. A schedule read is counted by the settings it selects, whether a queued command or the request made it.
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoProfileAnswerPluginTest {

    private val rig = PluginRig(RuntimeEnvironment.getApplication(), A, FILE)
    private val other = YpsoPumpEmulator(random = Random(52))

    /** The text of core's urgent profile alarm while it is shown: [request] raises and dismisses it as `CommandQueueImplementation.postProfileWriteResult` does. */
    private var urgentAlarm: String? = null

    /** Each schedule read made, by phone time, with what it read; null for one the request made that did not end in a schedule. */
    private val scheduleReads = mutableListOf<Pair<Long, ScheduleRead?>>()

    /** The profile the requested profile switch asks for, and the one AAPS's effective profile switch was made from. */
    private var requested = rig.profile(A)
        set(value) {
            field = value
            switch++
        }

    /** The id of the profile switch that asks for [requested]: each one the user makes is stored anew. */
    private var switch = 1L
    private var effective: PumpProfile? = requested

    init {
        repeat(24) { hour -> rig.pump.setHourlyRateOnPump(BasalProgram.B, hour, B[hour] / 100.0) }
        rig.notificationManager.stub { on { dismiss(NotificationId.FAILED_UPDATE_PROFILE) } doAnswer { urgentAlarm = null } }
        rig.profileFunction.stub {
            onBlocking { isProfileChangePending() } doAnswer { effective !== requested }
            onBlocking { getRequestedProfile() } doAnswer { PS(id = switch, timestamp = 0, basalBlocks = emptyList(), isfBlocks = emptyList(), icBlocks = emptyList(), targetBlocks = emptyList(), glucoseUnit = GlucoseUnit.MGDL, profileName = "", timeshift = 0, percentage = 100, duration = 0, iCfg = ICfg("", 0, 0)) }
            onBlocking { getProfile() } doAnswer { effective?.let(::runningProfile) }
        }
    }

    @After
    fun tearDown() = rig.close()

    private fun values(values: List<Pair<Int, Double>>): PumpProfile = mock {
        on { getBasalValues() } doReturn values.map { (seconds, rate) -> Profile.ProfileValue(seconds, rate) }.toTypedArray()
    }

    private fun runQueue(): List<String> = rig.runQueue { command ->
        if (command is YpsoReadSchedule && command.outcome != null) scheduleReads += rig.phone to command.outcome
    }

    /** Paired, the schedule read at pairing confirmed and the history read once. */
    private fun paired() {
        rig.pair()
        assertThat(runQueue()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        runBlocking { rig.plugin.getPumpStatus("test") }
        runQueue()
        scheduleReads.clear()
    }

    /** One run of KeepAliveWorker.checkPump, 5 minutes after the last; the answer when it asked for the profile. */
    private fun keepAlive(): PumpEnactResult? {
        rig.minutes(5)
        val runningRate = effective?.let { rateAt(it, rig.phone) }
        return when {
            !rig.plugin.isThisProfileSet(requested) || effective !== requested                 -> request()
            rig.plugin.lastDataTime.value + 15 * 60_000L < rig.phone                           -> status().let { null }
            runningRate != null && abs(runningRate - rig.plugin.baseBasalRate.cU) > BASAL_STEP -> status().let { null }
            else                                                                               -> null
        }
    }

    private fun rateAt(profile: PumpProfile, at: Long): Double {
        val seconds = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault()).toLocalTime().toSecondOfDay()
        return profile.getBasalValues().last { it.timeAsSeconds <= seconds }.value
    }

    /** A profile switch AAPS sets: the pump is asked unless it runs the profile and an effective switch was made from it. */
    private fun request(): PumpEnactResult = runBlocking {
        if (!rig.plugin.isConnected()) rig.connect()
        val settings = rig.radio.readsOf(SETTING_VALUE)
        rig.plugin.setNewBasalProfile(requested).also {
            if (rig.radio.readsOf(SETTING_VALUE) > settings) scheduleReads += rig.phone to rig.plugin.driver.basal.schedule?.takeIf { held -> held.confirmed }?.let { held -> ScheduleRead.Read(held.schedule) }
            if (it.success) effective = requested
            if (!it.cancelled) urgentAlarm = if (it.success) null else it.comment
            runQueue()
        }
    }

    private fun status() {
        rig.command { getPumpStatus("keepalive") }
        runQueue()
    }

    // Issue 19's pump-specific tests.

    @Test
    fun `a profile switch to the profile the pump runs succeeds as nothing enacted, and sends nothing`() {
        paired()
        requested = rig.profile(A)
        effective = null
        val before = rig.operations()

        val answer = keepAlive()!!

        assertThat(answer.success).isTrue()
        assertThat(answer.enacted).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_no_basal_program}")
        assertThat(rig.operations()).isEqualTo(before)
        assertThat(rig.queuedNames()).isEmpty()
        assertThat(rig.plugin.deliveredBasal()!!.map { it.value }).isEqualTo(A.map { it / 100.0 })
        assertThat(keepAlive()).isNull()
    }

    @Test
    fun `a profile switch to a profile the pump does not run fails, naming the pump's program and the hours, and a bolus given on the pump's menu meanwhile is imported`() {
        paired()
        requested = rig.profile(A.mapIndexed { hour, rate -> if (hour == 2 || hour == 14) rate + 5 else rate })
        effective = requested

        val answer = keepAlive()!!

        assertThat(answer.success).isFalse()
        assertThat(answer.enacted).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 02:00 0.59, ${R.string.ypsopump_basal_rate_to_set} 14:00 0.83")

        assertThat(rig.pump.bolusOnPump(1.5)).isTrue()
        repeat(3) { assertThat(keepAlive()!!.success).isFalse() }
        assertThat(rig.aaps.validBoluses.map { it.amount }).contains(1.5)
    }

    @Test
    fun `a profile switch before the pump's schedule was read reads it and answers from it, and the read queued before reads nothing`() {
        rig.pair()
        requested = rig.profile(A)

        val answer = runBlocking { rig.plugin.setNewBasalProfile(requested) }

        assertThat(answer.success).isTrue()
        assertThat(rig.radio.readsOf(SETTING_VALUE)).isEqualTo(SETTINGS_PER_READ)
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        runQueue()
        assertThat(rig.radio.readsOf(SETTING_VALUE)).isEqualTo(SETTINGS_PER_READ)
        assertThat(scheduleReads).isEmpty()
    }

    @Test
    fun `a profile switch whose schedule cannot be read fails and says it was not read, and the next request reads it`() {
        rig.pair()
        requested = rig.profile(A)

        val answer = requestWhileReadingSchedule { rig.emulator.breakLink() }

        assertThat(answer.success).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
        rig.clearQueue()
        assertThat(keepAlive()!!.success).isTrue()
        assertThat(scheduleReads).hasSize(1)
    }

    @Test
    fun `a status that cannot be read raises the alarm at the third request in a row, counted anew after a schedule read`() {
        rig.pair()
        rig.clearQueue()
        fun statusLost(): Unit = run {
            assertThat(rig.emulator.loseAnswer(EmulatedCommand.STATUS)).isTrue()
            assertThat(keepAlive()!!.success).isFalse()
        }
        repeat(2) { statusLost() }
        assertThat(urgentAlarm).isNull()

        readRatesNow()
        rig.radio.afterRead = { c, _ -> if (c == SETTING_VALUE) rig.emulator.breakLink() }
        readRatesNow()
        rig.radio.afterRead = { _, _ -> }
        repeat(2) { statusLost() }
        assertThat(urgentAlarm).isNull()
        statusLost()
        assertThat(urgentAlarm).isEqualTo("${R.string.ypsopump_basal_not_confirmed}")
    }

    @Test
    fun `a schedule that cannot be read while status can raises the alarm at the third failed read, and no sooner`() {
        rig.pair()
        rig.clearQueue()
        rig.radio.afterRead = { c, _ -> if (c == SETTING_VALUE) rig.emulator.breakLink() }
        repeat(2) {
            assertThat(keepAlive()!!.success).isFalse()
            assertThat(urgentAlarm).isNull()
        }

        assertThat(keepAlive()!!.success).isFalse()

        assertThat(urgentAlarm).isEqualTo("${R.string.ypsopump_basal_not_read}")
        assertThat(scheduleReads).hasSize(3)
    }

    @Test
    fun `a profile switch whose schedule is not confirmed fails and says so`() {
        paired()
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        runBlocking { rig.plugin.getPumpStatus("test") }
        rig.plugin.executeCustomCommand(rig.take(YpsoReadHistory::class))
        val schedule = rig.take(YpsoReadSchedule::class)
        val base = rig.radio.readsOf(SETTING_VALUE)
        rig.radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) rig.emulator.breakLink() }
        rig.plugin.executeCustomCommand(schedule)
        rig.radio.afterRead = { _, _ -> }
        assertThat(schedule.outcome).isInstanceOf(ScheduleRead.AnswerLost::class.java)

        val answer = runBlocking { rig.connect(); rig.plugin.setNewBasalProfile(rig.profile(B)) }

        assertThat(answer.success).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_confirmed}")
    }

    @Test
    fun `a program switch on the pump between the user's programming and the switch in AAPS is found by the first request, which reads the schedule`() {
        paired()
        val wanted = B.mapIndexed { hour, rate -> rate + hour % 3 }
        repeat(24) { hour -> assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.B, hour, wanted[hour] / 100.0)).isTrue() }
        rig.minutes(20)
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        requested = rig.profile(wanted)

        val answers = mutableListOf<PumpEnactResult>()
        repeat(4) { keepAlive()?.let(answers::add) }

        assertThat(answers.map { it.success }).containsExactly(true)
        assertThat(scheduleReads.map { (it.second as ScheduleRead.Read).schedule.program }).containsExactly(BasalProgram.B, BasalProgram.B)
        assertThat(rig.plugin.isThisProfileSet(requested)).isTrue()
    }

    @Test
    fun `rates typed on the pump's menu and a switch in AAPS minutes after a schedule read are found by the first request, with one schedule read`() {
        paired()
        assertThat(rig.plugin.isThisProfileSet(requested)).isTrue()
        rig.minutes(2)
        val hour = (rig.pumpHour() + 6) % 24
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 50) / 100.0)).isTrue()
        requested = rig.profile(A.mapIndexed { h, rate -> if (h == hour) rate + 50 else rate })

        val answer = request()

        assertThat(answer.success).isTrue()
        assertThat(scheduleReads).hasSize(1)
    }

    @Test
    fun `another profile asked for while the schedule differs is answered from a new read, and the same one asked again is not`() {
        paired()
        val hour = (rig.pumpHour() + 12) % 24
        requested = rig.profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        effective = requested
        repeat(36) { keepAlive() }
        val reads = scheduleReads.size
        repeat(13) { if (scheduleReads.size == reads) keepAlive() }
        assertThat(scheduleReads).hasSize(reads + 1)
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 30) / 100.0)).isTrue()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(scheduleReads).hasSize(reads + 1)

        requested = rig.profile(A.mapIndexed { h, rate -> if (h == hour) rate + 30 else rate })

        assertThat(keepAlive()!!.success).isTrue()
        assertThat(scheduleReads).hasSize(reads + 2)
    }

    @Test
    fun `a profile refused for hours, dropped, and asked for again once its rates are typed on the pump is set at the first request`() {
        paired()
        val inForce = requested
        val hour = (rig.pumpHour() + 12) % 24
        val wanted = rig.profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        requested = wanted
        repeat(36) { assertThat(keepAlive()!!.success).isFalse() }
        val reads = scheduleReads.size
        repeat(13) { if (scheduleReads.size == reads) keepAlive() }
        requested = inForce
        effective = inForce
        assertThat(keepAlive()).isNull()
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 20) / 100.0)).isTrue()

        requested = wanted

        assertThat(keepAlive()!!.success).isTrue()
    }

    // Core's urgent alarm for a refused profile.

    /** The user presses the button that reads the pump's rates on the pump's screen in AAPS. */
    private fun readRatesNow() {
        rig.plugin.readScheduleNow()
        assertThat(runQueue()).containsExactly("YpsoReadSchedule")
    }

    /** The profile in force differs from the pump at 05:00 after the user typed another rate there, and AAPS was refused it. */
    private fun changedOnPump() {
        paired()
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, 5, (A[5] + 10) / 100.0)).isTrue()
        readRatesNow()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(urgentAlarm).isNotNull()
    }

    @Test
    fun `the urgent alarm for the profile in force stays while the pump's corrected rates are not confirmed, and goes away once they are read`() {
        changedOnPump()
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, 5, A[5] / 100.0)).isTrue()
        rig.plugin.readScheduleNow()
        val base = rig.radio.readsOf(SETTING_VALUE)
        rig.radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) rig.emulator.breakLink() }
        rig.plugin.executeCustomCommand(rig.take(YpsoReadSchedule::class))
        rig.radio.afterRead = { _, _ -> }
        assertThat(rig.plugin.isThisProfileSet(requested)).isFalse()
        assertThat(urgentAlarm).isNotNull()

        readRatesNow()

        assertThat(keepAlive()).isNull()
        assertThat(urgentAlarm).isNull()
    }

    @Test
    fun `the urgent alarm for the profile in force goes away once the pump's history shows the program switched back`() {
        repeat(24) { hour -> rig.pump.setHourlyRateOnPump(BasalProgram.B, hour, (if (hour == 5) A[hour] + 10 else A[hour]) / 100.0) }
        paired()
        assertThat(rig.pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        while (keepAlive() == null) assertThat(rig.phone - PluginRig.START).isLessThan(FOUND_WITHIN_MILLIS)
        repeat(4) { assertThat(keepAlive()!!.success).isFalse() }
        assertThat(urgentAlarm).isNotNull()

        assertThat(rig.pump.switchProgramOnPump(BasalProgram.A)).isTrue()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(rig.plugin.driver.basal.schedule!!.schedule.program).isEqualTo(BasalProgram.A)

        assertThat(keepAlive()).isNull()
        assertThat(urgentAlarm).isNull()
    }

    @Test
    fun `the urgent alarm for a refused new profile stays while a read confirms the rates in force and once the pump has the new ones, until AAPS takes the profile into force`() {
        paired()
        requested = differing()
        assertThat(keepAlive()!!.success).isFalse()

        readRatesNow()

        assertThat(rig.plugin.isThisProfileSet(requested)).isFalse()
        assertThat(urgentAlarm).isNotNull()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(urgentAlarm).isNotNull()

        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, 5, (A[5] + 10) / 100.0)).isTrue()
        readRatesNow()

        assertThat(rig.plugin.isThisProfileSet(requested)).isTrue()
        assertThat(urgentAlarm).isNotNull()
        assertThat(keepAlive()!!.success).isTrue()
        assertThat(urgentAlarm).isNull()
    }

    @Test
    fun `the urgent alarm for a refused temporary profile goes away at the first status read after it ended`() {
        paired()
        val inForce = requested
        requested = differing()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(urgentAlarm).isNotNull()

        requested = inForce
        val schedules = rig.radio.readsOf(SETTING_VALUE)
        repeat(4) { assertThat(keepAlive()).isNull() }

        assertThat(rig.radio.readsOf(SETTING_VALUE)).isEqualTo(schedules)
        assertThat(urgentAlarm).isNull()
    }

    // Profiles the pump cannot hold.

    private fun refused(profile: PumpProfile): PumpEnactResult {
        paired()
        requested = profile
        val before = rig.radio.readsOf(SYSTEM_STATUS)
        val answer = keepAlive()!!
        assertThat(answer.success).isFalse()
        assertThat(rig.radio.readsOf(SYSTEM_STATUS)).isEqualTo(before + 1)
        assertThat(scheduleReads).isEmpty()
        return answer
    }

    @Test
    fun `a profile whose rate changes off the full hour, or is above the pump's range, is refused with that reason`() {
        val answer = refused(values(A.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 } + (7 * 3600 + 1800 to 2.0)))
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_profile_off_the_hour} 07:30")
        requested = values(listOf(0 to 0.5, 3 * 3600 to 45.5))
        assertThat(keepAlive()!!.comment).isEqualTo("${R.string.ypsopump_profile_out_of_range} 45.5")
    }

    @Test
    fun `a profile at 90 percent, with rates in every band of the pump's steps, is set when the pump holds the nearest rates, and AAPS is given the pump's`() {
        paired()
        val profile = listOf(0.55, 1.17, 2.0, 5.3, 17.0, 20.0)
        val nearest = List(24) { listOf(49, 106, 180, 480, 1550, 1800)[it / 4] }
        repeat(24) { hour -> assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, nearest[hour] / 100.0)).isTrue() }
        rig.minutes(20)
        requested = values(List(24) { hour -> hour * 3600 to profile[hour / 4] * 0.9 })

        val answer = keepAlive()!!

        assertThat(answer.success).isTrue()
        assertThat(rig.plugin.deliveredBasal()!!.map { it.value }).isEqualTo(nearest.map { it / 100.0 })
    }

    @Test
    fun `a pump moved from the lower to the upper of two rates as near to the profile's is no longer set, and the lower is named`() {
        val hour = (rig.pumpHour() + 12) % 24
        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, 1.04)).isTrue()
        paired()
        requested = values(A.mapIndexed { h, rate -> h * 3600 to if (h == hour) 1.05 else rate / 100.0 })
        assertThat(request().success).isTrue()

        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, 1.06)).isTrue()
        rig.plugin.readScheduleNow()
        runQueue()

        assertThat(rig.plugin.isThisProfileSet(requested)).isFalse()
        assertThat(keepAlive()!!.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} %02d:00 1.04".format(hour))
    }

    // A mismatch over time.

    @Test
    fun `a mismatch the user fixes on the pump's menu at another hour, just after a read at the longest interval, is found within the bound, and the profile then answers as set`() {
        paired()
        val hour = (rig.pumpHour() + 12) % 24
        requested = rig.profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        effective = requested
        repeat(36) { keepAlive() }
        val readsAtCap = scheduleReads.size
        repeat(12) { if (scheduleReads.size == readsAtCap) keepAlive() }
        assertThat(scheduleReads.size).isGreaterThan(readsAtCap)
        assertThat(rig.plugin.isThisProfileSet(requested)).isFalse()
        val readsBefore = scheduleReads.size

        assertThat(rig.pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 20) / 100.0)).isTrue()
        val fixed = rig.phone
        while (keepAlive()?.success != true) assertThat(rig.phone - fixed).isLessThan(FOUND_WITHIN_MILLIS)
        assertThat(rig.phone - fixed).isAtLeast(55 * 60_000L)
        assertThat(rig.pumpHour()).isNotEqualTo(hour)
        assertThat(scheduleReads.size - readsBefore).isEqualTo(1)

        assertThat(rig.plugin.isThisProfileSet(requested)).isTrue()
    }

    // What can happen while the request's status read runs, its one suspension point.

    private fun differing(): PumpProfile = rig.profile(A.mapIndexed { hour, rate -> if (hour == 5) rate + 10 else rate })

    /** Runs [during] once the request's status read has had its answer, before the driver keeps it. */
    private fun requestWhile(during: suspend () -> Unit): PumpEnactResult {
        val base = rig.radio.readsOf(SYSTEM_STATUS)
        rig.radio.afterRead = { c, n -> if (c == SYSTEM_STATUS && n == base + 1) during() }
        return runBlocking { rig.plugin.setNewBasalProfile(requested) }.also { rig.radio.afterRead = { _, _ -> } }
    }

    @Test
    fun `a request to a stopped plugin, or after the pump was removed, answers not read and sends nothing`() {
        paired()
        requested = differing()
        val before = rig.operations()
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(runBlocking { rig.plugin.setNewBasalProfile(requested) }.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
        assertThat(rig.operations()).isEqualTo(before)
        assertThat(rig.queuedNames()).isEmpty()
        rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        runQueue()
        rig.emulator.adapter.removeBond(rig.pump.address)
        runBlocking { rig.plugin.removePump().join() }
        val removed = rig.operations()

        assertThat(runBlocking { rig.plugin.setNewBasalProfile(requested) }.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")

        assertThat(rig.operations()).isEqualTo(removed)
        assertThat(rig.queuedNames()).isEmpty()
    }

    @Test
    fun `a stop, a removal or another pump paired during the request's status or schedule read keeps nothing of the pump, and the answer is not read`() {
        val interruptions = mapOf<String, suspend () -> Unit>(
            "stop" to { rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, false) },
            "removal" to {
                rig.emulator.adapter.removeBond(rig.pump.address)
                rig.plugin.removePump().join()
            },
            "other pump" to { assertThat(rig.plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name)).isTrue() }
        )
        val reads = mapOf<String, (suspend () -> Unit) -> PumpEnactResult>(
            "status" to { during ->
                requested = differing()
                requestWhile(during)
            },
            "schedule" to { during ->
                requested = differing()
                rig.minutes(10)
                requestWhileReadingSchedule(during)
            }
        )
        for ((read, request) in reads) for ((interruption, during) in interruptions) {
            val name = "$interruption during the $read read"
            paired()

            val answer = request(during)

            assertWithMessage(name).that(answer.success).isFalse()
            assertWithMessage(name).that(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
            assertWithMessage("$name: status").that(rig.plugin.driver.reading.value).isNull()
            assertWithMessage("$name: schedule").that(rig.plugin.driver.basal.schedule).isNull()
            assertWithMessage("$name: queued").that(rig.queuedNames()).doesNotContain("YpsoReadSchedule")
            rig.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
            runBlocking { rig.plugin.removePump().join() }
            rig.clearQueue()
        }
    }

    @Test
    fun `another pump selected during the request's status read still answers for this pump, and its stop forgets it`() {
        paired()
        requested = differing()
        rig.plugin.pluginDescription.enforce(app.aaps.core.interfaces.plugin.EnforcedState.Disabled) { deselected }

        val answer = requestWhile { deselected = true }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        runBlocking { rig.plugin.onStop() }
        assertThat(rig.plugin.isThisProfileSet(requested)).isFalse()
        assertThat(rig.plugin.driver.basal.schedule).isNull()
    }

    @Volatile private var deselected = false

    @Test
    fun `a key offered during the request's status read changes nothing, as only a queued key check installs one`() {
        paired()
        requested = differing()

        val answer = requestWhile { rig.plugin.offerKey(other.key) }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(rig.plugin.driver.reading.value).isNotNull()
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory")
    }

    @Test
    fun `a pump restart seen by the request's status read is followed by one schedule read in the request, which answers from it`() {
        paired()
        requested = differing()
        rig.emulator.reboot()
        runBlocking { rig.connect() }
        val settings = rig.radio.readsOf(SETTING_VALUE)

        val answers = listOf(runBlocking { rig.plugin.setNewBasalProfile(requested) }, runBlocking { rig.plugin.setNewBasalProfile(requested) })

        assertThat(answers.map { it.comment }).containsExactly("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70", "${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(rig.radio.readsOf(SETTING_VALUE) - settings).isEqualTo(SETTINGS_PER_READ)
        assertThat(rig.queuedNames()).containsExactly("YpsoReadHistory")
    }

    // What can happen while the request reads the schedule, its other suspension point.

    /** Runs [during] once the request's schedule read has had its third setting, of 26. */
    private fun requestWhileReadingSchedule(during: suspend () -> Unit): PumpEnactResult {
        val base = rig.radio.readsOf(SETTING_VALUE)
        rig.radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) during() }
        return runBlocking { rig.plugin.setNewBasalProfile(requested) }.also {
            rig.radio.afterRead = { _, _ -> }
            assertThat(rig.radio.readsOf(SETTING_VALUE)).isAtLeast(base + 3)
        }
    }

    @Test
    fun `a request on a link that went down still answers, and sends nothing`() {
        paired()
        requested = differing()
        rig.breakLink()
        val before = rig.operations()

        val answer = runBlocking { rig.plugin.setNewBasalProfile(requested) }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(rig.operations()).isEqualTo(before)
        assertThat(rig.queuedNames()).isEmpty()
    }

    private companion object {

        const val FILE = "ypso_profile_answer_test.db"
        val A = List(24) { 50 + 2 * it }
        val B = List(24) { 40 + it }
        const val BASAL_STEP = 0.01

        /** The longest interval: the request at which a read is due reads, and answers from it. */
        const val FOUND_WITHIN_MILLIS = 60 * 60_000L

        /** The active program twice and 24 hourly rates. */
        const val SETTINGS_PER_READ = 26
    }
}
