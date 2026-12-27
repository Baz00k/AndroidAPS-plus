package app.aaps.pump.ypsopump

import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.InterfacesStrings
import app.aaps.core.interfaces.constraints.PumpPluginConstraints
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.interfaces.pump.BolusProgressData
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
import app.aaps.core.interfaces.queue.Command
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.queue.CustomCommand
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.pump.ypsopump.basal.ProfileCheck
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.bolus.BolusOutcome
import app.aaps.pump.ypsopump.bolus.BolusRecords
import app.aaps.pump.ypsopump.bolus.ExtendedCancelOutcome
import app.aaps.pump.ypsopump.bolus.ExtendedRecords
import app.aaps.pump.ypsopump.bolus.ExtendedStartOutcome
import app.aaps.pump.ypsopump.bolus.YpsoBoluses
import app.aaps.pump.ypsopump.bolus.YpsoExtendedBoluses
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.pump.ypsopump.clock.DstAttempts
import app.aaps.pump.ypsopump.clock.DstStep
import app.aaps.pump.ypsopump.clock.PhoneTime
import app.aaps.pump.ypsopump.clock.YpsoClockSet
import app.aaps.pump.ypsopump.compose.YpsoComposeContent
import app.aaps.pump.ypsopump.di.YpsoBle
import app.aaps.pump.ypsopump.driver.KeyOffer
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.driver.YpsoProblem
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.history.CompleteRead
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.LastBolus
import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.history.YpsoHistoryImporter
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.KeyVault
import app.aaps.pump.ypsopump.session.SessionStore
import app.aaps.pump.ypsopump.session.YpsoSession
import app.aaps.pump.ypsopump.tempbasal.TempBasalOutcome
import app.aaps.pump.ypsopump.tempbasal.TempBasalRecords
import app.aaps.pump.ypsopump.tempbasal.YpsoTempBasals
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.IntKey
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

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
    private val sessionStore: SessionStore,
    keyVault: KeyVault,
    private val pumpSync: PumpSync,
    private val uel: UserEntryLogger,
    private val ledger: YpsoHistoryLedger,
    persistenceLayer: PersistenceLayer,
    private val bolusProgressData: BolusProgressData,
    ch: ConcentrationHelper,
    uiInteraction: UiInteraction,
    private val profileFunction: ProfileFunction,
    private val phoneTime: PhoneTime,
    private val pumpEnactResultProvider: () -> PumpEnactResult
) : PumpPluginBase(
    pluginDescription = PluginDescription()
        .mainType(PluginType.PUMP)
        .composeContent { _ -> YpsoComposeContent(rh.gs(R.string.ypsopump), blePreCheck) }
        .pluginName(TextRef.AndroidRes(R.string.ypsopump))
        .description(TextRef.AndroidRes(R.string.ypsopump_description)),
    ownPreferences = YpsoStringNonKey.entries,
    aapsLogger, rh, preferences, commandQueue, notificationManager
), Pump, PumpPluginConstraints {

    private val notifications = YpsoNotifications(rh, notificationManager, uiInteraction, phoneTime) { driver.problem.value }

    private val results = YpsoPumpResults(rh, ch, pumpEnactResultProvider)

    val driver: YpsoPumpDriver = YpsoPumpDriver(
        transport, YpsoSession(sessionStore, keyVault), notifications, aapsLogger, Dispatchers.IO, phoneTime
    )

    private val lastBolus = MutableStateFlow<LastBolus?>(null)

    private val history = YpsoHistorySync(
        ledger, YpsoHistoryImporter(pumpSync, persistenceLayer, ledger, rh.gs(R.string.ypsopump_priming_finished)), notifications, aapsLogger, phoneTime,
        afterImport = { serial, read ->
            lastBolus.value = ledger.lastBolus(serial)
            tempBasalRecords.settleUnknown(serial, read, startedAt)
            settleTempBasal(serial, read)
            extendedRecords.settle(serial, read, startedAt)
            bolusRecords.settle(serial, read)
        },
        holdsStartRecord = { serial -> extendedRecords.held(serial).isNotEmpty() },
        clockDeferred = { reading -> dstSetComing(reading) },
        clockRead = { reading -> followDstIfDue(reading) },
        backlogLeft = { queueStatusRead(R.string.ypsopump_reading_history) }
    )

    private val dstAttempts = DstAttempts()

    private fun dstStep(reading: PumpClockReading): DstStep = DstStep.of(reading.carriedTo(phoneTime.elapsed()), phoneTime.now(), phoneTime.zone())

    private fun dstSetComing(reading: PumpClockReading): Boolean = when (val step = dstStep(reading)) {
        is DstStep.Due     -> dstAttempts.defers(step.transition)
        is DstStep.Waiting -> dstAttempts.defers(step.transition)
        DstStep.NotDue     -> false
    }

    /** Queued, not run, as this runs inside a read on the queue. The command asks again on its own read. */
    private fun followDstIfDue(reading: PumpClockReading) {
        val step = dstStep(reading) as? DstStep.Due ?: return
        if (identity == null || !dstAttempts.mayWrite(step.transition)) return
        if (commandQueue.isCustomCommandInQueue(YpsoSetClock::class) || commandQueue.isCustomCommandRunning(YpsoSetClock::class)) return
        val command = YpsoFollowDst(rh.gs(R.string.ypsopump_clock_following))
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.customCommand(command) }
    }

    private val bolusRecords = BolusRecords(pumpSync, ledger)

    private val extendedRecords = ExtendedRecords(pumpSync, persistenceLayer, ledger, phoneTime)

    /** A write from before then, if it went out at all, went out before this time. */
    @Volatile private var startedAt: Long? = null

    private val tempBasalRecords = TempBasalRecords(pumpSync, persistenceLayer, ledger)

    private val boluses = YpsoBoluses(
        driver, bolusRecords, ledger,
        readHistory = { serial, fastIdle -> driver.readHistory(serial, history, fastIdle).also { queueScheduleRead() } },
        queueHistoryRead = { queueHistoryRead() },
        progress = { bolusProgressData.updateProgress(it) },
        stopPressed = { bolusProgressData.isStopPressed },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, phoneTime = phoneTime
    )

    private val extendedBoluses = YpsoExtendedBoluses(
        driver, extendedRecords, ledger,
        readHistory = { serial -> driver.readHistory(serial, history).also { queueScheduleRead() } },
        holdsRunning = { serial -> persistenceLayer.getExtendedBolusActiveAt(phoneTime.now())?.ids?.let { it.pumpType == PumpType.YPSOPUMP && it.pumpSerial == serial } == true },
        countsOne = { persistenceLayer.getExtendedBolusActiveAt(phoneTime.now()) != null },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, phoneTime = phoneTime
    )

    private val clockSet = YpsoClockSet(
        driver,
        readHistory = { serial -> driver.readHistory(serial, history) },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, phoneTime = phoneTime
    )

    private val tempBasals = YpsoTempBasals(
        driver, tempBasalRecords,
        runningProfileCheck = { runningBasal()?.let(driver.basal::checkLastRead) },
        readStatus = { driver.readStatus().also { if (it is StatusRead.Read) queueHistoryRead() } },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, phoneTime = phoneTime
    )

    private suspend fun settleTempBasal(serial: String, read: CompleteRead) {
        val reading = driver.reading.value ?: return
        if (identity?.serial != serial) return
        tempBasalRecords.settle(serial, reading, read)
    }

    override suspend fun onStart() {
        super.onStart()
        startedAt = phoneTime.now()
        synchronized(this) { driver.start(preferences.get(YpsoStringNonKey.Address)) }
        // AAPS does not connect to a pump that rejected its key, so nothing else would raise this.
        if (driver.problem.value == YpsoProblem.KEY_REJECTED) notifications.keyRejected()
        identity?.serial?.let { serial ->
            withContext(Dispatchers.IO) {
                tempBasalRecords.interrupted(serial)
                bolusRecords.started(serial, phoneTime.now())
                lastBolus.value = ledger.lastBolus(serial)
            }
        }
        // AAPS can use the pump once its status is read. The history read that follows it queues the long schedule read.
        if (isConfigured()) queueStatusRead(rh.gs(InterfacesStrings.pump_driver_changed))
    }

    override suspend fun onStop() {
        synchronized(this) { driver.stop() }
        super.onStop()
    }

    val identity: YpsoIdentity?
        get() = YpsoIdentity.of(preferences.get(YpsoStringNonKey.Name), preferences.get(YpsoStringNonKey.Address))

    // A change of pump ends what AAPS counted from the one before. A removal still running is waited for, so that it
    // cannot erase the pump paired after it. While another pump is active nothing is paired: what AAPS counts then is
    // that pump's.
    suspend fun pairPump(pump: YpsoIdentity, name: String): Boolean {
        awaitRecordingCommand()
        while (true) {
            when (val paired = synchronized(this) { removal?.takeIf { it.isActive }?.let(Paired::AfterRemoval) ?: pairNow(pump, name) }) {
                is Paired.AfterRemoval -> paired.removal.join()
                Paired.NotActive       -> return false
                is Paired.Forgotten    -> {
                    awaitRecordingCommand()
                    paired.serial?.let { withContext(Dispatchers.IO) { ledger.forget(it) } }
                    history.reset()
                    lastBolus.value = null
                }

                Paired.Done            -> return true
            }
        }
    }

    private sealed interface Paired {

        class AfterRemoval(val removal: Job) : Paired

        data object NotActive : Paired

        class Forgotten(val serial: String?) : Paired

        data object Done : Paired
    }

    /** Forgetting is a step of its own, so that a command for the pump before ends before AAPS is told of a new one. */
    private fun pairNow(pump: YpsoIdentity, name: String): Paired {
        if (!isEnabled()) return Paired.NotActive
        val before = preferences.get(YpsoStringNonKey.Address)
        if (pump.address != before) {
            if (before.isNotEmpty()) return Paired.Forgotten(forgetPump())
            driver.forgetPump()
            pumpSync.connectNewPump(endRunning = true)
        }
        preferences.put(YpsoStringNonKey.Address, pump.address)
        preferences.put(YpsoStringNonKey.Name, name)
        driver.start(pump.address)
        return Paired.Done
    }

    private fun forgetPump(): String? = synchronized(this) {
        identity?.serial.also {
            driver.forgetPump()
            preferences.remove(YpsoStringNonKey.Address)
            preferences.remove(YpsoStringNonKey.Name)
        }
    }

    /**
     * Once the pump is forgotten no command for it can start, so what a running one records comes before AAPS is told
     * of a new pump. It polls because the queue tells no other caller when a command ends.
     */
    private suspend fun awaitRecordingCommand() {
        while (commandQueue.isCustomCommandRunning(YpsoRecordingCommand::class) || RECORDING_COMMANDS.any { commandQueue.isRunning(it) }) delay(QUEUE_POLL_MILLIS)
    }

    fun offerKey(candidate: ByteArray, createdAt: Long? = null): KeyOffer = driver.offerKey(candidate, createdAt)

    /**
     * The queue takes one check at a time, so an earlier one still queued is waited for. A key whose check did not run,
     * because the caller was cancelled for example, is dropped.
     */
    suspend fun verifyOfferedKey(): PumpEnactResult {
        val offer = driver.offered
            ?: return results.of(false, if (isEnabled()) R.string.ypsopump_key_none_offered else R.string.ypsopump_not_active_pump)
        val command = YpsoVerifyKey(rh.gs(R.string.ypsopump_verifying_key), offer)
        try {
            while (isEnabled() && commandQueue.isCustomCommandInQueue(YpsoVerifyKey::class)) delay(QUEUE_POLL_MILLIS)
            if (!isEnabled()) return results.of(false, R.string.ypsopump_not_active_pump)
            if (driver.offered != offer) return results.of(false, R.string.ypsopump_key_none_offered)
            val queued = commandQueue.customCommand(command)
            command.outcome?.let { return results.key(it) }
            aapsLogger.info(LTag.PUMP, "YpsoPump key check did not run: ${queued.comment}")
            return results.of(false, R.string.ypsopump_key_not_checked)
        } finally {
            if (command.outcome == null) driver.dropOfferedKey(offer)
        }
    }

    private var removal: Job? = null
    private val _removing = MutableStateFlow(false)

    val removing: StateFlow<Boolean> = _removing.asStateFlow()

    // Outlives the screen and a stop of this plugin. A pump that was not reached may still be giving its basal, so the
    // user is told. It is not tried while another pump is active, as the queue would hand the try to that one, and what
    // AAPS counts is then not ended either.
    fun removePump(): Job = synchronized(this) {
        removal?.takeIf { it.isActive } ?: run {
            _removing.value = true
            pluginScope.launch {
                try {
                    val reached = canReach() && reach()
                    awaitRecordingCommand()
                    val serial = forgetPump()
                    awaitRecordingCommand()
                    serial?.let(ledger::forget)
                    history.reset()
                    lastBolus.value = null
                    aapsLogger.info(LTag.PUMP, "YpsoPump removed; reached: $reached")
                    if (isEnabled()) pumpSync.connectNewPump(endRunning = true)
                    uel.log(Action.CLEAR_PAIRING_KEYS, Sources.Pump)
                    if (!reached) notifications.notReachedOnRemoval()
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
     * Nothing was sent to the pump under a key, so it is neither tried nor reported as not reached. A pump with a
     * stored key is left alone: the wizard can be run again for one that already works.
     */
    fun abandonPairing(pump: YpsoIdentity): Unit = synchronized(this) {
        if (removal?.isActive == true || preferences.get(YpsoStringNonKey.Address) != pump.address || storesKey()) return
        driver.forgetPump()
        preferences.remove(YpsoStringNonKey.Address)
        preferences.remove(YpsoStringNonKey.Name)
        aapsLogger.info(LTag.PUMP, "YpsoPump pairing left before a key was verified; the pump is not kept")
    }

    /** True for a rejected key too. Read from storage, so it holds while this plugin is stopped. */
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
        if (!readStatus()) return
        driver.remindOfKeyAge()
        withdrawRefusalIfRunning()
    }

    private suspend fun readStatus(): Boolean {
        val earlier = driver.reading.value
        if (driver.readStatus() !is StatusRead.Read) return false
        val reading = driver.reading.value
        val serial = identity?.serial
        if (reading != null && serial != null && (reading.status.mode != PumpMode.RUNNING || !TempBasalRecords.runs(reading.status)))
            tempBasalRecords.noneAt(serial, reading.at, earlier)
        queueHistoryRead()
        return true
    }

    /**
     * Not awaited, as this can run on the queue. After a backlog a status read, which queues the next history read, is
     * needed in between: the queue refuses a command of the class that runs.
     */
    private fun queueStatusRead(description: Int) = queueStatusRead(rh.gs(description))

    private fun queueStatusRead(reason: String) {
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.readStatus(reason) }
    }

    /** Queued before the status read ends, so it runs next; not awaited, as this runs on the queue. */
    private fun queueHistoryRead() {
        if (identity == null || commandQueue.isCustomCommandInQueue(YpsoReadHistory::class)) return
        val command = YpsoReadHistory(rh.gs(R.string.ypsopump_reading_history))
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.customCommand(command) }
    }

    /** A read still queued is waited for, as the queue would refuse this one. */
    suspend fun readHistoryNow(): Boolean {
        if (identity == null || !isEnabled()) return false
        while (commandQueue.isCustomCommandInQueue(YpsoReadHistory::class)) delay(QUEUE_POLL_MILLIS)
        val command = YpsoReadHistory(rh.gs(R.string.ypsopump_reading_history))
        commandQueue.customCommand(command)
        return command.outcome is HistoryOutcome.Read
    }

    private fun queueScheduleRead() {
        if (identity == null || !driver.hasKey || !driver.basal.wanted || commandQueue.isCustomCommandInQueue(YpsoReadSchedule::class)) return
        val command = YpsoReadSchedule(rh.gs(R.string.ypsopump_reading_basal))
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.customCommand(command) }
    }

    fun readScheduleNow() {
        driver.basal.want()
        queueScheduleRead()
    }

    suspend fun setClock(part: ClockPart): PumpEnactResult {
        if (!isEnabled()) return results.of(false, R.string.ypsopump_not_active_pump)
        val command = when (part) {
            ClockPart.TIME -> YpsoSetTime(rh.gs(R.string.ypsopump_setting_time))
            ClockPart.DATE -> YpsoSetDate(rh.gs(R.string.ypsopump_setting_date))
        }
        val queued = commandQueue.customCommand(command)
        if (command.outcome != null) return queued
        aapsLogger.info(LTag.PUMP, "YpsoPump clock set of the $part did not run: ${queued.comment}")
        return results.of(false, R.string.ypsopump_clock_not_set)
    }

    private suspend fun readSchedule(): ScheduleRead {
        val outcome = if (identity == null) ScheduleRead.NotRead("no pump") else driver.readSchedule()
        if (outcome is ScheduleRead.Read) {
            history.checkClock(outcome.schedule.clock)
            followDstIfDue(outcome.schedule.clock)
            unknownAnswers = 0
            withdrawRefusalIfRunning()
        }
        return outcome
    }

    override fun executeCustomCommand(customCommand: CustomCommand): PumpEnactResult? = when (customCommand) {
        is YpsoVerifyKey       -> runBlocking { driver.verifyKey(customCommand.offer) }.also {
            customCommand.outcome = it
            aapsLogger.info(LTag.PUMP, "YpsoPump key check: $it")
            if (it is KeyCheck.Verified) {
                // The user may have given boluses or changed the basal on the pump while AAPS had no working key.
                queueHistoryRead()
                readScheduleNow()
                driver.remindOfKeyAge()
            }
        }.let(results::key)

        is YpsoReachForRemoval -> {
            customCommand.reached = runBlocking { driver.readStatus() } is StatusRead.Read
            pumpEnactResultProvider().success(customCommand.reached)
        }

        is YpsoReadHistory     -> {
            val serial = identity?.serial
            val outcome = if (serial == null) HistoryOutcome.NotRead("no pump") else runBlocking { driver.readHistory(serial, history) }
            customCommand.outcome = outcome
            queueScheduleRead()
            pumpEnactResultProvider().success(outcome is HistoryOutcome.Read).comment(outcome.toString())
        }

        // A read the profile request made in the meantime leaves this one nothing to read.
        is YpsoReadSchedule    -> {
            val outcome = if (driver.basal.wanted) runBlocking { readSchedule() } else null
            customCommand.outcome = outcome
            pumpEnactResultProvider().success(outcome == null || outcome is ScheduleRead.Read).comment(outcome?.toString() ?: "not wanted")
        }

        is YpsoFollowDst       -> {
            val outcome = settingClock { clockSet.followDst(dstAttempts) }
            customCommand.outcome = outcome
            if (outcome is ClockSetOutcome.Set && outcome.pumpBefore != null) notifications.clockFollowed(outcome.pumpBefore, outcome.written)
            driver.basal.clockReading()?.let(history::checkClock)
            pumpEnactResultProvider().success(outcome.success).enacted(outcome is ClockSetOutcome.Set).comment(outcome.toString())
        }

        is YpsoSetClock        -> {
            val outcome = settingClock { clockSet.set(customCommand.part) }
            customCommand.outcome = outcome
            results.clock(customCommand.part, outcome)
        }

        else                   -> null
    }

    private fun settingClock(set: suspend () -> ClockSetOutcome): ClockSetOutcome = try {
        runBlocking { set() }
    } finally {
        if (driver.basal.clockReading() == null) queueStatusRead(R.string.ypsopump_clock_check_status)
        queueScheduleRead()
    }

    /** The concentration wrapper hands this driver every amount and rate in pump units. */
    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult =
        bolusResult(boluses.deliver(detailedBolusInfo.insulin, detailedBolusInfo.bolusType))

    /** Core calls this off the queue's thread while [deliverTreatment] runs. */
    override fun stopBolusDelivering() = boluses.stop()

    private fun bolusResult(outcome: BolusOutcome): PumpEnactResult {
        aapsLogger.info(LTag.PUMP, "YpsoPump bolus result: $outcome")
        if (outcome is BolusOutcome.Unknown) queueStatusRead(R.string.ypsopump_bolus_check_status)
        return results.bolus(outcome)
    }

    override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) =
        tempBasalResult(tempBasals.setAbsolute(absoluteRate, durationInMinutes, enforceNew, tbrType))

    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) =
        tempBasalResult(tempBasals.setPercent(percent, durationInMinutes, enforceNew, tbrType))

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult = tempBasalResult(tempBasals.cancel())

    private fun tempBasalResult(outcome: TempBasalOutcome): PumpEnactResult {
        aapsLogger.info(LTag.PUMP, "YpsoPump temporary basal result: $outcome")
        if (outcome is TempBasalOutcome.StartUnknown || outcome is TempBasalOutcome.StopUnknown) queueStatusRead(R.string.ypsopump_tbr_check_status)
        return results.tempBasal(outcome)
    }

    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        val outcome = extendedBoluses.start(insulin, durationInMinutes)
        aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus result: $outcome")
        when (outcome) {
            ExtendedStartOutcome.Started         -> queueHistoryRead()
            is ExtendedStartOutcome.StartUnknown -> queueStatusRead(R.string.ypsopump_extended_check_status)
            else                                 -> Unit
        }
        return results.extendedStart(outcome)
    }

    override suspend fun cancelExtendedBolus(): PumpEnactResult {
        val outcome = extendedBoluses.cancel()
        aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus cancel result: $outcome")
        when (outcome) {
            is ExtendedCancelOutcome.StopUnknown    -> queueStatusRead(R.string.ypsopump_extended_check_status)
            is ExtendedCancelOutcome.NotStopped     -> queueHistoryRead()
            is ExtendedCancelOutcome.Stopped        -> if (outcome.holdsRunning) queueStatusRead(R.string.ypsopump_extended_check_status)
            is ExtendedCancelOutcome.NothingRunning -> if (outcome.holdsRunning) queueStatusRead(R.string.ypsopump_extended_check_status)
            else                                    -> Unit
        }
        return results.extendedCancel(outcome)
    }

    // The pump takes no basal program over Bluetooth, so nothing is sent: this succeeds only while the pump already
    // runs the profile. Core repeats a refused request about every 5 minutes and reads no status then, so each request
    // reads status itself, and the schedule when that is due.
    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        val rates = basalOf(profile)
        driver.basal.requested(profileFunction.getRequestedProfile()?.id)
        if (driver.basal.check(rates) != ProfileCheck.Set && readStatus() && scheduleReadDue(rates)) readSchedule()
        val check = driver.basal.check(rates)
        if (check == ProfileCheck.Set) return results.profile(check)
        val unknown = check == ProfileCheck.NotRead || check == ProfileCheck.NotConfirmed
        unknownAnswers = if (unknown) unknownAnswers + 1 else 0
        return results.profile(check, cancelled = unknownAnswers in 1..QUIET_ANSWERS)
    }

    /**
     * Requests in a row answered for want of a schedule. The first ones are answered as cancelled, which raises no
     * alarm. A schedule read ends the row too, as core requests nothing while the profile is set.
     */
    @Volatile private var unknownAnswers = 0

    private fun scheduleReadDue(rates: List<Pair<Int, Double>>): Boolean = when (driver.basal.check(rates)) {
        ProfileCheck.NotRead, ProfileCheck.NotConfirmed -> driver.basal.wanted
        is ProfileCheck.Differs                         -> driver.basal.recheckDue(rates)
        ProfileCheck.Set, is ProfileCheck.Unfit         -> false
    }

    override fun isThisProfileSet(profile: PumpProfile): Boolean = driver.basal.check(basalOf(profile)) == ProfileCheck.Set

    private fun basalOf(profile: PumpProfile): List<Pair<Int, Double>> = profile.getBasalValues().map { it.timeAsSeconds to it.value }

    /** The profile AAPS calculates with can be another than the requested one. */
    private suspend fun runningBasal(): List<Pair<Int, Double>>? = profileFunction.getProfile()?.let { basalOf(it.toPump()) }

    /**
     * Core dismisses its alarm only when a later request succeeds, and makes none while the profile is set. While a
     * profile change is pending the alarm is about that profile and stays.
     */
    private suspend fun withdrawRefusalIfRunning() {
        if (runningBasal()?.let(driver.basal::check) == ProfileCheck.Set && !profileFunction.isProfileChangePending()) notificationManager.dismiss(NotificationId.FAILED_UPDATE_PROFILE)
    }

    override fun deliveredBasal(): List<Profile.ProfileValue>? =
        driver.basal.schedule?.takeIf { it.confirmed }?.schedule?.rates?.mapIndexed { hour, rate -> Profile.ProfileValue(hour * 3600, rate / 100.0) }

    override val lastDataTime: StateFlow<Long> = driver.reading.mapState { it?.at ?: 0L }
    override val lastBolusTime: StateFlow<Long?> = lastBolus.mapState { it?.time }
    override val lastBolusAmount: StateFlow<PumpInsulin?> = lastBolus.mapState { bolus -> bolus?.let { PumpInsulin(it.centiUnits / CENTI) } }
    /** 0, on which AAPS does not loop, before any schedule was read. */
    override val baseBasalRate: PumpRate
        get() = PumpRate(driver.basal.pumpHour()?.let(driver.basal::lastRate)?.div(100.0) ?: 0.0)

    // The loop asks in U/h, and core knows this pump's limit only in percent. No cap while the rate is 0 or not known.
    override fun applyBasalConstraints(absoluteRate: PumpRate): PumpRate {
        val limit = baseBasalRate.cU * YpsoLimits.TEMP_BASAL_MAX_PERCENT / 100
        return if (limit > 0) PumpRate(minOf(absoluteRate.cU, limit)) else absoluteRate
    }

    override val reservoirLevel: StateFlow<PumpInsulin?> =
        driver.reading.mapState { reading -> (reading?.status?.reservoir as? Reservoir.Level)?.let { PumpInsulin(it.centiUnits / 100.0) } }

    // Chosen: the pump shows 0 to 5 bars, given here as 20 % each.
    override val batteryLevel: StateFlow<Int?> = driver.reading.mapState { it?.status?.batteryBars?.times(20) }

    override val pumpDescription: PumpDescription = PumpDescription().fillFor(PumpType.YPSOPUMP).apply {
        tempAbsoluteStep = 0.0
        isSetBasalProfileCapable = false
        supportsTDDs = false
        needsManualTDDLoad = false
        isRefillingCapable = false
        extendedBolusMaxAmount = YpsoLimits.EXTENDED_BOLUS_MAX_CENTI_UNITS / CENTI
    }

    override fun manufacturer(): ManufacturerType = ManufacturerType.Ypsomed
    override fun model(): PumpType = PumpType.YPSOPUMP
    override fun serialNumber(): String = identity?.serial ?: ""
    override val isFakingTempsByExtendedBoluses: Boolean = false
    override suspend fun loadTDDs(): PumpEnactResult = pumpEnactResultProvider().success(false)
    override fun canHandleDST(): Boolean = true

    override suspend fun timezoneOrDSTChanged(timeChangeType: TimeChangeType) {
        driver.basal.clockReading()?.let(history::checkClock)
        queueStatusRead(R.string.ypsopump_clock_check_status)
    }

    private companion object {

        const val QUEUE_POLL_MILLIS = 200L
        const val CENTI = 100.0

        /** Chosen: with a request about every 5 minutes, the alarm comes about 10 minutes after the first. */
        const val QUIET_ANSWERS = 2

        /** Commands whose records must be written before a removal tells AAPS of a new pump. */
        val RECORDING_COMMANDS = listOf(Command.CommandType.TEMPBASAL, Command.CommandType.BOLUS, Command.CommandType.SMB_BOLUS, Command.CommandType.EXTENDEDBOLUS)
    }
}
