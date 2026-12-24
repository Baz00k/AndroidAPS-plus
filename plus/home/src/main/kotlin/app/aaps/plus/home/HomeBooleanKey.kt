package app.aaps.plus.home

import app.aaps.core.keys.interfaces.BooleanNonPreferenceKey

enum class HomeBooleanKey(override val key: String, override val defaultValue: Boolean) : BooleanNonPreferenceKey {

    OtherForecasts("home_other_forecasts", false)
}
