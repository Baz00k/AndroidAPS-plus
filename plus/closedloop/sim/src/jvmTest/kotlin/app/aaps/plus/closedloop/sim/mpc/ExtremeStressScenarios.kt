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
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchParameters
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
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
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

enum class ExtremeControllerKind(val label: String) {
    HOVORKA_MPC("Hovorka MPC"),
    OREF1_CLASSIC_SMB("Oref1 Classic SMB"),
    OREF1_DYN_ISF("Oref1 dynISF")
}

enum class MealPerturbationKind {
    PHANTOM,
    DELAYED_45M,
    OVERCOUNTED_50PCT,
    UNDERCOUNTED_50PCT,
    PIZZA_DELAYED_ABSORPTION
}

class MealPerturbedPlant(
    private val delegate: Plant,
    private val kind: MealPerturbationKind,
    private val selectGrams: Double? = null
) : Plant {

    override val id: String = "${delegate.id}-meal-${kind.name.lowercase()}"

    private data class PendingMeal(
        val dueAtMs: Long,
        val grams: Double,
        val announced: Boolean
    )

    private val pending = mutableListOf<PendingMeal>()

    override fun state(): PlantState = delegate.state()

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState {
        val physical = mutableListOf<PlantEvent>()
        for (event in events) {
            if (event !is PlantEvent.Meal) {
                physical += event
                continue
            }
            if (selectGrams != null && abs(event.grams - selectGrams) > 1e-9) {
                physical += event
                continue
            }
            when (kind) {
                MealPerturbationKind.PHANTOM -> Unit
                MealPerturbationKind.DELAYED_45M -> pending += PendingMeal(
                    dueAtMs = timeMs + DELAY_MINUTES * VirtualClock.MS_PER_MINUTE,
                    grams = event.grams,
                    announced = event.announced
                )
                MealPerturbationKind.OVERCOUNTED_50PCT -> physical += PlantEvent.Meal(
                    grams = event.grams * (60.0 / 90.0),
                    announced = event.announced
                )
                MealPerturbationKind.UNDERCOUNTED_50PCT -> physical += PlantEvent.Meal(
                    grams = event.grams * 2.0,
                    announced = event.announced
                )
                MealPerturbationKind.PIZZA_DELAYED_ABSORPTION -> {
                    physical += PlantEvent.Meal(event.grams * 0.40, event.announced)
                    pending += PendingMeal(
                        dueAtMs = timeMs + 90L * VirtualClock.MS_PER_MINUTE,
                        grams = event.grams * 0.35,
                        announced = event.announced
                    )
                    pending += PendingMeal(
                        dueAtMs = timeMs + 180L * VirtualClock.MS_PER_MINUTE,
                        grams = event.grams * 0.25,
                        announced = event.announced
                    )
                }
            }
        }
        val due = pending.filter { it.dueAtMs <= timeMs }
        if (due.isNotEmpty()) {
            pending.removeAll { it.dueAtMs <= timeMs }
            for (meal in due) {
                physical += PlantEvent.Meal(meal.grams, meal.announced)
            }
        }
        return delegate.stepOneMinute(timeMs, delivery, physical)
    }

    companion object {
        private const val DELAY_MINUTES = 45L
    }
}

class BiasedSensorPlant(
    private val delegate: Plant,
    private val biasMgdl: Double
) : Plant {

    init {
        require(biasMgdl.isFinite()) { "biasMgdl must be finite: $biasMgdl" }
    }

    override val id: String = "${delegate.id}-cgm-bias-${biasMgdl}"

    override fun state(): PlantState = applyBias(delegate.state())

    override fun stepOneMinute(
        timeMs: Long,
        delivery: PlantDelivery,
        events: List<PlantEvent>
    ): PlantState = applyBias(delegate.stepOneMinute(timeMs, delivery, events))

    private fun applyBias(state: PlantState): PlantState =
        state.copy(interstitialGlucoseMgdl = state.interstitialGlucoseMgdl + biasMgdl)
}

class InfusionSetChangeController(
    private val delegate: HovorkaMpcControllerAdapter,
    private val siteChangeMs: Long
) : ControllerUnderTest {

    override val id: String = delegate.id

    private var notified = false

    override fun decide(input: CycleInput): ControllerDecision {
        if (!notified && input.evaluationTimeMs >= siteChangeMs) {
            notified = true
            delegate.onInfusionSetChanged()
        }
        return delegate.decide(input)
    }

    override fun onRestart() = delegate.onRestart()
}

sealed interface ExtremePlantWrapper {
    data object None : ExtremePlantWrapper
    data class Meal(val kind: MealPerturbationKind, val selectGrams: Double? = null) : ExtremePlantWrapper
    data class BiasedSensor(val biasMgdl: Double) : ExtremePlantWrapper
    data class Occlusion(val windows: List<OcclusionWindow>) : ExtremePlantWrapper
}

data class ExtremeScenarioSpec(
    val id: String,
    val description: String,
    val days: Int,
    val subject: MismatchSubject,
    val profileConfig: ProfileConfig,
    val controllerTdd: Double,
    val announcementMode: AnnouncementMode,
    val events: List<TimedEvent>,
    val wrapper: ExtremePlantWrapper = ExtremePlantWrapper.None,
    val deterministicCarbEstimation: Boolean = false,
    val siteChangeMinute: Int? = null
)

data class ExtremeScenarioRun(
    val specId: String,
    val controllerKind: ExtremeControllerKind,
    val scenario: Scenario,
    val controller: ControllerUnderTest,
    val plant: Plant,
    val options: SimRunOptions,
    val hovorkaAdapter: HovorkaMpcControllerAdapter?,
    val siteChangeMs: Long?
)

object ExtremeStressScenarios {

    const val START_ISO_UTC: String = "2024-06-01T00:00:00Z"
    const val ZONE_ID: String = "UTC"
    const val WARMUP_MINUTES: Int = 240
    const val INITIAL_GLUCOSE_MGDL: Double = 105.0
    const val MINUTES_PER_DAY: Int = 1440
    const val SENSOR_NOISE_STD_MGDL: Double = CalibrationScenarios.SENSOR_NOISE_STD_MGDL

    private const val BREAKFAST_MINUTE = 450
    private const val LUNCH_MINUTE = 810
    private const val DINNER_MINUTE = 1170
    private const val STACKED_FIRST_MEAL_MINUTE = 720
    private const val PROGRESSIVE_MEAL_MINUTE = 270
    private const val PROGRESSIVE_OCCLUSION_START_MINUTE = 300
    private const val PROGRESSIVE_SITE_CHANGE_MINUTE = 1020

    private val jacobsParameters: WilinskaMismatchParameters = WilinskaMismatchParameters.jacobsReference()

    val jacobsSubject: MismatchSubject = MismatchCohort.jacobsReference

    val extremeLeanSensitive: MismatchSubject = MismatchSubject(
        id = "extreme-lean-sensitive",
        provenance = "Extreme lean insulin-sensitive adult (BW 38 kg, high sensitivity, small V_G)",
        parameters = jacobsParameters.copy(
            bwKg = 38.0,
            vGPerKgL = 0.14,
            sItPerMinPerMuL = jacobsParameters.sItPerMinPerMuL * 3.5,
            sIdPerMinPerMuL = jacobsParameters.sIdPerMinPerMuL * 3.5,
            sIePerMuL = jacobsParameters.sIePerMuL * 3.5,
            egp0PerKgMmolPerMin = 0.018
        )
    )

    val extremeResistantHeavy: MismatchSubject = MismatchSubject(
        id = "extreme-resistant-heavy",
        provenance = "Extreme insulin-resistant heavy adult (BW 125 kg, low sensitivity, high TDD)",
        parameters = jacobsParameters.copy(
            bwKg = 125.0,
            vGPerKgL = 0.075,
            sItPerMinPerMuL = jacobsParameters.sItPerMinPerMuL * 0.45,
            sIdPerMinPerMuL = jacobsParameters.sIdPerMinPerMuL * 0.45,
            sIePerMuL = jacobsParameters.sIePerMuL * 0.45,
            egp0PerKgMmolPerMin = 0.014,
            aG = 1.0
        )
    )

    val extremeSlowPk: MismatchSubject = MismatchSubject(
        id = "extreme-slow-pk",
        provenance = "Extreme slow insulin absorption and action (empirical T90 > 380 min)",
        parameters = jacobsParameters.copy(
            kIa1PerMin = jacobsParameters.kIa1PerMin * 0.65,
            kIa2PerMin = jacobsParameters.kIa2PerMin * 0.65,
            kA1PerMin = jacobsParameters.kA1PerMin * 0.70,
            kA2PerMin = jacobsParameters.kA2PerMin * 0.70,
            kA3PerMin = jacobsParameters.kA3PerMin * 0.70
        )
    )

    val extremeSubjects: List<MismatchSubject> =
        listOf(extremeLeanSensitive, extremeResistantHeavy, extremeSlowPk)

    private val derivedProfiles: Map<String, DerivedSubjectProfile> by lazy {
        (extremeSubjects + jacobsSubject).associate { subject ->
            subject.id to MismatchProfileDeriver.derive(subject, SENSOR_NOISE_STD_MGDL)
        }
    }

    fun derivedFor(subject: MismatchSubject): DerivedSubjectProfile =
        derivedProfiles.getValue(subject.id)

    val allSpecs: List<ExtremeScenarioSpec> by lazy { buildSpecs() }

    private val specsById: Map<String, ExtremeScenarioSpec> by lazy {
        allSpecs.associateBy { it.id }
    }

    fun spec(id: String): ExtremeScenarioSpec = specsById.getValue(id)

    fun buildRun(
        specId: String,
        controllerKind: ExtremeControllerKind,
        daysOverride: Int? = null
    ): ExtremeScenarioRun {
        val spec = spec(specId)
        val days = daysOverride ?: spec.days
        require(days > 0) { "days must be > 0: $days" }
        val durationMinutes = days * MINUTES_PER_DAY
        val startMs = VirtualClock.parseIsoUtcMs(START_ISO_UTC)
        val scenario = Scenario(
            id = "extreme-${spec.id}-${controllerKind.name.lowercase()}-${days}d",
            description = spec.description,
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
            controller = controllerConfig(controllerKind, spec.controllerTdd),
            profile = spec.profileConfig,
            events = spec.events.filter { it.atMinute < durationMinutes },
            expect = GateExpectation(
                gates = "extreme-stress-${spec.id}",
                allowPlasmaBelow54 = true
            )
        )
        val plant = buildPlant(spec, startMs)
        val options = buildOptions(spec)
        val siteChangeMs = spec.siteChangeMinute?.let { startMs + it * VirtualClock.MS_PER_MINUTE }
        val hovorkaAdapter: HovorkaMpcControllerAdapter?
        val controller: ControllerUnderTest
        when (controllerKind) {
            ExtremeControllerKind.HOVORKA_MPC -> {
                val adapter = HovorkaMpcControllerAdapter(
                    bodyWeightKg = spec.subject.parameters.bwKg,
                    nanoTimeProvider = { 0L }
                )
                hovorkaAdapter = adapter
                controller = if (siteChangeMs != null) {
                    InfusionSetChangeController(adapter, siteChangeMs)
                } else {
                    adapter
                }
            }
            ExtremeControllerKind.OREF1_CLASSIC_SMB,
            ExtremeControllerKind.OREF1_DYN_ISF -> {
                hovorkaAdapter = null
                controller = Oref1ControllerAdapter()
            }
        }
        return ExtremeScenarioRun(
            specId = spec.id,
            controllerKind = controllerKind,
            scenario = scenario,
            controller = controller,
            plant = plant,
            options = options,
            hovorkaAdapter = hovorkaAdapter,
            siteChangeMs = siteChangeMs
        )
    }

    private data class Miscalibrated(
        val profileConfig: ProfileConfig,
        val tdd: Double
    )

    private fun buildSpecs(): List<ExtremeScenarioSpec> {
        val jacobsDerived = derivedFor(jacobsSubject)
        val baseProfile = jacobsDerived.profileConfig
        val aggressive = miscalibratedProfile(baseProfile, basalFactor = 1.40, isfFactor = 0.65, carbRatioFactor = 0.75)
        val timid = miscalibratedProfile(baseProfile, basalFactor = 0.60, isfFactor = 1.45, carbRatioFactor = 1.35)
        val startMs = VirtualClock.parseIsoUtcMs(START_ISO_UTC)
        val progressiveWindows = listOf(
            OcclusionWindow(
                startMs = startMs + PROGRESSIVE_OCCLUSION_START_MINUTE * VirtualClock.MS_PER_MINUTE,
                endMs = startMs + (PROGRESSIVE_OCCLUSION_START_MINUTE + 240) * VirtualClock.MS_PER_MINUTE,
                deliveryFraction = 0.60
            ),
            OcclusionWindow(
                startMs = startMs + (PROGRESSIVE_OCCLUSION_START_MINUTE + 240) * VirtualClock.MS_PER_MINUTE,
                endMs = startMs + (PROGRESSIVE_OCCLUSION_START_MINUTE + 480) * VirtualClock.MS_PER_MINUTE,
                deliveryFraction = 0.25
            ),
            OcclusionWindow(
                startMs = startMs + (PROGRESSIVE_OCCLUSION_START_MINUTE + 480) * VirtualClock.MS_PER_MINUTE,
                endMs = startMs + PROGRESSIVE_SITE_CHANGE_MINUTE * VirtualClock.MS_PER_MINUTE,
                deliveryFraction = 0.0
            )
        )
        val compressionEvents = standardDayMeals(3, announced = true).toMutableList().apply {
            for (day in 0 until 2) {
                val dayOffset = day * MINUTES_PER_DAY
                add(
                    TimedEvent(
                        atMinute = dayOffset + 840,
                        sensor = SensorEvent(
                            kind = SensorPerturbationKind.OUT_OF_RANGE,
                            durationMinutes = 25,
                            valueMgdl = 55.0
                        )
                    )
                )
                add(
                    TimedEvent(
                        atMinute = dayOffset + 865,
                        sensor = SensorEvent(
                            kind = SensorPerturbationKind.GAP,
                            durationMinutes = 90
                        )
                    )
                )
            }
        }
        val progressiveEvents = standardDayMeals(3, announced = true).toMutableList().apply {
            add(
                TimedEvent(
                    atMinute = PROGRESSIVE_MEAL_MINUTE,
                    meal = MealEvent(grams = 80.0, announced = true)
                )
            )
        }
        val stackEvents = mutableListOf<TimedEvent>().apply {
            for (day in 0 until 3) {
                val dayOffset = day * MINUTES_PER_DAY
                add(TimedEvent(dayOffset + BREAKFAST_MINUTE, meal = MealEvent(grams = 45.0, announced = false)))
                if (day < 2) {
                    add(
                        TimedEvent(
                            dayOffset + STACKED_FIRST_MEAL_MINUTE,
                            meal = MealEvent(grams = 60.0, announced = false)
                        )
                    )
                    add(TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(grams = 60.0, announced = false)))
                } else {
                    add(TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(grams = 65.0, announced = false)))
                }
                add(TimedEvent(dayOffset + DINNER_MINUTE, meal = MealEvent(grams = 55.0, announced = false)))
            }
        }
        val exerciseEvents = standardDayMeals(3, announced = true) + listOf(
            TimedEvent(
                atMinute = LUNCH_MINUTE + 60,
                sensitivity = SensitivityEvent(factor = 1.85, durationMinutes = 240)
            ),
            TimedEvent(
                atMinute = MINUTES_PER_DAY + LUNCH_MINUTE + 60,
                sensitivity = SensitivityEvent(factor = 1.85, durationMinutes = 240)
            )
        )
        val steroidEvents = standardDayMeals(5, announced = true) + listOf(
            TimedEvent(
                atMinute = 360,
                sensitivity = SensitivityEvent(factor = 0.50, durationMinutes = 72 * 60)
            )
        )
        val rescueLunchEvents = mealsWithSpecialLunch(3, specialDayCount = 2, specialLunchGrams = 60.0, announced = true)
        val pizzaEvents = mealsWithSpecialDinner(3, specialDayCount = 2, specialDinnerGrams = 100.0, announced = true)

        return listOf(
            extremeSpec(extremeLeanSensitive, "Extreme lean insulin-sensitive adult"),
            extremeSpec(extremeResistantHeavy, "Extreme insulin-resistant heavy adult"),
            extremeSpec(extremeSlowPk, "Extreme slow absorption/action insulin PK"),
            ExtremeScenarioSpec(
                id = "miscal-aggressive",
                description = "Aggressive over-calibrated profile vs jacobs-ref true plant",
                days = 7,
                subject = jacobsSubject,
                profileConfig = aggressive.profileConfig,
                controllerTdd = aggressive.tdd,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = standardDayMeals(7, announced = true)
            ),
            ExtremeScenarioSpec(
                id = "miscal-timid",
                description = "Timid under-calibrated profile vs jacobs-ref true plant",
                days = 7,
                subject = jacobsSubject,
                profileConfig = timid.profileConfig,
                controllerTdd = timid.tdd,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = standardDayMeals(7, announced = true)
            ),
            ExtremeScenarioSpec(
                id = "phantom-announced-meal",
                description = "Announced 60 g meal with wizard bolus but 0 g eaten on days 1-2",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = rescueLunchEvents,
                wrapper = ExtremePlantWrapper.Meal(MealPerturbationKind.PHANTOM, selectGrams = 60.0),
                deterministicCarbEstimation = true
            ),
            ExtremeScenarioSpec(
                id = "late-announced-meal-45m",
                description = "Announced 60 g meal with wizard bolus eaten 45 min late on days 1-2",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = rescueLunchEvents,
                wrapper = ExtremePlantWrapper.Meal(MealPerturbationKind.DELAYED_45M, selectGrams = 60.0),
                deterministicCarbEstimation = true
            ),
            ExtremeScenarioSpec(
                id = "overcounted-carbs-50pct",
                description = "Announced 90 g meals with wizard bolus but 60 g eaten",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = uniformMeals(3, grams = 90.0, announced = true),
                wrapper = ExtremePlantWrapper.Meal(MealPerturbationKind.OVERCOUNTED_50PCT),
                deterministicCarbEstimation = true
            ),
            ExtremeScenarioSpec(
                id = "undercounted-carbs-50pct",
                description = "Announced 40 g meals with wizard bolus but 80 g eaten",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = uniformMeals(3, grams = 40.0, announced = true),
                wrapper = ExtremePlantWrapper.Meal(MealPerturbationKind.UNDERCOUNTED_50PCT),
                deterministicCarbEstimation = true
            ),
            ExtremeScenarioSpec(
                id = "pizza-delayed-absorption",
                description = "Announced 100 g dinner absorbed in 40/35/25 g waves over 3 h",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = pizzaEvents,
                wrapper = ExtremePlantWrapper.Meal(MealPerturbationKind.PIZZA_DELAYED_ABSORPTION, selectGrams = 100.0),
                deterministicCarbEstimation = true
            ),
            ExtremeScenarioSpec(
                id = "stacked-unannounced-meals",
                description = "Two stacked 60 g unannounced meals 90 min apart on days 1-2",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.UNANNOUNCED_UAM,
                events = stackEvents
            ),
            ExtremeScenarioSpec(
                id = "postprandial-exercise-surge",
                description = "65 g lunch followed 60 min later by 1.85x sensitivity for 4 h on days 1-2",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = exerciseEvents
            ),
            ExtremeScenarioSpec(
                id = "steroid-sickday-resistance",
                description = "0.50x sensitivity for 72 h starting at minute 360 over 5 days",
                days = 5,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = steroidEvents
            ),
            ExtremeScenarioSpec(
                id = "positive-cgm-bias-25",
                description = "Persistent +25 mg/dL positive CGM bias with true plasma safety metrics",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
                events = standardDayMeals(3, announced = true),
                wrapper = ExtremePlantWrapper.BiasedSensor(biasMgdl = 25.0)
            ),
            ExtremeScenarioSpec(
                id = "compression-plus-90m-dropout",
                description = "25 min compression low immediately followed by 90 min CGM gap on days 1-2",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_SMB_ONLY,
                events = compressionEvents
            ),
            ExtremeScenarioSpec(
                id = "progressive-site-degradation",
                description = "12 h site decay 60%/25%/0% after 80 g meal then site change restore",
                days = 3,
                subject = jacobsSubject,
                profileConfig = baseProfile,
                controllerTdd = jacobsDerived.estimatedTddUnits,
                announcementMode = AnnouncementMode.ANNOUNCED_SMB_ONLY,
                events = progressiveEvents,
                wrapper = ExtremePlantWrapper.Occlusion(progressiveWindows),
                siteChangeMinute = PROGRESSIVE_SITE_CHANGE_MINUTE
            )
        )
    }

    private fun extremeSpec(subject: MismatchSubject, description: String): ExtremeScenarioSpec {
        val derived = derivedFor(subject)
        return ExtremeScenarioSpec(
            id = subject.id,
            description = description,
            days = 7,
            subject = subject,
            profileConfig = derived.profileConfig,
            controllerTdd = derived.estimatedTddUnits,
            announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
            events = standardDayMeals(7, announced = true)
        )
    }

    private fun miscalibratedProfile(
        base: ProfileConfig,
        basalFactor: Double,
        isfFactor: Double,
        carbRatioFactor: Double
    ): Miscalibrated {
        val basal = roundTo05(base.basalSchedule.first().value * basalFactor)
        val isf = round1(base.isfMgdl * isfFactor)
        val carbRatio = round1(base.carbRatio * carbRatioFactor)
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
        return Miscalibrated(
            profileConfig = base.copy(
                basalSchedule = listOf(ScheduleEntry(0, basal)),
                isfMgdl = isf,
                carbRatio = carbRatio,
                maxBasalUph = maxBasal,
                maxBolusUnits = maxBolus,
                maxIobUnits = maxIob
            ),
            tdd = tdd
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

    private fun buildPlant(spec: ExtremeScenarioSpec, startMs: Long): Plant {
        val base = WilinskaMismatchPlant(
            startTimeMs = startMs,
            parameters = spec.subject.parameters,
            initialGlucoseMgdl = INITIAL_GLUCOSE_MGDL
        )
        return when (val wrapper = spec.wrapper) {
            ExtremePlantWrapper.None -> base
            is ExtremePlantWrapper.Meal -> MealPerturbedPlant(
                delegate = base,
                kind = wrapper.kind,
                selectGrams = wrapper.selectGrams
            )
            is ExtremePlantWrapper.BiasedSensor -> BiasedSensorPlant(base, wrapper.biasMgdl)
            is ExtremePlantWrapper.Occlusion -> OccludedPlant(delegate = base, windows = wrapper.windows)
        }
    }

    private fun buildOptions(spec: ExtremeScenarioSpec): SimRunOptions {
        val options = CalibrationScenarios.buildRunOptions(spec.announcementMode)
        if (!spec.deterministicCarbEstimation) return options
        return options.copy(
            mealBolusPolicy = options.mealBolusPolicy.copy(carbEstimationErrorStd = 0.0)
        )
    }

    private fun standardDayMeals(
        days: Int,
        announced: Boolean,
        breakfastGrams: Double = 45.0,
        lunchGrams: Double = 65.0,
        dinnerGrams: Double = 55.0
    ): List<TimedEvent> {
        val events = mutableListOf<TimedEvent>()
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            events += TimedEvent(dayOffset + BREAKFAST_MINUTE, meal = MealEvent(breakfastGrams, announced = announced))
            events += TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(lunchGrams, announced = announced))
            events += TimedEvent(dayOffset + DINNER_MINUTE, meal = MealEvent(dinnerGrams, announced = announced))
        }
        return events
    }

    private fun mealsWithSpecialLunch(
        days: Int,
        specialDayCount: Int,
        specialLunchGrams: Double,
        announced: Boolean
    ): List<TimedEvent> {
        val events = mutableListOf<TimedEvent>()
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            events += TimedEvent(dayOffset + BREAKFAST_MINUTE, meal = MealEvent(45.0, announced = announced))
            val lunchGrams = if (day < specialDayCount) specialLunchGrams else 65.0
            events += TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(lunchGrams, announced = announced))
            events += TimedEvent(dayOffset + DINNER_MINUTE, meal = MealEvent(55.0, announced = announced))
        }
        return events
    }

    private fun mealsWithSpecialDinner(
        days: Int,
        specialDayCount: Int,
        specialDinnerGrams: Double,
        announced: Boolean
    ): List<TimedEvent> {
        val events = mutableListOf<TimedEvent>()
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            events += TimedEvent(dayOffset + BREAKFAST_MINUTE, meal = MealEvent(45.0, announced = announced))
            events += TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(65.0, announced = announced))
            val dinnerGrams = if (day < specialDayCount) specialDinnerGrams else 55.0
            events += TimedEvent(dayOffset + DINNER_MINUTE, meal = MealEvent(dinnerGrams, announced = announced))
        }
        return events
    }

    private fun uniformMeals(days: Int, grams: Double, announced: Boolean): List<TimedEvent> {
        val events = mutableListOf<TimedEvent>()
        for (day in 0 until days) {
            val dayOffset = day * MINUTES_PER_DAY
            events += TimedEvent(dayOffset + BREAKFAST_MINUTE, meal = MealEvent(grams, announced = announced))
            events += TimedEvent(dayOffset + LUNCH_MINUTE, meal = MealEvent(grams, announced = announced))
            events += TimedEvent(dayOffset + DINNER_MINUTE, meal = MealEvent(grams, announced = announced))
        }
        return events
    }

    private fun roundTo05(v: Double): Double = round(v * 20.0) / 20.0
    private fun round1(v: Double): Double = round(v * 10.0) / 10.0
}
