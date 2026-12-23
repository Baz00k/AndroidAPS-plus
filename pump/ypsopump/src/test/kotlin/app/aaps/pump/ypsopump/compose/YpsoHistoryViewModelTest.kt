package app.aaps.pump.ypsopump.compose

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.room.Room
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.StringNonPreferenceKey
import app.aaps.pump.ypsopump.FakeResult
import app.aaps.pump.ypsopump.MemorySessionStore
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.RecordingLogger
import app.aaps.pump.ypsopump.TestVault
import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.YpsoReadHistory
import app.aaps.pump.ypsopump.clock.FakePhoneTime
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.history.FakeAaps
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.LedgerRowEntity
import app.aaps.pump.ypsopump.history.YpsoHistoryDatabase
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.profileInForce
import app.aaps.pump.ypsopump.protocol.HistoryRow
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import kotlin.random.Random

/**
 * The history screen's view model over the plugin on the emulator and its ledger on a Room database in a file. The
 * command queue runs a queued history read on the plugin and refuses a second one, as the real one does; [rh] answers every string with its
 * resource id and arguments, and [dateUtil] a time with its milliseconds.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class YpsoHistoryViewModelTest {

    private val context = RuntimeEnvironment.getApplication()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var phone = START
    private val pump = YpsoPumpEmulator(clock = { phone }, random = Random(41))
    private val emulator = YpsoEmulatorBleTransport(pump, scope = scope, callbackTimeoutMillis = 300, frameMillis = 0)
    private val stored = mutableMapOf<String, String>()
    private val preferences: Preferences = mock {
        on { get(any<StringNonPreferenceKey>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] ?: "" }
        on { put(any<StringNonPreferenceKey>(), any<String>()) } doAnswer { stored[(it.arguments[0] as StringNonPreferenceKey).key] = it.arguments[1] as String }
        on { remove(any<NonPreferenceKey>()) } doAnswer { stored.remove((it.arguments[0] as NonPreferenceKey).key); Unit }
    }

    /** While set, a finished bolus is not put into words: the load that reads one does not end. */
    @Volatile private var wordingHeld: CountDownLatch? = null
    private val rh: ResourceHelper = mock(defaultAnswer = { call ->
        if (call.arguments.firstOrNull() == R.string.ypsopump_history_bolus && call.arguments.size > 1) wordingHeld?.await()
        if (call.method.returnType == String::class.java) call.arguments.joinToString(" ") { arg -> (arg as? Array<*>)?.joinToString(" ") ?: arg.toString() } else null
    })
    private val dateUtil: DateUtil = mock { on { dateAndTimeString(any<Long>()) } doAnswer { "at ${it.arguments[0]}" } }
    private val historyReads = mutableListOf<HistoryOutcome?>()
    @Volatile private var driverReads = false
    private val commandQueue: CommandQueue = mock {
        on { isCustomCommandInQueue(any()) } doAnswer { driverReads }
        onBlocking { customCommand(any()) } doSuspendableAnswer { call ->
            if (driverReads) FakeResult().success(false)
            else when (val command = call.arguments[0] as CustomCommand) {
                is YpsoReadHistory -> withContext(Dispatchers.Default) {
                    connect()
                    plugin.executeCustomCommand(command)!!.also { synchronized(historyReads) { historyReads += command.outcome } }
                }

                else               -> plugin.executeCustomCommand(command) ?: FakeResult().success(true)
            }
        }
    }
    private val aaps = FakeAaps().also { it.now = { phone } }
    private val database = Room.databaseBuilder(context, YpsoHistoryDatabase::class.java, FILE).allowMainThreadQueries().build()
    private val ledger = YpsoHistoryLedger(database)
    private val logger = RecordingLogger()
    private val plugin = YpsoPumpPlugin(
        logger, rh, preferences, commandQueue, mock<NotificationManager>(), mock<BlePreCheck>(),
        emulator, MemorySessionStore(), TestVault(), aaps, mock<UserEntryLogger>(), ledger, aaps.persistence, mock<BolusProgressData>(), mock<ConcentrationHelper>(), mock<UiInteraction>(), profileInForce(), FakePhoneTime(now = { phone }, elapsed = { phone }), { FakeResult() }
    )
    private val viewModels = ViewModelStore()
    private val viewModelJobs = mutableListOf<Job>()

    init {
        plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
        database.close()
        context.deleteDatabase(FILE)
    }

    /** The screen runs on the test's scheduler, and what it started is joined before the test ends. */
    private fun historyTest(body: suspend TestScope.() -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            body()
        } finally {
            viewModels.clear()
            viewModelJobs.joinAll()
        }
    }

    private fun screen(): YpsoHistoryViewModel =
        ViewModelProvider.create(viewModels, viewModelFactory { initializer { YpsoHistoryViewModel(plugin, ledger, rh, dateUtil, logger) } })[YpsoHistoryViewModel::class]
            .also { viewModelJobs += it.viewModelScope.coroutineContext.job }

    private fun pair(key: Boolean) = runBlocking {
        emulator.adapter.createBond(pump.address)
        assertThat(plugin.pairPump(YpsoIdentity(pump.serial, pump.address), pump.name)).isTrue()
        if (!key) return@runBlocking
        plugin.offerKey(pump.key)
        connect()
        assertThat(plugin.verifyOfferedKey().success).isTrue()
        withTimeout(5_000) { while (synchronized(historyReads) { historyReads.isEmpty() }) delay(10) }
        synchronized(historyReads) { historyReads.clear() }
    }

    private suspend fun connect() {
        if (plugin.isConnected()) return
        plugin.connect("test")
        withTimeout(5_000) { while (!plugin.isConnected() || plugin.isConnecting()) delay(10) }
    }

    private fun row(sequence: Long, type: Int, value1: Int, value2: Int = 0, value3: Int = 0, placedAt: Long? = START + sequence * 60_000L) = LedgerRowEntity(
        serial = pump.serial, generation = 1, sequence = sequence, pumpSeconds = Duration.between(HistoryRow.PUMP_EPOCH, PUMP_WALL).seconds + sequence * 60,
        type = type, value1 = value1, value2 = value2, value3 = value3, placedAt = placedAt, offsetMillis = null,
        importable = false, revision = 0, handledRevision = null, handling = null, pending = false, firstSeenAt = START
    )

    private suspend fun YpsoHistoryViewModel.show(family: YpsoHistoryFamily): List<Pair<String, String>> {
        selectType(uiState.value.availableTypes[family.ordinal])
        return uiState.first { it.selectedType?.type?.toInt() == family.ordinal && !it.isLoading && it.records.isNotEmpty() }.records.map { it.time to it.text }
    }

    @Test
    fun `a row of each family shows under its type with its placed time, and in the user's units`() = historyTest {
        pair(key = false)
        database.ledgerDao().insert(
            listOf(
                row(1, type = 2, value1 = 150),
                row(2, type = 10, value1 = 150, value2 = 30),
                row(3, type = 14, value1 = 3),
                row(4, type = 4, value1 = 100),
                row(5, type = 13, value1 = 10, value2 = 31, value3 = 26),
                row(6, type = 23, value1 = 4210),
                row(7, type = 9, value1 = 80, value2 = 60),
                row(8, type = 14, value1 = 10)
            )
        )
        val screen = screen()

        assertThat(screen.uiState.value.availableTypes.map { it.name }).containsExactly(
            rh.gs(R.string.ypsopump_history_boluses), rh.gs(R.string.ypsopump_history_temp_basals), rh.gs(R.string.ypsopump_history_stop_run),
            rh.gs(R.string.ypsopump_history_cartridge), rh.gs(R.string.ypsopump_history_clock), rh.gs(R.string.ypsopump_history_daily_totals),
            rh.gs(R.string.ypsopump_history_other)
        ).inOrder()
        assertThat(screen.show(YpsoHistoryFamily.BOLUSES)).containsExactly("at ${START + 60_000L}" to rh.gs(R.string.ypsopump_history_bolus, 1.5))
        assertThat(screen.show(YpsoHistoryFamily.TEMP_BASALS)).containsExactly(
            "at ${START + 7 * 60_000L}" to rh.gs(R.string.ypsopump_history_temp_basal_started, 80, 60),
            "at ${START + 2 * 60_000L}" to rh.gs(R.string.ypsopump_history_temp_basal_ended, 150, 30)
        ).inOrder()
        assertThat(screen.show(YpsoHistoryFamily.STOP_RUN)).containsExactly(
            "at ${START + 8 * 60_000L}" to rh.gs(R.string.ypsopump_history_running),
            "at ${START + 3 * 60_000L}" to rh.gs(R.string.ypsopump_history_stopped)
        ).inOrder()
        assertThat(screen.show(YpsoHistoryFamily.CARTRIDGE)).containsExactly("at ${START + 4 * 60_000L}" to rh.gs(R.string.ypsopump_history_priming, 1.0))
        val (clockTime, clockText) = screen.show(YpsoHistoryFamily.CLOCK).single()
        assertThat(clockTime).isEqualTo("at ${START + 5 * 60_000L}")
        assertThat(clockText).startsWith("${R.string.ypsopump_history_time_set} ")
        assertThat(clockText).contains("10:31:26")
        assertThat(screen.show(YpsoHistoryFamily.DAILY_TOTALS)).containsExactly("at ${START + 6 * 60_000L}" to rh.gs(R.string.ypsopump_history_daily_total, 42.1))
    }

    @Test
    fun `a row whose meaning is not known says so with its type and values in the log, and a row without a time the pump's own stamp`() = historyTest {
        pair(key = false)
        database.ledgerDao().insert(
            listOf(
                row(1, type = 30, value1 = 5, value2 = 6, value3 = 7),
                row(2, type = 14, value1 = 7),
                row(3, type = 2, value1 = 120, placedAt = null)
            )
        )
        val screen = screen()

        val boluses = screen.show(YpsoHistoryFamily.BOLUSES)
        assertThat(boluses.map { it.second }).containsExactly(rh.gs(R.string.ypsopump_history_bolus, 1.2), rh.gs(R.string.ypsopump_history_unknown)).inOrder()
        assertThat(boluses.first().first).startsWith("${R.string.ypsopump_history_time_unknown} ")
        assertThat(boluses.first().first).contains("${PUMP_WALL.plusMinutes(3).year}")
        assertThat(screen.show(YpsoHistoryFamily.STOP_RUN).map { it.second }).containsExactly(rh.gs(R.string.ypsopump_history_unknown))
        assertThat(logger.lines.filter { "shown as unknown" in it }.map { it.substringAfter("type=").substringBefore(", sequence") })
            .containsExactly("30, value1=5, value2=6, value3=7", "14, value1=7, value2=0, value3=0").inOrder()
    }

    @Test
    fun `every type a row can have is in exactly one family`() {
        (0..255).forEach { type -> assertWithMessage("type $type").that(YpsoHistoryFamily.entries.count { type in it.types }).isEqualTo(1) }
    }

    @Test
    fun `Other shows a program change in words, and says of a row of a type no family names that it is not known`() = historyTest {
        pair(key = false)
        database.ledgerDao().insert(
            listOf(
                row(1, type = 6, value1 = 10),
                row(2, type = 6, value1 = 7),
                row(3, type = 150, value1 = 1, value2 = 2, value3 = 3),
                row(4, type = 2, value1 = 150)
            )
        )

        assertThat(screen().show(YpsoHistoryFamily.OTHER).map { it.second }).containsExactly(
            rh.gs(R.string.ypsopump_history_unknown), rh.gs(R.string.ypsopump_history_unknown), rh.gs(R.string.ypsopump_history_program, "B")
        ).inOrder()
    }

    @Test
    fun `a load that ends after another type was picked does not replace that type's rows`() = historyTest {
        pair(key = false)
        database.ledgerDao().insert(listOf(row(1, type = 2, value1 = 150), row(2, type = 14, value1 = 3)))
        val screen = screen()
        val stopped = rh.gs(R.string.ypsopump_history_stopped)
        val held = CountDownLatch(1).also { wordingHeld = it }

        screen.selectType(screen.uiState.value.availableTypes[YpsoHistoryFamily.BOLUSES.ordinal])
        testScheduler.runCurrent()
        try {
            assertThat(screen.show(YpsoHistoryFamily.STOP_RUN).map { it.second }).containsExactly(stopped)
        } finally {
            held.countDown()
        }
        screen.viewModelScope.coroutineContext.job.children.toList().joinAll()

        assertThat(screen.uiState.value.records.map { it.text }).containsExactly(stopped)
    }

    @Test
    fun `Refresh while the driver reads the history waits for that read and then reads`() = historyTest {
        pair(key = true)
        val screen = screen()
        driverReads = true
        screen.reload()
        testScheduler.advanceTimeBy(5_000)
        assertThat(screen.uiState.value.isLoading).isTrue()
        assertThat(historyReads).isEmpty()

        driverReads = false
        val state = screen.uiState.first { !it.isLoading }
        assertThat(state.statusMessage).isEmpty()
        assertThat(historyReads).hasSize(1)
    }

    @Test
    fun `a Refresh with no pump says it was not read, until the screen opens again`() = historyTest {
        val screen = screen()
        screen.reload()
        assertThat(screen.uiState.first { !it.isLoading }.statusMessage).isEqualTo(rh.gs(R.string.ypsopump_history_not_read_now))

        screen.open()
        assertThat(screen.uiState.value.statusMessage).isEmpty()
    }

    @Test
    fun `Refresh queues one history read, and the bolus it read shows at its time`() = historyTest {
        pair(key = true)
        val screen = screen()
        screen.reload()
        screen.uiState.first { it.isLoading }
        screen.uiState.first { !it.isLoading }
        assertThat(historyReads).hasSize(1)

        val at = phone
        assertThat(pump.bolusOnPump(1.5)).isTrue()
        repeat(MAX_BOLUS_SECONDS) { if (pump.state(linkUp = true).bolusRunning) phone += 1_000 }
        assertThat(pump.state(linkUp = true).bolusRunning).isFalse()
        screen.reload()
        screen.uiState.first { it.isLoading }
        val state = screen.uiState.first { !it.isLoading }

        assertThat(historyReads).hasSize(2)
        assertThat(historyReads.last()).isInstanceOf(HistoryOutcome.Read::class.java)
        assertThat(state.statusMessage).isEmpty()
        val bolus = state.records.single { it.text == rh.gs(R.string.ypsopump_history_bolus, 1.5) }
        assertThat(bolus.time.removePrefix("at ").toLong() - at).isIn(-1_000L..1_000L)
    }

    private companion object {

        const val FILE = "ypso_history_screen_test.db"
        const val MAX_BOLUS_SECONDS = 60
        val START: Long = LocalDateTime.of(2026, 12, 15, 6, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val PUMP_WALL: LocalDateTime = LocalDateTime.of(2026, 12, 15, 6, 0)
    }
}
