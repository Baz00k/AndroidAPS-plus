package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.artifact.DivergenceHorizon
import app.aaps.plus.closedloop.sim.artifact.RunArtifact
import app.aaps.plus.closedloop.sim.data.DataAuditReport
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
enum class ComparisonBasis { RECORDED_DECISION, RECORDED_TREATMENTS }

/**
 * [effectiveRateUph] is the basal that would run after the command: the running one when nothing was commanded.
 * [remainingMinutes] is how long it would then run, null when the schedule runs or the history does not say.
 */
@Serializable
data class ReplayCommand(
    val rateUph: Double?,
    val durationMinutes: Int?,
    val smbUnits: Double,
    val effectiveRateUph: Double,
    val remainingMinutes: Int?
)

/** Replayed minus recorded. [durationMinutes] compares how long the resulting temporary basal would run. */
@Serializable
data class CommandDifference(
    val rateUph: Double,
    val durationMinutes: Int?,
    val smbUnits: Double
)

@Serializable
data class ReplayCycle(
    val index: Int,
    val timeMs: Long,
    val readingTimeMs: Long,
    val glucoseMgdl: Double,
    val deltaMgdl: Double,
    val iobUnits: Double,
    val cobGrams: Double,
    val basis: ComparisonBasis,
    val recorded: ReplayCommand,
    val replayed: ReplayCommand,
    val difference: CommandDifference,
    val divergentFields: List<String>,
    val diagnosticOnly: Boolean,
    val limitingFactor: String,
    val reason: String
)

@Serializable
data class ReplayArtifact(
    val harnessVersion: String = RunArtifact.HARNESS_VERSION,
    val datasetLabel: String,
    val controllerId: String,
    val controller: ControllerConfig,
    val tolerances: ReplayTolerances,
    val inputDigest: String,
    val banner: String,
    val divergenceHorizon: DivergenceHorizon,
    val firstDifference: CommandDifference?,
    val agreementPct: Double?,
    val comparedWithDecisions: Int,
    val comparedWithTreatments: Int,
    val skippedCycles: Map<String, Int>,
    val rejectedOutputs: Int,
    val assumptions: List<String>,
    val audit: DataAuditReport,
    val cycles: List<ReplayCycle>
) {

    fun toJson(): String = json.encodeToString(serializer(), this)

    companion object {

        private val json = Json {
            prettyPrint = true
            encodeDefaults = true
            allowSpecialFloatingPointValues = true
        }
    }
}
