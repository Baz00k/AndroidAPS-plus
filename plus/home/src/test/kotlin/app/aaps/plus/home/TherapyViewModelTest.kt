package app.aaps.plus.home

import app.aaps.core.data.model.EB
import app.aaps.core.data.model.RM
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TT
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.APSResult
import app.aaps.core.interfaces.aps.Loop
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.ProcessedTbrEbData
import app.aaps.core.interfaces.overview.graph.OverviewDataCache
import app.aaps.core.interfaces.overview.graph.ProfileDisplayData
import app.aaps.core.interfaces.overview.graph.RunningModeDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetDisplayData
import app.aaps.core.interfaces.overview.graph.TempTargetState
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.ProfileFunction
import app.aaps.core.interfaces.rx.events.EventLoopUpdateGui
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
import org.mockito.kotlin.times
import org.mockito.kotlin.verify
import org.mockito.kotlin.whenever

@OptIn(ExperimentalCoroutinesApi::class)
internal class TherapyViewModelTest : TestBase() {

    @Mock lateinit var cache: OverviewDataCache
    @Mock lateinit var loop: Loop
    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var processedTbrEbData: ProcessedTbrEbData
    @Mock lateinit var profileFunction: ProfileFunction
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var profile: EffectiveProfile

    private val dispatcher = UnconfinedTestDispatcher()
    private val start = 1_800_000_000_000L
    private val tempTarget = MutableStateFlow<TempTargetDisplayData?>(null)
    private val runningMode = MutableStateFlow<RunningModeDisplayData?>(null)

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        whenever(cache.tempTargetFlow).thenReturn(tempTarget)
        whenever(cache.profileFlow).thenReturn(MutableStateFlow<ProfileDisplayData?>(null))
        whenever(cache.runningModeFlow).thenReturn(runningMode)
        whenever(persistenceLayer.observeChanges(TB::class)).thenReturn(emptyFlow())
        whenever(persistenceLayer.observeChanges(EB::class)).thenReturn(emptyFlow())
        whenever(dateUtil.now()).thenAnswer { start + dispatcher.scheduler.currentTime }
        whenever(profile.getBasal(any())).thenReturn(0.8)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun TestScope.factsOf(): () -> TherapyFacts {
        val viewModel = TherapyViewModel(cache, loop, persistenceLayer, processedTbrEbData, profileFunction, dateUtil, rxBus)
        backgroundScope.launch { viewModel.facts.collect {} }
        runCurrent()
        return { runCurrent(); viewModel.facts.value }
    }

    private suspend fun temporaryBasal(rate: Double, isAbsolute: Boolean) {
        whenever(processedTbrEbData.getTempBasalIncludingConvertedExtended(any()))
            .thenReturn(TB(timestamp = start, type = TB.Type.NORMAL, isAbsolute = isAbsolute, rate = rate, duration = T.mins(30).msecs()))
    }

    @Test
    fun `a mode that ends is replaced at its end`() = runTest(dispatcher) {
        val suspended = RunningModeDisplayData(RM.Mode.SUSPENDED_BY_USER, start, T.secs(70).msecs())
        val closed = RunningModeDisplayData(RM.Mode.CLOSED_LOOP, start - T.days(1).msecs(), 0)
        runningMode.value = suspended
        whenever(cache.refreshRunningMode()).thenAnswer { if (dateUtil.now() >= suspended.timestamp + suspended.duration) runningMode.value = closed }
        val facts = factsOf()

        advanceTimeBy(T.secs(70).msecs() - 1)
        assertThat(facts().runningMode).isEqualTo(suspended)
        advanceTimeBy(1)
        assertThat(facts().runningMode).isEqualTo(closed)
    }

    @Test
    fun `a mode that ended while nobody looked is replaced at once, and asked for no faster when it comes back`() = runTest(dispatcher) {
        val over = RunningModeDisplayData(RM.Mode.SUSPENDED_BY_USER, start - T.mins(45).msecs(), T.mins(30).msecs())
        val closed = RunningModeDisplayData(RM.Mode.CLOSED_LOOP, start - T.days(1).msecs(), 0)
        runningMode.value = over
        val facts = factsOf()
        facts()
        verify(cache, times(1)).refreshRunningMode()
        advanceTimeBy(T.secs(30).msecs() - 1)
        verify(cache, times(1)).refreshRunningMode()

        whenever(cache.refreshRunningMode()).thenAnswer { runningMode.value = closed }
        assertThat(factsOf()().runningMode).isEqualTo(closed)
    }

    @Test
    fun `a target has the record it is about, and none when another one has replaced it`() = runTest(dispatcher) {
        val shown = TempTargetDisplayData("140", TempTargetState.ACTIVE, start, T.mins(60).msecs())
        fun record(id: Long, timestamp: Long) = TT(id = id, timestamp = timestamp, duration = shown.duration, reason = TT.Reason.CUSTOM, lowTarget = 140.0, highTarget = 140.0)
        tempTarget.value = shown
        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).thenReturn(record(id = 7, timestamp = start))
        assertThat(factsOf()().target).isEqualTo(TargetFacts(shown, recordId = 7))
        whenever(persistenceLayer.getTemporaryTargetActiveAt(any())).thenReturn(record(id = 8, timestamp = start + 1))
        assertThat(factsOf()().target).isEqualTo(TargetFacts(shown, recordId = null))
    }

    @Test
    fun `without a profile only a basal that does not need one is known`() = runTest(dispatcher) {
        assertThat(factsOf()().basal).isNull()
        temporaryBasal(rate = 50.0, isAbsolute = false)
        assertThat(factsOf()().basal).isNull()
        temporaryBasal(rate = 0.0, isAbsolute = false)
        assertThat(factsOf()().basal).isEqualTo(BasalFacts(0.0, profileRate = null, temporary = true))
    }

    @Test
    fun `basal is in units per hour also when the pump counts in percent`() = runTest(dispatcher) {
        whenever(profileFunction.getProfile()).thenReturn(profile)
        assertThat(factsOf()().basal).isEqualTo(BasalFacts(0.8, 0.8, temporary = false))
        temporaryBasal(rate = 150.0, isAbsolute = false)
        assertThat(factsOf()().basal!!.rate).isWithin(1e-9).of(1.2)
    }

    @Test
    fun `the request of the loop is known as soon as it has decided`() = runTest(dispatcher) {
        val facts = factsOf()
        assertThat(facts().loopRun).isNull()
        fun decide(rate: Double, duration: Int) {
            val result = mock<APSResult>()
            whenever(result.isTempBasalRequested).thenReturn(true)
            whenever(result.rate).thenReturn(rate)
            whenever(result.duration).thenReturn(duration)
            whenever(loop.lastRun).thenReturn(Loop.LastRun().apply { constraintsProcessed = result; lastAPSRun = start })
            rxBus.send(EventLoopUpdateGui())
        }
        decide(rate = 0.45, duration = 30)
        assertThat(facts().loopRun).isEqualTo(LoopRunFacts(start, Suggestion.Rate(0.45, 30)))
        decide(rate = 0.0, duration = 30)
        assertThat(facts().loopRun?.request).isEqualTo(Suggestion.Rate(0.0, 30))
        decide(rate = 0.0, duration = 0)
        assertThat(facts().loopRun?.request).isEqualTo(Suggestion.EndTemporaryBasal)
    }
}
