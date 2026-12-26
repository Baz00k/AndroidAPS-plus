package app.aaps.plus.closedloop.sim.scenario

import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class Scenario(
    val schema: Int = 1,
    val id: String,
    val description: String = "",
    val plant: PlantSpec,
    val seeds: ScenarioSeeds,
    val clock: ClockConfig,
    val controller: ControllerConfig = ControllerConfig(),
    val profile: ProfileConfig,
    val events: List<TimedEvent> = emptyList(),
    val expect: GateExpectation = GateExpectation()
)

@Serializable
data class PlantSpec(
    val id: String,
    val parameters: Map<String, Double> = emptyMap(),
    val trace: List<Double> = emptyList()
)

@Serializable
data class ScenarioSeeds(
    val sensorNoise: Long,
    val mealJitter: Long,
    val deliveryFaults: Long
)

@Serializable
data class ClockConfig(
    val start: String,
    val zone: String,
    val durationMinutes: Int,
    val warmupMinutes: Int = 0,
    val commandDeadlineOffsetMs: Long = 60_000L
)

@Serializable
data class ControllerConfig(
    val algorithm: String = "OpenAPSSMB",
    val dynIsfMode: Boolean = false,
    val microBolusAllowed: Boolean = true,
    val enableSmbAlways: Boolean = false,
    val enableSmbWithCob: Boolean = true,
    val enableSmbAfterCarbs: Boolean = false,
    val enableUam: Boolean = true,
    val skipNeutralTemps: Boolean = false,
    val maxSmbBasalMinutes: Int = 30,
    val maxUamSmbBasalMinutes: Int = 30,
    val smbIntervalMinutes: Int = 3,
    val autosensRatio: Double = 1.0,
    val outUnits: String = "mg/dL",
    val tempBasalFallbackEnabled: Boolean = true,
    val insulinDivisor: Int? = null,
    val tdd: Double = 40.0
)

@Serializable
data class ScheduleEntry(
    val timeAsSeconds: Int,
    val value: Double
)

@Serializable
data class ProfileConfig(
    val basalSchedule: List<ScheduleEntry>,
    val isfMgdl: Double,
    val carbRatio: Double,
    val targetMinMgdl: Double,
    val targetMaxMgdl: Double,
    val diaHours: Double = 5.0,
    val peakMinutes: Int = 75,
    val maxBasalUph: Double = 4.0,
    val maxDailyBasalUph: Double? = null,
    val maxIobUnits: Double = 7.0,
    val maxBolusUnits: Double = 5.0,
    val maxDailySafetyMultiplier: Double = 3.0,
    val currentBasalSafetyMultiplier: Double = 4.0,
    val basalStepUph: Double = 0.05,
    val bolusStepUnits: Double = 0.05,
    val sensorNoiseStdMgdl: Double = 0.0,
    val sensorFloorMgdl: Double = 39.0,
    val sensorCeilingMgdl: Double = 600.0
) {

    fun resolvedMaxDailyBasalUph(): Double =
        maxDailyBasalUph ?: basalSchedule.maxOfOrNull { it.value } ?: 0.0
}

@Serializable
data class TimedEvent(
    val atMinute: Int,
    val meal: MealEvent? = null,
    val sensitivity: SensitivityEvent? = null,
    val sensor: SensorEvent? = null,
    val delivery: DeliveryFaultEvent? = null,
    val restart: RestartEvent? = null
)

@Serializable
data class MealEvent(
    val grams: Double,
    val announced: Boolean = true,
    val jitterMaxMinutes: Int = 0
)

@Serializable
data class SensitivityEvent(
    val factor: Double,
    val durationMinutes: Int
)

@Serializable
enum class SensorPerturbationKind {
    GAP,
    STALE,
    FLAT,
    OUT_OF_RANGE,
    FUTURE_DATED,
    OUT_OF_ORDER
}

@Serializable
data class SensorEvent(
    val kind: SensorPerturbationKind,
    val durationMinutes: Int = 5,
    val valueMgdl: Double? = null,
    val timestampOffsetMinutes: Int = 0,
    val noiseLevel: Double = 0.0
)

@Serializable
enum class DeliveryFaultKind {
    LOSE_COMMAND,
    LOSE_ANSWER,
    STOP_NEXT_BOLUS_AT,
    BREAK_LINK,
    SET_OUT_OF_RANGE,
    BOLUS_ON_PUMP,
    RAISE_ALARM,
    SHIFT_PUMP_CLOCK,
    QUEUE_REJECT,
    SKIP_COMMAND,
    NOOP_TBR_SUCCESS,
    FAIL_COMMAND,
    RECONCILE_HISTORY
}

@Serializable
data class DeliveryFaultEvent(
    val fault: DeliveryFaultKind,
    val command: EmulatedCommand? = null,
    val alarm: EmulatedAlarm? = null,
    val units: Double? = null,
    val outOfRange: Boolean? = null,
    val offsetMs: Long? = null,
    val count: Int = 1
)

@Serializable
data class RestartEvent(
    val reconcileAfterRestart: Boolean = false
)

@Serializable
data class GateExpectation(
    val gates: String = "stage0-default",
    val minTirPct: Double? = null,
    val maxTbr70Pct: Double? = null,
    val maxTbr54Pct: Double? = null,
    val allowPlasmaBelow54: Boolean = false
)

object ScenarioJson {

    val json: Json = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = false
    }

    fun decode(text: String): Scenario = json.decodeFromString(Scenario.serializer(), text)

    fun encode(scenario: Scenario): String = json.encodeToString(Scenario.serializer(), scenario)
}
