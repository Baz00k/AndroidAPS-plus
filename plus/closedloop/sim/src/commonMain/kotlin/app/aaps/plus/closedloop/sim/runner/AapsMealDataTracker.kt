package app.aaps.plus.closedloop.sim.runner

import app.aaps.core.interfaces.aps.MealData
import app.aaps.plus.closedloop.sim.clock.VirtualClock
import kotlin.math.max
import kotlin.math.min
import kotlin.math.round

/**
 * AAPS-faithful deviation-based COB and deviation-slope calculator mirroring
 * `PrepareGraphDataRunner.runIobCobOref1` (lines 371-460) and `openaps/oref0 cob-autosens.js`.
 *
 * Computes 5-minute `BGI = -activity * sens * 5`, `deviation = delta - BGI`,
 * `avgDeviation = avgDelta - BGI`, 60-minute `slopeFromMaxDeviation` and `slopeFromMinDeviation`,
 * and FIFO deviation-driven COB absorption floored by [min5mCarbImpactMgdl].
 */
class AapsMealDataTracker(
    private val min5mCarbImpactMgdl: Double = 8.0,
    private val maxCarbAbsorptionHours: Double = 6.0
) {

    private data class BgPoint(
        val timeMs: Long,
        val bgMgdl: Double
    )

    private data class DeviationPoint(
        val timeMs: Long,
        val avgDeviation: Double
    )

    private data class ActiveCarbEntry(
        val timeMs: Long,
        val initialGrams: Double,
        var remainingGrams: Double
    )

    private val bgHistory = ArrayDeque<BgPoint>()
    private val deviationHistory = ArrayDeque<DeviationPoint>()
    private val activeCarbs = mutableListOf<ActiveCarbEntry>()
    private val windowCarbs = mutableListOf<ActiveCarbEntry>()

    private var lastMealData = MealData()

    fun onCycle(
        nowMs: Long,
        bgMgdl: Double,
        gapActive: Boolean,
        iobActivity: Double,
        sensMgdlPerU: Double,
        carbRatioGPerU: Double,
        newMeals: List<Pair<Long, Double>>,
        lastBolusTime: Long
    ): MealData {
        val maxWindowMs = (maxCarbAbsorptionHours * 3_600_000.0).toLong()
        val cutoffMs = nowMs - maxWindowMs

        for ((timeMs, _) in newMeals) {
            require(timeMs <= nowMs) {
                "Causal violation: announced meal timestamp $timeMs > evaluation nowMs $nowMs"
            }
        }

        // Always record newly announced meals even if this cycle has a sensor gap.
        val validBg = !gapActive && bgMgdl.isFinite() && bgMgdl >= MIN_VALID_BG_MGDL
        if (!validBg) {
            expireOldCarbs(cutoffMs)
            addNewMeals(newMeals)
            val totalCarbs = windowCarbs.sumOf { it.initialGrams }
            val cob = activeCarbs.sumOf { it.remainingGrams }
            val lastCarbTime = windowCarbs.maxOfOrNull { it.timeMs } ?: 0L
            lastMealData = MealData(
                carbs = round2(totalCarbs),
                mealCOB = round2(cob),
                slopeFromMaxDeviation = lastMealData.slopeFromMaxDeviation,
                slopeFromMinDeviation = lastMealData.slopeFromMinDeviation,
                lastBolusTime = lastBolusTime,
                lastCarbTime = lastCarbTime,
                usedMinCarbsImpact = min5mCarbImpactMgdl
            )
            return lastMealData
        }

        val prev1 = findBgNear(nowMs - 5 * VirtualClock.MS_PER_MINUTE, toleranceMs = 2 * VirtualClock.MS_PER_MINUTE)
        val prev3 = findBgNear(nowMs - 15 * VirtualClock.MS_PER_MINUTE, toleranceMs = 2 * VirtualClock.MS_PER_MINUTE)
        val safeSens = if (sensMgdlPerU.isFinite() && sensMgdlPerU > 0.0) sensMgdlPerU else 50.0
        val safeCr = if (carbRatioGPerU.isFinite() && carbRatioGPerU > 0.0) carbRatioGPerU else 10.0

        var slopeFromMaxDeviation = 0.0
        var slopeFromMinDeviation = 0.0

        if (prev1 == null) {
            // Startup or first sample after a CGM gap (>7 min): do not inject a synthetic delta=0 /
            // avgDeviation=-bgi point into deviationHistory; use min5mCarbImpact fallback for COB.
            if (activeCarbs.isNotEmpty()) {
                deductCarbAbsorption(max(0.0, min5mCarbImpactMgdl * safeCr / safeSens))
            }
            expireOldCarbs(cutoffMs)
            addNewMeals(newMeals)
            bgHistory.addLast(BgPoint(nowMs, bgMgdl))
            pruneHistory(nowMs)
        } else {
            val delta = bgMgdl - prev1.bgMgdl
            val avgDelta = if (prev3 != null) (bgMgdl - prev3.bgMgdl) / 3.0 else delta
            val bgi = -iobActivity * safeSens * 5.0
            val deviation = delta - bgi
            val avgDeviation = round((avgDelta - bgi) * 1000.0) / 1000.0

            // Matches PrepareGraphDataRunner.kt:387-418 (1h lookback, oldest to newest).
            val hourAgoMs = nowMs - 60 * VirtualClock.MS_PER_MINUTE
            val pastPoints = deviationHistory.filter { it.timeMs in (hourAgoMs + 1)..<nowMs }
            if (pastPoints.isNotEmpty()) {
                var maxDeviation = 0.0
                var minDeviation = 999.0
                var computedMinSlope = 999.0
                for (ad in pastPoints) {
                    val dtMs = ad.timeMs - nowMs
                    if (dtMs >= 0L) continue
                    val deviationSlope = (ad.avgDeviation - avgDeviation) / dtMs.toDouble() * FIVE_MIN_MS_DOUBLE
                    if (ad.avgDeviation > maxDeviation) {
                        slopeFromMaxDeviation = min(0.0, deviationSlope)
                        maxDeviation = ad.avgDeviation
                    }
                    if (ad.avgDeviation < minDeviation) {
                        computedMinSlope = max(0.0, deviationSlope)
                        minDeviation = ad.avgDeviation
                    }
                }
                if (computedMinSlope != 999.0) {
                    slopeFromMinDeviation = computedMinSlope
                }
            }

            // Deduct this 5-minute absorption from previously active COB before adding newly arrived carbs.
            if (activeCarbs.isNotEmpty()) {
                val ci = max(deviation, min5mCarbImpactMgdl)
                deductCarbAbsorption(max(0.0, ci * safeCr / safeSens))
            }

            expireOldCarbs(cutoffMs)
            addNewMeals(newMeals)

            bgHistory.addLast(BgPoint(nowMs, bgMgdl))
            deviationHistory.addLast(DeviationPoint(nowMs, avgDeviation))
            pruneHistory(nowMs)
        }

        val totalCarbs = windowCarbs.sumOf { it.initialGrams }
        val cob = activeCarbs.sumOf { it.remainingGrams }
        val lastCarbTime = windowCarbs.maxOfOrNull { it.timeMs } ?: 0L
        check(lastCarbTime <= nowMs) { "lastCarbTime ($lastCarbTime) must not exceed nowMs ($nowMs)" }

        lastMealData = MealData(
            carbs = round2(totalCarbs),
            mealCOB = round2(cob),
            slopeFromMaxDeviation = slopeFromMaxDeviation,
            slopeFromMinDeviation = slopeFromMinDeviation,
            lastBolusTime = lastBolusTime,
            lastCarbTime = lastCarbTime,
            usedMinCarbsImpact = min5mCarbImpactMgdl
        )
        return lastMealData
    }

    private fun deductCarbAbsorption(absorbedGrams: Double) {
        var absorbed = absorbedGrams
        val iter = activeCarbs.iterator()
        while (iter.hasNext() && absorbed > 0.0) {
            val entry = iter.next()
            if (entry.remainingGrams <= absorbed + 1e-6) {
                absorbed -= entry.remainingGrams
                iter.remove()
            } else {
                entry.remainingGrams -= absorbed
                absorbed = 0.0
            }
        }
    }

    private fun expireOldCarbs(cutoffMs: Long) {
        activeCarbs.removeAll { it.timeMs < cutoffMs }
        windowCarbs.removeAll { it.timeMs < cutoffMs }
    }

    private fun addNewMeals(newMeals: List<Pair<Long, Double>>) {
        for ((timeMs, grams) in newMeals) {
            if (grams > 0.0) {
                activeCarbs += ActiveCarbEntry(timeMs, grams, grams)
                windowCarbs += ActiveCarbEntry(timeMs, grams, grams)
            }
        }
    }

    private fun findBgNear(targetTimeMs: Long, toleranceMs: Long): BgPoint? {
        var best: BgPoint? = null
        var bestDist = Long.MAX_VALUE
        for (pt in bgHistory) {
            val dist = kotlin.math.abs(pt.timeMs - targetTimeMs)
            if (dist <= toleranceMs && dist < bestDist) {
                best = pt
                bestDist = dist
            }
        }
        return best
    }

    private fun pruneHistory(nowMs: Long) {
        val keepSince = nowMs - 2 * 3_600_000L
        while (bgHistory.isNotEmpty() && bgHistory.first().timeMs < keepSince) {
            bgHistory.removeFirst()
        }
        while (deviationHistory.isNotEmpty() && deviationHistory.first().timeMs < keepSince) {
            deviationHistory.removeFirst()
        }
    }

    private fun round2(v: Double): Double = round(v * 100.0) / 100.0

    companion object {

        private const val MIN_VALID_BG_MGDL = 39.0
        private const val FIVE_MIN_MS_DOUBLE = 300_000.0
    }
}
