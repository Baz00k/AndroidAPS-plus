package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.actions.CustomAction
import app.aaps.ui.compose.main.QuickWizardItem
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction.StaticAction
import app.aaps.ui.compose.quickLaunch.ResolvedQuickLaunchItem
import app.aaps.ui.compose.scenesSheet.SceneSheetItem

/** What exists on this phone, whether or not it can be used at the moment. */
data class ActionCatalog(
    /** What this build, pump and glucose source support. */
    val supported: Set<ElementType> = emptySet(),
    val quickWizards: List<ResolvedQuickLaunchItem> = emptyList(),
    val automations: List<ResolvedQuickLaunchItem> = emptyList(),
    /** Ids of the automations whose own conditions are met. */
    val runnableAutomations: Set<String> = emptySet(),
    val targetPresets: List<ResolvedQuickLaunchItem> = emptyList(),
    val scenes: List<ResolvedQuickLaunchItem> = emptyList(),
    val pumpName: String? = null,
    /** Upstream's words for what the Ongoing scene is. */
    val ongoingSceneMeaning: String? = null,
    /** Apps of the glucose sources in use that are not on this phone. */
    val missingCgmApps: Set<ElementType> = emptySet()
) {

    /** The app of the glucose source in use, null when it has none AAPS can open. */
    val cgmApp: ElementType? get() = listOf(ElementType.CGM_DEX, ElementType.CGM_XDRIP).firstOrNull { it in supported && it !in missingCgmApps }
}

/** What upstream's sheets know about the moment. A quick wizard is missing in [quickWizards] while upstream hides it. */
data class ActionMoment(
    val simpleMode: Boolean,
    val quickWizards: List<QuickWizardItem>,
    val scenes: List<SceneSheetItem>,
    val runningScene: RunningScene?,
    val tempBasalRuns: Boolean,
    val extendedBolusRuns: Boolean,
    val glucoseIsCurrent: Boolean,
    val pumpActions: List<PumpActionItem>
)

data class PumpActionItem(val name: String, val action: CustomAction)

/** Upstream's screens on home, in the order More shows them. Upstream's simple mode hides those with [advanced]. */
private enum class Screen(
    val element: ElementType,
    val icon: ImageVector,
    val group: EntryGroup,
    @StringRes val label: Int,
    @StringRes val short: Int = label,
    val needs: HomeAction? = null,
    val advanced: Boolean = false,
    val onCard: Boolean = false
) {

    TEMP_TARGET(ElementType.TEMP_TARGET_MANAGEMENT, HomeIcons.Target, EntryGroup.QUICK, R.string.home_entry_temp_target, R.string.home_short_temp_target, HomeAction.TEMP_TARGET, onCard = true),
    LOOP_MODE(ElementType.RUNNING_MODE, Icons.Filled.RadioButtonChecked, EntryGroup.QUICK, R.string.home_loop_mode, onCard = true),

    CALCULATOR(ElementType.BOLUS_WIZARD, HomeIcons.Calculator, EntryGroup.INSULIN, R.string.home_calculator, needs = HomeAction.CALCULATOR),
    INSULIN(ElementType.INSULIN, HomeIcons.Syringe, EntryGroup.INSULIN, R.string.home_insulin, needs = HomeAction.INSULIN, onCard = true),
    CARBS(ElementType.CARBS, Icons.Filled.Restaurant, EntryGroup.INSULIN, R.string.home_carbs, needs = HomeAction.CARBS, onCard = true),
    TREATMENT(ElementType.TREATMENT, HomeIcons.InsulinAndCarbs, EntryGroup.INSULIN, R.string.home_entry_treatment, needs = HomeAction.TREATMENT),
    TEMP_BASAL(ElementType.TEMP_BASAL, HomeIcons.TempBasal, EntryGroup.INSULIN, R.string.home_entry_temp_basal, R.string.home_short_temp_basal, HomeAction.TEMP_BASAL, advanced = true),
    EXTENDED_BOLUS(ElementType.EXTENDED_BOLUS, HomeIcons.ExtendedBolus, EntryGroup.INSULIN, R.string.home_entry_extended_bolus, needs = HomeAction.EXTENDED_BOLUS, advanced = true),
    FILL(ElementType.FILL, HomeIcons.Reservoir, EntryGroup.INSULIN, R.string.home_entry_fill, needs = HomeAction.FILL),

    CANNULA_CHANGE(ElementType.CANNULA_CHANGE, HomeIcons.Cannula, EntryGroup.CHANGES, R.string.home_entry_cannula_change, needs = HomeAction.FILL),
    SENSOR_CHANGE(ElementType.SENSOR_INSERT, HomeIcons.Sensor, EntryGroup.CHANGES, R.string.home_entry_sensor_change, needs = HomeAction.LOG_ENTRY),
    BATTERY_CHANGE(ElementType.BATTERY_CHANGE, HomeIcons.Battery, EntryGroup.CHANGES, R.string.home_entry_battery_change, needs = HomeAction.LOG_ENTRY),
    SITE_ROTATION(ElementType.SITE_ROTATION, HomeIcons.SiteRotation, EntryGroup.CHANGES, R.string.home_entry_site_rotation, needs = HomeAction.LOG_ENTRY),

    BG_CHECK(ElementType.BG_CHECK, HomeIcons.BgCheck, EntryGroup.GLUCOSE, R.string.home_entry_bg_check, needs = HomeAction.LOG_ENTRY, advanced = true),
    CALIBRATION(ElementType.CALIBRATION, HomeIcons.Calibration, EntryGroup.GLUCOSE, R.string.home_entry_calibration),
    CGM_XDRIP(ElementType.CGM_XDRIP, HomeIcons.CgmApp, EntryGroup.GLUCOSE, R.string.home_cgm_app),
    CGM_DEX(ElementType.CGM_DEX, HomeIcons.CgmApp, EntryGroup.GLUCOSE, R.string.home_cgm_app),

    NOTE(ElementType.NOTE, HomeIcons.Note, EntryGroup.LOG, R.string.home_entry_note, needs = HomeAction.LOG_ENTRY, advanced = true),
    EXERCISE(ElementType.EXERCISE, HomeIcons.Exercise, EntryGroup.LOG, R.string.home_entry_exercise, needs = HomeAction.LOG_ENTRY, advanced = true),
    QUESTION(ElementType.QUESTION, HomeIcons.Question, EntryGroup.LOG, R.string.home_entry_question, needs = HomeAction.LOG_ENTRY, advanced = true),
    ANNOUNCEMENT(ElementType.ANNOUNCEMENT, HomeIcons.Announcement, EntryGroup.LOG, R.string.home_entry_announcement, needs = HomeAction.LOG_ENTRY, advanced = true),

    HISTORY(ElementType.HISTORY_BROWSER, HomeIcons.History, EntryGroup.APP, R.string.home_entry_history),
    TREATMENTS(ElementType.TREATMENTS, HomeIcons.Treatments, EntryGroup.APP, R.string.home_entry_treatments, needs = HomeAction.TREATMENTS_LIST),
    STATISTICS(ElementType.STATISTICS, HomeIcons.Statistics, EntryGroup.APP, R.string.home_entry_statistics),
    SETTINGS(ElementType.SETTINGS, Icons.Outlined.Settings, EntryGroup.APP, R.string.home_entry_settings),

    PROFILE(ElementType.PROFILE_MANAGEMENT, HomeIcons.Profile, EntryGroup.SET_UP, R.string.home_entry_profile, needs = HomeAction.PROFILE, onCard = true),
    QUICK_WIZARDS(ElementType.QUICK_WIZARD_MANAGEMENT, HomeIcons.QuickWizard, EntryGroup.SET_UP, R.string.home_quick_wizards),
    SCENES(ElementType.SCENE_MANAGEMENT, HomeIcons.Scenes, EntryGroup.SET_UP, R.string.home_scenes),
    AUTOMATIONS(ElementType.AUTOMATION_MANAGEMENT, HomeIcons.Automation, EntryGroup.SET_UP, R.string.home_automations),
    INSULIN_SETTINGS(ElementType.INSULIN_MANAGEMENT, HomeIcons.InsulinSettings, EntryGroup.SET_UP, R.string.home_entry_insulin_settings),
    FOOD(ElementType.FOOD_MANAGEMENT, HomeIcons.Food, EntryGroup.SET_UP, R.string.home_entry_food),
    PUMP(ElementType.PUMP, HomeIcons.Pump, EntryGroup.SET_UP, R.string.home_pump),
    AUTHORIZED_CLIENTS(ElementType.AUTHORIZED_CLIENTS, HomeIcons.AuthorizedClients, EntryGroup.SET_UP, R.string.home_entry_authorized_clients)
}

/** The screens home can open. The catalog says which of them this phone supports. */
internal val homeElements: List<ElementType> = Screen.entries.map { it.element }

internal const val INSULIN_ON_BOARD_KEY = "insulin_on_board"
internal const val ONGOING_SCENE_KEY = "ongoing_scene"

/** What the pump cannot do and what upstream's simple mode hides is absent. What cannot be used now is off, with its reason. */
fun homeEntries(catalog: ActionCatalog, moment: ActionMoment): List<HomeEntry> = buildList {
    for (item in catalog.quickWizards) add(quickWizard(item, moment.quickWizards.find { it.guid == item.action.dynamicId }))
    for (item in catalog.scenes) add(scene(item, moment.scenes.find { it.id == item.action.dynamicId }))
    if (ElementType.SCENE_MANAGEMENT in catalog.supported) add(ongoingScene(catalog, moment.runningScene))
    for (item in catalog.automations) add(automation(item, canRun = item.action.dynamicId in catalog.runnableAutomations))
    for (item in catalog.targetPresets) add(launch(item, HomeIcons.Target, HomeAction.TEMP_TARGET))

    for (screen in Screen.entries) {
        if (screen.element in catalog.supported && !(screen.advanced && moment.simpleMode)) add(entry(screen, catalog, moment))
    }
    add(HomeEntry(INSULIN_ON_BOARD_KEY, EntryGroup.INSULIN, EntryName.Fixed(R.string.home_entry_insulin_on_board, R.string.home_short_insulin_on_board), HomeIcons.InsulinOnBoard, EntryTarget.InsulinOnBoard))
    for (item in moment.pumpActions) add(
        // Upstream runs these at once, without a confirmation: not something to sit where a thumb passes by.
        HomeEntry("pump:${item.action.customActionType.getKey()}", EntryGroup.PUMP, EntryName.Given(item.name), item.action.icon, EntryTarget.PumpAction(item.action.customActionType), canBeInBar = false)
    )
    add(HomeEntry("search", EntryGroup.APP, EntryName.Fixed(R.string.home_entry_search), HomeIcons.Search, EntryTarget.Search))
}

private fun entry(screen: Screen, catalog: ActionCatalog, moment: ActionMoment): HomeEntry {
    val action = StaticAction(screen.element)
    val start = HomeEntry(
        key = action.homeKey,
        group = screen.group,
        name = EntryName.Fixed(screen.label, screen.short),
        icon = screen.icon,
        opens = EntryTarget.Launch(action),
        needs = screen.needs,
        onCard = screen.onCard
    )
    return when {
        screen == Screen.TEMP_BASAL && moment.tempBasalRuns         -> start.copy(
            name = EntryName.Fixed(R.string.home_entry_cancel_temp_basal, R.string.home_short_cancel_temp_basal),
            icon = HomeIcons.CancelTempBasal, opens = EntryTarget.CancelTempBasal, needs = HomeAction.CANCEL_RUNNING
        )

        screen == Screen.EXTENDED_BOLUS && moment.extendedBolusRuns -> start.copy(
            name = EntryName.Fixed(R.string.home_entry_cancel_extended_bolus, R.string.home_short_cancel_extended_bolus),
            icon = HomeIcons.CancelExtendedBolus, opens = EntryTarget.CancelExtendedBolus, needs = HomeAction.CANCEL_RUNNING
        )

        screen == Screen.CALIBRATION && !moment.glucoseIsCurrent    -> start.copy(refusal = Availability.Off(OffReason.NO_GLUCOSE))
        screen.element in catalog.missingCgmApps                    -> start.copy(refusal = Availability.Off(OffReason.CGM_APP_MISSING))
        screen == Screen.PUMP                                       -> start.copy(detail = catalog.pumpName)
        // Their cards open the running scene, which leaves a Hypo target and the choice of a profile to these.
        screen.element in OWNED_BY_SCENE                             -> start.copy(onCard = moment.runningScene == null)
        else                                                        -> start
    }
}

private fun launch(item: ResolvedQuickLaunchItem, icon: ImageVector, needs: HomeAction) =
    HomeEntry(item.action.homeKey, EntryGroup.QUICK, EntryName.Given(item.label), icon, EntryTarget.Launch(item.action), item.description, needs)

private fun quickWizard(item: ResolvedQuickLaunchItem, now: QuickWizardItem?): HomeEntry {
    if (now == null) return launch(item, HomeIcons.QuickWizard, HomeAction.CARBS).copy(refusal = Availability.Off(OffReason.OUTSIDE_HOURS), offeredNow = false)
    return launch(item, HomeIcons.QuickWizard, if (now.mode == QUICK_WIZARD_CARBS) HomeAction.CARBS else HomeAction.QUICK_WIZARD_WITH_INSULIN).copy(
        detail = now.detail ?: item.description,
        refusal = now.disabledReason?.let { Availability.Refused(it, R.string.home_calculator, HomeDestination.CALCULATOR) }
    )
}

/** The icon is the one the user chose. */
private fun scene(item: ResolvedQuickLaunchItem, now: SceneSheetItem?) = launch(item, item.icon, HomeAction.SCENE).copy(
    refusal = now?.activationReason?.let { Availability.Refused(it, R.string.home_scenes, HomeDestination.SCENES) }
)

/** The running scene can be changed and ended also while the loop is held. Only the start of one needs the loop. */
private fun ongoingScene(catalog: ActionCatalog, running: RunningScene?): HomeEntry {
    val start = HomeEntry(ONGOING_SCENE_KEY, EntryGroup.QUICK, EntryName.Fixed(R.string.home_entry_ongoing_scene), HomeIcons.OngoingScene, EntryTarget.Scene, catalog.ongoingSceneMeaning, HomeAction.SCENE)
    if (running == null) return start
    return start.copy(name = EntryName.Fixed(if (running.canChange) R.string.home_entry_change_scene else R.string.home_entry_end_scene), detail = running.name, needs = null)
}

private fun automation(item: ResolvedQuickLaunchItem, canRun: Boolean) = launch(item, HomeIcons.Automation, HomeAction.AUTOMATION).copy(
    refusal = if (canRun) null else Availability.Off(OffReason.CONDITIONS_NOT_MET),
    offeredNow = canRun
)

private val OWNED_BY_SCENE = setOf(ElementType.TEMP_TARGET_MANAGEMENT, ElementType.PROFILE_MANAGEMENT)
private const val QUICK_WIZARD_CARBS = 2
