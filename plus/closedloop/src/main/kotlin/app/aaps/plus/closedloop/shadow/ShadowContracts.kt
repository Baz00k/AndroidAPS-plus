@file:UseSerializers(StrictFiniteDoubleSerializer::class)

package app.aaps.plus.closedloop.shadow

import androidx.compose.runtime.Immutable
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.plus.closedloop.rollback.RollbackReport
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.UseSerializers
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Exact wire-compatible mirror of `app.aaps.plus.closedloop.sim.shadow.ShadowCycleRecord`
 * for the `aapsplus-shadow-v1` NDJSON schema.
 */
@Serializable
data class ShadowLogRecord(
    @Required val schemaVersion: String = SCHEMA,
    val timestampMs: Long,
    val glucoseMgdl: Double? = null,
    val iobUnits: Double? = null,
    val cobGrams: Double? = null,
    val scheduledBasalUph: Double? = null,
    val live: ShadowLogDecision,
    val shadow: ShadowLogDecision
) {

    companion object {

        const val SCHEMA = "aapsplus-shadow-v1"
        const val MIN_EPOCH_MS = 978_307_200_000L
        const val MAX_EPOCH_MS = 4_102_444_800_000L
    }
}

/**
 * Exact wire-compatible mirror of `app.aaps.plus.closedloop.sim.shadow.ShadowDecisionSnapshot`.
 * Without [rateUph] and [durationMinutes] the decision leaves the running basal alone;
 * a duration of 0 cancels the temporary basal.
 */
@Serializable
data class ShadowLogDecision(
    val algorithm: String,
    val rateUph: Double? = null,
    val durationMinutes: Int? = null,
    val bolusUnits: Double? = null,
    val eventualBgMgdl: Double? = null,
    val targetBgMgdl: Double? = null,
    val reason: String = "",
    @Required val valid: Boolean = true,
    val limitingFactor: String = "",
    val estimatedPlasmaMgdl: Double? = null,
    val fluxCorrectionMmolPerMin: Double? = null,
    val uamPhase: String? = null,
    val pSens: Double? = null,
    val pAg: Double? = null,
    val supervisorViolations: List<String> = emptyList(),
    val setFailureState: String? = null,
    val cumulativeUnabsorbedUnits: Double? = null,
    val solverLatencyMs: Double? = null,
    val wallClockMs: Double? = null,
    @Required val timedOut: Boolean = false,
    val error: String? = null
)

/**
 * RFC 8259 finite JSON double serializer matching `ShadowLogCodec`'s `StrictDoubleSerializer`.
 */
object StrictFiniteDoubleSerializer : KSerializer<Double> {

    private val NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    override val descriptor = PrimitiveSerialDescriptor(
        "app.aaps.plus.closedloop.shadow.StrictFiniteDouble",
        PrimitiveKind.DOUBLE
    )

    override fun serialize(encoder: Encoder, value: Double) {
        if (!value.isFinite()) throw SerializationException("a number is not finite")
        encoder.encodeDouble(value)
    }

    override fun deserialize(decoder: Decoder): Double {
        val element = (decoder as JsonDecoder).decodeJsonElement()
        val text = (element as? JsonPrimitive)?.takeIf { !it.isString }?.content
        if (text == null || !NUMBER.matches(text)) throw SerializationException("a value is not a JSON number")
        return text.toDouble().also { if (!it.isFinite()) throw SerializationException("a number is not finite") }
    }
}

@Immutable
data class ShadowArchiveStats(
    val fileCount: Int = 0,
    val totalBytes: Long = 0L,
    val latestFileName: String? = null
)

@Immutable
data class HovorkaShadowUiState(
    val isActive: Boolean = false,
    val statusMessage: String? = null,
    val glucoseUnit: GlucoseUnit = GlucoseUnit.MGDL,
    val cyclesLogged: Long = 0L,
    val errorCount: Long = 0L,
    val timeoutCount: Long = 0L,
    val lastCycleTimeMs: Long? = null,
    val lastCycle: PairedCycleSummary? = null,
    val archiveStats: ShadowArchiveStats = ShadowArchiveStats(),
    val hovorkaDbRowCount: Long? = null,
    val dbStockCompatible: Boolean? = null,
    val lastExportPath: String? = null,
    val lastRollbackSummary: RollbackUiSummary? = null
) {

    @Immutable
    data class PairedCycleSummary(
        val glucoseMgdl: Double?,
        val liveAlgorithm: String,
        val liveRateUph: Double?,
        val liveDurationMinutes: Int?,
        val liveSmbUnits: Double?,
        val shadowRateUph: Double?,
        val shadowDurationMinutes: Int?,
        val shadowSmbUnits: Double?,
        val shadowValid: Boolean,
        val shadowTimedOut: Boolean,
        val shadowError: String?,
        val shadowLimitingFactor: String,
        val shadowSolverLatencyMs: Double?,
        val shadowWallClockMs: Double?
    )

    @Immutable
    data class RollbackUiSummary(
        val exportedFilePath: String?,
        val purgedRowCount: Long,
        val remainingRowsCount: Long,
        val stockCompatible: Boolean
    )
}

interface HovorkaShadowControlSurface {

    val uiState: StateFlow<HovorkaShadowUiState>

    suspend fun refreshStats()

    suspend fun exportLogs(): File

    suspend fun clearLogs()

    suspend fun purgeHovorkaDatabaseRows(): RollbackReport
}
