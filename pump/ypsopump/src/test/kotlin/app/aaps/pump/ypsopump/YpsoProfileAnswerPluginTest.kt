package app.aaps.pump.ypsopump

import androidx.room.Room
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.clock.FakePhoneTime
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.history.FakeAaps
import app.aaps.pump.ypsopump.history.ScanRadio
import app.aaps.pump.ypsopump.history.YpsoHistoryDatabase
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SETTING_VALUE
import app.aaps.pump.ypsopump.protocol.YpsoCharacteristic.SYSTEM_STATUS
import app.aaps.shared.tests.AAPSLoggerTest
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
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

    private val context = RuntimeEnvironment.getApplication()
    @Volatile private var phone = START
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val pump = YpsoPumpEmulator(clock = { phone }, random = Random(51))
    private val other = YpsoPumpEmulator(clock = { phone }, random = Random(52))
    private val emulator = YpsoEmulatorBleTransport(pump, scope = scope, callbackTimeoutMillis = 300, frameMillis = 0)
    private val radio = ScanRadio(emulator)
    private val stored = mutableMapOf<String, String>()
    private val preferences: Preferences = mock {
        on { get(any<StringNonPreferenceKey>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] ?: "" }
        on { put(any<StringNonPreferenceKey>(), any<String>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] = it.arguments[1] as String }
        on { remove(any<NonPreferenceKey>()) } doAnswer { stored.remove((it.arguments[0] as NonPreferenceKey).key); Unit }
    }
    private val rh: ResourceHelper = mock(defaultAnswer = { call ->
        if (call.method.returnType == String::class.java) call.arguments.joinToString(" ") { arg -> (arg as? Array<*>)?.joinToString(" ") ?: arg.toString() } else null
    })
    private val queued = mutableListOf<CustomCommand>()
    private val commandQueue: CommandQueue = mock {
        onBlocking { customCommand(any()) } doSuspendableAnswer { call ->
            when (val command = call.arguments[0] as CustomCommand) {
                is YpsoReadHistory, is YpsoReadSchedule -> {
                    synchronized(queued) { queued += command }
                    awaitCancellation()
                }

                else                                    -> plugin.executeCustomCommand(command) ?: FakeResult().success(true)
            }
        }
        on { isCustomCommandInQueue(anyOrNull()) } doAnswer { call -> synchronized(queued) { queued.any { (call.arguments[0] as kotlin.reflect.KClass<*>).isInstance(it) } } }
        on { isCustomCommandRunning(anyOrNull()) } doAnswer { false }
    }
    private val notificationManager: NotificationManager = mock {
        on { dismiss(NotificationId.FAILED_UPDATE_PROFILE) } doAnswer { urgentAlarm = null }
    }

    /** The text of core's urgent profile alarm while it is shown: [request] raises and dismisses it as `CommandQueueImplementation.postProfileWriteResult` does. */
    private var urgentAlarm: String? = null
    private val profileFunction: ProfileFunction = mock {
        onBlocking { isProfileChangePending() } doAnswer { effective !== requested }
        onBlocking { getRequestedProfile() } doAnswer { PS(id = switch, timestamp = 0, basalBlocks = emptyList(), isfBlocks = emptyList(), icBlocks = emptyList(), targetBlocks = emptyList(), glucoseUnit = GlucoseUnit.MGDL, profileName = "", timeshift = 0, percentage = 100, duration = 0, iCfg = ICfg("", 0, 0)) }
        onBlocking { getProfile() } doAnswer { effective?.let(::runningProfile) }
    }
    private val aaps = FakeAaps().also { it.now = { phone } }
    private val database = Room.databaseBuilder(context, YpsoHistoryDatabase::class.java, FILE).allowMainThreadQueries().build()
    private val ledger = YpsoHistoryLedger(database)
    private val plugin = YpsoPumpPlugin(
        AAPSLoggerTest(), rh, preferences, commandQueue, notificationManager, mock<BlePreCheck>(),
        radio, MemorySessionStore(), TestVault(), aaps, mock<UserEntryLogger>(), ledger, aaps.persistence, mock<BolusProgressData>(), mock<ConcentrationHelper>(), mock<UiInteraction>(), profileFunction, FakePhoneTime(now = { phone }, elapsed = { phone }), { FakeResult() }
    )

    /** Each schedule read made, by phone time, with what it read; null for one the request made that did not end in a schedule. */
    private val scheduleReads = mutableListOf<Pair<Long, ScheduleRead?>>()

    /** The profile the requested profile switch asks for, and the one AAPS's effective profile switch was made from. */
    private var requested = profile(A)
        set(value) {
            field = value
            switch++
        }

    /** The id of the profile switch that asks for [requested]: each one the user makes is stored anew. */
    private var switch = 1L
    private var effective: PumpProfile? = requested

    init {
        pump.switchProgramOnPump(BasalProgram.A)
        repeat(24) { hour ->
            pump.setHourlyRateOnPump(BasalProgram.A, hour, A[hour] / 100.0)
            pump.setHourlyRateOnPump(BasalProgram.B, hour, B[hour] / 100.0)
        }
        plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
    }

    @After
    fun tearDown() {
        scope.cancel()
        database.close()
        context.deleteDatabase(FILE)
    }

    private fun profile(rates: List<Int>): PumpProfile = values(rates.mapIndexed { hour, rate -> hour * 3600 to rate / 100.0 })

    private fun values(values: List<Pair<Int, Double>>): PumpProfile = mock {
        on { getBasalValues() } doReturn values.map { (seconds, rate) -> Profile.ProfileValue(seconds, rate) }.toTypedArray()
    }

    private fun pair(with: YpsoPumpEmulator = pump) = runBlocking {
        emulator.adapter.createBond(with.address)
        assertThat(plugin.pairPump(YpsoIdentity(with.serial, with.address), with.name)).isTrue()
        plugin.offerKey(with.key)
        connect()
        assertThat(plugin.verifyOfferedKey().success).isTrue()
    }

    private suspend fun connect() {
        plugin.connect("test")
        withTimeout(5_000) { while (!plugin.isConnected() || plugin.isConnecting()) delay(10) }
    }

    private fun queuedNames(): List<String> = synchronized(queued) { queued.map { it::class.simpleName!! } }

    /** Runs the commands waiting in the queue, in order, as the queue would; those they queue run after them. */
    private fun runQueue(): List<String> = runBlocking {
        val ran = mutableListOf<String>()
        while (true) {
            val command = synchronized(queued) { queued.removeFirstOrNull() } ?: break
            if (!plugin.isConnected()) connect()
            plugin.executeCustomCommand(command)
            if (command is YpsoReadSchedule && command.outcome != null) scheduleReads += phone to command.outcome
            ran += command::class.simpleName!!
        }
        ran
    }

    /** Paired, the schedule read at pairing confirmed and the history read once. */
    private fun paired() {
        pair()
        assertThat(runQueue()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        runBlocking { plugin.getPumpStatus("test") }
        runQueue()
        scheduleReads.clear()
    }

    private fun minutes(minutes: Int) {
        phone += minutes * 60_000L
    }

    /** One run of KeepAliveWorker.checkPump, 5 minutes after the last; the answer when it asked for the profile. */
    private fun keepAlive(): PumpEnactResult? {
        minutes(5)
        val runningRate = effective?.let { rateAt(it, phone) }
        return when {
            !plugin.isThisProfileSet(requested) || effective !== requested                      -> request()
            plugin.lastDataTime.value + 15 * 60_000L < phone                                    -> status().let { null }
            runningRate != null && abs(runningRate - plugin.baseBasalRate.cU) > BASAL_STEP     -> status().let { null }
            else                                                                                 -> null
        }
    }

    private fun rateAt(profile: PumpProfile, at: Long): Double {
        val seconds = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(at), ZoneId.systemDefault()).toLocalTime().toSecondOfDay()
        return profile.getBasalValues().last { it.timeAsSeconds <= seconds }.value
    }

    /** A profile switch AAPS sets: the pump is asked unless it runs the profile and an effective switch was made from it. */
    private fun request(): PumpEnactResult = runBlocking {
        if (!plugin.isConnected()) connect()
        val settings = radio.readsOf(SETTING_VALUE)
        plugin.setNewBasalProfile(requested).also {
            if (radio.readsOf(SETTING_VALUE) > settings) scheduleReads += phone to plugin.driver.basal.schedule?.takeIf { held -> held.confirmed }?.let { held -> ScheduleRead.Read(held.schedule) }
            if (it.success) effective = requested
            if (!it.cancelled) urgentAlarm = if (it.success) null else it.comment
            runQueue()
        }
    }

    private fun status() = runBlocking {
        if (!plugin.isConnected()) connect()
        plugin.getPumpStatus("keepalive")
        runQueue()
    }

    private fun operations(): Int = radio.reads.values.sum() + radio.writes.values.sum()

    private fun pumpHour(): Int = LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(phone), ZoneId.systemDefault()).hour

    // Issue 19's pump-specific tests.

    @Test
    fun `a profile switch to the profile the pump runs succeeds as nothing enacted, and sends nothing`() {
        paired()
        requested = profile(A)
        effective = null
        val before = operations()

        val answer = keepAlive()!!

        assertThat(answer.success).isTrue()
        assertThat(answer.enacted).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_no_basal_program}")
        assertThat(operations()).isEqualTo(before)
        assertThat(queuedNames()).isEmpty()
        assertThat(plugin.deliveredBasal()!!.map { it.value }).isEqualTo(A.map { it / 100.0 })
        assertThat(keepAlive()).isNull()
    }

    @Test
    fun `a profile switch to a profile the pump does not run fails, naming the pump's program and the hours, and a bolus given on the pump's menu meanwhile is imported`() {
        paired()
        requested = profile(A.mapIndexed { hour, rate -> if (hour == 2 || hour == 14) rate + 5 else rate })
        effective = requested

        val answer = keepAlive()!!

        assertThat(answer.success).isFalse()
        assertThat(answer.enacted).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 02:00 0.59, ${R.string.ypsopump_basal_rate_to_set} 14:00 0.83")

        assertThat(pump.bolusOnPump(1.5)).isTrue()
        repeat(3) { assertThat(keepAlive()!!.success).isFalse() }
        assertThat(aaps.validBoluses.map { it.amount }).contains(1.5)
    }

    @Test
    fun `a profile switch before the pump's schedule was read reads it and answers from it, and the read queued before reads nothing`() {
        pair()
        requested = profile(A)

        val answer = runBlocking { plugin.setNewBasalProfile(requested) }

        assertThat(answer.success).isTrue()
        assertThat(radio.readsOf(SETTING_VALUE)).isEqualTo(SETTINGS_PER_READ)
        assertThat(queuedNames()).containsExactly("YpsoReadHistory", "YpsoReadSchedule").inOrder()
        runQueue()
        assertThat(radio.readsOf(SETTING_VALUE)).isEqualTo(SETTINGS_PER_READ)
        assertThat(scheduleReads).isEmpty()
    }

    @Test
    fun `a profile switch whose schedule cannot be read fails and says it was not read, and the next request reads it`() {
        pair()
        requested = profile(A)

        val answer = requestWhileReadingSchedule { emulator.breakLink() }

        assertThat(answer.success).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
        synchronized(queued) { queued.clear() }
        assertThat(keepAlive()!!.success).isTrue()
        assertThat(scheduleReads).hasSize(1)
    }

    @Test
    fun `a status that cannot be read raises the alarm at the third request in a row, counted anew after a schedule read`() {
        pair()
        synchronized(queued) { queued.clear() }
        fun statusLost(): Unit = run {
            assertThat(emulator.loseAnswer(EmulatedCommand.STATUS)).isTrue()
            assertThat(keepAlive()!!.success).isFalse()
        }
        repeat(2) { statusLost() }
        assertThat(urgentAlarm).isNull()

        readRatesNow()
        radio.afterRead = { c, _ -> if (c == SETTING_VALUE) emulator.breakLink() }
        readRatesNow()
        radio.afterRead = { _, _ -> }
        repeat(2) { statusLost() }
        assertThat(urgentAlarm).isNull()
        statusLost()
        assertThat(urgentAlarm).isEqualTo("${R.string.ypsopump_basal_not_confirmed}")
    }

    @Test
    fun `a schedule that cannot be read while status can raises the alarm at the third failed read, and no sooner`() {
        pair()
        synchronized(queued) { queued.clear() }
        radio.afterRead = { c, _ -> if (c == SETTING_VALUE) emulator.breakLink() }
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
        assertThat(pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        runBlocking { plugin.getPumpStatus("test") }
        plugin.executeCustomCommand(synchronized(queued) { queued.removeAt(0) })
        val schedule = synchronized(queued) { queued.removeAt(0) } as YpsoReadSchedule
        val base = radio.readsOf(SETTING_VALUE)
        radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) emulator.breakLink() }
        plugin.executeCustomCommand(schedule)
        radio.afterRead = { _, _ -> }
        assertThat(schedule.outcome).isInstanceOf(ScheduleRead.AnswerLost::class.java)

        val answer = runBlocking { connect(); plugin.setNewBasalProfile(profile(B)) }

        assertThat(answer.success).isFalse()
        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_confirmed}")
    }

    @Test
    fun `a program switch on the pump between the user's programming and the switch in AAPS is found by the first request, which reads the schedule`() {
        paired()
        val wanted = B.mapIndexed { hour, rate -> rate + hour % 3 }
        repeat(24) { hour -> assertThat(pump.setHourlyRateOnPump(BasalProgram.B, hour, wanted[hour] / 100.0)).isTrue() }
        minutes(20)
        assertThat(pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        requested = profile(wanted)

        val answers = mutableListOf<PumpEnactResult>()
        repeat(4) { keepAlive()?.let(answers::add) }

        assertThat(answers.map { it.success }).containsExactly(true)
        assertThat(scheduleReads.map { (it.second as ScheduleRead.Read).schedule.program }).containsExactly(BasalProgram.B, BasalProgram.B)
        assertThat(plugin.isThisProfileSet(requested)).isTrue()
    }

    @Test
    fun `rates typed on the pump's menu and a switch in AAPS minutes after a schedule read are found by the first request, with one schedule read`() {
        paired()
        assertThat(plugin.isThisProfileSet(requested)).isTrue()
        minutes(2)
        val hour = (pumpHour() + 6) % 24
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 50) / 100.0)).isTrue()
        requested = profile(A.mapIndexed { h, rate -> if (h == hour) rate + 50 else rate })

        val answer = request()

        assertThat(answer.success).isTrue()
        assertThat(scheduleReads).hasSize(1)
    }

    @Test
    fun `another profile asked for while the schedule differs is answered from a new read, and the same one asked again is not`() {
        paired()
        val hour = (pumpHour() + 12) % 24
        requested = profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        effective = requested
        repeat(36) { keepAlive() }
        val reads = scheduleReads.size
        repeat(13) { if (scheduleReads.size == reads) keepAlive() }
        assertThat(scheduleReads).hasSize(reads + 1)
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 30) / 100.0)).isTrue()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(scheduleReads).hasSize(reads + 1)

        requested = profile(A.mapIndexed { h, rate -> if (h == hour) rate + 30 else rate })

        assertThat(keepAlive()!!.success).isTrue()
        assertThat(scheduleReads).hasSize(reads + 2)
    }

    @Test
    fun `a profile refused for hours, dropped, and asked for again once its rates are typed on the pump is set at the first request`() {
        paired()
        val inForce = requested
        val hour = (pumpHour() + 12) % 24
        val wanted = profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        requested = wanted
        repeat(36) { assertThat(keepAlive()!!.success).isFalse() }
        val reads = scheduleReads.size
        repeat(13) { if (scheduleReads.size == reads) keepAlive() }
        requested = inForce
        effective = inForce
        assertThat(keepAlive()).isNull()
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 20) / 100.0)).isTrue()

        requested = wanted

        assertThat(keepAlive()!!.success).isTrue()
    }

    // Core's urgent alarm for a refused profile.

    /** The user presses the button that reads the pump's rates on the pump's screen in AAPS. */
    private fun readRatesNow() {
        plugin.readScheduleNow()
        assertThat(runQueue()).containsExactly("YpsoReadSchedule")
    }

    /** The profile in force differs from the pump at 05:00 after the user typed another rate there, and AAPS was refused it. */
    private fun changedOnPump() {
        paired()
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, 5, (A[5] + 10) / 100.0)).isTrue()
        readRatesNow()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(urgentAlarm).isNotNull()
    }

    @Test
    fun `the urgent alarm for the profile in force stays while the pump's corrected rates are not confirmed, and goes away once they are read`() {
        changedOnPump()
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, 5, A[5] / 100.0)).isTrue()
        plugin.readScheduleNow()
        val base = radio.readsOf(SETTING_VALUE)
        radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) emulator.breakLink() }
        plugin.executeCustomCommand(synchronized(queued) { queued.removeAt(0) })
        radio.afterRead = { _, _ -> }
        assertThat(plugin.isThisProfileSet(requested)).isFalse()
        assertThat(urgentAlarm).isNotNull()

        readRatesNow()

        assertThat(keepAlive()).isNull()
        assertThat(urgentAlarm).isNull()
    }

    @Test
    fun `the urgent alarm for the profile in force goes away once the pump's history shows the program switched back`() {
        repeat(24) { hour -> pump.setHourlyRateOnPump(BasalProgram.B, hour, (if (hour == 5) A[hour] + 10 else A[hour]) / 100.0) }
        paired()
        assertThat(pump.switchProgramOnPump(BasalProgram.B)).isTrue()
        while (keepAlive() == null) assertThat(phone - START).isLessThan(FOUND_WITHIN_MILLIS)
        repeat(4) { assertThat(keepAlive()!!.success).isFalse() }
        assertThat(urgentAlarm).isNotNull()

        assertThat(pump.switchProgramOnPump(BasalProgram.A)).isTrue()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(plugin.driver.basal.schedule!!.schedule.program).isEqualTo(BasalProgram.A)

        assertThat(keepAlive()).isNull()
        assertThat(urgentAlarm).isNull()
    }

    @Test
    fun `the urgent alarm for a refused new profile stays while a read confirms the rates in force and once the pump has the new ones, until AAPS takes the profile into force`() {
        paired()
        requested = differing()
        assertThat(keepAlive()!!.success).isFalse()

        readRatesNow()

        assertThat(plugin.isThisProfileSet(requested)).isFalse()
        assertThat(urgentAlarm).isNotNull()
        assertThat(keepAlive()!!.success).isFalse()
        assertThat(urgentAlarm).isNotNull()

        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, 5, (A[5] + 10) / 100.0)).isTrue()
        readRatesNow()

        assertThat(plugin.isThisProfileSet(requested)).isTrue()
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
        val schedules = radio.readsOf(SETTING_VALUE)
        repeat(4) { assertThat(keepAlive()).isNull() }

        assertThat(radio.readsOf(SETTING_VALUE)).isEqualTo(schedules)
        assertThat(urgentAlarm).isNull()
    }

    // Profiles the pump cannot hold.

    private fun refused(profile: PumpProfile): PumpEnactResult {
        paired()
        requested = profile
        val before = radio.readsOf(SYSTEM_STATUS)
        val answer = keepAlive()!!
        assertThat(answer.success).isFalse()
        assertThat(radio.readsOf(SYSTEM_STATUS)).isEqualTo(before + 1)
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
        repeat(24) { hour -> assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, nearest[hour] / 100.0)).isTrue() }
        minutes(20)
        requested = values(List(24) { hour -> hour * 3600 to profile[hour / 4] * 0.9 })

        val answer = keepAlive()!!

        assertThat(answer.success).isTrue()
        assertThat(plugin.deliveredBasal()!!.map { it.value }).isEqualTo(nearest.map { it / 100.0 })
    }

    @Test
    fun `a pump moved from the lower to the upper of two rates as near to the profile's is no longer set, and the lower is named`() {
        val hour = (pumpHour() + 12) % 24
        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, 1.04)).isTrue()
        paired()
        requested = values(A.mapIndexed { h, rate -> h * 3600 to if (h == hour) 1.05 else rate / 100.0 })
        assertThat(request().success).isTrue()

        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, 1.06)).isTrue()
        plugin.readScheduleNow()
        runQueue()

        assertThat(plugin.isThisProfileSet(requested)).isFalse()
        assertThat(keepAlive()!!.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} %02d:00 1.04".format(hour))
    }

    // A mismatch over time.

    @Test
    fun `a mismatch the user fixes on the pump's menu at another hour, just after a read at the longest interval, is found within the bound, and the profile then answers as set`() {
        paired()
        val hour = (pumpHour() + 12) % 24
        requested = profile(A.mapIndexed { h, rate -> if (h == hour) rate + 20 else rate })
        effective = requested
        repeat(36) { keepAlive() }
        val readsAtCap = scheduleReads.size
        repeat(12) { if (scheduleReads.size == readsAtCap) keepAlive() }
        assertThat(scheduleReads.size).isGreaterThan(readsAtCap)
        assertThat(plugin.isThisProfileSet(requested)).isFalse()
        val readsBefore = scheduleReads.size

        assertThat(pump.setHourlyRateOnPump(BasalProgram.A, hour, (A[hour] + 20) / 100.0)).isTrue()
        val fixed = phone
        while (keepAlive()?.success != true) assertThat(phone - fixed).isLessThan(FOUND_WITHIN_MILLIS)
        assertThat(phone - fixed).isAtLeast(55 * 60_000L)
        assertThat(pumpHour()).isNotEqualTo(hour)
        assertThat(scheduleReads.size - readsBefore).isEqualTo(1)

        assertThat(plugin.isThisProfileSet(requested)).isTrue()
    }

    // What can happen while the request's status read runs, its one suspension point.

    private fun differing(): PumpProfile = profile(A.mapIndexed { hour, rate -> if (hour == 5) rate + 10 else rate })

    /** Runs [during] once the request's status read has had its answer, before the driver keeps it. */
    private fun requestWhile(during: suspend () -> Unit): PumpEnactResult {
        val base = radio.readsOf(SYSTEM_STATUS)
        radio.afterRead = { c, n -> if (c == SYSTEM_STATUS && n == base + 1) during() }
        return runBlocking { plugin.setNewBasalProfile(requested) }.also { radio.afterRead = { _, _ -> } }
    }

    @Test
    fun `a request to a stopped plugin, or after the pump was removed, answers not read and sends nothing`() {
        paired()
        requested = differing()
        val before = operations()
        plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        assertThat(runBlocking { plugin.setNewBasalProfile(requested) }.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
        assertThat(operations()).isEqualTo(before)
        assertThat(queuedNames()).isEmpty()
        plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        runQueue()
        emulator.adapter.removeBond(pump.address)
        runBlocking { plugin.removePump().join() }
        val removed = operations()

        assertThat(runBlocking { plugin.setNewBasalProfile(requested) }.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")

        assertThat(operations()).isEqualTo(removed)
        assertThat(queuedNames()).isEmpty()
    }

    @Test
    fun `a stop, a removal or another pump paired during the request's status or schedule read keeps nothing of the pump, and the answer is not read`() {
        val interruptions = mapOf<String, suspend () -> Unit>(
            "stop" to { plugin.setPluginEnabledBlocking(PluginType.PUMP, false) },
            "removal" to {
                emulator.adapter.removeBond(pump.address)
                plugin.removePump().join()
            },
            "other pump" to { assertThat(plugin.pairPump(YpsoIdentity(other.serial, other.address), other.name)).isTrue() }
        )
        val reads = mapOf<String, (suspend () -> Unit) -> PumpEnactResult>(
            "status" to { during ->
                requested = differing()
                requestWhile(during)
            },
            "schedule" to { during ->
                requested = differing()
                minutes(10)
                requestWhileReadingSchedule(during)
            }
        )
        for ((read, request) in reads) for ((interruption, during) in interruptions) {
            val name = "$interruption during the $read read"
            paired()

            val answer = request(during)

            assertWithMessage(name).that(answer.success).isFalse()
            assertWithMessage(name).that(answer.comment).isEqualTo("${R.string.ypsopump_basal_not_read}")
            assertWithMessage("$name: status").that(plugin.driver.reading.value).isNull()
            assertWithMessage("$name: schedule").that(plugin.driver.basal.schedule).isNull()
            assertWithMessage("$name: queued").that(queuedNames()).doesNotContain("YpsoReadSchedule")
            plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
            runBlocking { plugin.removePump().join() }
            synchronized(queued) { queued.clear() }
        }
    }

    @Test
    fun `another pump selected during the request's status read still answers for this pump, and its stop forgets it`() {
        paired()
        requested = differing()
        plugin.pluginDescription.enforce(app.aaps.core.interfaces.plugin.EnforcedState.Disabled) { deselected }

        val answer = requestWhile { deselected = true }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        runBlocking { plugin.onStop() }
        assertThat(plugin.isThisProfileSet(requested)).isFalse()
        assertThat(plugin.driver.basal.schedule).isNull()
    }

    @Volatile private var deselected = false

    @Test
    fun `a key offered during the request's status read changes nothing, as only a queued key check installs one`() {
        paired()
        requested = differing()

        val answer = requestWhile { plugin.offerKey(other.key) }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(plugin.driver.reading.value).isNotNull()
        assertThat(queuedNames()).containsExactly("YpsoReadHistory")
    }

    @Test
    fun `a pump restart seen by the request's status read is followed by one schedule read in the request, which answers from it`() {
        paired()
        requested = differing()
        emulator.reboot()
        runBlocking { connect() }
        val settings = radio.readsOf(SETTING_VALUE)

        val answers = listOf(runBlocking { plugin.setNewBasalProfile(requested) }, runBlocking { plugin.setNewBasalProfile(requested) })

        assertThat(answers.map { it.comment }).containsExactly("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70", "${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(radio.readsOf(SETTING_VALUE) - settings).isEqualTo(SETTINGS_PER_READ)
        assertThat(queuedNames()).containsExactly("YpsoReadHistory")
    }

    // What can happen while the request reads the schedule, its other suspension point.

    /** Runs [during] once the request's schedule read has had its third setting, of 26. */
    private fun requestWhileReadingSchedule(during: suspend () -> Unit): PumpEnactResult {
        val base = radio.readsOf(SETTING_VALUE)
        radio.afterRead = { c, n -> if (c == SETTING_VALUE && n == base + 3) during() }
        return runBlocking { plugin.setNewBasalProfile(requested) }.also {
            radio.afterRead = { _, _ -> }
            assertThat(radio.readsOf(SETTING_VALUE)).isAtLeast(base + 3)
        }
    }

    @Test
    fun `a request on a link that went down still answers, and sends nothing`() {
        paired()
        requested = differing()
        emulator.breakLink()
        runBlocking { withTimeout(5_000) { while (plugin.isConnected()) delay(10) } }
        val before = operations()

        val answer = runBlocking { plugin.setNewBasalProfile(requested) }

        assertThat(answer.comment).isEqualTo("${R.string.ypsopump_basal_differs} A ${R.string.ypsopump_basal_rate_to_set} 05:00 0.70")
        assertThat(operations()).isEqualTo(before)
        assertThat(queuedNames()).isEmpty()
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
        val START: Long = LocalDateTime.of(2026, 12, 15, 6, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
}
