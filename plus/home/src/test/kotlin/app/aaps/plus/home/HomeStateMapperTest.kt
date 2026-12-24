package app.aaps.plus.home

import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.plus.home.graph.GraphPoint
import app.aaps.ui.compose.main.MainUiState
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import java.util.Locale

internal class HomeStateMapperTest {

    private val now = 1_800_000_000_000L

    private fun reading(ageMs: Long, text: String = "62", range: BgRange = BgRange.LOW, delta: String? = "-8", arrow: TrendArrow? = TrendArrow.SINGLE_DOWN, outdated: Boolean = false) =
        BgInfoData(
            bgValue = 0.0, bgText = text, bgRange = range, isOutdated = outdated, timestamp = now - ageMs, trendArrow = arrow, trendDescription = "",
            delta = null, deltaText = delta, shortAvgDelta = null, shortAvgDeltaText = null, longAvgDelta = null, longAvgDeltaText = null
        )

    private fun state(
        bgInfo: BgInfoData? = reading(ageMs = 0),
        units: GlucoseUnit = GlucoseUnit.MGDL,
        forecast: List<GraphPoint> = emptyList(),
        insulin: InsulinParts? = InsulinParts(1.62, -0.2),
        scene: ActiveSceneState? = null,
        main: MainUiState = MainUiState(isProfileLoaded = true)
    ) = homeState(
        now = now, units = units, bgInfo = bgInfo, forecast = forecast, fromMgdl = { if (units == GlucoseUnit.MMOL) "%.1f".format(Locale.US, it / 18) else "%.0f".format(it) }, insulin = insulin, carbs = Carbs(null, null), therapy = unknownTherapy, pump = PumpFacts(initialized = true, suspended = false), actions = exampleActions, main = main,
        activeScene = scene, sceneExpired = false, notifications = emptyList(), hasCgmApp = true, hasSourceScreen = true, toFix = 0
    )

    @Test
    fun `a scene started after the clock last ticked has its whole duration left`() {
        val scene = ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now + T.secs(20).msecs(), durationMs = T.mins(60).msecs())
        assertThat(state(scene = scene).scene).isEqualTo(RunningScene("Sport", minutesLeft = 60))
    }

    @Test
    fun `the last minute of a scene counts as one`() {
        val scene = ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now - T.mins(59).msecs() - 1, durationMs = T.mins(60).msecs())
        assertThat(state(scene = scene).scene).isEqualTo(RunningScene("Sport", minutesLeft = 1))
    }

    @Test
    fun `a reading is current until it is nine minutes old`() {
        assertThat(state(reading(ageMs = T.mins(9).msecs() - 1)).glucose)
            .isEqualTo(Glucose.Current("62", GlucoseUnitLabel.MGDL, ageMinutes = 8, GlucoseRange.LOW, Trend.FALLING, change = "−8"))
        assertThat(state(reading(ageMs = T.mins(9).msecs())).glucose)
            .isEqualTo(Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = 9, hasCgmApp = true))
    }

    @Test
    fun `a reading upstream calls outdated is old`() {
        assertThat(state(reading(ageMs = T.mins(8).msecs(), outdated = true)).glucose).isInstanceOf(Glucose.Old::class.java)
    }

    @Test
    fun `no reading is not a value`() {
        assertThat(state(bgInfo = null, units = GlucoseUnit.MMOL).glucose).isEqualTo(Glucose.None(GlucoseUnitLabel.MMOL, hasSourceScreen = true))
    }

    @Test
    fun `an unknown trend and change stay unknown`() {
        val glucose = state(reading(ageMs = 0, delta = null, arrow = TrendArrow.NONE)).glucose as Glucose.Current
        assertThat(glucose.trend).isNull()
        assertThat(glucose.change).isNull()
    }

    @Test
    fun `a change that rounds to zero has no sign`() {
        assertThat((state(reading(ageMs = 0, delta = "+0")).glucose as Glucose.Current).change).isEqualTo("0")
        assertThat((state(reading(ageMs = 0, delta = "-0.0"), units = GlucoseUnit.MMOL).glucose as Glucose.Current).change).isEqualTo("0.0")
        assertThat((state(reading(ageMs = 0, delta = "+0.4"), units = GlucoseUnit.MMOL).glucose as Glucose.Current).change).isEqualTo("+0.4")
    }

    @Test
    fun `insulin on board is unknown until it is calculated and without a profile`() {
        assertThat(state().insulinOnBoard).isWithin(1e-9).of(1.42)
        assertThat(state(insulin = null).insulinOnBoard).isNull()
        assertThat(state(main = MainUiState(isProfileLoaded = false)).insulinOnBoard).isNull()
    }

    /** One point every 5 min from the loop's run on. Each value is the minute of its point after the run, plus 100. */
    private fun run(minutesAgo: Int, lasts: Int) = (0..lasts step 5).map { GraphPoint(now + T.mins((it - minutesAgo).toLong()).msecs(), 100.0 + it) }

    @Test
    fun `the forecast figure is the last value at most 3 h ahead`() {
        assertThat(state(forecast = run(minutesAgo = 0, lasts = 235)).forecast).isEqualTo(Forecast("280", minutesAhead = 180))
        assertThat(state(forecast = run(minutesAgo = 3, lasts = 235)).forecast).isEqualTo(Forecast("280", minutesAhead = 180))
        // 3 h after now is 3 h 5 min after this run.
        assertThat(state(forecast = run(minutesAgo = 5, lasts = 235)).forecast).isEqualTo(Forecast("285", minutesAhead = 180))
    }

    @Test
    fun `a shorter forecast says for when its last value is`() {
        assertThat(state(forecast = run(minutesAgo = 0, lasts = 90)).forecast).isEqualTo(Forecast("190", minutesAhead = 90))
        assertThat(state(forecast = run(minutesAgo = 7, lasts = 90)).forecast).isEqualTo(Forecast("190", minutesAhead = 85))
    }

    @Test
    fun `there is no forecast without a loop run, from a late one, or after its end`() {
        assertThat(state(forecast = emptyList()).forecast).isNull()
        assertThat(state(forecast = run(minutesAgo = 9, lasts = 235)).forecast).isNotNull()
        assertThat(state(forecast = run(minutesAgo = 10, lasts = 235)).forecast).isNull()
        assertThat(state(forecast = run(minutesAgo = 5, lasts = 5)).forecast).isNull()
    }

    @Test
    fun `there is no forecast beside an old or missing reading`() {
        val current = run(minutesAgo = 2, lasts = 235)
        assertThat(state(bgInfo = reading(ageMs = T.mins(9).msecs()), forecast = current).forecast).isNull()
        assertThat(state(bgInfo = reading(ageMs = 0, outdated = true), forecast = current).forecast).isNull()
        assertThat(state(bgInfo = null, forecast = current).forecast).isNull()
    }

    @Test
    fun `a forecast beyond what a sensor can show only says or lower, or higher`() {
        fun figure(mgdl: Double, units: GlucoseUnit = GlucoseUnit.MGDL) = state(units = units, forecast = listOf(GraphPoint(now, 100.0), GraphPoint(now + T.hours(1).msecs(), mgdl))).forecast?.value
        assertThat(figure(39.0)).isEqualTo("<40")
        assertThat(figure(40.0)).isEqualTo("40")
        assertThat(figure(401.0)).isEqualTo(">400")
        assertThat(figure(39.0, GlucoseUnit.MMOL)).isEqualTo("<2.2")
        assertThat(figure(126.0, GlucoseUnit.MMOL)).isEqualTo("7.0")
    }

    @Test
    fun `insulin on board that rounds to zero is not negative`() {
        assertThat("%.2f".format(state(insulin = InsulinParts(0.0, -1e-17)).insulinOnBoard)).isEqualTo("0.00")
        assertThat(state(insulin = InsulinParts(0.0, -0.35)).insulinOnBoard).isEqualTo(-0.35)
    }
}
