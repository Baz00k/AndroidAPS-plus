package app.aaps.plus.closedloop.sim.runner

import app.aaps.core.data.model.BS
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.pump.emulator.EmulatedAlarm
import app.aaps.core.interfaces.pump.emulator.EmulatedCommand
import app.aaps.plus.closedloop.sim.artifact.CycleRecord
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.metrics.ConsensusMetrics
import app.aaps.plus.closedloop.sim.plant.Plant
import app.aaps.plus.closedloop.sim.plant.PlantEvent
import app.aaps.plus.closedloop.sim.plant.PlantFactory
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.pump.AppVisibleLedgerSnapshot
import app.aaps.plus.closedloop.sim.pump.CommandOutcome
import app.aaps.plus.closedloop.sim.pump.IobLedgerBuilder
import app.aaps.plus.closedloop.sim.pump.SimPump
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultEvent
import app.aaps.plus.closedloop.sim.scenario.DeliveryFaultKind
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScenarioJson
import app.aaps.plus.closedloop.sim.sensor.SimSensor
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.random.Random

enum class MealDataMode {
    LEGACY_LINEAR_120M,
    AAPS_DEVIATION_BASED
}

data class MealBolusPolicy(
    val enabled: Boolean = false,
    val carbCoverFraction: Double = 1.0,
    val carbEstimationErrorStd: Double = 0.0,
    val carbEstimationSeed: Long = 0L,
    val includeCorrection: Boolean = false,
    val preBolusMinutes: Int = 0
)

data class SimRunOptions(
    val mealDataMode: MealDataMode = MealDataMode.LEGACY_LINEAR_120M,
    val min5mCarbImpactMgdl: Double = 8.0,
    val maxCarbAbsorptionHours: Double = 6.0,
    val initialReservoirUnits: Double = 200.0,
    val autoRefillReservoir: Boolean = false,
    val autoRefillThresholdUnits: Double = 30.0,
    val autoRefillTargetUnits: Double = 300.0,
    val pruneLedgerOlderThanHours: Int? = null,
    val mealBolusPolicy: MealBolusPolicy = MealBolusPolicy()
)

data class AnnouncedCarbEntry(
    val timeMs: Long,
    val grams: Double
)

data class CycleInput(
    val evaluationTimeMs: Long,
    val glucoseStatus: GlucoseStatusSMB,
    val flatBGsDetected: Boolean,
    val gapActive: Boolean = false,
    val isNewReading: Boolean = true,
    val currentTemp: CurrentTemp,
    val iobArray: Array<IobTotal>,
    val mealData: MealData,
    val autosensRatio: Double,
    val microBolusAllowed: Boolean,
    val tempBasalFallback: Boolean,
    val scheduledBasalUph: Double,
    val effectiveProfile: EffectiveProfile,
    val profileConfig: ProfileConfig,
    val controllerConfig: ControllerConfig,
    val zoneId: String,
    val deliveredLedger: AppVisibleLedgerSnapshot? = null,
    val announcedCarbs: List<AnnouncedCarbEntry> = emptyList(),
    val historyStartMs: Long? = null
)

data class ControllerDecision(
    val rateUph: Double? = null,
    val durationMinutes: Int? = null,
    val bolusUnits: Double? = null,
    val eventualBg: Double? = null,
    val targetBg: Double? = null,
    val insulinReq: Double? = null,
    val limitingFactor: String = "",
    val reason: String = "",
    val valid: Boolean = true
)

interface ControllerUnderTest {

    val id: String

    fun decide(input: CycleInput): ControllerDecision

    fun onRestart() {}
}

class SimRunner {

    private data class AnnouncedMeal(
        val timeMs: Long,
        val grams: Double
    )

    fun run(
        scenario: Scenario,
        controller: ControllerUnderTest,
        plantOverride: Plant? = null,
        options: SimRunOptions = SimRunOptions()
    ): RunArtifact {
        require(scenario.clock.durationMinutes > 0 && scenario.clock.durationMinutes % 5 == 0) {
            "durationMinutes must be a positive multiple of 5: ${scenario.clock.durationMinutes}"
        }
        options.pruneLedgerOlderThanHours?.let { pruneHours ->
            val minSafePruneHours = ceil(max(5.0, scenario.profile.diaHours)).toInt() + 2
            require(pruneHours >= minSafePruneHours) {
                "pruneLedgerOlderThanHours ($pruneHours) must be >= ceil(maxDia) + 2 ($minSafePruneHours) " +
                    "so active IOB records are never pruned"
            }
        }

        val startMs = VirtualClock.parseIsoUtcMs(scenario.clock.start)
        val clock = VirtualClock(startMs, scenario.clock.zone)
        val effectiveProfile = SimEffectiveProfile(scenario.profile, clock)
        val plant = plantOverride ?: PlantFactory.create(scenario.plant, scenario.profile, startMs)
        val sensor = SimSensor(
            noiseSeed = scenario.seeds.sensorNoise,
            noiseStdMgdl = scenario.profile.sensorNoiseStdMgdl,
            floorMgdl = scenario.profile.sensorFloorMgdl,
            ceilingMgdl = scenario.profile.sensorCeilingMgdl
        )
        val pump = SimPump(
            clock = clock,
            profileConfig = scenario.profile,
            effectiveProfile = effectiveProfile,
            initialReservoirUnits = options.initialReservoirUnits,
            autoRefillReservoir = options.autoRefillReservoir,
            autoRefillThresholdUnits = options.autoRefillThresholdUnits,
            autoRefillTargetUnits = options.autoRefillTargetUnits
        )

        val mealJitterRng = Random(scenario.seeds.mealJitter)
        val carbEstRng = if (options.mealBolusPolicy.carbEstimationErrorStd > 0.0) {
            Random(options.mealBolusPolicy.carbEstimationSeed)
        } else {
            null
        }
        val aapsMealTracker = if (options.mealDataMode == MealDataMode.AAPS_DEVIATION_BASED) {
            AapsMealDataTracker(
                min5mCarbImpactMgdl = options.min5mCarbImpactMgdl,
                maxCarbAbsorptionHours = options.maxCarbAbsorptionHours
            )
        } else {
            null
        }

        val scheduledPlantEvents = mutableMapOf<Int, MutableList<PlantEvent>>()
        val announcedMealsByMinute = mutableMapOf<Int, MutableList<AnnouncedMeal>>()
        val deliveryFaultsByMinute = mutableMapOf<Int, MutableList<DeliveryFaultEvent>>()
        val restartsByMinute = mutableMapOf<Int, Boolean>()

        for (event in scenario.events) {
            event.meal?.let { meal ->
                val jitter = if (meal.jitterMaxMinutes > 0) {
                    mealJitterRng.nextInt(-meal.jitterMaxMinutes, meal.jitterMaxMinutes + 1)
                } else {
                    0
                }
                val minute = max(0, event.atMinute + jitter)
                scheduledPlantEvents.getOrPut(minute) { mutableListOf() } += PlantEvent.Meal(meal.grams, meal.announced)
                if (meal.announced) {
                    val estGrams = if (carbEstRng != null) {
                        val factor = (1.0 + nextGaussian(carbEstRng) * options.mealBolusPolicy.carbEstimationErrorStd)
                            .coerceIn(0.5, 1.5)
                        round2(meal.grams * factor)
                    } else {
                        meal.grams
                    }
                    val announceMinute = if (options.mealBolusPolicy.enabled && options.mealBolusPolicy.preBolusMinutes > 0) {
                        max(0, minute - options.mealBolusPolicy.preBolusMinutes)
                    } else {
                        minute
                    }
                    announcedMealsByMinute.getOrPut(announceMinute) { mutableListOf() } += AnnouncedMeal(
                        timeMs = startMs + announceMinute * VirtualClock.MS_PER_MINUTE,
                        grams = estGrams
                    )
                }
            }
            event.sensitivity?.let { sens ->
                scheduledPlantEvents.getOrPut(event.atMinute) { mutableListOf() } +=
                    PlantEvent.SensitivityShift(sens.factor, sens.durationMinutes)
            }
            event.sensor?.let { sensorEvent ->
                sensor.schedulePerturbation(startMs + event.atMinute * VirtualClock.MS_PER_MINUTE, sensorEvent)
            }
            event.delivery?.let { deliveryEvent ->
                deliveryFaultsByMinute.getOrPut(event.atMinute) { mutableListOf() } += deliveryEvent
            }
            event.restart?.let { restart ->
                restartsByMinute[event.atMinute] = restart.reconcileAfterRestart
            }
        }

        val announcedMeals = mutableListOf<AnnouncedMeal>()
        val sensorValues = mutableListOf<Double>()
        val plasmaValues = mutableListOf<Double>()
        val trace = mutableListOf<CycleRecord>()
        var nonFiniteOutputCount = 0
        var invalidOutputCount = 0
        var lastProcessedReadingTimeMs = Long.MIN_VALUE

        val totalCycles = scenario.clock.durationMinutes / 5

        for (cycleIndex in 0 until totalCycles) {
            val cycleMinute = cycleIndex * 5
            val nowMs = startMs + cycleMinute * VirtualClock.MS_PER_MINUTE
            clock.setNowMs(nowMs)

            options.pruneLedgerOlderThanHours?.let { pruneHours ->
                if (cycleIndex > 0 && cycleIndex % 12 == 0) {
                    pump.pruneAppLedgerOlderThan(nowMs - pruneHours.toLong() * 3_600_000L)
                }
            }

            val cycleNewMeals = mutableListOf<AnnouncedMeal>()
            if (aapsMealTracker != null) {
                // Strictly causal: only meals announced in (cycleMinute - 5, cycleMinute] (plus minute 0 at cycle 0)
                // have occurred by nowMs, preventing look-ahead and negative lastCarbAge.
                val collectFrom = if (cycleIndex == 0) 0 else cycleMinute - 4
                for (m in collectFrom..cycleMinute) {
                    announcedMealsByMinute[m]?.let {
                        announcedMeals.addAll(it)
                        cycleNewMeals.addAll(it)
                    }
                }
            } else {
                // Preserve Stage 0 LEGACY_LINEAR_120M collection window byte-for-byte.
                for (m in cycleMinute until cycleMinute + 5) {
                    announcedMealsByMinute[m]?.let {
                        announcedMeals.addAll(it)
                        cycleNewMeals.addAll(it)
                    }
                }
            }

            deliveryFaultsByMinute[cycleMinute]?.forEach { fault ->
                applyDeliveryFault(pump, fault)
            }

            restartsByMinute[cycleMinute]?.let { reconcile ->
                performRestart(pump, controller, reconcile)
            }

            val plantState = plant.state()
            val plasmaNow = plantState.plasmaGlucoseMgdl
            val interstitialNow = plantState.interstitialGlucoseMgdl
            val sample = sensor.sample(nowMs, interstitialNow)
            sensorValues += if (sample.gapActive) Double.NaN else sample.sensorMgdl
            plasmaValues += plasmaNow

            val glucoseStatus = sensor.buildGlucoseStatus(nowMs)
            val isNewReading = !sample.gapActive && glucoseStatus.date > 0L && glucoseStatus.date > lastProcessedReadingTimeMs
            if (isNewReading && glucoseStatus.date <= nowMs) {
                lastProcessedReadingTimeMs = glucoseStatus.date
            }

            val deadlineMs = nowMs + scenario.clock.commandDeadlineOffsetMs
            // Deliver manual wizard meal bolus causally at exact announceMinute == cycleMinute here;
            // meals landing on offsetMin 1..4 are bolused inside the 1-minute delivery loop at exact stepMinute.
            if (options.mealBolusPolicy.enabled && options.mealBolusPolicy.carbCoverFraction > 0.0) {
                val mealsAtCycleStart = announcedMealsByMinute[cycleMinute]
                if (!mealsAtCycleStart.isNullOrEmpty()) {
                    deliverManualWizardBolus(
                        pump = pump,
                        effectiveProfile = effectiveProfile,
                        scenario = scenario,
                        options = options,
                        nowMs = nowMs,
                        meals = mealsAtCycleStart,
                        latestSensorMgdl = if (!sample.gapActive && sample.sensorMgdl.isFinite()) sample.sensorMgdl else null,
                        deadlineMs = deadlineMs
                    )
                }
            }

            val ledgerSnapshot = pump.appVisibleLedger()
            val iobArray = IobLedgerBuilder.buildIobArray(
                nowMs = nowMs,
                ledger = ledgerSnapshot,
                profile = effectiveProfile,
                autosensResult = AutosensResult(ratio = scenario.controller.autosensRatio)
            )
            val currentTemp = pump.currentAppVisibleTemp(nowMs)
            val mealData = if (aapsMealTracker != null) {
                val sens = effectiveSensForCarbs(scenario, sample.sensorMgdl)
                aapsMealTracker.onCycle(
                    nowMs = nowMs,
                    bgMgdl = sample.sensorMgdl,
                    gapActive = sample.gapActive,
                    iobActivity = iobArray[0].activity,
                    sensMgdlPerU = sens,
                    carbRatioGPerU = scenario.profile.carbRatio,
                    newMeals = cycleNewMeals.map { it.timeMs to it.grams },
                    lastBolusTime = iobArray[0].lastBolusTime
                )
            } else {
                buildMealData(nowMs, announcedMeals, iobArray[0].lastBolusTime)
            }

            val causalAnnouncedCarbs = announcedMeals
                .filter { it.timeMs <= nowMs && it.timeMs >= nowMs - 12L * 3_600_000L }
                .map { AnnouncedCarbEntry(it.timeMs, it.grams) }

            val cycleInput = CycleInput(
                evaluationTimeMs = nowMs,
                glucoseStatus = glucoseStatus,
                flatBGsDetected = sample.flatBGsDetected,
                gapActive = sample.gapActive,
                isNewReading = isNewReading,
                currentTemp = currentTemp,
                iobArray = iobArray,
                mealData = mealData,
                autosensRatio = scenario.controller.autosensRatio,
                microBolusAllowed = scenario.controller.microBolusAllowed,
                tempBasalFallback = false,
                scheduledBasalUph = effectiveProfile.getBasal(nowMs),
                effectiveProfile = effectiveProfile,
                profileConfig = scenario.profile,
                controllerConfig = scenario.controller,
                zoneId = scenario.clock.zone,
                deliveredLedger = ledgerSnapshot,
                announcedCarbs = causalAnnouncedCarbs,
                historyStartMs = startMs
            )

            var decision = if (hasNonFiniteInput(cycleInput)) {
                ControllerDecision(
                    valid = false,
                    limitingFactor = "INVALID_INPUT",
                    reason = "Rejected non-finite input at harness boundary"
                )
            } else {
                controller.decide(cycleInput)
            }

            if (hasNonFiniteDecision(decision)) {
                nonFiniteOutputCount += 1
                decision = ControllerDecision(
                    valid = false,
                    limitingFactor = "NON_FINITE_OUTPUT",
                    reason = "Rejected non-finite controller output"
                )
            } else if (decision.valid && hasInvalidDecisionShape(decision)) {
                invalidOutputCount += 1
                decision = ControllerDecision(
                    valid = false,
                    limitingFactor = "INVALID_OUTPUT",
                    reason = "Rejected invalid controller output shape or negative value"
                )
            }

            var tbrOutcome: CommandOutcome? = null
            var bolusOutcome: CommandOutcome? = null
            var fallbackTriggered = false
            var fallbackRate: Double? = null
            var fallbackDuration: Int? = null
            var fallbackTbrOutcome: CommandOutcome? = null
            val requestedRate = decision.rateUph
            val requestedDuration = decision.durationMinutes
            val requestedBolus = decision.bolusUnits

            if (decision.valid) {
                var tbrAllowsSmb = true
                var plannedTbrDeviationUnits = 0.0
                if (requestedRate != null && requestedDuration != null) {
                    val tbrResult = pump.requestTempBasal(
                        rateUph = requestedRate,
                        durationMinutes = requestedDuration,
                        commandDeadlineMs = deadlineMs
                    )
                    tbrOutcome = tbrResult.outcome
                    tbrAllowsSmb = tbrResult.outcome == CommandOutcome.SUCCESS || tbrResult.outcome == CommandOutcome.NOOP_SUCCESS
                    if (tbrResult.enacted && requestedDuration > 0) {
                        plannedTbrDeviationUnits = pump.computeTbrDeviationUnits(
                            tbrResult.quantizedValue,
                            requestedDuration,
                            nowMs
                        )
                    }
                }

                if (requestedBolus != null && requestedBolus > 0.0 && tbrAllowsSmb && scenario.controller.microBolusAllowed) {
                    val smbResult = pump.requestBolus(
                        units = requestedBolus,
                        currentAppIobUnits = iobArray[0].iob,
                        type = BS.Type.SMB,
                        plannedTbrDeviationUnits = plannedTbrDeviationUnits,
                        smbIntervalMinutes = scenario.controller.smbIntervalMinutes,
                        commandDeadlineMs = deadlineMs
                    )
                    bolusOutcome = smbResult.outcome
                    val shouldFallback = smbResult.outcome in FALLBACK_TRIGGER_OUTCOMES
                    if (shouldFallback && scenario.controller.tempBasalFallbackEnabled) {
                        fallbackTriggered = true
                        val freshLedger = pump.appVisibleLedger()
                        val freshIob = IobLedgerBuilder.buildIobArray(
                            nowMs = nowMs,
                            ledger = freshLedger,
                            profile = effectiveProfile,
                            autosensResult = AutosensResult(ratio = scenario.controller.autosensRatio)
                        )
                        val freshMealData = if (aapsMealTracker != null) {
                            mealData.copy(lastBolusTime = freshIob[0].lastBolusTime)
                        } else {
                            buildMealData(nowMs, announcedMeals, freshIob[0].lastBolusTime)
                        }
                        val fallbackDecision = controller.decide(
                            cycleInput.copy(
                                currentTemp = pump.currentAppVisibleTemp(nowMs),
                                iobArray = freshIob,
                                mealData = freshMealData,
                                microBolusAllowed = false,
                                tempBasalFallback = true,
                                deliveredLedger = freshLedger
                            )
                        )
                        if (hasNonFiniteDecision(fallbackDecision)) {
                            nonFiniteOutputCount += 1
                        } else if (fallbackDecision.valid && hasInvalidDecisionShape(fallbackDecision)) {
                            invalidOutputCount += 1
                        } else if (fallbackDecision.valid &&
                            fallbackDecision.rateUph != null && fallbackDecision.durationMinutes != null
                        ) {
                            fallbackRate = fallbackDecision.rateUph
                            fallbackDuration = fallbackDecision.durationMinutes
                            fallbackTbrOutcome = pump.requestTempBasal(
                                rateUph = fallbackDecision.rateUph,
                                durationMinutes = fallbackDecision.durationMinutes,
                                commandDeadlineMs = deadlineMs
                            ).outcome
                        }
                    }
                }
            }

            var cycleDeliveredBasalSum = 0.0
            var cycleDeliveredBolusSum = 0.0
            for (offsetMin in 0 until 5) {
                val stepMinute = cycleMinute + offsetMin
                val stepTimeMs = startMs + stepMinute * VirtualClock.MS_PER_MINUTE
                clock.setNowMs(stepTimeMs)
                if (offsetMin > 0) {
                    deliveryFaultsByMinute[stepMinute]?.forEach { fault ->
                        applyDeliveryFault(pump, fault)
                    }
                    restartsByMinute[stepMinute]?.let { reconcile ->
                        performRestart(pump, controller, reconcile)
                    }
                    if (options.mealBolusPolicy.enabled && options.mealBolusPolicy.carbCoverFraction > 0.0) {
                        val mealsAtStep = announcedMealsByMinute[stepMinute]
                        if (!mealsAtStep.isNullOrEmpty()) {
                            deliverManualWizardBolus(
                                pump = pump,
                                effectiveProfile = effectiveProfile,
                                scenario = scenario,
                                options = options,
                                nowMs = stepTimeMs,
                                meals = mealsAtStep,
                                latestSensorMgdl = if (!sample.gapActive && sample.sensorMgdl.isFinite()) sample.sensorMgdl else null,
                                deadlineMs = stepTimeMs + scenario.clock.commandDeadlineOffsetMs
                            )
                        }
                    }
                }
                val delivery = pump.deliverOneMinute(stepTimeMs)
                cycleDeliveredBasalSum += delivery.basalRateUph
                cycleDeliveredBolusSum += delivery.bolusUnits
                plant.stepOneMinute(
                    timeMs = stepTimeMs + VirtualClock.MS_PER_MINUTE,
                    delivery = delivery,
                    events = scheduledPlantEvents[stepMinute].orEmpty()
                )
            }

            trace += CycleRecord(
                cycleIndex = cycleIndex,
                timeMs = nowMs,
                sensorMgdl = if (sample.gapActive || !sample.sensorMgdl.isFinite()) null else round2(sample.sensorMgdl),
                plasmaMgdl = round2(plasmaNow),
                flatBGsDetected = sample.flatBGsDetected,
                gapActive = sample.gapActive,
                iob = round3(iobArray[0].iob),
                cob = round2(mealData.mealCOB),
                requestedRateUph = requestedRate?.let { round3(it) },
                requestedDurationMin = requestedDuration,
                requestedBolusUnits = requestedBolus?.let { round3(it) },
                tbrOutcome = tbrOutcome,
                bolusOutcome = bolusOutcome,
                fallbackTriggered = fallbackTriggered,
                fallbackRateUph = fallbackRate?.let { round3(it) },
                fallbackDurationMin = fallbackDuration,
                fallbackTbrOutcome = fallbackTbrOutcome,
                deliveredBasalUph = round3(cycleDeliveredBasalSum / 5.0),
                deliveredBolusUnits = round3(cycleDeliveredBolusSum),
                limitingFactor = decision.limitingFactor,
                reason = decision.reason
            )
        }

        val warmupSamples = max(0, scenario.clock.warmupMinutes / 5)
        val sensorMetrics = ConsensusMetrics.compute(sensorValues, warmupSamples)
        val plasmaMetrics = ConsensusMetrics.compute(plasmaValues, warmupSamples)
        val safetyGates = ConsensusMetrics.evaluateSafetyGates(
            fullPlasmaValuesMgdl = plasmaValues,
            fullSensorValuesMgdl = sensorValues,
            expectation = scenario.expect,
            nonFiniteOutputCount = nonFiniteOutputCount,
            invalidOutputCount = invalidOutputCount,
            warmupSampleCount = warmupSamples
        )

        val digest = RunArtifact.fnv1a64Hex(
            "${RunArtifact.HARNESS_VERSION}|${plant.id}|${controller.id}|${ScenarioJson.encode(scenario)}"
        )
        return RunArtifact(
            scenarioId = scenario.id,
            plantId = plant.id,
            seeds = scenario.seeds,
            clockZone = scenario.clock.zone,
            controller = scenario.controller,
            inputDigest = digest,
            divergenceHorizon = null,
            sensorMetrics = sensorMetrics,
            plasmaMetrics = plasmaMetrics,
            safetyGates = safetyGates,
            firedFaults = pump.firedFaults(),
            totalGroundTruthBolusUnits = round3(pump.totalGroundTruthBolusUnits()),
            totalAppVisibleBolusUnits = round3(pump.totalAppVisibleBolusUnits()),
            trace = trace
        )
    }

    private fun performRestart(pump: SimPump, controller: ControllerUnderTest, reconcileAfterRestart: Boolean) {
        val snapshot = pump.snapshotAppState()
        pump.restoreAppState(snapshot)
        controller.onRestart()
        if (reconcileAfterRestart) {
            pump.reconcileHistory()
        }
    }

    private fun applyDeliveryFault(pump: SimPump, event: DeliveryFaultEvent) {
        val count = event.count.coerceAtLeast(1)
        when (event.fault) {
            DeliveryFaultKind.LOSE_COMMAND -> repeat(count) {
                pump.loseCommand(event.command ?: EmulatedCommand.TEMP_BASAL_START)
            }
            DeliveryFaultKind.LOSE_ANSWER -> repeat(count) {
                pump.loseAnswer(event.command ?: EmulatedCommand.TEMP_BASAL_START)
            }
            DeliveryFaultKind.STOP_NEXT_BOLUS_AT -> repeat(count) {
                pump.stopNextBolusAt(event.units ?: 0.0)
            }
            DeliveryFaultKind.BREAK_LINK -> pump.breakLink()
            DeliveryFaultKind.SET_OUT_OF_RANGE -> pump.setOutOfRange(event.outOfRange ?: true)
            DeliveryFaultKind.BOLUS_ON_PUMP -> pump.bolusOnPump(event.units ?: 0.5)
            DeliveryFaultKind.RAISE_ALARM -> pump.raise(event.alarm ?: EmulatedAlarm.OCCLUSION)
            DeliveryFaultKind.SHIFT_PUMP_CLOCK -> pump.shiftPumpClock(event.offsetMs ?: 0L)
            DeliveryFaultKind.QUEUE_REJECT -> repeat(count) {
                pump.queueRejectNext(event.command ?: EmulatedCommand.TEMP_BASAL_START)
            }
            DeliveryFaultKind.SKIP_COMMAND -> repeat(count) {
                pump.skipNext(event.command ?: EmulatedCommand.TEMP_BASAL_START)
            }
            DeliveryFaultKind.NOOP_TBR_SUCCESS -> pump.noopNextTbrSuccess(count)
            DeliveryFaultKind.FAIL_COMMAND -> repeat(count) {
                pump.failNext(event.command ?: EmulatedCommand.TEMP_BASAL_START)
            }
            DeliveryFaultKind.RECONCILE_HISTORY -> pump.reconcileHistory()
        }
    }

    private fun buildMealData(
        nowMs: Long,
        announcedMeals: List<AnnouncedMeal>,
        lastBolusTime: Long
    ): MealData {
        val sixHoursAgo = nowMs - 6L * 3600_000L
        val recent = announcedMeals.filter { it.timeMs in sixHoursAgo..nowMs }
        val totalCarbs = recent.sumOf { it.grams }
        var cob = 0.0
        for (meal in recent) {
            val elapsedMin = (nowMs - meal.timeMs) / 60_000.0
            val absorbed = (elapsedMin / 120.0).coerceIn(0.0, 1.0)
            cob += meal.grams * (1.0 - absorbed)
        }
        val lastCarbTime = recent.maxOfOrNull { it.timeMs } ?: 0L
        return MealData(
            carbs = round2(totalCarbs),
            mealCOB = round2(cob),
            slopeFromMaxDeviation = 0.0,
            slopeFromMinDeviation = 0.0,
            lastBolusTime = lastBolusTime,
            lastCarbTime = lastCarbTime
        )
    }

    private fun hasNonFiniteInput(input: CycleInput): Boolean {
        val gs = input.glucoseStatus
        if (!gs.glucose.isFinite() || !gs.delta.isFinite() || !gs.shortAvgDelta.isFinite() ||
            !gs.longAvgDelta.isFinite() || !gs.noise.isFinite()
        ) return true
        if (!input.scheduledBasalUph.isFinite() || !input.autosensRatio.isFinite() || !input.currentTemp.rate.isFinite()) {
            return true
        }
        if (!input.mealData.carbs.isFinite() || !input.mealData.mealCOB.isFinite()) return true
        return input.iobArray.any { tick ->
            !tick.iob.isFinite() || !tick.activity.isFinite() ||
                tick.iobWithZeroTemp?.let { zt -> !zt.iob.isFinite() || !zt.activity.isFinite() } == true
        }
    }

    private fun hasNonFiniteDecision(d: ControllerDecision): Boolean {
        if (d.rateUph != null && !d.rateUph.isFinite()) return true
        if (d.bolusUnits != null && !d.bolusUnits.isFinite()) return true
        if (d.eventualBg != null && !d.eventualBg.isFinite()) return true
        if (d.targetBg != null && !d.targetBg.isFinite()) return true
        if (d.insulinReq != null && !d.insulinReq.isFinite()) return true
        return false
    }

    private fun hasInvalidDecisionShape(d: ControllerDecision): Boolean {
        if ((d.rateUph == null) != (d.durationMinutes == null)) return true
        if (d.rateUph != null && d.rateUph < 0.0) return true
        if (d.durationMinutes != null && d.durationMinutes < 0) return true
        if (d.rateUph != null && d.rateUph > 0.0 && d.durationMinutes == 0) return true
        if (d.bolusUnits != null && d.bolusUnits < 0.0) return true
        return false
    }

    private fun deliverManualWizardBolus(
        pump: SimPump,
        effectiveProfile: SimEffectiveProfile,
        scenario: Scenario,
        options: SimRunOptions,
        nowMs: Long,
        meals: List<AnnouncedMeal>,
        latestSensorMgdl: Double?,
        deadlineMs: Long
    ) {
        val preIob = IobLedgerBuilder.buildIobArray(
            nowMs = nowMs,
            ledger = pump.appVisibleLedger(),
            profile = effectiveProfile,
            autosensResult = AutosensResult(ratio = scenario.controller.autosensRatio)
        )[0].iob
        val totalNewGrams = meals.sumOf { it.grams }
        var bolusDose = (totalNewGrams / scenario.profile.carbRatio) * options.mealBolusPolicy.carbCoverFraction
        if (options.mealBolusPolicy.includeCorrection && latestSensorMgdl != null) {
            val target = (scenario.profile.targetMinMgdl + scenario.profile.targetMaxMgdl) / 2.0
            val sens = effectiveSensForCarbs(scenario, latestSensorMgdl)
            val correction = (latestSensorMgdl - target) / sens - preIob
            bolusDose = max(0.0, bolusDose + correction)
        }
        if (bolusDose > 0.0) {
            // Manual Bolus Wizard meal boluses are capped by maxBolusUnits (not APS maxIobUnits).
            pump.requestBolus(
                units = bolusDose,
                currentAppIobUnits = preIob,
                type = BS.Type.NORMAL,
                commandDeadlineMs = deadlineMs,
                enforceMaxIob = false
            )
        }
    }

    private fun effectiveSensForCarbs(scenario: Scenario, bgMgdl: Double): Double {
        val ctrl = scenario.controller
        val cfg = scenario.profile
        if (ctrl.dynIsfMode && ctrl.tdd > 0.0 && bgMgdl.isFinite() && bgMgdl > 0.0) {
            val divisor = ctrl.insulinDivisor ?: when {
                cfg.peakMinutes > 65 -> 55
                cfg.peakMinutes > 50 -> 65
                else -> 75
            }
            val raw = 1800.0 / (ctrl.tdd * ln((bgMgdl / divisor.toDouble()) + 1.0))
            return round(raw * 10.0) / 10.0
        }
        return cfg.isfMgdl
    }

    private fun nextGaussian(rng: Random): Double {
        val u1 = max(1e-12, rng.nextDouble())
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * cos(2.0 * PI * u2)
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
    private fun round3(v: Double): Double = round(v * 1000.0) / 1000.0

    companion object {

        private val FALLBACK_TRIGGER_OUTCOMES = setOf(
            CommandOutcome.FAILURE,
            CommandOutcome.LOST_COMMAND,
            CommandOutcome.LOST_ANSWER,
            CommandOutcome.LINK_BROKEN,
            CommandOutcome.OUT_OF_RANGE,
            CommandOutcome.QUEUE_REJECTED,
            CommandOutcome.SKIPPED
        )
    }
}
