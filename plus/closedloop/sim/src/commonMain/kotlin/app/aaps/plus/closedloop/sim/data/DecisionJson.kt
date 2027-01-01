package app.aaps.plus.closedloop.sim.data

import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfile
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject

/** Reads the oref result document, which `apsResults` and `openaps.suggested` / `openaps.enacted` share. */
internal object DecisionJson {

    fun parse(
        document: JsonObject,
        origin: DecisionOrigin,
        fallbackTimeMs: Long?,
        zone: TimeZone,
        mealData: MealData? = null,
        oapsProfile: OapsProfile? = null
    ): RecordedDecision? {
        val ownTime = parseTimeOrNull(document.text("timestamp"), zone) ?: parseTimeOrNull(document.text("deliverAt"), zone)
        val time = ownTime ?: fallbackTimeMs ?: return null
        val rate = document.number("rate")
        val duration = document.number("duration")?.toInt()
        val commandsTemp = rate != null && duration != null && rate >= 0.0 && duration >= 0
        return RecordedDecision(
            timestampMs = time,
            origin = origin,
            algorithm = document.text("algorithm"),
            rateUph = rate.takeIf { commandsTemp },
            durationMinutes = duration.takeIf { commandsTemp },
            smbUnits = document.number("units")?.takeIf { it > 0.0 },
            eventualBgMgdl = document.number("eventualBG"),
            iobUnits = document.number("IOB"),
            cobGrams = document.number("COB"),
            sensitivityRatio = document.number("sensitivityRatio")?.takeIf { it > 0.0 },
            variableSensMgdl = document.number("variable_sens")?.takeIf { it > 0.0 },
            mealData = mealData,
            oapsProfile = oapsProfile,
            reason = document.text("reason").orEmpty(),
            timeIsUpload = ownTime == null
        )
    }

    /** One decision per cycle: the same one arrives as a stored result, a suggestion and an enactment, in that order of trust. */
    fun onePerCycle(decisions: List<RecordedDecision>): List<RecordedDecision> {
        var kept = emptyList<RecordedDecision>()
        for (origin in DecisionOrigin.entries) {
            val trusted = kept
            val added = decisions.filter { it.origin == origin }.distinctBy { it.timestampMs }.filter { decision ->
                val before = lastStarted(trusted, decision.timestampMs + SAME_CYCLE_MS) { it.timestampMs }
                before == null || before.timestampMs < decision.timestampMs - SAME_CYCLE_MS
            }
            kept = (trusted + added).sortedBy { it.timestampMs }
        }
        return kept
    }

    private const val SAME_CYCLE_MS = 60_000L
}
