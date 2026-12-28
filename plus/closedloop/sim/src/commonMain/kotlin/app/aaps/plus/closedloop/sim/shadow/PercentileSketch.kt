package app.aaps.plus.closedloop.sim.shadow

import kotlin.math.ceil
import kotlin.math.ln
import kotlin.math.pow

/**
 * Nearest-rank percentiles of values from 0 up, within [RELATIVE_ERROR] of the exact ones. Counts values in
 * logarithmic buckets (DDSketch, Masson et al. 2019), so its size depends on their range and not on their number.
 */
class PercentileSketch {

    private val buckets = mutableMapOf<Int, Long>()

    var count = 0L
        private set
    var max: Double? = null
        private set

    fun add(value: Double) {
        require(value.isFinite() && value >= 0.0) { "$value is not a finite number from 0 up" }
        val bucket = if (value < SMALLEST) ZERO_BUCKET else ceil(ln(value) / LN_GAMMA).toInt()
        buckets[bucket] = (buckets[bucket] ?: 0L) + 1L
        count++
        max = maxOf(max ?: 0.0, value)
    }

    fun percentile(percent: Int): Double? {
        require(percent in 1..100) { "$percent is no percentile" }
        val largest = max ?: return null
        // In whole numbers, because 0.95 * 20 can come out above 19.
        val rank = (count * percent + 99) / 100
        if (rank == count) return largest
        var seen = 0L
        for (bucket in buckets.keys.sorted()) {
            seen += buckets.getValue(bucket)
            if (seen >= rank) return if (bucket == ZERO_BUCKET) 0.0 else minOf(largest, 2.0 * GAMMA.pow(bucket) / (GAMMA + 1.0))
        }
        return largest
    }

    companion object {

        const val RELATIVE_ERROR = 0.001

        /** Anything below counts as 0. */
        private const val SMALLEST = 1e-9
        private const val ZERO_BUCKET = Int.MIN_VALUE
        private const val GAMMA = (1.0 + RELATIVE_ERROR) / (1.0 - RELATIVE_ERROR)
        private val LN_GAMMA = ln(GAMMA)
    }
}
