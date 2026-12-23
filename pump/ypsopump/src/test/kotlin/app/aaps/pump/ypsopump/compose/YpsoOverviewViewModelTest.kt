package app.aaps.pump.ypsopump.compose

import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.Event
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.ui.compose.pump.PumpInfoRow
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.protocol.ble.GattConnect
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import com.google.common.truth.Truth.assertThat
import app.aaps.pump.ypsopump.link.YpsoLink
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.clearInvocations
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.pump.ypsopump.FakeResult
import app.aaps.pump.ypsopump.YpsoSetClock
import app.aaps.pump.ypsopump.YpsoSetDate
import app.aaps.pump.ypsopump.YpsoSetTime
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.history.LastBolus
import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.core.interfaces.queue.CustomCommand
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import kotlin.reflect.KClass
import app.aaps.core.ui.R as CoreUiR

@OptIn(ExperimentalCoroutinesApi::class)
class YpsoOverviewViewModelTest {

    private var notBonded = false
    private val fixture = PluginFixture { emulator ->
        object : YpsoBleTransport by emulator {
            override suspend fun connect(address: String): GattConnect = if (notBonded) GattConnect.NotBonded else emulator.connect(address)
        }
    }
    private val rxBus: RxBus = mock { on { toFlow(any<KClass<Event>>()) } doReturn emptyFlow() }
    private val dateUtil: DateUtil = mock {
        on { timeString(any<Long>()) } doReturn "06:00"
        on { dateAndTimeString(any<Long>()) } doAnswer { "at ${it.arguments[0]}" }
    }
    private val ch: ConcentrationHelper = mock {
        on { insulinAmountAgoString(any(), any()) } doAnswer { "${(it.arguments[0] as PumpInsulin).cU} U at ${it.arguments[1]}" }
        on { basalRateString(any(), any(), any()) } doAnswer { "${(it.arguments[0] as PumpRate).cU} U/h" }
        on { toPumpRate(any()) } doAnswer { PumpRate(it.arguments[0] as Double) }
        on { basalTbrString(any(), any(), any(), any(), any(), any()) } doAnswer { "E ${(it.arguments[0] as PumpRate).cU} U/h at ${it.arguments[1]} for ${it.arguments[2]}" }
    }
    private val viewModels = ViewModelStore()
    private val viewModelJobs = mutableListOf<Job>()

    /** The screen runs on the test's scheduler; what the test started is joined before it ends, so none of it outlives Main. */
    private fun overviewTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            body()
        } finally {
            viewModels.clear()
            viewModelJobs.joinAll()
            fixture.stop()
        }
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun TestScope.overview(): YpsoOverviewViewModel {
        val factory = viewModelFactory {
            initializer { YpsoOverviewViewModel(fixture.plugin, fixture.rh, fixture.commandQueue, dateUtil, ch, fixture.pumpSync, fixture.phoneTime, rxBus) }
        }
        return ViewModelProvider.create(viewModels, factory)[YpsoOverviewViewModel::class].also { model ->
            viewModelJobs += model.viewModelScope.coroutineContext.job
            backgroundScope.launchCollecting(model)
        }
    }

    private fun CoroutineScope.launchCollecting(model: YpsoOverviewViewModel) = launch(start = CoroutineStart.UNDISPATCHED) { model.uiState.collect {} }

    private fun YpsoOverviewViewModel.labels() = uiState.value.infoRows.map { (it as PumpInfoRow).label }

    private fun YpsoOverviewViewModel.row(label: Int) = uiState.value.infoRows.map { it as PumpInfoRow }.single { it.label == fixture.rh.gs(label) }

    @Test
    fun `the screen with no pump says that none is paired`() = overviewTest {
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
        assertThat(overview.uiState.value.infoRows).isEmpty()
    }

    @Test
    fun `the screen follows pairing and unpairing at once`() = overviewTest {
        val overview = overview()

        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        runCurrent()
        assertThat(overview.labels()).contains(fixture.rh.gs(CoreUiR.string.serial_number))
        assertThat(overview.uiState.value.statusBanner?.text).isNotEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))

        fixture.plugin.driver.forgetPump()
        runCurrent()
        assertThat(overview.uiState.value.infoRows).isEmpty()
        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
    }

    @Test
    fun `the key row says when a key with a date was made and when its 28 days end`() = overviewTest {
        val overview = overview()
        val made = 1_795_000_000_000L
        fixture.pairWithKey(createdAt = made)
        runCurrent()

        assertThat(overview.row(R.string.ypsopump_key).value).isEqualTo(fixture.rh.gs(R.string.ypsopump_key_ok_dated, "at $made", "at ${made + 28 * 24 * 60 * 60_000L}"))
    }

    @Test
    fun `the key row of a key with no date says the date is not known`() = overviewTest {
        val overview = overview()
        fixture.pairWithKey()
        runCurrent()

        assertThat(overview.row(R.string.ypsopump_key).value).isEqualTo(fixture.rh.gs(R.string.ypsopump_key_ok))
    }

    @Test
    fun `the key row of a rejected key says so in its own short text`() = overviewTest {
        val overview = overview()
        fixture.pairWithKey()
        fixture.pump.exchangeKey()
        runBlocking { fixture.plugin.getPumpStatus("test") }
        runCurrent()

        assertThat(overview.row(R.string.ypsopump_key)).isEqualTo(
            PumpInfoRow(fixture.rh.gs(R.string.ypsopump_key), fixture.rh.gs(R.string.ypsopump_key_rejected_here), StatusLevel.CRITICAL)
        )
    }

    @Test
    fun `the firmware of the last connection is shown`() = overviewTest {
        val overview = overview()
        fixture.pairWithKey()
        runCurrent()

        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.MINIMUM_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }

    @Test
    fun `a lost bond is a row named for the bond`() = overviewTest {
        val overview = overview()
        fixture.pairWithKey()
        fixture.plugin.disconnect("test")
        notBonded = true
        fixture.plugin.connect("test")
        overview.uiState.first { state -> state.infoRows.any { (it as PumpInfoRow).label == fixture.rh.gs(R.string.ypsopump_bond) } }

        assertThat(overview.row(R.string.ypsopump_bond).value).isEqualTo(fixture.rh.gs(R.string.ypsopump_bond_lost_here))
        assertThat(overview.labels()).doesNotContain(fixture.rh.gs(R.string.ypsopump_bond_again))
    }

    @Test
    fun `the firmware is shown as soon as a connection reads it, before any status`() = overviewTest {
        val overview = overview()
        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        fixture.plugin.offerKey(fixture.pump.key)
        runCurrent()
        assertThat(overview.labels()).doesNotContain(fixture.rh.gs(CoreUiR.string.firmware))

        runBlocking { fixture.connect() }
        runCurrent()

        assertThat(fixture.plugin.driver.reading.value).isNull()
        assertThat(overview.row(CoreUiR.string.firmware).value).isEqualTo(with(YpsoLink.MINIMUM_FIRMWARE) { fixture.rh.gs(R.string.ypsopump_firmware_version, major, minor, patch) })
    }

    private fun YpsoOverviewViewModel.actions() = uiState.value.let { it.primaryActions + it.managementActions }.filter { it.visible }.map { it.label }

    @Test
    fun `while a removal runs the screen says so and offers no action`() = overviewTest {
        fixture.pairWithKey()
        val answer = CompletableDeferred<PumpEnactResult>()
        fixture.customCommand = { answer.await() }
        val overview = overview()
        assertThat(overview.actions()).isNotEmpty()

        val removal = fixture.plugin.removePump()
        runCurrent()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_unpairing))
        assertThat(overview.actions()).isEmpty()
        answer.complete(FakeResult().success(true))
        runBlocking { removal.join() }
        runCurrent()
        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_no_pump))
        assertThat(overview.actions()).containsExactly(fixture.rh.gs(CoreUiR.string.pump_pair))
    }

    @Test
    fun `the last bolus, the base basal rate, also while the schedule is in doubt, and a running extended bolus have a row each`() = overviewTest {
        whenever(fixture.ledger.lastBolus(any())).thenReturn(LastBolus(BOLUS_AT, 150))
        fixture.pairWithKey()
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
        fixture.connect()
        fixture.plugin.driver.readSchedule()
        fixture.emulator.loseSettingRead()
        fixture.plugin.driver.readSchedule()
        assertThat(fixture.plugin.driver.basal.schedule?.confirmed).isFalse()
        fixture.extendedBolus = PumpSync.PumpState.ExtendedBolus(timestamp = BOLUS_AT, duration = 30 * 60_000L, amount = 1.0, rate = 2.0)
        val overview = overview()
        runCurrent()

        assertThat(overview.row(CoreUiR.string.last_bolus_label).value).isEqualTo("1.5 U at $BOLUS_AT")
        assertThat(overview.row(CoreUiR.string.base_basal_rate_label).value).isEqualTo("${fixture.plugin.baseBasalRate.cU} U/h")
        assertThat(overview.row(CoreUiR.string.extended_bolus_label).value).isEqualTo("E 2.0 U/h at $BOLUS_AT for 30")
    }

    @Test
    fun `with no bolus known, no basal program read and nothing running, none of their rows is shown`() = overviewTest {
        val overview = overview()
        fixture.pairWithKey()
        runBlocking { fixture.plugin.getPumpStatus("test") }
        runCurrent()

        assertThat(fixture.plugin.driver.reading.value!!.status.tempBasalMinutesRemaining.toInt()).isEqualTo(0)
        assertThat(overview.labels()).contains(fixture.rh.gs(CoreUiR.string.battery_label))
        assertThat(overview.labels()).containsNoneIn(
            listOf(CoreUiR.string.last_bolus_label, CoreUiR.string.base_basal_rate_label, CoreUiR.string.tempbasal_label, CoreUiR.string.extended_bolus_label).map { fixture.rh.gs(it) }
        )
    }

    @Test
    fun `while YpsoPump is not the selected pump, a stored pump is shown with Unpair as its only action and the reason`() = overviewTest {
        fixture.pairWithKey()
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_not_selected_paired))
        assertThat(overview.labels()).containsExactly(fixture.rh.gs(CoreUiR.string.serial_number))
        assertThat(overview.actions()).containsExactly(fixture.rh.gs(CoreUiR.string.pump_unpair))
    }

    @Test
    fun `while YpsoPump is not the selected pump and none is stored, the screen gives the reason and no action`() = overviewTest {
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        val overview = overview()

        assertThat(overview.uiState.value.statusBanner?.text).isEqualTo(fixture.rh.gs(R.string.ypsopump_not_selected))
        assertThat(overview.uiState.value.infoRows).isEmpty()
        assertThat(overview.actions()).isEmpty()
    }

    @Test
    fun `refreshing after YpsoPump stopped being the selected pump queues nothing`() = overviewTest {
        fixture.pairWithKey()
        val overview = overview()
        val refresh = overview.uiState.value.primaryActions.single { it.label == fixture.rh.gs(CoreUiR.string.refresh) }
        fixture.plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        clearInvocations(fixture.commandQueue)

        refresh.onClick()
        runCurrent()

        fixture.assertNothingQueued()
    }

    private val berlin = ZoneId.of("Europe/Berlin")

    /** The phone at [phone] in Berlin, and the pump's clock read as [pump] just now. */
    private fun clocks(phone: LocalDateTime, pump: LocalDateTime) {
        val phoneMillis = phone.atZone(berlin).toInstant().toEpochMilli()
        fixture.phoneTime.now = { phoneMillis }
        fixture.phoneTime.zone = { berlin }
        fixture.plugin.driver.basal.scanned(emptyList(), PumpClockReading(pump, phoneMillis, 0, fixture.phoneTime.elapsed()))
    }

    private val setTime get() = fixture.rh.gs(R.string.ypsopump_set_time)
    private val setDate get() = fixture.rh.gs(R.string.ypsopump_set_date)

    @Test
    fun `the clock actions are offered only while a pump is paired with a usable key`() = overviewTest {
        val overview = overview()
        assertThat(overview.actions()).containsNoneOf(setTime, setDate)

        fixture.emulator.adapter.createBond(fixture.pump.address)
        fixture.plugin.pairPump(fixture.identity, fixture.pump.name)
        runCurrent()
        assertThat(overview.actions()).containsNoneOf(setTime, setDate)

        fixture.pairWithKey()
        runCurrent()
        assertThat(overview.actions()).containsAtLeast(setTime, setDate)

        fixture.pump.expireKey()
        runBlocking { fixture.plugin.getPumpStatus("test") }
        runCurrent()
        assertThat(fixture.plugin.driver.problem.value).isEqualTo(app.aaps.pump.ypsopump.driver.YpsoProblem.KEY_REJECTED)
        assertThat(overview.actions()).containsNoneOf(setTime, setDate)
    }

    @Test
    fun `the time confirmation shows the pump's clock, the phone's and the result, and near midnight asks for the date as well`() = overviewTest {
        val overview = overview()
        clocks(phone = LocalDateTime.of(2026, 12, 21, 15, 3), pump = LocalDateTime.of(2026, 12, 21, 14, 3))
        assertThat(overview.clockQuestion(ClockPart.TIME)).isEqualTo(
            ClockQuestion(fixture.rh.gs(R.string.ypsopump_clock_confirm_time, "21 Dec 2026 14:03", "21 Dec 2026 15:03", "21 Dec 2026 15:03"), null)
        )

        clocks(phone = LocalDateTime.of(2026, 12, 22, 0, 3), pump = LocalDateTime.of(2026, 12, 21, 23, 55))
        assertThat(overview.clockQuestion(ClockPart.TIME)).isEqualTo(
            ClockQuestion(
                fixture.rh.gs(R.string.ypsopump_clock_confirm_time, "21 Dec 2026 23:55", "22 Dec 2026 00:03", "21 Dec 2026 00:03"),
                fixture.rh.gs(R.string.ypsopump_clock_set_date_too)
            )
        )
    }

    @Test
    fun `the date confirmation keeps the pump's time and puts it on the phone's date`() = overviewTest {
        val overview = overview()
        clocks(phone = LocalDateTime.of(2026, 12, 22, 0, 3), pump = LocalDateTime.of(2026, 12, 20, 23, 55))

        assertThat(overview.clockQuestion(ClockPart.DATE)).isEqualTo(
            ClockQuestion(fixture.rh.gs(R.string.ypsopump_clock_confirm_date, "20 Dec 2026 23:55", "22 Dec 2026 00:03", "22 Dec 2026 23:55"), null)
        )
    }

    @Test
    fun `with no clock read the confirmation says so and gives only the phone's half`() = overviewTest {
        val overview = overview()
        fixture.phoneTime.now = { LocalDateTime.of(2026, 12, 21, 15, 3).atZone(berlin).toInstant().toEpochMilli() }
        fixture.phoneTime.zone = { berlin }
        val notRead = fixture.rh.gs(R.string.ypsopump_clock_not_read_yet)

        assertThat(overview.clockQuestion(ClockPart.TIME)).isEqualTo(
            ClockQuestion(fixture.rh.gs(R.string.ypsopump_clock_confirm_time, notRead, "21 Dec 2026 15:03", fixture.rh.gs(R.string.ypsopump_clock_after_time_unknown, "15:03")), null)
        )
        assertThat(overview.clockQuestion(ClockPart.DATE).message).isEqualTo(
            fixture.rh.gs(R.string.ypsopump_clock_confirm_date, notRead, "21 Dec 2026 15:03", fixture.rh.gs(R.string.ypsopump_clock_after_date_unknown, "21 Dec 2026"))
        )
    }

    @Test
    fun `each clock action asks for its own confirmation, and OK queues one set of that half`() = overviewTest {
        fixture.pairWithKey()
        val queued = mutableListOf<CustomCommand>()
        fixture.customCommand = { queued += it; FakeResult().success(true) }
        val overview = overview()
        val events = mutableListOf<YpsoOverviewEvent>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { overview.events.collect { events += it } }

        for ((label, part, type) in listOf(Triple(setTime, ClockPart.TIME, YpsoSetTime::class), Triple(setDate, ClockPart.DATE, YpsoSetDate::class))) {
            events.clear()
            queued.clear()
            overview.uiState.value.managementActions.single { it.label == label }.onClick()
            runCurrent()
            assertThat(events).containsExactly(if (part == ClockPart.TIME) YpsoOverviewEvent.CONFIRM_SET_TIME else YpsoOverviewEvent.CONFIRM_SET_DATE)
            assertThat(queued).isEmpty()

            overview.setClock(part)
            runCurrent()
            assertThat(queued.map { it::class }).containsExactly(type)
            assertThat((queued.single() as YpsoSetClock).part).isEqualTo(part)
        }
    }

    @Test
    fun `a clock set that fails or never ran is shown with its comment, and one that succeeds is not`() = overviewTest {
        fixture.pairWithKey()
        val overview = overview()
        val failures = mutableListOf<String>()
        backgroundScope.launch(start = CoroutineStart.UNDISPATCHED) { overview.failures.collect { failures += it } }
        fixture.phoneTime.now = { LocalDateTime.of(2100, 1, 1, 6, 0).atZone(berlin).toInstant().toEpochMilli() }
        fixture.phoneTime.zone = { berlin }

        overview.setClock(ClockPart.DATE)
        runCurrent()
        assertThat(failures).containsExactly(fixture.rh.gs(R.string.ypsopump_clock_year, 2100))

        failures.clear()
        fixture.customCommand = { FakeResult().success(true) }
        overview.setClock(ClockPart.TIME)
        runCurrent()
        assertThat(failures).containsExactly(fixture.rh.gs(R.string.ypsopump_clock_not_set))

        failures.clear()
        fixture.customCommand = { command ->
            (command as YpsoSetClock).outcome = ClockSetOutcome.Set(null, null, LocalDateTime.of(2100, 1, 1, 6, 0))
            FakeResult().success(true)
        }
        overview.setClock(ClockPart.TIME)
        runCurrent()
        assertThat(failures).isEmpty()
    }

    @Test
    fun `the pump clock row gives the offset, with a warning beyond 5 minutes`() = overviewTest {
        fixture.pairWithKey()
        val phone = LocalDateTime.of(2026, 12, 21, 15, 3)

        clocks(phone, pump = phone.plusMinutes(4))
        assertThat(overview().row(R.string.ypsopump_pump_clock)).isEqualTo(
            PumpInfoRow(fixture.rh.gs(R.string.ypsopump_pump_clock), fixture.rh.gs(R.string.ypsopump_pump_clock_ahead, "21 Dec 2026 15:07", 4L), StatusLevel.NORMAL)
        )
        viewModels.clear()

        clocks(phone, pump = phone.minusMinutes(6))
        assertThat(overview().row(R.string.ypsopump_pump_clock)).isEqualTo(
            PumpInfoRow(fixture.rh.gs(R.string.ypsopump_pump_clock), fixture.rh.gs(R.string.ypsopump_pump_clock_behind, "21 Dec 2026 14:57", 6L), StatusLevel.WARNING)
        )
    }

    private companion object {

        const val BOLUS_AT = 1_797_314_400_000L
    }
}
