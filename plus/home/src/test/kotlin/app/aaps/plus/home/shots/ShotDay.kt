package app.aaps.plus.home.shots

import app.aaps.plus.home.graph.Bolus
import app.aaps.plus.home.graph.CarbEntry
import app.aaps.plus.home.graph.GraphPoint
import app.aaps.plus.home.graph.Steps
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

/** Pictures are drawn in UTC, so that this is the clock time in them. */
internal val SHOT_NOW = LocalDateTime.of(2026, 12, 23, 15, 11).toInstant(ZoneOffset.UTC).toEpochMilli()

internal fun at(minute: Int) = SHOT_NOW + minute * 60_000L

/** [minute] is counted from now. */
internal class Meal(val minute: Int, val grams: Double, val units: Double)

internal enum class LoopRule { CLOSED, HIGH_BASAL, PROFILE_ONLY, NO_BASAL }

/** The day ends at [glucose], [change] higher than the reading before. [exercise] lowers glucose over the last 80 minutes, in mg/dL per reading. */
internal class DayPlan(
    val lunch: Meal,
    val glucose: Int,
    val change: Int,
    val lastReading: Int = -1,
    val exercise: Double = 0.0,
    val target: Double = 105.0,
    val rule: (minute: Int) -> LoopRule = { LoopRule.CLOSED }
)

/** All values on home and in the graph come from here, so that they agree. */
internal class ShotDay(
    val glucose: List<GraphPoint>,
    val forecast: List<GraphPoint>,
    val insulinOnBoard: List<GraphPoint>,
    val carbsOnBoard: List<GraphPoint>,
    val basal: Steps,
    val profileBasal: Steps,
    val boluses: List<Bolus>,
    val carbs: List<CarbEntry>,
    val carbsRequired: Int?
)

/** Runs a small body and a small loop through 30 hours, in steps of 5 minutes. For pictures only: nothing here is a dosing model. */
internal fun simulate(plan: DayPlan): ShotDay {
    val random = Random(1337)
    val meals = listOf(Meal(-1212, 62.0, 5.2), Meal(-1041, 15.0, 0.0), Meal(-452, 48.0, 4.1), plan.lunch)
    val doses = meals.filter { it.units > 0 }.map { it.minute to it.units }.toMutableList()
    val automatic = mutableListOf<Bolus>()
    val rates = mutableListOf<GraphPoint>()
    val readings = mutableListOf<GraphPoint>()

    fun onBoard(minute: Int) = doses.filter { it.first <= minute }.sumOf { (given, units) -> units * remaining(minute - given) }
    fun carbsLeft(minute: Int) = meals.filter { it.minute <= minute }.sumOf { it.grams * (1 - absorbed(minute - it.minute)) }
    fun effect(minute: Int): Double {
        val insulin = doses.sumOf { (given, units) -> units * (remaining(minute - 5 - given) - remaining(minute - given)) }
        val eaten = meals.sumOf { it.grams * (absorbed(minute - it.minute) - absorbed(minute - 5 - it.minute)) }
        return eaten * strength(minute) * PER_GRAM - insulin * PER_UNIT
    }

    var glucose = 118.0
    var noise = 0.0
    var drift = 0.0
    var rate = profileRate(-1800)
    for (minute in -1801..-1 step 5) {
        drift = drift * 0.93 + (random.nextDouble() - 0.5) * 0.9
        glucose += effect(minute) + drift + (110 - glucose) * 0.012 - if (minute > -80) plan.exercise else 0.0
        noise = noise * 0.65 + (random.nextDouble() - 0.5) * 5
        val seen = (glucose + noise).coerceIn(40.0, 390.0)
        readings += GraphPoint(at(minute), seen)

        val normal = profileRate(minute)
        val expected = seen - onBoard(minute) * PER_UNIT + carbsLeft(minute) * PER_GRAM
        val missing = (expected - plan.target) / PER_UNIT
        when (val rule = plan.rule(minute)) {
            LoopRule.PROFILE_ONLY -> rate = normal
            LoopRule.NO_BASAL     -> rate = 0.0

            LoopRule.CLOSED,
            LoopRule.HIGH_BASAL   -> {
                val dose = floor((missing / 2).coerceAtMost(0.5) * 20) / 20
                if (dose >= 0.1 && seen > plan.target + 10 && (carbsLeft(minute) > 1 || seen > 150)) {
                    automatic += Bolus(at(minute), dose, automatic = true)
                    doses += minute to dose
                }
                // Temporary basals run on for a while: a new one with every reading would look like noise.
                if (rule == LoopRule.HIGH_BASAL) rate = 1.45
                else if (Math.floorMod(minute + 1, 15) == 0) rate = when {
                    expected < 78 || seen < 75 -> 0.0
                    missing > 0.35             -> (normal * (1 + missing).coerceAtMost(2.2) * 20).roundToInt() / 20.0
                    missing < -0.35            -> (normal * 0.4 * 20).roundToInt() / 20.0
                    else                       -> normal
                }
            }
        }
        rates += GraphPoint(at(minute), rate)
        doses += minute to (rate - normal) / 12
    }

    val last = plan.lastReading
    val measured = readings.filter { it.time <= at(last) }.map { it.copy(time = it.time + (last + 1).mod(5) * 60_000L) }.filter { it.time <= at(last) }.endingAt(plan.glucose.toDouble(), plan.change.toDouble())
    val forecast = forecast(measured, ::effect)
    val lowest = forecast.minOf { it.value }
    val from = at(-HISTORY)
    return ShotDay(
        glucose = measured.filter { it.time >= from }.map { it.copy(value = it.value.roundToInt().toDouble()) },
        forecast = forecast,
        insulinOnBoard = (-HISTORY..0 step 5).map { GraphPoint(at(it), onBoard(it)) },
        carbsOnBoard = (-HISTORY..0 step 5).map { GraphPoint(at(it), carbsLeft(it)) },
        basal = Steps(rates.changes().filter { it.time >= from }.ifEmpty { listOf(GraphPoint(from, rate)) }, SHOT_NOW),
        profileBasal = Steps((-HISTORY - 60..0 step 5).map { GraphPoint(at(it), profileRate(it)) }.changes(), SHOT_NOW),
        boluses = (meals.filter { it.units > 0 }.map { Bolus(at(it.minute), it.units, automatic = false) } + automatic).filter { it.time >= from }.sortedBy { it.time },
        carbs = meals.filter { it.minute >= -HISTORY }.map { CarbEntry(at(it.minute), it.grams) },
        carbsRequired = ((80 - lowest) / PER_GRAM).roundToInt().takeIf { it > 0 && plan.glucose < 80 }
    )
}

private const val HISTORY = 24 * 60
private const val PER_UNIT = 45.0
private const val PER_GRAM = 4.0

private fun profileRate(minute: Int): Double = when (Math.floorMod(minute + 15 * 60 + 11, 24 * 60) / 60) {
    in 0..3   -> 0.7
    in 4..8   -> 1.05
    in 9..16  -> 0.8
    in 17..21 -> 0.9
    else      -> 0.75
}

/** The share of a dose still on board, for an exponential curve with its peak at 75 minutes and its end at 5 hours. */
private fun remaining(age: Int): Double {
    val t = age.toDouble()
    val end = 300.0
    if (t <= 0) return 1.0
    if (t >= end) return 0.0
    val tau = 75 * (1 - 75 / end) / (1 - 2 * 75 / end)
    val a = 2 * tau / end
    val s = 1 / (1 - a + (1 + a) * exp(-end / tau))
    return 1 - s * (1 - a) * ((t.pow(2) / (tau * end * (1 - a)) - t / tau - 1) * exp(-t / tau) + 1)
}

/** Meals raise glucose more than the loop reckons with, or it would have nothing to do. */
private fun strength(minute: Int): Double = if (minute <= 0) 1.45 else 1.0

private fun absorbed(age: Int): Double = (age / 240.0).coerceIn(0.0, 1.0).let { it * (1.5 - it / 2) }

/** Bends the last two hours, so that the day ends as planned. */
private fun List<GraphPoint>.endingAt(end: Double, change: Double): List<GraphPoint> {
    val steps = 24
    val offBy = end - last().value
    val slope = (change - (last().value - this[size - 4].value) / 3) * steps
    return mapIndexed { i, point ->
        val u = (i - (size - 1 - steps)).coerceAtLeast(0) / steps.toDouble()
        val bent = point.value + (3 * u * u - 2 * u * u * u) * offBy + (u * u * u - u * u) * slope
        point.copy(value = when (i) { size - 1 -> end; size - 2 -> end - change; else -> bent })
    }
}

/** What insulin and carbs still do, and the present trend, which fades within an hour. */
private fun forecast(measured: List<GraphPoint>, effect: (Int) -> Double): List<GraphPoint> {
    val start = measured.last()
    val first = ((start.time - SHOT_NOW) / 60_000).toInt()
    val trend = (start.value - measured[measured.size - 4].value) / 3 - effect(first)
    var value = start.value
    return listOf(start) + (1..36).map { step ->
        value += effect(first + step * 5) + trend * (1 - step / 12.0).coerceAtLeast(0.0)
        GraphPoint(start.time + step * 300_000L, value.coerceIn(39.0, 400.0).roundToInt().toDouble())
    }
}

private fun List<GraphPoint>.changes() = filterIndexed { i, point -> i == 0 || point.value != this[i - 1].value }
