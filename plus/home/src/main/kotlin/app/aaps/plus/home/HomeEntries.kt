package app.aaps.plus.home

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Restaurant
import androidx.compose.material.icons.filled.Search
import androidx.compose.ui.graphics.vector.ImageVector
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.pump.actions.CustomAction
import app.aaps.core.ui.compose.icons.IcCancelExtendedBolus
import app.aaps.core.ui.compose.icons.IcTbrCancel
import app.aaps.core.ui.compose.navigation.icon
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
    val pumpName: String? = null
)

/** What upstream's sheets know about the moment. A quick wizard is missing in [quickWizards] while upstream hides it. */
data class ActionMoment(
    val simpleMode: Boolean,
    val quickWizards: List<QuickWizardItem>,
    val scenes: List<SceneSheetItem>,
    val tempBasalRuns: Boolean,
    val extendedBolusRuns: Boolean,
    val glucoseIsCurrent: Boolean,
    val pumpActions: List<PumpActionItem>
)

data class PumpActionItem(val name: String, val action: CustomAction)

/** Upstream's screens on home, in the order More shows them. Upstream's simple mode hides those with [advanced]. */
private enum class Screen(
    val element: ElementType,
    val group: EntryGroup,
    @StringRes val label: Int,
    @StringRes val short: Int = label,
    val needs: HomeAction? = null,
    val advanced: Boolean = false,
    val onCard: Boolean = false,
    val ownIcon: ImageVector? = null
) {

    TEMP_TARGET(ElementType.TEMP_TARGET_MANAGEMENT, EntryGroup.QUICK, R.string.home_entry_temp_target, R.string.home_short_temp_target, HomeAction.TEMP_TARGET, onCard = true),
    LOOP_MODE(ElementType.RUNNING_MODE, EntryGroup.QUICK, R.string.home_loop_mode, onCard = true),

    CALCULATOR(ElementType.BOLUS_WIZARD, EntryGroup.INSULIN, R.string.home_calculator, needs = HomeAction.CALCULATOR, ownIcon = HomeIcons.Calculator),
    INSULIN(ElementType.INSULIN, EntryGroup.INSULIN, R.string.home_insulin, needs = HomeAction.INSULIN, onCard = true, ownIcon = HomeIcons.Syringe),
    CARBS(ElementType.CARBS, EntryGroup.INSULIN, R.string.home_carbs, needs = HomeAction.CARBS, onCard = true, ownIcon = Icons.Filled.Restaurant),
    TREATMENT(ElementType.TREATMENT, EntryGroup.INSULIN, R.string.home_entry_treatment, needs = HomeAction.TREATMENT),
    TEMP_BASAL(ElementType.TEMP_BASAL, EntryGroup.INSULIN, R.string.home_entry_temp_basal, R.string.home_short_temp_basal, HomeAction.TEMP_BASAL, advanced = true),
    EXTENDED_BOLUS(ElementType.EXTENDED_BOLUS, EntryGroup.INSULIN, R.string.home_entry_extended_bolus, needs = HomeAction.EXTENDED_BOLUS, advanced = true),
    FILL(ElementType.FILL, EntryGroup.INSULIN, R.string.home_entry_fill, needs = HomeAction.FILL),

    CANNULA_CHANGE(ElementType.CANNULA_CHANGE, EntryGroup.CHANGES, R.string.home_entry_cannula_change, needs = HomeAction.FILL),
    SENSOR_CHANGE(ElementType.SENSOR_INSERT, EntryGroup.CHANGES, R.string.home_entry_sensor_change, needs = HomeAction.LOG_ENTRY),
    BATTERY_CHANGE(ElementType.BATTERY_CHANGE, EntryGroup.CHANGES, R.string.home_entry_battery_change, needs = HomeAction.LOG_ENTRY),
    SITE_ROTATION(ElementType.SITE_ROTATION, EntryGroup.CHANGES, R.string.home_entry_site_rotation, needs = HomeAction.LOG_ENTRY),

    BG_CHECK(ElementType.BG_CHECK, EntryGroup.GLUCOSE, R.string.home_entry_bg_check, needs = HomeAction.LOG_ENTRY, advanced = true),
    CALIBRATION(ElementType.CALIBRATION, EntryGroup.GLUCOSE, R.string.home_entry_calibration),
    CGM_XDRIP(ElementType.CGM_XDRIP, EntryGroup.GLUCOSE, R.string.home_cgm_app),
    CGM_DEX(ElementType.CGM_DEX, EntryGroup.GLUCOSE, R.string.home_cgm_app),

    NOTE(ElementType.NOTE, EntryGroup.LOG, R.string.home_entry_note, needs = HomeAction.LOG_ENTRY, advanced = true),
    EXERCISE(ElementType.EXERCISE, EntryGroup.LOG, R.string.home_entry_exercise, needs = HomeAction.LOG_ENTRY, advanced = true),
    QUESTION(ElementType.QUESTION, EntryGroup.LOG, R.string.home_entry_question, needs = HomeAction.LOG_ENTRY, advanced = true),
    ANNOUNCEMENT(ElementType.ANNOUNCEMENT, EntryGroup.LOG, R.string.home_entry_announcement, needs = HomeAction.LOG_ENTRY, advanced = true),

    HISTORY(ElementType.HISTORY_BROWSER, EntryGroup.APP, R.string.home_entry_history),
    TREATMENTS(ElementType.TREATMENTS, EntryGroup.APP, R.string.home_entry_treatments, needs = HomeAction.TREATMENTS_LIST),
    STATISTICS(ElementType.STATISTICS, EntryGroup.APP, R.string.home_entry_statistics),
    SETTINGS(ElementType.SETTINGS, EntryGroup.APP, R.string.home_entry_settings),

    PROFILE(ElementType.PROFILE_MANAGEMENT, EntryGroup.SET_UP, R.string.home_entry_profile, needs = HomeAction.PROFILE, onCard = true),
    QUICK_WIZARDS(ElementType.QUICK_WIZARD_MANAGEMENT, EntryGroup.SET_UP, R.string.home_quick_wizards),
    SCENES(ElementType.SCENE_MANAGEMENT, EntryGroup.SET_UP, R.string.home_scenes),
    AUTOMATIONS(ElementType.AUTOMATION_MANAGEMENT, EntryGroup.SET_UP, R.string.home_automations),
    INSULIN_SETTINGS(ElementType.INSULIN_MANAGEMENT, EntryGroup.SET_UP, R.string.home_entry_insulin_settings),
    FOOD(ElementType.FOOD_MANAGEMENT, EntryGroup.SET_UP, R.string.home_entry_food),
    PUMP(ElementType.PUMP, EntryGroup.SET_UP, R.string.home_pump),
    AUTHORIZED_CLIENTS(ElementType.AUTHORIZED_CLIENTS, EntryGroup.SET_UP, R.string.home_entry_authorized_clients)
}

/** The screens home can open. The catalog says which of them this phone supports. */
internal val homeElements: List<ElementType> = Screen.entries.map { it.element }

internal const val INSULIN_ON_BOARD_KEY = "insulin_on_board"

/** What the pump cannot do and what upstream's simple mode hides is absent. What cannot be used now is off, with its reason. */
fun homeEntries(catalog: ActionCatalog, moment: ActionMoment): List<HomeEntry> = buildList {
    for (item in catalog.quickWizards) add(quickWizard(item, moment.quickWizards.find { it.guid == item.action.dynamicId }))
    for (item in catalog.scenes) add(scene(item, moment.scenes.find { it.id == item.action.dynamicId }))
    for (item in catalog.automations) add(automation(item, canRun = item.action.dynamicId in catalog.runnableAutomations))
    for (item in catalog.targetPresets) add(launch(item, HomeAction.TEMP_TARGET))

    for (screen in Screen.entries) {
        if (screen.element in catalog.supported && !(screen.advanced && moment.simpleMode)) add(entry(screen, catalog, moment))
    }
    add(HomeEntry(INSULIN_ON_BOARD_KEY, EntryGroup.INSULIN, EntryName.Fixed(R.string.home_entry_insulin_on_board, R.string.home_short_insulin_on_board), HomeIcons.Syringe, EntryTarget.InsulinOnBoard))
    for (item in moment.pumpActions) add(
        // Upstream runs these at once, without a confirmation: not something to sit where a thumb passes by.
        HomeEntry("pump:${item.action.customActionType.getKey()}", EntryGroup.PUMP, EntryName.Given(item.name), item.action.icon, EntryTarget.PumpAction(item.action.customActionType), canBeInBar = false)
    )
    add(HomeEntry("search", EntryGroup.APP, EntryName.Fixed(R.string.home_entry_search), Icons.Filled.Search, EntryTarget.Search))
}

private fun entry(screen: Screen, catalog: ActionCatalog, moment: ActionMoment): HomeEntry {
    val action = StaticAction(screen.element)
    val start = HomeEntry(
        key = action.homeKey,
        group = screen.group,
        name = EntryName.Fixed(screen.label, screen.short),
        icon = screen.ownIcon ?: screen.element.icon(),
        opens = EntryTarget.Launch(action),
        needs = screen.needs,
        onCard = screen.onCard
    )
    return when {
        screen == Screen.TEMP_BASAL && moment.tempBasalRuns         -> start.copy(
            name = EntryName.Fixed(R.string.home_entry_cancel_temp_basal, R.string.home_short_cancel_temp_basal),
            icon = IcTbrCancel, opens = EntryTarget.CancelTempBasal, needs = HomeAction.CANCEL_RUNNING
        )

        screen == Screen.EXTENDED_BOLUS && moment.extendedBolusRuns -> start.copy(
            name = EntryName.Fixed(R.string.home_entry_cancel_extended_bolus, R.string.home_short_cancel_extended_bolus),
            icon = IcCancelExtendedBolus, opens = EntryTarget.CancelExtendedBolus, needs = HomeAction.CANCEL_RUNNING
        )

        screen == Screen.CALIBRATION && !moment.glucoseIsCurrent    -> start.copy(refusal = Availability.Off(OffReason.NO_GLUCOSE))
        screen == Screen.PUMP                                       -> start.copy(detail = catalog.pumpName)
        else                                                        -> start
    }
}

private fun launch(item: ResolvedQuickLaunchItem, needs: HomeAction) =
    HomeEntry(item.action.homeKey, EntryGroup.QUICK, EntryName.Given(item.label), item.icon, EntryTarget.Launch(item.action), item.description, needs)

private fun quickWizard(item: ResolvedQuickLaunchItem, now: QuickWizardItem?): HomeEntry {
    if (now == null) return launch(item, HomeAction.CARBS).copy(refusal = Availability.Off(OffReason.OUTSIDE_HOURS), offeredNow = false)
    return launch(item, if (now.mode == QUICK_WIZARD_CARBS) HomeAction.CARBS else HomeAction.QUICK_WIZARD_WITH_INSULIN).copy(
        detail = now.detail ?: item.description,
        refusal = now.disabledReason?.let { Availability.Refused(it, R.string.home_calculator, HomeDestination.CALCULATOR) }
    )
}

private fun scene(item: ResolvedQuickLaunchItem, now: SceneSheetItem?) = launch(item, HomeAction.SCENE).copy(
    refusal = now?.activationReason?.let { Availability.Refused(it, R.string.home_scenes, HomeDestination.SCENES) }
)

private fun automation(item: ResolvedQuickLaunchItem, canRun: Boolean) = launch(item, HomeAction.AUTOMATION).copy(
    refusal = if (canRun) null else Availability.Off(OffReason.CONDITIONS_NOT_MET),
    offeredNow = canRun
)

private const val QUICK_WIZARD_CARBS = 2
