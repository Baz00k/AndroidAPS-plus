package app.aaps.plus.home

import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.NotificationId
import app.aaps.core.interfaces.notifications.NotificationLevel
import app.aaps.core.interfaces.overview.graph.BgInfoData
import app.aaps.core.interfaces.overview.graph.BgRange
import app.aaps.ui.compose.main.MainUiState
import app.aaps.ui.compose.overview.chips.IobUiState
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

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
        iob: IobUiState = IobUiState("1.42 U", 1.42),
        scene: ActiveSceneState? = null,
        main: MainUiState = MainUiState(isProfileLoaded = true),
        notifications: List<AapsNotification> = emptyList()
    ) = homeState(
        now = now, units = units, bgInfo = bgInfo, iob = iob, carbs = Carbs(null, null), therapy = unknownTherapy, pump = PumpFacts(initialized = true, suspended = false), actions = exampleActions, main = main,
        activeScene = scene, sceneExpired = false, notifications = notifications, hasCgmApp = true, hasSourceScreen = true, moreNeedsAttention = false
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
        assertThat(state().insulinOnBoard).isEqualTo(1.42)
        assertThat(state(iob = IobUiState()).insulinOnBoard).isNull()
        assertThat(state(main = MainUiState(isProfileLoaded = false)).insulinOnBoard).isNull()
    }

    @Test
    fun `insulin on board that rounds to zero is not negative`() {
        assertThat("%.2f".format(state(iob = IobUiState("0.00 U", -1e-17)).insulinOnBoard)).isEqualTo("0.00")
        assertThat(state(iob = IobUiState("-0.35 U", -0.35)).insulinOnBoard).isEqualTo(-0.35)
    }

    @Test
    fun `alerts are urgent when one of them is`() {
        fun alert(level: NotificationLevel) = AapsNotification(NotificationId.CARBS_REQUIRED, instanceKey = level.ordinal, text = "", level = level)
        assertThat(state(notifications = listOf(alert(NotificationLevel.IMPORTANT))).alerts).isEqualTo(Alerts(1, urgent = false))
        assertThat(state(notifications = listOf(alert(NotificationLevel.INFO), alert(NotificationLevel.URGENT))).alerts).isEqualTo(Alerts(2, urgent = true))
    }
}
