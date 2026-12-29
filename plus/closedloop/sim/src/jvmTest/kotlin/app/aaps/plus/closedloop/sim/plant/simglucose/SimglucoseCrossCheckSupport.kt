package app.aaps.plus.closedloop.sim.plant.simglucose

import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

internal fun resolveSimglucoseToolsScript(): File {
    val fromProp = System.getProperty("aaps.sim.toolsDir")
    val dir = if (fromProp != null) File(fromProp) else File("tools")
    return File(dir, "simglucose_stdio_plant.py")
}

internal fun simglucoseProfile(meta: SimglucoseMetadata): ProfileConfig {
    val schedBasal = roundTo05(meta.basalUph).coerceAtLeast(0.10)
    val ic = meta.cr ?: 12.0
    val isf = meta.cf ?: 40.0
    val tdd = meta.tdi ?: (24.0 * schedBasal + 180.0 / ic)
    return ProfileConfig(
        basalSchedule = listOf(ScheduleEntry(0, schedBasal)),
        isfMgdl = round(isf * 10.0) / 10.0,
        carbRatio = round(ic * 10.0) / 10.0,
        targetMinMgdl = 100.0,
        targetMaxMgdl = 110.0,
        diaHours = 6.0,
        peakMinutes = 75,
        maxBasalUph = min(10.0, max(3.0, roundTo05(4.0 * schedBasal))),
        maxIobUnits = min(22.0, max(7.0, roundTo05(0.35 * tdd))),
        maxBolusUnits = min(17.0, max(8.0, roundTo05(120.0 / ic))),
        basalStepUph = 0.05,
        bolusStepUnits = 0.05,
        sensorNoiseStdMgdl = CalibrationScenarios.SENSOR_NOISE_STD_MGDL
    )
}

internal fun roundTo05(v: Double): Double = round(v * 20.0) / 20.0
