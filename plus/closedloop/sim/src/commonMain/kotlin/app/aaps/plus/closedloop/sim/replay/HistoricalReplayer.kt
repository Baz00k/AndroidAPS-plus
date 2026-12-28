package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.TimeStamped
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusSMB
import app.aaps.core.interfaces.aps.MealData
import app.aaps.plus.closedloop.sim.artifact.DivergenceHorizon
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.data.DatasetAuditor
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.RecordedDecision
import app.aaps.plus.closedloop.sim.data.countStarted
import app.aaps.plus.closedloop.sim.data.lastStarted
import app.aaps.plus.closedloop.sim.profile.SimEffectiveProfile
import app.aaps.plus.closedloop.sim.pump.AppVisibleLedgerSnapshot
import app.aaps.plus.closedloop.sim.pump.IobLedgerBuilder
import app.aaps.plus.closedloop.sim.runner.AnnouncedCarbEntry
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.ProfileConfig
import app.aaps.plus.closedloop.sim.sensor.SimSensor
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.round

@Serializable
data class ReplayTolerances(
    val rateUph: Double = 0.05,
    val durationMinutes: Int = 5,
    val smbUnits: Double = 0.05
)

/**
 * [limits] carries max basal, max IOB and pump steps; its schedule and targets are replaced by the history's in every
 * cycle. The recorded controller's own limits, sensitivity ratio and COB win over it where `apsResults` or
 * devicestatus kept them, unless [useRecordedInputs] is off.
 */
data class ReplayConfig(
    val controller: ControllerConfig = ControllerConfig(),
    val limits: ProfileConfig = DEFAULT_LIMITS,
    val tolerances: ReplayTolerances = ReplayTolerances(),
    val useRecordedInputs: Boolean = true,
    val carbAbsorptionMinutes: Int = 180
) {

    companion object {

        val DEFAULT_LIMITS = ProfileConfig(basalSchedule = emptyList(), isfMgdl = 0.0, carbRatio = 0.0, targetMinMgdl = 0.0, targetMaxMgdl = 0.0)
    }
}

/**
 * Asks a controller, once per recorded reading, what it would command given the recorded history up to that moment.
 *
 * Every cycle starts from the recorded history, never from the controller's own earlier commands, so the result is a
 * series of one-step comparisons. It says nothing about the glucose the controller would have produced.
 */
class HistoricalReplayer(private val config: ReplayConfig = ReplayConfig()) {

    fun replay(dataset: HistoricalDataset, controller: ControllerUnderTest): ReplayArtifact = Run(dataset, controller).replay()

    private inner class Run(private val dataset: HistoricalDataset, private val controller: ControllerUnderTest) {

        private val clock = VirtualClock(dataset.windowStartMs, dataset.zoneId)
        private val delivery = InsulinDelivery(dataset)
        private val readings = dataset.usableGlucose
        private val decisions = if (config.useRecordedInputs) dataset.decisions else dataset.decisions.map { it.copy(mealData = null, oapsProfile = null, cobGrams = null, sensitivityRatio = null, variableSensMgdl = null) }
        private val skipped = linkedMapOf<String, Int>()
        private val assumed = linkedMapOf<String, Int>()
        private var rejectedOutputs = 0

        fun replay(): ReplayArtifact {
            val cycles = mutableListOf<ReplayCycle>()
            var hasDiverged = false
            for (i in readings.indices) {
                val reading = readings[i]
                if (reading.timestamp < dataset.windowStartMs) continue
                if (reading.timestamp >= dataset.windowEndMs) break
                val nextReadingMs = minOf(readings.getOrNull(i + 1)?.timestamp ?: Long.MAX_VALUE, reading.timestamp + MAX_CYCLE_MS, dataset.windowEndMs)
                val cycle = cycle(cycles.size, i, nextReadingMs, hasDiverged) ?: continue
                cycles += cycle
                hasDiverged = hasDiverged || cycle.divergentFields.isNotEmpty()
            }
            return artifact(cycles)
        }

        private fun cycle(index: Int, readingIndex: Int, nextReadingMs: Long, hasDiverged: Boolean): ReplayCycle? {
            val reading = readings[readingIndex]
            val decision = decisions.getOrNull(countStarted(decisions, reading.timestamp - 1) { it.timestampMs })?.takeIf { it.timestampMs < nextReadingMs }
            // An upload time lies after the enactment, so what the decision led to would already be on board.
            val nowMs = decision?.takeUnless { it.timeIsUpload }?.timestampMs ?: reading.timestamp
            clock.setNowMs(nowMs)
            val input = input(readingIndex, nowMs, decision) ?: return null

            val answer = controller.decide(input)
            val fault = faultOf(answer)
            if (fault != null) rejectedOutputs++
            val replayed = if (fault != null) ControllerDecision() else answer

            val scheduled = input.scheduledBasalUph
            val running = if (input.currentTemp.duration > 0) input.currentTemp.rate else scheduled
            val leftMinutes = input.currentTemp.duration.takeIf { it > 0 }
            val replayedCommand = command(replayed.rateUph, replayed.durationMinutes, replayed.bolusUnits, running, leftMinutes, scheduled)
            val recordedCommand =
                if (decision != null) command(decision.rateUph, decision.durationMinutes, decision.smbUnits, running, leftMinutes, scheduled)
                else recordedTreatment(nowMs, nextReadingMs, running, scheduled)
            val difference = CommandDifference(
                rateUph = round3(replayedCommand.effectiveRateUph - recordedCommand.effectiveRateUph),
                durationMinutes = durationDifference(replayedCommand, recordedCommand, scheduled),
                smbUnits = round3(replayedCommand.smbUnits - recordedCommand.smbUnits)
            )
            val divergent = listOfNotNull(
                fault,
                "rate".takeIf { abs(difference.rateUph) > config.tolerances.rateUph + EPSILON },
                "duration".takeIf { abs(difference.durationMinutes ?: 0) > config.tolerances.durationMinutes },
                "smb".takeIf { abs(difference.smbUnits) > config.tolerances.smbUnits + EPSILON }
            )
            return ReplayCycle(
                index = index,
                timeMs = nowMs,
                readingTimeMs = reading.timestamp,
                glucoseMgdl = round3(reading.value),
                deltaMgdl = round3(input.glucoseStatus.delta),
                iobUnits = round3(input.iobArray[0].iob),
                cobGrams = round3(input.mealData.mealCOB),
                basis = if (decision != null) ComparisonBasis.RECORDED_DECISION else ComparisonBasis.RECORDED_TREATMENTS,
                recorded = recordedCommand,
                replayed = replayedCommand,
                difference = difference,
                divergentFields = divergent,
                diagnosticOnly = hasDiverged,
                limitingFactor = answer.limitingFactor,
                reason = answer.reason
            )
        }

        /** How long a temporary basal runs matters only where it differs from the schedule that follows it. */
        private fun durationDifference(replayed: ReplayCommand, recorded: ReplayCommand, scheduledUph: Double): Int? {
            fun followsSchedule(c: ReplayCommand) = abs(c.effectiveRateUph - scheduledUph) <= config.tolerances.rateUph + EPSILON
            if (followsSchedule(replayed) && followsSchedule(recorded)) return null
            return (replayed.remainingMinutes ?: return null) - (recorded.remainingMinutes ?: return null)
        }

        private fun input(readingIndex: Int, nowMs: Long, decision: RecordedDecision?): CycleInput? {
            val active = dataset.profiles.activeAt(nowMs) ?: return skip("no profile")
            val insulin = active.schedule.iCfg.takeIf { it.isUsable } ?: return skip("profile without a usable insulin curve")
            if (nowMs - (dataset.historyStartMs ?: nowMs) < insulin.insulinEndTime) return skip("insulin before the history starts could still act")
            val seconds = clock.secondsFromMidnight(nowMs)
            val target = dataset.usableTempTargets.lastOrNull { it.timestamp <= nowMs && it.end > nowMs }?.let { it.lowTarget to it.highTarget }
            val oaps = decision?.oapsProfile
            if (oaps == null) assume("limits and SMB switches come from the replay configuration")
            val limits = if (oaps == null) config.limits else config.limits.copy(
                maxBasalUph = oaps.max_basal,
                maxIobUnits = oaps.max_iob,
                maxDailySafetyMultiplier = oaps.max_daily_safety_multiplier,
                currentBasalSafetyMultiplier = oaps.current_basal_safety_multiplier,
                bolusStepUnits = oaps.bolus_increment
            )
            val profileConfig = active.schedule.toProfileConfig(seconds, target, limits)
            val profile = HistoricalEffectiveProfile(SimEffectiveProfile(profileConfig, clock), delivery.basalHistory, insulin, nowMs)
            val controllerConfig = controllerConfig(nowMs, decision, readings[readingIndex].value, insulin.peak)

            val since = nowMs - max(insulin.insulinEndTime, MIN_LOOKBACK_MS)
            val ledger = AppVisibleLedgerSnapshot(
                boluses = startedBetween(dataset.usableBoluses, since, nowMs).map { if (it.iCfg.isUsable) it else it.copy(iCfg = insulin) },
                // One record may still run from before `since`, and they never overlap.
                tempBasals = listOfNotNull(lastStarted(dataset.usableTempBasals, since - 1) { it.timestamp }) + startedBetween(dataset.usableTempBasals, since, nowMs),
                extendedBoluses = listOfNotNull(lastStarted(dataset.usableExtendedBoluses, since - 1) { it.timestamp }) +
                    startedBetween(dataset.usableExtendedBoluses, since, nowMs)
            )
            val iob = IobLedgerBuilder.buildIobArray(nowMs, ledger, profile, AutosensResult(ratio = controllerConfig.autosensRatio), isTempTarget = target != null)
            val sensor = SimSensor(noiseSeed = 0L, floorMgdl = HistoricalDataset.MIN_GLUCOSE_MGDL, ceilingMgdl = HistoricalDataset.MAX_GLUCOSE_MGDL)
            val flat = recentReadings(readingIndex).map { sensor.sample(it.timestamp, it.value) }.last().flatBGsDetected
            val replayCarbs = startedBetween(dataset.usableCarbs, nowMs - CARBS_WINDOW_MS, nowMs).flatMap { ca ->
                if (ca.duration <= 0L) {
                    listOf(AnnouncedCarbEntry(ca.timestamp, ca.amount))
                } else {
                    // Emit immutable causal 5-minute slices for extended carbs so each slice enters
                    // gut absorption at its true arrival time without retroactively rewriting ca.timestamp.
                    val slices = mutableListOf<AnnouncedCarbEntry>()
                    val endMs = minOf(nowMs, ca.timestamp + ca.duration)
                    var t = ca.timestamp
                    while (t < endMs) {
                        val next = minOf(endMs, t + MAX_CYCLE_MS)
                        val frac = (next - t).toDouble() / ca.duration.toDouble()
                        val sliceGrams = ca.amount * frac
                        if (sliceGrams > 0.0) slices += AnnouncedCarbEntry(t, sliceGrams)
                        t = next
                    }
                    slices
                }
            }
            return CycleInput(
                evaluationTimeMs = nowMs,
                glucoseStatus = glucoseStatus(sensor, readings[readingIndex]),
                flatBGsDetected = flat,
                currentTemp = currentTemp(nowMs),
                iobArray = iob,
                mealData = mealData(nowMs, iob[0].lastBolusTime, decision),
                autosensRatio = controllerConfig.autosensRatio,
                microBolusAllowed = controllerConfig.microBolusAllowed,
                tempBasalFallback = false,
                scheduledBasalUph = profile.getBasal(nowMs),
                effectiveProfile = profile,
                profileConfig = profileConfig,
                controllerConfig = controllerConfig,
                zoneId = dataset.zoneId,
                deliveredLedger = ledger,
                announcedCarbs = replayCarbs,
                historyStartMs = dataset.historyStartMs
            )
        }

        private fun recentReadings(readingIndex: Int): List<GV> {
            val from = readings[readingIndex].timestamp - GLUCOSE_LOOKBACK_MS
            var first = readingIndex
            while (first > 0 && readings[first - 1].timestamp >= from) first--
            return readings.subList(first, readingIndex + 1)
        }

        private fun glucoseStatus(sensor: SimSensor, reading: GV): GlucoseStatusSMB =
            sensor.buildGlucoseStatus(reading.timestamp).copy(noise = reading.noise ?: 0.0)

        private fun controllerConfig(nowMs: Long, decision: RecordedDecision?, glucoseMgdl: Double, insulinPeak: Int): ControllerConfig {
            val oaps = decision?.oapsProfile
            val ratio = decision?.sensitivityRatio ?: config.controller.autosensRatio.also { assume("autosens ratio is the configured ${config.controller.autosensRatio}") }
            val divisor = oaps?.insulinDivisor?.takeIf { it > 0 } ?: config.controller.insulinDivisor ?: insulinDivisor(insulinPeak)
            val tdd = when {
                !config.controller.dynIsfMode -> config.controller.tdd
                oaps != null && oaps.TDD > 0.0 -> oaps.TDD
                else -> decision?.variableSensMgdl?.let { 1800.0 / (it * ln(glucoseMgdl / divisor + 1.0)) }
                    ?: delivery.dynamicIsfTdd(nowMs)?.also { assume("dynamic ISF uses a TDD rebuilt from the history, with an adjustment factor of 100%") }
                    ?: config.controller.tdd.also { assume("dynamic ISF uses the configured TDD of ${config.controller.tdd} U") }
            }
            val base = config.controller.copy(autosensRatio = ratio, tdd = tdd, insulinDivisor = divisor)
            if (oaps == null) return base
            return base.copy(
                enableSmbAlways = oaps.enableSMB_always,
                enableSmbWithCob = oaps.enableSMB_with_COB,
                enableSmbAfterCarbs = oaps.enableSMB_after_carbs,
                enableUam = oaps.enableUAM,
                skipNeutralTemps = oaps.skip_neutral_temps,
                maxSmbBasalMinutes = oaps.maxSMBBasalMinutes,
                maxUamSmbBasalMinutes = oaps.maxUAMSMBBasalMinutes,
                smbIntervalMinutes = oaps.SMBInterval
            )
        }

        /**
         * History keeps the duration a temporary basal reached, not the one it was given, and that would tell the
         * controller about a later successor or cancellation. So the end comes from the recorded order, else from a
         * nominal 30 min; one still running past that has at least a minute left.
         */
        private fun currentTemp(nowMs: Long): CurrentTemp {
            // What starts at this very moment is the answer to this cycle, not an input to it.
            val running = delivery.runningAt(nowMs - 1) ?: return CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0)
            val orderedEnd = orderedEndMs(running, nowMs)
            if (orderedEnd == null) assume("a temporary basal without a recorded order was planned for 30 min")
            val atLeast = nowMs + VirtualClock.MS_PER_MINUTE
            val plannedEnd = when {
                orderedEnd == null -> max(atLeast, running.startMs + NOMINAL_TEMP_MS)
                orderedEnd < nowMs -> atLeast
                else -> orderedEnd
            }
            val remaining = round((plannedEnd - nowMs) / 60_000.0).toInt()
            if (remaining <= 0) return CurrentTemp(duration = 0, rate = 0.0, minutesrunning = 0)
            return CurrentTemp(remaining, running.rateUph, ((nowMs - running.startMs) / VirtualClock.MS_PER_MINUTE).toInt())
        }

        private fun orderedEndMs(running: RunningBasal, nowMs: Long): Long? {
            val latest = minOf(nowMs - 1, running.startMs + ORDER_SKEW_MS)
            val order = lastStarted(decisions, latest) { it.timestampMs }?.takeIf { it.timestampMs >= running.startMs - ORDER_MAX_AGE_MS }
            return order?.durationMinutes?.takeIf { it > 0 }?.let { running.startMs + it * VirtualClock.MS_PER_MINUTE }
        }

        private fun mealData(nowMs: Long, lastBolusTime: Long, decision: RecordedDecision?): MealData {
            decision?.mealData?.let { return it.copy() }
            val eaten = startedBetween(dataset.usableCarbs, nowMs - CARBS_WINDOW_MS, nowMs)
            // Extended carbs arrive evenly over their duration.
            val started = eaten.map { ca -> ca to if (ca.duration > 0) ca.amount * ((nowMs - ca.timestamp).toDouble() / ca.duration).coerceIn(0.0, 1.0) else ca.amount }
            val cob = decision?.cobGrams ?: started.sumOf { (ca, grams) ->
                grams * (1.0 - (nowMs - ca.timestamp).toDouble() / (ca.duration + config.carbAbsorptionMinutes * VirtualClock.MS_PER_MINUTE)).coerceIn(0.0, 1.0)
            }.also { if (eaten.isNotEmpty()) assume("COB decays linearly over ${config.carbAbsorptionMinutes} min") }
            return MealData(
                carbs = started.sumOf { it.second },
                mealCOB = cob,
                slopeFromMaxDeviation = 0.0,
                slopeFromMinDeviation = 0.0,
                lastBolusTime = lastBolusTime,
                lastCarbTime = eaten.maxOfOrNull { it.timestamp } ?: 0L
            )
        }

        private fun command(rate: Double?, duration: Int?, smb: Double?, runningUph: Double, leftMinutes: Int?, scheduledUph: Double) = ReplayCommand(
            rateUph = rate?.let(::round3),
            durationMinutes = duration,
            smbUnits = round3(smb ?: 0.0),
            effectiveRateUph = round3(if (rate == null || duration == null) runningUph else if (duration == 0) scheduledUph else rate),
            remainingMinutes = if (rate == null || duration == null) leftMinutes else duration
        )

        /** What was done until the next reading. A schedule step or an expiry in that time is no command. */
        private fun recordedTreatment(nowMs: Long, nextReadingMs: Long, runningUph: Double, scheduledUph: Double): ReplayCommand {
            val started = delivery.lastStart(nowMs, nextReadingMs)
            val rate = when {
                started != null -> delivery.basalRateAt(started) ?: scheduledUph
                wasCancelled(nowMs, nextReadingMs) -> scheduledUph
                else -> runningUph
            }
            return ReplayCommand(
                rateUph = null,
                durationMinutes = null,
                smbUnits = round3(startedBetween(dataset.usableBoluses, nowMs, nextReadingMs).filter { it.type == BS.Type.SMB }.sumOf { it.amount }),
                effectiveRateUph = round3(rate),
                remainingMinutes = null
            )
        }

        private fun wasCancelled(nowMs: Long, nextReadingMs: Long): Boolean {
            val running = delivery.runningAt(nowMs - 1)?.takeIf { it.endMs in nowMs until nextReadingMs } ?: return false
            val plannedEnd = orderedEndMs(running, nowMs) ?: (running.startMs + NOMINAL_TEMP_MS)
            return running.endMs < plannedEnd - VirtualClock.MS_PER_MINUTE
        }

        private fun faultOf(d: ControllerDecision): String? {
            val numbers = listOfNotNull(d.rateUph, d.bolusUnits, d.eventualBg, d.targetBg, d.insulinReq)
            return when {
                numbers.any { !it.isFinite() } -> "nonFiniteOutput"
                (d.rateUph == null) != (d.durationMinutes == null) || (d.rateUph ?: 0.0) < 0.0 || (d.durationMinutes ?: 0) < 0 || (d.bolusUnits ?: 0.0) < 0.0 -> "invalidOutput"
                !d.valid -> d.limitingFactor.ifBlank { "invalidOutput" }
                else -> null
            }
        }

        private fun artifact(cycles: List<ReplayCycle>): ReplayArtifact {
            val first = cycles.firstOrNull { it.divergentFields.isNotEmpty() }
            val matching = cycles.count { it.divergentFields.isEmpty() }
            assume("glucose is the stored value; the smoothing plugin and late-arriving readings are not in the history")
            return ReplayArtifact(
                datasetLabel = dataset.label,
                controllerId = controller.id,
                controller = config.controller,
                tolerances = config.tolerances,
                inputDigest = digest(),
                banner = banner(cycles.size, first),
                divergenceHorizon = DivergenceHorizon(
                    totalCycles = cycles.size,
                    matchingCycles = matching,
                    firstDivergentCycleIndex = first?.index,
                    firstDivergentTimeMs = first?.timeMs,
                    field = first?.divergentFields?.joinToString(","),
                    expected = first?.recorded?.let(::describe),
                    actual = first?.replayed?.let(::describe)
                ),
                firstDifference = first?.difference,
                agreementPct = if (cycles.isEmpty()) null else round(10_000.0 * matching / cycles.size) / 100.0,
                comparedWithDecisions = cycles.count { it.basis == ComparisonBasis.RECORDED_DECISION },
                comparedWithTreatments = cycles.count { it.basis == ComparisonBasis.RECORDED_TREATMENTS },
                skippedCycles = skipped,
                rejectedOutputs = rejectedOutputs,
                assumptions = assumed.map { (what, n) -> if (what.startsWith("glucose is")) what else "$what ($n cycles)" },
                audit = DatasetAuditor.audit(dataset),
                cycles = cycles
            )
        }

        private fun banner(total: Int, first: ReplayCycle?): String = when {
            total == 0 -> "NOTHING REPLAYED: no cycle had a reading and a profile."
            first == null -> "NON-COUNTERFACTUAL: all $total cycles agree within tolerance. This shows matching commands on recorded inputs, not a glucose outcome."
            else -> "NON-COUNTERFACTUAL: commands diverge at cycle ${first.index} of $total. The recorded glucose is the response to the recorded " +
                "commands, so every cycle after ${first.index} is DIAGNOSTIC ONLY and no cycle establishes a glucose outcome."
        }

        private fun describe(c: ReplayCommand): String =
            "rate=${c.rateUph ?: "-"} U/h for ${c.durationMinutes ?: "-"} min (running ${c.effectiveRateUph} U/h), smb=${c.smbUnits} U"

        private fun digest(): String = RunArtifact.fnv1a64Hex(
            buildString {
                append(dataset.windowStartMs).append('|').append(dataset.windowEndMs).append('|').append(dataset.zoneId).append('|').append(controller.id).append('|').append(config)
                fun <T> each(tag: String, records: List<T>, content: (T) -> List<Any?>) = records.forEach { append('|').append(tag).append(content(it)) }
                each("g", dataset.usableGlucose) { listOf(it.timestamp, it.value, it.noise) }
                each("b", dataset.usableBoluses) { listOf(it.timestamp, it.amount, it.type, it.iCfg) }
                each("c", dataset.usableCarbs) { listOf(it.timestamp, it.amount, it.duration) }
                each("t", dataset.usableTempBasals) { listOf(it.timestamp, it.rate, it.isAbsolute, it.duration) }
                each("e", dataset.usableExtendedBoluses) { listOf(it.timestamp, it.amount, it.duration, it.isEmulatingTempBasal) }
                each("tt", dataset.usableTempTargets) { listOf(it.timestamp, it.lowTarget, it.highTarget, it.duration) }
                each("p", dataset.effectiveProfiles.filter { it.isValid }) { listOf(it.timestamp, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg) }
                each("ps", dataset.profileSwitches.filter { it.isValid }) {
                    listOf(it.timestamp, it.basalBlocks, it.isfBlocks, it.icBlocks, it.targetBlocks, it.glucoseUnit, it.iCfg, it.percentage, it.timeshift, it.duration)
                }
                each("s", dataset.staticProfiles) { listOf(it) }
                each("sd", dataset.derivedProfiles) { listOf(it) }
                each("d", dataset.decisions) { listOf(it) }
            }
        )

        private fun skip(why: String): Nothing? {
            skipped[why] = (skipped[why] ?: 0) + 1
            return null
        }

        private fun assume(what: String) {
            assumed[what] = (assumed[what] ?: 0) + 1
        }
    }

    private companion object {

        const val EPSILON = 1e-9
        const val MAX_CYCLE_MS = 5 * VirtualClock.MS_PER_MINUTE
        const val MIN_LOOKBACK_MS = 5 * 3_600_000L
        const val CARBS_WINDOW_MS = 6 * 3_600_000L
        const val GLUCOSE_LOOKBACK_MS = 60 * VirtualClock.MS_PER_MINUTE
        const val ORDER_MAX_AGE_MS = 3 * VirtualClock.MS_PER_MINUTE
        const val ORDER_SKEW_MS = 30_000L
        const val NOMINAL_TEMP_MS = 30 * VirtualClock.MS_PER_MINUTE

        /** As `OpenAPSSMBPlugin.calculateRawDynIsf` picks it. */
        fun insulinDivisor(peakMinutes: Int): Int = if (peakMinutes > 65) 55 else if (peakMinutes > 50) 65 else 75

        /** From [startMs] up to but not including [endMs]: a record made at the moment of a decision may be its result. */
        fun <T : TimeStamped> startedBetween(records: List<T>, startMs: Long, endMs: Long): List<T> {
            val from = countStarted(records, startMs - 1) { it.timestamp }
            return records.subList(from, max(from, countStarted(records, endMs - 1) { it.timestamp }))
        }

        fun round3(v: Double): Double = round(v * 1000.0) / 1000.0
    }
}
