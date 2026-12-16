package app.aaps.pump.ypsopump

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.DetailedBolusInfo
import app.aaps.core.interfaces.pump.Pump
import app.aaps.core.interfaces.pump.PumpEnactResult
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpPluginBase
import app.aaps.core.interfaces.pump.PumpProfile
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import app.aaps.core.interfaces.pump.defs.fillFor
import app.aaps.core.interfaces.pump.mapState
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.ypsopump.compose.YpsoComposeContent
import app.aaps.pump.ypsopump.di.YpsoBle
import app.aaps.pump.ypsopump.driver.KeyOffer
import app.aaps.pump.ypsopump.driver.YpsoAlerts
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.driver.YpsoProblem
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.KeyVault
import app.aaps.pump.ypsopump.session.SessionStore
import app.aaps.pump.ypsopump.session.YpsoSession
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.CoroutineContext

/**
 * Queued so the command queue opens the link: the pump answers under the offered key, or it is not installed. The queue
 * hands a custom command to whichever pump is active and reads no answer as success, so only [outcome] counts.
 */
class YpsoVerifyKey(override val statusDescription: String, val offer: Long) : CustomCommand {

    @Volatile var outcome: KeyCheck? = null
        internal set
}

/** Queued before a removal: the pump is reached if a status read succeeds. Only [reached] counts, as for [YpsoVerifyKey]. */
class YpsoReachForRemoval(override val statusDescription: String) : CustomCommand {

    @Volatile var reached = false
        internal set
}

@ContributesIntoMap(AppScope::class, binding = binding<PluginBase>())
@PumpDriver
@IntKey(1140)
@SingleIn(AppScope::class)
@Inject
class YpsoPumpPlugin(
    aapsLogger: AAPSLogger,
    override val rh: ResourceHelper,
    preferences: Preferences,
    commandQueue: CommandQueue,
    notificationManager: NotificationManager,
    blePreCheck: BlePreCheck,
    @param:YpsoBle private val transport: YpsoBleTransport,
    @param:YpsoBle connectContext: CoroutineContext,
    private val sessionStore: SessionStore,
    keyVault: KeyVault,
    private val pumpSync: PumpSync,
    private val uel: UserEntryLogger,
    private val pumpEnactResultProvider: () -> PumpEnactResult
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> YpsoComposeContent(rh.gs(R.string.ypsopump), blePreCheck) }
        .pluginName(TextRef.AndroidRes(R.string.ypsopump))
        .description(TextRef.AndroidRes(R.string.ypsopump_description)),
    ownPreferences = YpsoStringNonKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump {

    private val alerts: YpsoAlerts = object : YpsoAlerts {
        override fun keyRejected() {
            notificationManager.post(
                NotificationId.PUMP_ERROR, rh.gs(R.string.ypsopump_key_rejected), NotificationLevel.URGENT, validMinutes = 0,
                validityCheck = { driver.problem.value == YpsoProblem.KEY_REJECTED }
            )
        }

        override fun bondLost() {
            notificationManager.post(
                NotificationId.DEVICE_NOT_PAIRED, rh.gs(R.string.ypsopump_bond_lost), validMinutes = 0,
                validityCheck = { driver.problem.value == YpsoProblem.BOND_LOST }
            )
        }

        override fun unsupported(reason: String) {
            notificationManager.post(NotificationId.UNSUPPORTED_FIRMWARE, rh.gs(R.string.ypsopump_unsupported, reason), validMinutes = 0)
        }

        override fun notReachedOnRemoval() {
            notificationManager.post(NotificationId.PUMP_UNREACHABLE, rh.gs(R.string.ypsopump_removed_not_reached), NotificationLevel.URGENT, validMinutes = 0)
        }
    }

    val driver: YpsoPumpDriver = YpsoPumpDriver(
        transport, YpsoSession(sessionStore, keyVault), alerts, aapsLogger, connectContext,
        elapsed = { System.nanoTime() / 1_000_000 }, wallClock = System::currentTimeMillis
    )

    override suspend fun onStart() {
        super.onStart()
        synchronized(this) { driver.start(preferences.get(YpsoStringNonKey.Address)) }
    }

    override suspend fun onStop() {
        synchronized(this) { driver.stop() }
        super.onStop()
    }

    val identity: YpsoIdentity?
        get() = YpsoIdentity.of(preferences.get(YpsoStringNonKey.Name), preferences.get(YpsoStringNonKey.Address))

    /**
     * A pump chosen in the wizard and bonded. A different pump than before ends what AAPS counted from that one. A
     * removal still running is waited for, so it cannot erase the pump paired after it. Nothing is paired, and false
     * returned, while this is not the active pump: what AAPS counted then belongs to another pump.
     */
    suspend fun pairPump(pump: YpsoIdentity, name: String): Boolean {
        while (true) {
            val running = synchronized(this) { removal?.takeIf { it.isActive } ?: return pairNow(pump, name) }
            running.join()
        }
    }

    private fun pairNow(pump: YpsoIdentity, name: String): Boolean {
        if (!isEnabled()) return false
        if (pump.address != preferences.get(YpsoStringNonKey.Address)) {
            driver.forgetPump()
            pumpSync.connectNewPump(endRunning = true)
        }
        preferences.put(YpsoStringNonKey.Address, pump.address)
        preferences.put(YpsoStringNonKey.Name, name)
        driver.start(pump.address)
        return true
    }

    fun offerKey(candidate: ByteArray): KeyOffer = driver.offerKey(candidate)

    /**
     * Checks the key offered now and no other. A check still queued from before is waited for, as the queue takes one
     * at a time. Nothing is queued, or waited for, while this is not the active pump. A key whose check ends without
     * having run, the caller cancelled included, is dropped.
     */
    suspend fun verifyOfferedKey(): PumpEnactResult {
        val offer = driver.offered
            ?: return result(false, if (isEnabled()) R.string.ypsopump_key_none_offered else R.string.ypsopump_not_active_pump)
        val command = YpsoVerifyKey(rh.gs(R.string.ypsopump_verifying_key), offer)
        try {
            while (isEnabled() && commandQueue.isCustomCommandInQueue(YpsoVerifyKey::class)) delay(QUEUE_POLL_MILLIS)
            if (!isEnabled()) return result(false, R.string.ypsopump_not_active_pump)
            if (driver.offered != offer) return result(false, R.string.ypsopump_key_none_offered)
            val queued = commandQueue.customCommand(command)
            return command.outcome?.let(::keyResult) ?: notChecked(queued.comment.ifEmpty { rh.gs(R.string.ypsopump_key_check_not_run) })
        } finally {
            if (command.outcome == null) driver.dropOfferedKey(offer)
        }
    }

    private fun notChecked(reason: String) = pumpEnactResultProvider().success(false).comment(rh.gs(R.string.ypsopump_key_not_checked, reason))

    private var removal: Job? = null
    private val _removing = MutableStateFlow(false)

    /** A removal is running. */
    val removing: StateFlow<Boolean> = _removing.asStateFlow()

    /**
     * Tries the pump, then removes it from AAPS whether or not it was reached. It outlives the screen and a stop of
     * this plugin. A pump that was not reached may still be giving its basal, so the user is told. The pump is not
     * tried while this is not the active pump, as the queue would hand the try to another, nor while the phone has
     * no bond with it, as no connection could succeed. What AAPS counted ends only while this is still the active
     * pump. While a removal runs, asking again returns it.
     */
    fun removePump(): Job = synchronized(this) {
        removal?.takeIf { it.isActive } ?: run {
            _removing.value = true
            pluginScope.launch {
                try {
                    val reached = canReach() && reach()
                    synchronized(this@YpsoPumpPlugin) {
                        driver.forgetPump()
                        preferences.remove(YpsoStringNonKey.Address)
                        preferences.remove(YpsoStringNonKey.Name)
                    }
                    aapsLogger.info(LTag.PUMP, "YpsoPump removed; reached: $reached")
                    if (isEnabled()) pumpSync.connectNewPump(endRunning = true)
                    uel.log(Action.CLEAR_PAIRING_KEYS, Sources.Pump)
                    if (!reached) alerts.notReachedOnRemoval()
                } finally {
                    _removing.value = false
                }
            }.also { removal = it }
        }
    }

    private fun canReach(): Boolean {
        val pump = identity ?: return false
        if (!isEnabled()) return false
        if (!transport.adapter.isDeviceBonded(pump.address)) {
            aapsLogger.info(LTag.PUMP, "YpsoPump removal: the phone has no bond with the pump, so it is not tried")
            return false
        }
        return true
    }

    private suspend fun reach(): Boolean {
        val command = YpsoReachForRemoval(rh.gs(R.string.ypsopump_removing))
        commandQueue.customCommand(command)
        return command.reached
    }

    /**
     * Undoes a pairing the wizard made for [pump] and left before its key was verified. Nothing was sent to the pump
     * under a key, so it is neither tried nor reported as unreached. What AAPS counted from a pump it replaced ended
     * at pairing and stays ended. A pump that has a stored key is left alone: the wizard can be run again for a pump
     * that already works.
     */
    fun abandonPairing(pump: YpsoIdentity) = synchronized(this) {
        if (removal?.isActive == true || preferences.get(YpsoStringNonKey.Address) != pump.address || storesKey()) return
        driver.forgetPump()
        preferences.remove(YpsoStringNonKey.Address)
        preferences.remove(YpsoStringNonKey.Name)
        aapsLogger.info(LTag.PUMP, "YpsoPump pairing left before a key was verified; the pump is not kept")
    }

    /** A key, usable or rejected, is stored for the paired pump. Read from storage, so it holds while this is stopped. */
    fun storesKey(): Boolean = identity?.let { pump -> sessionStore.load()?.address == pump.address } == true

    override fun isConfigured(): Boolean = driver.isConfigured
    override fun isInitialized(): Boolean = driver.isConfigured && driver.reading.value != null
    override fun isSuspended(): Boolean = driver.reading.value?.let { !it.delivering } == true
    override fun isBusy(): Boolean = false
    override fun isConnected(): Boolean = driver.isConnected
    override fun isConnecting(): Boolean = driver.isConnecting
    override fun isHandshakeInProgress(): Boolean = false
    override fun connect(reason: String) = driver.connect()
    override fun disconnect(reason: String) = driver.disconnect()
    override fun stopConnecting() = driver.disconnect()

    override suspend fun getPumpStatus(reason: String) {
        driver.readStatus()
    }

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult? = when (customCommand) {
        is YpsoVerifyKey       -> runBlocking { driver.verifyKey(customCommand.offer) }.also { customCommand.outcome = it }.let(::keyResult)
        is YpsoReachForRemoval -> {
            customCommand.reached = runBlocking { driver.readStatus() } is StatusRead.Read
            pumpEnactResultProvider().success(customCommand.reached)
        }

        else                   -> null
    }

    private fun keyResult(check: KeyCheck): PumpEnactResult = when (check) {
        is KeyCheck.Verified   -> result(true, R.string.ypsopump_key_verified)
        KeyCheck.NotAccepted   -> result(false, R.string.ypsopump_key_not_accepted)
        is KeyCheck.NotChecked -> notChecked(check.reason)
    }

    private fun result(success: Boolean, comment: Int) = pumpEnactResultProvider().success(success).comment(rh.gs(comment))

    // This driver gives no insulin yet: no delivery command reaches the pump.
    private fun noDelivery(): PumpEnactResult = pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.ypsopump_no_delivery))

    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult = noDelivery()
    override fun stopBolusDelivering() = Unit
    override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) = noDelivery()
    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) = noDelivery()
    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult = noDelivery()
    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult = noDelivery()
    override suspend fun cancelExtendedBolus(): PumpEnactResult = noDelivery()

    // The pump takes no basal program over Bluetooth, and this stage does not read them.
    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult =
        pumpEnactResultProvider().success(false).enacted(false).comment(rh.gs(R.string.ypsopump_no_basal_program))
    override fun isThisProfileSet(profile: PumpProfile): Boolean = false

    override val lastDataTime: StateFlow<Long> = driver.reading.mapState { it?.at ?: 0L }
    override val lastBolusTime: StateFlow<Long?> = driver.reading.mapState { null }
    override val lastBolusAmount: StateFlow<PumpInsulin?> = driver.reading.mapState { null }
    override val baseBasalRate: PumpRate get() = PumpRate(0.0)
    override val reservoirLevel: StateFlow<PumpInsulin?> =
        driver.reading.mapState { reading -> (reading?.status?.reservoir as? Reservoir.Level)?.let { PumpInsulin(it.centiUnits / 100.0) } }

    // Chosen: the pump shows 0 to 5 bars, given here as 20 % each.
    override val batteryLevel: StateFlow<Int?> = driver.reading.mapState { it?.status?.batteryBars?.times(20) }

    override val pumpDescription: PumpDescription = PumpDescription().fillFor(PumpType.YPSOPUMP).apply {
        tempAbsoluteStep = 0.0
        supportsTDDs = false
        needsManualTDDLoad = false
        isRefillingCapable = false
    }

    override fun manufacturer(): ManufacturerType = ManufacturerType.Ypsomed
    override fun model(): PumpType = PumpType.YPSOPUMP
    override fun serialNumber(): String = identity?.serial ?: ""
    override val isFakingTempsByExtendedBoluses: Boolean = false
    override suspend fun loadTDDs(): PumpEnactResult = pumpEnactResultProvider().success(false)
    override fun canHandleDST(): Boolean = false

    private companion object {

        const val QUEUE_POLL_MILLIS = 200L
    }
}
