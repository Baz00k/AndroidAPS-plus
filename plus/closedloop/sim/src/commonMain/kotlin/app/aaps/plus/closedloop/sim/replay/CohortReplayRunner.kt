package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.data.DataGapKind
import app.aaps.plus.closedloop.sim.data.DatasetCorpus
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.metrics.TraceMetrics
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.floor
import kotlin.math.round

/** Quartiles interpolate linearly between the two nearest subjects. */
@Serializable
data class Distribution(val subjects: Int, val median: Double, val q1: Double, val q3: Double, val min: Double, val max: Double) {

    companion object {

        fun of(values: List<Double>): Distribution? {
            val sorted = values.filter { it.isFinite() }.sorted()
            if (sorted.isEmpty()) return null
            fun quantile(p: Double): Double {
                val at = p * (sorted.size - 1)
                val low = floor(at).toInt()
                val value = sorted[low] + (at - low) * (sorted[minOf(low + 1, sorted.lastIndex)] - sorted[low])
                return round(value * 100.0) / 100.0
            }
            return Distribution(sorted.size, quantile(0.5), quantile(0.25), quantile(0.75), quantile(0.0), quantile(1.0))
        }
    }
}

/** Every subject weighs the same, however long their record. */
@Serializable
data class CohortMetrics(
    val subjects: Int,
    val tirPct: Distribution?,
    val tbr70Pct: Distribution?,
    val tbr54Pct: Distribution?,
    val tar180Pct: Distribution?,
    val tar250Pct: Distribution?,
    val meanMgdl: Distribution?,
    val cvPct: Distribution?,
    val gmiPct: Distribution?
) {

    companion object {

        fun of(metrics: List<TraceMetrics>): CohortMetrics {
            fun over(value: (TraceMetrics) -> Double) = Distribution.of(metrics.map(value))
            return CohortMetrics(
                metrics.size, over { it.tirPct }, over { it.tbr70Pct }, over { it.tbr54Pct }, over { it.tar180Pct }, over { it.tar250Pct }, over { it.meanMgdl }, over { it.cvPct }, over { it.gmiPct }
            )
        }
    }
}

/** [insulinUnitsPerDay] averages basal over the time it is known for, and is null when that is never. */
@Serializable
data class SubjectBaseline(
    val subjectId: String,
    val days: Double,
    val activePct: Double,
    val attdSufficient: Boolean,
    val all: TraceMetrics?,
    val announcedCarbs: TraceMetrics?,
    val zeroCarbs: TraceMetrics?,
    val announcedDays: Double,
    val zeroCarbDays: Double,
    val insulinUnitsPerDay: Double?,
    val carbGramsPerDay: Double,
    val gaps: Map<DataGapKind, Int>
)

/** [error] is set when the controller threw, and then nothing else counts. */
@Serializable
data class SubjectReplay(
    val subjectId: String,
    val cycles: Int = 0,
    val matchingCycles: Int = 0,
    val comparedWithDecisions: Int = 0,
    val agreementPct: Double? = null,
    val firstDivergentCycle: Int? = null,
    val divergentFields: Map<String, Int> = emptyMap(),
    val rejectedOutputs: Int = 0,
    val skippedCycles: Map<String, Int> = emptyMap(),
    val inputDigest: String? = null,
    val error: String? = null
)

@Serializable
data class SubjectFailure(val subjectId: String, val reason: String)

/** [count] adds up the auditor's own counts, whose unit depends on the kind: records, minutes or spans. */
@Serializable
data class GapFrequency(val kind: DataGapKind, val subjects: Int, val count: Long)

@Serializable
data class CohortBaseline(
    val corpus: String,
    val subjectsInCorpus: Int,
    val subjectsRead: Int,
    val attdSufficient: Int,
    val all: CohortMetrics,
    val sufficientOnly: CohortMetrics,
    val announcedCarbs: CohortMetrics,
    val zeroCarbs: CohortMetrics,
    val activePct: Distribution?,
    val days: Distribution?,
    val gaps: List<GapFrequency>,
    val unreadable: List<SubjectFailure>,
    val subjects: List<SubjectBaseline>
) {

    fun toJson(): String = COHORT_JSON.encodeToString(serializer(), this)
}

@Serializable
data class CohortReplay(
    val corpus: String,
    val controllerId: String,
    val controller: ControllerConfig,
    val tolerances: ReplayTolerances,
    val banner: String = BANNER,
    val subjectsReplayed: Int,
    val subjectsWithoutCycles: Int,
    val subjectsWithControllerErrors: Int,
    val subjectsWithRejectedOutputs: Int,
    val subjectsNeverDiverged: Int,
    val cycles: Long,
    val rejectedOutputs: Long,
    val agreementPct: Distribution?,
    val firstDivergentCycle: Distribution?,
    val divergentFields: Map<String, Long>,
    val skippedCycles: Map<String, Long>,
    val subjects: List<SubjectReplay>
) {

    fun toJson(): String = COHORT_JSON.encodeToString(serializer(), this)

    companion object {

        const val BANNER = "NON-COUNTERFACTUAL: every cycle is one comparison on recorded inputs. The recorded glucose is the response to the recorded treatment, " +
            "so nothing here shows, for any subject or for the cohort, what glucose this controller would have produced."
    }
}

data class CohortResult(val baseline: CohortBaseline, val replay: CohortReplay?)

private val COHORT_JSON = Json {
    prettyPrint = true
    encodeDefaults = true
}

/** What to replay. A controller may keep state, so every subject gets a new one. */
class CohortController(val config: ReplayConfig = ReplayConfig(), val create: () -> ControllerUnderTest)

/** Sweeps a corpus one subject at a time and keeps only a summary of each. */
class CohortReplayRunner(private val weekly: Boolean = false, private val controller: CohortController? = null) {

    /**
     * A subject that cannot be read is listed and passed over. [onLoaded] sees each history before it is dropped;
     * what it throws ends the sweep.
     */
    fun run(
        corpus: DatasetCorpus,
        subjectIds: List<String> = corpus.subjectIds,
        onLoaded: (subjectId: String, dataset: HistoricalDataset) -> Unit = { _, _ -> }
    ): CohortResult {
        val baselines = mutableListOf<SubjectBaseline>()
        val replays = mutableListOf<SubjectReplay>()
        val unreadable = mutableListOf<SubjectFailure>()
        var controllerId = ""
        for (id in subjectIds) {
            val dataset = try {
                corpus.load(id)
            } catch (e: Exception) {
                unreadable += SubjectFailure(id, reasonOf(e))
                continue
            }
            onLoaded(id, dataset)
            baselines += baseline(id, dataset)
            if (controller != null) {
                val instance = controller.create()
                controllerId = instance.id
                replays += replay(id, dataset, controller.config, instance)
            }
        }
        return CohortResult(
            baseline = summary(corpus, baselines, unreadable),
            replay = controller?.let { summary(corpus, controllerId, it.config, replays) }
        )
    }

    private fun baseline(id: String, dataset: HistoricalDataset): SubjectBaseline {
        val report = if (weekly) HistoricalBaselineAnalyzer.analyzeByWeek(dataset) else HistoricalBaselineAnalyzer.analyzeByDay(dataset)
        val days = (report.window.endMs - report.window.startMs) / 86_400_000.0
        return SubjectBaseline(
            subjectId = id,
            days = round2(days),
            activePct = report.window.cgm.activePct,
            attdSufficient = report.window.cgm.attdSufficient,
            all = report.window.metrics,
            announcedCarbs = report.announcedCarbs.metrics,
            zeroCarbs = report.zeroCarbs.metrics,
            announcedDays = round2(report.announcedCarbs.days),
            zeroCarbDays = round2(report.zeroCarbs.days),
            insulinUnitsPerDay = unitsPerDay(report.window.insulin, days),
            carbGramsPerDay = round2(report.window.carbGrams / days),
            gaps = report.audit.gaps.groupBy { it.kind }.mapValues { (_, gaps) -> gaps.sumOf { it.count } }
        )
    }

    private fun unitsPerDay(insulin: InsulinTotals, days: Double): Double? {
        val basalDays = days - insulin.basalUnknownMinutes / 1440.0
        return if (basalDays <= 0.0) null else round2(insulin.basalUnits / basalDays + (insulin.totalUnits - insulin.basalUnits) / days)
    }

    private fun replay(id: String, dataset: HistoricalDataset, config: ReplayConfig, controller: ControllerUnderTest): SubjectReplay {
        val artifact = try {
            HistoricalReplayer(config).replay(dataset, controller)
        } catch (e: Exception) {
            return SubjectReplay(id, error = reasonOf(e))
        }
        return SubjectReplay(
            subjectId = id,
            cycles = artifact.divergenceHorizon.totalCycles,
            matchingCycles = artifact.divergenceHorizon.matchingCycles,
            comparedWithDecisions = artifact.comparedWithDecisions,
            agreementPct = artifact.agreementPct,
            firstDivergentCycle = artifact.divergenceHorizon.firstDivergentCycleIndex,
            divergentFields = artifact.cycles.flatMap { it.divergentFields }.groupingBy { it }.eachCount(),
            rejectedOutputs = artifact.rejectedOutputs,
            skippedCycles = artifact.skippedCycles,
            inputDigest = artifact.inputDigest
        )
    }

    private fun summary(corpus: DatasetCorpus, subjects: List<SubjectBaseline>, unreadable: List<SubjectFailure>) = CohortBaseline(
        corpus = corpus.label,
        subjectsInCorpus = corpus.subjectIds.size,
        subjectsRead = subjects.size,
        attdSufficient = subjects.count { it.attdSufficient },
        all = CohortMetrics.of(subjects.mapNotNull { it.all }),
        sufficientOnly = CohortMetrics.of(subjects.filter { it.attdSufficient }.mapNotNull { it.all }),
        announcedCarbs = CohortMetrics.of(subjects.mapNotNull { it.announcedCarbs }),
        zeroCarbs = CohortMetrics.of(subjects.mapNotNull { it.zeroCarbs }),
        activePct = Distribution.of(subjects.map { it.activePct }),
        days = Distribution.of(subjects.map { it.days }),
        gaps = DataGapKind.entries.mapNotNull { kind ->
            val counts = subjects.mapNotNull { it.gaps[kind] }
            if (counts.isEmpty()) null else GapFrequency(kind, counts.size, counts.sumOf { it.toLong() })
        }.sortedByDescending { it.subjects },
        unreadable = unreadable,
        subjects = subjects
    )

    private fun summary(corpus: DatasetCorpus, controllerId: String, config: ReplayConfig, subjects: List<SubjectReplay>): CohortReplay {
        val replayed = subjects.filter { it.cycles > 0 }
        return CohortReplay(
            corpus = corpus.label,
            controllerId = controllerId,
            controller = config.controller,
            tolerances = config.tolerances,
            subjectsReplayed = replayed.size,
            subjectsWithoutCycles = subjects.count { it.cycles == 0 && it.error == null },
            subjectsWithControllerErrors = subjects.count { it.error != null },
            subjectsWithRejectedOutputs = subjects.count { it.rejectedOutputs > 0 },
            subjectsNeverDiverged = replayed.count { it.firstDivergentCycle == null },
            cycles = replayed.sumOf { it.cycles.toLong() },
            rejectedOutputs = subjects.sumOf { it.rejectedOutputs.toLong() },
            agreementPct = Distribution.of(replayed.mapNotNull { it.agreementPct }),
            firstDivergentCycle = Distribution.of(replayed.mapNotNull { it.firstDivergentCycle?.toDouble() }),
            divergentFields = added(subjects.map { it.divergentFields }),
            skippedCycles = added(subjects.map { it.skippedCycles }),
            subjects = subjects
        )
    }

    private fun added(counts: List<Map<String, Int>>): Map<String, Long> =
        counts.flatMap { it.entries }.groupBy({ it.key }, { it.value.toLong() }).mapValues { it.value.sum() }

    private fun reasonOf(e: Exception): String = e.message?.lineSequence()?.first() ?: e::class.simpleName.orEmpty()

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0
}
