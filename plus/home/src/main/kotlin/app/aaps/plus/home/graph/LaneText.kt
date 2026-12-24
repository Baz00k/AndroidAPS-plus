package app.aaps.plus.home.graph

import android.content.res.Resources
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.plus.home.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

internal fun laneWords(resources: Resources, profileUtil: ProfileUtil): LaneWords {
    val mmol = profileUtil.units == GlucoseUnit.MMOL
    val glucoseUnit = resources.getString(if (mmol) R.string.home_graph_mmol else R.string.home_graph_mgdl)
    fun one(kind: LaneKind, value: Double): String = when (kind) {
        LaneKind.IOB, LaneKind.TOTAL_INSULIN, LaneKind.ACTIVITY -> formatUnits(value)
        LaneKind.ISF                                            -> profileUtil.fromMgdlToStringInUnits(value)
        LaneKind.DEVIATIONS, LaneKind.INSULIN_EFFECT            -> signed(value * kind.factor(mmol), if (mmol) 1 else 0)
        LaneKind.DEVIATION_SLOPE                                -> signed(value * kind.factor(mmol), if (mmol) 2 else 1)
        else                                                    -> number(value, 0)
    }

    fun short(kind: LaneKind, value: LaneValue) = listOfNotNull(one(kind, value.value), value.second?.let { one(kind, it) }).joinToString(" / ")
    return LaneWords(
        unknown = resources.getString(R.string.home_unknown),
        name = { resources.getString(it.label) },
        value = { kind, value ->
            val text = short(kind, value)
            when (kind) {
                LaneKind.IOB, LaneKind.TOTAL_INSULIN                                -> resources.getString(R.string.home_graph_units, text)
                LaneKind.COB                                                        -> resources.getString(R.string.home_graph_grams, text)
                LaneKind.SENSITIVITY                                                -> resources.getString(R.string.home_graph_percent, text)
                LaneKind.ACTIVITY                                                   -> resources.getString(R.string.home_graph_rate, text)
                LaneKind.DEVIATIONS, LaneKind.INSULIN_EFFECT, LaneKind.DEVIATION_SLOPE -> "$text $glucoseUnit"
                LaneKind.ISF                                                        -> resources.getString(R.string.home_graph_per_unit, "$text $glucoseUnit")
                LaneKind.HEART_RATE                                                 -> resources.getString(R.string.home_graph_beats, text)
                LaneKind.STEPS                                                      -> text
            }
        },
        short = ::short,
        scale = { kind, value ->
            when (kind) {
                LaneKind.IOB, LaneKind.TOTAL_INSULIN                                -> resources.getString(R.string.home_graph_units, plain(value))
                LaneKind.COB                                                        -> resources.getString(R.string.home_graph_grams, plain(value))
                LaneKind.SENSITIVITY                                                -> resources.getString(R.string.home_graph_percent, plain(value))
                LaneKind.DEVIATIONS, LaneKind.INSULIN_EFFECT, LaneKind.DEVIATION_SLOPE -> (if (value > 0) "+" else "") + plain(value)
                else                                                                -> plain(value)
            }
        }
    )
}

/** Rounds first, so that a little below zero is not "-0". */
internal fun number(value: Double, digits: Int): String {
    val unit = 10.0.pow(digits)
    return "%.${digits}f".format(Locale.getDefault(), (value * unit).roundToLong() / unit)
}

private fun signed(value: Double, digits: Int): String = number(value, digits).let { if ((value * 10.0.pow(digits)).roundToLong() > 0) "+$it" else it }

/** With as many digits as a round number needs. */
private fun plain(value: Double): String = number(value, (0..2).firstOrNull { digits -> (value * 10.0.pow(digits)).let { abs(it - it.roundToLong()) < 1e-6 } } ?: 2)
