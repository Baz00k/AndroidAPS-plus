package app.aaps.plus.closedloop.sim.artifact

import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.math.abs
import kotlin.math.round
import kotlin.time.Instant

internal object SimFormat {

    private val TEN_POW = longArrayOf(1L, 10L, 100L, 1_000L, 10_000L, 100_000L, 1_000_000L)
    private val LINE_BREAK = Regex("[\\r\\n]+")

    fun fixed(value: Double, decimals: Int): String {
        require(decimals in 0 until TEN_POW.size) { "decimals must be in 0..${TEN_POW.lastIndex}, got $decimals" }
        if (!value.isFinite()) return nonFiniteLabel(value)
        val scale = TEN_POW[decimals]
        val rounded = round(value * scale)
        if (!rounded.isFinite() || abs(rounded) >= Long.MAX_VALUE.toDouble()) return value.toString()
        val scaled = rounded.toLong()
        if (scaled == 0L) return if (decimals == 0) "0" else "0.${"0".repeat(decimals)}"
        val sign = if (scaled < 0L) "-" else ""
        val absVal = abs(scaled)
        val whole = absVal / scale
        if (decimals == 0) return "$sign$whole"
        val frac = (absVal % scale).toString().padStart(decimals, '0')
        return "$sign$whole.$frac"
    }

    fun fmt1(value: Double): String = fixed(value, 1)

    fun fmt2(value: Double): String = fixed(value, 2)

    fun fmt3(value: Double): String = fixed(value, 3)

    fun signed(value: Double, decimals: Int): String {
        val text = fixed(value, decimals)
        if (!value.isFinite() || text.startsWith("-")) return text
        val isZero = text.all { it == '0' || it == '.' }
        return if (isZero) text else "+$text"
    }

    fun tableCell(text: String): String = text.replace(LINE_BREAK, " ").replace("|", "\\|")

    fun dateTimeMinutes(epochMs: Long, zone: TimeZone): String {
        val local = Instant.fromEpochMilliseconds(epochMs).toLocalDateTime(zone)
        val year = if (local.year < 0) "-${abs(local.year).toString().padStart(4, '0')}" else local.year.toString().padStart(4, '0')
        val month = local.month.number.toString().padStart(2, '0')
        val day = local.day.toString().padStart(2, '0')
        val hour = local.hour.toString().padStart(2, '0')
        val minute = local.minute.toString().padStart(2, '0')
        return "$year-$month-$day $hour:$minute"
    }

    private fun nonFiniteLabel(value: Double): String = when {
        value.isNaN() -> "NaN"
        value > 0.0 -> "Inf"
        else -> "-Inf"
    }
}
