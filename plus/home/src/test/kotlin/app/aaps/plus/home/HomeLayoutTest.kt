package app.aaps.plus.home

import androidx.compose.ui.unit.dp
import app.aaps.plus.home.graph.plotHeightBesideValues
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test

/** Sizes are of the window without the bars and the camera. */
internal class HomeLayoutTest {

    @Test
    fun `a phone on its side has two columns, one held upright or a small part of the screen has not`() {
        for ((width, height) in listOf(863 to 388, 800 to 336, 640 to 336, 1200 to 750))
            assertWithMessage("$width x $height").that(isTwoColumns(width.dp, height.dp)).isTrue()
        for ((width, height) in listOf(412 to 860, 360 to 740, 412 to 400, 410 to 360, 600 to 900, 673 to 800))
            assertWithMessage("$width x $height").that(isTwoColumns(width.dp, height.dp)).isFalse()
    }

    @Test
    fun `tablets and the client keep upstream's home, a phone has ours`() {
        assertThat(keepsUpstreamHome(client = false, smallestWidthDp = 412)).isFalse()
        assertThat(keepsUpstreamHome(client = true, smallestWidthDp = 412)).isTrue()
        assertThat(keepsUpstreamHome(client = false, smallestWidthDp = 800)).isTrue()
    }

    @Test
    fun `beside the values the plot shares its height with a lane only while 150 dp are left to it`() {
        val line = 16.dp
        val withLanes = (100..500).map { plotHeightBesideValues(it.dp, lanes = 2, line).value }
        val alone = (100..500).map { plotHeightBesideValues(it.dp, lanes = 0, line).value }
        val shared = withLanes.indices.filter { withLanes[it] < alone[it] }
        assertThat(shared).isNotEmpty()
        assertThat(shared.minOf { withLanes[it] }).isEqualTo(150f)
        // Below that the plot has all of the height, also when a lane would fit under a flatter one.
        assertThat(withLanes.subList(0, shared.first())).isEqualTo(alone.subList(0, shared.first()))
    }
}
