package app.aaps.plus.closedloop.sim.replay

import app.aaps.plus.closedloop.sim.data.NightscoutExport
import app.aaps.plus.closedloop.sim.fakes.SimTestPaths
import app.aaps.plus.closedloop.sim.runner.ControllerDecision
import app.aaps.plus.closedloop.sim.runner.ControllerUnderTest
import app.aaps.plus.closedloop.sim.runner.CycleInput
import app.aaps.plus.closedloop.sim.runner.SimRunner
import app.aaps.plus.closedloop.sim.scenario.ControllerConfig
import app.aaps.plus.closedloop.sim.scenario.MealEvent
import app.aaps.plus.closedloop.sim.scenario.Scenario
import app.aaps.plus.closedloop.sim.scenario.ScenarioJson
import app.aaps.plus.closedloop.sim.scenario.TimedEvent
import java.io.File
import java.time.Instant
import kotlin.math.ln
import kotlin.math.round

/**
 * A closed-loop run in the simulator, exported as Nightscout would hold it. [seen] keeps what the controller was
 * really given, which is the ground truth a replay of the export has to reconstruct.
 */
class SimulatedHistory(val scenario: Scenario, controller: ControllerUnderTest) {

    class Cycle(val input: CycleInput, val decision: ControllerDecision)

    val seen = mutableListOf<Cycle>()

    private val recorder = object : ControllerUnderTest {
        override val id = controller.id
        override fun decide(input: CycleInput): ControllerDecision =
            controller.decide(input).also { if (!input.tempBasalFallback) seen += Cycle(input, it) }
    }

    private val trace = SimRunner().run(scenario, recorder).trace

    fun export(withDecisions: Boolean = true): NightscoutExport {
        val treatments = mutableListOf(effectiveProfile())
        val started = seen.indices.filter { seen[it].decision.rateUph != null }
        started.forEachIndexed { n, i ->
            val from = seen[i].input.evaluationTimeMs
            val planned = seen[i].decision.durationMinutes!! * 60_000L
            // AAPS uploads a superseded temporary basal with the duration it reached.
            val reached = started.getOrNull(n + 1)?.let { minOf(planned, seen[it].input.evaluationTimeMs - from) } ?: planned
            val pumpRate = seen.getOrNull(i + 1)?.input?.currentTemp?.takeIf { it.duration > 0 }?.rate ?: seen[i].decision.rateUph
            treatments += """{"identifier":"tb$i","eventType":"Temp Basal","date":$from,"durationInMilliseconds":$reached,"absolute":$pumpRate,"rate":$pumpRate,"type":"NORMAL","isValid":true}"""
        }
        trace.filter { it.deliveredBolusUnits > 0.0 }.forEach {
            treatments += """{"identifier":"b${it.cycleIndex}","eventType":"Correction Bolus","created_at":"${iso(it.timeMs)}","insulin":${it.deliveredBolusUnits},"type":"SMB","icfg":$INSULIN}"""
        }
        scenario.events.mapNotNull { e -> e.meal?.takeIf { it.announced }?.let { e.atMinute to it.grams } }.forEach { (minute, grams) ->
            treatments += """{"identifier":"c$minute","eventType":"Meal Bolus","date":${startMs + minute * 60_000L},"carbs":$grams}"""
        }
        val statuses = seen.map { cycle ->
            val d = cycle.decision
            val command = listOfNotNull(d.rateUph?.let { """"rate":$it,"duration":${d.durationMinutes}""" }, d.bolusUnits?.let { """"units":$it""" })
            // What oref reports for a 75 min insulin, rounded as AAPS rounds it.
            val sens = 1800.0 / (scenario.controller.tdd * ln(cycle.input.glucoseStatus.glucose / 55.0 + 1.0))
            val dynamic = if (scenario.controller.dynIsfMode) listOf(""""variable_sens":${round(sens * 10.0) / 10.0}""") else emptyList()
            val fields = listOf(""""timestamp":"${iso(cycle.input.evaluationTimeMs)}","COB":${cycle.input.mealData.mealCOB},"sensitivityRatio":1.0,"reason":"r"""") + dynamic + command
            """{"created_at":"${iso(cycle.input.evaluationTimeMs)}","openaps":{"suggested":{${fields.joinToString(",")}}}}"""
        }
        return NightscoutExport(
            entries = listOf(seen.joinToString(",", "[", "]") { """{"type":"sgv","date":${it.input.evaluationTimeMs},"sgv":${it.input.glucoseStatus.glucose},"direction":"Flat"}""" }),
            treatments = listOf(treatments.joinToString(",", "[", "]")),
            deviceStatus = if (withDecisions) listOf(statuses.joinToString(",", "[", "]")) else emptyList()
        )
    }

    val startMs: Long = Instant.parse(scenario.clock.start).toEpochMilli()

    private fun effectiveProfile(): String {
        val p = scenario.profile
        fun block(value: Double) = """[{\"time\":\"00:00\",\"timeAsSeconds\":0,\"value\":$value}]"""
        val basal = p.basalSchedule.joinToString(",", "[", "]") { """{\"timeAsSeconds\":${it.timeAsSeconds},\"value\":${it.value}}""" }
        return """{"identifier":"eps","eventType":"Note","date":${startMs - 86_400_000L},"originalProfileName":"Sim","originalCustomizedName":"Sim","originalTimeshift":0,
            "originalPercentage":100,"originalDuration":0,"originalEnd":0,"icfg":$INSULIN,"profileJson":"{\"units\":\"mg/dl\",\"basal\":$basal,\"sens\":${block(p.isfMgdl)},
            \"carbratio\":${block(p.carbRatio)},\"target_low\":${block(p.targetMinMgdl)},\"target_high\":${block(p.targetMaxMgdl)}}"}""".replace("\n", "")
    }

    companion object {

        private const val INSULIN = """{"insulinLabel":"SimInsulin","insulinEndTime":18000000,"insulinPeakTime":4500000,"concentration":1.0}"""

        fun iso(ms: Long): String = Instant.ofEpochMilli(ms).toString()

        /** Three meals on the first [announcedDays] days are entered, those of the later days are not. */
        fun days(days: Int, announcedDays: Int, controller: ControllerConfig): Scenario {
            val base = ScenarioJson.decode(File(SimTestPaths.resolveResDir(), "scenarios/steady-meal-smb-utc.json").readText())
            return base.copy(
                clock = base.clock.copy(start = "2024-06-15T00:00:00Z", durationMinutes = days * 1440),
                controller = controller,
                events = (0 until days).flatMap { day ->
                    listOf(7 to 40.0, 13 to 60.0, 19 to 50.0).map { (hour, grams) ->
                        TimedEvent(atMinute = day * 1440 + hour * 60 + 2, meal = MealEvent(grams, announced = day < announcedDays))
                    }
                }
            )
        }
    }
}
