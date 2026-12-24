package app.aaps.plus.home

import app.aaps.core.keys.interfaces.StringNonPreferenceKey

enum class HomeStringKey(override val key: String, override val defaultValue: String) : StringNonPreferenceKey {

    /** The actions in the bar, as a JSON array of [HomeEntry.key]. */
    BarActions("home_bar_actions", """["bolus_wizard"]"""),

    /** The graphs under the glucose graph, as a JSON array of [app.aaps.plus.home.graph.LaneKind.key]. */
    GraphLanes("home_graph_lanes", """["iob"]""")
}
