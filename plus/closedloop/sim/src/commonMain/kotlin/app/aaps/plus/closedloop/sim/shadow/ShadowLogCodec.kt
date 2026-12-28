package app.aaps.plus.closedloop.sim.shadow

import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

class ShadowFormatException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)

/** A line of a shadow log. Reading goes on after a [Malformed] one. */
sealed interface ShadowLine {

    data class Cycle(val record: ShadowCycleRecord) : ShadowLine

    /** [number] counts from 1. [reason] leaves out the excerpt kotlinx would quote, which is personal. */
    data class Malformed(val number: Long, val reason: String) : ShadowLine
}

/**
 * Shadow log as NDJSON: one [ShadowCycleRecord] per line and no header, so that a log can be rotated, cut or joined
 * between any two lines. The writer refuses whatever the reader would.
 */
object ShadowLogCodec {

    private const val MIN_EPOCH_MS = 978_307_200_000L
    private const val MAX_EPOCH_MS = 4_102_444_800_000L

    private val json = Json

    /** One line, without its line break. */
    fun encode(record: ShadowCycleRecord): String = refusing {
        validate(record)
        json.encodeToString(ShadowCycleRecord.serializer(), record)
    }

    fun write(records: Sequence<ShadowCycleRecord>, out: Appendable) = records.forEach { out.append(encode(it)).append('\n') }

    fun decode(line: String): ShadowCycleRecord = refusing {
        val document = json.parseToJsonElement(line)
        val schema = (document.jsonObject["schemaVersion"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        require(schema == ShadowCycleRecord.SCHEMA) { "schemaVersion is not \"${ShadowCycleRecord.SCHEMA}\"" }
        json.decodeFromJsonElement(ShadowCycleRecord.serializer(), document).also(::validate)
    }

    /** Lazy: holds one line at a time. Blank lines are skipped, and a null line stands for one too long to be read. */
    fun read(lines: Sequence<String?>): Sequence<ShadowLine> = sequence {
        var number = 0L
        for (raw in lines) {
            number++
            if (raw == null) {
                yield(ShadowLine.Malformed(number, "the line is too long"))
                continue
            }
            val line = raw.removePrefix("\uFEFF").trim()
            if (line.isEmpty()) continue
            yield(
                try {
                    ShadowLine.Cycle(decode(line))
                } catch (e: ShadowFormatException) {
                    ShadowLine.Malformed(number, e.message.orEmpty())
                }
            )
        }
    }

    private inline fun <T> refusing(action: () -> T): T = try {
        action()
    } catch (e: SerializationException) {
        // Its later lines quote the input, and as a cause it would carry them along.
        throw ShadowFormatException(e.message?.lineSequence()?.first() ?: "malformed JSON")
    } catch (e: IllegalArgumentException) {
        throw ShadowFormatException(e.message?.lineSequence()?.first() ?: "malformed record", e)
    }

    private fun validate(record: ShadowCycleRecord) {
        require(record.schemaVersion == ShadowCycleRecord.SCHEMA) { "schemaVersion is not \"${ShadowCycleRecord.SCHEMA}\"" }
        require(record.timestampMs in MIN_EPOCH_MS until MAX_EPOCH_MS) { "timestampMs is no time in epoch milliseconds" }
        requireNotNegative("scheduledBasalUph", record.scheduledBasalUph)
        validate("live", record.live)
        validate("shadow", record.shadow)
    }

    private fun validate(side: String, decision: ShadowDecisionSnapshot) = with(decision) {
        require((rateUph == null) == (durationMinutes == null)) { "$side has rateUph or durationMinutes without the other" }
        requireNotNegative("$side.rateUph", rateUph)
        requireNotNegative("$side.durationMinutes", durationMinutes?.toDouble())
        requireNotNegative("$side.bolusUnits", bolusUnits)
        requireNotNegative("$side.solverLatencyMs", solverLatencyMs)
        requireNotNegative("$side.wallClockMs", wallClockMs)
    }

    /** AAPS says "no command" with -1, which must arrive here as null. */
    private fun requireNotNegative(what: String, value: Double?) = require(value == null || value >= 0.0) { "$what is negative" }
}

/**
 * Only finite numbers as RFC 8259 writes them. The serializer of kotlinx also reads `"1.5"`, `1.5f` and `0x1p3`, because
 * it leaves them to the platform's parser.
 */
internal object StrictDoubleSerializer : KSerializer<Double> {

    private val NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    override val descriptor = PrimitiveSerialDescriptor("app.aaps.plus.closedloop.sim.shadow.StrictDouble", PrimitiveKind.DOUBLE)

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
