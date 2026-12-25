package app.aaps.plus.calculator

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.ui.compose.LocalMetroViewModelFactory
import app.aaps.core.ui.compose.TABLET_MIN_SW_DP
import app.aaps.core.ui.compose.dialogs.ElementConfirmationDialog
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.platformMetroViewModelFactory
import app.aaps.core.ui.compose.preference.PreferenceSheetContent
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.ui.compose.smallestScreenWidthDp
import app.aaps.ui.compose.wizardDialog.WizardDialogScreen
import app.aaps.ui.compose.wizardDialog.WizardDialogViewModel

/** The calculator on phones. Tablets and AAPSClient get upstream's. */
@Composable
fun CalculatorScreen(config: Config, wizardSettings: PreferenceSubScreenDef, onNavigateBack: () -> Unit) {
    if (config.AAPSCLIENT || smallestScreenWidthDp() >= TABLET_MIN_SW_DP) {
        WizardDialogScreen(wizardSettingsDef = wizardSettings, onNavigateBack = onNavigateBack)
        return
    }
    val wizard = metroViewModel<WizardDialogViewModel>()
    val factory = LocalMetroViewModelFactory.current ?: platformMetroViewModelFactory()
    val viewModel = viewModel { factory.createManuallyAssistedFactory(CalculatorViewModel.Factory::class)().create(wizard) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val phase by viewModel.phase.collectAsStateWithLifecycle()

    LifecycleStartEffect(viewModel) {
        viewModel.onShown()
        onStopOrDispose { viewModel.onHidden() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(phase == DoseFlow.Phase.Confirmed) {
        // Navigation ignores a way back before the screen is resumed.
        if (phase == DoseFlow.Phase.Confirmed) lifecycle.withResumed(onNavigateBack)
    }
    (phase as? DoseFlow.Phase.ConfirmingRecord)?.let { asked ->
        ElementConfirmationDialog(
            elementType = ElementType.BOLUS_WIZARD,
            lines = asked.lines,
            onConfirm = { viewModel.onRecordConfirmed(asked) },
            onDismiss = { viewModel.onRecordCancelled(asked) },
            closeAt = asked.closeAt
        )
    }
    val callbacks = remember(viewModel, lifecycle, onNavigateBack) { viewModel.callbacks(lifecycle, onNavigateBack) }
    // Only then, or the gesture would lose its look at home.
    BackHandler(phase != DoseFlow.Phase.Open, callbacks.onClose)
    CalculatorContent(state, callbacks) { PreferenceSheetContent(wizardSettings, Modifier.padding(bottom = 24.dp)) }
}

internal fun CalculatorViewModel.callbacks(lifecycle: Lifecycle, onNavigateBack: () -> Unit) = CalculatorCallbacks(
    onClose = {
        giveUp()
        onNavigateBack()
    },
    onType = ::onType,
    typed = ::typed,
    onLeave = ::onLeave,
    onStep = ::onStep,
    onAddCarbs = ::onAddCarbs,
    onTypeTotal = ::onTypeTotal,
    onBackToSuggested = ::onBackToSuggested,
    onSwitch = ::onSwitch,
    // Not while it goes out: a confirmation would stand over home.
    onDose = { if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) onDose(it) },
    onCarbTime = ::onCarbTime,
    onReminder = ::onReminder,
    onPercentage = ::onPercentage,
    onMeal = ::onMeal,
    onProfile = ::onProfile,
    onNote = ::onNote,
    onSettingsClosed = ::onSettingsClosed,
    onLaidOut = ::onLaidOut
)
