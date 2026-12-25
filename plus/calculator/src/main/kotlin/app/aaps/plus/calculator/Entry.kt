package app.aaps.plus.calculator

import app.aaps.core.interfaces.bolus.MasterActionExecutor.WizardInputs
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import app.aaps.ui.compose.wizardDialog.bgRange

/** What is entered beside upstream's view model: whatever does not stand for itself but takes the place of something AAPS knows. */
internal data class Entry(
    val typing: Map<TypedField, Typing> = emptyMap(),
    /** In the user's unit. Null follows the readings. */
    val typedGlucose: Double? = null,
    val correction: Correction = Correction.None,
    /** As the user set them, also while there is no glucose to count. */
    val countsGlucose: Boolean = true,
    val countsTarget: Boolean = true,
    /** Whether carbs on board come back with insulin on board: upstream turns both off, but only one on. */
    val countsCarbsOnBoardAgain: Boolean = false,
    /** What upstream took from the settings. Null until then. */
    val usualPercentage: Int? = null,
    val usualTrend: Boolean = true,
    val usualCarbsOnBoard: Boolean = true
)

/** In units. */
internal sealed interface Correction {

    data class Added(val units: Double) : Correction

    /** The whole dose, which stays whatever else changes. Each preview works out the correction it takes. */
    data class Total(val units: Double) : Correction

    companion object {

        val None = Added(0.0)
    }
}

/** What upstream's `deliverManualWizard()` sends for the same entries, but nothing counts that the screen shows as unknown. */
internal fun WizardDialogUiState.toInputs(entry: Entry, facts: Facts): WizardInputs {
    val glucose = (entry.typedGlucose ?: facts.freshReading?.value)?.coerceIn(bgRange)
    val useBg = entry.countsGlucose && glucose != null
    return WizardInputs(
        bg = glucose ?: 0.0,
        carbs = carbsType.carbsNow(carbs),
        percentage = percentage,
        directCorrection = (entry.correction as? Correction.Added)?.units ?: 0.0,
        carbTime = carbTime,
        useBg = useBg,
        useCob = useCOB && facts.carbsOnBoard != null,
        useIob = useIOB,
        useTt = useBg && entry.countsTarget,
        useTrend = useTrend && facts.trend != null,
        alarm = alarmChecked,
        notes = notes,
        eCarbsGrams = carbsType.eCarbs(carbs),
        eCarbsDelayMinutes = carbsType.eCarbsDelayMinutes + carbTime,
        eCarbsDurationHours = carbsType.eCarbsDurationHours,
        profileName = if (selectedProfileIndex == 0) null else profileNames[selectedProfileIndex]
    )
}
