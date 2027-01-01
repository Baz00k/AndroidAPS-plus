package app.aaps.plus.closedloop.sim.mpc

import app.aaps.core.interfaces.utils.HardLimits
import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.oref.Oref1ControllerAdapter
import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantState
import app.aaps.plus.closedloop.sim.plant.mismatch.DerivedSubjectProfile
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchCohort
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchProfileDeriver
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchSubject
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.SimRunOptions
import app.aaps.plus.closedloop.sim.scenario.ClockConfig
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.GateExpectation
import app.aaps.plus.closedloop.sim.scenario.MealEvent
import app.aaps.plus.closedloop.sim.scenario.PlantSpec
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScheduleEntry
import app.aaps.plus.closedloop.sim.scenario.SensitivityEvent
import app.aaps.plus.closedloop.sim.scenario.SensorEvent
import app.aaps.plus.closedloop.sim.scenario.SensorPerturbationKind
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.round
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

data class ChaosMealWave(
    val minute: Int,
    val grams: Double
)

data class ChaosMainMeal(
    val day: Int,
    val slot: Int,
    val physicalMinute: Int,
    val totalGrams: Double,
    val slowWave: Boolean,
    val announceMinute: Int,
    val announcedGrams: Double
)

data class ChaosMealSchedule(
    val subjectId: String,
    val mainMeals: List<ChaosMainMeal>,
    val physicalWaves: List<ChaosMealWave>
)

data class ChaosSubjectProfile(
    val subject: MismatchSubject,
    val baseDerived: DerivedSubjectProfile,
    val profileConfig: ProfileConfig,
    val tdd: Double,
    val basalFactor: Double,
    val isfFactor: Double,
    val carbRatioFactor: Double
)

data class RealisticChaosRun(
    val subjectId: String,
    val controllerKind: ExtremeControllerKind,
    val announcementMode: AnnouncementMode,
    val scenario: Scenario,
    val controller: ControllerUnderTest,
    val plant: RealisticChaosPlant,
    val options: SimRunOptions,
    val hovorkaAdapter: HovorkaMpcControllerAdapter?
)

/**
 * Test-only plant wrapper combining true plasma ground truth with deterministic autocorrelated CGM
 * error, slow baseline drift, and a fixed physical meal schedule independent of user announcements.
 */
class RealisticChaosPlant(
    private val delegate: Plant,
    private val startTimeMs: Long,
    private val durationMinutes: Int,
    val noiseSeed: Long,
    physicalMeals: List<ChaosMealWave>,
    private val relativeNoiseStd: Double = DEFAULT_RELATIVE_NOISE_STD,
    private val driftAmplitudeMgdl: Double = DEFAULT_DRIFT_AMPLITUDE_MGDL,
    private val phiPerFiveMinutes: Double = DEFAULT_PHI_PER_FIVE_MINUTES
) : Plant {

    override val id: String = "${delegate.id}-realistic-chaos"

    private val wavesByMinute: Map<Int, List<Double>> = physicalMeals
        .filter { it.minute >= 0 && it.minute < durationMinutes && it.grams > 0.0 }
        .groupBy { it.minute }
        .mapValues { entry -> entry.value.map { it.grams } }

    private val relativeError: DoubleArray
    private val driftMgdl: DoubleArray

    init {
        require(durationMinutes > 0) { "durationMinutes must be > 0: $durationMinutes" }
        require(relativeNoiseStd.isFinite() && relativeNoiseStd >= 0.0) {
            "relativeNoiseStd must be finite and >= 0: $relativeNoiseStd"
        }
        require(driftAmplitudeMgdl.isFinite() && driftAmplitudeMgdl >= 0.0) {
            "driftAmplitudeMgdl must be finite and >= 0: $driftAmplitudeMgdl"
        }
        require(phiPerFiveMinutes > 0.0 && phiPerFiveMinutes < 1.0) {
            "phiPerFiveMinutes must be in (0, 1): $phiPerFiveMinutes"
        }

        val rng = Random(noiseSeed)
        val phi = phiPerFiveMinutes.pow(1.0 / 5.0)
        val innovationStd = relativeNoiseStd * sqrt(1.0 - phi * phi)
        relativeError = DoubleArray(durationMinutes + 1)
        var arState = nextStandardNormal(rng) * relativeNoiseStd
        relativeError[0] = arState
        for (minute in 1..durationMinutes) {
            arState = phi * arState + innovationStd * nextStandardNormal(rng)
            relativeError[minute] = arState
        }

        val phase1 = rng.nextDouble() * 2.0 * PI
        val phase2 = rng.nextDouble() * 2.0 * PI
        val period1Minutes = 420.0 + rng.nextDouble() * 180.0
        val period2Minutes = 620.0 + rng.nextDouble() * 180.0
        val amplitude1 = driftAmplitudeMgdl * (0.60 + rng.nextDouble() * 0.12)
        val amplitude2 = driftAmplitudeMgdl * (0.22 + rng.nextDouble() * 0.10)
        driftMgdl = DoubleArray(durationMinutes + 1)
        for (minute in 0..durationMinutes) {
            driftMgdl[minute] =
                amplitude1 * sin(2.0 * PI * minute / period1Minutes + phase1) +
                    amplitude2 * sin(2.0 * PI * minute / period2Minutes + phase2)
        }
    }

    fun relativeErrorAt(minuteIndex: Int): Double = relativeError[minuteIndex.coerceIn(0, durationMinutes)]

    fun driftMgdlAt(minuteIndex: Int): Double = driftMgdl[minuteIndex.coerceIn(0, durationMinutes)]

    override fun state(): PlantState {
        val delegateState = delegate.state()
        val minute = minuteIndexFor(delegateState.timeMs)
        return delegateState.copy(
            interstitialGlucoseMgdl = applySensorError(delegateState.interstitialGlucoseMgdl, minute)
        )
    }

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        val stepMinute = ((timeMs - startTimeMs) / VirtualClock.MS_PER_MINUTE).toInt() - 1
        val waveGrams = wavesByMinute[stepMinute].orEmpty()
        val physicalEvents = ArrayList<PlantEvent>(events.size + waveGrams.size)
        for (event in events) {
            if (event !is PlantEvent.Meal) physicalEvents += event
        }
        for (grams in waveGrams) {
            physicalEvents += PlantEvent.Meal(grams = grams, announced = true)
        }
        val stepped = delegate.stepOneMinute(timeMs, delivery, physicalEvents)
        val minute = minuteIndexFor(stepped.timeMs)
        return stepped.copy(
            interstitialGlucoseMgdl = applySensorError(stepped.interstitialGlucoseMgdl, minute)
        )
    }

    private fun minuteIndexFor(timeMs: Long): Int =
        ((timeMs - startTimeMs) / VirtualClock.MS_PER_MINUTE).toInt().coerceIn(0, durationMinutes)

    private fun applySensorError(interstitialMgdl: Double, minuteIndex: Int): Double {
        val noisy = interstitialMgdl * (1.0 + relativeError[minuteIndex]) + driftMgdl[minuteIndex]
        return noisy.coerceAtLeast(MIN_INTERSTITIAL_MGDL)
    }

    companion object {
        const val DEFAULT_RELATIVE_NOISE_STD: Double = 0.08
        const val DEFAULT_DRIFT_AMPLITUDE_MGDL: Double = 7.5
        const val DEFAULT_PHI_PER_FIVE_MINUTES: Double = 0.85
        const val MIN_INTERSTITIAL_MGDL: Double = 39.0
    }
}

object RealisticChaosScenarios {

    const val START_ISO_UTC: String = "2024-06-01T00:00:00Z"
    const val ZONE_ID: String = "UTC"
    const val WARMUP_MINUTES: Int = 240
    const val INITIAL_GLUCOSE_MGDL: Double = 105.0
    const val MINUTES_PER_DAY: Int = 1440
    const val DEFAULT_DAYS: Int = 14
    const val SENSOR_NOISE_STD_MGDL: Double = 2.0

    private const val COMPRESSION_LOW_MGDL: Double = 55.0
    private const val DAWN_START_MINUTE: Int = 240
    private const val DAWN_DURATION_MINUTES: Int = 300
    private const val DAWN_FACTOR: Double = 0.78
    private const val EVENING_START_MINUTE: Int = 900
    private const val EVENING_DURATION_MINUTES: Int = 240
    private const val EVENING_FACTOR: Double = 1.18
    private const val ILLNESS_FACTOR: Double = 0.70
    private const val ILLNESS_DURATION_MINUTES: Int = 2160
    private const val EXERCISE_FACTOR: Double = 1.55
    private const val EXERCISE_DURATION_MINUTES: Int = 150
    private const val BASAL_FACTOR_MIN: Double = 0.85
    private const val BASAL_FACTOR_MAX: Double = 1.15

    private val cohortSubjectIds: List<String> = listOf(
        "jacobs-ref",
        "adult-01",
        "adult-03",
        "adult-05",
        "adult-08",
        "adult-10"
    )

    private val illnessStartMinutes: List<Int> = listOf(
        2 * MINUTES_PER_DAY + 360,
        8 * MINUTES_PER_DAY + 1080
    )

    private val exerciseStartMinutes: List<Int> = listOf(0, 4, 7, 11).map { day ->
        day * MINUTES_PER_DAY + 960
    }

    private data class SensorScript(
        val minute: Int,
        val event: SensorEvent
    )

    private val sensorScripts: List<SensorScript> = listOf(
        SensorScript(
            minute = 1 * MINUTES_PER_DAY + 840,
            event = SensorEvent(kind = SensorPerturbationKind.GAP, durationMinutes = 25)
        ),
        SensorScript(
            minute = 3 * MINUTES_PER_DAY + 180,
            event = SensorEvent(
                kind = SensorPerturbationKind.OUT_OF_RANGE,
                durationMinutes = 15,
                valueMgdl = COMPRESSION_LOW_MGDL
            )
        ),
        SensorScript(
            minute = 7 * MINUTES_PER_DAY + 600,
            event = SensorEvent(kind = SensorPerturbationKind.GAP, durationMinutes = 25)
        ),
        SensorScript(
            minute = 11 * MINUTES_PER_DAY + 180,
            event = SensorEvent(
                kind = SensorPerturbationKind.OUT_OF_RANGE,
                durationMinutes = 15,
                valueMgdl = COMPRESSION_LOW_MGDL
            )
        )
    )

    val subjects: List<MismatchSubject> by lazy {
        val cohortById = MismatchCohort.allSubjects.associateBy { it.id }
        cohortSubjectIds.map { id -> cohortById.getValue(id) } + ExtremeStressScenarios.extremeSubjects
    }

    private val baseDerivedProfiles: Map<String, DerivedSubjectProfile> by lazy {
        subjects.associate { subject ->
            subject.id to MismatchProfileDeriver.derive(subject, sensorNoiseStdMgdl = 0.0)
        }
    }

    val profiles: Map<String, ChaosSubjectProfile> by lazy {
        subjects.associate { subject ->
            subject.id to buildProfile(subject, baseDerivedProfiles.getValue(subject.id))
        }
    }

    private val schedules: Map<String, ChaosMealSchedule> by lazy {
        subjects.associate { subject ->
            subject.id to generateSchedule(subject.id, DEFAULT_DAYS)
        }
    }

    fun profile(subjectId: String): ChaosSubjectProfile = profiles.getValue(subjectId)

    fun schedule(subjectId: String): ChaosMealSchedule = schedules.getValue(subjectId)

    fun cgmNoiseSeed(subjectId: String): Long = stableSeed(subjectId, "cgm-ar1")

    fun buildRun(
        subjectId: String,
        controllerKind: ExtremeControllerKind,
        announcementMode: AnnouncementMode,
        daysOverride: Int? = null
    ): RealisticChaosRun {
        val days = daysOverride ?: DEFAULT_DAYS
        require(days > 0) { "days must be > 0: $days" }
        val durationMinutes = days * MINUTES_PER_DAY
        val profile = profiles.getValue(subjectId)
        val schedule = schedules.getValue(subjectId)
        val startMs = VirtualClock.parseIsoUtcMs(START_ISO_UTC)
        val controller = controllerConfig(controllerKind, profile.tdd)
        val scenario = Scenario(
            id = "chaos-${profile.subject.id}-${controllerKind.name.lowercase()}-${announcementMode.name.lowercase()}-${days}d",
            description = "Realistic compound messy-life chaos (${controllerKind.label}, ${announcementMode.label}, ${days}d)",
            plant = PlantSpec(
                id = WilinskaMismatchPlant.ID,
                parameters = mapOf("initialGlucoseMgdl" to INITIAL_GLUCOSE_MGDL)
            ),
            seeds = CalibrationScenarios.PRECOMMITTED_SEEDS,
            clock = ClockConfig(
                start = START_ISO_UTC,
                zone = ZONE_ID,
                durationMinutes = durationMinutes,
                warmupMinutes = WARMUP_MINUTES
            ),
            controller = controller,
            profile = profile.profileConfig,
            events = buildEvents(schedule, announcementMode, durationMinutes),
            expect = GateExpectation(
                gates = "realistic-chaos-${profile.subject.id}",
                allowPlasmaBelow54 = true
            )
        )
        val plant = buildPlant(profile, schedule, startMs, durationMinutes)
        val options = buildOptions(announcementMode)
        val hovorkaAdapter: HovorkaMpcControllerAdapter?
        val controllerUnderTest: ControllerUnderTest
        when (controllerKind) {
            ExtremeControllerKind.HOVORKA_MPC -> {
                val adapter = HovorkaMpcControllerAdapter(
                    bodyWeightKg = profile.subject.parameters.bwKg,
                    nanoTimeProvider = { 0L }
                )
                hovorkaAdapter = adapter
                controllerUnderTest = adapter
            }
            ExtremeControllerKind.OREF1_CLASSIC_SMB,
            ExtremeControllerKind.OREF1_DYN_ISF -> {
                hovorkaAdapter = null
                controllerUnderTest = Oref1ControllerAdapter()
            }
        }
        return RealisticChaosRun(
            subjectId = profile.subject.id,
            controllerKind = controllerKind,
            announcementMode = announcementMode,
            scenario = scenario,
            controller = controllerUnderTest,
            plant = plant,
            options = options,
            hovorkaAdapter = hovorkaAdapter
        )
    }

    private fun buildProfile(
        subject: MismatchSubject,
        baseDerived: DerivedSubjectProfile
    ): ChaosSubjectProfile {
        val base = baseDerived.profileConfig
        val rng = Random(stableSeed(subject.id, "profile-calibration"))
        val basalFactor = BASAL_FACTOR_MIN + (BASAL_FACTOR_MAX - BASAL_FACTOR_MIN) * rng.nextDouble()
        val isfFactor = BASAL_FACTOR_MIN + (BASAL_FACTOR_MAX - BASAL_FACTOR_MIN) * rng.nextDouble()
        val carbRatioFactor = BASAL_FACTOR_MIN + (BASAL_FACTOR_MAX - BASAL_FACTOR_MIN) * rng.nextDouble()
        val basal = roundTo05(base.basalSchedule.first().value * basalFactor)
        val isfLimits = HardLimits.LIMIT_ISF
        val icLimits = HardLimits.LIMIT_IC.getValue(HardLimits.AgeType.ADULT)
        val isf = round1(base.isfMgdl * isfFactor).coerceIn(isfLimits.start, isfLimits.endInclusive)
        val carbRatio = round1(base.carbRatio * carbRatioFactor).coerceIn(icLimits.start, icLimits.endInclusive)
        val tdd = round1(24.0 * basal + 180.0 / carbRatio)
        val maxBasal = min(
            HardLimits.MAX_BASAL.getValue(HardLimits.AgeType.ADULT),
            max(3.0, roundTo05(4.0 * basal))
        )
        val maxBolus = min(
            HardLimits.MAX_BOLUS.getValue(HardLimits.AgeType.ADULT),
            max(8.0, roundTo05(120.0 / carbRatio))
        )
        val maxIob = min(
            HardLimits.MAX_IOB_SMB.getValue(HardLimits.AgeType.ADULT),
            max(7.0, roundTo05(0.35 * tdd))
        )
        val profileConfig = base.copy(
            basalSchedule = listOf(ScheduleEntry(0, basal)),
            isfMgdl = isf,
            carbRatio = carbRatio,
            maxBasalUph = maxBasal,
            maxBolusUnits = maxBolus,
            maxIobUnits = maxIob,
            sensorNoiseStdMgdl = SENSOR_NOISE_STD_MGDL
        )
        return ChaosSubjectProfile(
            subject = subject,
            baseDerived = baseDerived,
            profileConfig = profileConfig,
            tdd = tdd,
            basalFactor = basalFactor,
            isfFactor = isfFactor,
            carbRatioFactor = carbRatioFactor
        )
    }

    private fun generateSchedule(subjectId: String, days: Int): ChaosMealSchedule {
        val rng = Random(stableSeed(subjectId, "meals"))
        val mainMeals = mutableListOf<ChaosMainMeal>()
        val waves = mutableListOf<ChaosMealWave>()
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            val breakfastMinute = dayOffset + 420 + rng.nextInt(0, 61)
            val lunchMinute = dayOffset + 720 + rng.nextInt(0, 61)
            val dinnerMinute = dayOffset + 1080 + rng.nextInt(0, 61)
            val snackMinute = if (rng.nextBoolean()) {
                dayOffset + 900 + rng.nextInt(0, 121)
            } else {
                dayOffset + 1230 + rng.nextInt(0, 91)
            }

            var breakfast = round(45.0 + rng.nextDouble() * 20.0)
            var lunch = round(55.0 + rng.nextDouble() * 30.0)
            var dinner = round(60.0 + rng.nextDouble() * 30.0)
            var snack = round(20.0 + rng.nextDouble() * 15.0)
            var total = breakfast + lunch + dinner + snack
            if (total > 240.0) {
                var excess = total - 240.0
                val cutDinner = min(excess, dinner - 60.0)
                dinner -= cutDinner
                excess -= cutDinner
                val cutLunch = min(excess, lunch - 55.0)
                lunch -= cutLunch
                excess -= cutLunch
                val cutBreakfast = min(excess, breakfast - 45.0)
                breakfast -= cutBreakfast
                excess -= cutBreakfast
                val cutSnack = min(excess, snack - 20.0)
                snack -= cutSnack
                total = breakfast + lunch + dinner + snack
            }
            if (total < 180.0) {
                var deficit = 180.0 - total
                val addDinner = min(deficit, 90.0 - dinner)
                dinner += addDinner
                deficit -= addDinner
                val addLunch = min(deficit, 85.0 - lunch)
                lunch += addLunch
                deficit -= addLunch
                val addBreakfast = min(deficit, 65.0 - breakfast)
                breakfast += addBreakfast
                deficit -= addBreakfast
                val addSnack = min(deficit, 35.0 - snack)
                snack += addSnack
                total = breakfast + lunch + dinner + snack
            }
            check(total in 180.0..240.0) {
                "Daily physical carbs out of range for $subjectId day $day: $total"
            }

            val mealSpecs = listOf(
                Triple(0, breakfastMinute, breakfast),
                Triple(1, lunchMinute, lunch),
                Triple(2, dinnerMinute, dinner)
            )
            for ((slot, physicalMinute, grams) in mealSpecs) {
                val isFast = rng.nextDouble() < 0.55
                val split = if (isFast) {
                    listOf(0 to grams)
                } else if (rng.nextBoolean()) {
                    listOf(0 to grams * 0.45, 60 to grams * 0.35, 120 to grams * 0.20)
                } else {
                    listOf(0 to grams * 0.40, 75 to grams * 0.35, 150 to grams * 0.25)
                }
                for ((offsetMinutes, waveGrams) in split) {
                    waves += ChaosMealWave(
                        minute = physicalMinute + offsetMinutes,
                        grams = round1(waveGrams)
                    )
                }
                val carbErrorFactor = 0.70 + rng.nextDouble() * 0.60
                val announcedGrams = round1(grams * carbErrorFactor)
                val timingError = rng.nextInt(-10, 26)
                mainMeals += ChaosMainMeal(
                    day = day,
                    slot = slot,
                    physicalMinute = physicalMinute,
                    totalGrams = grams,
                    slowWave = !isFast,
                    announceMinute = physicalMinute + timingError,
                    announcedGrams = announcedGrams
                )
            }
            waves += ChaosMealWave(minute = snackMinute, grams = snack)
        }
        return ChaosMealSchedule(
            subjectId = subjectId,
            mainMeals = mainMeals,
            physicalWaves = waves
        )
    }

    private fun buildEvents(
        schedule: ChaosMealSchedule,
        announcementMode: AnnouncementMode,
        durationMinutes: Int
    ): List<TimedEvent> {
        val events = mutableListOf<TimedEvent>()
        val days = durationMinutes / MINUTES_PER_DAY
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            events += TimedEvent(
                atMinute = dayOffset + DAWN_START_MINUTE,
                sensitivity = SensitivityEvent(factor = DAWN_FACTOR, durationMinutes = DAWN_DURATION_MINUTES)
            )
            events += TimedEvent(
                atMinute = dayOffset + EVENING_START_MINUTE,
                sensitivity = SensitivityEvent(factor = EVENING_FACTOR, durationMinutes = EVENING_DURATION_MINUTES)
            )
        }
        for (startMinute in illnessStartMinutes) {
            if (startMinute < durationMinutes) {
                events += TimedEvent(
                    atMinute = startMinute,
                    sensitivity = SensitivityEvent(factor = ILLNESS_FACTOR, durationMinutes = ILLNESS_DURATION_MINUTES)
                )
            }
        }
        for (startMinute in exerciseStartMinutes) {
            if (startMinute < durationMinutes) {
                events += TimedEvent(
                    atMinute = startMinute,
                    sensitivity = SensitivityEvent(factor = EXERCISE_FACTOR, durationMinutes = EXERCISE_DURATION_MINUTES)
                )
            }
        }
        for (script in sensorScripts) {
            if (script.minute < durationMinutes) {
                events += TimedEvent(atMinute = script.minute, sensor = script.event)
            }
        }
        if (announcementMode != AnnouncementMode.UNANNOUNCED_UAM) {
            for (meal in schedule.mainMeals) {
                if (meal.announceMinute < durationMinutes) {
                    events += TimedEvent(
                        atMinute = meal.announceMinute,
                        meal = MealEvent(grams = meal.announcedGrams, announced = true)
                    )
                }
            }
        }
        return events.sortedBy { it.atMinute }
    }

    private fun buildPlant(
        profile: ChaosSubjectProfile,
        schedule: ChaosMealSchedule,
        startMs: Long,
        durationMinutes: Int
    ): RealisticChaosPlant {
        val delegate = WilinskaMismatchPlant(
            startTimeMs = startMs,
            parameters = profile.subject.parameters,
            initialGlucoseMgdl = INITIAL_GLUCOSE_MGDL
        )
        val waves = schedule.physicalWaves.filter { it.minute >= 0 && it.minute < durationMinutes }
        return RealisticChaosPlant(
            delegate = delegate,
            startTimeMs = startMs,
            durationMinutes = durationMinutes,
            noiseSeed = cgmNoiseSeed(profile.subject.id),
            physicalMeals = waves
        )
    }

    private fun buildOptions(announcementMode: AnnouncementMode): SimRunOptions {
        val base = CalibrationScenarios.buildRunOptions(announcementMode)
        return base.copy(
            mealBolusPolicy = base.mealBolusPolicy.copy(carbEstimationErrorStd = 0.0)
        )
    }

    private fun controllerConfig(kind: ExtremeControllerKind, tdd: Double): ControllerConfig {
        val algorithm = when (kind) {
            ExtremeControllerKind.HOVORKA_MPC -> HovorkaMpcControllerAdapter.ID
            ExtremeControllerKind.OREF1_CLASSIC_SMB -> "OpenAPSSMB"
            ExtremeControllerKind.OREF1_DYN_ISF -> "OpenAPSSMBDynamicISF"
        }
        return ControllerConfig(
            algorithm = algorithm,
            dynIsfMode = kind == ExtremeControllerKind.OREF1_DYN_ISF,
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
            tdd = tdd
        )
    }

    private fun stableSeed(subjectId: String, salt: String): Long {
        var hash = FNV_OFFSET_BASIS
        for (ch in "$salt:$subjectId") {
            hash = (hash xor ch.code.toLong()) * FNV_PRIME
        }
        return hash
    }

    private fun roundTo05(v: Double): Double = round(v * 20.0) / 20.0
    private fun round1(v: Double): Double = round(v * 10.0) / 10.0

    private const val FNV_OFFSET_BASIS: Long = -3750763034362895579L
    private const val FNV_PRIME: Long = 1099511628211L
}

private fun nextStandardNormal(rng: Random): Double {
    val u1 = max(1e-12, rng.nextDouble())
    val u2 = rng.nextDouble()
    return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
}
