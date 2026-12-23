package app.aaps.plus.home.graph

import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.data.model.RM
import app.aaps.core.interfaces.overview.graph.BasalGraphData
import app.aaps.core.interfaces.overview.graph.RunningModeSegment
import app.aaps.core.interfaces.overview.graph.BgDataPoint
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.core.interfaces.overview.graph.BgType
import app.aaps.core.interfaces.overview.graph.BolusGraphPoint
import app.aaps.core.interfaces.overview.graph.BolusType
import app.aaps.core.interfaces.overview.graph.GraphDataPoint
import app.aaps.core.interfaces.overview.graph.CalibrationGraphPoint
import app.aaps.core.interfaces.overview.graph.ExtendedBolusGraphPoint
import app.aaps.core.interfaces.overview.graph.TherapyEventGraphPoint
import app.aaps.core.interfaces.overview.graph.TherapyEventType
import app.aaps.core.interfaces.overview.graph.TreatmentGraphData
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

internal class GraphDataTest {

    private val now = 1_800_000_000_000L

    private fun min(minutes: Int) = now + T.mins(minutes.toLong()).msecs()

    private fun bg(minutes: Int, value: Double) = BgDataPoint(min(minutes), value, BgRange.IN_RANGE, BgType.REGULAR)

    private fun data(
        readings: List<BgDataPoint>,
        buckets: List<BgDataPoint> = readings,
        forecast: LoopForecast? = null,
        lowMark: Double = 72.0,
        highMark: Double = 180.0,
        basal: BasalGraphData = BasalGraphData(emptyList(), emptyList(), 0.0),
        treatments: TreatmentGraphData = TreatmentGraphData(emptyList(), emptyList(), emptyList(), emptyList(), emptyList()),
        iob: List<GraphDataPoint> = emptyList(),
        runningModes: List<RunningModeSegment> = emptyList(),
        withOtherForecasts: Boolean = false,
        lanes: List<LaneSource> = emptyList()
    ) = graphData(
        now, lowMark, highMark, toMgdl = { if (it < 36) it * 18 else it }, readings, buckets, forecast, target = emptyList(), basal, treatments,
        insulinOnBoard = iob, carbsOnBoard = emptyList(), runningModes, withOtherForecasts, lanes
    )

    @Test
    fun `values made up for a gap are not drawn`() {
        val readings = listOf(bg(-3, 160.0), bg(-33, 100.0), bg(-38, 98.0))
        val buckets = listOf(bg(-3, 160.0), bg(-8, 150.0), bg(-13, 140.0), bg(-18, 130.0), bg(-23, 120.0), bg(-28, 110.0), bg(-33, 100.0), bg(-38, 98.0))
        assertThat(data(readings, buckets).glucose).containsExactly(
            listOf(GraphPoint(min(-38), 98.0), GraphPoint(min(-33), 100.0)),
            listOf(GraphPoint(min(-3), 160.0))
        ).inOrder()
    }

    @Test
    fun `one missed reading is not a gap, two are`() {
        assertThat(data(listOf(bg(-1, 100.0), bg(-11, 100.0))).glucose).hasSize(1)
        assertThat(data(listOf(bg(-1, 100.0), bg(-16, 100.0))).glucose).hasSize(2)
    }

    @Test
    fun `fewer than three readings are drawn although upstream makes no buckets of them`() {
        assertThat(data(listOf(bg(-1, 100.0), bg(-6, 101.0)), buckets = emptyList()).glucose.single()).hasSize(2)
    }

    @Test
    fun `values in mmol and marks in mg per dL are brought to one scale`() {
        val data = data(listOf(bg(-1, 10.0)), lowMark = 4.0, highMark = 180.0)
        assertThat(data.lastReading!!.value).isEqualTo(180.0)
        assertThat(data.lowMark).isEqualTo(72.0)
        assertThat(data.highMark).isEqualTo(180.0)
    }

    private val predictions = Predictions(IOB = listOf(100, 90), COB = listOf(100, 39), UAM = listOf(100, 120))

    @Test
    fun `the forecast counts carbs on board and keeps what lies below the sensor's lowest value`() {
        assertThat(data(listOf(bg(-1, 100.0)), forecast = LoopForecast(min(0), predictions)).forecast)
            .containsExactly(GraphPoint(min(0), 100.0), GraphPoint(min(5), 39.0)).inOrder()
        assertThat(data(listOf(bg(-1, 100.0)), forecast = LoopForecast(min(0), predictions.copy(COB = null))).forecast.last().value).isEqualTo(120.0)
    }

    @Test
    fun `there is no forecast from an old reading or an old loop run`() {
        val fresh = LoopForecast(min(-8), predictions)
        assertThat(data(listOf(bg(-8, 100.0)), forecast = fresh).forecast).isNotEmpty()
        assertThat(data(listOf(bg(-9, 100.0)), forecast = fresh).forecast).isEmpty()
        assertThat(data(listOf(bg(-9, 100.0))).old).isTrue()
        assertThat(data(listOf(bg(-1, 100.0)), forecast = fresh.copy(date = min(-9))).forecast).isEmpty()
        assertThat(data(emptyList(), forecast = fresh).forecast).isEmpty()
    }

    @Test
    fun `basal is known up to now, or to where upstream stopped`() {
        fun basalTo(end: Int) = data(emptyList(), basal = BasalGraphData(emptyList(), listOf(GraphDataPoint(min(-60), 1.0), GraphDataPoint(min(-30), 0.0), GraphDataPoint(min(end), 0.0)), 1.0)).basal
        val basal = basalTo(end = 120)
        assertThat(basal.at(min(-61))).isNull()
        assertThat(basal.at(min(-31))).isEqualTo(1.0)
        assertThat(basal.at(min(0))).isEqualTo(0.0)
        assertThat(basal.at(min(1))).isNull()
        assertThat(basalTo(end = -10).at(min(-5))).isNull()
    }

    @Test
    fun `no basal is given while the pump is suspended, only while it is`() {
        val rates = BasalGraphData(emptyList(), listOf(GraphDataPoint(min(-90), 1.0), GraphDataPoint(min(-50), 0.6), GraphDataPoint(min(120), 0.6)), 1.0)
        fun basal(vararg modes: RunningModeSegment) = data(emptyList(), basal = rates, runningModes = modes.toList()).basal
        val loop = RunningModeSegment(RM.Mode.CLOSED_LOOP, min(-90), min(-60))
        val suspended = RunningModeSegment(RM.Mode.SUSPENDED_BY_PUMP, min(-60), min(-20))
        val over = basal(loop, suspended, RunningModeSegment(RM.Mode.CLOSED_LOOP, min(-20), min(0)))
        assertThat(listOf(-61, -60, -50, -21, -20, 0).map { over.at(min(it)) }).containsExactly(1.0, 0.0, 0.0, 0.0, 0.6, 0.6).inOrder()

        // Upstream has not read the modes since 20 minutes ago.
        assertThat(basal(loop, suspended).at(min(0))).isEqualTo(0.0)
        // The basal goes on when the user suspends the loop.
        assertThat(basal(RunningModeSegment(RM.Mode.SUSPENDED_BY_USER, min(-90), min(0))).at(min(0))).isEqualTo(0.6)
    }

    @Test
    fun `a deleted bolus is not drawn`() {
        val deleted = BolusGraphPoint(min(-5), 2.0, BolusType.NORMAL, isValid = false, label = "2 U")
        val given = BolusGraphPoint(min(-6), 0.3, BolusType.SMB, isValid = true, label = "0.3 U")
        assertThat(data(emptyList(), treatments = TreatmentGraphData(listOf(deleted, given), emptyList(), emptyList(), emptyList(), emptyList())).boluses)
            .containsExactly(Bolus(min(-6), 0.3, automatic = true))
    }

    @Test
    fun `holding reads the values beside the finger with the time of the reading`() {
        val data = data(listOf(bg(-60, 90.0), bg(-55, 95.0), bg(-1, 120.0)), iob = listOf(GraphDataPoint(min(-57), 1.5), GraphDataPoint(min(-52), 1.4)))
            .copy(boluses = listOf(Bolus(min(-54), 2.0, automatic = false), Bolus(min(-40), 1.0, automatic = false)))
        assertThat(readOut(data, min(-54))).isEqualTo(
            ReadOut(min(-55), ahead = false, glucose = 95.0, insulinOnBoard = 1.5, boluses = listOf(Bolus(min(-54), 2.0, automatic = false)))
        )
    }

    @Test
    fun `holding a gap reads no glucose`() {
        val data = data(listOf(bg(-60, 90.0), bg(-1, 120.0)))
        assertThat(readOut(data, min(-30))).isEqualTo(ReadOut(min(-30), ahead = false, glucose = null))
    }

    @Test
    fun `holding the time ahead reads the forecast alone`() {
        val data = data(listOf(bg(-1, 100.0)), forecast = LoopForecast(min(0), Predictions(IOB = listOf(100, 110, 120))), iob = listOf(GraphDataPoint(min(0), 1.0), GraphDataPoint(min(5), 0.9)))
        assertThat(readOut(data, min(9))).isEqualTo(ReadOut(min(10), ahead = true, glucose = 120.0))
        assertThat(readOut(data, min(60)).glucose).isNull()
    }

    private val everyFiveMinutes = (-60..0 step 5).map { GraphPoint(min(it), 1.0) }

    private fun timesOf(kind: LaneKind, readings: List<BgDataPoint>) =
        data(readings, lanes = listOf(LaneSource(kind, listOf(everyFiveMinutes)))).lanes.single().runs.map { run -> run.map { (it.time - now) / 60_000 } }

    @Test
    fun `what is worked out from readings stops where they do, insulin goes on`() {
        val gap = listOf(bg(-60, 100.0), bg(-55, 100.0), bg(-50, 100.0), bg(-10, 100.0), bg(-5, 100.0), bg(0, 100.0))
        assertThat(timesOf(LaneKind.SENSITIVITY, gap)).containsExactly(listOf(-60L, -55L, -50L), listOf(-10L, -5L, 0L)).inOrder()
        assertThat(timesOf(LaneKind.IOB, gap).single()).hasSize(13)
        // Upstream repeats its last result after the last reading.
        assertThat(timesOf(LaneKind.DEVIATIONS, gap.take(3))).containsExactly(listOf(-60L, -55L, -50L))
        assertThat(timesOf(LaneKind.DEVIATIONS, emptyList())).isEmpty()
        assertThat(timesOf(LaneKind.IOB, emptyList()).single()).hasSize(13)
    }

    @Test
    fun `heart rates connect as upstream says, however rarely the watch sends them`() {
        val stretches = listOf(listOf(GraphPoint(min(-120), 60.0), GraphPoint(min(-90), 70.0)), listOf(GraphPoint(min(-85), 80.0)))
        assertThat(data(emptyList(), lanes = listOf(LaneSource(LaneKind.HEART_RATE, stretches))).lanes.single().runs).isEqualTo(stretches)
    }

    @Test
    fun `finger sticks and calibrations are kept apart, other events and deleted calibrations are not drawn`() {
        fun event(type: TherapyEventType, glucose: Double?) = TherapyEventGraphPoint(min(-20), type, "", 0, glucose)
        val treatments = TreatmentGraphData(
            emptyList(), emptyList(), emptyList(),
            listOf(event(TherapyEventType.FINGER_STICK, 6.0), event(TherapyEventType.MBG, null), event(TherapyEventType.EXERCISE, 9.0)),
            listOf(CalibrationGraphPoint(min(-10), 7.0, isValid = true, label = ""), CalibrationGraphPoint(min(-9), 8.0, isValid = false, label = ""))
        )
        assertThat(data(emptyList(), treatments = treatments).bloodGlucose)
            .containsExactly(BloodGlucose(min(-20), 108.0, calibration = false), BloodGlucose(min(-10), 126.0, calibration = true))
    }

    @Test
    fun `an extended bolus is read out for as long as it runs`() {
        val bolus = ExtendedBolusGraphPoint(min(-60), amount = 2.0, rate = 1.0, duration = T.mins(120).msecs(), label = "")
        val data = data(emptyList(), treatments = TreatmentGraphData(emptyList(), emptyList(), listOf(bolus), emptyList(), emptyList()))
        val expected = ExtendedBolus(min(-60), min(60), 2.0)
        assertThat(readOut(data, min(-30)).extendedBoluses).containsExactly(expected)
        assertThat(readOut(data, min(-70)).extendedBoluses).isEmpty()
    }

    @Test
    fun `the other forecasts are every one but the main, and only when wanted`() {
        val run = LoopForecast(min(0), predictions.copy(ZT = listOf(100, 80)))
        assertThat(data(listOf(bg(0, 100.0)), forecast = run).otherForecasts).isEmpty()
        val data = data(listOf(bg(0, 100.0)), forecast = run, withOtherForecasts = true)
        assertThat(data.otherForecasts.map { it.kind }).containsExactly(ForecastKind.UNANNOUNCED_MEAL, ForecastKind.INSULIN_ONLY, ForecastKind.ZERO_BASAL)
        assertThat(readOut(data, min(5)).otherForecasts).contains(ForecastKind.ZERO_BASAL to 80.0)
        assertThat(data(listOf(bg(-20, 100.0)), forecast = run, withOtherForecasts = true).otherForecasts).isEmpty()
    }

    @Test
    fun `holding a gap reads insulin, and says that sensitivity is not known`() {
        val sources = listOf(LaneSource(LaneKind.TOTAL_INSULIN, listOf(everyFiveMinutes)), LaneSource(LaneKind.SENSITIVITY, listOf(everyFiveMinutes)))
        assertThat(readOut(data(listOf(bg(-60, 90.0), bg(0, 120.0)), lanes = sources), min(-30)).lanes)
            .containsExactly(LaneKind.TOTAL_INSULIN to LaneValue(1.0), LaneKind.SENSITIVITY to null).inOrder()
    }
}
