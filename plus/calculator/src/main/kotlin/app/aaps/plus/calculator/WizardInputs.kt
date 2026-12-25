package app.aaps.plus.calculator

import app.aaps.core.interfaces.bolus.MasterActionExecutor
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState

/** The same as upstream's `deliverManualWizard()` sends, but what the screen shows as unknown is sent as not counted. */
internal fun WizardDialogUiState.toInputs(facts: Facts) = MasterActionExecutor.WizardInputs(
    bg = bg,
    carbs = carbsType.carbsNow(carbs),
    percentage = percentage,
    directCorrection = directCorrection,
    carbTime = carbTime,
    useBg = useBg,
    useCob = useCOB && facts.carbsOnBoard != null,
    useIob = useIOB,
    useTt = useTT,
    useTrend = useTrend && facts.trendKnown,
    alarm = alarmChecked,
    notes = notes,
    eCarbsGrams = carbsType.eCarbs(carbs),
    eCarbsDelayMinutes = carbsType.eCarbsDelayMinutes + carbTime,
    eCarbsDurationHours = carbsType.eCarbsDurationHours,
    profileName = if (selectedProfileIndex == 0) null else profileNames.getOrNull(selectedProfileIndex)
)
