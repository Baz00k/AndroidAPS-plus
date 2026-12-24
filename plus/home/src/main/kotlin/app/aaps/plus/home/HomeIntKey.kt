package app.aaps.plus.home

import app.aaps.core.keys.interfaces.IntNonPreferenceKey

enum class HomeIntKey(override val key: String, override val defaultValue: Int) : IntNonPreferenceKey {

    GraphHours("home_graph_hours", 6)
}
