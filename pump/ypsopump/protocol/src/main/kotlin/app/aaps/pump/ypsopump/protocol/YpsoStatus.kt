package app.aaps.pump.ypsopump.protocol

enum class PumpMode(val wire: Int) {

    STOPPED(3),
    RUNNING(10)
}

sealed interface Reservoir {

    data class Level(val centiUnits: Long) : Reservoir

    /** Fact S5: one value for no cartridge and for an empty one. */
    data object NoCartridgeOrEmpty : Reservoir
}

data class SystemStatus(
    val mode: PumpMode,
    val reservoir: Reservoir,
    val batteryBars: Int,
    val basalCentiUnitsPerHour: Long,
    val tempBasalPercent: Long,
    val tempBasalMinutesRemaining: Long
)

enum class BolusState(val wire: Int) {

    IDLE(0),
    DELIVERING(1),
    DELIVERING_COMBINATION(3)
}

data class FastBolus(val state: BolusState, val sequence: Long, val injectedCentiUnits: Long, val totalCentiUnits: Long)

data class SlowBolus(
    val state: BolusState,
    val sequence: Long,
    val injectedCentiUnits: Long,
    val totalCentiUnits: Long,
    val immediateInjectedCentiUnits: Long,
    val immediateTotalCentiUnits: Long,
    val minutesElapsed: Long,
    val minutesProgrammed: Long
)

data class BolusStatus(val fast: FastBolus, val slow: SlowBolus)

enum class NotifiedState(val wire: Int) {

    IDLE(0),
    STARTED(1),
    ENDED(4)
}

data class BolusNotification(val fastState: NotifiedState, val fastSequence: Long, val slowState: NotifiedState, val slowSequence: Long)

object YpsoStatus {

    const val SYSTEM_STATUS_SIZE = 20
    const val BOLUS_STATUS_SIZE = 44
    const val NOTIFICATION_SIZE = 13
    private const val NO_CARTRIDGE = 0xFFFFFFFFL

    /** Facts S1, S2, S4, S5 and T2. Takes the opened body: 18 bytes and the checksum. */
    fun decodeSystemStatus(body: ByteArray): YpsoDecoding<SystemStatus> = YpsoChecksum.strip(body, SYSTEM_STATUS_SIZE).then { b ->
        val mode = PumpMode.entries.firstOrNull { it.wire == b.u8(0) }
        val reservoir = b.u32le(1)
        val battery = b.u8(5)
        val percent = b.u32le(10)
        val remaining = b.u32le(14)
        when {
            mode == null                                         -> YpsoDecoding.NotUnderstood("mode ${b.u8(0)}")
            battery !in 0..5                                     -> YpsoDecoding.NotUnderstood("battery $battery bars")
            percent !in YpsoCommands.TEMP_BASAL_PERCENT          -> YpsoDecoding.NotUnderstood("temporary basal $percent %")
            remaining > YpsoCommands.TEMP_BASAL_MINUTES.last     -> YpsoDecoding.NotUnderstood("temporary basal $remaining min remaining")
            else                                                 -> YpsoDecoding.Ok(
                SystemStatus(
                    mode = mode,
                    reservoir = if (reservoir == NO_CARTRIDGE) Reservoir.NoCartridgeOrEmpty else Reservoir.Level(reservoir),
                    batteryBars = battery,
                    basalCentiUnitsPerHour = b.u32le(6),
                    tempBasalPercent = percent,
                    tempBasalMinutesRemaining = remaining
                )
            )
        }
    }

    /** Facts S11, S12 and S14. Takes the opened body: 42 bytes and the checksum. */
    fun decodeBolusStatus(body: ByteArray): YpsoDecoding<BolusStatus> = YpsoChecksum.strip(body, BOLUS_STATUS_SIZE).then { b ->
        val fast = BolusState.entries.firstOrNull { it.wire == b.u8(0) && it != BolusState.DELIVERING_COMBINATION }
        val slow = BolusState.entries.firstOrNull { it.wire == b.u8(13) }
        when {
            fast == null -> YpsoDecoding.NotUnderstood("fast block status ${b.u8(0)}")
            slow == null -> YpsoDecoding.NotUnderstood("slow block status ${b.u8(13)}")
            else         -> YpsoDecoding.Ok(
                BolusStatus(
                    FastBolus(fast, b.u32le(1), b.u32le(5), b.u32le(9)),
                    SlowBolus(slow, b.u32le(14), b.u32le(18), b.u32le(22), b.u32le(26), b.u32le(30), b.u32le(34), b.u32le(38))
                )
            )
        }
    }

    /** Facts N1 to N3 and C5. Takes the notification as received; it is not encrypted. */
    fun decodeBolusNotification(value: ByteArray): YpsoDecoding<BolusNotification> = YpsoChecksum.strip(value, NOTIFICATION_SIZE).then { b ->
        val fast = NotifiedState.entries.firstOrNull { it.wire == b.u8(0) }
        val slow = NotifiedState.entries.firstOrNull { it.wire == b.u8(5) }
        when {
            fast == null -> YpsoDecoding.NotUnderstood("fast block notification status ${b.u8(0)}")
            slow == null -> YpsoDecoding.NotUnderstood("slow block notification status ${b.u8(5)}")
            else         -> YpsoDecoding.Ok(BolusNotification(fast, b.u32le(1), slow, b.u32le(6)))
        }
    }
}
