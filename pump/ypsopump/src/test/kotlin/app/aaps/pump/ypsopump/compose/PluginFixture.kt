package app.aaps.pump.ypsopump.compose

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.pump.ypsopump.FakeResult
import app.aaps.pump.ypsopump.MemorySessionStore
import app.aaps.pump.ypsopump.TestVault
import app.aaps.pump.ypsopump.ConnectAttempts
import app.aaps.pump.ypsopump.RecordingLogger
import app.aaps.pump.ypsopump.preferencesIn
import app.aaps.pump.ypsopump.resourceIds
import app.aaps.pump.ypsopump.YpsoPumpPlugin
import app.aaps.pump.ypsopump.YpsoReadHistory
import app.aaps.pump.ypsopump.YpsoReadSchedule
import app.aaps.pump.ypsopump.clock.FakePhoneTime
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.emulator.YpsoEmulatorBleTransport
import app.aaps.pump.ypsopump.emulator.YpsoPumpEmulator
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.profileInForce
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.job
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock
import org.mockito.kotlin.never
import org.mockito.kotlin.verify
import kotlinx.coroutines.runBlocking
import kotlin.random.Random

/**
 * The plugin on the emulator in real time with instant frames. The ledger is mocked, so that a test needs no Android
 * database. The command queue runs a custom command on the plugin; [rh] answers every string with its resource id and
 * arguments.
 */
class PluginFixture(wrap: (YpsoEmulatorBleTransport) -> YpsoBleTransport = { it }) {

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    val pump = YpsoPumpEmulator(random = Random(21))
    val emulator = YpsoEmulatorBleTransport(pump, scope = scope, callbackTimeoutMillis = 0, frameMillis = 0)
    val transport = wrap(emulator)
    val attempts = ConnectAttempts(transport)
    val stored = mutableMapOf<String, String>()
    private val preferences = preferencesIn(stored)
    val rh = resourceIds()
    var customCommand: suspend (CustomCommand) -> PumpEnactResult = {
        if (it is YpsoReadHistory || it is YpsoReadSchedule) FakeResult().success(true) else plugin.executeCustomCommand(it) ?: FakeResult().success(true)
    }
    val commandQueue: CommandQueue = mock {
        onBlocking { customCommand(any()) } doSuspendableAnswer { customCommand(it.arguments[0] as CustomCommand) }
    }
    val store = MemorySessionStore()
    val logger = RecordingLogger()
    val uel: UserEntryLogger = mock()
    val notificationManager: NotificationManager = mock()

    /** The extended bolus AAPS counts now. */
    @Volatile var extendedBolus: PumpSync.PumpState.ExtendedBolus? = null
    val pumpSync: PumpSync = mock { onBlocking { expectedPumpState() } doAnswer { PumpSync.PumpState(null, extendedBolus, null, null, "") } }
    val ledger: YpsoHistoryLedger = mock {
        on { tempBasalAttempts } doReturn mock()
        on { bolusAttempts } doReturn mock()
    }
    val phoneTime = FakePhoneTime()
    val plugin = YpsoPumpPlugin(
        logger, rh, preferences, commandQueue, notificationManager, mock<BlePreCheck>(),
        attempts, store, TestVault(), pumpSync, uel, ledger,
        mock<PersistenceLayer>(), mock<BolusProgressData>(), mock<ConcentrationHelper>(), mock<UiInteraction>(), profileInForce(), phoneTime, { FakeResult() }
    )
    val identity = YpsoIdentity(pump.serial, pump.address)

    init {
        plugin.setPluginEnabledBlocking(PluginType.PUMP, true)
    }

    /** Bonded, paired and its key, made at [createdAt] if given, installed, with the link left open. */
    suspend fun pairWithKey(createdAt: Long? = null) {
        emulator.adapter.createBond(pump.address)
        plugin.pairPump(identity, pump.name)
        plugin.offerKey(pump.key, createdAt)
        connect()
        check(plugin.verifyOfferedKey().success)
    }

    /** Returns once the connection attempt has ended, so what it read is in the driver. */
    suspend fun connect() {
        if (plugin.isConnected()) return
        attempts.ended { plugin.connect("test") }
        check(plugin.isConnected()) { "the connection attempt failed" }
    }

    fun assertNothingQueued() = runBlocking {
        verify(commandQueue, never()).customCommand(any())
        verify(commandQueue, never()).readStatus(any())
    }

    /** Stops the plugin, then cancels and joins what the emulator started. */
    suspend fun stop() {
        plugin.setPluginEnabledBlocking(PluginType.PUMP, false)
        scope.coroutineContext.job.cancelAndJoin()
    }
}
