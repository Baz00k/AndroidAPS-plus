package app.aaps.plus.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

object HomeIcons {

    val Arrow by lazy { lines("Arrow", 2.8f, "M3 12h17M13 5l7 7-7 7") }
    val DoubleArrow by lazy { lines("DoubleArrow", 2.8f, "M4 7h15M13 1.500 19 7l-6 5.500M4 17h15M13 11.500 19 17l-6 5.500") }
    val Syringe by lazy { lines("Syringe", 2f, "M8.5 6.5h7V17h-7zM12 17v6M12 6.5V1.5M9 1.5h6M8.5 10h3M8.5 13.5h3", rotation = 45f) }
    val Calculator by lazy {
        lines(
            "Calculator", 2f,
            "M6 3h12a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM8 7h8v3H8z",
            "M8 14h.01M12 14h.01M16 14h.01M8 17.5h.01M12 17.5h.01M16 17.5h.01"
        )
    }
    val Target by lazy { lines("Target", 2f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M12 7.500a4.500 4.500 0 1 0 0 9a4.500 4.500 0 1 0 0-9z", filled = "M12 10.500a1.500 1.500 0 1 0 0 3a1.500 1.500 0 1 0 0-3z") }
    val QuickWizard by lazy { lines("QuickWizard", 2f, "M13 3 5 13.500h6L10 21l8-10.500h-6z") }
    val Automation by lazy { lines("Automation", 2f, "M4 4h6v6H4zM14 14h6v6h-6zM7 10v7h7") }
    val Scenes by lazy { lines("Scenes", 2f, "M4 10.500h16V20H4zM4 10.500 3.300 7 18.800 3.500 19.600 7zM9 5.700l2.500 3M14 4.600l2.500 3") }
    val OngoingScene by lazy { lines("OngoingScene", 2f, "M6 4h12a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H6a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z", filled = "M9.500 8v8l6.500-4z") }
    val InsulinAndCarbs by lazy { lines("InsulinAndCarbs", 2f, "M12 5v14M5 12h14") }

    /** Insulin that wears off. Not the syringe, which gives insulin. */
    val InsulinOnBoard by lazy { lines("InsulinOnBoard", 2f, "M4 4v16h16M8 6.500c4 0 4 9 11.500 9") }
    val TempBasal by lazy { lines("TempBasal", 2f, "M3 18h4V9h6v9h3v-5h5") }
    val CancelTempBasal by lazy { lines("CancelTempBasal", 2f, "M3 20h4v-8h6v8h8M16 4l5 5M21 4l-5 5") }
    val ExtendedBolus by lazy { lines("ExtendedBolus", 2f, "M4 20V5h4v8h12v7z") }
    val CancelExtendedBolus by lazy { lines("CancelExtendedBolus", 2f, "M4 20V5h4v8h12v7zM15 3.500l5 5M20 3.500l-5 5") }
    val Reservoir by lazy { lines("Reservoir", 2f, "M7 8h10v11a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2zM9.500 8V4h5v4M7 13h10") }
    val Cannula by lazy { lines("Cannula", 2f, "M4 9h16v4H4zM12 13v8M8 9V6h8v3") }
    val Sensor by lazy { lines("Sensor", 2f, "M12 9a3 3 0 1 0 0 6a3 3 0 1 0 0-6zM6.300 6.300a8 8 0 0 0 0 11.400M17.700 6.300a8 8 0 0 1 0 11.400") }
    val Battery by lazy { lines("Battery", 2f, "M8.500 5h7A1.500 1.500 0 0 1 17 6.500v13a1.500 1.500 0 0 1-1.500 1.500h-7A1.500 1.500 0 0 1 7 19.500v-13A1.500 1.500 0 0 1 8.500 5zM10 2.500h4M9.500 15h5") }
    val SiteRotation by lazy { lines("SiteRotation", 2f, "M19 12a7 7 0 1 1-2-4.900M17.200 3v4.200H13") }
    val BgCheck by lazy { lines("BgCheck", 2f, "M12 3.500c3.500 4.200 6 7.200 6 10.500a6 6 0 0 1-12 0c0-3.300 2.500-6.300 6-10.500z") }
    val Calibration by lazy { lines("Calibration", 2f, "M4 17a8 8 0 0 1 16 0zM12 17l3.500-5") }
    val CgmApp by lazy { lines("CgmApp", 2f, "M9 3h6a2 2 0 0 1 2 2v14a2 2 0 0 1-2 2H9a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2zM11 18h2") }
    val Note by lazy { lines("Note", 2f, "M6 3h9l4 4v14H6zM9 11h7M9 15h7") }
    val Exercise by lazy { lines("Exercise", 2f, "m8 9.500 4-2 2.500 3H18M12.500 8l-2 5 3.500 3v5M10 15l-2 3H4.500", filled = "M14.500 2.500a2 2 0 1 0 0 4a2 2 0 1 0 0-4z") }
    val Question by lazy { lines("Question", 2f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M9.500 9.700c0-3.200 5-3.200 5 0 0 2-2.500 2-2.500 4M12 16.700v.1") }
    val Announcement by lazy { lines("Announcement", 2f, "M4 10v4h3l8 4V6l-8 4zM18.500 9.500v5") }
    val History by lazy { lines("History", 2f, "M4 12a8 8 0 1 0 2.500-5.800L4 8.500M4 4v4.500h4.500M12 8v4.500l3 1.800") }
    val Treatments by lazy { lines("Treatments", 2f, "M9 6h11M9 12h11M9 18h11M4.500 6h.01M4.500 12h.01M4.500 18h.01") }
    val Statistics by lazy { lines("Statistics", 2f, "M5 20v-8M12 20V4M19 20v-5") }
    val Search by lazy { lines("Search", 2f, "M10.500 4a6.500 6.500 0 1 0 0 13a6.500 6.500 0 1 0 0-13zM15.300 15.300 20.500 20.500") }
    val Profile by lazy { lines("Profile", 2f, "M12 4a4 4 0 1 0 0 8a4 4 0 1 0 0-8zM4.500 20.500c.6-4 3.600-6 7.500-6s6.900 2 7.500 6z") }
    val InsulinSettings by lazy { lines("InsulinSettings", 2f, "M8 3h8v3H8zM9.500 6v2.500L7 11v8a2 2 0 0 0 2 2h6a2 2 0 0 0 2-2v-8l-2.500-2.500V6M10 15.500h4") }
    val Food by lazy { lines("Food", 2f, "M12 8c-2-2-7-1.500-7 4 0 5 3 8.500 5 8.500 1 0 1-.5 2-.5s1 .5 2 .5c2 0 5-3.500 5-8.500 0-5.500-5-6-7-4zM12 8c0-2.500 1-4 3-5") }
    val Pump by lazy { lines("Pump", 2f, "M5 6h14a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2zM7 10h6v4H7zM17 10.200h.01M17 13.800h.01") }
    val PatchPump by lazy { lines("PatchPump", 2f, "M8 5h8a5 5 0 0 1 0 10H8A5 5 0 0 1 8 5zM12 15v6M8 10h.01") }
    val AuthorizedClients by lazy { lines("AuthorizedClients", 2f, "M19 7V5H4v11h6M14 10h6v10h-6z") }
    val Objectives by lazy { lines("Objectives", 2f, "M6 21V4h11l-2 4 2 4H6") }
    val OpenLoop by lazy { lines("OpenLoop", 2.6f, "M16.500 4.200a9 9 0 1 1-9 0") }
    val LowSuspend by lazy { lines("LowSuspend", 2.6f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M12 7v9M8.500 12.500 12 16l3.500-3.500") }
    val SuperBolus by lazy { lines("SuperBolus", 2.6f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "m8.500 11.500 3.500-3.500 3.500 3.500M8.500 16l3.500-3.500 3.500 3.500") }

    /** The bar runs against the circle, which cuts it out. */
    val LoopDisabled by lazy { shape("LoopDisabled", "M12 1.500a10.500 10.500 0 1 0 0 21a10.500 10.500 0 1 0 0-21zM15.500 6.500l2 2l-9 9l-2-2z") }
    val TriangleUp by lazy { shape("TriangleUp", "M12 4 22 20H2z") }
    /** The triangle of an automatic bolus in the graph, and the same without its fill. */
    val SmbAllowed by lazy { lines("SmbAllowed", 3f, "M12 4 22 20H2z", filled = "M12 4 22 20H2z") }
    val SmbNotAllowed by lazy { lines("SmbNotAllowed", 3f, "M12 4 22 20H2z") }
    val TriangleDown by lazy { shape("TriangleDown", "M12 20 2 4h20z") }

    private fun builder(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)

    private fun lines(name: String, width: Float, vararg paths: String, filled: String? = null, rotation: Float = 0f): ImageVector = builder(name)
        .addGroup(rotate = rotation, pivotX = 12f, pivotY = 12f)
        .apply {
            for (path in paths) addPath(
                addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
            if (filled != null) addPath(addPathNodes(filled), fill = SolidColor(Color.Black))
        }
        .clearGroup()
        .build()

    private fun shape(name: String, path: String): ImageVector = builder(name).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}
