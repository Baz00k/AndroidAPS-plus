package app.aaps.plus.closedloop

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.TextRef

enum class ClosedLoopBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    titleResId: Int,
    summaryResId: Int
) : BooleanPreferenceKey {

    UnannouncedMeals("closedloop_unannounced_meals", false, R.string.closedloop_unannounced_meals, R.string.closedloop_unannounced_meals_summary),
    Diagnostics("closedloop_diagnostics", false, R.string.closedloop_diagnostics, R.string.closedloop_diagnostics_summary);

    override val title: TextRef = TextRef.AndroidRes(titleResId)
    override val summary: TextRef = TextRef.AndroidRes(summaryResId)
}
