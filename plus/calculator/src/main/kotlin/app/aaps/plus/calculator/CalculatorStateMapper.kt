package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.utils.Round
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
    val decimals = preview.question.decimals
    val total = (entry.correction as? Correction.Total)?.units
    val missed = preview.missed.takeIf { total != null }
    val noResult = when {
        outcome == null                -> NoResult.NoProfile
        wizard.carbs > wizard.maxCarbs -> NoResult.OutOfReach(Limit("${wizard.maxCarbs}", LimitUnit.GRAMS))
        else                           -> (entry.typing.values.firstNotNullOfOrNull { it.limit } ?: missed)?.let(NoResult::OutOfReach)
    }
    val dose = outcome?.dose?.takeIf { noResult == null }
    val recordOnly = facts.recordOnly
    val waits = wizard.smbBeingDelivered && recordOnly == null && dose != null && dose > 0
    val wrong = entry.typing.filterValues { it.limit != null }.keys
    // Without the correction it holds also while that one is too large, and is the way back from there.
    val suggested = known?.suggested.takeIf { wizard.carbs <= wizard.maxCarbs && wrong.all { it == TypedField.CORRECTION || it == TypedField.DOSE } }
    val correction = (entry.correction as? Correction.Added)?.units ?: 0.0
    // A total that is left stays, and so does what is wrong with it.
    val standing = if (total == null || missed == null || TypedField.DOSE in entry.typing) emptyMap() else mapOf(TypedField.DOSE to Typing(unitsText(total, decimals), missed))
    val typing = standing + entry.typing.mapValues { (field, typed) ->
        when {
            field != TypedField.DOSE -> typed
            typed.edited             -> typed.copy(limit = typed.limit ?: missed)
            else                     -> typed.copy(text = dose?.let { unitsText(it, decimals) }.orEmpty())
        }
    }
    return CalculatorState(
        unit = if (wizard.isMgdl) GlucoseUnitLabel.MGDL else GlucoseUnitLabel.MMOL,
        carbs = wizard.carbs,
        maxCarbs = wizard.maxCarbs,
        addButtons = listOf(wizard.carbsButtonIncrement1, wizard.carbsButtonIncrement2, wizard.carbsButtonIncrement3).filter { it != 0 },
        correction = correction,
        total = total,
        decimals = decimals,
        maxBolus = wizard.maxBolus,
        typing = typing,
        glucose = glucose,
        glucoseLine = line(counted.useBg, known?.glucose.takeIf { glucoseCounts }),
        trend = line(counted.useTrend, known?.trend.takeIf { facts.trend != null }),
        target = facts.targetText?.takeIf { glucoseCounts }?.let { TargetLine(it, line(counted.useTt, known?.target)) },
        carbsOnBoard = line(counted.useCob, known?.carbsOnBoard.takeIf { facts.carbsOnBoard != null }),
        insulinOnBoard = line(counted.useIob, known?.insulinOnBoard),
        percentage = counted.percentage,
        dose = dose,
        carbsNow = carbsNow,
        suggested = suggested,
        noResult = noResult,
        recordOnly = recordOnly != null,
        notices = listOfNotNull(
            Notice.NotDelivered.takeIf { recordOnly != null },
            recordOnly?.let(Notice::WhyNotDelivered),
            Notice.AutomaticBolus.takeIf { waits },
            Notice.InsulinNotCounted.takeIf { !counted.useIob },
            outcome?.takeIf { dose != null && !Round.isSame(it.beforeLimit, it.dose) }?.let { Notice.CutFrom(it.beforeLimit) },
            known?.missingCarbs?.takeIf { dose != null && it > 0 }?.let { Notice.CarbsNeeded(it, alone = carbsNow == 0) },
            suggested?.takeIf { total != null || noResult == null && !Round.isSame(correction, 0.0) }?.let(Notice::Suggested)
        ).let { all -> all.filter { !it.quiet } + all.filter { it.quiet }.take(maxOf(0, MOST_NOTICES - all.count { !it.quiet })) },
        canGive = dose != null && (dose > 0 || carbsNow > 0) && !waits,
        preparing = phase is DoseFlow.Phase.Preparing,
        highlighted = highlighted
    )
}

/** On two lines of two. No warning gives way to another one, only what informs, and [Notice.Suggested] last. */
private const val MOST_NOTICES = 4

private fun glucose(wizard: WizardDialogUiState, facts: Facts, typed: Double?): CalculatorGlucose {
    val reading = facts.reading
    return when {
        typed != null                               -> CalculatorGlucose.Typed(glucoseText(typed, wizard.units), rangeOf(typed, facts), hasCurrentReading = facts.freshReading != null)
        reading == null                             -> CalculatorGlucose.None
        reading.ageMinutes == null || reading.isOld -> CalculatorGlucose.Old(glucoseText(reading.value, wizard.units), reading.ageMinutes)
        else                                        -> CalculatorGlucose.Current(glucoseText(reading.value, wizard.units), reading.ageMinutes, rangeOf(reading.value, facts))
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
internal fun unitsText(value: Double, decimals: Int = 2): String = NumberFormat.withDecimals(decimals).plain(abs(value))

/** 2, or 3 for a step of 0.025. Diluted insulin makes it finer still. */
internal fun decimalsOf(step: Double): Int = if (Round.isSame(Round.roundTo(step, 0.01), step)) 2 else if (Round.isSame(Round.roundTo(step, 0.001), step)) 3 else 4

/** "+0.30" and "−1.20", without a sign when it rounds to zero. */
internal fun signedUnitsText(value: Double, decimals: Int = 2): String = when {
    numberOf(unitsText(value, decimals)) == 0.0 -> ""
    value < 0                                   -> "$MINUS"
    else                                        -> "+"
} + unitsText(value, decimals)

/** "10" or "7.5" */
internal fun plainText(value: Double): String = NumberFormat(maxFractionDigits = 4).plain(value)
