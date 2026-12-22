package app.aaps.pump.ypsopump.basal

import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.pump.ypsopump.R
import java.math.BigDecimal

/** What the user is told to set on the pump: each hour that differs with its rate, hours in a row with the same rate as one range. */
fun ProfileCheck.Differs.text(rh: ResourceHelper): String {
    val ranges = mutableListOf<IntRange>()
    for (hour in wanted.keys.sorted()) {
        val last = ranges.lastOrNull()
        if (last?.last == hour - 1 && wanted[last.first] == wanted[hour]) ranges[ranges.lastIndex] = last.first..hour
        else ranges += hour..hour
    }
    val hours = ranges.joinToString(", ") { range ->
        val from = "%02d:00".format(range.first)
        val time = if (range.first == range.last) from else "$from-%02d:00".format(range.last + 1)
        rh.gs(R.string.ypsopump_basal_rate_to_set, time, BigDecimal.valueOf(wanted.getValue(range.first).toLong(), 2).toPlainString())
    }
    return rh.gs(R.string.ypsopump_basal_differs, program.name, hours)
}
