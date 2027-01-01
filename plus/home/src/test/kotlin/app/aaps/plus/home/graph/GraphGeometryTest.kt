package app.aaps.plus.home.graph

import app.aaps.core.data.time.T
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Drawn on round numbers: 6 h of past and 3 h ahead on 900 px give 100 px an hour, and 40 to 250 mg/dL on 210 px give
 * 1 px per mg/dL. The strip begins 24 h ago, so now is at 2400 px, and the line of 250 is at 10 px.
 */
internal class GraphGeometryTest {

    private val now = 1_800_000_000_000L
    private val layout = GraphLayout(plotWidth = 900f, plotTop = 10f, plotHeight = 210f, basalTop = 250f, basalHeight = 22f, markerHalfWidth = 6f, labelGap = 8f, otherMarkerGap = 6f)
    private val time = TimeScale(now - T.hours(24).msecs(), GraphRange.H6, layout.plotWidth)
    private val scale = GlucoseScale(250.0, layout)

    private fun min(minutes: Int) = now + T.mins(minutes.toLong()).msecs()
    private fun point(minutes: Int, value: Double) = GraphPoint(min(minutes), value)
    private fun data(vararg runs: List<GraphPoint>) = GraphData(now, lowMark = 72.0, highMark = 180.0, glucose = runs.toList())

    @Test
    fun `readings lie at their time and value`() {
        assertThat(glucoseLines(data(listOf(point(-60, 100.0), point(-54, 110.0), point(-48, 90.0))), time, scale)).containsExactly(
            ZoneLine(GlucoseZone.IN_RANGE, listOf(PlotPoint(2300f, 160f), PlotPoint(2310f, 150f), PlotPoint(2320f, 170f)))
        )
    }

    @Test
    fun `the line changes where it crosses a limit, also twice between two readings`() {
        assertThat(glucoseLines(data(listOf(point(-12, 170.0), point(-6, 190.0))), time, scale)).containsExactly(
            ZoneLine(GlucoseZone.IN_RANGE, listOf(PlotPoint(2380f, 90f), PlotPoint(2385f, 80f))),
            ZoneLine(GlucoseZone.HIGH, listOf(PlotPoint(2385f, 80f), PlotPoint(2390f, 70f)))
        ).inOrder()
        assertThat(glucoseLines(data(listOf(point(-12, 190.0), point(-6, 60.0))), time, scale).map { it.zone })
            .containsExactly(GlucoseZone.HIGH, GlucoseZone.IN_RANGE, GlucoseZone.LOW).inOrder()
    }

    @Test
    fun `a value on a limit is in range`() {
        assertThat(glucoseLines(data(listOf(point(-10, 180.0), point(-5, 180.0))), time, scale).single().zone).isEqualTo(GlucoseZone.IN_RANGE)
        assertThat(glucoseLines(data(listOf(point(-10, 72.0), point(-5, 72.0))), time, scale).single().zone).isEqualTo(GlucoseZone.IN_RANGE)
    }

    @Test
    fun `nothing connects the two sides of a gap`() {
        assertThat(glucoseLines(data(listOf(point(-120, 100.0)), listOf(point(-60, 200.0), point(-54, 200.0))), time, scale)).containsExactly(
            ZoneLine(GlucoseZone.IN_RANGE, listOf(PlotPoint(2200f, 160f))),
            ZoneLine(GlucoseZone.HIGH, listOf(PlotPoint(2300f, 60f), PlotPoint(2310f, 60f)))
        ).inOrder()
    }

    @Test
    fun `a reading above 400 fits on the graph`() {
        val high = data(listOf(point(-60, 412.0), point(-55, 412.0)))
        val top = scaleTop(high, min(-360), min(180), mmol = false)
        assertThat(top).isEqualTo(450.0)
        assertThat(GlucoseScale(top, layout).y(450.0)).isEqualTo(10f)
        // (450 - 412) / (450 - 40) of 210 px below the top
        assertThat(glucoseLines(high, time, GlucoseScale(top, layout)).single().points.first().y).isWithin(0.01f).of(29.46f)
    }

    @Test
    fun `the scale follows what is in view`() {
        val data = data(listOf(point(-600, 300.0)), listOf(point(-60, 120.0)))
        assertThat(scaleTop(data, min(-360), min(180), mmol = false)).isEqualTo(250.0)
        assertThat(scaleTop(data, min(-660), min(-120), mmol = false)).isEqualTo(350.0)
        assertThat(scaleTop(data().copy(forecast = listOf(point(60, 320.0))), min(-360), min(180), mmol = false)).isEqualTo(350.0)
    }

    @Test
    fun `in mmol the scale ends at whole mmol`() {
        assertThat(scaleTop(data(), min(-360), min(180), mmol = true) / 18.01559).isWithin(1e-9).of(14.0)
        assertThat(scaleTop(data(listOf(point(-60, 270.0))), min(-360), min(180), mmol = true) / 18.01559).isWithin(1e-9).of(16.0)
    }

    @Test
    fun `below 40 is drawn on the bottom line`() {
        assertThat(scale.y(40.0)).isEqualTo(220f)
        assertThat(scale.y(39.0)).isEqualTo(220f)
    }

    @Test
    fun `without readings there is a scale and no line`() {
        assertThat(scaleTop(data(), min(-360), min(180), mmol = false)).isEqualTo(250.0)
        assertThat(glucoseLines(data(), time, scale)).isEmpty()
        assertThat(data().lastReading).isNull()
    }

    @Test
    fun `only old readings stay at their own time, before the view`() {
        val old = data(listOf(point(-480, 100.0), point(-474, 100.0)))
        assertThat(glucoseLines(old, time, scale).single().points.map { it.x }).containsExactly(1600f, 1610f).inOrder()
        assertThat(time.x(GraphWindow(GraphRange.H6).start(now))).isEqualTo(1800f)
    }

    @Test
    fun `the forecast starts after now and stops at the edge`() {
        val data = data().copy(forecast = listOf(point(-2, 100.0), point(3, 101.0), point(8, 102.0), point(180, 140.0), point(185, 141.0)))
        assertThat(data.visibleForecast(until = min(180))).containsExactly(point(8, 102.0), point(180, 140.0)).inOrder()
    }

    private val warsaw = ZoneId.of("Europe/Warsaw")

    private fun marks(from: String, hours: Long, every: Int): List<Pair<Int, Float>> {
        val start = ZonedDateTime.parse(from).toInstant().toEpochMilli()
        val time = TimeScale(start, GraphRange.H6, layout.plotWidth)
        return hourMarks(start, start + T.hours(hours).msecs(), every, warsaw, time).map { Instant.ofEpochMilli(it.time).atZone(warsaw).hour to it.x }
    }

    @Test
    fun `the hour that comes twice in autumn is as long as any other`() {
        assertThat(marks("2026-10-25T01:00:00+02:00", hours = 4, every = 1)).containsExactly(1 to 0f, 2 to 100f, 2 to 200f, 3 to 300f, 4 to 400f).inOrder()
    }

    @Test
    fun `the hour that is left out in spring leaves no hole`() {
        assertThat(marks("2026-03-29T00:30:00+01:00", hours = 4, every = 1)).containsExactly(1 to 50f, 3 to 150f, 4 to 250f, 5 to 350f).inOrder()
    }

    /** [from] and [to] are minutes from now. */
    private fun target(from: Int, to: Int, low: Double, high: Double = low) = TargetSpan(min(from), min(to), low, high)
    private fun targetOf(vararg spans: TargetSpan) = targetLines(data().copy(target = spans.toList()), time, scale)

    @Test
    fun `the target is one line that steps to a temporary target and back when that ends, also ahead of now`() {
        assertThat(targetOf(target(-60, -30, 100.0), target(-30, 30, 140.0), target(30, 60, 100.0))).containsExactly(
            listOf(PlotPoint(2300f, 160f), PlotPoint(2350f, 160f), PlotPoint(2350f, 120f), PlotPoint(2450f, 120f), PlotPoint(2450f, 160f), PlotPoint(2500f, 160f))
        )
    }

    @Test
    fun `a target range is drawn at its middle`() {
        assertThat(targetOf(target(-60, 60, 80.0, 140.0))).containsExactly(listOf(PlotPoint(2300f, 150f), PlotPoint(2500f, 150f)))
    }

    @Test
    fun `the target line stops where no target is known`() {
        assertThat(targetOf(target(-120, -60, 100.0), target(-30, 0, 100.0))).containsExactly(
            listOf(PlotPoint(2200f, 160f), PlotPoint(2300f, 160f)), listOf(PlotPoint(2350f, 160f), PlotPoint(2400f, 160f))
        ).inOrder()
        assertThat(targetOf()).isEmpty()
    }

    @Test
    fun `a temporary target that replaces another is one step from it, whatever applied in the milliseconds between`() {
        val replaced = targetOf(target(-60, -30, 140.0), TargetSpan(min(-30), min(-30) + 40, 100.0, 100.0), TargetSpan(min(-30) + 40, min(0), 80.0, 80.0))
        assertThat(replaced.single().map { it.y }).containsExactly(120f, 120f, 180f, 180f).inOrder()
    }

    @Test
    fun `stretches of the target a millisecond apart or over each other are joined with an upright step`() {
        for (offBy in listOf(-1L, 1L)) {
            val line = targetOf(target(-60, -30, 100.0), TargetSpan(min(-30) + offBy, min(0), 140.0, 140.0)).single()
            assertThat(line.map { it.y }).containsExactly(160f, 160f, 120f, 120f).inOrder()
            assertThat(line[1].x).isEqualTo(line[2].x)
        }
    }

    @Test
    fun `in mmol the target lies where its value is on that scale`() {
        val top = scaleTop(data(), min(-360), min(180), mmol = true)
        // 5.5 mmol/L is 99.09 mg/dL, of the 252.22 that are 14 mmol/L.
        val line = targetLines(data().copy(target = listOf(target(-60, 0, 99.0857))), time, GlucoseScale(top, layout)).single()
        assertThat(line.first().y).isWithin(0.01f).of(10f + (252.2183f - 99.0857f) / 212.2183f * 210f)
    }

    @Test
    fun `basal is drawn in steps, with the time without any`() {
        val data = data().copy(basal = Steps(listOf(point(-120, 2.0), point(-60, 0.0), point(-30, 1.0)), until = now))
        val shape = basalShape(data, time, layout)
        assertThat(shape.rate).containsExactly(
            PlotPoint(2200f, 252f), PlotPoint(2300f, 252f), PlotPoint(2300f, 272f), PlotPoint(2350f, 272f), PlotPoint(2350f, 262f), PlotPoint(2400f, 262f)
        ).inOrder()
        assertThat(shape.stopped).containsExactly(2300f to 2350f)
    }

    @Test
    fun `only zero basal is drawn on the axis`() {
        val shape = basalShape(data().copy(basal = Steps(listOf(point(-60, 0.0)), until = now)), time, layout)
        assertThat(shape.rate.map { it.y }).containsExactly(272f, 272f)
    }

    @Test
    fun `labels do not cover each other, a marker or the line of now`() {
        fun left(vararg entries: Pair<Int, Double>, nowX: Float = 2400f) =
            placeMarkers(entries.map { (at, amount) -> Triple(min(at), amount, "$amount") }, time, layout, nowX) { 40f }.associate { it.label to it.labelLeft }
        assertThat(left(-120 to 5.0)).containsExactly("5.0", 2208f)
        assertThat(left(-24 to 5.0)).containsExactly("5.0", 2360f - 48f)
        // 20 px apart, with labels of 40 px: the one between the others has no room.
        assertThat(left(-120 to 5.0, -108 to 2.0, -96 to 1.0)).containsExactly("5.0", 2152f, "2.0", null, "1.0", 2248f)
        // Both fit only when the larger one goes left: 80 px apart, and the smaller has now on its right.
        assertThat(left(-72 to 5.0, -24 to 2.0)).containsExactly("5.0", 2232f, "2.0", 2312f)
        // Between markers 100 px apart two labels of 40 px would read as one number, with 4 px between them.
        assertThat(left(-120 to 5.0, -60 to 2.0, nowX = 2320f)).containsExactly("5.0", 2152f, "2.0", 2252f)
    }

    @Test
    fun `an amount stands clearly nearer to its own marker than to another`() {
        fun left(apart: Float, vararg amounts: Double) = placeMarkers(amounts.mapIndexed { i, amount -> Triple(time.time(2000f + i * apart), amount, "$amount") }, time, layout, nowX = 2400f) { 28f }
            .associate { it.label to it.labelLeft?.let { left -> Math.round(left - 2000f) } }
        // 43 px apart, on the right of the first a label of 28 px would touch the second marker.
        assertThat(left(43f, 5.0, 2.0)).containsExactly("5.0", -36, "2.0", 51)
        assertThat(left(43f, 2.0, 5.0)).containsExactly("2.0", -36, "5.0", 51)
        // 8 + 28 px of label, 6 of air and 6 of the marker: just enough.
        assertThat(left(48.1f, 5.0, 2.0)).containsExactly("5.0", 8, "2.0", 56)
        // The middle one has no side left.
        assertThat(left(43f, 5.0, 1.0, 2.0)).containsExactly("5.0", -36, "1.0", null, "2.0", 94)
    }

    @Test
    fun `an extended bolus is as long as it takes, solid as far as it is given`() {
        assertThat(extendedShape(ExtendedBolus(min(-60), min(60), 2.0), now, time)).isEqualTo(ExtendedShape(left = 2300f, given = 2400f, right = 2500f))
        assertThat(extendedShape(ExtendedBolus(min(-120), min(-60), 2.0), now, time)).isEqualTo(ExtendedShape(left = 2200f, given = 2300f, right = 2300f))
    }

    @Test
    fun `a finger stick or another forecast above the scale raises it`() {
        assertThat(scaleTop(data().copy(bloodGlucose = listOf(BloodGlucose(min(-60), 320.0, calibration = false))), min(-360), min(180), mmol = false)).isEqualTo(350.0)
        assertThat(scaleTop(data().copy(otherForecasts = listOf(OtherForecast(ForecastKind.CARBS, listOf(point(60, 320.0))))), min(-360), min(180), mmol = false)).isEqualTo(350.0)
    }
}
