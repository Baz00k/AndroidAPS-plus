package app.aaps.plus.home

import androidx.compose.runtime.Stable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.aaps.core.data.model.Scene
import app.aaps.core.data.model.SceneEndAction
import app.aaps.core.interfaces.automation.Automation
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.configuration.ExternalOptions
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.pump.actions.CustomAction
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventInitializationChanged
import app.aaps.core.interfaces.rx.events.EventPumpStatusChanged
import app.aaps.core.interfaces.scenes.SceneStore
import app.aaps.core.interfaces.tempTargets.toTTPresets
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.keys.interfaces.VisibilityContext
import app.aaps.core.objects.extensions.round
import app.aaps.core.objects.wizard.QuickWizard
import app.aaps.core.objects.wizard.QuickWizardEntry
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.formatMinutesAsDuration
import app.aaps.ui.compose.navigation.ElementAvailability
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import app.aaps.ui.compose.quickLaunch.QuickLaunchResolver
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn

/** The actions this phone has, and which of them the user put in the bar. */
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
@ViewModelKey
@Stable
@Inject
@Suppress("LongParameterList")
class HomeActionsViewModel(
    private val preferences: Preferences,
    private val config: Config,
    private val activePlugin: ActivePlugin,
    private val quickWizard: QuickWizard,
    private val automation: Automation,
    private val sceneStore: SceneStore,
    private val resolver: QuickLaunchResolver,
    private val elementAvailability: ElementAvailability,
    private val visibilityContext: VisibilityContext,
    private val iobCobCalculator: IobCobCalculator,
    private val rh: TextResolver,
    private val rxBus: RxBus
) : ViewModel() {

    init {
        preferences.registerPreferences(HomeStringKey.entries)
    }

    private val storedBar = preferences.observe(HomeStringKey.BarActions)

    val bar: StateFlow<List<String>> = storedBar.map(::barFromJson).stateIn(viewModelScope, SharingStarted.Eagerly, barFromJson(storedBar.value))

    // An automation's own conditions change without an event.
    private val ticker = flow {
        while (true) {
            emit(Unit)
            delay(REFRESH_MS)
        }
    }

    val catalog: StateFlow<ActionCatalog> = merge(
        ticker,
        preferences.observe(StringNonKey.TempTargetPresets),
        quickWizard.changes,
        automation.events,
        sceneStore.scenesFlow,
        rxBus.toFlow(EventInitializationChanged::class),
        rxBus.toFlow(EventPumpStatusChanged::class)
    ).map { readCatalog() }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_AFTER_MS), ActionCatalog(supported = supported()))

    fun setBar(keys: List<String>) = preferences.put(HomeStringKey.BarActions, barToJson(keys))

    fun pumpActions(actions: List<CustomAction>): List<PumpActionItem> = actions.map { PumpActionItem(rh.gs(it.name), it) }

    /** Rounded like the sum on the insulin card, so that the parts add up to it. */
    suspend fun insulinParts() = InsulinParts(
        bolus = iobCobCalculator.calculateIobFromBolus().round().iob,
        basal = iobCobCalculator.calculateIobFromTempBasalsIncludingConvertedExtended().round().basaliob
    )

    private suspend fun readCatalog(): ActionCatalog {
        val automations = if (!automation.executionEnabled || config.isEnabled(ExternalOptions.SHOW_USER_ACTIONS_ON_WATCH_ONLY)) emptyList()
        else automation.events.value.filter { it.userAction && it.isEnabled }
        return ActionCatalog(
            supported = supported(),
            quickWizards = quickWizard.list().filter { it.forDevice(QuickWizardEntry.DEVICE_PHONE) }.map { resolver.resolveItem(QuickLaunchAction.QuickWizardAction(it.guid())) },
            automations = automations.map { resolver.resolveItem(QuickLaunchAction.AutomationAction(it.id)) },
            runnableAutomations = automations.filter { it.canRun() }.map { it.id }.toSet(),
            targetPresets = preferences.get(StringNonKey.TempTargetPresets).toTTPresets().map { resolver.resolveItem(QuickLaunchAction.TempTargetPreset(it.id)) },
            scenes = sceneStore.getScenes().filter { it.isEnabled }.map { resolver.resolveItem(QuickLaunchAction.SceneAction(it.id)).copy(description = sceneDetail(it)) },
            pumpName = (activePlugin.activePumpInternal as? PluginBase)?.name
        )
    }

    /** How long it runs and what follows. Upstream also counts the scene's actions, which says nothing about them. */
    private fun sceneDetail(scene: Scene): String {
        val duration = if (scene.defaultDurationMinutes == 0) rh.gs(CoreUiStrings.scene_duration_indefinite) else formatMinutesAsDuration(scene.defaultDurationMinutes, rh)
        val next = (scene.endAction as? SceneEndAction.ChainScene)?.sceneId?.let(sceneStore::getScene)?.name ?: return duration
        return rh.gs(CoreUiStrings.scene_summary_with_chain, duration, next)
    }

    private fun supported(): Set<ElementType> {
        val pump = activePlugin.activePump
        val description = pump.pumpDescription
        return homeElements.filter { element ->
            element.isAvailable(visibilityContext) && elementAvailability.isAvailable(element) && when (element) {
                ElementType.TEMP_BASAL     -> description.isTempBasalCapable
                ElementType.EXTENDED_BOLUS -> description.isExtendedBolusCapable && !pump.isFakingTempsByExtendedBoluses
                // A patch is changed on the pump's own screen.
                ElementType.CANNULA_CHANGE -> !description.isPatchPump
                ElementType.PUMP           -> (activePlugin.activePumpInternal as? PluginBase)?.hasComposeContent() == true
                else                       -> true
            }
        }.toSet()
    }

    private companion object {

        const val REFRESH_MS = 30_000L
        const val STOP_AFTER_MS = 5_000L
    }
}
