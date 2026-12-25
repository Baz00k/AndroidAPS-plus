package app.aaps.plus.calculator

import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.utils.Round
import app.aaps.plus.home.GlucoseRange
import app.aaps.plus.home.GlucoseUnitLabel
import app.aaps.ui.compose.wizardDialog.WizardDialogUiState
import app.aaps.ui.compose.wizardDialog.isMgdl
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow

/** The fields show the entries of this moment. All that the button says and all that counts comes from the one [preview]. */
internal fun calculatorState(
    choices: WizardDialogUiState,
    entry: Entry,
    preview: Preview,
    phase: DoseFlow.Phase = DoseFlow.Phase.Open,
    highlighted: Highlight = Highlight(),
    dropped: Notice.Dropped? = null
): CalculatorState {
    val facts = preview.question.facts
    val wizard = choices.within(facts)
    val counted = preview.question.inputs
    val outcome = preview.outcome
    val known = outcome?.parts
    fun line(on: Boolean, units: Double?) = if (units == null) CountedLine.Unknown else CountedLine(units, on)

    val glucose = glucose(wizard, facts, entry.typedGlucose)
    val glucoseCounts = glucose is CalculatorGlucose.Current || glucose is CalculatorGlucose.Typed
    val carbsNow = outcome?.carbs ?: counted.carbs
    val decimals = facts.decimals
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
    val reached = known.takeIf { wizard.carbs <= wizard.maxCarbs && wrong.all { it == TypedField.CORRECTION || it == TypedField.DOSE } }
    val suggested = reached?.suggested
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
    val later = counted.takeIf { it.eCarbsGrams > 0 }?.let { CarbsLater(it.eCarbsGrams, it.eCarbsDelayMinutes, it.eCarbsDelayMinutes + it.eCarbsDurationHours * 60) }
    // Upstream finds a profile by its place in the list it read at opening.
    val profiles = if (!facts.hasProfile) emptyList()
    else listOf(ProfileOption(0, facts.runningProfile)) + facts.storedProfiles.mapNotNull { name -> wizard.profileNames.drop(1).indexOf(name).takeIf { it >= 0 }?.let { ProfileOption(it + 1, name) } }
    val state = CalculatorState(
        unit = if (wizard.isMgdl) GlucoseUnitLabel.MGDL else GlucoseUnitLabel.MMOL,
        carbs = wizard.carbs,
        maxCarbs = wizard.maxCarbs,
        addButtons = listOf(wizard.carbsButtonIncrement1, wizard.carbsButtonIncrement2, wizard.carbsButtonIncrement3).filter { it != 0 },
        correction = correction,
        total = total,
        decimals = decimals,
        maxBolus = wizard.maxBolus,
        mostUnits = if (facts.step > 0) Round.floorTo(wizard.maxBolus, facts.step) else wizard.maxBolus,
        typing = typing,
        glucose = glucose,
        glucoseLine = line(counted.useBg, known?.glucose.takeIf { glucoseCounts }),
        trend = line(counted.useTrend, known?.trend.takeIf { facts.trend != null }),
        target = facts.targetText?.takeIf { glucoseCounts }?.let { TargetLine(it, line(counted.useTt, known?.target)) },
        carbsOnBoard = line(counted.useCob, known?.carbsOnBoard.takeIf { facts.carbsOnBoard != null }),
        insulinOnBoard = line(counted.useIob, known?.insulinOnBoard),
        unusual = setOfNotNull(CountSwitch.TREND.takeIf { counted.useTrend != entry.usualTrend }, CountSwitch.CARBS_ON_BOARD.takeIf { counted.useCob != entry.usualCarbsOnBoard }),
        percentage = counted.percentage,
        carbTime = wizard.carbTime,
        reminder = wizard.alarmChecked,
        usualPercentage = entry.usualPercentage ?: wizard.percentage,
        meal = wizard.carbsType,
        profile = if (outcome == null) null else ProfileOption(wizard.selectedProfileIndex, counted.profileName ?: facts.runningProfile),
        profiles = profiles.takeIf { !wizard.simpleMode },
        note = wizard.notes.takeIf { wizard.showNotes || it.isNotEmpty() },
        dose = dose,
        carbsNow = carbsNow,
        carbsLater = later,
        suggested = suggested,
        suggestedUncut = reached?.suggestedUncut,
        noResult = noResult,
        recordOnly = recordOnly != null,
        notices = listOfNotNull(
            dropped,
            Notice.NotDelivered.takeIf { recordOnly != null },
            recordOnly?.let(Notice::WhyNotDelivered),
            Notice.AutomaticBolus.takeIf { waits },
            Notice.InsulinNotCounted.takeIf { !counted.useIob },
            outcome?.takeIf { dose != null && !Round.isSame(it.beforeLimit, it.dose) }?.let { Notice.CutFrom(it.beforeLimit) },
            known?.missingCarbs?.takeIf { dose != null && it > 0 }?.let { Notice.CarbsNeeded(it, alone = carbsNow == 0) },
            later?.takeIf { noResult == null }?.let(Notice::MoreLater),
            suggested?.takeIf { total != null || noResult == null && !Round.isSame(correction, 0.0) }?.let(Notice::Suggested)
        ).let { all -> all.filter { !it.quiet } + all.filter { it.quiet }.takeLast(maxOf(0, MOST_NOTICES - all.count { !it.quiet })) },
        canGive = dose != null && (dose > 0 || carbsNow > 0) && !waits,
        preparing = phase is DoseFlow.Phase.Preparing || phase is DoseFlow.Phase.Answered || phase is DoseFlow.Phase.Giving,
        isLocked = phase is DoseFlow.Phase.Answered || phase is DoseFlow.Phase.Giving,
        highlighted = highlighted.dose,
        suggestedHighlighted = highlighted.suggested,
        receipt = null
    )
    return if (outcome == null || noResult != null) state else state.copy(receipt = receipt(state, outcome.sum, outcome.parts, facts.carbsOnBoard, wizard.units))
}

/** Upstream reads the limits once, at opening. One raised since then waits for the next opening, as upstream's entries keep to the old one. */
internal fun WizardDialogUiState.within(facts: Facts?): WizardDialogUiState =
    if (facts == null) this else copy(maxCarbs = minOf(maxCarbs, facts.maxCarbs), maxBolus = minOf(maxBolus, facts.maxBolus))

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

/** "+8" or "−0.4", for a change. */
internal fun signedGlucoseText(change: Double, units: GlucoseUnit): String =
    glucoseText(abs(change), units).let { if (numberOf(it) == 0.0) it else if (change < 0) "$MINUS$it" else "+$it" }

/** "3.25" */
internal fun unitsText(value: Double, decimals: Int = 2): String = NumberFormat.withDecimals(decimals).plain(abs(value))

/** Never rounded up, or the number it names would be refused itself. */
internal fun mostUnitsText(most: Double, decimals: Int): String = 10.0.pow(decimals).let { unitsText(floor(most * it + ROUNDING_ERROR) / it, decimals) }

private const val ROUNDING_ERROR = 1e-6

/** 2, or 3 for a step of 0.025. Diluted insulin makes it finer still. */
internal fun decimalsOf(step: Double): Int = if (Round.isSame(Round.roundTo(step, 0.01), step)) 2 else if (Round.isSame(Round.roundTo(step, 0.001), step)) 3 else 4

/** "+0.30" and "−1.20", without a sign when it rounds to zero. */
internal fun signedUnitsText(value: Double, decimals: Int = 2): String = when {
    numberOf(unitsText(value, decimals)) == 0.0 -> ""
    value < 0                                   -> "$MINUS"
    else                                        -> "+"
} + unitsText(value, decimals)

/** "10" or "7.5" */
internal fun plainText(value: Double, decimals: Int = 4): String = NumberFormat(maxFractionDigits = decimals).plain(value)
