@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")

package app.aaps.plus.home.calculator

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.ComposeTestRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.res.stringResource
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.resources.TextRefIdRegistry
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.plus.home.calculator.CalculatorSwitch.CARBS_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.GLUCOSE
import app.aaps.plus.home.calculator.CalculatorSwitch.INSULIN_ON_BOARD
import app.aaps.plus.home.calculator.CalculatorSwitch.TEMPORARY_TARGET
import app.aaps.plus.home.calculator.CalculatorSwitch.TREND
import app.aaps.ui.UiStringIds
import app.aaps.ui.compose.wizardDialog.WizardDialogContent
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RuntimeEnvironment
import java.util.Locale
import app.aaps.core.ui.R as CoreUiR

/** Upstream's present screen, with what its view model would make of [state]. */
@Composable
internal fun CurrentCalculator(state: CalculatorState) {
    TextRefIdRegistry.register("ui") { name -> UiStringIds.idOf(name) }
    val numbers = mock<DecimalFormatter> { on { to1Decimal(any()) } doAnswer { String.format(Locale.US, "%.1f", it.arguments[0] as Double) } }
    WizardDialogContent(
        uiState = upstreamState(state),
        decimalFormatter = numbers,
        unitsLabel = stringResource(state.unit.label),
        onBgChange = {},
        onCarbsChange = {},
        onAddCarbs = {},
        onCarbsTypeChange = {},
        onPercentageChange = {},
        onDirectCorrectionChange = {},
        onCarbTimeChange = {},
        onNotesChange = {},
        onProfileSelect = {},
        onBgToggle = {},
        onTTToggle = {},
        onTrendToggle = {},
        onIOBToggle = {},
        onCOBToggle = {},
        onAlarmToggle = {},
        onCalculationExpandToggle = {},
        onNavigateBack = {},
        onConfirmClick = {},
        onSettingsClick = {}
    )
}

private fun upstreamState(shown: CalculatorState): WizardDialogUiState {
    val mmol = shown.unit == GlucoseUnitLabel.MMOL
    // Typed key by key, 120 leaves upstream at the last number within the limit.
    val state = if (shown.noResult != NoResult.CARBS_OVER_LIMIT) shown else calculator(mmol, Entry(carbs = shown.typing!!.text.dropLast(1).toInt()))
    val reading = state.glucose as? CalculatorGlucose.Sensor
    // Upstream leaves out a reading that is old when the screen opens.
    val fresh = reading?.takeUnless { it.old }
    val glucose = fresh?.value ?: (state.glucose as? CalculatorGlucose.Typed)?.value
    // Upstream leaves its switches on when it does not know the value.
    fun on(switch: CalculatorSwitch) = state.switch(switch).position != SwitchPosition.Off
    val total = state.total ?: 0.0
    return WizardDialogUiState(
        initialized = true,
        bg = glucose?.toDouble() ?: 0.0,
        carbs = state.carbs,
        carbsType = state.meal,
        percentage = state.percentage,
        directCorrection = state.correction,
        carbTime = state.carbTime,
        notes = state.notes,
        selectedProfileIndex = if (state.profile == state.activeProfile) 0 else state.profiles.indexOf(state.profile) + 1,
        useBg = on(GLUCOSE),
        useTT = on(TEMPORARY_TARGET),
        useTrend = on(TREND),
        useIOB = on(INSULIN_ON_BOARD),
        useCOB = on(CARBS_ON_BOARD),
        alarmChecked = state.reminder,
        maxCarbs = state.maxCarbs,
        maxBolus = state.maxBolus,
        bolusStep = state.pumpStep,
        units = if (mmol) GlucoseUnit.MMOL else GlucoseUnit.MGDL,
        profileNames = listOf(RuntimeEnvironment.getApplication().getString(CoreUiR.string.active)) + state.profiles,
        showNotes = true,
        hasTempTarget = state.switch(TEMPORARY_TARGET).position != SwitchPosition.Unavailable(SwitchReason.NO_TEMPORARY_TARGET),
        carbsButtonIncrement1 = state.addButtons[0],
        carbsButtonIncrement2 = state.addButtons[1],
        carbsButtonIncrement3 = state.addButtons[2],
        totalInsulin = total,
        insulinAfterConstraints = state.dose ?: 0.0,
        carbsEquivalent = state.missingCarbs?.toDouble() ?: 0.0,
        constraintApplied = state.limitedBy != null,
        hasResult = state.noResult == null,
        okVisible = state.noResult == null && (total > 0 || state.carbsNow > 0),
        effectiveCarbs = if (state.noResult == null) state.carbsNow else 0,
        eCarbs = state.laterCarbs?.grams ?: 0,
        eCarbsDelayMinutes = state.laterCarbs?.delayMinutes ?: 0,
        eCarbsDurationHours = state.laterCarbs?.hours ?: 0,
        hasBgData = fresh != null,
        bgAgeMinutes = fresh?.ageMinutes ?: 0,
        forcedRecordOnly = state.recordOnly != null,
        smbBeingDelivered = state.automaticBolus != null,
        bgEdited = state.glucose is CalculatorGlucose.Typed
    )
}

/** Upstream keeps what is being typed inside its fields, so it has to be typed. */
internal fun ComposeTestRule.typeAsUser(state: CalculatorState) {
    val typing = state.typing ?: return
    if (typing.field == TypedField.CORRECTION) {
        val context: Context = RuntimeEnvironment.getApplication()
        onNodeWithContentDescription(context.getString(CoreUiR.string.a11y_expand_button_description, context.getString(CoreUiR.string.wizard_correction)))
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
    }
    val field = onAllNodes(hasSetTextAction())[if (typing.field == TypedField.CORRECTION) 1 else 0]
    field.performTextClearance()
    field.performTextInput(typing.text)
}
