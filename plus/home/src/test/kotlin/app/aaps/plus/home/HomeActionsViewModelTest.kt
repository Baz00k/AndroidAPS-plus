package app.aaps.plus.home

import androidx.lifecycle.viewModelScope
import app.aaps.core.data.pump.defs.PumpDescription
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.pump.PumpWithConcentration
import app.aaps.core.interfaces.scenes.SceneStore
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.ClientRole
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.VisibilityContext
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.shared.tests.TestBase
import app.aaps.ui.compose.navigation.ElementAvailability
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.whenever
import java.util.concurrent.CopyOnWriteArrayList

@OptIn(ExperimentalCoroutinesApi::class)
internal class HomeActionsViewModelTest : TestBase() {

    @Mock lateinit var preferences: Preferences
    @Mock lateinit var config: Config
    @Mock lateinit var activePlugin: ActivePlugin
    @Mock lateinit var quickWizard: QuickWizard
    @Mock lateinit var automation: Automation
    @Mock lateinit var sceneStore: SceneStore
    @Mock lateinit var elementAvailability: ElementAvailability
    @Mock lateinit var cgmApps: CgmApps

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val pump = mock<PumpWithConcentration> { on { pumpDescription } doReturn PumpDescription() }
        whenever(activePlugin.activePump).thenReturn(pump)
        whenever(activePlugin.activePumpInternal).thenReturn(mock())
        whenever(preferences.observe(HomeStringKey.BarActions)).thenReturn(MutableStateFlow("[]"))
        whenever(preferences.observe(StringNonKey.TempTargetPresets)).thenReturn(MutableStateFlow("[]"))
        whenever(preferences.get(StringNonKey.TempTargetPresets)).thenReturn("[]")
        whenever(quickWizard.changes).thenReturn(MutableStateFlow(0))
        whenever(quickWizard.list()).thenReturn(arrayListOf())
        whenever(automation.events).thenReturn(MutableStateFlow(emptyList()))
        whenever(sceneStore.scenesFlow).thenReturn(MutableStateFlow("[]"))
        whenever(sceneStore.getScenes()).thenReturn(emptyList())
        whenever(elementAvailability.isAvailable(any())).thenReturn(true)
    }

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    @Test
    fun `the CGM apps are looked for beside the main thread, and none is offered before`() = runBlocking<Unit> {
        val askedOn = CopyOnWriteArrayList<Thread>()
        whenever(cgmApps.missing()).thenAnswer {
            askedOn += Thread.currentThread()
            setOf(ElementType.CGM_XDRIP)
        }
        val visibility = mock<VisibilityContext> {
            on { clientRole } doReturn ClientRole.Admin
            on { preferences } doReturn this@HomeActionsViewModelTest.preferences
        }
        val viewModel = HomeActionsViewModel(preferences, config, activePlugin, quickWizard, automation, sceneStore, mock(), elementAvailability, cgmApps, visibility, mock(), rxBus)
        assertThat(viewModel.catalog.value.cgmApp).isNull()

        assertThat(viewModel.catalog.first { it.cgmApp != null }.cgmApp).isEqualTo(ElementType.CGM_DEX)
        viewModel.viewModelScope.coroutineContext.job.cancelAndJoin()
        assertThat(askedOn).isNotEmpty()
        assertThat(askedOn).doesNotContain(Thread.currentThread())
    }
}
