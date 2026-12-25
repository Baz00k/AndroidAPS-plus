package app.aaps.plus.calculator

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.withResumed
import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.interfaces.configuration.Config
import app.aaps.core.interfaces.navigation.ElementType
import app.aaps.core.ui.CoreUiStrings
import app.aaps.core.ui.compose.LocalMetroViewModelFactory
import app.aaps.core.ui.compose.TABLET_MIN_SW_DP
import app.aaps.core.ui.compose.dialogs.ElementConfirmationDialog
import app.aaps.core.ui.compose.dialogs.OkCancelDialog
import app.aaps.core.ui.compose.dialogs.OkDialog
import app.aaps.core.ui.compose.dialogs.YesNoCancelDialog
import app.aaps.core.ui.compose.dialogs.toAnnotatedString
import app.aaps.core.ui.compose.icons.IcCalculator
import app.aaps.core.ui.compose.metroViewModel
import app.aaps.core.ui.compose.platformMetroViewModelFactory
import app.aaps.core.ui.compose.preference.PreferenceSheetContent
import app.aaps.core.ui.compose.preference.PreferenceSubScreenDef
import app.aaps.core.ui.compose.smallestScreenWidthDp
import app.aaps.ui.compose.wizardDialog.WizardDialogScreen
import app.aaps.ui.compose.wizardDialog.WizardDialogViewModel
import java.util.UUID
import app.aaps.core.ui.compose.stringResource as upstreamString
import kotlin.time.TimeMark
import kotlinx.coroutines.delay

/** The calculator on phones. Tablets and AAPSClient get upstream's. */
@Composable
fun CalculatorScreen(config: Config, wizardSettings: PreferenceSubScreenDef, onNavigateBack: () -> Unit) {
    if (config.AAPSCLIENT || smallestScreenWidthDp() >= TABLET_MIN_SW_DP) {
        WizardDialogScreen(wizardSettingsDef = wizardSettings, onNavigateBack = onNavigateBack)
        return
    }
    if (isFromAnotherProcess()) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        // Navigation ignores a way back before the screen is resumed.
        LaunchedEffect(Unit) { lifecycle.withResumed(onNavigateBack) }
        return
    }
    val wizard = metroViewModel<WizardDialogViewModel>()
    val factory = LocalMetroViewModelFactory.current ?: platformMetroViewModelFactory()
    val viewModel = viewModel { factory.createManuallyAssistedFactory(CalculatorViewModel.Factory::class)().create(wizard) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val phase by viewModel.phase.collectAsStateWithLifecycle()
    val told by viewModel.told.collectAsStateWithLifecycle()

    LifecycleStartEffect(viewModel) {
        viewModel.onShown()
        onStopOrDispose { viewModel.onHidden() }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val isDone = phase == DoseFlow.Phase.Confirmed && told.isEmpty()
    LaunchedEffect(isDone) { if (isDone) lifecycle.withResumed(onNavigateBack) }
    told.firstOrNull()?.let { OkDialog(title = upstreamString(CoreUiStrings.boluswizard), message = it, onDismiss = viewModel::onRead) }
    when (val asked = phase) {
        is DoseFlow.Phase.AskingAdvisor    -> YesNoCancelDialog(
            title = upstreamString(CoreUiStrings.bolus_advisor),
            message = upstreamString(CoreUiStrings.bolus_advisor_message),
            onYes = { viewModel.onAdvisorAnswered(asked, correctsNow = true) },
            onNo = { viewModel.onAdvisorAnswered(asked, correctsNow = false) },
            onCancel = { viewModel.onAdvisorCancelled(asked) }
        )

        is DoseFlow.Phase.Confirming       -> Confirmation(asked.lines, asked.closeAt, onOk = { viewModel.onConfirmed(asked) }, onCancel = { viewModel.onCancelled(asked) })

        is DoseFlow.Phase.ConfirmingRecord -> ElementConfirmationDialog(
            elementType = ElementType.BOLUS_WIZARD,
            lines = asked.lines,
            onConfirm = { viewModel.onRecordConfirmed(asked) },
            onDismiss = { viewModel.onRecordCancelled(asked) },
            closeAt = asked.closeAt
        )

        else                               -> Unit
    }
    val callbacks = remember(viewModel, lifecycle, onNavigateBack) { viewModel.callbacks(lifecycle, onNavigateBack) }
    // Only then, or the gesture would lose its look at home.
    BackHandler(phase != DoseFlow.Phase.Open, callbacks.onClose)
    CalculatorContent(state, callbacks) { PreferenceSheetContent(wizardSettings, Modifier.padding(bottom = 24.dp)) }
}

/**
 * What upstream's dialog host shows for `showWizardBolusConfirmation()`. That host shows one dialog after the other, and the bus
 * before it drops the oldest event: behind an alarm this one could come late or never.
 */
@Composable
internal fun Confirmation(lines: List<ConfirmationLine>, closeAt: TimeMark, onOk: () -> Unit, onCancel: () -> Unit) {
    val cancel by rememberUpdatedState(onCancel)
    LaunchedEffect(closeAt) {
        delay(-closeAt.elapsedNow())
        cancel()
    }
    OkCancelDialog(
        title = upstreamString(CoreUiStrings.boluswizard),
        message = lines.toAnnotatedString(primaryColor = MaterialTheme.colorScheme.primary),
        icon = IcCalculator,
        onConfirm = onOk,
        onDismiss = onCancel
    )
}

/**
 * Whether the screen was restored after the process was killed. Whoever comes back then has not been asked for the PIN,
 * which stands before every way in.
 */
@Composable
internal fun isFromAnotherProcess(process: String = PROCESS): Boolean = rememberSaveable { process } != process

private val PROCESS = UUID.randomUUID().toString()

internal fun CalculatorViewModel.callbacks(lifecycle: Lifecycle, onNavigateBack: () -> Unit) = CalculatorCallbacks(
    // What the user said OK to closes the screen itself, or is refused on it.
    onClose = {
        if (phase.value !is DoseFlow.Phase.Giving) {
            giveUp()
            onNavigateBack()
        }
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
