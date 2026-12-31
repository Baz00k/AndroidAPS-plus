package app.aaps.plus.home

import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.data.model.ActiveSceneState
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.SceneLifecycle
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.overview.SmbState
import app.aaps.core.interfaces.overview.graph.RunningModeDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetState
import app.aaps.core.ui.compose.StatusLevel
import app.aaps.core.ui.compose.icons.IcPumpCartridge
import app.aaps.ui.compose.overview.statusLights.StatusItem
import app.aaps.ui.compose.overview.statusLights.StatusUiState
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import org.junit.jupiter.api.Test
import app.aaps.core.ui.R as CoreUiR

internal class TherapyStateMapperTest {

    private val now = 1_800_000_000_000L
    private val icon: ImageVector = IcPumpCartridge
    private val minute = T.mins(1).msecs()
    private val request = Suggestion.Rate(0.45, 30)

    private fun therapy(
        facts: TherapyFacts = TherapyFacts(),
        pump: PumpFacts = PumpFacts(initialized = true, suspended = false),
        suggestionWaits: Boolean = false,
        smb: SmbState = SmbState.OFF,
        scene: ActiveSceneState? = null,
        supplies: StatusUiState = StatusUiState()
    ) = therapy(now, facts, pump, suggestionWaits, smb, scene, supplies)

    private fun mode(mode: RM.Mode, startedAgo: Long = 0, duration: Long = 0) = RunningModeDisplayData(mode, now - startedAgo, duration)
    private fun loop(mode: RunningModeDisplayData?, ranAgo: Long? = 0, waits: Boolean = false) =
        therapy(TherapyFacts(runningMode = mode, loopRun = ranAgo?.let { LoopRunFacts(now - it, request) }), suggestionWaits = waits).loop

    private fun basal(rate: Double, profileRate: Double?, temporary: Boolean = true) = therapy(TherapyFacts(basal = BasalFacts(rate, profileRate, temporary))).basal

    @Test
    fun `every running mode has a name of its own, and what is no mode is unknown`() {
        val expected = mapOf(
            RM.Mode.CLOSED_LOOP to LoopMode.CLOSED,
            RM.Mode.CLOSED_LOOP_LGS to LoopMode.LOW_SUSPEND,
            RM.Mode.OPEN_LOOP to LoopMode.OPEN,
            RM.Mode.DISABLED_LOOP to LoopMode.DISABLED,
            RM.Mode.SUPER_BOLUS to LoopMode.SUPER_BOLUS,
            RM.Mode.DISCONNECTED_PUMP to LoopMode.DISCONNECTED,
            RM.Mode.SUSPENDED_BY_USER to LoopMode.SUSPENDED_BY_USER,
            RM.Mode.SUSPENDED_BY_PUMP to LoopMode.SUSPENDED_BY_PUMP,
            RM.Mode.SUSPENDED_BY_DST to LoopMode.SUSPENDED_BY_CLOCK_CHANGE,
            RM.Mode.RESUME to LoopMode.UNKNOWN
        )
        for (mode in RM.Mode.entries) assertWithMessage("$mode").that(loop(mode(mode)).mode).isEqualTo(expected[mode])
    }

    @Test
    fun `a mode that is not loaded, or is over, is unknown and marked`() {
        for (loop in listOf(loop(null), loop(mode(RM.Mode.CLOSED_LOOP, startedAgo = 30 * minute, duration = 30 * minute)))) {
            assertThat(loop.mode).isEqualTo(LoopMode.UNKNOWN)
            assertThat(loop.needsAttention).isTrue()
            assertThat(loop.minutesLeft).isNull()
        }
    }

    @Test
    fun `a loop that is late, suspended, disconnected or disabled is marked`() {
        fun marked(mode: RM.Mode, ranAgo: Long = 0) = loop(mode(mode), ranAgo).needsAttention
        for (mode in listOf(RM.Mode.DISABLED_LOOP, RM.Mode.DISCONNECTED_PUMP, RM.Mode.SUSPENDED_BY_USER, RM.Mode.SUSPENDED_BY_PUMP, RM.Mode.SUSPENDED_BY_DST))
            assertWithMessage("$mode").that(marked(mode)).isTrue()
        for (mode in listOf(RM.Mode.CLOSED_LOOP, RM.Mode.CLOSED_LOOP_LGS, RM.Mode.OPEN_LOOP)) {
            assertWithMessage("$mode").that(marked(mode)).isFalse()
            assertWithMessage("$mode, late").that(marked(mode, ranAgo = 12 * minute)).isTrue()
        }
    }

    @Test
    fun `the last run shows once it is more than nine minutes ago, and only for a loop that runs`() {
        assertThat(loop(mode(RM.Mode.CLOSED_LOOP), ranAgo = 9 * minute).lastRun).isNull()
        assertThat(loop(mode(RM.Mode.CLOSED_LOOP), ranAgo = 9 * minute + 1).lastRun).isEqualTo(LastRun.Late(9))
        assertThat(loop(mode(RM.Mode.CLOSED_LOOP), ranAgo = null).lastRun).isEqualTo(LastRun.NotYet)
        assertThat(loop(mode(RM.Mode.SUSPENDED_BY_USER), ranAgo = 60 * minute).lastRun).isNull()
    }

    @Test
    fun `only a closed loop that ran on time on a ready pump says whether SMB is allowed`() {
        fun smb(mode: RM.Mode?, state: SmbState, ready: Boolean = true, ranAgo: Long? = 0) = therapy(
            TherapyFacts(runningMode = mode?.let { mode(it) }, loopRun = ranAgo?.let { LoopRunFacts(now - it, request) }), PumpFacts(initialized = ready, suspended = false), smb = state
        ).loop.smb
        assertThat(smb(RM.Mode.CLOSED_LOOP, SmbState.ON)).isEqualTo(Smb.ALLOWED)
        assertThat(smb(RM.Mode.CLOSED_LOOP, SmbState.BLOCKED)).isEqualTo(Smb.NOT_ALLOWED)
        assertThat(smb(RM.Mode.CLOSED_LOOP, SmbState.OFF)).isNull()
        for (state in SmbState.entries) {
            for (mode in RM.Mode.entries - RM.Mode.CLOSED_LOOP + null) assertWithMessage("$mode, $state").that(smb(mode, state)).isNull()
            assertThat(smb(RM.Mode.CLOSED_LOOP, state, ready = false)).isNull()
            for (ranAgo in listOf(20 * minute, null)) assertWithMessage("$state, $ranAgo").that(smb(RM.Mode.CLOSED_LOOP, state, ranAgo = ranAgo)).isNull()
        }
    }

    @Test
    fun `a mode counts its last started minute, and one that stays has none`() {
        assertThat(loop(mode(RM.Mode.DISCONNECTED_PUMP, startedAgo = 60 * minute - 1, duration = 60 * minute)).minutesLeft).isEqualTo(1)
        assertThat(loop(mode(RM.Mode.DISABLED_LOOP)).minutesLeft).isNull()
        assertThat(loop(mode(RM.Mode.SUSPENDED_BY_PUMP, duration = Int.MAX_VALUE * minute)).minutesLeft).isNull()
    }

    @Test
    fun `a suggestion shows only while an open loop waits and upstream would still accept it`() {
        assertThat(loop(mode(RM.Mode.OPEN_LOOP), waits = true).suggestion).isEqualTo(request)
        assertThat(loop(mode(RM.Mode.OPEN_LOOP), waits = false).suggestion).isNull()
        assertThat(loop(mode(RM.Mode.OPEN_LOOP), ranAgo = 10 * minute, waits = true).suggestion).isNull()
        assertThat(loop(mode(RM.Mode.SUSPENDED_BY_USER), waits = true).suggestion).isNull()
    }

    @Test
    fun `basal that is not known is not zero`() {
        assertThat(therapy().basal).isEqualTo(Basal.Unknown)
    }

    @Test
    fun `a pump suspension that is over says nothing about the pump and its basal`() {
        val facts = TherapyFacts(runningMode = mode(RM.Mode.SUSPENDED_BY_PUMP, startedAgo = 60 * minute, duration = 60 * minute), basal = BasalFacts(1.0, 1.0, temporary = false))
        assertThat(therapy(facts).basal).isEqualTo(Basal.Rate(1.0, change = null))
        val notReady = therapy(facts, pump = PumpFacts(initialized = false, suspended = false))
        assertThat(notReady.loop.mode).isEqualTo(LoopMode.UNKNOWN)
        assertThat(notReady.loop.pumpReady).isFalse()
        assertThat(notReady.basal).isEqualTo(Basal.Unknown)
    }

    @Test
    fun `a temporary basal of 0 is zero, whatever the profile asks for`() {
        assertThat(basal(0.0, profileRate = 1.0)).isEqualTo(Basal.Zero)
        assertThat(basal(0.0, profileRate = 0.0)).isEqualTo(Basal.Zero)
        assertThat(basal(0.0, profileRate = null)).isEqualTo(Basal.Zero)
    }

    @Test
    fun `a temporary basal says its direction, the profile's basal has none`() {
        assertThat(basal(1.8, profileRate = 1.0)).isEqualTo(Basal.Rate(1.8, BasalChange.INCREASED))
        assertThat(basal(0.4, profileRate = 1.0)).isEqualTo(Basal.Rate(0.4, BasalChange.REDUCED))
        assertThat(basal(0.4, profileRate = 0.0)).isEqualTo(Basal.Rate(0.4, BasalChange.INCREASED))
        assertThat(basal(1.0, profileRate = 1.0)).isEqualTo(Basal.Rate(1.0, change = null))
        assertThat(basal(0.0, profileRate = 0.0, temporary = false)).isEqualTo(Basal.Rate(0.0, change = null))
    }

    @Test
    fun `a suspended pump delivers no basal`() {
        val facts = TherapyFacts(basal = BasalFacts(1.0, 1.0, temporary = false))
        assertThat(therapy(facts, pump = PumpFacts(initialized = true, suspended = true)).basal).isEqualTo(Basal.Zero)
        assertThat(therapy(facts.copy(runningMode = mode(RM.Mode.SUSPENDED_BY_PUMP))).basal).isEqualTo(Basal.Zero)
    }

    @Test
    fun `a pump that is not ready makes no loop look like it works`() {
        val notReady = PumpFacts(initialized = false, suspended = false)
        val facts = TherapyFacts(runningMode = mode(RM.Mode.OPEN_LOOP), loopRun = LoopRunFacts(now, request), basal = BasalFacts(1.0, 1.0, temporary = false))
        val therapy = therapy(facts, pump = notReady, suggestionWaits = true)
        assertThat(therapy.loop).isEqualTo(LoopState(LoopMode.OPEN, minutesLeft = null, lastRun = null, suggestion = null, pumpReady = false))
        assertThat(therapy.loop.needsAttention).isTrue()
        assertThat(therapy.basal).isEqualTo(Basal.Unknown)
    }

    @Test
    fun `a suspended pump keeps its own state, ready or not`() {
        val notReady = PumpFacts(initialized = false, suspended = false)
        for (therapy in listOf(
            therapy(TherapyFacts(runningMode = mode(RM.Mode.SUSPENDED_BY_PUMP)), pump = notReady),
            therapy(TherapyFacts(runningMode = mode(RM.Mode.CLOSED_LOOP)), pump = notReady.copy(suspended = true))
        )) {
            assertThat(therapy.loop.pumpReady).isTrue()
            assertThat(therapy.basal).isEqualTo(Basal.Zero)
        }
    }

    private fun tempTarget(startedAgo: Long, duration: Long, scene: ActiveSceneState? = null, reason: TT.Reason = TT.Reason.ACTIVITY, recordId: Long? = 7) = therapy(
        TherapyFacts(target = TargetFacts(TempTargetDisplayData("140", TempTargetState.ACTIVE, now - startedAgo, duration, reason), recordId)),
        scene = scene
    ).target

    private fun scene(targetId: Long?) =
        ActiveSceneState(Scene(id = "s", name = "Sport"), activatedAt = now, durationMs = 0, scopedRecords = ActiveSceneState.ScopedRecords(ttId = targetId))

    @Test
    fun `a temporary target has its reason and the time left`() {
        assertThat(tempTarget(startedAgo = 15 * minute, duration = 60 * minute))
            .isEqualTo(Target("140", TargetSource.Temporary(CoreUiR.string.activity, scene = null, minutesLeft = 45)))
    }

    @Test
    fun `a target names the scene that set it, not one that merely runs`() {
        fun sceneOf(targetId: Long?) = (tempTarget(0, 60 * minute, scene(targetId)).source as TargetSource.Temporary).scene
        assertThat(sceneOf(7)).isEqualTo("Sport")
        assertThat(sceneOf(6)).isNull()
        assertThat(sceneOf(null)).isNull()
    }

    @Test
    fun `a scene that is over no longer names its target`() {
        fun sceneOf(scene: ActiveSceneState) = (tempTarget(0, 60 * minute, scene).source as TargetSource.Temporary).scene
        assertThat(sceneOf(scene(7).copy(activatedAt = now - 30 * minute, durationMs = 30 * minute))).isNull()
        assertThat(sceneOf(scene(7).copy(lifecycle = SceneLifecycle.EXPIRED))).isNull()
    }

    @Test
    fun `a hypo target keeps its reason whoever set it`() {
        assertThat(tempTarget(0, 60 * minute, scene(targetId = 7), TT.Reason.HYPOGLYCEMIA).source).isEqualTo(TargetSource.Temporary(CoreUiR.string.hypo, scene = null, minutesLeft = 60))
    }

    @Test
    fun `a hypo target set while a scene runs is not the scene's, nor is one whose record is not known`() {
        val hypo = tempTarget(0, 60 * minute, scene(targetId = 7), TT.Reason.HYPOGLYCEMIA, recordId = 8).source
        assertThat(hypo).isEqualTo(TargetSource.Temporary(CoreUiR.string.hypo, scene = null, minutesLeft = 60))
        for (targetId in listOf(7L, null)) {
            assertThat((tempTarget(0, 60 * minute, scene(targetId), recordId = null).source as TargetSource.Temporary).scene).isNull()
        }
    }

    @Test
    fun `a temporary target without an end has no time left, and one that is over has no value`() {
        assertThat((tempTarget(minute, Long.MAX_VALUE).source as TargetSource.Temporary).minutesLeft).isNull()
        assertThat(tempTarget(60 * minute, 60 * minute)).isEqualTo(Target(null, TargetSource.Profile))
    }

    @Test
    fun `a target without a profile is not known, and one the loop moved says so`() {
        fun target(text: String, state: TempTargetState) = therapy(TherapyFacts(target = TargetFacts(TempTargetDisplayData(text, state, 0, 0)))).target
        assertThat(target("", TempTargetState.NONE).value).isNull()
        assertThat(target("100 - 110", TempTargetState.NONE)).isEqualTo(Target("100–110", TargetSource.Profile))
        assertThat(target("120", TempTargetState.ADJUSTED)).isEqualTo(Target("120", TargetSource.Loop))
    }

    @Test
    fun `no profile is not the same as one that is not loaded`() {
        assertThat(therapy().profile).isEqualTo(ProfileState.Unknown)
        assertThat(therapy(TherapyFacts(profile = ProfileFacts.None)).profile).isEqualTo(ProfileState.None)
    }

    @Test
    fun `a changed profile keeps its change after its time until the next one runs`() {
        fun profile(startedAgo: Long) =
            therapy(TherapyFacts(profile = ProfileFacts.Running("Sport", 120, T.hours(-2).msecs(), now - startedAgo, 60 * minute))).profile
        assertThat(profile(startedAgo = 30 * minute)).isEqualTo(ProfileState.Active("Sport", 120, shiftHours = -2, minutesLeft = 30))
        assertThat(profile(startedAgo = 61 * minute)).isEqualTo(ProfileState.Active("Sport", 120, shiftHours = -2, minutesLeft = null))
    }

    private fun item(age: String = "1d2h", ageStatus: StatusLevel = StatusLevel.NORMAL, level: String? = null, levelStatus: StatusLevel = StatusLevel.UNSPECIFIED, compactAge: Boolean = true) =
        StatusItem("", age, ageStatus, level = level, levelStatus = levelStatus, icon = icon, compactAge = compactAge)

    @Test
    fun `supplies are ordered by urgency and say what is wrong`() {
        val supplies = therapy(
            supplies = StatusUiState(
                insulinStatus = item(level = "32 U", levelStatus = StatusLevel.WARNING),
                cannulaStatus = item(ageStatus = StatusLevel.CRITICAL, level = "60 U"),
                sensorStatus = item(age = "-", ageStatus = StatusLevel.UNSPECIFIED),
                batteryStatus = item(level = "8%", levelStatus = StatusLevel.CRITICAL, ageStatus = StatusLevel.WARNING),
                showFill = true, showPumpBatteryChange = true
            )
        ).supplies
        assertThat(supplies).containsExactly(
            Supply(SupplyKind.CANNULA, null, SupplyLevel.CRITICAL, R.string.home_overdue, SupplyChange.CANNULA, delivered = "60 U", age = "1d2h"),
            Supply(SupplyKind.PUMP_BATTERY, "8%", SupplyLevel.CRITICAL, R.string.home_almost_empty, SupplyChange.PUMP_BATTERY, age = "1d2h"),
            Supply(SupplyKind.RESERVOIR, "32 U", SupplyLevel.WARNING, R.string.home_running_low, SupplyChange.FILL),
            Supply(SupplyKind.SENSOR, null, change = SupplyChange.SENSOR),
            Supply(SupplyKind.INSULIN, age = "1d2h", change = SupplyChange.INSULIN)
        ).inOrder()
    }

    @Test
    fun `an empty reservoir is critical, an unknown one is not`() {
        fun reservoir(empty: Boolean) = therapy(
            pump = PumpFacts(initialized = true, suspended = false, reservoirEmpty = empty),
            supplies = StatusUiState(insulinStatus = item(level = null), showFill = true)
        ).supplies.first { it.kind == SupplyKind.RESERVOIR }
        assertThat(reservoir(empty = true)).isEqualTo(Supply(SupplyKind.RESERVOIR, null, SupplyLevel.CRITICAL, change = SupplyChange.FILL, empty = true))
        assertThat(reservoir(empty = false)).isEqualTo(Supply(SupplyKind.RESERVOIR, null, change = SupplyChange.FILL))
    }

    @Test
    fun `a patch pump is changed on its own screen`() {
        val supplies = therapy(
            supplies = StatusUiState(insulinStatus = item(level = "50+ U", compactAge = false), cannulaStatus = item(), isPatchPump = true)
        ).supplies
        assertThat(supplies).containsExactly(
            Supply(SupplyKind.RESERVOIR, "50+ U", change = SupplyChange.PATCH_PUMP),
            Supply(SupplyKind.PATCH_PUMP, age = "1d2h", change = SupplyChange.PATCH_PUMP)
        ).inOrder()
    }
}
