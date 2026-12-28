package app.aaps.plus.closedloop

import app.aaps.core.keys.UnitType
import app.aaps.core.keys.interfaces.DoublePreferenceKey
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plus.closedloop.core.model.HovorkaParameters

enum class ClosedLoopDoubleKey(
    override val key: String,
    override val defaultValue: Double,
    override val min: Double,
    override val max: Double,
    titleResId: Int,
    summaryResId: Int
) : DoublePreferenceKey {

    BodyWeight(
        "closedloop_body_weight", 75.0, HovorkaParameters.MIN_BW_KG, HovorkaParameters.MAX_BW_KG,
        R.string.closedloop_body_weight, R.string.closedloop_body_weight_summary
    ),

    /** 0 is "not set". The core raises anything too low to its profile-derived floor. */
    TotalDailyDose(
        "closedloop_total_daily_dose", 0.0, 0.0, HovorkaParameters.MAX_TDD_UNITS,
        R.string.closedloop_total_daily_dose, R.string.closedloop_total_daily_dose_summary
    );

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef = TextRef.AndroidRes(summaryResId)
    override val calculatedBySM: Boolean = false
    override val unitType: UnitType = UnitType.DOUBLE
}
