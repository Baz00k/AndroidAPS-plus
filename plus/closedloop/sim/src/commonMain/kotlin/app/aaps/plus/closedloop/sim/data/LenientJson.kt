package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.datetime.parseIsoToEpochMillisOrNull
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Field access that treats null, omitted and wrongly typed alike, because Nightscout documents mix all three. */
internal object LenientJson {

    private val json = Json { isLenient = true }

    /** An array, an API v3 `{"result": [...]}` envelope, one document, or one document per line (`mongoexport`). */
    fun documents(text: String): List<JsonElement> {
        val body = text.trim().removePrefix("\uFEFF").trim()
        if (body.isEmpty()) return emptyList()
        val root = try {
            json.parseToJsonElement(body)
        } catch (e: SerializationException) {
            if (!body.startsWith("{") || '\n' !in body) throw e
            return body.lineSequence().filter { it.isNotBlank() }.map { json.parseToJsonElement(it) }.toList()
        }
        return when (root) {
            is JsonArray -> root
            is JsonObject -> (root["result"] as? JsonArray) ?: listOf(root)
            else -> emptyList()
        }
    }

    fun objectOrNull(text: String?): JsonObject? =
        text?.let { runCatching { json.parseToJsonElement(it) as? JsonObject }.getOrNull() }
}

/** `mongoexport` wraps scalars, as in `{"$numberLong": "1"}`. */
private fun JsonElement?.unwrapped(): JsonPrimitive? = when (this) {
    is JsonNull -> null
    is JsonPrimitive -> this
    is JsonObject -> if (size == 1 && keys.first().startsWith("$")) values.first().unwrapped() else null
    else -> null
}

internal fun JsonObject.text(key: String): String? = this[key].unwrapped()?.content?.takeIf { it.isNotBlank() }
internal fun JsonObject.number(key: String): Double? = text(key)?.toDoubleOrNull()?.takeIf { it.isFinite() }
internal fun JsonObject.long(key: String): Long? = text(key)?.let { it.toLongOrNull() ?: it.toDoubleOrNull()?.takeIf(Double::isFinite)?.toLong() }
internal fun JsonObject.flag(key: String): Boolean? = text(key)?.lowercase()?.toBooleanStrictOrNull()

/** A nested document, which AAPS uploads as a string (`profileJson`) and other clients as an object. */
internal fun JsonObject.document(key: String): JsonObject? = this[key] as? JsonObject ?: LenientJson.objectOrNull(text(key))

private val OFFSET_AT_END = Regex("""(Z|[+-]\d{2}:?\d{2})$""", RegexOption.IGNORE_CASE)

internal fun lacksOffset(time: String): Boolean = time.contains('T', ignoreCase = true) && !OFFSET_AT_END.containsMatchIn(time)

/** A time without an offset is read in [zone]: the machine running the reader must not decide it. */
internal fun parseTimeOrNull(value: String?, zone: TimeZone): Long? {
    val text = value?.trim() ?: return null
    val time = text.toLongOrNull()
        ?: text.toDoubleOrNull()?.takeIf { it.isFinite() }?.toLong()
        ?: if (lacksOffset(text)) runCatching { LocalDateTime.parse(text.uppercase()).toInstant(zone).toEpochMilliseconds() }.getOrNull()
        else if (OFFSET_AT_END.containsMatchIn(text)) parseIsoToEpochMillisOrNull(text)
        else null
    return time?.takeIf { it in MIN_EPOCH_MS until MAX_EPOCH_MS }
}

/** 2001. An epoch in seconds reads as January 1970, and nothing in the document says which unit was meant. */
private const val MIN_EPOCH_MS = 978_307_200_000L

/** 2100. Only an epoch in microseconds or a broken number is later. */
private const val MAX_EPOCH_MS = 4_102_444_800_000L
