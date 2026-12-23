package app.aaps.pump.ypsopump.compose

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import app.aaps.core.interfaces.pump.BlePreCheck
import app.aaps.core.ui.compose.ComposablePluginContent
import app.aaps.core.ui.compose.ToolbarConfig
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.pump.BlePreCheckHost
import app.aaps.core.ui.compose.pump.KeepScreenOnEffect
import app.aaps.core.ui.compose.pump.PumpOverviewScreen
import app.aaps.pump.ypsopump.R
import app.aaps.pump.ypsopump.clock.ClockPart

class YpsoComposeContent(
    private val pluginName: String,
    private val blePreCheck: BlePreCheck
) : ComposablePluginContent {

    @Composable
    override fun Render(setToolbarConfig: (ToolbarConfig) -> Unit, onNavigateBack: () -> Unit, onSettings: (() -> Unit)?) {
        val overview: YpsoOverviewViewModel = metroViewModel()
        val pairing: YpsoPairWizardViewModel = metroViewModel()
        var wizard by rememberSaveable { mutableStateOf<YpsoWizardMode?>(null) }
        var bleReady by rememberSaveable { mutableStateOf(false) }
        var confirmUnpair by rememberSaveable { mutableStateOf(false) }
        var history by rememberSaveable { mutableStateOf(false) }
        var settings by rememberSaveable { mutableStateOf(false) }
        var confirmClock by rememberSaveable { mutableStateOf<ClockPart?>(null) }
        var clockFailure by rememberSaveable { mutableStateOf<String?>(null) }
        val pairingTitle = stringResource(R.string.ypsopump_pairing)
        val back = stringResource(app.aaps.core.ui.R.string.back)
        val historyTitle = stringResource(app.aaps.core.ui.R.string.pump_history)
        val settingsTitle = stringResource(app.aaps.core.ui.R.string.settings)
        val leaveWizard = {
            pairing.end()
            wizard = null
            bleReady = false
        }

        LaunchedEffect(wizard, history, settings) {
            setToolbarConfig(
                if (wizard == null && history) ToolbarConfig(
                    title = historyTitle,
                    navigationIcon = { IconButton(onClick = { history = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back) } },
                    actions = {}
                ) else if (wizard == null && settings) ToolbarConfig(
                    title = settingsTitle,
                    navigationIcon = { IconButton(onClick = { settings = false }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back) } },
                    actions = {}
                ) else if (wizard == null) ToolbarConfig(
                    title = pluginName,
                    navigationIcon = { IconButton(onClick = onNavigateBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back) } },
                    actions = { IconButton(onClick = { settings = true }) { Icon(Icons.Filled.Settings, contentDescription = settingsTitle) } }
                ) else ToolbarConfig(
                    title = pairingTitle,
                    navigationIcon = { IconButton(onClick = leaveWizard) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = back) } },
                    actions = {}
                )
            )
        }
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = wizard != null,
            onBackCompleted = leaveWizard
        )
        NavigationBackHandler(
            state = rememberNavigationEventState(NavigationEventInfo.None),
            isBackEnabled = wizard == null && (history || settings),
            onBackCompleted = {
                history = false
                settings = false
            }
        )
        LaunchedEffect(overview) {
            overview.events.collect { event ->
                when (event) {
                    YpsoOverviewEvent.PAIR             -> wizard = YpsoWizardMode.PAIR
                    YpsoOverviewEvent.IMPORT_KEY       -> wizard = YpsoWizardMode.IMPORT_KEY
                    YpsoOverviewEvent.BOND_AGAIN       -> wizard = YpsoWizardMode.BOND_AGAIN
                    YpsoOverviewEvent.CONFIRM_UNPAIR   -> confirmUnpair = true
                    YpsoOverviewEvent.CONFIRM_SET_TIME -> confirmClock = ClockPart.TIME
                    YpsoOverviewEvent.CONFIRM_SET_DATE -> confirmClock = ClockPart.DATE
                    YpsoOverviewEvent.HISTORY          -> history = true
                }
            }
        }
        LaunchedEffect(overview) { overview.failures.collect { clockFailure = it } }
        if (confirmUnpair) OkCancelDialog(
            title = pluginName,
            icon = Icons.Filled.Bluetooth,
            message = stringResource(R.string.ypsopump_unpair_confirm),
            onConfirm = {
                overview.unpair()
                confirmUnpair = false
            },
            onDismiss = { confirmUnpair = false }
        )

        confirmClock?.let { part ->
            val question = remember(part) { overview.clockQuestion(part) }
            OkCancelDialog(
                title = stringResource(if (part == ClockPart.TIME) R.string.ypsopump_set_time else R.string.ypsopump_set_date),
                icon = Icons.Filled.AccessTime,
                message = question.message,
                secondMessage = question.dateToo,
                onConfirm = {
                    overview.setClock(part)
                    confirmClock = null
                },
                onDismiss = { confirmClock = null }
            )
        }
        clockFailure?.let { OkDialog(title = pluginName, message = it, onDismiss = { clockFailure = null }) }

        when (val mode = wizard) {
            null -> if (history) YpsoHistoryScreen(viewModel = metroViewModel()) else if (settings) YpsoSettingsScreen(viewModel = metroViewModel()) else {
                val state by overview.uiState.collectAsStateWithLifecycle()
                PumpOverviewScreen(state = state)
            }

            else -> {
                KeepScreenOnEffect()
                if (!bleReady) BlePreCheckHost(blePreCheck = blePreCheck, onReady = { bleReady = true }, onFailed = leaveWizard)
                else {
                    LaunchedEffect(pairing, mode) { pairing.begin(mode) }
                    YpsoPairWizardScreen(viewModel = pairing, mode = mode, onFinish = leaveWizard, onCancel = leaveWizard)
                }
            }
        }
    }
}
