package app.aaps.plus.closedloop.sim.plant

import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import kotlin.math.exp

/**
 * Deterministic Stage 0 stub plant for harness verification only (not a physiological model).
 * Models first-order deviation insulin absorption, linear carb absorption, optional drift,
 * and temporary sensitivity shifts over 1-minute steps.
 */
class LinearDriftStubPlant(
    startTimeMs: Long,
    initialGlucoseMgdl: Double = 110.0,
    private val equilibriumBasalUph: Double = 1.0,
    private val isfMgdlPerU: Double = 50.0,
    private val carbRatioGPerU: Double = 10.0,
    private val driftMgdlPerHour: Double = 0.0,
    private val insulinTauMinutes: Double = 60.0,
    private val mealAbsorptionMinutes: Int = 120,
    private val minGlucoseMgdl: Double = 20.0
) : Plant {

    override val id: String = ID

    private var currentTimeMs: Long = startTimeMs
    private var glucoseMgdl: Double = initialGlucoseMgdl
    private var netInsulinPoolUnits: Double = 0.0
    private val pendingCarbs = mutableListOf<CarbTranche>()
    private val activeShifts = mutableListOf<ActiveShift>()

    private data class CarbTranche(
        var remainingGrams: Double,
        val rateGramsPerMinute: Double
    )

    private data class ActiveShift(
        val factor: Double,
        var remainingMinutes: Int
    )

    override fun state(): PlantState = PlantState(
        timeMs = currentTimeMs,
        plasmaGlucoseMgdl = glucoseMgdl,
        sensitivityFactor = currentSensitivityFactor(),
        activeCarbGrams = pendingCarbs.sumOf { it.remainingGrams }
    )

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        for (event in events) {
            when (event) {
                is PlantEvent.Meal -> {
                    if (event.grams > 0.0) {
                        val dur = mealAbsorptionMinutes.coerceAtLeast(1)
                        pendingCarbs += CarbTranche(
                            remainingGrams = event.grams,
                            rateGramsPerMinute = event.grams / dur.toDouble()
                        )
                    }
                }
                is PlantEvent.SensitivityShift -> {
                    if (event.durationMinutes > 0 && event.factor > 0.0) {
                        activeShifts += ActiveShift(event.factor, event.durationMinutes)
                    }
                }
            }
        }

        val sensitivity = currentSensitivityFactor()
        val netBasalUnits = (delivery.basalRateUph - equilibriumBasalUph) / 60.0
        netInsulinPoolUnits += netBasalUnits + delivery.bolusUnits

        val decayFraction = 1.0 - exp(-1.0 / insulinTauMinutes.coerceAtLeast(1.0))
        val absorbedInsulinUnits = netInsulinPoolUnits * decayFraction
        netInsulinPoolUnits -= absorbedInsulinUnits

        var absorbedGrams = 0.0
        val carbIter = pendingCarbs.iterator()
        while (carbIter.hasNext()) {
            val tranche = carbIter.next()
            val step = minOf(tranche.remainingGrams, tranche.rateGramsPerMinute)
            absorbedGrams += step
            tranche.remainingGrams -= step
            if (tranche.remainingGrams <= 1e-9) carbIter.remove()
        }

        val csfMgdlPerGram = isfMgdlPerU / carbRatioGPerU
        val deltaGlucose = (driftMgdlPerHour / 60.0) +
            (absorbedGrams * csfMgdlPerGram) -
            (absorbedInsulinUnits * isfMgdlPerU * sensitivity)

        glucoseMgdl = (glucoseMgdl + deltaGlucose).coerceAtLeast(minGlucoseMgdl)
        currentTimeMs = timeMs

        val shiftIter = activeShifts.iterator()
        while (shiftIter.hasNext()) {
            val shift = shiftIter.next()
            shift.remainingMinutes -= 1
            if (shift.remainingMinutes <= 0) shiftIter.remove()
        }

        return state()
    }

    private fun currentSensitivityFactor(): Double =
        activeShifts.fold(1.0) { acc, shift -> acc * shift.factor }

    companion object {

        const val ID = "stub-linear-v0"
    }
}

/**
 * Deterministic Stage 0 open-loop scripted trace plant that steps through a fixed plasma glucose
 * series (clamping to the last entry once exhausted). Useful for fault and sensor-perturbation tests.
 */
class ScriptedTraceStubPlant(
    startTimeMs: Long,
    private val traceMgdl: List<Double>
) : Plant {

    init {
        require(traceMgdl.isNotEmpty()) { "traceMgdl must not be empty" }
    }

    override val id: String = ID

    private var currentTimeMs: Long = startTimeMs
    private var stepIndex: Int = 0

    override fun state(): PlantState = PlantState(
        timeMs = currentTimeMs,
        plasmaGlucoseMgdl = traceMgdl[stepIndex.coerceAtMost(traceMgdl.lastIndex)]
    )

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        stepIndex += 1
        currentTimeMs = timeMs
        return state()
    }

    companion object {

        const val ID = "stub-scripted-v0"
    }
}

object PlantFactory {

    fun create(spec: PlantSpec, profile: ProfileConfig, startTimeMs: Long): Plant =
        when (spec.id) {
            LinearDriftStubPlant.ID -> {
                val p = spec.parameters
                LinearDriftStubPlant(
                    startTimeMs = startTimeMs,
                    initialGlucoseMgdl = p["initialGlucoseMgdl"] ?: 110.0,
                    equilibriumBasalUph = p["equilibriumBasalUph"]
                        ?: profile.basalSchedule.firstOrNull()?.value
                        ?: 1.0,
                    isfMgdlPerU = p["isfMgdlPerU"] ?: profile.isfMgdl,
                    carbRatioGPerU = p["carbRatioGPerU"] ?: profile.carbRatio,
                    driftMgdlPerHour = p["driftMgdlPerHour"] ?: 0.0,
                    insulinTauMinutes = p["insulinTauMinutes"] ?: 60.0,
                    mealAbsorptionMinutes = (p["mealAbsorptionMinutes"] ?: 120.0).toInt(),
                    minGlucoseMgdl = p["minGlucoseMgdl"] ?: 20.0
                )
            }
            ScriptedTraceStubPlant.ID -> ScriptedTraceStubPlant(
                startTimeMs = startTimeMs,
                traceMgdl = spec.trace
            )
            WilinskaMismatchPlant.ID -> {
                val p = spec.parameters
                val subjectIndex = (p["subjectIndex"] ?: 0.0).toInt()
                val subject = MismatchCohort.subjectByIndex(subjectIndex)
                WilinskaMismatchPlant(
                    startTimeMs = startTimeMs,
                    parameters = subject.parameters,
                    initialGlucoseMgdl = p["initialGlucoseMgdl"] ?: WilinskaMismatchPlant.DEFAULT_INITIAL_GLUCOSE_MGDL,
                    subStepsPerMinute = (p["subStepsPerMinute"] ?: WilinskaMismatchPlant.DEFAULT_SUB_STEPS_PER_MINUTE.toDouble()).toInt()
                )
            }
            else -> throw IllegalArgumentException("Unknown plant id: ${spec.id}")
        }
}
