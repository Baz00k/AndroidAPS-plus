package app.aaps.plus.home.graph

import app.aaps.core.data.time.T
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class GraphWindowTest {

    private val now = 1_800_000_000_000L
    private val hour = T.hours(1).msecs()

    @Test
    fun `it follows the present until it is dragged, and then stays when time goes on`() {
        val window = GraphWindow(GraphRange.H6)
        assertThat(window.start(now + hour)).isEqualTo(now - 5 * hour)
        window.moveBy(-2 * hour, now)
        assertThat(window.live).isFalse()
        assertThat(window.start(now + hour)).isEqualTo(now - 8 * hour)
    }

    @Test
    fun `dragged back to the present it follows again`() {
        val window = GraphWindow(GraphRange.H6)
        window.moveBy(-2 * hour, now)
        assertThat(window.moveBy(3 * hour, now)).isEqualTo(2 * hour)
        assertThat(window.live).isTrue()
    }

    @Test
    fun `it stops where the data begins`() {
        val window = GraphWindow(GraphRange.H6)
        assertThat(window.moveBy(-30 * hour, now)).isEqualTo(-18 * hour)
        assertThat(GraphWindow(GraphRange.H24).moveBy(-hour, now)).isEqualTo(0)
    }

    @Test
    fun `another range keeps the middle of the past in view, and the present when live`() {
        val window = GraphWindow(GraphRange.H6)
        window.show(GraphRange.H3, now)
        assertThat(window.start(now)).isEqualTo(now - 3 * hour)
        window.show(GraphRange.H6, now)
        window.moveBy(-6 * hour, now)
        // It shows 12 h to 3 h ago. 4.5 h around the same middle, 7.5 h ago, start 9.75 h ago.
        window.show(GraphRange.H3, now)
        assertThat(window.start(now)).isEqualTo(now - 9 * hour - 45 * T.mins(1).msecs())
    }
}
