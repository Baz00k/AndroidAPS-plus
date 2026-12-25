package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import app.aaps.ui.compose.wizardDialog.isMgdl
import kotlin.math.abs

/** The fields show the entries of this moment. All that the button says and all that counts comes from the one [preview]. */
internal fun calculatorState(
    wizard: WizardDialogUiState,
    entry: Entry,
    preview: Preview,
    phase: DoseFlow.Phase = DoseFlow.Phase.Open,
    highlighted: Boolean = false
): CalculatorState {
    val facts = preview.question.facts
    val counted = preview.question.inputs
    val outcome = preview.outcome
    val known = outcome?.parts
    fun line(on: Boolean, units: Double?) = if (units == null) CountedLine.Unknown else CountedLine(units, on)

    val glucose = glucose(wizard, facts, entry.typedGlucose)
    val glucoseCounts = glucose is CalculatorGlucose.Current || glucose is CalculatorGlucose.Typed
    val carbsNow = outcome?.carbs ?: counted.carbs
    val total = entry.typing[TypedField.DOSE]
    val typing = if (total?.edited != true) entry.typing else entry.typing + (TypedField.DOSE to total.copy(limit = preview.missed))
    val noResult = when {
        outcome == null                -> NoResult.NoProfile
        wizard.carbs > wizard.maxCarbs -> NoResult.OutOfReach(Limit("${wizard.maxCarbs}", LimitUnit.GRAMS))
        else                           -> typing.values.firstNotNullOfOrNull { it.limit }?.let(NoResult::OutOfReach)
    }
    val dose = outcome?.dose?.takeIf { noResult == null }
    val recordOnly = facts.recordOnly
    val waits = wizard.smbBeingDelivered && recordOnly == null && dose != null && dose > 0
    val wrong = typing.filterValues { it.limit != null }.keys
    // Without the correction it holds also while that one is too large, and is the way back from there.
    val suggested = known?.suggested.takeIf { wizard.carbs <= wizard.maxCarbs && wrong.all { it == TypedField.CORRECTION || it == TypedField.DOSE } }
    val correction = when (val entered = entry.correction) {
        is Correction.Added -> entered.units
        is Correction.Total -> outcome?.inputs?.directCorrection ?: 0.0
    }
    return CalculatorState(
        unit = if (wizard.isMgdl) GlucoseUnitLabel.MGDL else GlucoseUnitLabel.MMOL,
        carbs = wizard.carbs,
        maxCarbs = wizard.maxCarbs,
        addButtons = listOf(wizard.carbsButtonIncrement1, wizard.carbsButtonIncrement2, wizard.carbsButtonIncrement3).filter { it != 0 },
        correction = correction,
        maxBolus = wizard.maxBolus,
        typing = if (total?.edited == false) typing + (TypedField.DOSE to total.copy(text = dose?.let(::unitsText).orEmpty())) else typing,
        glucose = glucose,
        glucoseLine = line(counted.useBg, known?.glucose.takeIf { glucoseCounts }),
        trend = line(counted.useTrend, known?.trend.takeIf { facts.trendKnown }),
        target = facts.targetText?.takeIf { glucoseCounts }?.let { TargetLine(it, line(counted.useTt, known?.target)) },
        carbsOnBoard = line(counted.useCob, known?.carbsOnBoard.takeIf { facts.carbsOnBoard != null }),
        insulinOnBoard = line(counted.useIob, known?.insulinOnBoard),
        percentage = counted.percentage,
        dose = dose,
        carbsNow = carbsNow,
        suggested = suggested,
        noResult = noResult,
        recordOnly = recordOnly != null,
        notices = mostUrgent(
            Notice.NotDelivered.takeIf { recordOnly != null },
            Notice.AutomaticBolus.takeIf { waits },
            Notice.InsulinNotCounted.takeIf { !counted.useIob },
            outcome?.takeIf { dose != null && it.beforeLimit - it.dose > SHOWN_DIFFERENCE }?.let { Notice.CutFrom(it.beforeLimit) },
            outcome?.missingCarbs?.takeIf { dose != null && it > 0 }?.let { Notice.CarbsNeeded(it, alone = carbsNow == 0) },
            recordOnly?.let(Notice::WhyNotDelivered),
            // While the whole dose is typed, the button under it says what was suggested.
            suggested?.takeIf { noResult == null && abs(correction) > SHOWN_DIFFERENCE && TypedField.DOSE !in entry.typing }?.let(Notice::Suggested)
        ),
        canGive = dose != null && (dose > 0 || carbsNow > 0) && !waits,
        preparing = phase is DoseFlow.Phase.Preparing,
        highlighted = highlighted
    )
}

/** At most two, which one line holds. That the dose was cut is always one of them: only there can it be seen. */
private fun mostUrgent(vararg all: Notice?): List<Notice> {
    val notices = all.filterNotNull()
    val cut = notices.indexOfFirst { it is Notice.CutFrom }
    return when {
        cut < 2                           -> notices.take(2)
        // The button says "Record only".
        notices[0] == Notice.NotDelivered -> notices.subList(cut - 1, cut + 1)
        else                              -> listOf(notices[0], notices[cut])
    }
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

/** As upstream marks the readings, which home shows: before rounding, so that 3.99 is "4.0" and low from a mark of 4. */
private fun rangeOf(value: Double, facts: Facts): GlucoseRange = when {
    value < facts.marks.start        -> GlucoseRange.LOW
    value > facts.marks.endInclusive -> GlucoseRange.HIGH
    else                             -> GlucoseRange.IN_RANGE
}

internal fun glucoseText(value: Double, units: GlucoseUnit): String =
    (if (units == GlucoseUnit.MGDL) NumberFormat.INTEGER else NumberFormat.DECIMAL_1).plain(value)

/** "3.25" */
internal fun unitsText(value: Double): String = NumberFormat.DECIMAL_2.plain(abs(value))

/** "+0.30" and "−1.20", without a sign when it rounds to zero. */
internal fun signedUnitsText(value: Double): String = when {
    abs(value) < SHOWN_DIFFERENCE -> ""
    value < 0                     -> "$MINUS"
    else                          -> "+"
} + unitsText(value)

/** Half of the last digit shown. */
internal const val SHOWN_DIFFERENCE = 0.005

/** "10" or "7.5" */
internal fun plainText(value: Double): String = NumberFormat.UP_TO_2_DECIMALS.plain(value)
