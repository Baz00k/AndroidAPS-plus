package app.aaps.plus.closedloop.sim.fakes

import app.aaps.plus.closedloop.sim.artifact.SimFormat
import java.util.Locale

internal object BenchmarkFormat {

    fun format(pattern: String, vararg args: Any?): String = String.format(Locale.ROOT, pattern, *args)

    fun f1(value: Double): String = SimFormat.fmt1(value)

    fun f2(value: Double): String = SimFormat.fmt2(value)

    fun f3(value: Double): String = SimFormat.fmt3(value)

    fun f4(value: Double): String = SimFormat.fixed(value, 4)

    fun s1(value: Double): String = SimFormat.signed(value, 1)

    fun s2(value: Double): String = SimFormat.signed(value, 2)

    fun sInt(value: Int): String = if (value > 0) "+$value" else value.toString()

    fun row(vararg cells: Any?): String = cells.joinToString(prefix = "| ", separator = " | ", postfix = " |")
}
