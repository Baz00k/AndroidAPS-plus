package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import app.aaps.ui.compose.wizardDialog.isMgdl
import kotlin.math.abs

/** What our own view model adds to upstream's state and the [Facts]. */
internal data class Entry(
    val typing: Map<TypedField, Typing> = emptyMap(),
    /** In the user's unit. Null follows the readings. */
    val typedGlucose: Double? = null
)

/** The only code that reads what upstream's view model publishes for the screen. */
internal fun calculatorState(
    wizard: WizardDialogUiState,
    facts: Facts,
    parts: Parts?,
    entry: Entry,
    phase: DoseFlow.Phase = DoseFlow.Phase.Open,
    highlighted: Boolean = false
): CalculatorState {
    val known = parts?.takeIf { facts.hasProfile }
    fun line(on: Boolean, units: Double?) = if (units == null) CountedLine.Unknown else CountedLine(units, on)

    val glucose = glucose(wizard, facts, entry.typedGlucose)
    val glucoseCounts = glucose is CalculatorGlucose.Current || glucose is CalculatorGlucose.Typed
    val insulinOnBoard = line(wizard.useIOB, known?.insulinOnBoard)
    val carbs = wizard.carbsType.carbsNow(wizard.carbs)
    val noResult = when {
        !facts.hasProfile              -> NoResult.NoProfile
        wizard.carbs > wizard.maxCarbs -> NoResult.TooMuch(OverLimit("${wizard.maxCarbs}", LimitUnit.GRAMS))
        else                           -> entry.typing.values.firstNotNullOfOrNull { it.overLimit }?.let(NoResult::TooMuch)
    }
    val dose = wizard.insulinAfterConstraints.takeIf { wizard.hasResult && noResult == null }
    val recordOnly = facts.recordOnly
    val waits = wizard.smbBeingDelivered && recordOnly == null && dose != null && dose > 0
    val wrong = entry.typing.filterValues { it.overLimit != null }.keys
    // Without the correction it holds also while that one is too large, and is the way back from there.
    val suggested = known?.suggested.takeIf { wizard.carbs <= wizard.maxCarbs && wrong.all { it == TypedField.CORRECTION || it == TypedField.DOSE } }
    return CalculatorState(
        unit = if (wizard.isMgdl) GlucoseUnitLabel.MGDL else GlucoseUnitLabel.MMOL,
        carbs = wizard.carbs,
        maxCarbs = wizard.maxCarbs,
        addButtons = listOf(wizard.carbsButtonIncrement1, wizard.carbsButtonIncrement2, wizard.carbsButtonIncrement3).filter { it != 0 },
        correction = wizard.directCorrection,
        maxBolus = wizard.maxBolus,
        typing = entry.typing,
        glucose = glucose,
        glucoseLine = line(wizard.useBg, known?.glucose.takeIf { glucoseCounts }),
        trend = line(wizard.useTrend, known?.trend.takeIf { facts.trendKnown }),
        target = facts.temporaryTarget?.takeIf { glucoseCounts }?.let { TargetLine(it, line(wizard.useBg && wizard.useTT, known?.target)) },
        carbsOnBoard = line(wizard.useCOB, known?.carbsOnBoard.takeIf { facts.carbsOnBoard != null }),
        insulinOnBoard = insulinOnBoard,
        percentage = wizard.percentage,
        dose = dose,
        suggested = suggested,
        noResult = noResult,
        recordOnly = recordOnly != null,
        notices = listOfNotNull(
            Notice.NotDelivered.takeIf { recordOnly != null },
            Notice.AutomaticBolus.takeIf { waits },
            Notice.InsulinNotCounted.takeIf { !wizard.useIOB },
            dose?.takeIf { wizard.totalInsulin - it > SHOWN_DIFFERENCE }?.let { Notice.CutFrom(wizard.totalInsulin) },
            dose?.let { wizard.carbsEquivalent.toInt() }?.takeIf { it > 0 }?.let { Notice.CarbsNeeded(it, alone = carbs == 0) },
            recordOnly?.let(Notice::WhyNotDelivered),
            // While the whole dose is typed, the button under it says what was suggested.
            suggested?.takeIf { noResult == null && abs(wizard.directCorrection) > SHOWN_DIFFERENCE && TypedField.DOSE !in entry.typing }?.let(Notice::Suggested)
        ).take(2),
        canGive = dose != null && (dose > 0 || carbs > 0) && !waits,
        preparing = phase is DoseFlow.Phase.Preparing,
        highlighted = highlighted
    )
}

private fun glucose(wizard: WizardDialogUiState, facts: Facts, typed: Double?): CalculatorGlucose {
    val reading = facts.reading
    return when {
        typed != null            -> CalculatorGlucose.Typed(glucoseText(typed, wizard.units), rangeOf(typed, facts), hasCurrentReading = facts.freshReading != null)
        reading == null          -> CalculatorGlucose.None
        reading.isOld(facts.now) -> CalculatorGlucose.Old(glucoseText(reading.value, wizard.units), reading.ageMinutes(facts.now).takeUnless { reading.isAhead(facts.now) })
        else                     -> CalculatorGlucose.Current(glucoseText(reading.value, wizard.units), reading.ageMinutes(facts.now), rangeOf(reading.value, facts))
    }
}

private fun rangeOf(value: Double, facts: Facts): GlucoseRange = when {
    value < facts.marks.start        -> GlucoseRange.LOW
    value > facts.marks.endInclusive -> GlucoseRange.HIGH
    else                             -> GlucoseRange.IN_RANGE
}

internal fun glucoseText(value: Double, units: GlucoseUnit): String =
    (if (units == GlucoseUnit.MGDL) NumberFormat.INTEGER else NumberFormat(minFractionDigits = 1)).format(value)

/** "3.25" */
internal fun unitsText(value: Double): String = NumberFormat(minFractionDigits = 2).format(abs(value))

/** "+0.30" and "−1.20", without a sign when it rounds to zero. */
internal fun signedUnitsText(value: Double): String = when {
    abs(value) < SHOWN_DIFFERENCE -> ""
    value < 0                     -> "$MINUS"
    else                          -> "+"
} + unitsText(value)

/** Half of the last digit shown. */
internal const val SHOWN_DIFFERENCE = 0.005

/** "10" or "7.5" */
internal fun plainText(value: Double): String = NumberFormat(maxFractionDigits = 2).format(value)
