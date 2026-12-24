package app.aaps.plus.home.graph

import app.aaps.core.data.time.T
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class LaneTest {

    private val now = 1_800_000_000_000L

    private fun min(minutes: Int) = now + T.mins(minutes.toLong()).msecs()
    private fun lane(kind: LaneKind, vararg values: Double) = Lane(kind, listOf(values.mapIndexed { i, value -> GraphPoint(min(-5 * i), value) }.reversed()))
    private fun scale(lane: Lane, mmol: Boolean = false) = laneScale(lane, min(-360), now, mmol)!!

    @Test
    fun `amounts are measured from zero, and go below it only when they do`() {
        assertThat(scale(lane(LaneKind.IOB, 3.4, 0.2))).isEqualTo(LaneScale(bottom = 0.0, top = 4.0, base = 0.0))
        assertThat(scale(lane(LaneKind.IOB, 0.1))).isEqualTo(LaneScale(bottom = 0.0, top = 1.0, base = 0.0))
        val negative = scale(lane(LaneKind.IOB, 3.4, -0.42))
        assertThat(negative.bottom).isWithin(1e-9).of(-0.5)
        // 4 of the 4.5 U lie above zero.
        assertThat(negative.depth(0.0)).isWithin(1e-5f).of(4 / 4.5f)
    }

    @Test
    fun `no change is in the middle, for a ratio at 100 percent and for a signed value at zero`() {
        assertThat(scale(lane(LaneKind.SENSITIVITY, 108.0, 95.0))).isEqualTo(LaneScale(70.0, 130.0, 100.0))
        assertThat(scale(lane(LaneKind.SENSITIVITY, 145.0))).isEqualTo(LaneScale(50.0, 150.0, 100.0))
        assertThat(scale(lane(LaneKind.DEVIATIONS, 3.0, -14.0))).isEqualTo(LaneScale(-20.0, 20.0, 0.0))
    }

    @Test
    fun `glucose is scaled in the user's unit`() {
        // 36 mg/dL are 2.0 mmol/L.
        val scale = scale(lane(LaneKind.DEVIATIONS, 36.0), mmol = true)
        assertThat(scale.top).isWithin(1e-9).of(2.0)
        assertThat(scale(lane(LaneKind.SENSITIVITY, 108.0), mmol = true)).isEqualTo(LaneScale(70.0, 130.0, 100.0))
    }

    @Test
    fun `a value that never nears zero uses the height of its lane`() {
        assertThat(scale(lane(LaneKind.HEART_RATE, 62.0, 118.0))).isEqualTo(LaneScale(60.0, 120.0, 60.0))
        val flat = scale(lane(LaneKind.ISF, 50.0))
        assertThat(flat.bottom).isAtMost(50.0)
        assertThat(flat.top).isGreaterThan(50.0)
    }

    @Test
    fun `only what is in view decides, and nothing in view gives no scale`() {
        val lane = Lane(LaneKind.IOB, listOf(listOf(GraphPoint(min(-600), 9.0)), listOf(GraphPoint(min(-10), 1.5))))
        assertThat(scale(lane).top).isEqualTo(2.0)
        assertThat(laneScale(lane, min(-300), min(-60), mmol = false)).isNull()
        assertThat(laneScale(Lane(LaneKind.IOB, emptyList()), min(-360), now, mmol = false)).isNull()
    }

    @Test
    fun `steps are of the five minutes they count, other values of their moment`() {
        assertThat(lane(LaneKind.STEPS, 0.0, 120.0).at(min(-1))!!.value).isEqualTo(120.0)
        assertThat(lane(LaneKind.IOB, 1.0, 2.0).at(min(-1))!!.value).isEqualTo(1.0)
        assertThat(lane(LaneKind.IOB, 1.0).at(min(-6))).isNull()
    }

    @Test
    fun `the user's lanes are kept in their order`() {
        val chosen = GraphChoices(listOf(LaneKind.COB, LaneKind.IOB)).with(LaneKind.STEPS).moved(LaneKind.STEPS, -1)
        assertThat(lanesFromJson(lanesToJson(chosen.lanes))).containsExactly(LaneKind.COB, LaneKind.STEPS, LaneKind.IOB).inOrder()
        assertThat(chosen.moved(LaneKind.COB, -1)).isEqualTo(chosen)
        assertThat(lanesFromJson(lanesToJson(emptyList()))).isEmpty()
    }

    @Test
    fun `a lane this version does not know is left out, and an unreadable choice shows insulin on board`() {
        assertThat(lanesFromJson("""["cob","from_the_future","cob"]""")).containsExactly(LaneKind.COB)
        assertThat(lanesFromJson("")).containsExactly(LaneKind.IOB)
    }
}
