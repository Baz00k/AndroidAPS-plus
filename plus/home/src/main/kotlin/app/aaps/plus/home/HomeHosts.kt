package app.aaps.plus.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aaps.core.interfaces.pump.BolusProgressData
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.ThreeButtonDialog
import app.aaps.core.ui.compose.pump.PumpActivityDialog
import app.aaps.core.ui.compose.pump.PumpActivityFab
import app.aaps.core.ui.compose.pump.PumpCommunicationStatus
import app.aaps.core.ui.compose.stringResource
import app.aaps.ui.compose.main.MainViewModel
import app.aaps.ui.compose.overview.EatReminderBanner
import app.aaps.ui.compose.scenes.ActiveSceneBanner
import app.aaps.ui.search.M3SearchBar
import app.aaps.ui.search.SearchIndexEntry
import app.aaps.ui.search.SearchResults
import app.aaps.ui.search.SearchUiState
import app.aaps.ui.search.SearchViewModel
import kotlinx.coroutines.delay

/** Scenes and automations run only from here: without this dialog a tap on one does nothing. */
@Composable
internal fun ActionConfirmationDialog(mainViewModel: MainViewModel) {
    val pending by mainViewModel.actionConfirmation.collectAsStateWithLifecycle()
    val confirmation = pending ?: return
    val secondaryAction = confirmation.secondaryAction
    val secondaryLabel = confirmation.secondaryLabel
    if (secondaryAction != null && secondaryLabel != null) ThreeButtonDialog(
        title = confirmation.title,
        message = confirmation.message,
        icon = confirmation.icon,
        primaryLabel = confirmation.confirmLabel ?: stringResource(CoreUiStrings.ok),
        onPrimary = { mainViewModel.executeConfirmableAction(confirmation.onConfirmAction) },
        secondaryLabel = secondaryLabel,
        onSecondary = { mainViewModel.executeConfirmableAction(secondaryAction) },
        onDismiss = { mainViewModel.dismissActionConfirmation() }
    ) else OkCancelDialog(
        title = confirmation.title,
        message = confirmation.message,
        icon = confirmation.icon,
        onConfirm = { mainViewModel.executeConfirmableAction(confirmation.onConfirmAction) },
        onDismiss = { mainViewModel.dismissActionConfirmation() }
    )
}

/** What comes and goes on upstream's home: the pump's activity with Stop, a scene that ended, the time to eat. */
@Composable
internal fun HomeOverlay(
    mainViewModel: MainViewModel,
    bolusProgressData: BolusProgressData,
    pumpCommunicationStatus: PumpCommunicationStatus,
    onStopBolus: () -> Unit
) {
    val bolus by bolusProgressData.state.collectAsStateWithLifecycle()
    val pumpStatus by pumpCommunicationStatus.statusBannerFlow.collectAsStateWithLifecycle()
    val queueStatus by pumpCommunicationStatus.queueStatusFlow.collectAsStateWithLifecycle()
    val activeScene by mainViewModel.activeSceneState.collectAsStateWithLifecycle()
    val sceneExpired by mainViewModel.sceneExpired.collectAsStateWithLifecycle()
    val eatReminder by mainViewModel.eatReminderState.collectAsStateWithLifecycle()
    val pumpActive = pumpStatus != null || bolus?.isSMB == true
    var showPumpActivity by remember { mutableStateOf(false) }

    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(pumpActive) {
        if (!pumpActive && showPumpActivity) {
            delay(
                accessibilityManager?.calculateRecommendedTimeoutMillis(PUMP_ACTIVITY_STAYS_MS, containsIcons = true, containsText = true, containsControls = true)
                    ?: PUMP_ACTIVITY_STAYS_MS
            )
            showPumpActivity = false
        }
    }

    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        PumpActivityFab(visible = pumpActive, bolusState = bolus, onClick = { showPumpActivity = true }, modifier = Modifier.padding(end = 16.dp))
        ActiveSceneBanner(
            activeState = activeScene.takeIf { sceneExpired },
            expired = true,
            onEndClick = {},
            onDismiss = mainViewModel::dismissExpiredScene,
            formatDuration = mainViewModel::formatDuration
        )
        EatReminderBanner(state = eatReminder, onStop = mainViewModel::stopEatReminder, onExtend = mainViewModel::extendEatReminder)
    }
    if (showPumpActivity) PumpActivityDialog(
        bolusState = bolus,
        pumpStatus = pumpStatus?.text.orEmpty(),
        queueStatus = queueStatus,
        isModal = false,
        onStop = onStopBolus,
        onDismiss = { showPumpActivity = false }
    )
}

@Composable
internal fun HomeSearch(search: SearchUiState, searchViewModel: SearchViewModel, onResultClick: (SearchIndexEntry) -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.statusBarsPadding().navigationBarsPadding().imePadding()) {
            M3SearchBar(
                query = search.query,
                isActive = true,
                onQueryChange = searchViewModel::onQueryChanged,
                onClearClick = searchViewModel::clearQuery,
                onActiveChange = { active -> if (!active) searchViewModel.onSearchModeDeactivated() },
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            SearchResults(
                results = search.results,
                wikiResults = search.wikiResults,
                isSearching = search.isSearching,
                isSearchingWiki = search.isSearchingWiki,
                wikiOffline = search.wikiOffline,
                revision = search.revision,
                onResultClick = { entry ->
                    searchViewModel.recordCurrentQuery()
                    onResultClick(entry)
                },
                onPluginToggle = { searchViewModel.togglePlugin(it) },
                query = search.query,
                history = search.history,
                onHistoryClick = searchViewModel::onQueryChanged,
                onHistoryRemove = searchViewModel::removeFromHistory
            )
        }
    }
}

@Composable
internal fun SearchConfirmations(search: SearchUiState, searchViewModel: SearchViewModel) {
    search.pluginSwitchConfirmation?.let {
        OkCancelDialog(
            title = stringResource(CoreUiStrings.configbuilder_switch_confirmation_title),
            message = stringResource(CoreUiStrings.configbuilder_switch_confirmation, it.fromName, it.toName),
            onConfirm = { searchViewModel.confirmPluginSwitch() },
            onDismiss = { searchViewModel.dismissPluginSwitch() }
        )
    }
    search.hardwarePumpConfirmation?.let {
        OkCancelDialog(
            title = stringResource(CoreUiStrings.confirmation),
            message = it.message,
            onConfirm = { searchViewModel.confirmHardwarePump() },
            onDismiss = { searchViewModel.dismissHardwarePump() }
        )
    }
}

private const val PUMP_ACTIVITY_STAYS_MS = 3_000L
