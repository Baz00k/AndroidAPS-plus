package app.aaps.plus.closedloop.sim.data

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** Nightscout profile documents. Unlike AAPS' own parser this accepts blocks that do not start on the hour. */
internal object ProfileJson {

    private const val SECONDS_PER_DAY = 86_400

    /** Null when a schedule or the glucose unit is missing: a guessed unit puts ISF and targets out by a factor of 18. */
    fun parse(name: String, document: JsonObject, defaultUnits: String?, insulin: (dia: Double?) -> ICfg): ProfileSchedule? {
        val units = unitOrNull(document.text("units") ?: defaultUnits) ?: return null
        val low = steps(document["target_low"]) ?: return null
        val high = steps(document["target_high"]) ?: return null
        val starts = (low + high).map { it.first }.distinct().sorted()
        return ProfileSchedule(
            name = name,
            basalBlocks = blocks(document["basal"]) ?: return null,
            isfBlocks = blocks(document["sens"]) ?: return null,
            icBlocks = blocks(document["carbratio"]) ?: return null,
            targetBlocks = starts.mapIndexed { i, start ->
                TargetBlock(
                    duration = ((starts.getOrNull(i + 1) ?: SECONDS_PER_DAY) - start) * 1000L,
                    lowTarget = low.last { it.first <= start }.second,
                    highTarget = high.last { it.first <= start }.second
                )
            },
            glucoseUnit = units,
            iCfg = insulin(document.number("dia")?.takeIf { it > 0.0 })
        ).takeIf { it.isUsable }
    }

    fun unitOrNull(text: String?): GlucoseUnit? = when (text?.lowercase()?.replace(" ", "")) {
        "mg/dl", "mgdl", "mg" -> GlucoseUnit.MGDL
        "mmol", "mmol/l" -> GlucoseUnit.MMOL
        else -> null
    }

    /** A `profile.json` export: one document per profile change, each holding a store of named profiles. */
    fun parseStore(
        document: JsonObject,
        zone: TimeZone,
        insulin: (dia: Double?) -> ICfg
    ): ProfileStore {
        val start = parseTimeOrNull(document.text("startDate"), zone)
            ?: parseTimeOrNull(document.text("mills"), zone)
            ?: parseTimeOrNull(document.text("date"), zone)
            ?: parseTimeOrNull(document.text("created_at"), zone)
            ?: 0L
        val store = document["store"] as? JsonObject ?: JsonObject(emptyMap())
        val units = document.text("units")
        val schedules = store.entries.mapNotNull { (name, body) ->
            (body as? JsonObject)?.let { parse(name, it, units, insulin) }?.let { name to it }
        }.toMap()
        return ProfileStore(start, document.text("defaultProfile"), schedules, store.keys - schedules.keys)
    }

    private fun blocks(element: Any?): List<Block>? {
        val steps = steps(element) ?: return null
        return steps.mapIndexed { i, (start, value) -> Block(((steps.getOrNull(i + 1)?.first ?: SECONDS_PER_DAY) - start) * 1000L, value) }
    }

    private fun steps(element: Any?): List<Pair<Int, Double>>? {
        val array = element as? JsonArray ?: return null
        val steps = array.map { entry ->
            val row = entry as? JsonObject ?: return null
            val value = row.number("value") ?: return null
            // Some uploaders write timeAsSeconds 0 for every entry, so a zero is checked against the text time.
            val seconds = row.long("timeAsSeconds")?.toInt()?.takeIf { it != 0 } ?: clockSeconds(row.text("time")) ?: row.long("timeAsSeconds")?.toInt() ?: return null
            if (seconds !in 0 until SECONDS_PER_DAY) return null
            seconds to value
        }.sortedBy { it.first }
        val startsAtMidnight = steps.firstOrNull()?.first == 0
        return steps.takeIf { startsAtMidnight && steps.distinctBy { it.first }.size == steps.size }
    }

    private fun clockSeconds(time: String?): Int? {
        val parts = time?.split(":")?.map { it.trim().toIntOrNull() ?: return null } ?: return null
        return if (parts.size >= 2) parts[0] * 3600 + parts[1] * 60 else null
    }
}

internal data class ProfileStore(
    val startMs: Long,
    val defaultProfile: String?,
    val schedules: Map<String, ProfileSchedule>,
    val unreadable: Set<String>
)
