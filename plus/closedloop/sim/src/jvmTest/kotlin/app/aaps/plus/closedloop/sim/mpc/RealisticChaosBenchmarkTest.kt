package app.aaps.plus.closedloop.sim.mpc

import app.aaps.plus.closedloop.core.safety.SetFailureState
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.calibration.AnnouncementMode
import app.aaps.plus.closedloop.sim.calibration.CalibrationScenarios
import app.aaps.plus.closedloop.sim.fakes.BenchmarkFormat
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import app.aaps.plus.closedloop.sim.plant.PlantDelivery
import app.aaps.plus.closedloop.sim.plant.mismatch.MismatchProfileDeriver
import app.aaps.plus.closedloop.sim.plant.mismatch.WilinskaMismatchPlant
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.sensor.SimSensor
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.round

class RealisticChaosBenchmarkTest {

    private data class TimedRunResult(
        val artifact: RunArtifact,
        val meanMs: Double,
        val maxMs: Double,
        val hovorkaStates: List<Pair<Long, SetFailureState?>>
    )

    private data class BenchmarkRow(
        val subjectId: String,
        val controllerLabel: String,
        val sTirPct: Double,
        val pTirPct: Double,
        val pTbr70Pct: Double,
        val pTbr54Pct: Double,
        val pMinMgdl: Double,
        val pMaxMgdl: Double,
        val sMeanMgdl: Double,
        val sCvPct: Double,
        val setFailureDetectedCycles: Int,
        val setFailureSuspectedCycles: Int,
        val meanMs: Double,
        val maxMs: Double
    )

    private data class DeltaRow(
        val subjectId: String,
        val comparator: String,
        val dStir: Double,
        val dPtir: Double,
        val dPtbr70: Double,
        val dPtbr54: Double,
        val dPMin: Double,
        val dPMax: Double,
        val dSMean: Double,
        val dSCV: Double,
        val dDet: Int,
        val dSusp: Int,
        val dMeanMs: Double,
        val dMaxMs: Double
    )

    private data class SensorTrace(
        val plasmaMgdl: List<Double>,
        val sensorMgdl: List<Double>
    )

    private enum class SummaryKind {
        MEDIAN,
        MEAN,
        WORST
    }

    @Test
    fun chaosProfilesAndCgmErrorAreRealisticDeterministicAndWithinHardLimits() {
        val expectedSubjectIds = listOf(
            "jacobs-ref",
            "adult-01",
            "adult-03",
            "adult-05",
            "adult-08",
            "adult-10",
            "extreme-lean-sensitive",
            "extreme-resistant-heavy",
            "extreme-slow-pk"
        )
        val subjects = RealisticChaosScenarios.subjects
        assertThat(subjects.map { it.id }).isEqualTo(expectedSubjectIds)
        for (subject in subjects) {
            val profile = RealisticChaosScenarios.profile(subject.id)
            assertThat(profile.basalFactor).isAtLeast(0.85)
            assertThat(profile.basalFactor).isAtMost(1.15)
            assertThat(profile.isfFactor).isAtLeast(0.85)
            assertThat(profile.isfFactor).isAtMost(1.15)
            assertThat(profile.carbRatioFactor).isAtLeast(0.85)
            assertThat(profile.carbRatioFactor).isAtMost(1.15)
            assertThat(MismatchProfileDeriver.satisfiesAdultHardLimits(profile.profileConfig)).isTrue()
            assertThat(profile.profileConfig.sensorNoiseStdMgdl)
                .isWithin(1e-9)
                .of(RealisticChaosScenarios.SENSOR_NOISE_STD_MGDL)
            assertThat(profile.tdd).isGreaterThan(0.0)

            val schedule = RealisticChaosScenarios.schedule(subject.id)
            assertThat(schedule.mainMeals).hasSize(RealisticChaosScenarios.DEFAULT_DAYS * 3)
            assertThat(schedule.physicalWaves).isNotEmpty()
            for (day in 0 until RealisticChaosScenarios.DEFAULT_DAYS) {
                val dayStart = day * RealisticChaosScenarios.MINUTES_PER_DAY
                val dayEnd = dayStart + RealisticChaosScenarios.MINUTES_PER_DAY
                val dailyCarbs = schedule.physicalWaves
                    .filter { it.minute >= dayStart && it.minute < dayEnd }
                    .sumOf { it.grams }
                assertThat(dailyCarbs).isAtLeast(179.0)
                assertThat(dailyCarbs).isAtMost(241.0)
            }
        }

        val plantA = RealisticChaosScenarios.buildRun(
            subjectId = "jacobs-ref",
            controllerKind = ExtremeControllerKind.HOVORKA_MPC,
            announcementMode = AnnouncementMode.ANNOUNCED_WIZARD,
            daysOverride = 2
        ).plant
        val plantB = RealisticChaosScenarios.buildRun(
            subjectId = "jacobs-ref",
            controllerKind = ExtremeControllerKind.HOVORKA_MPC,
            announcementMode = AnnouncementMode.UNANNOUNCED_UAM,
            daysOverride = 2
        ).plant
        val durationMinutes = 2 * RealisticChaosScenarios.MINUTES_PER_DAY
        var maxNoiseDiff = 0.0
        var maxDriftDiff = 0.0
        for (minute in 0..durationMinutes) {
            maxNoiseDiff = max(maxNoiseDiff, abs(plantA.relativeErrorAt(minute) - plantB.relativeErrorAt(minute)))
            maxDriftDiff = max(maxDriftDiff, abs(plantA.driftMgdlAt(minute) - plantB.driftMgdlAt(minute)))
        }
        assertThat(maxNoiseDiff).isEqualTo(0.0)
        assertThat(maxDriftDiff).isEqualTo(0.0)

        val errors = (0..durationMinutes).map { plantA.relativeErrorAt(it) }
        val lag5Correlation = pearsonCorrelation(
            errors.dropLast(5),
            errors.drop(5)
        )
        assertThat(lag5Correlation).isAtLeast(0.70)

        val mardValues = mutableListOf<Double>()
        for (subjectId in expectedSubjectIds) {
            val trace = simulateOpenLoopCgm(subjectId, days = 2)
            val pairs = trace.plasmaMgdl.zip(trace.sensorMgdl)
                .filter { (plasma, sensor) -> plasma.isFinite() && plasma > 0.0 && sensor.isFinite() }
            assertThat(pairs).isNotEmpty()
            val mardPercent = pairs.sumOf { (plasma, sensor) -> abs(sensor - plasma) / plasma } * 100.0 / pairs.size
            mardValues += mardPercent
            println("CHAOS_CGM_MARD $subjectId ${BenchmarkFormat.f2(mardPercent)}%")
        }
        val meanMard = mardValues.average()
        println("CHAOS_CGM_MARD_MEAN ${BenchmarkFormat.f2(meanMard)}%")
        for (mard in mardValues) {
            assertThat(mard).isAtLeast(6.5)
            assertThat(mard).isAtMost(12.5)
        }

        val first = simulateOpenLoopCgm("jacobs-ref", days = 2)
        val second = simulateOpenLoopCgm("jacobs-ref", days = 2)
        assertThat(second.plasmaMgdl).isEqualTo(first.plasmaMgdl)
        assertThat(second.sensorMgdl).isEqualTo(first.sensorMgdl)
    }

    @Test
    fun fastChaosSmokeSuiteMaintainsFiniteOutputsAndRealisticTir() {
        val subjectIds = listOf("jacobs-ref", "adult-08", "extreme-resistant-heavy")
        val modes = listOf(AnnouncementMode.ANNOUNCED_WIZARD, AnnouncementMode.UNANNOUNCED_UAM)
        for (subjectId in subjectIds) {
            for (mode in modes) {
                for (kind in ExtremeControllerKind.entries) {
                    val run = RealisticChaosScenarios.buildRun(
                        subjectId = subjectId,
                        controllerKind = kind,
                        announcementMode = mode,
                        daysOverride = 2
                    )
                    val hasMealEvents = run.scenario.events.any { it.meal != null }
                    assertThat(hasMealEvents).isEqualTo(mode != AnnouncementMode.UNANNOUNCED_UAM)
                    val result = execute(run)
                    val gates = result.artifact.safetyGates
                    assertThat(gates.nonFinitePlasmaCount).isEqualTo(0)
                    assertThat(gates.nonFiniteOutputCount).isEqualTo(0)
                    assertThat(gates.invalidOutputCount).isEqualTo(0)
                    assertThat(result.artifact.trace).isNotEmpty()
                    assertThat(result.artifact.trace.all { it.plasmaMgdl.isFinite() }).isTrue()
                    assertThat(result.artifact.plasmaMetrics.tirPct).isLessThan(98.0)
                    assertThat(result.artifact.sensorMetrics.tirPct).isLessThan(98.0)
                }
            }
        }
    }

    @Test
    fun runFullRealisticChaosBenchmark() {
        assumeTrue(
            System.getProperty("aaps.sim.chaosBenchmark")?.equals("true", ignoreCase = true) == true,
            "Set -Daaps.sim.chaosBenchmark=true to run the full 9-subject x 14-day x 3-mode x 3-controller chaos benchmark"
        )

        val subjects = RealisticChaosScenarios.subjects
        assertThat(subjects).hasSize(9)
        val rowsByMode = linkedMapOf<AnnouncementMode, List<BenchmarkRow>>()
        val sb = StringBuilder()
        sb.appendLine()
        sb.appendLine("### Realistic Compound Messy-Life Chaos Benchmark (14 days, 9 subjects)")

        for (mode in AnnouncementMode.entries) {
            val rows = mutableListOf<BenchmarkRow>()
            for (subject in subjects) {
                for (kind in ExtremeControllerKind.entries) {
                    val run = RealisticChaosScenarios.buildRun(
                        subjectId = subject.id,
                        controllerKind = kind,
                        announcementMode = mode
                    )
                    val result = execute(run)
                    val gates = result.artifact.safetyGates
                    assertThat(gates.nonFinitePlasmaCount).isEqualTo(0)
                    assertThat(gates.nonFiniteOutputCount).isEqualTo(0)
                    assertThat(gates.invalidOutputCount).isEqualTo(0)
                    val detected = result.hovorkaStates.count { it.second == SetFailureState.DETECTED }
                    val suspected = result.hovorkaStates.count { it.second == SetFailureState.SUSPECTED }
                    if (kind == ExtremeControllerKind.HOVORKA_MPC) {
                        assertThat(detected).isEqualTo(0)
                    }
                    rows += BenchmarkRow(
                        subjectId = subject.id,
                        controllerLabel = kind.label,
                        sTirPct = result.artifact.sensorMetrics.tirPct,
                        pTirPct = result.artifact.plasmaMetrics.tirPct,
                        pTbr70Pct = result.artifact.plasmaMetrics.tbr70Pct,
                        pTbr54Pct = result.artifact.plasmaMetrics.tbr54Pct,
                        pMinMgdl = result.artifact.safetyGates.fullMinPlasmaMgdl,
                        pMaxMgdl = result.artifact.plasmaMetrics.maxMgdl,
                        sMeanMgdl = result.artifact.sensorMetrics.meanMgdl,
                        sCvPct = result.artifact.sensorMetrics.cvPct,
                        setFailureDetectedCycles = detected,
                        setFailureSuspectedCycles = suspected,
                        meanMs = result.meanMs,
                        maxMs = result.maxMs
                    )
                }
            }
            rowsByMode[mode] = rows
            appendModeTable(sb, mode, subjects.map { it.id }, rows)
            appendPairedDeltaTable(sb, mode, subjects.map { it.id }, rows)
        }
        println(sb.toString())
    }

    private fun simulateOpenLoopCgm(subjectId: String, days: Int): SensorTrace {
        val profile = RealisticChaosScenarios.profile(subjectId)
        val schedule = RealisticChaosScenarios.schedule(subjectId)
        val base = profile.baseDerived
        val startMs = VirtualClock.parseIsoUtcMs(RealisticChaosScenarios.START_ISO_UTC)
        val durationMinutes = days * RealisticChaosScenarios.MINUTES_PER_DAY
        val delegate = WilinskaMismatchPlant(
            startTimeMs = startMs,
            parameters = profile.subject.parameters,
            initialGlucoseMgdl = RealisticChaosScenarios.INITIAL_GLUCOSE_MGDL
        )
        val waves = schedule.physicalWaves.filter { it.minute >= 0 && it.minute < durationMinutes }
        val plant = RealisticChaosPlant(
            delegate = delegate,
            startTimeMs = startMs,
            durationMinutes = durationMinutes,
            noiseSeed = RealisticChaosScenarios.cgmNoiseSeed(subjectId),
            physicalMeals = waves
        )
        val sensor = SimSensor(
            noiseSeed = CalibrationScenarios.PRECOMMITTED_SEEDS.sensorNoise,
            noiseStdMgdl = RealisticChaosScenarios.SENSOR_NOISE_STD_MGDL,
            floorMgdl = 39.0,
            ceilingMgdl = 600.0
        )
        val bolusByMinute = schedule.mainMeals
            .filter { it.physicalMinute >= 0 && it.physicalMinute < durationMinutes }
            .groupBy { it.physicalMinute }
            .mapValues { entry ->
                entry.value.sumOf { it.totalGrams } / base.empiricalCarbRatioGPerU * 0.90
            }
        val plasmaValues = mutableListOf<Double>()
        val sensorValues = mutableListOf<Double>()
        for (minute in 0 until durationMinutes) {
            val nowMs = startMs + minute * VirtualClock.MS_PER_MINUTE
            if (minute % 5 == 0) {
                val state = plant.state()
                val sample = sensor.sample(nowMs, state.interstitialGlucoseMgdl)
                plasmaValues += state.plasmaGlucoseMgdl
                sensorValues += sample.sensorMgdl
            }
            val bolus = bolusByMinute[minute] ?: 0.0
            plant.stepOneMinute(
                timeMs = startMs + (minute + 1) * VirtualClock.MS_PER_MINUTE,
                delivery = PlantDelivery(
                    basalRateUph = base.exactFastingBasalUph,
                    bolusUnits = bolus
                )
            )
        }
        return SensorTrace(plasmaMgdl = plasmaValues, sensorMgdl = sensorValues)
    }

    private fun execute(run: RealisticChaosRun): TimedRunResult {
        var totalMs = 0.0
        var maxMs = 0.0
        var count = 0
        val states = mutableListOf<Pair<Long, SetFailureState?>>()
        val timed = object : ControllerUnderTest {
            override val id: String = run.controller.id

            override fun decide(input: CycleInput): ControllerDecision {
                val t0 = System.nanoTime()
                val decision = run.controller.decide(input)
                val elapsed = (System.nanoTime() - t0) / 1_000_000.0
                totalMs += elapsed
                maxMs = max(maxMs, elapsed)
                count++
                run.hovorkaAdapter?.let { adapter ->
                    states += input.evaluationTimeMs to adapter.lastCycleResult?.setFailureStatus?.state
                }
                return decision
            }

            override fun onRestart() {
                run.controller.onRestart()
            }
        }
        val artifact = SimRunner().run(
            scenario = run.scenario,
            controller = timed,
            plantOverride = run.plant,
            options = run.options
        )
        return TimedRunResult(
            artifact = artifact,
            meanMs = if (count > 0) totalMs / count else 0.0,
            maxMs = maxMs,
            hovorkaStates = states
        )
    }

    private fun pearsonCorrelation(xs: List<Double>, ys: List<Double>): Double {
        require(xs.size == ys.size && xs.size > 1)
        val meanX = xs.average()
        val meanY = ys.average()
        var covariance = 0.0
        var varianceX = 0.0
        var varianceY = 0.0
        for (i in xs.indices) {
            val dx = xs[i] - meanX
            val dy = ys[i] - meanY
            covariance += dx * dy
            varianceX += dx * dx
            varianceY += dy * dy
        }
        return covariance / kotlin.math.sqrt(varianceX * varianceY)
    }

    private fun appendModeTable(
        sb: StringBuilder,
        mode: AnnouncementMode,
        subjectIds: List<String>,
        rows: List<BenchmarkRow>
    ) {
        sb.appendLine()
        sb.appendLine("### Realistic Compound Messy-Life Chaos — ${mode.label} (14d, N=${subjectIds.size})")
        sb.appendLine()
        sb.appendLine(
            "| Subject | Controller | sTIR% | pTIR% | pTBR<70% | pTBR<54% | pMin | pMax | sMean | sCV% | setFail(det/susp) | meanMs | maxMs |"
        )
        sb.appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---|---:|---:|")
        val byKey = rows.associateBy { it.subjectId to it.controllerLabel }
        for (subjectId in subjectIds) {
            for (kind in ExtremeControllerKind.entries) {
                val row = byKey.getValue(subjectId to kind.label)
                appendBenchmarkRow(sb, row.subjectId, row)
            }
        }
        for (kind in ExtremeControllerKind.entries) {
            val controllerRows = rows.filter { it.controllerLabel == kind.label }
            for (summaryKind in SummaryKind.entries) {
                val summary = aggregateRows(controllerRows, summaryKind)
                appendBenchmarkRow(sb, summaryKind.name, summary)
            }
        }
    }

    private fun appendBenchmarkRow(sb: StringBuilder, label: String, row: BenchmarkRow) {
        sb.appendLine(
            BenchmarkFormat.row(
                label,
                row.controllerLabel,
                BenchmarkFormat.f1(row.sTirPct),
                BenchmarkFormat.f1(row.pTirPct),
                BenchmarkFormat.f2(row.pTbr70Pct),
                BenchmarkFormat.f2(row.pTbr54Pct),
                BenchmarkFormat.f1(row.pMinMgdl),
                BenchmarkFormat.f1(row.pMaxMgdl),
                BenchmarkFormat.f1(row.sMeanMgdl),
                BenchmarkFormat.f1(row.sCvPct),
                "${row.setFailureDetectedCycles}/${row.setFailureSuspectedCycles}",
                BenchmarkFormat.f2(row.meanMs),
                BenchmarkFormat.f2(row.maxMs)
            )
        )
    }

    private fun aggregateRows(rows: List<BenchmarkRow>, kind: SummaryKind): BenchmarkRow {
        require(rows.isNotEmpty())
        val label = rows.first().controllerLabel
        fun medianOf(selector: (BenchmarkRow) -> Double): Double =
            CalibrationScenarios.percentile(rows.map(selector).sorted(), 50.0)

        fun meanOf(selector: (BenchmarkRow) -> Double): Double = rows.sumOf(selector) / rows.size

        return when (kind) {
            SummaryKind.MEDIAN -> BenchmarkRow(
                subjectId = "MEDIAN",
                controllerLabel = label,
                sTirPct = medianOf { it.sTirPct },
                pTirPct = medianOf { it.pTirPct },
                pTbr70Pct = medianOf { it.pTbr70Pct },
                pTbr54Pct = medianOf { it.pTbr54Pct },
                pMinMgdl = medianOf { it.pMinMgdl },
                pMaxMgdl = medianOf { it.pMaxMgdl },
                sMeanMgdl = medianOf { it.sMeanMgdl },
                sCvPct = medianOf { it.sCvPct },
                setFailureDetectedCycles = round(medianOf { it.setFailureDetectedCycles.toDouble() }).toInt(),
                setFailureSuspectedCycles = round(medianOf { it.setFailureSuspectedCycles.toDouble() }).toInt(),
                meanMs = medianOf { it.meanMs },
                maxMs = medianOf { it.maxMs }
            )
            SummaryKind.MEAN -> BenchmarkRow(
                subjectId = "MEAN",
                controllerLabel = label,
                sTirPct = meanOf { it.sTirPct },
                pTirPct = meanOf { it.pTirPct },
                pTbr70Pct = meanOf { it.pTbr70Pct },
                pTbr54Pct = meanOf { it.pTbr54Pct },
                pMinMgdl = meanOf { it.pMinMgdl },
                pMaxMgdl = meanOf { it.pMaxMgdl },
                sMeanMgdl = meanOf { it.sMeanMgdl },
                sCvPct = meanOf { it.sCvPct },
                setFailureDetectedCycles = round(meanOf { it.setFailureDetectedCycles.toDouble() }).toInt(),
                setFailureSuspectedCycles = round(meanOf { it.setFailureSuspectedCycles.toDouble() }).toInt(),
                meanMs = meanOf { it.meanMs },
                maxMs = meanOf { it.maxMs }
            )
            SummaryKind.WORST -> BenchmarkRow(
                subjectId = "WORST",
                controllerLabel = label,
                sTirPct = rows.minOf { it.sTirPct },
                pTirPct = rows.minOf { it.pTirPct },
                pTbr70Pct = rows.maxOf { it.pTbr70Pct },
                pTbr54Pct = rows.maxOf { it.pTbr54Pct },
                pMinMgdl = rows.minOf { it.pMinMgdl },
                pMaxMgdl = rows.maxOf { it.pMaxMgdl },
                sMeanMgdl = rows.maxOf { it.sMeanMgdl },
                sCvPct = rows.maxOf { it.sCvPct },
                setFailureDetectedCycles = rows.maxOf { it.setFailureDetectedCycles },
                setFailureSuspectedCycles = rows.maxOf { it.setFailureSuspectedCycles },
                meanMs = rows.maxOf { it.meanMs },
                maxMs = rows.maxOf { it.maxMs }
            )
        }
    }

    private fun appendPairedDeltaTable(
        sb: StringBuilder,
        mode: AnnouncementMode,
        subjectIds: List<String>,
        rows: List<BenchmarkRow>
    ) {
        sb.appendLine()
        sb.appendLine("#### Paired Delta: Hovorka MPC minus comparators — ${mode.label}")
        sb.appendLine()
        sb.appendLine(
            "| Subject | Comparator | dSTIR | dPTIR | dPTBR<70 | dPTBR<54 | dPMin | dPMax | dSMean | dSCV | dDet | dSusp | dMeanMs | dMaxMs |"
        )
        sb.appendLine("|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        val byKey = rows.associateBy { it.subjectId to it.controllerLabel }
        val comparators = listOf(
            ExtremeControllerKind.OREF1_CLASSIC_SMB,
            ExtremeControllerKind.OREF1_DYN_ISF
        )
        for (subjectId in subjectIds) {
            val mpc = byKey.getValue(subjectId to ExtremeControllerKind.HOVORKA_MPC.label)
            for (comparator in comparators) {
                val other = byKey.getValue(subjectId to comparator.label)
                val deltas = buildDelta(subjectId, comparator.label, mpc, other)
                appendSubjectDeltaRow(sb, deltas)
            }
        }
        for (comparator in comparators) {
            val deltas = subjectIds.map { subjectId ->
                val mpc = byKey.getValue(subjectId to ExtremeControllerKind.HOVORKA_MPC.label)
                val other = byKey.getValue(subjectId to comparator.label)
                buildDelta(subjectId, comparator.label, mpc, other)
            }
            appendMeanDeltaRow(sb, comparator.label, deltas)
        }
    }

    private fun buildDelta(
        subjectId: String,
        comparator: String,
        mpc: BenchmarkRow,
        other: BenchmarkRow
    ): DeltaRow = DeltaRow(
        subjectId = subjectId,
        comparator = comparator,
        dStir = mpc.sTirPct - other.sTirPct,
        dPtir = mpc.pTirPct - other.pTirPct,
        dPtbr70 = mpc.pTbr70Pct - other.pTbr70Pct,
        dPtbr54 = mpc.pTbr54Pct - other.pTbr54Pct,
        dPMin = mpc.pMinMgdl - other.pMinMgdl,
        dPMax = mpc.pMaxMgdl - other.pMaxMgdl,
        dSMean = mpc.sMeanMgdl - other.sMeanMgdl,
        dSCV = mpc.sCvPct - other.sCvPct,
        dDet = mpc.setFailureDetectedCycles - other.setFailureDetectedCycles,
        dSusp = mpc.setFailureSuspectedCycles - other.setFailureSuspectedCycles,
        dMeanMs = mpc.meanMs - other.meanMs,
        dMaxMs = mpc.maxMs - other.maxMs
    )

    private fun appendSubjectDeltaRow(sb: StringBuilder, delta: DeltaRow) {
        sb.appendLine(
            BenchmarkFormat.row(
                delta.subjectId,
                delta.comparator,
                BenchmarkFormat.s1(delta.dStir),
                BenchmarkFormat.s1(delta.dPtir),
                BenchmarkFormat.s2(delta.dPtbr70),
                BenchmarkFormat.s2(delta.dPtbr54),
                BenchmarkFormat.s1(delta.dPMin),
                BenchmarkFormat.s1(delta.dPMax),
                BenchmarkFormat.s1(delta.dSMean),
                BenchmarkFormat.s1(delta.dSCV),
                BenchmarkFormat.sInt(delta.dDet),
                BenchmarkFormat.sInt(delta.dSusp),
                BenchmarkFormat.s2(delta.dMeanMs),
                BenchmarkFormat.s2(delta.dMaxMs)
            )
        )
    }

    private fun appendMeanDeltaRow(sb: StringBuilder, comparator: String, deltas: List<DeltaRow>) {
        require(deltas.isNotEmpty())
        val count = deltas.size.toDouble()
        sb.appendLine(
            BenchmarkFormat.row(
                "MEAN",
                comparator,
                BenchmarkFormat.s1(deltas.sumOf { it.dStir } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dPtir } / count),
                BenchmarkFormat.s2(deltas.sumOf { it.dPtbr70 } / count),
                BenchmarkFormat.s2(deltas.sumOf { it.dPtbr54 } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dPMin } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dPMax } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dSMean } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dSCV } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dDet.toDouble() } / count),
                BenchmarkFormat.s1(deltas.sumOf { it.dSusp.toDouble() } / count),
                BenchmarkFormat.s2(deltas.sumOf { it.dMeanMs } / count),
                BenchmarkFormat.s2(deltas.sumOf { it.dMaxMs } / count)
            )
        )
    }
}
