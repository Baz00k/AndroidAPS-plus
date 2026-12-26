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
import kotlin.math.max
import kotlin.math.round
import kotlin.random.Random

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
    val zoneId: String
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
        plantOverride: Plant? = null
    ): RunArtifact {
        require(scenario.clock.durationMinutes > 0 && scenario.clock.durationMinutes % 5 == 0) {
            "durationMinutes must be a positive multiple of 5: ${scenario.clock.durationMinutes}"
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
        val pump = SimPump(clock, scenario.profile, effectiveProfile)

        val mealJitterRng = Random(scenario.seeds.mealJitter)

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
                    announcedMealsByMinute.getOrPut(minute) { mutableListOf() } += AnnouncedMeal(
                        timeMs = startMs + minute * VirtualClock.MS_PER_MINUTE,
                        grams = meal.grams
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

            for (m in cycleMinute until cycleMinute + 5) {
                announcedMealsByMinute[m]?.let { announcedMeals.addAll(it) }
            }

            deliveryFaultsByMinute[cycleMinute]?.forEach { fault ->
                applyDeliveryFault(pump, fault)
            }

            restartsByMinute[cycleMinute]?.let { reconcile ->
                performRestart(pump, controller, reconcile)
            }

            val plasmaNow = plant.state().plasmaGlucoseMgdl
            val sample = sensor.sample(nowMs, plasmaNow)
            sensorValues += if (sample.gapActive) Double.NaN else sample.sensorMgdl
            plasmaValues += plasmaNow

            val glucoseStatus = sensor.buildGlucoseStatus(nowMs)
            val isNewReading = !sample.gapActive && glucoseStatus.date > 0L && glucoseStatus.date > lastProcessedReadingTimeMs
            if (isNewReading && glucoseStatus.date <= nowMs) {
                lastProcessedReadingTimeMs = glucoseStatus.date
            }

            val ledgerSnapshot = pump.appVisibleLedger()
            val iobArray = IobLedgerBuilder.buildIobArray(
                nowMs = nowMs,
                ledger = ledgerSnapshot,
                profile = effectiveProfile,
                autosensResult = AutosensResult(ratio = scenario.controller.autosensRatio)
            )
            val currentTemp = pump.currentAppVisibleTemp(nowMs)
            val mealData = buildMealData(nowMs, announcedMeals, iobArray[0].lastBolusTime)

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
                zoneId = scenario.clock.zone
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
            val deadlineMs = nowMs + scenario.clock.commandDeadlineOffsetMs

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
                        val freshIob = IobLedgerBuilder.buildIobArray(
                            nowMs = nowMs,
                            ledger = pump.appVisibleLedger(),
                            profile = effectiveProfile,
                            autosensResult = AutosensResult(ratio = scenario.controller.autosensRatio)
                        )
                        val freshMealData = buildMealData(nowMs, announcedMeals, freshIob[0].lastBolusTime)
                        val fallbackDecision = controller.decide(
                            cycleInput.copy(
                                currentTemp = pump.currentAppVisibleTemp(nowMs),
                                iobArray = freshIob,
                                mealData = freshMealData,
                                microBolusAllowed = false,
                                tempBasalFallback = true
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
