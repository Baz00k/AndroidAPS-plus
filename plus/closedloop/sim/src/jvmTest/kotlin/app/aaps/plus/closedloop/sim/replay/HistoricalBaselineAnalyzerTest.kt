package app.aaps.plus.closedloop.sim.replay

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.EB
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.model.data.TargetBlock
import app.aaps.plus.closedloop.sim.data.DataGapKind
import app.aaps.plus.closedloop.sim.data.DatasetAuditor
import app.aaps.plus.closedloop.sim.data.DatasetSource
import app.aaps.plus.closedloop.sim.data.DatedProfile
import app.aaps.plus.closedloop.sim.data.HistoricalDataset
import app.aaps.plus.closedloop.sim.data.ProfileSchedule
import app.aaps.plus.closedloop.sim.data.TimeSpan
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.time.Instant

class HistoricalBaselineAnalyzerTest {

    private val start = Instant.parse("2024-06-10T00:00:00Z").toEpochMilli()
    private val hour = 3_600_000L
    private val day = 24 * hour
    private val insulin = ICfg("rapid", peak = 75, dia = 5.0, concentration = 1.0)
    private val profile = ProfileSchedule(
        "flat", listOf(Block(day, 1.0)), listOf(Block(day, 50.0)), listOf(Block(day, 10.0)), listOf(TargetBlock(day, 100.0, 100.0)), GlucoseUnit.MGDL, insulin
    )

    private fun gv(time: Long, value: Double, valid: Boolean = true) =
        GV(timestamp = time, value = value, isValid = valid, raw = null, trendArrow = TrendArrow.FLAT, noise = null, sourceSensor = SourceSensor.DEXCOM_G6)

    private fun glucose(days: Int, value: (Long) -> Double) = (0 until days * 288).map { gv(start + it * 300_000L, value(it / 288L)) }
    private fun bolus(time: Long, units: Double, type: BS.Type, valid: Boolean = true) = BS(timestamp = time, amount = units, type = type, isValid = valid, iCfg = insulin)

    private fun dataset(
        days: Int, glucose: List<GV>, boluses: List<BS> = emptyList(), carbs: List<CA> = emptyList(), tempBasals: List<TB> = emptyList(),
        extended: List<EB> = emptyList(), zone: String = "UTC", startMs: Long = start
    ) = HistoricalDataset(
        DatasetSource.SYNTHETIC, "hand-made", zone, startMs, startMs + days * day, glucose, boluses, carbs, tempBasals, extended, staticProfiles = listOf(DatedProfile(0L, profile))
    )

    @Test
    fun `metrics are split by whether carbs were entered`() {
        val carbs = listOf(
            CA(timestamp = start + 8 * hour, duration = 0L, amount = 45.0),
            CA(timestamp = start + day + 8 * hour, duration = 0L, amount = 60.0, isValid = false)
        )
        val report = HistoricalBaselineAnalyzer.analyzeByDay(dataset(2, glucose(2) { if (it == 0L) 120.0 else 260.0 }, carbs = carbs))

        assertThat(report.periods.map { it.label }).containsExactly("2024-06-10", "2024-06-11").inOrder()
        assertThat(report.announcedCarbs.metrics!!.tirPct).isEqualTo(100.0)
        assertThat(report.announcedCarbs.carbGrams).isEqualTo(45.0)
        assertThat(report.zeroCarbs.metrics!!.tar250Pct).isEqualTo(100.0)
        assertThat(report.window.metrics!!.tirPct).isEqualTo(50.0)
        assertThat(report.audit.gaps(DataGapKind.ZERO_CARB_WINDOW).single().detail).contains("2024-06-11")
        assertThat(report.audit.gaps(DataGapKind.INVALID_RECORDS_EXCLUDED).single().count).isEqualTo(1)
    }

    @Test
    fun `insulin adds up from schedule, temporary basals and boluses`() {
        val report = HistoricalBaselineAnalyzer.analyzeByDay(
            dataset(
                1, glucose(1) { 120.0 },
                boluses = listOf(
                    bolus(start + hour, 4.0, BS.Type.NORMAL), bolus(start + 2 * hour, 0.5, BS.Type.SMB), bolus(start + 3 * hour, 0.7, BS.Type.PRIMING),
                    bolus(start + 4 * hour, 9.0, BS.Type.NORMAL, valid = false)
                ),
                tempBasals = listOf(
                    TB(timestamp = start + 6 * hour, type = TB.Type.NORMAL, isAbsolute = true, rate = 3.0, duration = 2 * hour),
                    // Cuts the first one after an hour; 150% of 1 U/h for the next hour.
                    TB(timestamp = start + 7 * hour, type = TB.Type.NORMAL, isAbsolute = false, rate = 150.0, duration = hour),
                    TB(timestamp = start + 10 * hour, type = TB.Type.PUMP_SUSPEND, isAbsolute = true, rate = 0.0, duration = 2 * hour)
                ),
                extended = listOf(
                    EB(timestamp = start + 14 * hour, duration = 2 * hour, amount = 1.0),
                    EB(timestamp = start + 18 * hour, duration = hour, amount = 0.5, isEmulatingTempBasal = true)
                )
            )
        ).window.insulin

        // 24 h at 1 U/h, +2 U and +0.5 U above it, -2 U while suspended, +0.5 U from the emulated temporary basal.
        assertThat(report.basalUnits).isWithin(1e-6).of(25.0)
        assertThat(report.bolusUnits).isEqualTo(4.0)
        assertThat(report.smbUnits).isEqualTo(0.5)
        assertThat(report.extendedUnits).isWithin(1e-6).of(1.0)
        assertThat(report.basalUnknownMinutes).isEqualTo(0)
    }

    @Test
    fun `sufficiency needs both 14 days and 70 percent`() {
        fun sufficient(days: Int, keepOf10: Int) =
            HistoricalBaselineAnalyzer.analyzeByWeek(dataset(days, glucose(days) { 120.0 }.filterIndexed { i, _ -> (i / 12) % 10 < keepOf10 })).window.cgm.attdSufficient
        assertThat(sufficient(14, 10)).isTrue()
        assertThat(sufficient(13, 10)).isFalse()
        assertThat(sufficient(14, 8)).isTrue()
        assertThat(sufficient(14, 6)).isFalse()
    }

    @Test
    fun `gaps are measured from the window edges and between readings`() {
        val readings = listOf(20, 25, 35, 40, 56).map { gv(start + it * 60_000L, 120.0) }
        val coverage = DatasetAuditor.coverage(readings, start, start + 60 * 60_000L)
        assertThat(coverage.gapsOver7Min).isEqualTo(3)
        assertThat(coverage.gapsOver15Min).isEqualTo(2)
        assertThat(coverage.longestGapMinutes).isEqualTo(20.0)
        // 5 min for each reading but the last, which has 4 min left.
        assertThat(coverage.activePct).isEqualTo(40.0)
    }

    @Test
    fun `a one-minute sensor weighs no more than a five-minute one`() {
        val minutely = (0 until 720).map { gv(start + it * 60_000L, 300.0) }
        val fiveMinutely = (144 until 288).map { gv(start + it * 300_000L, 120.0) }
        val metrics = HistoricalBaselineAnalyzer.analyzeByDay(dataset(1, minutely + fiveMinutely)).window.metrics!!
        assertThat(metrics.tirPct).isEqualTo(50.0)
    }

    @Test
    fun `sensor error codes and invalid readings never reach the metrics`() {
        val readings = glucose(1) { 120.0 } + gv(start + 60_000L, 5.0) + gv(start + 120_000L, 900.0) + gv(start + 180_000L, 40.0, valid = false)
        val report = HistoricalBaselineAnalyzer.analyzeByDay(dataset(1, readings))
        val metrics = report.window.metrics!!
        assertThat(metrics.minMgdl).isEqualTo(120.0)
        assertThat(metrics.maxMgdl).isEqualTo(120.0)
        assertThat(report.audit.gaps(DataGapKind.CGM_OUT_OF_RANGE_EXCLUDED).single().count).isEqualTo(2)
    }

    @Test
    fun `a period without readings has no metrics`() {
        val report = HistoricalBaselineAnalyzer.analyze(dataset(2, glucose(1) { 120.0 }), listOf(TimeSpan("empty", start + day, start + 2 * day)))
        assertThat(report.periods.single().metrics).isNull()
        assertThat(ReportMarkdown.baseline(report)).contains("| empty | 0.0 | - |")
    }

    @Test
    fun `local days follow the clock change`() {
        val from = Instant.parse("2024-03-29T23:00:00Z").toEpochMilli()
        val report = HistoricalBaselineAnalyzer.analyzeByDay(dataset(3, emptyList(), zone = "Europe/Prague", startMs = from))
        assertThat(report.periods.map { (it.endMs - it.startMs) / hour }).containsExactly(24L, 23L, 24L, 1L).inOrder()
        assertThat(report.periods.map { it.label }.take(2)).containsExactly("2024-03-30", "2024-03-31").inOrder()
    }
}
