package app.aaps.plus.home

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Fastfood
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.GppMaybe
import androidx.compose.material.icons.filled.ManageAccounts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.interfaces.bgQualityCheck.BgQualityCheck
import app.aaps.core.interfaces.clientcontrol.ClientControlActionDispatcher
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.constraints.Objectives
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.interfaces.notifications.AapsNotification
import app.aaps.core.interfaces.notifications.AlarmSound
import app.aaps.core.interfaces.notifications.NotificationHandle
import app.aaps.core.interfaces.notifications.NotificationManager
import app.aaps.core.interfaces.plugin.ActivePlugin
import app.aaps.core.interfaces.plugin.PluginBase
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.interfaces.queue.CommandQueue
import app.aaps.core.interfaces.ui.UiInteraction
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalDateUtil
import app.aaps.core.ui.compose.LocalProfileUtil
import app.aaps.core.ui.compose.LocalSnackbarHostState
import app.aaps.core.ui.compose.TABLET_MIN_SW_DP
import app.aaps.core.ui.compose.icons.IcAutomation
import app.aaps.core.ui.compose.icons.Pump
import app.aaps.core.ui.compose.isLandscape
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.navigation.NavigationRequest
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.smallestScreenWidthDp
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.UiStrings
import app.aaps.plus.home.graph.HomeGraph
import app.aaps.plus.home.graph.HomeGraphViewModel
import app.aaps.ui.compose.aboutDialog.AboutAlertDialog
import app.aaps.ui.compose.loopSheet.LoopActionBottomSheet
import app.aaps.ui.compose.loopSheet.LoopActionViewModel
import app.aaps.ui.compose.main.MainDrawer
import app.aaps.ui.compose.main.MainViewModel
import app.aaps.ui.compose.maintenance.ImportSource
import app.aaps.ui.compose.maintenance.MaintenanceDialogs
import app.aaps.ui.compose.maintenance.MaintenanceViewModel
import app.aaps.ui.compose.manageSheet.ManageSheetHost
import app.aaps.ui.compose.manageSheet.ManageViewModel
import app.aaps.ui.compose.notificationsSheet.NotificationBottomSheet
import app.aaps.ui.compose.overview.chips.ChipsViewModel
import app.aaps.ui.compose.overview.graphs.GraphViewModel
import app.aaps.ui.compose.overview.statusLights.StatusViewModel
import app.aaps.ui.compose.permissionsSheet.PermissionsViewModel
import app.aaps.ui.compose.quickLaunch.QuickLaunchAction
import app.aaps.ui.compose.scenesSheet.ScenesBottomSheet
import app.aaps.ui.compose.scenesSheet.ScenesViewModel
import app.aaps.ui.compose.treatmentsSheet.TreatmentBottomSheet
import app.aaps.ui.compose.treatmentsSheet.TreatmentViewModel
import app.aaps.ui.search.BuiltInSearchables
import app.aaps.ui.search.SearchIndexEntry
import app.aaps.ui.search.SearchViewModel
import kotlinx.coroutines.launch
import app.aaps.ui.compose.main.OverviewScreen as UpstreamHome

/** Takes upstream's parameters, so that the main activity calls either home. Phones in portrait get the new one. */
@Composable
@Suppress("LongParameterList", "LongMethod")
fun HomeScreen(
    mainViewModel: MainViewModel,
    manageViewModel: ManageViewModel,
    maintenanceViewModel: MaintenanceViewModel,
    statusViewModel: StatusViewModel,
    treatmentViewModel: TreatmentViewModel,
    scenesViewModel: ScenesViewModel,
    loopActionViewModel: LoopActionViewModel,
    searchViewModel: SearchViewModel,
    permissionsViewModel: PermissionsViewModel,
    graphViewModel: GraphViewModel,
    chipsViewModel: ChipsViewModel,
    activePlugin: ActivePlugin,
    config: Config,
    objectives: Objectives,
    bgQualityCheck: BgQualityCheck,
    notificationManager: NotificationManager,
    uiInteraction: UiInteraction,
    builtInSearchables: BuiltInSearchables,
    bolusProgressData: BolusProgressData,
    clientControlActionDispatcher: ClientControlActionDispatcher,
    commandQueue: CommandQueue,
    pumpCommunicationStatus: PumpCommunicationStatus,
    appName: String,
    onNavigate: (NavigationRequest) -> Unit,
    onSearchResultClick: (SearchIndexEntry) -> Unit,
    onNotificationActionClick: (AapsNotification) -> Unit,
    onQuickLaunchActionClick: (QuickLaunchAction) -> Unit,
    onImportSettingsNavigate: (ImportSource) -> Unit,
    onDirectoryClick: () -> Unit,
    onLaunchBrowser: (String) -> Unit,
    onBringToForeground: () -> Unit,
    onRecreateActivity: () -> Unit,
    autoShowNotificationSheet: Boolean,
    onAutoShowConsumed: () -> Unit
) {
    if (config.AAPSCLIENT || isLandscape() || smallestScreenWidthDp() >= TABLET_MIN_SW_DP) {
        UpstreamHome(
            mainViewModel = mainViewModel,
            manageViewModel = manageViewModel,
            maintenanceViewModel = maintenanceViewModel,
            statusViewModel = statusViewModel,
            treatmentViewModel = treatmentViewModel,
            scenesViewModel = scenesViewModel,
            loopActionViewModel = loopActionViewModel,
            searchViewModel = searchViewModel,
            permissionsViewModel = permissionsViewModel,
            graphViewModel = graphViewModel,
            chipsViewModel = chipsViewModel,
            activePlugin = activePlugin,
            config = config,
            objectives = objectives,
            bgQualityCheck = bgQualityCheck,
            notificationManager = notificationManager,
            uiInteraction = uiInteraction,
            builtInSearchables = builtInSearchables,
            bolusProgressData = bolusProgressData,
            clientControlActionDispatcher = clientControlActionDispatcher,
            commandQueue = commandQueue,
            pumpCommunicationStatus = pumpCommunicationStatus,
            appName = appName,
            onNavigate = onNavigate,
            onSearchResultClick = onSearchResultClick,
            onNotificationActionClick = onNotificationActionClick,
            onQuickLaunchActionClick = onQuickLaunchActionClick,
            onImportSettingsNavigate = onImportSettingsNavigate,
            onDirectoryClick = onDirectoryClick,
            onLaunchBrowser = onLaunchBrowser,
            onBringToForeground = onBringToForeground,
            onRecreateActivity = onRecreateActivity,
            autoShowNotificationSheet = autoShowNotificationSheet,
            onAutoShowConsumed = onAutoShowConsumed
        )
        return
    }

    val homeViewModel = metroViewModel<HomeViewModel>()
    val homeGraphViewModel = metroViewModel<HomeGraphViewModel>()
    val therapyViewModel = metroViewModel<TherapyViewModel>()
    val main by mainViewModel.uiState.collectAsStateWithLifecycle()
    val notifications by notificationManager.notifications.collectAsStateWithLifecycle()
    val activeScene by mainViewModel.activeSceneState.collectAsStateWithLifecycle()
    val sceneExpired by mainViewModel.sceneExpired.collectAsStateWithLifecycle()
    val bgInfo by graphViewModel.bgInfoState.collectAsStateWithLifecycle()
    val tick by graphViewModel.nowTimestamp.collectAsStateWithLifecycle()
    val iob by chipsViewModel.iobUiState.collectAsStateWithLifecycle()
    val cob by chipsViewModel.cobUiState.collectAsStateWithLifecycle()
    val carbs by homeViewModel.carbs.collectAsStateWithLifecycle()
    val pump by homeViewModel.pump.collectAsStateWithLifecycle()
    val therapyFacts by therapyViewModel.facts.collectAsStateWithLifecycle()
    val supplies by statusViewModel.uiState.collectAsStateWithLifecycle()
    val search by searchViewModel.uiState.collectAsStateWithLifecycle()
    val permissions by permissionsViewModel.uiState.collectAsStateWithLifecycle()
    val scenes by scenesViewModel.uiState.collectAsStateWithLifecycle()
    val loopAction by loopActionViewModel.uiState.collectAsStateWithLifecycle()
    val bgQuality by bgQualityCheck.stateFlow.collectAsStateWithLifecycle()

    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    var sheet by remember { mutableStateOf<HomeSheet?>(null) }
    val manageSheet = ManageSheetHost(
        manageViewModel = manageViewModel,
        isSimpleMode = main.isSimpleMode,
        onNavigate = onNavigate,
        onActionsError = { comment, title -> uiInteraction.runAlarm(comment, title, AlarmSound.BOLUS_ERROR) }
    )

    LaunchedEffect(autoShowNotificationSheet) {
        if (autoShowNotificationSheet) {
            sheet = HomeSheet.ALERTS
            onAutoShowConsumed()
        }
    }
    LaunchedEffect(notifications.isEmpty()) {
        if (notifications.isEmpty() && sheet == HomeSheet.ALERTS) sheet = null
    }

    fun open(type: ElementType) = onNavigate(NavigationRequest.Element(type))
    fun open(plugin: PluginBase) = onNavigate(NavigationRequest.Plugin(plugin::class.simpleName.orEmpty()))

    val sourcePlugin = (activePlugin.activeBgSource as? PluginBase)?.takeIf { it.hasComposeContent() }
    val attention = buildList {
        val waiting = stringResource(UiStrings.a11y_badge_attention)
        if (!pump.initialized || pump.suspended) (activePlugin.activePumpInternal as? PluginBase)?.takeIf { it.hasComposeContent() }?.let {
            add(MoreItem(it.label(), it.pluginDescription.icon ?: Pump, waiting) { open(it) })
        }
        if (bgQuality == BgQualityCheck.State.FLAT || bgQuality == BgQualityCheck.State.DOUBLED) sourcePlugin?.let {
            add(MoreItem(it.label(), it.pluginDescription.icon ?: Icons.Default.Warning, bgQualityCheck.stateDescription()) { open(it) })
        }
        if (permissions.hasAnyMissing) add(MoreItem(stringResource(UiStrings.permission_nav_label), Icons.Default.GppMaybe, waiting) { permissionsViewModel.showSheet() })
        val objectivesPlugin = objectives as? PluginBase
        if (config.APS && objectives.accomplishedCount < objectives.size && objectivesPlugin?.isEnabled() == true && objectivesPlugin.hasComposeContent()) {
            val progress = stringResource(UiStrings.a11y_objectives_progress, objectives.accomplishedCount, objectives.size)
            add(MoreItem(objectivesPlugin.label(), objectivesPlugin.pluginDescription.icon ?: Icons.Default.Flag, progress) { open(objectivesPlugin) })
        }
    }

    val dateUtil = LocalDateUtil.current
    val now = remember(tick, bgInfo, therapyFacts) { dateUtil.now() }
    val state = homeState(
        now = now,
        units = LocalProfileUtil.current.units,
        bgInfo = bgInfo.bgInfo,
        iob = iob,
        carbs = carbs,
        therapy = therapy(
            now = now,
            facts = therapyFacts,
            pump = pump,
            suggestionWaits = loopAction.actionAvailable,
            activeScene = activeScene,
            supplies = supplies
        ),
        pump = pump,
        main = main,
        activeScene = activeScene,
        sceneExpired = sceneExpired,
        notifications = notifications,
        hasCgmApp = homeViewModel.cgmApp() != null,
        hasSourceScreen = sourcePlugin != null,
        moreNeedsAttention = attention.isNotEmpty()
    )

    fun open(destination: HomeDestination) = when (destination) {
        HomeDestination.INSULIN         -> open(ElementType.INSULIN)
        HomeDestination.CARBS           -> open(ElementType.CARBS)
        HomeDestination.CALCULATOR      -> open(ElementType.BOLUS_WIZARD)
        HomeDestination.TEMP_TARGETS    -> open(ElementType.TEMP_TARGET_MANAGEMENT)
        HomeDestination.PROFILES        -> open(ElementType.PROFILE_MANAGEMENT)
        HomeDestination.LOOP_MODE       -> open(ElementType.RUNNING_MODE)
        HomeDestination.LOOP_SUGGESTION -> sheet = HomeSheet.LOOP
        HomeDestination.SUPPLIES        -> sheet = HomeSheet.SUPPLIES
        HomeDestination.FILL            -> open(ElementType.FILL)
        HomeDestination.CANNULA_CHANGE  -> open(ElementType.CANNULA_CHANGE)
        HomeDestination.SENSOR_CHANGE   -> open(ElementType.SENSOR_INSERT)
        HomeDestination.BATTERY_CHANGE  -> open(ElementType.BATTERY_CHANGE)
        HomeDestination.PUMP            -> open(ElementType.PUMP)
        HomeDestination.CGM_APP         -> homeViewModel.cgmApp()?.let { open(it) } ?: Unit
        HomeDestination.GLUCOSE_SOURCE  -> sourcePlugin?.let { open(it) } ?: Unit
    }

    LaunchedEffect(main.isDrawerOpen) { if (main.isDrawerOpen) drawer.open() else drawer.close() }
    LaunchedEffect(drawer.isClosed) { if (drawer.isClosed && main.isDrawerOpen) mainViewModel.closeDrawer() }

    ModalNavigationDrawer(
        drawerState = drawer,
        gesturesEnabled = drawer.isOpen,
        drawerContent = {
            MainDrawer(
                drawerState = drawer,
                versionName = mainViewModel.versionName,
                // Opened while the drawer still slides in, one Back from the new screen would leave the app.
                onNavigate = { request ->
                    scope.launch {
                        drawer.close()
                        mainViewModel.closeDrawer()
                        onNavigate(request)
                    }
                },
                isTreatmentsEnabled = main.isProfileLoaded,
                showExit = mainViewModel.showExit
            )
        }
    ) {
        HomeContent(
            state = state,
            callbacks = HomeCallbacks(
                onMenu = {
                    scope.launch {
                        drawer.open()
                        mainViewModel.openDrawer()
                    }
                },
                onScene = mainViewModel::requestSceneDeactivation,
                onAlerts = { sheet = HomeSheet.ALERTS },
                onMore = { sheet = HomeSheet.MORE },
                onOpen = ::open
            ),
            overlay = {
                HomeOverlay(mainViewModel, bolusProgressData, pumpCommunicationStatus, onStopBolus = { commandQueue.cancelAllBoluses(null) })
            }
        ) { room ->
            HomeGraph(homeGraphViewModel, room, onInteraction = graphViewModel::onGraphInteraction)
        }
        if (search.isSearchActive) HomeSearch(search, searchViewModel, onSearchResultClick)
    }
    SearchConfirmations(search, searchViewModel)

    when (sheet) {
        HomeSheet.MORE       -> MoreSheet(
            items = attention + listOfNotNull(
                MoreItem(stringResource(CoreUiStrings.treatments), Icons.Default.Fastfood) {
                    treatmentViewModel.refreshState()
                    sheet = HomeSheet.TREATMENTS
                },
                MoreItem(stringResource(CoreUiStrings.scenes), IcAutomation) {
                    scenesViewModel.refreshState()
                    sheet = HomeSheet.SCENES
                }.takeIf { scenes.items.isNotEmpty() || scenes.sceneItems.isNotEmpty() },
                MoreItem(stringResource(CoreUiStrings.manage), Icons.Default.ManageAccounts) { manageSheet.show() },
                MoreItem(stringResource(CoreUiStrings.search), Icons.Default.Search) { searchViewModel.onSearchModeActivated() },
                MoreItem(stringResource(CoreUiStrings.settings), Icons.Default.Settings) { open(ElementType.SETTINGS) }
            ),
            onDismiss = { sheet = null }
        )

        HomeSheet.TREATMENTS -> {
            val treatments by treatmentViewModel.uiState.collectAsStateWithLifecycle()
            TreatmentBottomSheet(
                onDismiss = { sheet = null },
                showCgm = treatments.showCgm,
                showCalibration = treatments.showCalibration,
                showTreatment = treatments.showTreatment,
                showInsulin = treatments.showInsulin,
                showCarbs = treatments.showCarbs,
                showCalculator = treatments.showCalculator,
                isDexcomSource = treatments.isDexcomSource,
                showSettingsIcon = treatments.showSettingsIcon,
                quickWizardItems = treatments.quickWizardItems,
                onNavigate = onNavigate,
                treatmentButtonsDef = builtInSearchables.treatmentButtons
            )
        }

        HomeSheet.SCENES     -> ScenesBottomSheet(
            onDismiss = { sheet = null },
            automationItems = scenes.items,
            onItemClick = { mainViewModel.requestAutomationConfirmation(it.eventId) },
            sceneItems = scenes.sceneItems,
            onSceneClick = { mainViewModel.requestSceneConfirmation(it) },
            onEditScenesClick = { open(ElementType.SCENE_MANAGEMENT) }
        )

        HomeSheet.LOOP       -> LoopActionBottomSheet(
            state = loopAction,
            onPerform = { mainViewModel.performLoopAccept() },
            onDismiss = { sheet = null }
        )

        HomeSheet.SUPPLIES   -> SuppliesSheet(
            supplies = state.therapy.supplies,
            availabilityOf = state::availabilityOf,
            onOpen = ::open,
            onDismiss = { sheet = null }
        )

        HomeSheet.ALERTS     -> if (notifications.isNotEmpty()) NotificationBottomSheet(
            notifications = notifications,
            onDismissSheet = { sheet = null },
            // By handle: an id can have several cards, and dismissing one must leave the others.
            onDismissNotification = { notificationManager.dismiss(NotificationHandle(it.instanceKey)) },
            onNotificationActionClick = onNotificationActionClick
        )

        null                 -> Unit
    }

    ActionConfirmationDialog(mainViewModel)

    val snackbars = LocalSnackbarHostState.current
    MaintenanceDialogs(
        maintenanceViewModel = maintenanceViewModel,
        showMaintenanceSheet = main.showMaintenanceSheet,
        onMaintenanceSheetDismiss = { mainViewModel.setShowMaintenanceSheet(false) },
        onDirectoryClick = onDirectoryClick,
        onImportSettingsNavigate = onImportSettingsNavigate,
        onRecreateActivity = onRecreateActivity,
        onLaunchBrowser = onLaunchBrowser,
        onBringToForeground = onBringToForeground,
        onSnackbar = { snackbars.showSnackbar(it) }
    )
    if (main.showAboutDialog) AboutAlertDialog(
        data = mainViewModel.buildAboutDialogData(appName),
        onDismiss = { mainViewModel.setShowAboutDialog(false) },
        onOpenBatteryHelp = if (mainViewModel.showBatteryHelp) ({ mainViewModel.openBatteryHelp() }) else null
    )
}

private enum class HomeSheet { MORE, TREATMENTS, SCENES, LOOP, SUPPLIES, ALERTS }

@Composable
private fun PluginBase.label(): String = pluginDescription.pluginName?.let { stringResource(it) } ?: name
