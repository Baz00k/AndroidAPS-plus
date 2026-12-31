package app.aaps.plus.home

import app.aaps.core.data.iob.CobInfo
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.SceneLifecycle
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.plus.home.graph.GraphData
import app.aaps.plus.home.graph.GraphPoint
import app.aaps.ui.compose.main.MainUiState
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import java.util.Locale
import app.aaps.core.ui.R as CoreUiR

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
        lowMark: Double = 72.0,
        insulin: InsulinParts? = InsulinParts(1.62, -0.2),
        main: MainUiState = MainUiState(isProfileLoaded = true)
    ) = homeState(
        now = now, units = units, bgInfo = bgInfo, graph = GraphData(now, lowMark, highMark = 180.0, forecast = forecast), clock = { "+${T.msecs(it - now).mins()} min" }, fromMgdl = { if (units == GlucoseUnit.MMOL) "%.1f".format(Locale.US, it / 18) else "%.0f".format(it) }, insulin = insulin, carbs = Carbs(null, null), therapy = unknownTherapy, pump = PumpFacts(initialized = true, suspended = false), actions = exampleActions, main = main,
        scene = null, notifications = emptyList(), hasCgmApp = true, hasSourceScreen = true, toFix = 0
    )

    @Test
    fun `a scene started after the clock last ticked has its whole duration left`() {
        val scene = ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now + T.secs(20).msecs(), durationMs = T.mins(60).msecs())
        assertThat(runningScene(now, scene, hasCard = true)).isEqualTo(RunningScene("Sport", startedAt = scene.activatedAt, minutesLeft = 60))
    }

    @Test
    fun `the last minute of a scene counts as one`() {
        val scene = ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now - T.mins(59).msecs() - 1, durationMs = T.mins(60).msecs())
        assertThat(runningScene(now, scene, hasCard = true)).isEqualTo(RunningScene("Sport", startedAt = scene.activatedAt, minutesLeft = 1))
    }

    @Test
    fun `a scene runs until its time is over or upstream has ended it, whichever is first`() {
        val scene = ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now - T.mins(60).msecs(), durationMs = T.mins(60).msecs())
        assertThat(runningScene(now - 1, scene, hasCard = true)).isNotNull()
        assertThat(runningScene(now, scene, hasCard = true)).isNull()
        val noEnd = scene.copy(durationMs = 0)
        assertThat(runningScene(now, noEnd, hasCard = false)).isEqualTo(RunningScene("Sport", startedAt = scene.activatedAt, minutesLeft = null, canChange = false))
        assertThat(runningScene(now, noEnd.copy(lifecycle = SceneLifecycle.EXPIRED), hasCard = true)).isNull()
        assertThat(runningScene(now, null, hasCard = true)).isNull()
    }

    @Test
    fun `while a scene runs the target and the profile open it, but not a hypo target or a profile to choose`() {
        fun home(target: TargetSource = TargetSource.Profile, profile: ProfileState = normalTherapy.profile, scene: RunningScene? = RunningScene("Sport", startedAt = now, minutesLeft = 30)) =
            exampleHome.copy(scene = scene, therapy = normalTherapy.copy(target = Target("140", target), profile = profile), conditions = exampleHome.conditions.copy(runningMode = RM.Mode.SUSPENDED_BY_USER))
        val hypo = TargetSource.Temporary(CoreUiR.string.hypo, scene = null, minutesLeft = 20)
        val ownTarget = TargetSource.Temporary(CoreUiR.string.custom, scene = "Sport", minutesLeft = 30)

        for (target in listOf(TargetSource.Profile, TargetSource.Loop, ownTarget)) assertThat(home(target).targetOpens).isEqualTo(HomeDestination.RUNNING_SCENE)
        assertThat(home(hypo).targetOpens).isEqualTo(HomeDestination.TEMP_TARGETS)
        assertThat(home(ownTarget, scene = null).targetOpens).isEqualTo(HomeDestination.TEMP_TARGETS)

        assertThat(home(hypo).profileOpens).isEqualTo(HomeDestination.RUNNING_SCENE)
        for (profile in listOf(ProfileState.None, ProfileState.Unknown)) assertThat(home(profile = profile).profileOpens).isEqualTo(HomeDestination.PROFILES)
        assertThat(home(scene = null).profileOpens).isEqualTo(HomeDestination.PROFILES)

        val noCard = home(scene = RunningScene("Sport", startedAt = now, minutesLeft = 30, canChange = false))
        assertThat(noCard.targetOpens).isEqualTo(HomeDestination.TEMP_TARGETS)
        assertThat(noCard.profileOpens).isEqualTo(HomeDestination.PROFILES)
    }

    @Test
    fun `carbs entered for later are whole grams, and nothing when there are none`() {
        fun later(grams: Double, onBoard: Double? = 0.0) = carbs(CobInfo(now, onBoard, grams), required = null)
        assertThat(later(50.0)).isEqualTo(Carbs(onBoard = 0.0, required = null, later = 50))
        assertThat(later(49.6).later).isEqualTo(50)
        for (none in listOf(0.0, 0.4, -20.0)) assertThat(later(none).later).isNull()
        assertThat(later(50.0, onBoard = null)).isEqualTo(Carbs(onBoard = null, required = null, later = 50))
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
    fun `a reading up to five minutes ahead of the clock is new, beyond that nobody knows its age`() {
        val forecast = run(minutesAgo = 0, lasts = 90)
        for (ahead in listOf(1, T.mins(5).msecs())) {
            val home = state(reading(ageMs = -ahead), forecast = forecast)
            assertThat(home.glucose).isEqualTo(Glucose.Current("62", GlucoseUnitLabel.MGDL, ageMinutes = 0, GlucoseRange.LOW, Trend.FALLING, change = "−8"))
            assertThat(home.forecast).isEqualTo(Forecast("190", minutesAhead = 90))
        }
        for (ahead in listOf(T.mins(5).msecs() + 1, T.mins(9).msecs(), T.hours(3).msecs(), T.days(60).msecs())) {
            val home = state(reading(ageMs = -ahead), forecast = forecast)
            assertWithMessage("$ahead ms ahead").that(home.glucose).isEqualTo(Glucose.Old("62", GlucoseUnitLabel.MGDL, ageMinutes = null, hasCgmApp = true))
            assertWithMessage("$ahead ms ahead").that(home.forecast).isNull()
        }
    }

    @Test
    fun `no reading is not a value`() {
        assertThat(state(bgInfo = null, units = GlucoseUnit.MMOL).glucose).isEqualTo(Glucose.None(GlucoseUnitLabel.MMOL, hasSourceScreen = true))
    }

    @Test
    fun `a value still in the unit the user had before is not shown with the new one`() {
        val forecast = run(minutesAgo = 0, lasts = 90)
        for ((text, units) in listOf("6.9" to GlucoseUnit.MGDL, "6,9" to GlucoseUnit.MGDL, "124" to GlucoseUnit.MMOL)) {
            val home = state(reading(ageMs = 0, text = text), units = units, forecast = forecast)
            assertThat(home.glucose).isInstanceOf(Glucose.None::class.java)
            assertThat(home.forecast).isNull()
        }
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
        assertThat((state(reading(ageMs = 0, text = "3.4", delta = "-0.0"), units = GlucoseUnit.MMOL).glucose as Glucose.Current).change).isEqualTo("0.0")
        assertThat((state(reading(ageMs = 0, text = "3.4", delta = "+0.4"), units = GlucoseUnit.MMOL).glucose as Glucose.Current).change).isEqualTo("+0.4")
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
        assertThat(state(reading(ageMs = T.mins(9).msecs()), forecast = current).forecast).isNull()
        assertThat(state(reading(ageMs = 0, outdated = true), forecast = current).forecast).isNull()
        assertThat(state(bgInfo = null, forecast = current).forecast).isNull()
    }

    @Test
    fun `a forecast beyond what a sensor can show only says or lower, or higher`() {
        fun figure(mgdl: Double, units: GlucoseUnit = GlucoseUnit.MGDL) = state(reading(ageMs = 0, text = if (units == GlucoseUnit.MMOL) "3.4" else "62"), units = units, forecast = listOf(GraphPoint(now, 100.0), GraphPoint(now + T.hours(1).msecs(), mgdl))).forecast?.value
        assertThat(figure(39.0)).isEqualTo("<40")
        assertThat(figure(40.0)).isEqualTo("40")
        assertThat(figure(401.0)).isEqualTo(">400")
        assertThat(figure(39.0, GlucoseUnit.MMOL)).isEqualTo("<2.2")
        assertThat(figure(126.0, GlucoseUnit.MMOL)).isEqualTo("7.0")
    }

    /** A forecast from [now] on: pairs of minutes and mg/dL. */
    private fun ahead(vararg points: Pair<Int, Double>) = listOf(GraphPoint(now, 100.0)) + points.map { (minutes, mgdl) -> GraphPoint(now + T.mins(minutes.toLong()).msecs(), mgdl) }

    private fun inRange(ageMs: Long = 0) = reading(ageMs, text = "100", range = BgRange.IN_RANGE)

    @Test
    fun `a low before the end of the forecast is told from its first point on, also when glucose recovers`() {
        assertThat(state(inRange(), forecast = ahead(30 to 80.0, 40 to 71.9, 60 to 55.0, 90 to 71.0, 180 to 98.0)).forecast).isEqualTo(Forecast("98", minutesAhead = 180, lowAt = "+40 min"))
        assertThat(state(inRange(), forecast = ahead(60 to 90.0, 175 to 70.0, 180 to 39.0)).forecast).isEqualTo(Forecast("<40", minutesAhead = 180, lowAt = "+175 min"))
        assertThat(state(reading(ageMs = 0, range = BgRange.HIGH), forecast = ahead(60 to 60.0)).forecast?.lowAt).isEqualTo("+60 min")
    }

    @Test
    fun `no low is told while the reading itself is low`() {
        assertThat(state(reading(ageMs = 0, range = BgRange.LOW), forecast = ahead(60 to 55.0, 180 to 98.0)).forecast).isEqualTo(Forecast("98", minutesAhead = 180))
    }

    @Test
    fun `a forecast that only touches the low mark is not low`() {
        assertThat(state(inRange(), forecast = ahead(60 to 72.0, 180 to 98.0)).forecast?.lowAt).isNull()
    }

    @Test
    fun `a low is told up to 3 h ahead, and not one that is over`() {
        assertThat(state(inRange(), forecast = ahead(175 to 80.0, 180 to 60.0, 185 to 50.0)).forecast?.lowAt).isEqualTo("+180 min")
        assertThat(state(inRange(), forecast = ahead(180 to 80.0, 185 to 60.0)).forecast?.lowAt).isNull()
        val since5Min = listOf(GraphPoint(now - T.mins(5).msecs(), 100.0), GraphPoint(now, 71.0), GraphPoint(now + T.mins(5).msecs(), 75.0))
        assertThat(state(inRange(), forecast = since5Min).forecast).isEqualTo(Forecast("75", minutesAhead = 5))
    }

    @Test
    fun `no low is told without a forecast that holds, or beside an old reading`() {
        val low = ahead(60 to 55.0)
        assertThat(state(inRange(), forecast = emptyList()).forecast).isNull()
        assertThat(state(inRange(), forecast = low.map { it.copy(time = it.time - T.mins(10).msecs()) }).forecast).isNull()
        assertThat(state(inRange(ageMs = T.mins(9).msecs()), forecast = low).forecast).isNull()
    }

    @Test
    fun `the low mark of a user of mmol is compared in one unit`() {
        fun lowAt(mgdl: Double) = state(inRange().copy(bgText = "6.9"), units = GlucoseUnit.MMOL, forecast = ahead(60 to mgdl, 180 to 126.0), lowMark = 4.0 * 18.01559).forecast
        assertThat(lowAt(70.0)).isEqualTo(Forecast("7.0", minutesAhead = 180, lowAt = "+60 min"))
        assertThat(lowAt(73.0)).isEqualTo(Forecast("7.0", minutesAhead = 180))
    }

    @Test
    fun `insulin on board that rounds to zero is not negative`() {
        assertThat("%.2f".format(state(insulin = InsulinParts(0.0, -1e-17)).insulinOnBoard)).isEqualTo("0.00")
        assertThat(state(insulin = InsulinParts(0.0, -0.35)).insulinOnBoard).isEqualTo(-0.35)
    }
}
