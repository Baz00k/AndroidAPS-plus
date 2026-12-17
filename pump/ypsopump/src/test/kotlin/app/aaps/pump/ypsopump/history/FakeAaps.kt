package app.aaps.pump.ypsopump.history

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TE
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.pump.PumpRate
import app.aaps.core.interfaces.pump.PumpSync
import org.mockito.kotlin.any
import org.mockito.kotlin.doSuspendableAnswer
import org.mockito.kotlin.mock

/**
 * AAPS's records as [PumpSync] documents them: a record is found by its pump id, an update keeps whether it is valid,
 * a start cuts the one running before it, a stop of a temporary basal or an extended bolus is taken once per end id.
 * Records placed before [registeredFrom] are not taken, as for a pump registered after them. After [connectNewPump] the
 * first record registers the pump under its serial, and records are taken from a minute before it and of that serial only.
 */
class FakeAaps : PumpSync {

    class Bolus(val serial: String, var timestamp: Long, var amount: Double, var type: BS.Type, var valid: Boolean = true)
    class Basal(val serial: String, var timestamp: Long, var rate: Double, var duration: Long, var absolute: Boolean, var type: PumpSync.TemporaryBasalType, var endId: Long? = null)
    class Extended(val serial: String, var timestamp: Long, var amount: Double, var duration: Long, var endId: Long? = null)
    data class Event(val timestamp: Long, val type: TE.Type, val note: String?, val pumpId: Long?)

    val boluses = linkedMapOf<Long, Bolus>()
    val basals = linkedMapOf<Long, Basal>()
    val extended = linkedMapOf<Long, Extended>()
    val events = mutableListOf<Event>()
    @Volatile var registeredFrom: Long? = Long.MIN_VALUE

    /** The serial the pump was registered under since the last [connectNewPump], or null for any. */
    @Volatile var registeredSerial: String? = null

    /** Each record call by its serial, and [NEW_PUMP] for each [connectNewPump], in order. */
    val journal = mutableListOf<String>()

    /** Runs after [connectNewPump] has been carried out. */
    @Volatile var afterNewPump: () -> Unit = {}
    @Volatile var now: () -> Long = System::currentTimeMillis
    @Volatile var calls = 0
    @Volatile var throwing: Exception? = null

    /** Runs before each call is carried out, as anything else on the phone could meanwhile. */
    @Volatile var beforeCall: suspend () -> Unit = {}

    /** Every record created, as kind and pump id, in order: one created twice shows here twice. */
    val created = mutableListOf<Pair<String, Long?>>()

    /** Thrown after a bolus is stored, as by a process that dies before the driver learns of it. */
    @Volatile var afterBolus: Exception? = null

    private suspend fun take(timestamp: Long, serial: String): Boolean {
        calls++
        beforeCall()
        throwing?.let { throw it }
        synchronized(journal) { journal += serial }
        val from = registeredFrom ?: (now() - REGISTERED_BACK_MILLIS).also {
            registeredFrom = it
            registeredSerial = serial
        }
        return registeredSerial.let { it == null || it == serial } && timestamp >= from
    }

    /** The user removes the bolus in AAPS. */
    @Synchronized fun remove(pumpId: Long) {
        boluses.getValue(pumpId).valid = false
    }

    val validBoluses: List<Bolus> @Synchronized get() = boluses.values.filter { it.valid }

    override suspend fun syncBolusWithPumpId(timestamp: Long, amount: PumpInsulin, type: BS.Type?, pumpId: Long, pumpType: PumpType, pumpSerial: String): Boolean {
        if (!take(timestamp, pumpSerial)) return false
        boluses[pumpId]?.let {
            it.timestamp = timestamp
            it.amount = amount.cU
            it.type = type ?: it.type
            return false
        }
        boluses[pumpId] = Bolus(pumpSerial, timestamp, amount.cU, type ?: BS.Type.NORMAL)
        created += "bolus" to pumpId
        afterBolus?.let { throw it }
        return true
    }

    override suspend fun syncTemporaryBasalWithPumpId(
        timestamp: Long, rate: PumpRate, duration: Long, isAbsolute: Boolean, type: PumpSync.TemporaryBasalType?, pumpId: Long, pumpType: PumpType, pumpSerial: String
    ): Boolean {
        if (!take(timestamp, pumpSerial)) return false
        require(duration > 0) { "AAPS keeps no temporary basal without a duration" }
        basals[pumpId]?.let {
            it.timestamp = timestamp
            it.rate = rate.cU
            if (it.endId == null) it.duration = duration
            it.type = type ?: it.type
            return false
        }
        basals.values.firstOrNull { timestamp > it.timestamp && timestamp < it.timestamp + it.duration }?.let {
            it.duration = timestamp - it.timestamp
            it.endId = pumpId
        }
        basals[pumpId] = Basal(pumpSerial, timestamp, rate.cU, duration, isAbsolute, type ?: PumpSync.TemporaryBasalType.NORMAL)
        created += "basal" to pumpId
        return true
    }

    override suspend fun syncStopTemporaryBasalWithPumpId(timestamp: Long, endPumpId: Long, pumpType: PumpType, pumpSerial: String, ignorePumpIds: Boolean): Boolean {
        if (!take(timestamp, pumpSerial)) return false
        if (basals.values.any { it.endId == endPumpId }) return false
        val running = basals.values.firstOrNull { timestamp >= it.timestamp && timestamp < it.timestamp + it.duration } ?: return false
        running.duration = (timestamp - running.timestamp).coerceAtLeast(1L)
        running.endId = endPumpId
        return true
    }

    override suspend fun syncExtendedBolusWithPumpId(
        timestamp: Long, rate: PumpRate, duration: Long, isEmulatingTB: Boolean, pumpId: Long, pumpType: PumpType, pumpSerial: String
    ): Boolean {
        if (!take(timestamp, pumpSerial)) return false
        require(duration > 0) { "AAPS keeps no extended bolus without a duration" }
        extended[pumpId]?.let {
            if (it.endId == null) {
                it.timestamp = timestamp
                it.amount = rate.cU
                it.duration = duration
            }
            return false
        }
        extended[pumpId] = Extended(pumpSerial, timestamp, rate.cU, duration)
        created += "extended" to pumpId
        return true
    }

    override suspend fun insertTherapyEventIfNewWithTimestamp(timestamp: Long, type: TE.Type, note: String?, pumpId: Long?, pumpType: PumpType, pumpSerial: String): Boolean {
        if (!take(timestamp, pumpSerial)) return false
        if (events.any { it.timestamp == timestamp && it.type == type }) return false
        events += Event(timestamp, type, note, pumpId)
        created += "event" to pumpId
        return true
    }

    /** The two reads the importer makes, from the records above; a removed bolus is not among the valid ones. */
    val persistence: PersistenceLayer = mock {
        onBlocking { getBolusesFromTimeToTime(any(), any(), any()) } doSuspendableAnswer { call ->
            val (from, to) = call.arguments[0] as Long to call.arguments[1] as Long
            synchronized(this@FakeAaps) {
                boluses.filter { (_, it) -> it.valid && it.timestamp in from..to }.map { (id, it) ->
                    BS(timestamp = it.timestamp, amount = it.amount, type = it.type, ids = IDs(pumpType = PumpType.YPSOPUMP, pumpSerial = it.serial, pumpId = id), iCfg = ICfg("test", 0L, 0L))
                }
            }
        }
        onBlocking { getExtendedBolusesStartingFromTimeToTime(any(), any(), any()) } doSuspendableAnswer { call ->
            val (from, to) = call.arguments[0] as Long to call.arguments[1] as Long
            synchronized(this@FakeAaps) {
                extended.filter { (_, it) -> it.timestamp in from..to }.map { (id, it) ->
                    EB(timestamp = it.timestamp, amount = it.amount, duration = it.duration, ids = IDs(pumpType = PumpType.YPSOPUMP, pumpSerial = it.serial, pumpId = id))
                }
            }
        }
    }

    override fun connectNewPump(endRunning: Boolean) {
        registeredFrom = null
        registeredSerial = null
        synchronized(journal) { journal += NEW_PUMP }
        afterNewPump()
    }

    override fun verifyPumpIdentification(type: PumpType, serialNumber: String): Boolean =
        registeredFrom != null && registeredSerial.let { it == null || it == serialNumber }

    /** Serials of the record calls made since the last [connectNewPump]. */
    fun serialsSinceNewPump(): List<String> = synchronized(journal) { journal.takeLastWhile { it != NEW_PUMP } }
    override suspend fun expectedPumpState(): PumpSync.PumpState = unexpected()
    override suspend fun addBolusWithTempId(timestamp: Long, amount: PumpInsulin, temporaryId: Long, type: BS.Type, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun syncBolusWithTempId(timestamp: Long, amount: PumpInsulin, temporaryId: Long, type: BS.Type?, pumpId: Long?, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun syncCarbsWithTimestamp(timestamp: Long, amount: Double, pumpId: Long?, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun insertFingerBgIfNewWithTimestamp(timestamp: Long, glucose: Double, glucoseUnit: GlucoseUnit, note: String?, pumpId: Long?, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun insertAnnouncement(error: String, pumpId: Long?, pumpType: PumpType, pumpSerial: String) = unexpected()
    override suspend fun addTemporaryBasalWithTempId(timestamp: Long, rate: PumpRate, duration: Long, isAbsolute: Boolean, tempId: Long, type: PumpSync.TemporaryBasalType, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun syncTemporaryBasalWithTempId(
        timestamp: Long, rate: PumpRate, duration: Long, isAbsolute: Boolean, temporaryId: Long, type: PumpSync.TemporaryBasalType?, pumpId: Long?, pumpType: PumpType, pumpSerial: String
    ): Boolean = unexpected()
    override suspend fun invalidateTemporaryBasal(id: Long, sources: Sources, timestamp: Long): Boolean = unexpected()
    override suspend fun invalidateTemporaryBasalWithPumpId(pumpId: Long, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun invalidateTemporaryBasalWithTempId(temporaryId: Long): Boolean = unexpected()
    override suspend fun syncStopExtendedBolusWithPumpId(timestamp: Long, endPumpId: Long, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun createOrUpdateTotalDailyDose(timestamp: Long, bolusAmount: Double, basalAmount: Double, totalAmount: Double, pumpId: Long?, pumpType: PumpType, pumpSerial: String): Boolean = unexpected()
    override suspend fun isProfileRunning(time: Long): Boolean = unexpected()

    private fun unexpected(): Nothing = error("the import does not make this call")

    companion object {

        const val NEW_PUMP = "connectNewPump"
        private const val REGISTERED_BACK_MILLIS = 60_000L
    }
}
