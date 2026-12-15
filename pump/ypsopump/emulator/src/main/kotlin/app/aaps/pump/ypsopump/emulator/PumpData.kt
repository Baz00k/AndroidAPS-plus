package app.aaps.pump.ypsopump.emulator

import app.aaps.core.interfaces.pump.emulator.EmulatorSpeed
import app.aaps.pump.ypsopump.protocol.BasalProgram
import app.aaps.pump.ypsopump.protocol.PumpMode
import java.io.Serializable
import kotlin.math.min

internal class HistoryEntry(
    val pumpSeconds: Long,
    var type: Int,
    var value1: Int,
    var value2: Int,
    var value3: Int,
    val sequence: Long
) : Serializable

internal enum class BolusKind { STANDARD, SQUARE, COMBINATION }

/** Amounts in centi-units, times on the phone clock. */
internal class RunningBolus(
    val sequence: Long,
    val kind: BolusKind,
    val total: Int,
    val immediate: Int,
    val minutes: Int,
    val startedAt: Long,
    val msPerUnit: Long,
    val notifies: Boolean
) : Serializable {

    private val extended: Int get() = total - immediate

    val immediateEndsAt: Long get() = startedAt + immediate * msPerUnit / CENTI

    val endsAt: Long get() = maxOf(immediateEndsAt, startedAt + minutes * MS_PER_MINUTE)

    fun immediateGiven(at: Long): Int = min(immediate.toLong(), (at - startedAt).coerceAtLeast(0) * CENTI / msPerUnit).toInt()

    fun extendedGiven(at: Long): Int =
        if (minutes == 0) 0 else min(extended.toLong(), extended * (at - startedAt).coerceAtLeast(0) / (minutes * MS_PER_MINUTE)).toInt()

    fun given(at: Long): Int = immediateGiven(at) + extendedGiven(at)

    fun elapsedMinutes(at: Long): Int = min(minutes.toLong(), (at - startedAt).coerceAtLeast(0) / MS_PER_MINUTE).toInt()
}

internal class TempBasal(val sequence: Long, val percent: Int, val minutes: Int, val startedAt: Long) : Serializable {

    val endsAt: Long get() = startedAt + minutes * MS_PER_MINUTE

    fun elapsedMinutes(at: Long): Int = min(minutes.toLong(), (at - startedAt).coerceAtLeast(0) / MS_PER_MINUTE).toInt()
}

/** Everything the pump holds, and the phone's bond with it. Saved whole by [YpsoPumpEmulator.saveState]. */
internal class PumpData(
    val serial: String,
    val address: String,
    var key: ByteArray,
    var keyAccepted: Boolean,
    var bonded: Boolean,
    var rebootCounter: Long,
    var readCounter: Long,
    var writeCounter: Long,
    var mode: PumpMode,
    /** Centi-units; null when the pump does not know its level. */
    var reservoir: Double?,
    var batteryBars: Int,
    val programA: IntArray,
    val programB: IntArray,
    var activeProgram: BasalProgram,
    /** The pump's wall clock in ms since 2000-01-01 at [phoneAtAnchor]; it runs at the phone clock's rate. */
    var pumpAtAnchor: Long,
    var phoneAtAnchor: Long,
    var pumpDay: Long,
    val history: ArrayList<HistoryEntry>,
    var nextSequence: Long,
    var eventIndex: Int,
    var settingSelector: Long,
    var alarmIndex: Int,
    var systemHistoryIndex: Int,
    var fast: RunningBolus?,
    var slow: RunningBolus?,
    var tempBasal: TempBasal?,
    /** Until this time system status shows [statusTempBasal] instead of [tempBasal]. */
    var statusLagUntil: Long,
    var statusTempBasal: TempBasal?,
    var settledAt: Long,
    var notificationCounter: Int,
    val delivered: ArrayList<Double>,
    var commands: Int,
    val extendedRead: ArrayList<ByteArray>,
    var speed: EmulatorSpeed
) : Serializable {

    fun program(program: BasalProgram): IntArray = if (program == BasalProgram.A) programA else programB
}

internal const val CENTI = 100L
internal const val MS_PER_MINUTE = 60_000L
