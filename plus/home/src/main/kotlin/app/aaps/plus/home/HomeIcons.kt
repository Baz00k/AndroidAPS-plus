package app.aaps.plus.home

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

internal object HomeIcons {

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
    val OpenLoop by lazy { lines("OpenLoop", 2.6f, "M16.500 4.200a9 9 0 1 1-9 0") }
    val LowSuspend by lazy { lines("LowSuspend", 2.6f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "M12 7v9M8.500 12.500 12 16l3.500-3.500") }
    val SuperBolus by lazy { lines("SuperBolus", 2.6f, "M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18z", "m8.500 11.500 3.500-3.500 3.500 3.500M8.500 16l3.500-3.500 3.500 3.500") }

    /** The bar runs against the circle, which cuts it out. */
    val LoopDisabled by lazy { shape("LoopDisabled", "M12 1.500a10.500 10.500 0 1 0 0 21a10.500 10.500 0 1 0 0-21zM15.500 6.500l2 2l-9 9l-2-2z") }
    val TriangleUp by lazy { shape("TriangleUp", "M12 4 22 20H2z") }
    val TriangleDown by lazy { shape("TriangleDown", "M12 20 2 4h20z") }

    private fun builder(name: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)

    private fun lines(name: String, width: Float, vararg paths: String, rotation: Float = 0f): ImageVector = builder(name)
        .addGroup(rotate = rotation, pivotX = 12f, pivotY = 12f)
        .apply {
            for (path in paths) addPath(
                addPathNodes(path),
                stroke = SolidColor(Color.Black),
                strokeLineWidth = width,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
        .clearGroup()
        .build()

    private fun shape(name: String, path: String): ImageVector = builder(name).addPath(addPathNodes(path), fill = SolidColor(Color.Black)).build()
}
