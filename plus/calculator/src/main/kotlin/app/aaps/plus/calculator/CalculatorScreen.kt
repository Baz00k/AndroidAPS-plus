package app.aaps.plus.calculator

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    val callbacks = remember(viewModel, onNavigateBack) {
        CalculatorCallbacks(
            onClose = onNavigateBack,
            onType = viewModel::onType,
            typed = viewModel::typed,
            onLeave = viewModel::onLeave,
            onStep = viewModel::onStep,
            onAddCarbs = viewModel::onAddCarbs,
            onTypeTotal = viewModel::onTypeTotal,
            onBackToSuggested = viewModel::onBackToSuggested,
            onSwitch = viewModel::onSwitch,
            onDose = viewModel::onDose,
            onCarbTime = viewModel::onCarbTime,
            onReminder = viewModel::onReminder,
            onPercentage = viewModel::onPercentage,
            onMeal = viewModel::onMeal,
            onProfile = viewModel::onProfile,
            onNote = viewModel::onNote,
            onSettingsClosed = viewModel::onSettingsClosed,
            onLaidOut = viewModel::onLaidOut
        )
    }
    CalculatorContent(state, callbacks) { PreferenceSheetContent(wizardSettings, Modifier.padding(bottom = 24.dp)) }
}
