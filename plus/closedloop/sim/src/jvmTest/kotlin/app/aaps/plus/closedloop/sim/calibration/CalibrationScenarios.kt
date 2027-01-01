package app.aaps.plus.closedloop.sim.calibration

import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.metrics.TraceMetrics
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.mismatch.DerivedSubjectProfile
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchProfileDeriver
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.runner.MealBolusPolicy
import app.aaps.plus.closedloop.sim.runner.MealDataMode
import app.aaps.plus.closedloop.sim.runner.SimRunOptions
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.MealEvent
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScenarioSeeds
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import kotlin.math.floor
import kotlin.math.round
import kotlin.random.Random

enum class AnnouncementMode(val label: String) {
    ANNOUNCED_WIZARD("Announced + Wizard"),
    ANNOUNCED_SMB_ONLY("Announced SMB-only"),
    UNANNOUNCED_UAM("Unannounced UAM")
}

enum class OrefMode(val label: String, val dynIsfMode: Boolean) {
    CLASSIC_SMB("Oref1 Classic SMB", false),
    DYN_ISF("Oref1 dynISF", true)
}

data class SubjectCalibrationResult(
    val subjectId: String,
    val orefMode: OrefMode,
    val announcementMode: AnnouncementMode,
    val derivedProfile: DerivedSubjectProfile,
    val artifact: RunArtifact
)

data class CohortSummaryStats(
    val orefMode: OrefMode,
    val announcementMode: AnnouncementMode,
    val subjectCount: Int,
    val sensorTirMedian: Double,
    val sensorTirQ25: Double,
    val sensorTirQ75: Double,
    val sensorTirWorst: Double,
    val sensorTbr70Median: Double,
    val sensorTbr70Worst: Double,
    val sensorTbr54Worst: Double,
    val plasmaTirMedian: Double,
    val plasmaTirWorst: Double,
    val plasmaTbr70Median: Double,
    val plasmaTbr70Worst: Double,
    val plasmaTbr54Worst: Double,
    val plasmaMinWorstMgdl: Double,
    val sensorMeanMedian: Double,
    val sensorCvMedian: Double,
    val sensorGmiMedian: Double
)

/**
 * Pre-committed calibration scenario builder and runner for Stage 2 (`aapsplus-mismatch-v1` vs
 * in-tree Kotlin Oref1). All seeds, meal distributions, and DST clock boundaries are fixed prior to
 * evaluation.
 */
object CalibrationScenarios {

    const val START_ISO_UTC: String = "2024-03-30T22:00:00Z" // Crosses Europe/Prague spring DST
    const val ZONE_ID: String = "Europe/Prague"
    const val WARMUP_MINUTES: Int = 240 // 4 hours excluded from reported metrics; included in safety gates
    const val SENSOR_NOISE_STD_MGDL: Double = 3.0
    const val CARB_ESTIMATION_ERROR_STD: Double = 0.12

    val PRECOMMITTED_SEEDS: ScenarioSeeds = ScenarioSeeds(
        sensorNoise = 4201L,
        mealJitter = 4202L,
        deliveryFaults = 4203L
    )
    const val MEAL_SIZE_SEED: Long = 4200L
    const val CARB_ESTIMATION_SEED: Long = 4204L

    fun buildMeals(days: Int, announced: Boolean): List<TimedEvent> {
        val rng = Random(MEAL_SIZE_SEED)
        val events = mutableListOf<TimedEvent>()
        for (day in 0 until days) {
            val dayOffset = day * 1440
            // Start is 23:00 CET on day 0 -> breakfast at +510m (~07:30/08:30), lunch +810m, dinner +1170m.
            val breakfastG = round(40.0 + rng.nextDouble() * 15.0)
            val lunchG = round(55.0 + rng.nextDouble() * 20.0)
            val dinnerG = round(55.0 + rng.nextDouble() * 20.0)
            events += TimedEvent(
                atMinute = dayOffset + 510,
                meal = MealEvent(grams = breakfastG, announced = announced, jitterMaxMinutes = 20)
            )
            events += TimedEvent(
                atMinute = dayOffset + 810,
                meal = MealEvent(grams = lunchG, announced = announced, jitterMaxMinutes = 25)
            )
            events += TimedEvent(
                atMinute = dayOffset + 1170,
                meal = MealEvent(grams = dinnerG, announced = announced, jitterMaxMinutes = 25)
            )
        }
        return events
    }

    fun buildScenario(
        subjectIndex: Int,
        derived: DerivedSubjectProfile,
        days: Int,
        orefMode: OrefMode,
        announcementMode: AnnouncementMode
    ): Scenario {
        val announced = announcementMode != AnnouncementMode.UNANNOUNCED_UAM
        val profile = derived.profileConfig.copy(sensorNoiseStdMgdl = SENSOR_NOISE_STD_MGDL)
        val controller = ControllerConfig(
            algorithm = if (orefMode.dynIsfMode) "OpenAPSSMBDynamicISF" else "OpenAPSSMB",
            dynIsfMode = orefMode.dynIsfMode,
            microBolusAllowed = true,
            enableSmbAlways = true,
            enableSmbWithCob = true,
            enableSmbAfterCarbs = false,
            enableUam = true,
            skipNeutralTemps = false,
            maxSmbBasalMinutes = 30,
            maxUamSmbBasalMinutes = 30,
            smbIntervalMinutes = 3,
            autosensRatio = 1.0,
            outUnits = "mg/dL",
            tempBasalFallbackEnabled = true,
            tdd = derived.estimatedTddUnits
        )
        return Scenario(
            id = "cal-${derived.subject.id}-${orefMode.name.lowercase()}-${announcementMode.name.lowercase()}-${days}d",
            description = "Stage 2 pre-committed ${days}d calibration (${orefMode.label}, ${announcementMode.label})",
            plant = PlantSpec(
                id = WilinskaMismatchPlant.ID,
                parameters = mapOf(
                    "subjectIndex" to subjectIndex.toDouble(),
                    "initialGlucoseMgdl" to MismatchProfileDeriver.DEFAULT_TARGET_MID_MGDL
                )
            ),
            seeds = PRECOMMITTED_SEEDS,
            clock = ClockConfig(
                start = START_ISO_UTC,
                zone = ZONE_ID,
                durationMinutes = days * 1440,
                warmupMinutes = WARMUP_MINUTES
            ),
            controller = controller,
            profile = profile,
            events = buildMeals(days, announced),
            expect = GateExpectation(
                gates = "stage2-calibration",
                allowPlasmaBelow54 = true
            )
        )
    }

    fun buildRunOptions(announcementMode: AnnouncementMode): SimRunOptions {
        val mealBolusPolicy = when (announcementMode) {
            AnnouncementMode.ANNOUNCED_WIZARD -> MealBolusPolicy(
                enabled = true,
                carbCoverFraction = 1.0,
                carbEstimationErrorStd = CARB_ESTIMATION_ERROR_STD,
                carbEstimationSeed = CARB_ESTIMATION_SEED,
                includeCorrection = false,
                preBolusMinutes = 0
            )
            AnnouncementMode.ANNOUNCED_SMB_ONLY -> MealBolusPolicy(
                enabled = false,
                carbCoverFraction = 0.0,
                carbEstimationErrorStd = CARB_ESTIMATION_ERROR_STD,
                carbEstimationSeed = CARB_ESTIMATION_SEED
            )
            AnnouncementMode.UNANNOUNCED_UAM -> MealBolusPolicy(enabled = false)
        }
        return SimRunOptions(
            mealDataMode = MealDataMode.AAPS_DEVIATION_BASED,
            min5mCarbImpactMgdl = 8.0,
            maxCarbAbsorptionHours = 6.0,
            initialReservoirUnits = 300.0,
            autoRefillReservoir = true,
            autoRefillThresholdUnits = 40.0,
            autoRefillTargetUnits = 300.0,
            pruneLedgerOlderThanHours = 24,
            mealBolusPolicy = mealBolusPolicy
        )
    }

    fun runSubject(
        subjectIndex: Int,
        days: Int,
        orefMode: OrefMode,
        announcementMode: AnnouncementMode,
        runner: SimRunner = SimRunner()
    ): SubjectCalibrationResult {
        val subject = MismatchCohort.subjectByIndex(subjectIndex)
        val derived = MismatchCohort.derivedProfile(subject.id, sensorNoiseStdMgdl = SENSOR_NOISE_STD_MGDL)
        val scenario = buildScenario(subjectIndex, derived, days, orefMode, announcementMode)
        val options = buildRunOptions(announcementMode)
        val artifact = runner.run(scenario, Oref1ControllerAdapter(), options = options)
        return SubjectCalibrationResult(
            subjectId = subject.id,
            orefMode = orefMode,
            announcementMode = announcementMode,
            derivedProfile = derived,
            artifact = artifact
        )
    }

    fun summarize(
        orefMode: OrefMode,
        announcementMode: AnnouncementMode,
        results: List<SubjectCalibrationResult>
    ): CohortSummaryStats {
        require(results.isNotEmpty())
        val sTirs = results.map { it.artifact.sensorMetrics.tirPct }.sorted()
        val sTbr70 = results.map { it.artifact.sensorMetrics.tbr70Pct }.sorted()
        val sTbr54 = results.map { it.artifact.sensorMetrics.tbr54Pct }.sorted()
        val pTirs = results.map { it.artifact.plasmaMetrics.tirPct }.sorted()
        val pTbr70 = results.map { it.artifact.plasmaMetrics.tbr70Pct }.sorted()
        val pTbr54 = results.map { it.artifact.plasmaMetrics.tbr54Pct }.sorted()
        val pMin = results.map { it.artifact.safetyGates.fullMinPlasmaMgdl }.sorted()
        val sMeans = results.map { it.artifact.sensorMetrics.meanMgdl }.sorted()
        val sCvs = results.map { it.artifact.sensorMetrics.cvPct }.sorted()
        val sGmis = results.map { it.artifact.sensorMetrics.gmiPct }.sorted()
        return CohortSummaryStats(
            orefMode = orefMode,
            announcementMode = announcementMode,
            subjectCount = results.size,
            sensorTirMedian = percentile(sTirs, 50.0),
            sensorTirQ25 = percentile(sTirs, 25.0),
            sensorTirQ75 = percentile(sTirs, 75.0),
            sensorTirWorst = sTirs.first(),
            sensorTbr70Median = percentile(sTbr70, 50.0),
            sensorTbr70Worst = sTbr70.last(),
            sensorTbr54Worst = sTbr54.last(),
            plasmaTirMedian = percentile(pTirs, 50.0),
            plasmaTirWorst = pTirs.first(),
            plasmaTbr70Median = percentile(pTbr70, 50.0),
            plasmaTbr70Worst = pTbr70.last(),
            plasmaTbr54Worst = pTbr54.last(),
            plasmaMinWorstMgdl = pMin.first(),
            sensorMeanMedian = percentile(sMeans, 50.0),
            sensorCvMedian = percentile(sCvs, 50.0),
            sensorGmiMedian = percentile(sGmis, 50.0)
        )
    }

    fun percentile(sorted: List<Double>, p: Double): Double {
        if (sorted.size == 1) return sorted.first()
        val rank = (p / 100.0) * (sorted.size - 1)
        val lo = floor(rank).toInt().coerceIn(0, sorted.lastIndex)
        val hi = (lo + 1).coerceAtMost(sorted.lastIndex)
        val frac = rank - lo
        return sorted[lo] * (1.0 - frac) + sorted[hi] * frac
    }

    fun formatTraceMetricsRow(id: String, s: TraceMetrics, p: TraceMetrics, minFullPlasma: Double): String =
        BenchmarkFormat.row(
            id,
            BenchmarkFormat.f1(s.tirPct),
            BenchmarkFormat.f2(s.tbr70Pct),
            BenchmarkFormat.f2(s.tbr54Pct),
            BenchmarkFormat.f1(s.tar180Pct),
            BenchmarkFormat.f1(s.meanMgdl),
            BenchmarkFormat.f1(s.cvPct),
            BenchmarkFormat.f2(s.gmiPct),
            BenchmarkFormat.f1(p.tirPct),
            BenchmarkFormat.f2(p.tbr70Pct),
            BenchmarkFormat.f2(p.tbr54Pct),
            BenchmarkFormat.f1(minFullPlasma)
        )
}
