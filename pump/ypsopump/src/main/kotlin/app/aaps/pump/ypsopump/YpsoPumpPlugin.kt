package app.aaps.pump.ypsopump

import android.os.SystemClock
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.pump.defs.ManufacturerType
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.pump.defs.TimeChangeType
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.di.PumpDriver
import app.aaps.core.interfaces.insulin.ConcentrationHelper
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.logging.UserEntryLogger
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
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
import app.aaps.pump.ypsopump.basal.MismatchBoard
import app.aaps.pump.ypsopump.basal.ProfileCheck
import app.aaps.pump.ypsopump.basal.ScheduleRead
import app.aaps.pump.ypsopump.basal.UnfitProfile
import app.aaps.pump.ypsopump.basal.YpsoBasalAlerts
import app.aaps.pump.ypsopump.basal.text
import app.aaps.pump.ypsopump.bolus.BolusOutcome
import app.aaps.pump.ypsopump.bolus.BolusRecords
import app.aaps.pump.ypsopump.bolus.BolusRefusal
import app.aaps.pump.ypsopump.bolus.ExtendedCancelOutcome
import app.aaps.pump.ypsopump.bolus.ExtendedRecords
import app.aaps.pump.ypsopump.bolus.ExtendedRefusal
import app.aaps.pump.ypsopump.bolus.ExtendedStartOutcome
import app.aaps.pump.ypsopump.bolus.YpsoBoluses
import app.aaps.pump.ypsopump.bolus.YpsoExtendedBoluses
import app.aaps.pump.ypsopump.clock.ClockPart
import app.aaps.pump.ypsopump.clock.ClockRefusal
import app.aaps.pump.ypsopump.clock.ClockSetOutcome
import app.aaps.pump.ypsopump.clock.DstAttempts
import app.aaps.pump.ypsopump.clock.DstStep
import app.aaps.pump.ypsopump.clock.YpsoClockSet
import app.aaps.pump.ypsopump.compose.YpsoComposeContent
import app.aaps.pump.ypsopump.di.YpsoBle
import app.aaps.pump.ypsopump.driver.KeyOffer
import app.aaps.pump.ypsopump.driver.YpsoAlerts
import app.aaps.pump.ypsopump.driver.YpsoIdentity
import app.aaps.pump.ypsopump.driver.YpsoProblem
import app.aaps.pump.ypsopump.driver.YpsoPumpDriver
import app.aaps.pump.ypsopump.history.CompleteRead
import app.aaps.pump.ypsopump.history.HistoryOutcome
import app.aaps.pump.ypsopump.history.HistoryProblem
import app.aaps.pump.ypsopump.history.LastBolus
import app.aaps.pump.ypsopump.history.PumpClockReading
import app.aaps.pump.ypsopump.history.YpsoHistoryAlerts
import app.aaps.pump.ypsopump.history.YpsoHistoryImporter
import app.aaps.pump.ypsopump.history.YpsoHistoryLedger
import app.aaps.pump.ypsopump.history.YpsoHistorySync
import app.aaps.pump.ypsopump.keys.YpsoStringNonKey
import app.aaps.pump.ypsopump.link.KeyCheck
import app.aaps.pump.ypsopump.link.StatusRead
import app.aaps.pump.ypsopump.protocol.BolusBlock
import app.aaps.pump.ypsopump.protocol.PumpMode
import app.aaps.pump.ypsopump.protocol.Reservoir
import app.aaps.pump.ypsopump.protocol.YpsoLimits
import app.aaps.pump.ypsopump.protocol.ble.YpsoBleTransport
import app.aaps.pump.ypsopump.session.KeyVault
import app.aaps.pump.ypsopump.session.SessionStore
import app.aaps.pump.ypsopump.session.YpsoSession
import app.aaps.pump.ypsopump.tempbasal.Refusal
import app.aaps.pump.ypsopump.tempbasal.StartChecks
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
import java.math.BigDecimal
import java.math.MathContext
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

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

/** A custom command whose history reads write records: a pump removal waits while one runs. */
sealed interface YpsoRecordingCommand : CustomCommand

/** Queued by a status read: one read of the pump's history and its import into AAPS. The queue takes one at a time. */
class YpsoReadHistory(override val statusDescription: String) : YpsoRecordingCommand {

    @Volatile var outcome: HistoryOutcome? = null
        internal set
}

/** Queued when the driver wants the pump's basal schedule read: one read of the active program and its rates. */
class YpsoReadSchedule(override val statusDescription: String) : CustomCommand {

    @Volatile var outcome: ScheduleRead? = null
        internal set
}

/** Sets the pump's clock to the phone's, the time or the date. Only [outcome] counts, as for [YpsoVerifyKey]. */
sealed class YpsoSetClock(val part: ClockPart) : YpsoRecordingCommand {

    @Volatile var outcome: ClockSetOutcome? = null
        internal set
}

class YpsoSetTime(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)

class YpsoSetDate(override val statusDescription: String) : YpsoSetClock(ClockPart.DATE)

/** Queued by a read that finds the pump on the phone's time from before a change of the phone's local time. */
class YpsoFollowDst(override val statusDescription: String) : YpsoSetClock(ClockPart.TIME)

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
    private val ch: ConcentrationHelper,
    private val uiInteraction: UiInteraction,
    private val profileFunction: ProfileFunction,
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

        override fun unsupported() {
            notificationManager.post(NotificationId.UNSUPPORTED_FIRMWARE, rh.gs(R.string.ypsopump_unsupported), validMinutes = 0)
        }

        override fun notReachedOnRemoval() {
            notificationManager.post(NotificationId.YPSOPUMP_REMOVED_NOT_REACHED, rh.gs(R.string.ypsopump_removed_not_reached), validMinutes = 0)
        }

        override fun cartridgeEmpty() {
            uiInteraction.runAlarm(rh.gs(R.string.ypsopump_cartridge_empty), rh.gs(R.string.ypsopump_cartridge_empty_title), AlarmSound.ALARM)
        }

        override fun keyEndingSoon(createdAt: Long, endsAt: Long) {
            val text = rh.gs(R.string.ypsopump_key_ending_soon, dayAndTime(createdAt), dayAndTime(endsAt))
            notificationManager.post(NotificationId.YPSOPUMP_KEY_ENDING, text, validMinutes = 0)
        }

        override fun keyEndingSoonWithdrawn() = notificationManager.dismiss(NotificationId.YPSOPUMP_KEY_ENDING)
    }

    /** Phone time. Only tests replace it, to run the plugin with the emulator in virtual time. */
    internal var now: () -> Long = System::currentTimeMillis

    /** A wait on the queue's thread. Only tests replace it, with one that moves their virtual time. */
    internal var pause: suspend (Long) -> Unit = { delay(it) }

    /** Time since boot, deep sleep included, which a change of the phone's clock does not move. Only tests replace it, as [now]. */
    internal var elapsed: () -> Long = SystemClock::elapsedRealtime

    /** The phone's time zone, read at each use. Only tests replace it, as [now]. */
    internal var zone: () -> ZoneId = ZoneId::systemDefault

    val driver: YpsoPumpDriver = YpsoPumpDriver(
        transport, YpsoSession(sessionStore, keyVault), alerts, aapsLogger, Dispatchers.IO,
        elapsed = { elapsed() }, wallClock = { now() }
    )

    private val historyAlerts: YpsoHistoryAlerts = object : YpsoHistoryAlerts {
        override fun accountingIncomplete(problems: Set<HistoryProblem>) {
            val causes = problems.sortedBy { it.ordinal }.joinToString("\n") { rh.gs(problemText(it)) }
            notificationManager.post(NotificationId.PUMP_SYNC_ERROR, rh.gs(R.string.ypsopump_history_incomplete, causes), NotificationLevel.IMPORTANT, validMinutes = 0)
        }

        override fun accountingComplete() = notificationManager.dismiss(NotificationId.PUMP_SYNC_ERROR)

        override fun pumpClockOff(minutes: Long) {
            val text = if (minutes >= 0) rh.gs(R.string.ypsopump_clock_ahead, minutes) else rh.gs(R.string.ypsopump_clock_behind, -minutes)
            notificationManager.post(NotificationId.PUMP_WARNING, text, NotificationLevel.NORMAL, validMinutes = 0)
        }

        override fun pumpClockRight() = notificationManager.dismiss(NotificationId.PUMP_WARNING)
    }

    private fun problemText(problem: HistoryProblem): Int = when (problem) {
        HistoryProblem.GENERATION_CHANGED     -> R.string.ypsopump_history_generation_changed
        HistoryProblem.BOLUS_BELOW_ANCHOR     -> R.string.ypsopump_history_bolus_below_anchor
        HistoryProblem.ROW_WITHOUT_TIME       -> R.string.ypsopump_history_row_without_time
        HistoryProblem.UNREADABLE_ROW         -> R.string.ypsopump_history_unreadable_row
        HistoryProblem.ROW_NOT_TAKEN          -> R.string.ypsopump_history_row_not_taken
        HistoryProblem.NOT_READ               -> R.string.ypsopump_history_not_read
        HistoryProblem.NOT_READ_AFTER_RESTART -> R.string.ypsopump_history_not_read_after_restart
    }

    private val lastBolus = MutableStateFlow<LastBolus?>(null)

    private val history = YpsoHistorySync(
        ledger, YpsoHistoryImporter(pumpSync, persistenceLayer, ledger, rh.gs(R.string.ypsopump_priming_finished)), historyAlerts, aapsLogger,
        now = { now() }, elapsed = { elapsed() }, afterImport = { serial, read ->
            lastBolus.value = ledger.lastBolus(serial)
            tempBasalRecords.settleUnknown(serial, read, startedAt)
            settleTempBasal(serial, read)
            extendedRecords.settle(serial, read, startedAt)
            bolusRecords.settle(serial, read)
        },
        holdsStartRecord = { serial -> extendedRecords.held(serial).isNotEmpty() },
        zone = { zone() },
        clockDeferred = { reading -> dstSetComing(reading) },
        clockRead = { reading -> followDstIfDue(reading) },
        backlogLeft = { queueStatusRead(R.string.ypsopump_reading_history) }
    )

    private val dstAttempts = DstAttempts()

    private fun dstStep(reading: PumpClockReading): DstStep = DstStep.of(reading.carriedTo(elapsed()), now(), zone())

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

    private val extendedRecords = ExtendedRecords(pumpSync, persistenceLayer, ledger) { now() }

    /** When this plugin last started: a write from before then, if it went out, went out before. */
    @Volatile private var startedAt: Long? = null

    private val tempBasalRecords = TempBasalRecords(pumpSync, persistenceLayer, ledger)

    private val boluses = YpsoBoluses(
        driver, bolusRecords, ledger,
        readHistory = { serial, fastIdle -> driver.readHistory(serial, history, fastIdle).also { queueScheduleRead() } },
        queueHistoryRead = { queueHistoryRead() },
        progress = { bolusProgressData.updateProgress(it) },
        stopPressed = { bolusProgressData.isStopPressed },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, now = { now() }, elapsed = { elapsed() }, pause = { pause(it) }
    )

    private val extendedBoluses = YpsoExtendedBoluses(
        driver, extendedRecords, ledger,
        readHistory = { serial -> driver.readHistory(serial, history).also { queueScheduleRead() } },
        holdsRunning = { serial -> persistenceLayer.getExtendedBolusActiveAt(now())?.ids?.let { it.pumpType == PumpType.YPSOPUMP && it.pumpSerial == serial } == true },
        countsOne = { persistenceLayer.getExtendedBolusActiveAt(now()) != null },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, now = { now() }, pause = { pause(it) }
    )

    private val clockSet = YpsoClockSet(
        driver,
        readHistory = { serial -> driver.readHistory(serial, history) },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, now = { now() }, zone = { zone() }
    )

    private val tempBasals = YpsoTempBasals(
        driver, tempBasalRecords,
        object : StartChecks {
            override val profileCheck get() = asked?.let(driver.basal::check)
        },
        readStatus = { driver.readStatus().also { if (it is StatusRead.Read) queueHistoryRead() } },
        serial = { identity?.serial },
        aapsLogger = aapsLogger, now = { now() }, pause = { pause(it) }, zone = { zone() }
    )

    /** After an import that left nothing waiting, the last status read settles what AAPS counts now. */
    private suspend fun settleTempBasal(serial: String, read: CompleteRead) {
        val reading = driver.reading.value ?: return
        if (identity?.serial != serial) return
        tempBasalRecords.settle(serial, reading, read)
    }

    private val mismatch = MismatchBoard(object : YpsoBasalAlerts {
        override fun differs(check: ProfileCheck.Differs) {
            notificationManager.post(NotificationId.PUMP_SETTINGS_FAILED, check.text(rh), NotificationLevel.IMPORTANT, validMinutes = 0)
        }

        override fun matches() = notificationManager.dismiss(NotificationId.PUMP_SETTINGS_FAILED)
    })

    /** The profile AAPS last asked about since the start, as seconds from midnight and rate in pump units. */
    @Volatile private var asked: List<Pair<Int, Double>>? = null

    override suspend fun onStart() {
        super.onStart()
        startedAt = now()
        synchronized(this) { driver.start(preferences.get(YpsoStringNonKey.Address)) }
        identity?.serial?.let { serial ->
            withContext(Dispatchers.IO) {
                tempBasalRecords.interrupted(serial)
                bolusRecords.started(serial, now())
                lastBolus.value = ledger.lastBolus(serial)
            }
        }
        queueScheduleRead()
    }

    override suspend fun onStop() {
        synchronized(this) { driver.stop() }
        mismatch.reset()
        asked = null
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

        /** The pump before, of [serial] if known, was forgotten; nothing is paired yet. */
        class Forgotten(val serial: String?) : Paired

        data object Done : Paired
    }

    /** A pump paired before is forgotten in a step of its own, so that a command for it can end before AAPS is told of a new pump. */
    private fun pairNow(pump: YpsoIdentity, name: String): Paired {
        if (!isEnabled()) return Paired.NotActive
        val before = preferences.get(YpsoStringNonKey.Address)
        if (pump.address != before) {
            if (before.isNotEmpty()) return Paired.Forgotten(forgetPump())
            driver.forgetPump()
            mismatch.reset()
            pumpSync.connectNewPump(endRunning = true)
        }
        preferences.put(YpsoStringNonKey.Address, pump.address)
        preferences.put(YpsoStringNonKey.Name, name)
        driver.start(pump.address)
        return Paired.Done
    }

    /** Forgets the paired pump and returns its serial, if known. A command that began for it is no longer current. */
    private fun forgetPump(): String? = synchronized(this) {
        identity?.serial.also {
            driver.forgetPump()
            preferences.remove(YpsoStringNonKey.Address)
            preferences.remove(YpsoStringNonKey.Name)
        }
    }

    /**
     * Waits while a history read, a clock set, a bolus or a temporary basal command runs. Called once the pump is
     * forgotten, no command for it can start any more, so what a running one records comes before AAPS is told of a new
     * pump. The queue tells no other caller when a command ends.
     */
    private suspend fun awaitRecordingCommand() {
        while (commandQueue.isCustomCommandRunning(YpsoRecordingCommand::class) || RECORDING_COMMANDS.any { commandQueue.isRunning(it) }) delay(QUEUE_POLL_MILLIS)
    }

    fun offerKey(candidate: ByteArray, createdAt: Long? = null): KeyOffer = driver.offerKey(candidate, createdAt)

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
            command.outcome?.let { return keyResult(it) }
            aapsLogger.info(LTag.PUMP, "YpsoPump key check did not run: ${queued.comment}")
            return result(false, R.string.ypsopump_key_not_checked)
        } finally {
            if (command.outcome == null) driver.dropOfferedKey(offer)
        }
    }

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
                    awaitRecordingCommand()
                    val serial = forgetPump()
                    awaitRecordingCommand()
                    serial?.let(ledger::forget)
                    history.reset()
                    lastBolus.value = null
                    mismatch.reset()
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
    fun abandonPairing(pump: YpsoIdentity): Unit = synchronized(this) {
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
        if (readStatus()) driver.remindOfKeyAge()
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
     * Queued, not awaited: the read queues the history read. After a write whose outcome is unknown the read on the next
     * link decides; after a history read that left a backlog it stands between two history reads, as the queue refuses
     * a command of the class that runs, and behind the commands already waiting.
     */
    private fun queueStatusRead(description: Int) {
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.readStatus(rh.gs(description)) }
    }

    /** Queued before the status read ends, so the read runs next; it is not awaited, as this runs on the queue. */
    private fun queueHistoryRead() {
        if (identity == null || commandQueue.isCustomCommandInQueue(YpsoReadHistory::class)) return
        val command = YpsoReadHistory(rh.gs(R.string.ypsopump_reading_history))
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.customCommand(command) }
    }

    /**
     * One read of the pump's history for the user, and whether it was read. A read still queued from before is waited
     * for, as the queue takes one at a time and would refuse this one.
     */
    suspend fun readHistoryNow(): Boolean {
        if (identity == null || !isEnabled()) return false
        while (commandQueue.isCustomCommandInQueue(YpsoReadHistory::class)) delay(QUEUE_POLL_MILLIS)
        val command = YpsoReadHistory(rh.gs(R.string.ypsopump_reading_history))
        commandQueue.customCommand(command)
        return command.outcome is HistoryOutcome.Read
    }

    /**
     * Queued, not awaited, when the driver wants a schedule read and has a key to read it with. Called by the commands
     * after which a read is due, and by the start.
     */
    private fun queueScheduleRead() {
        if (identity == null || !driver.hasKey || !driver.basal.wanted || commandQueue.isCustomCommandInQueue(YpsoReadSchedule::class)) return
        val command = YpsoReadSchedule(rh.gs(R.string.ypsopump_reading_basal))
        pluginScope.launch(start = CoroutineStart.UNDISPATCHED) { commandQueue.customCommand(command) }
    }

    fun readScheduleNow() {
        driver.basal.want()
        queueScheduleRead()
    }

    /** Sets the pump's [part] to the phone's through the queue. Fails with the reason when the set did not run. */
    suspend fun setClock(part: ClockPart): PumpEnactResult {
        if (!isEnabled()) return result(false, R.string.ypsopump_not_active_pump)
        val command = when (part) {
            ClockPart.TIME -> YpsoSetTime(rh.gs(R.string.ypsopump_setting_time))
            ClockPart.DATE -> YpsoSetDate(rh.gs(R.string.ypsopump_setting_date))
        }
        val queued = commandQueue.customCommand(command)
        if (command.outcome != null) return queued
        aapsLogger.info(LTag.PUMP, "YpsoPump clock set of the $part did not run: ${queued.comment}")
        return result(false, R.string.ypsopump_clock_not_set)
    }

    private suspend fun readSchedule(): ScheduleRead {
        val outcome = if (identity == null) ScheduleRead.NotRead("no pump") else driver.readSchedule()
        if (outcome is ScheduleRead.Read) {
            history.checkClock(outcome.schedule.clock)
            followDstIfDue(outcome.schedule.clock)
        }
        asked?.let { mismatch.review(driver.basal.check(it)) }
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
        }.let(::keyResult)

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
            if (outcome is ClockSetOutcome.Set && outcome.pumpBefore != null) clockFollowed(outcome.pumpBefore, outcome.written)
            driver.basal.clockReading()?.let(history::checkClock)
            pumpEnactResultProvider().success(outcome.success).enacted(outcome is ClockSetOutcome.Set).comment(outcome.toString())
        }

        is YpsoSetClock        -> {
            val outcome = settingClock { clockSet.set(customCommand.part) }
            customCommand.outcome = outcome
            clockResult(customCommand.part, outcome)
        }

        else                   -> null
    }

    private fun settingClock(set: suspend () -> ClockSetOutcome): ClockSetOutcome = try {
        runBlocking { set() }
    } finally {
        if (driver.basal.clockReading() == null) queueStatusRead(R.string.ypsopump_clock_check_status)
        queueScheduleRead()
    }

    private fun dayAndTime(millis: Long): String = Instant.ofEpochMilli(millis).atZone(zone()).format(DAY_TIME_FORMAT)

    private fun clockFollowed(from: LocalDateTime, to: LocalDateTime) {
        val text = rh.gs(R.string.ypsopump_clock_followed, from.format(TIME_FORMAT), to.format(TIME_FORMAT))
        notificationManager.post(NotificationId.INSIGHT_DATE_TIME_UPDATED, text, NotificationLevel.INFO, validMinutes = 60)
    }

    private fun clockResult(part: ClockPart, outcome: ClockSetOutcome): PumpEnactResult {
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome is ClockSetOutcome.Set)
        return result.comment(
            when (outcome) {
                is ClockSetOutcome.Set      -> outcome.pumpAfter?.let { rh.gs(if (part == ClockPart.TIME) R.string.ypsopump_clock_time_set else R.string.ypsopump_clock_date_set, it.format(CLOCK_FORMAT)) }
                    ?: rh.gs(if (part == ClockPart.TIME) R.string.ypsopump_clock_time_set_not_read else R.string.ypsopump_clock_date_set_not_read)

                is ClockSetOutcome.Refused  -> when (val refusal = outcome.refusal) {
                    ClockRefusal.NoPump                 -> rh.gs(R.string.ypsopump_clock_no_pump)
                    ClockRefusal.RestartNotAcknowledged -> rh.gs(R.string.ypsopump_clock_restart)
                    is ClockRefusal.BolusRunning        -> rh.gs(if (refusal.block == BolusBlock.FAST) R.string.ypsopump_clock_standard_bolus else R.string.ypsopump_clock_extended_bolus)
                    is ClockRefusal.OutOfRange          -> rh.gs(R.string.ypsopump_clock_year, refusal.date.year)
                }

                is ClockSetOutcome.NotRead  -> rh.gs(R.string.ypsopump_clock_not_read)
                is ClockSetOutcome.NotSet   -> rh.gs(R.string.ypsopump_clock_not_set)
                is ClockSetOutcome.Unknown  -> rh.gs(R.string.ypsopump_clock_unknown)
                ClockSetOutcome.Abandoned   -> rh.gs(R.string.ypsopump_tbr_abandoned)
                ClockSetOutcome.NotDue      -> outcome.toString()
            }
        )
    }

    private fun keyResult(check: KeyCheck): PumpEnactResult = when (check) {
        is KeyCheck.Verified   -> result(true, R.string.ypsopump_key_verified)
        KeyCheck.NotAccepted   -> result(false, R.string.ypsopump_key_not_accepted)
        is KeyCheck.NotChecked -> result(false, R.string.ypsopump_key_not_checked)
    }

    private fun result(success: Boolean, comment: Int) = pumpEnactResultProvider().success(success).comment(rh.gs(comment))

    /** A standard bolus of [DetailedBolusInfo.insulin] in pump units, as the concentration wrapper hands it over. */
    override suspend fun deliverTreatment(detailedBolusInfo: DetailedBolusInfo): PumpEnactResult =
        bolusResult(boluses.deliver(detailedBolusInfo.insulin, detailedBolusInfo.bolusType))

    /** Called by core off the queue's thread while [deliverTreatment] runs: the running command sends the stop. */
    override fun stopBolusDelivering() = boluses.stop()

    private fun bolusResult(outcome: BolusOutcome): PumpEnactResult {
        aapsLogger.info(LTag.PUMP, "YpsoPump bolus result: $outcome")
        if (outcome is BolusOutcome.Unknown) queueStatusRead(R.string.ypsopump_bolus_check_status)
        val result = pumpEnactResultProvider().success(outcome.success).enacted(false)
        return when (outcome) {
            is BolusOutcome.Given          -> result.enacted(true).bolusDelivered(outcome.centiUnits / CENTI).comment(rh.gs(R.string.ypsopump_bolus_given, insulin(outcome.centiUnits)))
            is BolusOutcome.Partly         -> result.enacted(outcome.givenCentiUnits > 0).bolusDelivered(outcome.givenCentiUnits / CENTI)
                .comment(rh.gs(R.string.ypsopump_bolus_partly, insulin(outcome.givenCentiUnits), insulin(outcome.requestedCentiUnits)))

            is BolusOutcome.Stopped        -> result.enacted(outcome.givenCentiUnits > 0).bolusDelivered(outcome.givenCentiUnits / CENTI)
                .comment(rh.gs(R.string.ypsopump_bolus_stopped, insulin(outcome.givenCentiUnits), insulin(outcome.requestedCentiUnits)))

            BolusOutcome.StoppedBeforeSent -> result.bolusDelivered(0.0).comment(rh.gs(R.string.ypsopump_bolus_stopped_before_sent))
            is BolusOutcome.NotGiven       -> result.bolusDelivered(0.0).comment(rh.gs(R.string.ypsopump_bolus_not_given))
            is BolusOutcome.Unknown        -> result.comment(rh.gs(R.string.ypsopump_bolus_unknown, insulin(outcome.requestedCentiUnits)))
            is BolusOutcome.Refused        -> result.comment(bolusRefusalText(outcome.refusal))
            is BolusOutcome.NotRead        -> result.comment(rh.gs(R.string.ypsopump_bolus_not_read))
            BolusOutcome.NotRecorded       -> result.comment(rh.gs(R.string.ypsopump_bolus_not_recorded))
            BolusOutcome.Abandoned         -> result.comment(rh.gs(R.string.ypsopump_tbr_abandoned))
        }
    }

    private fun bolusRefusalText(refusal: BolusRefusal): String = when (refusal) {
        is BolusRefusal.OutOfRange           -> rh.gs(
            R.string.ypsopump_bolus_out_of_range, insulin(YpsoLimits.BOLUS_STEP_CENTI_UNITS), insulin(YpsoLimits.STANDARD_BOLUS_MAX_CENTI_UNITS), ch.fromPump(PumpInsulin(refusal.units))
        )
        BolusRefusal.NoPump                  -> rh.gs(R.string.ypsopump_tbr_no_pump)
        BolusRefusal.RestartNotAcknowledged  -> rh.gs(R.string.ypsopump_tbr_restart)
        BolusRefusal.PumpStopped             -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        BolusRefusal.NoInsulin               -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        is BolusRefusal.AboveLevel           -> rh.gs(R.string.ypsopump_bolus_above_level, insulin(refusal.levelCentiUnits))
        BolusRefusal.BolusRunning            -> rh.gs(R.string.ypsopump_bolus_running)
    }

    /** Insulin units, which the user reads, from centi-units of pump insulin. */
    private fun insulin(centiUnits: Number): Double = ch.fromPump(PumpInsulin(centiUnits.toDouble() / CENTI))

    /** [absoluteRate] is in pump units, as the concentration wrapper hands it over, and is sent as a percent of the pump's rate now. */
    override suspend fun setTempBasalAbsolute(absoluteRate: Double, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) =
        tempBasalResult(tempBasals.setAbsolute(absoluteRate, durationInMinutes, enforceNew, tbrType))

    override suspend fun setTempBasalPercent(percent: Int, durationInMinutes: Int, enforceNew: Boolean, tbrType: PumpSync.TemporaryBasalType) =
        tempBasalResult(tempBasals.setPercent(percent, durationInMinutes, enforceNew, tbrType))

    override suspend fun cancelTempBasal(enforceNew: Boolean): PumpEnactResult = tempBasalResult(tempBasals.cancel())

    private fun tempBasalResult(outcome: TempBasalOutcome): PumpEnactResult {
        aapsLogger.info(LTag.PUMP, "YpsoPump temporary basal result: $outcome")
        if (outcome is TempBasalOutcome.StartUnknown || outcome is TempBasalOutcome.StopUnknown) queueStatusRead(R.string.ypsopump_tbr_check_status)
        val result = pumpEnactResultProvider().success(outcome.success).enacted(false)
        val stoppedFirst = rh.gs(R.string.ypsopump_tbr_stopped_first)
        return when (outcome) {
            is TempBasalOutcome.Started      -> result.enacted(true).percent(outcome.percent).isPercent(true).duration(outcome.minutes)
                .comment(rh.gs(R.string.ypsopump_tbr_started, outcome.percent, outcome.minutes))

            is TempBasalOutcome.Kept         -> result.percent(outcome.percent).isPercent(true).duration(outcome.remainingMinutes)
                .comment(rh.gs(R.string.ypsopump_tbr_kept, outcome.percent, outcome.remainingMinutes))

            is TempBasalOutcome.Stopped      -> result.enacted(outcome.sent).isTempCancel(true).comment(rh.gs(R.string.ypsopump_tbr_stopped))
            is TempBasalOutcome.Refused      -> result.comment(refusalText(outcome.refusal))
            is TempBasalOutcome.NotRead      -> result.comment(rh.gs(R.string.ypsopump_tbr_not_read))
            is TempBasalOutcome.NotRecorded  -> result.comment(listOfNotNull(rh.gs(R.string.ypsopump_tbr_not_recorded), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.NotStarted   -> result.comment(listOfNotNull(rh.gs(R.string.ypsopump_tbr_not_started), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.StartUnknown -> result.comment(listOfNotNull(rh.gs(if (outcome.percent > 100) R.string.ypsopump_tbr_increase_unknown else R.string.ypsopump_tbr_start_unknown), stoppedFirst.takeIf { outcome.stoppedFirst }).joinToString(" "))
            is TempBasalOutcome.NotStopped   -> result.comment(rh.gs(R.string.ypsopump_tbr_not_stopped))
            is TempBasalOutcome.StopUnknown  -> result.comment(rh.gs(R.string.ypsopump_tbr_stop_unknown))
            TempBasalOutcome.Abandoned       -> result.comment(rh.gs(R.string.ypsopump_tbr_abandoned))
        }
    }

    private fun refusalText(refusal: Refusal): String = when (refusal) {
        is Refusal.OutOfRange            -> rh.gs(R.string.ypsopump_tbr_out_of_range, refusal.percent, refusal.minutes)
        is Refusal.AboveLimit            -> rh.gs(R.string.ypsopump_tbr_above_limit, refusal.percent)
        Refusal.NoPump                   -> rh.gs(R.string.ypsopump_tbr_no_pump)
        Refusal.ScheduleNotConfirmed     -> rh.gs(R.string.ypsopump_tbr_schedule_not_confirmed)
        Refusal.NoBaseRate               -> rh.gs(R.string.ypsopump_tbr_no_base_rate)
        is Refusal.ProfileNotSet         -> rh.gs(R.string.ypsopump_tbr_profile_not_set)
        Refusal.PumpStopped              -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        Refusal.NoInsulin                -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        Refusal.RestartNotAcknowledged   -> rh.gs(R.string.ypsopump_tbr_restart)
        Refusal.ClockOff                 -> rh.gs(R.string.ypsopump_tbr_clock_off)
    }

    /** [insulin] in pump units, as the concentration wrapper hands it over. */
    override suspend fun setExtendedBolus(insulin: Double, durationInMinutes: Int): PumpEnactResult {
        val outcome = extendedBoluses.start(insulin, durationInMinutes)
        aapsLogger.info(LTag.PUMP, "YpsoPump extended bolus result: $outcome")
        when (outcome) {
            ExtendedStartOutcome.Started         -> queueHistoryRead()
            is ExtendedStartOutcome.StartUnknown -> queueStatusRead(R.string.ypsopump_extended_check_status)
            else                                 -> Unit
        }
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome.success)
        return result.comment(
            when (outcome) {
                ExtendedStartOutcome.Started         -> rh.gs(R.string.ypsopump_extended_started)
                is ExtendedStartOutcome.NotStarted   -> rh.gs(R.string.ypsopump_extended_not_started)
                is ExtendedStartOutcome.StartUnknown -> rh.gs(R.string.ypsopump_extended_start_unknown, insulin(outcome.centiUnits), outcome.minutes)
                is ExtendedStartOutcome.Refused      -> extendedRefusalText(outcome.refusal)
                is ExtendedStartOutcome.NotRead      -> rh.gs(R.string.ypsopump_extended_not_read)
                ExtendedStartOutcome.NotRecorded     -> rh.gs(R.string.ypsopump_extended_not_recorded)
                ExtendedStartOutcome.Abandoned       -> rh.gs(R.string.ypsopump_tbr_abandoned)
            }
        )
    }

    private fun extendedRefusalText(refusal: ExtendedRefusal): String = when (refusal) {
        is ExtendedRefusal.OutOfRange          -> rh.gs(
            R.string.ypsopump_extended_out_of_range, ch.fromPump(PumpInsulin(refusal.units)), refusal.minutes, insulin(YpsoLimits.BOLUS_STEP_CENTI_UNITS),
            insulin(YpsoLimits.EXTENDED_BOLUS_MAX_CENTI_UNITS), YpsoLimits.EXTENDED_BOLUS_MIN_MINUTES, YpsoLimits.EXTENDED_BOLUS_MAX_MINUTES, YpsoLimits.EXTENDED_BOLUS_MINUTE_STEP
        )
        ExtendedRefusal.NoPump                 -> rh.gs(R.string.ypsopump_tbr_no_pump)
        ExtendedRefusal.RestartNotAcknowledged -> rh.gs(R.string.ypsopump_tbr_restart)
        ExtendedRefusal.PumpStopped            -> rh.gs(R.string.ypsopump_tbr_pump_stopped)
        ExtendedRefusal.NoInsulin              -> rh.gs(R.string.ypsopump_tbr_no_insulin)
        is ExtendedRefusal.AboveLevel          -> rh.gs(R.string.ypsopump_bolus_above_level, insulin(refusal.levelCentiUnits))
        ExtendedRefusal.SlowBolusRunning       -> rh.gs(R.string.ypsopump_extended_running)
        ExtendedRefusal.AapsCountsOne          -> rh.gs(R.string.ypsopump_extended_counted)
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
        val result = pumpEnactResultProvider().success(outcome.success).enacted(outcome is ExtendedCancelOutcome.Stopped).isTempCancel(true)
        val heldText = rh.gs(R.string.ypsopump_extended_still_held)
        return result.comment(
            when (outcome) {
                is ExtendedCancelOutcome.Stopped        -> listOfNotNull(rh.gs(R.string.ypsopump_extended_stopped), heldText.takeIf { outcome.holdsRunning }).joinToString(" ")
                is ExtendedCancelOutcome.NothingRunning -> listOfNotNull(rh.gs(R.string.ypsopump_extended_nothing_running), heldText.takeIf { outcome.holdsRunning }).joinToString(" ")
                is ExtendedCancelOutcome.NotStopped     -> rh.gs(R.string.ypsopump_extended_not_stopped)
                is ExtendedCancelOutcome.StopUnknown    -> rh.gs(R.string.ypsopump_extended_stop_unknown)
                is ExtendedCancelOutcome.NotRead        -> rh.gs(R.string.ypsopump_extended_not_read)
                ExtendedCancelOutcome.Abandoned         -> rh.gs(R.string.ypsopump_tbr_abandoned)
            }
        )
    }

    /**
     * The pump takes no basal program over Bluetooth, so nothing is sent: this succeeds, as nothing enacted, only while
     * the pump runs the profile, and otherwise says why not. AAPS asks again about every 5 minutes while the profile is
     * not set, and reads no status then, so each such request reads status, which queues the history read. A profile
     * the pump cannot hold is refused whatever the pump holds, so for it status is read only as often as AAPS reads it
     * while the profile is set. A schedule read that is wanted, or due because the schedule differs, is made here, so
     * that the answer is of the pump as it is now: a profile switched to after its rates were typed on the pump is then
     * set at the first request.
     */
    override suspend fun setNewBasalProfile(profile: PumpProfile): PumpEnactResult {
        when (look(profile)) {
            ProfileCheck.Set      -> Unit
            is ProfileCheck.Unfit -> if (now() - lastDataTime.value > STATUS_OUTDATED_MILLIS) readStatus()
            else                  -> if (readStatus() && scheduleReadDue(profile)) readSchedule()
        }
        val reason = when (val check = check(profile)) {
            ProfileCheck.Set              -> return pumpEnactResultProvider().success(true).enacted(false).comment(rh.gs(R.string.ypsopump_no_basal_program))
            ProfileCheck.NotRead          -> rh.gs(R.string.ypsopump_basal_not_read)
            ProfileCheck.NotConfirmed     -> rh.gs(R.string.ypsopump_basal_not_confirmed)
            is ProfileCheck.Differs       -> check.text(rh)
            is ProfileCheck.Unfit         -> unfitText(check.reason)
        }
        return pumpEnactResultProvider().success(false).enacted(false).comment(reason)
    }

    private fun scheduleReadDue(profile: PumpProfile): Boolean = when (look(profile)) {
        ProfileCheck.NotRead, ProfileCheck.NotConfirmed -> driver.basal.wanted
        is ProfileCheck.Differs                         -> driver.basal.recheckDue(basalOf(profile))
        ProfileCheck.Set, is ProfileCheck.Unfit         -> false
    }

    private fun unfitText(reason: UnfitProfile): String = when (reason) {
        UnfitProfile.NotFromMidnight   -> rh.gs(R.string.ypsopump_profile_not_from_midnight)
        is UnfitProfile.OffTheHour     -> rh.gs(R.string.ypsopump_profile_off_the_hour, reason.secondsOfDay.joinToString(", ") { "%02d:%02d".format(it / 3600, it / 60 % 60) })
        is UnfitProfile.OutOfRange     -> rh.gs(R.string.ypsopump_profile_out_of_range, rates(reason.rates))
    }

    private fun rates(rates: List<Double>): String = rates.joinToString(", ") { BigDecimal(it).round(MathContext(8)).stripTrailingZeros().toPlainString() }

    /** Set only while a schedule read from the pump is confirmed and has the pump rate of each of the profile's at the pump's own hours. */
    override fun isThisProfileSet(profile: PumpProfile): Boolean = look(profile) == ProfileCheck.Set

    private fun basalOf(profile: PumpProfile): List<Pair<Int, Double>> = profile.getBasalValues().map { it.timeAsSeconds to it.value }

    private fun check(profile: PumpProfile): ProfileCheck = look(profile).also(mismatch::review)

    /**
     * The check without the mismatch alert. A schedule that differs may be about to be read again, so only the answer
     * to a request and a schedule read raise that alert; any other result takes it back here as well.
     */
    private fun look(profile: PumpProfile): ProfileCheck {
        val rates = basalOf(profile)
        asked = rates
        return driver.basal.check(rates).also {
            if (it !is ProfileCheck.Differs) mismatch.review(it)
            if (it == ProfileCheck.Set) withdrawRefusal()
        }
    }

    /**
     * Core dismisses its alarm for a refused profile only when a later request succeeds, and makes none while the
     * profile is set. The pump may run a requested profile that is not in force yet: AAPS then still calculates with
     * other rates, so the alarm stays until core's request for it succeeds.
     */
    private fun withdrawRefusal() {
        if (!runBlocking { profileFunction.isProfileChangePending() }) notificationManager.dismiss(NotificationId.FAILED_UPDATE_PROFILE)
    }

    override fun deliveredBasal(): List<Profile.ProfileValue>? =
        driver.basal.schedule?.takeIf { it.confirmed }?.schedule?.rates?.mapIndexed { hour, rate -> Profile.ProfileValue(hour * 3600, rate / 100.0) }

    override val lastDataTime: StateFlow<Long> = driver.reading.mapState { it?.at ?: 0L }
    override val lastBolusTime: StateFlow<Long?> = lastBolus.mapState { it?.time }
    override val lastBolusAmount: StateFlow<PumpInsulin?> = lastBolus.mapState { bolus -> bolus?.let { PumpInsulin(it.centiUnits / CENTI) } }
    /** The confirmed schedule's rate at the pump's hour; 0, on which AAPS does not loop, while none is confirmed. */
    override val baseBasalRate: PumpRate
        get() = PumpRate(driver.basal.pumpHour()?.let(driver.basal::confirmedRate)?.div(100.0) ?: 0.0)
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

        /** Commands whose records must be written before a removal tells AAPS of a new pump. */
        val RECORDING_COMMANDS = listOf(Command.CommandType.TEMPBASAL, Command.CommandType.BOLUS, Command.CommandType.SMB_BOLUS, Command.CommandType.EXTENDEDBOLUS)

        /** KeepAliveWorker's STATUS_UPDATE_FREQUENCY: it reads status when the last read is older than this. */
        const val STATUS_OUTDATED_MILLIS = 15 * 60_000L

        val CLOCK_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        val DAY_TIME_FORMAT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
    }
}
